# SmartDrive pilot setup

## SmartDrive OS on Hyper-V

For a new single-store server run **SmartDrive-Server-Setup.exe** as
administrator on an x64 Hyper-V host. Choose **SmartDrive OS**. This
contains the Linux system disk, blank data template, Node.js 24, Samba,
LibreOffice, ClamAV and the SmartDrive service. The OS installs offline.
The scanner needs current definitions, and remote services need their
approved network routes. This is an unsigned pilot. Compare the executable's
SHA-256 with the trusted build record before running it.

The full kit includes a read-only check. In an elevated Windows PowerShell
window in the kit folder, replace the sample path and VM name with unused
values. A folder from another setup must be preserved. Use a different VM
name if there is already a server using that hostname.

```powershell
.\Test-DriveOSHost.ps1 -VMName DriveOSPilot -ParentFolder D:\SmartDrive -DataGB 300 | Format-Table -Wrap
```

Resolve rows marked **Blocked** before setup. Rows marked **Check** need
separate confirmation. The script makes no VM, network or storage changes.
The default 300 GB disk plus the installer allowance needs 284.4 GiB free.
Leave sufficient memory for the host, other guests and store operations.

1. Use a new VM name (also its LAN hostname, up to 15 characters) and
   a local NTFS or ReFS parent folder. Reserve the selected capacity
   plus 5 GiB. The default data volume is 300 decimal GB, minimum 8 GB.
   The VM uses 2 virtual processors and 2 GiB of memory.
2. Select an existing external switch with host access. Creating a new
   switch can disconnect POS terminals and remote access. Do that only
   from the local console during a maintenance window. The LAN needs DHCP.
3. Enter the actual SmartStock store ID, store and share names, private
   client subnet, HTTPS connector's reserved private IPv4 address and
   three approved HTTPS origins. The connector runs outside the VM.
