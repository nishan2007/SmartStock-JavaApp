#!/bin/bash
# QEMU/TCG with Microsoft-enrolled OVMF, no bridged or outbound network.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
source_dir=$PWD
images=$(realpath "${1:-target/os}")
cache=${SD_CACHE:-/var/cache/smartdrive}
(cd "$images" && sha256sum -c SHA256SUMS)
release=$images
if [[ -n ${SD_UPGRADE_FROM:-} ]]; then
    # Optional upgrade rehearsal. Populate a fresh disposable disk with the
    # old pilot before replacing just the system disk on the final restart.
    images=$(realpath "$SD_UPGRADE_FROM")
    (cd "$images" && sha256sum -c SHA256SUMS)
fi
bash os/fetch-boot.sh "$cache"
work=$(mktemp -d)
pid=
cleanup() {
    if [[ -n $pid ]]; then kill "$pid" 2>/dev/null || :; wait "$pid" || :; fi
    rm -rf -- "$work"
}
trap cleanup EXIT
cd "$work"
ar p "$cache/$(awk '/\/ovmf_/ {sub(/^.*\//,"",$2);print $2}' "$source_dir/os/debian.sha256")" data.tar.xz | xzcat | tar -x ./usr/share/OVMF
cp usr/share/OVMF/OVMF_CODE_4M.ms.fd code.fd
net=()
if [[ ${SD_TEST_COPIERS:-} == 1 ]]; then
    net=(-nic 'user,model=virtio-net-pci,mac=02:00:00:00:03:01,restrict=on,net=10.0.3.0/24')
elif [[ ${SD_TEST_COPIERS:-} == pilot ]]; then
    # Two independent test DHCP servers issue different IPs on the same prefix.
    net=(-nic 'user,model=virtio-net-pci,mac=02:00:00:00:03:01,restrict=on,net=10.0.2.0/24,host=10.0.2.10,dhcpstart=10.0.2.32,hostfwd=tcp:127.0.0.1:14446-10.0.2.32:445')
fi
if [[ -n ${SD_TEST_SEED:-} ]]; then
    cp "$SD_TEST_SEED" seed.iso
    if [[ -n ${SD_TEST_AUTH:-} ]]; then cp "$SD_TEST_AUTH" services.iso; fi
else
    echo '{"version":1,"server":"DriveTest","share":"Drive","name":"Sample","store":"1","network":"10.0.2.0/24","connector":"10.0.2.2","publicOrigin":"https://drive.example.test","employeeOrigin":"https://employees.example.test","employeeServer":"https://stock.example.test"}' > DRIVE.JSN
    if [[ ${SD_TEST_COPIERS:-} == 1 ]]; then
        jq '.copier = {mac:"020000000301",staffMac:"020000000201",receiver:"10.0.3.15/24"}' DRIVE.JSN > updated
        mv updated DRIVE.JSN
    elif [[ ${SD_TEST_COPIERS:-} == pilot ]]; then
        jq '.copier = {mac:"020000000301",staffMac:"020000000201",pilotDhcpServer:"10.0.2.10"}' DRIVE.JSN > updated
        mv updated DRIVE.JSN
    fi
    xorriso -as mkisofs -quiet -V SDSETUP -o seed.iso DRIVE.JSN
