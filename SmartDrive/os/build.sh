#!/bin/bash
# Alpine x86_64 builder. All disk operations use ordinary files, never host devices.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ $EUID == 0 && $(uname -m) == x86_64 && $(cat /etc/alpine-release) == 3.2[345].* ]]
mkdir -p "${1:-target/os}"
out=$(realpath "${1:-target/os}")
cache=${SD_CACHE:-/var/cache/smartdrive}
[[ $cache == /* ]]
mkdir -p "$out" "$cache"
if [[ -n $(ls -A "$out") ]]; then echo "Use an empty destination." >&2; exit 1; fi
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
boot=$work/boot-debs
root=$work/root
iso=$work/iso
mkdir -p "$boot/lib" "$root" "$iso/boot/grub" "$iso/.disk"
# Keep Node 24 in the base. The isolated tools have their own complete root
# and libraries so they can use the current Alpine community branch.
echo https://dl-cdn.alpinelinux.org/alpine/v3.24/main > "$work/repos"
printf 'https://dl-cdn.alpinelinux.org/alpine/v3.25/%s\n' main community > "$work/runtime-repos"
bash os/build-runtime.sh "$cache" "$work/runtime-repos"
cp "$cache/Runtime-packages.txt" "$out/"
mkdir -p "$root/opt/runtime"
cp "$cache/runtime.sqfs" "$root/opt/"
bash os/fetch-boot.sh "$cache"
while read -r hash path; do
    [[ $hash == "#" || $path == */ovmf_* ]] && continue
    ar p "$cache/${path##*/}" data.tar.xz | xzcat | tar -xC "$boot"
done < os/debian.sha256
ln -s ../usr/lib/modules "$boot/lib/modules"
version=$(sed -n 's|^  <version>\([0-9.]*\)</version>.*|\1|p' ../SmartStock/pom.xml | tr -d '\r')
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
IFS=. read -r major minor patch <<< "$version"
echo "SmartDrive OS $version (build $((major*100000+minor*1000+patch)))" > "$iso/.disk/info"
kernel=$(ls "$boot/usr/lib/modules")
depmod -b "$boot" "$kernel"
mkdir -p "$root/lib/modules/$kernel"
cp "$boot/lib/modules/$kernel"/modules.{builtin,builtin.modinfo,order} "$root/lib/modules/$kernel/"
for name in $(cat os/guest/modules) hv_utils; do
    modprobe -d "$boot" -S "$kernel" --show-depends "$name" | awk '$1=="insmod" { print $2 }'
done | sort -u | while read -r module; do
    target="$root/${module#"$boot/"}"
    mkdir -p "$(dirname "$target")"
    cp "$module" "$target"
done
depmod -b "$root" "$kernel"
apk --root "$root" --initdb --keys-dir /etc/apk/keys --repositories-file "$work/repos" --no-cache add \
    alpine-baselayout busybox ca-certificates nodejs samba-server samba-common-tools openssl \
    kmod e2fsprogs e2fsprogs-extra blkid iproute2-minimal bubblewrap util-linux-misc nftables
apk --root "$root" info -v | sort > "$out/Alpine-packages.txt"
chroot "$root" /bin/sh -ec '
    addgroup -g 2000 sdread
    addgroup -g 2003 sdclients
    addgroup -g 2004 sdscanners
    addgroup -g 2005 sdav
    addgroup -g 2006 sdwriters
    adduser -u 2005 -D -H -G sdav -s /sbin/nologin sdav
    adduser -u 2001 -D -H -G sdread -s /sbin/nologin sdweb
    adduser -u 2002 -D -H -G sdread -s /sbin/nologin sdshare
    addgroup sdshare sdwriters
    node -v
    smbd -V
    /usr/bin/bwrap --version
    /usr/bin/prlimit --version
    test -x /usr/bin/flock
    smbd -b | grep -q WITH_SMB1SERVER
    ip netns list
    nft --version
    test -x /sbin/switch_root
'
app=$root/opt/drive
mkdir -p "$app"/{src,web,os/guest} "$root/usr/share/doc"
cp package.json "$app"
cp src/*.js "$app/src"
cp web/*.{css,html,js,png} "$app/web"
cp os/guest/{boot,start,stop,modules,*.mjs} "$app/os/guest"
cp os/guest/inittab "$root/etc/"
cp os/guest/init "$root/init"
cp "$iso/.disk/info" "$root/etc/drive-version"
cp "$out/"*-packages.txt os/debian.sha256 "$root/usr/share/doc/"
cp -r "$boot/usr/share/doc/"* "$root/usr/share/doc/"
find "$app" -type d -exec chmod 755 {} +
find "$app" -type f -exec chmod 644 {} +
chmod 755 "$root/init" "$app/os/guest/"{boot,start,stop,copier-lease.mjs}
chmod 644 "$root/etc/inittab"
mknod -m 600 "$root/dev/console" c 5 1
cp "$boot/boot/vmlinuz-$kernel" "$iso/boot/vmlinuz"
(cd "$root" && find . -print0 | sort -z | cpio -o -0 -H newc --owner=0:0 | zstd -T2 -6 -o "$iso/boot/drive.img")
cp os/guest/grub.cfg "$iso/boot/grub/"
shim=$boot/usr/lib/shim/shimx64.efi.signed
grub=$boot/usr/lib/grub/x86_64-efi-signed
for bin in "$shim" "$grub/"{grubx64,gcdx64}.efi.signed "$iso/boot/vmlinuz"; do
    sbverify --list "$bin" | grep 'signature 1'
done
efi() {
    mmd -i "$1" ::EFI ::EFI/BOOT ::EFI/debian
    mcopy -i "$1" "$shim" ::EFI/BOOT/BOOTX64.EFI
    mcopy -i "$1" "$grub/$2.efi.signed" ::EFI/BOOT/grubx64.efi
    mcopy -i "$1" os/guest/grub.cfg ::EFI/debian/grub.cfg
    mcopy -i "$1" os/guest/grub.cfg ::EFI/BOOT/grub.cfg
}
truncate -s 8M "$iso/efi.img"
mkfs.fat "$iso/efi.img"
efi "$iso/efi.img" gcdx64
xorriso -as mkisofs -quiet -R -J -V SMARTDRIVEOS -e efi.img -no-emul-boot -o "$out/SmartDrive-OS.iso" "$iso"
disk=$work/system.raw
truncate -s 512M "$disk"
sgdisk -n 1:2048:+508M -t 1:ef00 -c 1:SmartDriveOS "$disk"
mkfs.fat -F 32 --offset=2048 -n SMARTOS "$disk" 520192
efi "$disk@@1M" grubx64
mcopy -i "$disk@@1M" -s "$iso/boot" ::/
sgdisk -v "$disk"
convert_disk() {
    qemu-img convert -f raw -O vhdx -o subformat=dynamic,block_size=1048576 "$1" "$out/$2"
    qemu-img check "$out/$2"
    qemu-img compare -f raw -F vhdx "$1" "$out/$2"
}
convert_disk "$disk" SmartDrive-OS.vhdx
mkdir "$work/empty"
touch "$work/empty/.smartdrive-volume-v1" "$work/empty/.expand-once"
truncate -s 1G "$work/data.raw"
mkfs.ext4 -q -F -m 1 -b 4096 -i 65536 -L SMARTDRIVE -d "$work/empty" "$work/data.raw"
convert_disk "$work/data.raw" SmartDrive-Data.vhdx
cp "$iso/.disk/info" "$out/Version.txt"
(cd "$out" && sha256sum *.iso *.vhdx *.txt > SHA256SUMS && sha256sum -c SHA256SUMS)