4. Office previews and encrypted scanner enrollment are included. For a
   legacy Canon, select [isolated SMB1 intake](#legacy-canon-copiers)
   during initial setup. Also select cross-store sync or company OneDrive
   if their credentials and destinations are available.
5. Setup verifies the bundled VHDXs, creates a protected VM folder,
   expands a new data copy, adds a configuration DVD, enables Secure
   Boot and vTPM, starts the VM and waits for HTTPS and Samba readiness.
   Cloud credentials travel on a temporary private DVD. Setup ejects and
   deletes this DVD. The separate Setup.iso and Setup.json contain no secrets.
   Open the VM console in Hyper-V Manager to see the IP and fingerprint.
   Reserve the DHCP lease and make the VM hostname resolve on client PCs.
6. On the connector machine use the helper saved in the VM folder to
   collect the public certificate. Replace the example values and use
   the entire fingerprint shown on the trusted VM console.

```powershell
.\Export-DriveOriginCertificate.ps1 -Address 192.168.1.60 -OriginName drive.example.org -Fingerprint '<console SHA-256>' -Destination .\drive-origin.pem
```

Route the approved SmartDrive origin to HTTPS port 4178 on that address.
Set the connector's TLS server name to the public origin hostname and
its dedicated CA bundle to the verified PEM. Keep certificate verification
enabled. Retain the existing employee authentication and Access policies.
Keep TCP 139 and 445 off the Internet. Visit the approved HTTPS address
under `/employees/drive/`. On a new browser, an administrator can use
**SmartStock → Device Management → Mobile Management → Pair phone**.
Name the browser, enable **Employee History**, then choose **Copy approval
link**. Enter the single-use link in **Pair this browser** within ten
minutes. Never put it in a ticket or setup file. Use an employee assigned
to this store with **Manage SmartDrive** to open Drive Console. Follow
step 4 below for workstations.

### Legacy Canon copiers

The Windows wizard uses an isolated network. A separately authorized,
restricted LAN pilot is available through the administrator tools. See
**Restricted LAN pilot** in the kit's `SmartDrive-OS.md` or the source
file `SmartDrive/os/README.md`. The wizard never falls back to a shared subnet.

Canon's [Send to SMB chart](https://www.canon.ca/dam/Brochures/ISG/EN/Jul-2021_iR-ADV_iPR-Lite-Security-WhitePaper-3.12.7-_EN.pdf#page=11)
lists SMB1 for the C5000 series and special firmware for later dialects.
Check each machine's installed firmware. Prefer encrypted SMB3 where it
works. [Microsoft warns against SMB1](https://learn.microsoft.com/en-us/windows-server/storage/file-server/troubleshoot/detect-enable-and-disable-smbv1-v2-v3).
The optional receiver accepts unencrypted file transfers. Use it only
on an isolated copier segment. Keep SMB1 disabled on the staff network,
Hyper-V host, Windows clients and registers.

1. Confirm that the copier supports **NTLMv2** over Windows (SMB).
   Anonymous login and NTLMv1 are unavailable. If the copier lacks
   NTLMv2, check firmware options with the Canon service provider.
2. Arrange an unrouted copier network with no internet, staff or POS
   access. Reserve one static IPv4 address for the receiver and one
   unique address per copier. Keep these outside any dynamic pool. Do
   not set a gateway on this segment. Confirm the printing workflow
   before moving any shared copier. The guest provides no print service.
3. Choose **one** connection. A dedicated physical network uses a second
   connected external Hyper-V switch with host sharing disabled. Enter
   its name and leave VLAN blank. A VLAN uses the staff switch's trunk
   with untagged staff traffic and a distinct tagged copier VLAN. Enter
   its ID (2–4094) and leave the dedicated switch blank. The physical
   switch must already tag the uplink and put the copier ports on that
   VLAN. The installer cannot inspect cabling, switch ACLs or routing.
4. To check an existing switch, adapt one of these examples to the
   approved addresses and switch names. The sample receiver is
   `192.168.80.1/24`. The sample copier is `192.168.80.25`.

```powershell
$plan = @{
    VMName = 'DriveOSPilot'
    ParentFolder = 'D:\SmartDrive'
    StaffSwitch = 'Store LAN'
    StaffNetwork = '192.168.1.0/24'
    Connector = '192.168.1.5'
    CopierReceiver = '192.168.80.1/24'
}
.\Test-DriveOSHost.ps1 @plan -CopierSwitch 'Canon only' | Format-Table -Wrap
# For the VLAN option use this command instead
.\Test-DriveOSHost.ps1 @plan -CopierVlan 80 | Format-Table -Wrap
```

5. In **SmartDrive OS services**, select **Receive scans from legacy
   Canon copiers on an isolated SMB1 network**. Enter the receiver IP
   with prefix and the chosen switch or VLAN. The installer creates a
   second VM adapter. Verify both network assignments before connecting
   a physical copier. Retain both static MAC addresses. This setting is
   bound to a new data volume at first boot. Replacing only an older
   pilot's OS disk does not add the receiver.
6. After employee access is working, open **Drive Console → Scanners**.
   Enter a unique machine ID and display name, choose the owning store,
   select **Canon SMB1 · isolated network** and enter the copier's
   reserved IP without a prefix. Select **Add copier**. Each copier has
   its own short share and password. Store the password in the copier's
   address book when shown. The dialog clears it on close.
7. In **Scan and Send**, select **Windows (SMB)** and use **NTLMv2**.
   Enter **Host Name** exactly as shown on the card, including the share
   (for example `\\192.168.80.1\scan25`). Leave **Folder Path** empty.
   **User Name** matches the share (here `scan25`). Enter the 14-character
   password using lowercase letters and digits. Network browsing is
   unavailable. Canon's
   [address book example](https://oip.manual.canon/USRMA-0002-zz-CS-enUS/contents/CS350_practical_scanningtheoriginalandsendingtoacomputer.html)
   shows how the fields are separated. Some firmware uses one full
   destination field. Use the full **Host Name** in that field.
8. Wait for current ClamAV definitions in **Overview**. Send a one-page
   PDF from the copier. Verify the published file on an authorized PC
   and open it in Files. If delivery fails, check the IP reservation,
   VLAN, NTLMv2 and exact fields. A browsing test alone is insufficient.
   A successful network upload still requires protection checks.

After an upgrade, existing destinations and passwords continue to work.
To switch, open **Setup and test instructions** on the existing copier.
Choose **Rotate password** for a new, easier-to-type password. This
replaces the password for both destinations immediately. Update the
copier before sending another scan. Do not enroll it twice.

Disabling access closes the copier's connections. Pausing processing
only stops publication. Enrolling, disabling, enabling or rotating a
legacy login briefly disconnects **all legacy copiers**. Make changes
between scan jobs. Recheck the queue and resend any interrupted job.

### Set up the four services

- **Scanner intake**. Allow the guest to reach the ClamAV signature service
  over HTTPS and use DNS. Look for current definitions in Management.
  In Scanners, enroll the copier for the local store. For encrypted and
  signed SMB3, use the setup card and password. The destination is
  `\\SERVER\ScanIntake\Canon-C5040` for a scanner named `Canon-C5040`.
  Follow the [separate Canon steps](#legacy-canon-copiers) for SMB1.
  The scanner account cannot
  read staff files or other drops. Check `\\SERVER\SHARE\1\Scans\Canon-C5040`
  for a store with ID 1. PDF, JPEG and TIFF files up to 50 MiB are accepted.
  Invalid or flagged uploads go to private quarantine. Inconclusive checks
  and unavailable definitions leave uploads private for retry.
- **Office previews**. Select a DOCX, PPTX or XLSX file in Files and open
  its PDF preview. The VM includes headless LibreOffice and Liberation fonts.
  Test your layouts, especially fonts and spreadsheet print areas. Inputs
  are limited to 64 MiB, rendered PDFs to 32 MiB. Keep at least 5 GiB free
  beyond working space for conversions, backups and peer copies.
- **Cross-store sync**. Provision a private HTTPS tunnel at each store with
  Cloudflare Access restricted to the paired server on `/internal/cross-store/*`.
  Enter the peer name, numeric ID and private origin. Use two different
  random 32-byte keys as 64 lowercase hexadecimal characters. Swap local
  and remote keys on the other server. Enter the Access client ID and secret
  authorized at the remote origin. Each peer may read the other entire
  local store. Employees see only their assigned stores. The verified mirror
  refreshes at startup and every five minutes. Edits belong at the owner
  store. Test a WAN outage, a reconnect and a denied employee assignment.
- **Company OneDrive**. Use an approved Microsoft application with access
  to the dedicated backup location. Supply tenant ID, application ID, secret
  value, drive ID and folder item ID. The last two are Graph identifiers,
  not sharing URLs. Sign in with Manage SmartDrive permission and choose
  **Back up this folder** in Files. New versions are captured every minute
  and verified by downloading and hashing the bytes. Check a verified
  version under Backups and restore it to private Recovery. The requesting
  manager can download the verified copy once within ten minutes.
  **Recover backup catalog** rechecks existing cloud manifests after
  a move. It pauses captures while verifying missing versions. Use a
  separate backup folder per store and review storage and transfer costs.

Use the updated SmartDrive employee Worker for remote access to catalog
recovery and verified downloads. Keep the private peer route separate.
The installer does not publish a Worker, set up external accounts, move a
Windows guest or change copier firmware. Verify the real endpoints before
retiring the old server.

### Credentials, maintenance and backups

Keep the VM folder, host storage, vTPM material and backups protected.
The data VHDX contains service credentials and is not encrypted inside the
guest. Schedule powered-off backups of that complete disk. OneDrive protects
the selected files only. Keep the original OS and data disks until a test
restore passes. Never initialize the ext4 data disk in Windows.

To connect a service later or rotate credentials, shut down the VM cleanly.
Run the helper in its protected VM folder from elevated Windows PowerShell.
Choose the service to change. An omitted service retains its settings.
The helper prompts for secrets, starts the matching VM and ejects the
temporary media. The following example changes OneDrive only.

```powershell
.\Set-DriveOSServices.ps1 -OneDrive
```

Use `-CrossStore` to update a peer, or `-RemoveOneDrive` or
`-RemoveCrossStore` to disconnect a service. Removal retains existing
private state. Changing backup destinations starts a separate local catalog.
After interrupted setup check the VM console and protected folder. Eject any
remaining Services.iso before deleting that private file. Keep Setup.json.
Workstation revocation currently disconnects SMB sessions briefly.

## Windows guest alternative

Use the server installer on a new host or guest and the client installer on a staff PC. These unsigned x64 packages are for pilot testing. Verify both SHA-256 values against SHA256SUMS.txt before use. Supply your own Windows licence, Windows Node.js runtime, company credentials and Cloudflare connector.

## 1. Create the VM

On the Store network page, select an existing external switch or choose **Create external switch on** the wired adapter connected to the store LAN. Setup names a new switch after the VM with a -LAN suffix and enables sharing with Windows. The installer checks the connection and host adapter before creating the VM. If a later step fails, the switch stays in place. Refresh and choose the existing switch on retry. Switch creation can interrupt POS and remote access. Use a local console and maintenance window. Verify the host address, network profile and register connectivity afterward.

An optional Windows kit includes Windows11.iso alongside the server executable. Keep the two together on a local drive. Setup selects the adjacent ISO automatically and checks its SHA-256 against Microsoft's Windows 11 English x64 build 26300.9457 before provisioning. You can still browse to a different trusted ISO under another filename. Keep the media in place until Windows installation is complete and the DVD has been detached in Hyper-V. The Windows licence is separate.

On the Hyper-V host, open the server installer as an administrator and choose **Windows host**. Supply the licensed Windows ISO, a new VM name and the parent folder. The default dynamic data disk is 300 decimal GB. Reserve the selected size plus 85 GiB on NTFS or ReFS.

The wizard leaves a new Generation 2 VM powered off with two virtual processors, 4 GiB RAM, Secure Boot and a virtual TPM. Preserve the VM recovery material separately. In Hyper-V Manager, start the VM and install Windows on the 80 GiB system disk. Confirm disk identities before preparing the separate new data volume. Assign the guest a unique hostname and reserved LAN address.

## 2. Install each store

Inside the guest install 64-bit Node.js 24 for all users in Program Files. Enable Microsoft Defender. Install LibreOffice if using Office previews. Run SmartDrive-Server-Setup.exe again as an administrator and choose **Windows guest**.

Enter the name, actual SmartStock store ID, share name, data location, private client subnet and the three approved HTTPS addresses. Keep the existing employee and POS services in place. Use a fresh location. The wizard creates store folders, local groups, the SMB share, scoped firewall rules, Windows services and a management shortcut. It leaves services stopped for review. Existing installations require the maintenance tools.

## 3. Connect Skeldon and Rosheall

Enable cross-store sync on each guest. Use the other store's ID, name and protected HTTPS tunnel origin. Generate two independent random 32-byte lowercase hex publishing keys in a secure password manager. Use Skeldon's local key as Rosheall's remote key and vice versa. Use the Access service credentials authorized for the other store's sync path. Keep keys on the servers.

Configure the existing Cloudflare connector, Access policies and employee Worker separately. For a same-guest connector the origin is http://127.0.0.1:4178. For a separate connector select the TLS option, enter both private IPs and select the matching protected certificate and key. The peer route is /internal/cross-store/* on the private origin. Never publish SMB. See SmartDrive/README.md for the local HTTPS routing needed during WAN outages.

Review installation.json under C:\ProgramData\SmartDrive, service permissions and the tunnel settings. Start SmartDrive using the guest management shortcut as administrator. Verify both services, employee sign-in, store assignments and sync times. Remote files appear as read-only copies in SmartDrive Web. Allow room for a full incoming copy in addition to the current snapshot.

## 4. Connect a workstation

In management, issue a one-time workstation code for the assigned store. On the staff PC sign in as the intended Windows user, connect to the LAN and open SmartDrive-Client-Setup.exe without elevation. Enter the approved SmartDrive HTTPS address without a path, an unused drive letter and the code. Codes expire after 15 minutes. Check both desktop shortcuts and reconnect after reboot.

## Acceptance and recovery

Verify a copied test file in both directions. Disconnect the WAN and check local sign-in and download. Reconnect and check catch-up, then confirm a user without the remote store assignment cannot read it. Verify service restart, storage headroom, backup and restore before moving production files. Check actual scanners separately.

If setup fails, inspect retained VM files, shares, services, enrolment records and saved credentials before retrying. Do not remove existing data. A partially redeemed workstation code may require revocation and reissue. These provisioning tools do not automatically uninstall a server or roll back infrastructure.

## Rebuild

Build the appliance first using SmartDrive/os/README.md. Pass the resulting
directory to Build.ps1 with `-AppliancePath` if it is outside SmartDrive/target/os.
Use `-IncludeApplianceKit` and an empty output directory to include the
verified ISO, both VHDXs, package inventories and host maintenance tools.

Run powershell.exe -NoProfile -File SmartDrive\installer\setup\Build.ps1 with Inno Setup 6 (iscc.exe) on PATH. The build launches each package in verification-only mode, checks the embedded files and emits both executables and their SHA-256 values under SmartDrive\target\installers. Run the isolated setup tests with powershell.exe -NoProfile -File SmartDrive\test\Setup-Wizards.ps1.