fi
qemu-img convert -f vhdx -O raw "$images/SmartDrive-Data.vhdx" data.raw
truncate -s 8G data.raw
api=https://drive.example.test:14178/employees/drive/api
request() {
    curl --noproxy '*' -sS --max-time 45 --cacert cert.pem --resolve drive.example.test:14178:127.0.0.1 "$@"
}
boot() {
    echo "Booting $1 with 1 GiB RAM"
    cp usr/share/OVMF/OVMF_VARS_4M.ms.fd vars.fd
    local media
    if [[ $1 == iso ]]; then
        media=(-drive "file=$images/SmartDrive-OS.iso,media=cdrom,format=raw,readonly=on" -boot d
               -drive file=seed.iso,media=cdrom,format=raw,readonly=on)
        if [[ -f services.iso ]]; then media+=(-drive file=services.iso,media=cdrom,format=raw,readonly=on); fi
    else
        media=(-drive "file=$images/SmartDrive-OS.vhdx,if=virtio,format=vhdx,snapshot=on")
    fi
    : > serial.log
    qemu-system-x86_64 -no-reboot -machine q35,smm=on -global driver=cfi.pflash01,property=secure,value=on \
        -m 1024 -cpu max -smp 2 -display none -serial file:serial.log -monitor unix:monitor,server,nowait \
        -drive if=pflash,format=raw,readonly=on,file=code.fd -drive if=pflash,format=raw,file=vars.fd \
        "${media[@]}" -drive file=data.raw,if=virtio,format=raw \
        "${net[@]}" -nic user,model=virtio-net-pci,mac=02:00:00:00:02:01,restrict=on,hostfwd=tcp:127.0.0.1:14178-:4178,hostfwd=tcp:127.0.0.1:14445-:445 &
    pid=$!
    for attempt in $(seq 1 180); do
        kill -0 "$pid"
        if grep -q 'TLS SHA-256' serial.log; then break; fi
        sleep 1
    done
    tail -c 280 serial.log
    grep -q 'SmartDrive OS ready' serial.log
    grep -q 'Secure Boot enabled' serial.log
    if [[ ${SD_TEST_COPIERS:-} == 1 ]]; then
        grep -q 'Isolated SMB1 copier receiver | 10.0.3.15/24' serial.log
    elif [[ ${SD_TEST_COPIERS:-} == pilot ]]; then
        grep -q 'Restricted LAN pilot SMB1 copier receiver | 10.0.2.32/24' serial.log
        if timeout 5 smbclient -p 14446 //127.0.0.1/Drive -N -c ls; then echo 'Unenrolled copier accepted!'; exit 1; fi
    elif grep -q 'Isolated SMB1 copier receiver' serial.log; then
        echo 'Unrequested copier service'; exit 1
    fi
    if [[ ! -f cert.pem ]]; then
        openssl s_client -connect 127.0.0.1:14178 -servername drive.example.test </dev/null 2>/dev/null | openssl x509 > cert.pem
    fi
    local fingerprint
    fingerprint=$(openssl x509 -in cert.pem -noout -sha256 -fingerprint | cut -d= -f2)
    grep -qF "TLS SHA-256 $fingerprint" serial.log
    request -f "$api/branding" | jq -e '.name=="Drive"'
    [[ $(request -o /dev/null -w '%{http_code}' "$api/management/status") == 401 ]]
    if smbclient -p 14445 //127.0.0.1/Drive -N -c ls; then echo 'Guest SMB access allowed!'; exit 1; fi
}
shutdown_guest() {
    node -e "const socket=require('net').connect('monitor',()=>socket.write('sendkey ctrl-alt-delete\\n'));socket.setTimeout(500,()=>socket.destroy());"
    for attempt in $(seq 1 40); do
        if ! kill -0 "$pid" 2>/dev/null; then break; fi
        sleep 1
    done
    if kill -0 "$pid" 2>/dev/null; then echo 'Shutdown timed out.'; exit 1; fi
    wait "$pid"
    pid=
    e2fsck -fn data.raw
}
boot iso
shutdown_guest
dumpe2fs -h data.raw 2>/dev/null | grep -E '^Block count: +2097152$'
# Create an offline synthetic issue record through the same enrollment module.
# No credentials or special test routes are present in the shipping images.
node --input-type=module - "$source_dir" <<'JS'
import { writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
const { workstationEnrollment } = await import(process.argv[2] + '/src/workstations.js');
const service = workstationEnrollment({ root: resolve('fixture'), server: 'DriveTest', share: 'Drive' });
const { code } = await service.issue({ storeIds: ['1'] }, 'Lab', ['1']);
writeFileSync('request.json', JSON.stringify({ code }));
JS
dir=/state/web/enrollment
{
    for folder in $dir $dir/enrollment $dir/workstations; do
        echo "mkdir $folder"
        echo "set_inode_field $folder uid 2001"
    done
    for file in fixture/*/*; do
        echo "write $file $dir/${file#fixture/}"
        echo "set_inode_field $dir/${file#fixture/} uid 2001"
    done
} | debugfs -w -f - data.raw >debugfs.log
boot vhdx
enroll() {
    request -H 'Content-Type: application/json' -H 'Origin: https://drive.example.test' --data-binary @request.json "$api/enroll" "$@"
}
enroll -f -o result.json
jq -e '.server=="DriveTest" and .share=="Drive" and (.password|length)>32' result.json
jq -r '"username = " + (.username|split("\\")|last), "password = " + .password, "domain = DriveTest"' result.json > auth
[[ $(enroll -o /dev/null -w '%{http_code}') == 400 ]]
share() {
    smbclient -p 14445 //127.0.0.1/Drive -A auth --client-protection=encrypt -c "$1"
}
echo 'SmartDrive OS persistence check' > original
share 'cd 1; put original; get original returned'
cmp original returned
shutdown_guest
if [[ $release != "$images" ]]; then
    echo "Switching to the new system VHDX with the populated pilot data disk"
    images=$release
fi
boot restart
share 'cd 1; get original persisted'
cmp original persisted
share 'cd 1; put original after-restart; get after-restart verified'
cmp original verified
shutdown_guest
echo 'ISO, VHDX, Secure Boot, storage expansion, HTTPS, enrollment, encrypted SMB and persistent access passed.'
