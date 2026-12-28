# SmartDrive OS pilot

Start with [Windows server setup](../installer/setup/SETUP.md). The unsigned
server executable contains the two VHDX files. It needs an x64 Hyper-V host,
administrator access, a connected external switch or wired adapter, DHCP,
local storage and the store's existing HTTPS connector and SmartStock employee
service. It never imports an existing Windows guest or reformats a host disk.

## Boot media

| File | Purpose |
| --- | --- |
| SmartDrive-OS.vhdx | 512 MiB dynamic GPT system disk for a Generation 2 VM. Use a new copy per VM. |
| SmartDrive-OS.iso | Bootable x86-64 UEFI live DVD with the same operating system. Leave it attached when using it as the boot device. |
| SmartDrive-Data.vhdx | Blank 1 GiB dynamic ext4 template. Expand a new copy to the desired capacity before first boot. |
| Setup.iso | Generated per installation by Windows. Carries the store settings only. Do not distribute it with the reusable media. |
| Services.iso | Created only for integration settings. Contains secrets. Keep it in the protected staging area until ejected and deleted. |

The immutable application and system files unpack into memory. The guest
needs no desktop or package install. It uses Alpine 3.24 userspace, Debian's
signed shim, GRUB and amd64 kernel, Node 24 and Samba. Keep all boot media
under administrator control. Firmware signature checks cover the boot binaries
and kernel. They do not authenticate the custom initramfs or the store DVD.
Verify hashes from a trusted build before use.

The web process runs without root privileges. It reads staff files and can
publish into the dedicated Scans tree. It requests workstation and scanner
operations over a private IPC channel. The staff Samba instance requires
SMB3 encryption and signing. The optional, separate Canon receiver is
described below. The private service
state includes the per-installation file identity key, TLS private key,
enrollment records, audit records, cloud credentials, mirror and backup state
and Samba databases. These are outside
the employee share. The data disk is **not encrypted by the guest**. Protect
the host volume, VM files and backups, including the VM's recovery material.

## Manual boot with the ISO

For an isolated UEFI test use a VM with 2 vCPUs, 2 GiB RAM, one LAN NIC,
the SmartDrive OS DVD, a second DVD for setup and a fresh expanded copy of
the data template. Set the first DVD as the boot device. Use the Microsoft
UEFI Certificate Authority template on Hyper-V. Do not attach production
disks to a test VM. The ISO runs the appliance directly and does not install
an OS onto an arbitrary disk.

For the data volume on a manual Linux installation, prepare a dedicated
empty ext4 filesystem offline, sized in advance. Label it `SMARTDRIVE` and
create the empty file `.smartdrive-volume-v1` at its root. Omit
`.expand-once` on manually prepared filesystems. The guest refuses missing
or ambiguous labels and checks the marker on a read-only mount. Automatic
growth applies to the marked blank template on first use only. Manual ISO
use requires compatible storage and NIC drivers. Physical hardware has not
been qualified.

For manual setup create a UTF-8 file named `DRIVE.JSN` using the following
structure. Replace all sample values. Use private addresses, canonical
HTTPS origins, and a unique DNS-compatible server name (15 characters or
fewer). Never put credentials on this DVD.

```json
{
  "version": 1,
  "server": "DriveTest",
  "share": "Drive",
  "store": "1",
  "name": "Sample",
  "network": "10.0.2.0/24",
  "connector": "10.0.2.2",
  "publicOrigin": "https://drive.example.test",
  "employeeOrigin": "https://employees.example.test",
  "employeeServer": "https://stock.example.test"
}
```

```sh
xorriso -as mkisofs -V SDSETUP -o Setup.iso DRIVE.JSN
```

The guest saves the settings on the data volume. A different setup DVD
will be rejected. The setup DVD can be ejected after a successful first
boot. The console shows the DHCP address and SHA-256 of the generated
certificate. Follow the connector and enrollment steps in SETUP.md. On a
Windows connector, copy the certificate helper from the VM folder or
`SmartDrive/tools/Export-DriveOriginCertificate.ps1`.

