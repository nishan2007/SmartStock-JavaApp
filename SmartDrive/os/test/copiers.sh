# Sourced from test-services.sh inside its disposable QEMU workspace.
manager "$api/management/settings" | jq -e '.copierReceiver=="10.0.3.15/24"'
grep -q 'Copier network isolated' console.log
copier() {
    timeout 10 smbclient --option='client min protocol=NT1' -m NT1 -p "$1" -I 127.0.0.1 "//SDCANON/$2" -A "$3" -c "$4"
}
deny() {
    local label=$1
    shift
    if "$@" > denial.log 2>&1; then echo "Unexpected access: $label"; exit 1; else denied=$?; fi
    echo "Blocked $label ($denied)"
}
check_alias_map() {
    if grep -Fq "can't open username map" console.log; then
        echo 'Samba could not read the short username map.' >&2
        exit 1
    fi
}
enroll_copier() {
    manager -d "{\"id\":\"$1\",\"storeId\":\"1\",\"smb1\":true,\"reservedAddress\":\"$2\"}" "$api/management/scanner-enroll" > "$1.json"
    jq -e '(.setup.protocol | contains("SMB1")) and .setup.server=="10.0.3.15"
        and (.password | test("^[abcdefghjkmnpqrstuvwxyz23456789]{14}$"))
        and .setup.share==.setup.username and .setup.folderPath=="" and .setup.hostName==.setup.destination' "$1.json"
    credentials "$1.json" > "$1.auth"
}
credentials() {
    jq -er --arg alias "${2:-}" '"username = " + (if $alias=="" then .account else $alias end),
        "password = " + .password, "domain = SDCANON"' "$1"
}
echo 'Testing isolated SMB1 enrollment, source filtering and file transfer'
manager -d '{"name":"Sample","stores":["1"]}' "$api/management/workstations/enroll" | jq '{code}' > issue.json
request -H 'Content-Type: application/json' -H 'Origin: https://drive.example.test' --data-binary @issue.json "$api/enroll" |
    jq -r '"username = " + (.username|split("\\")|last), "password = " + .password, "domain = DriveTest"' > staff.auth
smb Drive staff.auth 'cd 1'
deny 'SMB1 on staff adapter' copier 15445 Drive staff.auth 'cd 1'
manager -d '{"id":"Front","storeId":"1"}' "$api/management/scanner-enroll" > Front.json
jq -er '"username = " + .account, "password = " + .password, "domain = DriveTest"' Front.json > Front.auth
smb ScanIntake Front.auth 'cd Front'
if [[ $boot_files == before ]]; then
    echo 'Preserving an enrolled copier from the previous OS through the upgrade'
    manager -d '{"id":"Rear","storeId":"1","smb1":true,"reservedAddress":"10.0.3.50"}' "$api/management/scanner-enroll" > Rear.json
    credentials Rear.json > Rear.auth
else
    enroll_copier Rear 10.0.3.50
fi
rear=$(jq -er '"SC" + .account[-10:]' Rear.json)
deny 'source absent from the firewall' copier 16445 "$rear" Rear.auth 'cd Rear'
# GNU and BusyBox timeout report different statuses for the silent firewall drop.
[[ $denied == 124 || $denied == 143 ]]
if [[ $boot_files == before ]]; then
    manager -d '{"id":"Canon","storeId":"1","smb1":true,"reservedAddress":"10.0.3.2"}' "$api/management/scanner-enroll" > Canon.json
    credentials Canon.json > Canon.auth
    copier 16445 "$(jq -er '.setup.share' Canon.json)" Canon.auth 'cd Canon'
    shutdown_guest
    boot_files=release
    boot
    manager "$api/management/scanners" | jq -e '.[] | select(.id=="Canon")
        | .setup.share=="scan2" and .setup.username=="scan2" and .setup.folderPath==""' >/dev/null
else
    enroll_copier Canon 10.0.3.2
fi
share=$(jq -er '"SC" + .account[-10:]' Canon.json)
short=$(manager "$api/management/scanners" | jq -er '.[] | select(.id=="Canon") | .setup.share')
[[ $short == scan2 ]]
credentials Canon.json "$short" > short.auth
copier 16445 "$short" short.auth 'pwd'
for address in '10.0.3.2' '10.0.2.2' '10.0.3.15'; do
    if manager -o validation.json -d "{\"id\":\"Extra\",\"storeId\":\"1\",\"smb1\":true,\"reservedAddress\":\"$address\"}" "$api/management/scanner-enroll"; then
        echo 'Incorrect address accepted'; exit 1
    fi
    jq -e '.error | test("already registered|isolated copier subnet")' validation.json
