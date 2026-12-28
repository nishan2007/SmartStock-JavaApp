#!/bin/bash
# Offline integration test. The only substitution is outbound HTTP in a
# disposable extra initramfs. Also run test-boot.sh on unmodified release media.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
source_dir=$PWD
images=$(realpath "${1:-target/os}")
db=$(realpath "${SD_SIGNATURES:-/var/lib/clamav}")
node --input-type=module - "$db" <<'JS'
import { scanDatabaseReady } from './src/appliance-media.js';
await scanDatabaseReady(process.argv[2]);
JS
(cd "$images" && sha256sum -c SHA256SUMS)
if [[ ${SD_TEST_COPIERS:-} == 1 && -n ${SD_UPGRADE_FROM:-} ]]; then
    previous=$(realpath "$SD_UPGRADE_FROM")
    (cd "$previous" && sha256sum -c SHA256SUMS)
fi
work=$(mktemp -d)
pid=
peer_pid=
stop_peer() {
    if [[ -n $peer_pid ]]; then
        kill "$peer_pid" 2>/dev/null || :
        wait "$peer_pid" 2>/dev/null || :
        peer_pid=
    fi
}
cleanup() {
    if [[ -n $pid ]]; then kill "$pid" 2>/dev/null || :; wait "$pid" || :; fi
    stop_peer
    if [[ $1 != 0 && -f console.log ]]; then tail -40 console.log; fi
    rm -rf -- "$work"
}
trap 'cleanup $?' EXIT
cd "$work"
net=()
if [[ ${SD_TEST_COPIERS:-} == 1 ]]; then
    # Enumerate the scanner NIC first to catch reliance on the eth0 name.
    net=(-nic 'user,model=virtio-net-pci,mac=02:00:00:00:03:01,restrict=on,net=10.0.3.0/24,hostfwd=tcp:127.0.0.1:16445-10.0.3.15:445,hostfwd=tcp:127.0.0.1:16139-10.0.3.15:139,hostfwd=tcp:127.0.0.1:16178-10.0.3.15:4178')
fi
bash "$source_dir/os/test/documents.sh"
# Only the temporary public certificate enters the test overlay. The private
# key and peer store stay on the builder. No system trust settings change.
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 1 -subj /CN=peer.example.test \
    -addext subjectAltName=IP:10.0.2.100 -keyout peer.key -out peer.pem
prepare_boot() (
    mkdir "$2"
    cd "$2"
    xorriso -osirrox on -indev "$1/SmartDrive-OS.iso" -extract /boot . >extract.log 2>&1
    zstdcat drive.img | cpio -id opt/drive/src/main.js
    sed -i "1iimport './remote-fixtures.mjs';" opt/drive/src/main.js
    cp "$source_dir/os/fixtures/remote-fixtures.mjs" "$work/peer.pem" opt/drive/src/
    chmod 644 opt/drive/src/{remote-fixtures.mjs,main.js,peer.pem}
    find opt/drive/src -type f -print0 | cpio -o -0 -H newc | zstd -q >> drive.img
)
prepare_boot "$images" release
boot_files=release
if [[ -n ${previous:-} ]]; then
    prepare_boot "$previous" before
    boot_files=before
fi
node "$source_dir/os/fixtures/peer.mjs" > peer.port &
peer_pid=$!
for attempt in $(seq 1 30); do
    kill -0 "$peer_pid"
    if [[ -s peer.port ]]; then break; fi
    sleep 1
done
port=$(cat peer.port)
[[ $port =~ ^[0-9]+$ ]]
peer_forward="guestfwd=tcp:10.0.2.100:443-cmd:$(command -v nc) 127.0.0.1 $port"
if [[ -n ${SD_TEST_AUTH:-} && -n ${SD_TEST_SEED:-} ]]; then
    cp "$SD_TEST_AUTH" services.iso
    cp "$SD_TEST_SEED" seed.iso
else
    node --input-type=module <<'JS'
import { writeFileSync } from 'node:fs';
const common = { version: 1, server: 'DriveTest', store: '1', servicesId: 'd'.repeat(32) };
writeFileSync('DRIVE.JSN', JSON.stringify({ ...common, share: 'Drive', name: 'Sample',
    ...(process.env.SD_TEST_COPIERS === '1' ? { copier: {
        mac: '020000000301', staffMac: '020000000201', receiver: '10.0.3.15/24' } } : {}),
    network: '10.0.2.0/24', connector: '10.0.2.2', publicOrigin: 'https://drive.example.test',
    employeeOrigin: 'https://employees.example.test', employeeServer: 'https://stock.example.test' }));
writeFileSync('OPTIONS.JSN', JSON.stringify({ ...common, sync: { store: '2', name: 'Remote',
    origin: 'https://peer.example.test', publish: 'a'.repeat(64), token: 'b'.repeat(64),
    clientId: 'fixture-client', clientSecret: 'fixture-access' }, oneDrive: { tenantId: 'example.test',
    clientId: 'sample-id', clientSecret: 'fixture-secret', driveId: 'sample-drive', folderId: 'sample-folder' } }));
JS
    xorriso -as mkisofs -quiet -V SDSETUP -o seed.iso DRIVE.JSN
    xorriso -as mkisofs -quiet -V SDAUTH -o services.iso OPTIONS.JSN
