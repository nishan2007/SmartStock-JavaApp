# SmartDrive Windows pilot

Use the server installer on a new host or guest and the client installer on a staff PC. These unsigned x64 packages are for pilot testing. Verify both SHA-256 values against SHA256SUMS.txt before use. Neither package contains a Windows licence, Node.js runtime, company credentials or a Cloudflare connector.

## 1. Create the VM

On the Store network page, select an existing external switch or choose **Create external switch on** the wired adapter connected to the store LAN. Setup names a new switch after the VM with a -LAN suffix and enables sharing with Windows. The installer checks the connection and host adapter before creating the VM. If a later step fails, the switch stays in place. Refresh and choose the existing switch on retry. Switch creation can interrupt POS and remote access. Use a local console and maintenance window. Verify the host address, network profile and register connectivity afterward.

The offline kit includes Windows11.iso alongside the server executable. Keep the two together on a local drive. Setup selects the adjacent ISO automatically and checks its SHA-256 against Microsoft's Windows 11 English x64 build 26300.9457 before provisioning. You can still browse to a different trusted ISO under another filename. Keep the media in place until Windows installation is complete and the DVD has been detached in Hyper-V. The Windows licence is separate.

On the Hyper-V host, open the server installer as an administrator and choose **Hyper-V host**. Supply the licensed Windows ISO, a new VM name and the parent folder. The default dynamic data disk is 300 decimal GB. Reserve the selected size plus 85 GiB on NTFS or ReFS.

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

Run powershell.exe -NoProfile -File SmartDrive\installer\setup\Build.ps1 with Inno Setup 6 (iscc.exe) on PATH. The build launches each package in verification-only mode, checks the embedded files and emits both executables and their SHA-256 values under SmartDrive\target\installers. Run the isolated setup tests with powershell.exe -NoProfile -File SmartDrive\test\Setup-Wizards.ps1.