done
copier 16445 "$share" Canon.auth 'cd Canon'
deny 'wrong source for this account' copier 16445 "$rear" Rear.auth 'cd Rear'
grep -q NT_STATUS_ACCESS_DENIED denial.log
deny 'other copier credentials' copier 16445 "$share" Rear.auth 'cd Canon'
manager -d '{"id":"Rear"}' "$api/management/scanner-disable" | jq -e '.disabled'
deny 'disabled account from a different enrolled IP' copier 16445 'IPC$' Rear.auth 'quit'
grep -Eq 'NT_STATUS_ACCOUNT_DISABLED|NT_STATUS_LOGON_FAILURE' denial.log
deny 'staff credentials' copier 16445 "$share" staff.auth 'cd Canon'
deny 'encrypted scanner credentials' copier 16445 "$share" Front.auth 'cd Canon'
deny 'staff shares on copier interface' copier 16445 Drive Canon.auth 'cd 1'
deny 'an SMB1 account on staff intake' smb ScanIntake Canon.auth 'cd Front'
deny 'anonymous copier login' timeout 8 smbclient --option='client min protocol=NT1' -m NT1 -p 16445 "//127.0.0.1/$share" -N -U '%' -c 'cd Canon'
deny 'HTTPS on the copier interface' curl --noproxy '*' --max-time 4 -skS https://127.0.0.1:16178/
manager -d '{"id":"Canon"}' "$api/management/scanner-rotate" > interim.json
credentials interim.json > interim.auth
deny 'old password' copier 16445 "$share" Canon.auth 'cd Canon'
copier 16139 "$share" interim.auth 'cd Canon'
manager -d '{"id":"Canon"}' "$api/management/scanner-disable" | jq -e '.disabled'
manager -d '{"id":"Canon"}' "$api/management/scanner-rotate" > rotated.json
jq -e '.disabled and (.password | test("^[abcdefghjkmnpqrstuvwxyz23456789]{14}$"))' rotated.json
credentials rotated.json > rotated.auth
credentials rotated.json "$short" > simple.auth
deny 'rotated password while disabled' copier 16445 "$share" rotated.auth 'cd Canon'
[[ $denied == 124 || $denied == 143 ]]
manager -d '{"id":"Canon"}' "$api/management/scanner-enable" | jq -e '.disabled==false'
deny 'previous password after re-enable' copier 16445 "$share" interim.auth 'cd Canon'
manager -d '{"id":"Canon","paused":true}' "$api/management/scanner-processing" >/dev/null
echo 'invalid document' > invalid.pdf
copier 16445 "$short" simple.auth 'put sample.pdf'
copier 16139 "$short" simple.auth 'put invalid.pdf'
copier 16445 "$share" rotated.auth 'cd Canon; put blocked.pdf'
deny 'reading through the short destination' copier 16445 "$short" simple.auth 'get sample.pdf leaked.pdf'
deny 'listing the short destination' copier 16445 "$short" simple.auth 'ls'
deny 'reading an intake file' copier 16445 "$share" rotated.auth 'cd Canon; get sample.pdf leaked.pdf'
deny 'listing an intake directory' copier 16445 "$share" rotated.auth 'cd Canon; ls'
check_alias_map
manager -d '{"id":"Canon","paused":false}' "$api/management/scanner-processing" >/dev/null
echo 'Waiting for validation, quarantine and publication'
local_id=$(manager "$api/stores" | jq -er '.[] | select(.store=="1" and .manage) | .id')
for poll in $(seq 1 360); do
    manager "$api/management/status" > status.json
    if jq -e 'any(.scanners[]; .id=="Canon" and .quarantineCount==2)' status.json >/dev/null &&
        scans=$(manager "$api/files?id=$local_id" | jq -er '.[] | select(.name=="Scans") | .id') &&
        folder=$(manager "$api/files?id=$scans" | jq -er '.[] | select(.name=="Canon") | .id') &&
        scan=$(manager "$api/files?id=$folder" | jq -er 'select(length==1) | .[0].name'); then break; fi
    sleep 3
done
jq -e '.dependencies.copiers.state=="ready" and any(.scanners[]; .id=="Canon" and .quarantineCount==2)' status.json
smb Drive staff.auth "cd 1/Scans/Canon; get ${scan:?No published scan} published.pdf"
cmp sample.pdf published.pdf
echo 'Checking the published scan on the peer and in a selected OneDrive backup'
node "$source_dir/os/fixtures/reverse-sync.mjs" "$scan"
manager -d "{\"enabled\":true,\"id\":\"$folder\"}" "$api/management/select" >/dev/null
for poll in $(seq 1 60); do
    if version=$(manager "$api/management/versions" |
        jq -er --arg name "Scans/Canon/$scan" '.[] | select(.name==$name and .status=="verified") | .id'); then break; fi
    sleep 3
done
recovered=$(manager -d "{\"id\":\"${version:?Missing scan backup}\"}" "$api/management/restore" | jq -er '.recoveryId')
manager "$api/management/recovery?id=$recovered" -o recovered.pdf
cmp sample.pdf recovered.pdf
shutdown_guest
echo 'Checking saved bindings without setup media'
boot
manager "$api/management/scanners" | jq -e 'any(.[]; .id=="Canon" and .setup.server=="10.0.3.15" and .credentialState=="active")'
deny 'disabled account after reboot' copier 16445 'IPC$' Rear.auth 'quit'
grep -Eq 'NT_STATUS_ACCOUNT_DISABLED|NT_STATUS_LOGON_FAILURE' denial.log
copier 16445 "$share" rotated.auth 'cd Canon'
copier 16445 "$short" simple.auth 'pwd'
deny 'old password after reboot' copier 16445 "$share" Canon.auth 'cd Canon'
check_alias_map
smb ScanIntake Front.auth 'cd Front'
smb Drive staff.auth 'cd 1'
shutdown_guest
echo 'Checking startup with unexpected adapter identity'
net[1]=${net[1]/00:03:01/00:03:02}
if boot; then echo 'Unexpected adapter identity accepted'; exit 1; fi
grep -q 'Copier or staff MAC mismatch' console.log
if grep -Eq 'udhcpc|SmartDrive OS ready' console.log; then echo 'Networking started before NIC validation'; exit 1; fi
shutdown_guest
echo 'SMB1, encrypted SMB3, rotation, quarantine, publication, peer copy, backup restore, reboot and NIC mismatch checks passed.'