fi
qemu-img convert -f vhdx -O raw "$images/SmartDrive-Data.vhdx" data.raw
truncate -s 8G data.raw
# Seed the disposable disk with official current definitions and a harmless
# local test signature. Neither signatures nor fixtures go in the shipped OS.
e2fsck -fp data.raw
resize2fs data.raw
printf '%%PDF-1.4\nHarmless scanner fixture\n%%%%EOF\n' > sample.pdf
printf '%%PDF-1.4\nHarmless local test signature\n%%%%EOF\n' > blocked.pdf
printf '%s:%s:SmartDrive.Test\n' "$(md5sum blocked.pdf | cut -d' ' -f1)" "$(stat -c%s blocked.pdf)" > test.hdb
chmod 644 test.hdb
{
    echo 'rm /.expand-once'
    echo 'mkdir /state'
    echo 'mkdir /state/clamav'
    for file in "$db"/{daily,main,bytecode}.{cvd,cld} test.hdb; do
        [[ -f $file ]] || continue
        cp "$file" "sig-${file##*/}"
        echo "write sig-${file##*/} /state/clamav/${file##*/}"
        echo "set_inode_field /state/clamav/${file##*/} mode 0100644"
    done
} | debugfs -w -f - data.raw >debugfs.log
boot() {
    rm -f monitor
    : > console.log
    qemu-system-x86_64 -no-reboot -machine q35 -m 2048 -cpu max -smp 2 -display none \
        -serial file:console.log -monitor unix:monitor,server,nowait -kernel "$boot_files/vmlinuz" -initrd "$boot_files/drive.img" \
        -append 'quiet console=ttyS0,115200 panic=10' "$@" -drive file=data.raw,if=virtio,format=raw \
        "${net[@]}" -nic "user,model=virtio-net-pci,mac=02:00:00:00:02:01,restrict=on,$peer_forward,hostfwd=tcp:127.0.0.1:15178-:4178,hostfwd=tcp:127.0.0.1:15445-:445" &
    pid=$!
    for attempt in $(seq 1 180); do
        kill -0 "$pid"
        if grep -q 'SmartDrive OS setup stopped' console.log; then return 1; fi
        if grep -q 'TLS SHA-256' console.log; then break; fi
        sleep 1
    done
    grep 'SmartDrive OS ready' console.log | head -1
    if [[ ! -f cert.pem ]]; then
        openssl s_client -connect 127.0.0.1:15178 -servername drive.example.test </dev/null 2>/dev/null | openssl x509 > cert.pem
    fi
    grep -qF "TLS SHA-256 $(openssl x509 -in cert.pem -noout -sha256 -fingerprint | cut -d= -f2)" console.log
}
shutdown_guest() {
    node -e "const s=require('net').connect('monitor',()=>s.write('sendkey ctrl-alt-delete\\n'));setTimeout(()=>s.destroy(),500)"
    for attempt in $(seq 1 45); do if ! kill -0 "$pid" 2>/dev/null; then break; fi; sleep 1; done
    if kill -0 "$pid" 2>/dev/null; then echo "Shutdown failed."; exit 1; fi
    wait "$pid"
    pid=
    e2fsck -fn data.raw
}
base=https://drive.example.test:15178
api=$base/employees/drive/api
request() {
    curl --noproxy '*' --fail-with-body -sS --max-time 330 --cacert cert.pem \
        --resolve drive.example.test:15178:127.0.0.1 "$@"
}
manager() {
    request -b 'ss_employee=mockmanager123456789; ss_employee_browser=mockbrowser123456789' \
        -H 'Origin: https://drive.example.test' -H 'Content-Type: application/json' "$@"
}
smb() {
    smbclient -p 15445 "//127.0.0.1/$1" -A "$2" --client-protection=encrypt -c "$3"
}
boot -drive file=seed.iso,media=cdrom,format=raw,readonly=on -drive file=services.iso,media=cdrom,format=raw,readonly=on
if [[ ${SD_TEST_COPIERS:-} == 1 ]]; then
    source "$source_dir/os/test/copiers.sh"
    exit
fi
source "$source_dir/os/test/exercise.sh"
shutdown_guest
# Boot without either DVD, retaining both the scanner and the cloud configuration.
stop_peer
boot
manager "$api/management/scanners" | jq -e '.[] | select(.id=="Front" and .credentialState=="active")' >/dev/null
manager "$api/management/status" | jq -e '.backups.verified==5 and .backups.selectedFolders==1 and .scanners[0].quarantineCount==2'
for attempt in $(seq 1 30); do
    manager "$api/stores" > offline.json
    if jq -e 'any(.[]; .store=="2" and .state=="retrying")' offline.json >/dev/null; then break; fi
    sleep 1
done
jq -e 'any(.[]; .store=="2" and .mirror and .lastSync!=null and .state=="retrying")' offline.json
manager "$api/download?id=$peer_file" | grep -q 'Sample peer document'
echo 'Verified mirror still available after an offline restart.'
smb ScanIntake scanner.auth 'cd Front; put sample.pdf after-reboot.pdf'
shutdown_guest
echo 'Scanner intake, quarantine, Office, cross-store, OneDrive and restart passed.'