## Optional isolated Canon receiver

The normal setup uses one staff NIC with no SMB1 listener. Follow the
[Canon setup steps](../installer/setup/SETUP.md#legacy-canon-copiers) for
the physical network and copier. On a **new** manually configured
two-NIC guest, add this property to the setup object before creating the
DVD. Replace the sample addresses with the actual static unicast MACs of
the VM adapters and an unused host IP and prefix on the isolated network.

```json
"copier": {
  "staffMac": "020000000201",
  "mac": "020000000301",
  "receiver": "10.0.3.15/24"
}
```

The Windows wizard creates both identities automatically. Retain them
when restoring a VM. A different setup DVD, unknown adapter or overlapping
network stops startup. The guest checks MACs before staff DHCP and checks
the leased subnet before starting services. Keep the network switch and
VLAN assignment under administrator control. MAC matching cannot detect
a physically mispatched cable.

The second NIC enters its own Linux network namespace. It has no default
gateway, DHCP, IPv6 or forwarding. The firewall starts closed. When at
least one legacy copier is enabled, a separate Samba process runs in
a restricted filesystem with its own accounts, credential database and
private incoming folders. It cannot see staff shares, the employee API's
state or cloud credentials. The listener accepts NT1 on TCP 445 and 139
from enabled source addresses only. Every hidden share requires its own
exact source IP and account. Use NTLMv2. SMB1 provides no transport
encryption. Do not route this network, share it with the Windows host or
enable SMB1 on other computers. The address allowlist supplements physical
isolation and credentials. It cannot authenticate a device on its own.

Access changes stop the isolated listener, update the account database,
check the new configuration and re-open the firewall after both ports
are listening on the selected receiver. This briefly closes all legacy
copier sessions. If the receiver fails, review its status in Drive Console
and the VM console. Keep the original setup and data volume together.

## Restricted LAN pilot

This optional test configuration is for an administrator who has explicitly
approved testing legacy scanners on a shared LAN. Use synthetic pages only.
SMB1 traffic is unencrypted. IP rules cannot protect against eavesdropping
or source spoofing on a shared switch. Use a dedicated copier network for
production. The standard wizard and static `receiver` setting continue to
reject overlapping networks.

For a fresh pilot, call `Get-DriveRestrictedPilotPlan` from
`SmartDrive-OS.ps1` with the new installation seed, existing untagged
external switch, LAN DHCP server IP and an array of individually approved
copier IPv4 addresses. Pass that plan to `Initialize-DriveAppliance` as
`-CopierPlan`. Use the preflight, image manifest and setup inputs from the
normal installation. Never retrofit a second NIC by editing a bound setup
DVD. This mode requires the host connector and DHCP server to be separate
hosts on the same private IPv4 network with a prefix of at least 16.

The installer sets two static MAC addresses and verifies Hyper-V extended
ACLs before first boot. The scanner adapter only permits DHCP with the
specified server and TCP 139/445 with the approved copier addresses.
The guest ignores scanner DHCP routes and DNS settings. It checks the
server and subnet, disables forwarding and IPv6, and only permits traffic
from enabled copier accounts. The receiver has no SMB listener before
enrollment. Keep SMB1 disabled on Windows and on the staff share.

Verify both leases on the console, reserve them against the correct MAC
addresses, and reserve the connector and copier IPs. In Drive Console,
choose **Canon SMB1 · restricted LAN pilot** for each confirmed legacy
copier. Use its own reserved address. Enter the full **Host Name** on
the setup card (for example `\\DRIVETEST-SCAN\scan25`) and leave **Folder
Path** blank. The share name doubles as the **User Name** (`scan25` in
this example). Always use the exact value on the card, since the number
can differ from the last part of the copier IP on larger subnets.

The restricted pilot advertises its receiver name through DHCP. Confirm
that the copier's DNS server resolves it to the receiver lease. If name
lookup fails, expand **If the copier cannot find the name** on the login
card and enter the complete IP path shown there.
Never send a scan to the staff IP. If the receiver lease changes, verify
DNS and update any numeric destinations before retrying. If a copier IP
changes, verify its identity and review both the Hyper-V rules and the
enrollment before permitting traffic from a replacement address.

Previously configured share and folder combinations still work after an
upgrade. **Rotate password** replaces the password on both paths without
creating another account. The one-time Canon password uses 14 lowercase
letters and digits without `0`, `1`, `i`, `l` or `o`. Update the copier
between jobs. Rotation briefly disconnects all legacy copiers.

## Appliance services

The [server setup guide](../installer/setup/SETUP.md#set-up-the-four-services)
has the operator steps for enrollment, pairing a store and configuring
OneDrive. A Windows guest is unnecessary for these four services.

- **Scanner intake** uses the hidden `ScanIntake` share on SMB3 or a
  dedicated short share on the optional Canon receiver. Each random copier
  login is confined to its own private drop tree. Processing runs every
  ten seconds. Two unchanged observations precede the private rename.
  The supervisor checks for a surviving Samba handle. The worker copies
  a closed, single-link input and checks size, format and malware before
  linking a clean copy into the local store. Staff can read the published
  copy. Scanners cannot browse it. Pausing processing and disabling login
  are separate controls. Rotation and disabling disconnect intake sessions.
- **Protection** uses official ClamAV definitions under `state/clamav`.
  The dedicated updater checks at boot and every six hours, retrying in an
  hour after failure. Allow DNS and HTTPS to the ClamAV update service.
  Publication waits for main, bytecode and daily definitions. A daily
  database older than seven days stops publication. The scanner and
  updater share a lock to avoid loading two databases in a 2 GiB VM.
  Quarantine stays under `state/web/scanners/<id>/quarantine`. Investigate
  it offline with the VM shut down. Monitor capacity and never move unchecked
  files into the share.
- **Office** uses a read-only SquashFS runtime and private LibreOffice
  profiles with macro security set to Very High. Each preview or malware
  check runs in a separate bubblewrap sandbox with no network, staff tree
  or service secrets. Conversion and scanning are serialized. The PDF cache
  has a 1 GiB budget. DOCX, PPTX and XLSX previews preserve the source files.
- **Remote services** are optional. A paired server receives the full
  locally owned store. The inbound mirror is private and read-only to
  authorized employees. OneDrive captures selected local folders only.
  The backup worker indexes the catalog once per selected folder. On ext4
  it remembers each checked version's inode, size, modification time and
  change time in memory. After a reboot it rechecks file contents. Changed
  files are copied and hashed before upload, then downloaded and verified
  against the original size and digest.
  Changing the backup target, tenant or application isolates the catalog
  and upload queue. Rotating the same application's secret preserves them.
  Recovery copies and metadata reside outside SMB in
  `state/web/onedrive/<destination>/recovery`. Existing Windows alternate
  stream identity metadata remains in the restored JSON manifest. Linux
  downloads contain the file bytes only.

For manual boot with remote services, add a fresh 32-character lowercase
hexadecimal `servicesId` to the store settings. In a restricted private
workspace create an additional ISO 9660 DVD with volume label `SDAUTH` and
a UTF-8 `OPTIONS.JSN` file. Keep the following structure. Use JSON `null`
for each unused service. Replace the placeholders with values from your
approved provisioning process. Never save production values in source control.

```json
{
  "version": 1,
  "server": "DriveTest",
  "store": "1",
  "servicesId": "<same ID as DRIVE.JSN>",
  "sync": {
    "store": "2", "name": "Remote", "origin": "https://peer.example.test",
    "publish": "<local key>", "token": "<peer key>",
    "clientId": "<Access client ID>", "clientSecret": "<Access secret>"
  },
  "oneDrive": {
    "tenantId": "<tenant>", "clientId": "<application>", "clientSecret": "<secret value>",
    "driveId": "<drive>", "folderId": "<folder item>"
  }
}
```

The guest validates the binding, persists the configuration as root-only
`state/services.json` and unmounts the private DVD before readiness.
Eject and remove private media after setup. The host setup uses
[Add-VMDvdDrive](https://learn.microsoft.com/en-us/powershell/module/hyper-v/add-vmdvddrive)
and [Set-VMDvdDrive](https://learn.microsoft.com/en-us/powershell/module/hyper-v/set-vmdvddrive)
to attach and eject the media automatically. Never put secrets in `DRIVE.JSN`.

## Operation and recovery

- Check a real client upload and download, manager authorization, revocation,
  DNS, DHCP reservation, HTTPS routing, WAN outage behavior and restart on
  the target network before any cutover. Revoking a workstation currently
  restarts both services and disconnects all SMB sessions briefly.
- Schedule powered-off backups of the entire data disk independently of
  application media. Check restores on an isolated network. Do not initialize
  the Linux filesystem in Windows. Never use the blank template as a recovery
  image for a populated disk.
- To update the pilot, rebuild and verify complete media, test a backup
  clone, shut down, retain the prior boot disk, and replace only the boot
  medium with the verified build. Test the new version before resuming
  service. Keep matching data backups for rollback. There is no in-place
  unattended guest patching. Selected-folder backup excludes system state.
- For a previous SmartDrive OS pilot, retain the original setup DVD and
  populated data VHDX. Test on a backed-up copy first. Replace just the
  system VHDX while powered off. Copy the original `DRIVE.JSN` from Setup.iso
  into the protected VM folder as `Setup.json` if missing. Copy both
  `SmartDrive-OS.ps1` and `Set-DriveOSServices.ps1` from this kit there.
  Use the service helper to set up the desired integrations. A previous OS
  store without `servicesId` uses its original server and store binding.
- The origin certificate lasts 825 days. Schedule a maintenance window
  before expiry. With a tested backup and a powered-off appliance, archive
  the private `state/tls.pem` outside the mounted volume using a trusted
  Linux maintenance environment. Retain `state/tls.key`. Next boot issues
  a new certificate. Verify the new console fingerprint and update the
  connector trust bundle. Do not disable TLS verification.
- Windows-specific migration tooling, NTFS alternate streams and Studio
  bridge provisioning remain separate workflows. Do not attach a populated
  Windows data disk as the SmartDrive OS data template. A Windows migration
  needs a separate, verified file and identity transfer and new enrollments.

## Rebuild and verify

Use a disposable x86-64 Alpine 3.23–3.25 builder as root, with signed main and
community repositories, a Linux scratch filesystem, a checkout at the
repository root and enough space for temporary files. Run from SmartDrive.
Use an empty output directory. The builder never attaches a host disk.

The base uses Alpine 3.24 main for Node 24. LibreOffice and ClamAV use
a separate Alpine 3.25 filesystem with its own libraries from main and
community. Check [Alpine branch support](https://alpinelinux.org/releases/)
before rebuilding. Refresh both roots for security updates.

```sh
apk add --no-cache bash binutils ca-certificates cpio curl dosfstools \
  e2fsprogs e2fsprogs-extra kmod mtools qemu-img sbsigntool sgdisk \
  squashfs-tools xorriso xz zstd
bash os/build.sh target/os

apk add --no-cache jq nodejs openssl qemu-system-x86_64 samba-client zip poppler-utils
bash os/test-boot.sh target/os
SD_TEST_COPIERS=pilot bash os/test-boot.sh target/os
SD_SIGNATURES=/path/to/current/clamav bash os/test-services.sh target/os
SD_TEST_COPIERS=1 bash os/test-boot.sh target/os
SD_TEST_COPIERS=1 SD_SIGNATURES=/path/to/current/clamav bash os/test-services.sh target/os
```

The build reads the shared version from SmartStock/pom.xml. It records
base and sandbox Alpine package versions and SHA-256 digests alongside
the images. Rebuilding with a new empty `SD_CACHE` refreshes the runtime.
Use a trusted root-controlled cache. Keep it outside the output directory.
The kernel and bootloader hashes in debian.sha256 come from Debian
trixie and trixie-security amd64 package indices. Refresh them together
from signed InRelease metadata before a new release. Review Alpine package
versions and include the applicable notices and corresponding sources before
any redistribution. Keep generated artifacts and private media out of Git.

The smoke test uses TCG with Microsoft-enrolled OVMF, loopback-only port
forwards 14178 and 14445, an isolated temporary disk and synthetic store
data. It boots the ISO, verifies first boot and storage, starts the VHDX
without the setup DVD, exercises HTTPS and encrypted SMB and checks data
after a further restart. Set `SD_TEST_SEED` to the absolute path of a
Windows-generated DVD with the sample values to verify Windows IMAPI
interoperability. When testing remote services, also set `SD_TEST_AUTH` to
the matching private DVD with synthetic credentials. Enrollment starts
with an offline synthetic issue record instead of a real employee login.

The service test uses a second disposable VM with 2 GiB RAM and loopback
ports 15178 and 15445. It extracts the guest kernel and initramfs from the
built ISO and appends a test-only HTTP fixture for SmartStock and Microsoft.
A second SmartDrive server listens on a temporary loopback port. The test
routes the synthetic peer origin to that server through QEMU using BusyBox
`nc`. The two servers exchange files over HTTPS, with certificate verification
in both directions. The fixture checks Access headers locally. No test identities,
test routes or remote fixtures are included in release media. Supply current
official `daily`, `main` and
`bytecode` ClamAV databases from a trusted FreshClam installation via
`SD_SIGNATURES`. The test stages them on its temporary data disk and adds
a harmless detection signature. Outbound networking stays blocked, so the
guest's attempted signature refresh can log a DNS failure. The test verifies
encrypted SMB uploads, isolation, actual PDF contents, scanner publication,
quarantine, peer sync, upload verification, catalog recovery, restore and
a reboot without the peer or either configuration DVD. The last verified
mirror must stay readable during the outage. It does not test Secure Boot.
The separate OVMF smoke test verifies Secure Boot on the unmodified images.

Set `SD_TEST_COPIERS=1` for the two-adapter variant, using the sample MACs
and address above with any Windows-generated test media. The copier NIC
enumerates first. The service test adds loopback forwards 16445, 16139
and 16178. It checks SMB1 delivery and denial cases, encrypted staff SMB3,
credential changes, private quarantine, verified scan publication, a peer
copy, simulated OneDrive backup and restore, a reboot without either DVD
and a final boot with the wrong MAC. The one-NIC service test covers
Office previews and the full remote-service workflow. Run both variants.
These tests cannot establish the physical copier's firmware capabilities
or the actual switch configuration.

To exercise an upgrade, set `SD_UPGRADE_FROM` to the previous image
directory alongside `SD_TEST_COPIERS=1` for `os/test-services.sh`. The test
enrolls a copier on the prior OS, boots the new OS on the same disposable
data disk, verifies both login formats, then rotates the password.

On Windows with Inno Setup 6 on PATH, copy the complete output folder to
SmartDrive/target/os or use `-AppliancePath` to point to it. From SmartDrive:

```powershell
powershell.exe -NoProfile -File test\Appliance-Provisioning.ps1
powershell.exe -NoProfile -File test\Appliance-Services.ps1
powershell.exe -NoProfile -File test\Setup-Wizards.ps1
powershell.exe -NoProfile -File installer\setup\Build.ps1 -IncludeApplianceKit -Output target\appliance-installers
```

The Windows fixtures use mock Hyper-V commands and real setup DVD creation.
The build verifies embedded payloads without provisioning. A real installation
on a separate test host, including shutdown, heartbeat and external switch
behavior, is still required for deployment acceptance.
