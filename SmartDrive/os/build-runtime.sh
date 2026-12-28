#!/bin/bash
# Separate, read-only root used only inside unprivileged bubblewrap processes.
set -euo pipefail
cache=$1
repos=$2
mkdir -p "$cache"
cache=$(realpath "$cache")
key=$(cat "$0" "$repos" | sha256sum | cut -d' ' -f1)
if [[ -f $cache/$key.sha256 ]] && (cd "$cache" && sha256sum -c "$key.sha256"); then exit; fi
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
root=$work/runtime
mkdir "$root"
apk --root "$root" --initdb --keys-dir /etc/apk/keys --repositories-file "$repos" --no-cache add \
    alpine-baselayout busybox ca-certificates libreoffice-writer libreoffice-impress libreoffice-calc \
    font-liberation clamav-scanner freshclam
apk --root "$root" info -v | sort > "$work/Runtime-packages.txt"
chroot "$root" /usr/bin/clamscan --version
chroot "$root" /usr/bin/freshclam --version
cd "$root"
touch etc/resolv.conf
mkdir -p var/lib/clamav
mkdir -p opt/drive-profile/user
cat > opt/drive-profile/user/registrymodifications.xcu <<'XML'
<?xml version="1.0"?>
<oor:items xmlns:oor="http://openoffice.org/2001/registry">
<item oor:path="/org.openoffice.Office.Common/Security/Scripting">
<prop oor:name="MacroSecurityLevel" oor:op="fuse"><value>3</value></prop>
</item>
</oor:items>
XML
# Headless svp rendering needs neither a GPU stack nor a desktop. Keep the
# document filters, fonts, default theme, certificates and package notices.
for path in usr/lib/{libLLVM*,libgallium*,dri,qt6,libQt*,libgtk*,gtk-*,gstreamer-*,python*,libpython*,libflite*} \
    usr/lib/libreoffice/share/{config/images_*.zip,gallery,template,wizards,Scripts,basic} \
    usr/bin/{clambc,sigtool}; do
    [[ $path == */images_colibre.zip || ! -e $path && ! -L $path ]] || echo "$path"
done > "$work/exclude"
mksquashfs . "$work/runtime.sqfs" -noappend -all-root -comp xz -b 1M -processors 2 -no-progress -ef "$work/exclude"
mv "$work/runtime.sqfs" "$cache/runtime.sqfs"
mv "$work/Runtime-packages.txt" "$cache/Runtime-packages.txt"
cd "$cache"
sha256sum runtime.sqfs Runtime-packages.txt > "$key.sha256"
