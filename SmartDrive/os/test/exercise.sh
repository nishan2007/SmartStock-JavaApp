# Sourced inside a disposable guest test by test-services.sh.
echo "Checking management access, peer export and offline mirror"
manager "$api/management/status" | jq -e '.dependencies.signatures.state=="ready" and .previews.state=="idle"'
manager "$api/stores" > stores.json
for attempt in $(seq 1 30); do
    if jq -e 'any(.[]; .store=="2" and .mirror and .state=="ready")' stores.json >/dev/null; then break; fi
    sleep 1
    manager "$api/stores" > stores.json
done
local_id=$(jq -er '.[] | select(.store=="1" and .manage) | .id' stores.json)
peer_id=$(jq -er '.[] | select(.store=="2" and .mirror and .state=="ready") | .id' stores.json)
peer_file=$(manager "$api/files?id=$peer_id" | jq -er '.[] | select(.name=="Peer.txt") | .id')
manager "$api/download?id=$peer_file" | grep -q 'Sample peer document'
manager -d '{"name":"Sample","stores":["1"]}' "$api/management/workstations/enroll" | jq '{code}' > issue.json
request -H 'Content-Type: application/json' -H 'Origin: https://drive.example.test' --data-binary @issue.json "$api/enroll" |
    jq -r '"username = " + (.username|split("\\")|last), "password = " + .password, "domain = DriveTest"' > staff.auth
echo 'Back up this document' > note.txt
smb Drive staff.auth 'cd 1; mkdir Reports; cd Reports; put note.txt; put sample.docx; put sample.pptx; put sample.xlsx'
publish=$(printf 'a%.0s' {1..64})
request -H "X-SmartDrive-Sync: $publish" "$base/internal/cross-store/list?store=1" | jq -e 'any(.entries[]; .name=="Reports")'
if request -s -H "X-SmartDrive-Sync: $publish" "$base/internal/cross-store/list?store=2" >/dev/null 2>&1; then exit 1; fi
node "$source_dir/os/fixtures/reverse-sync.mjs"
reports=$(manager "$api/files?id=$local_id" | jq -er '.[] | select(.name=="Reports") | .id')
manager -d "{\"enabled\":true,\"id\":\"$reports\"}" "$api/management/select" >/dev/null
echo "Checking encrypted scanner drops and credential rotation"
manager -d '{"id":"Front","storeId":"1"}' "$api/management/scanner-enroll" > enrolled.json
jq -e '.setup.protocol | contains("SMB3")' enrolled.json
authfile() {
    jq -er '"username = " + .account, "password = " + .password, "domain = DriveTest"' "$1"
}
authfile enrolled.json > original.auth
if smb Drive original.auth 'ls'; then echo 'Scanner read staff share.'; exit 1; fi
if smb ScanIntake staff.auth 'ls'; then echo 'Staff read scanner share.'; exit 1; fi
for action in disable rotate enable; do
    manager -d '{"id":"Front"}' "$api/management/scanner-$action" > "$action.json"
    if [[ $action == rotate ]]; then
        authfile rotate.json > scanner.auth
        if smb ScanIntake scanner.auth 'cd Front'; then echo 'Disabled account re-enabled during rotation.'; exit 1; fi
    fi
done
if smb ScanIntake original.auth 'cd Front'; then echo 'Old credential still works.'; exit 1; fi
manager -d '{"id":"Front","paused":true}' "$api/management/scanner-processing" >/dev/null
smb ScanIntake scanner.auth 'cd Front; put sample.pdf; put blocked.pdf; put note.txt invalid.pdf'
if smb ScanIntake scanner.auth 'cd Front; get sample.pdf leaked.pdf'; then echo 'Intake was readable.'; exit 1; fi
echo "Checking actual LibreOffice PDFs"
manager "$api/files?id=$reports" > files.json
for ext in docx pptx xlsx; do
    document=$(jq -er --arg name "sample.$ext" '.[] | select(.name==$name and .preview) | .id' files.json)
    manager "$api/preview?id=$document" -o "$ext.pdf"
    pdftotext "$ext.pdf" - | grep -E 'Sample (document|presentation|spreadsheet)'
done
manager -d '{"id":"Front","paused":false}' "$api/management/scanner-processing" >/dev/null
echo "Waiting for malware checks and an automatically verified cloud upload"
scans=$(manager "$api/files?id=$local_id" | jq -er '.[] | select(.name=="Scans") | .id')
for poll in $(seq 1 420); do
    manager "$api/management/status" > status.json
    if jq -e '.backups.verified==4 and .scanners[0].quarantineCount==2' status.json >/dev/null &&
        front=$(manager "$api/files?id=$scans" | jq -er '.[] | select(.name=="Front") | .id') &&
        manager "$api/files?id=$front" | jq -e 'length==1' >/dev/null; then break; fi
    sleep 3
done
jq -e '.previews.completed==3 and .backups.verified==4 and .scanners[0].quarantineCount==2' status.json
scan=$(manager "$api/files?id=$front" | jq -er 'select(length==1) | .[0].name')
smb Drive staff.auth "cd 1/Scans/Front; get $scan published.pdf"
cmp sample.pdf published.pdf
version=$(manager "$api/management/versions" | jq -er '.[] | select(.name=="Reports/note.txt" and .status=="verified") | .id')
manager -d "{\"id\":\"$version\"}" "$api/management/restore" > restore.json
recovered=$(jq -er 'select(.originalPath=="Reports/note.txt") | .recoveryId' restore.json)
manager "$api/management/recovery?id=$recovered" -o recovered.txt
cmp note.txt recovered.txt
if manager "$api/management/recovery?id=$recovered" >/dev/null 2>&1; then echo 'Recovery handle reused.'; exit 1; fi
manager -d '{}' "$api/management/recover-catalog" >/dev/null
for poll in $(seq 1 20); do
    manager "$api/management/status" > status.json
    if jq -e '.catalogRecovery.state=="completed"' status.json >/dev/null; then break; fi
    sleep 2
done
jq -e '.catalogRecovery.recovered==1 and .backups.verified==5' status.json
manager "$api/management/versions" | jq -e 'any(.[]; .name=="Earlier/Receipt.txt" and .status=="verified")'
echo "All four services exercised successfully"
