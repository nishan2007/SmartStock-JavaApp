# Windows LAN support

## Managed enrollment and assignment

Update the store server to a build with managed LAN support. From a Windows
SmartStock session paired with that server, open **Device Management → LAN Support
→ Export Store Enrollment** and enter the store server's private IPv4 address.
The file contains the verified HTTPS certificate fingerprint and endpoint.
Export it once for the store and distribute it through your trusted deployment
process.

For the first managed installation or upgrade on each device, pass that file to
the elevated Windows installer. The same installer command can run on all PCs
at the store. Use the fully qualified path to the enrollment file.

```powershell
.\SmartStock-Setup.exe '/LanSupportEnrollment=C:\Deployment\smartstock-lan-enrollment.json'
```

Once the regular SmartStock device is paired and approved, opening SmartStock
links the protected Windows enrollment to that device record. The background
helper obtains the device's current IPv4 address from its connection to the
store server. After the first enrollment, regular app updates reuse the
configured helper. An elevated installer upgrade also refreshes the helper.

1. On the chosen maintenance PC, sign into SmartStock with Device Management
   permission. Open that PC's **LAN Support** dialog and select **Register This
   PC**. SmartStock creates a key for the current Windows user.
2. On each target device record, select that PC in **Maintenance PC** and save.
   The target opens LAN SSH on the next successful Windows policy check. Leave
   the target and the maintenance PC on the same trusted IPv4 subnet.
3. The maintenance PC refreshes its assigned targets while paired SmartStock is
   running. Use the connection tool from the repository, or the installed copy
   under SmartStock's **update-service** directory, to connect by name or ID.

```powershell
.\SmartStock\tools\connect-lan-support.ps1 -Device "Front Register" -Test
```

Choosing **None**, blocking a device, or removing a maintenance key closes access
the next time the target's Windows helper checks policy. The helper runs at
Windows startup and approximately once per minute. It closes its listener when
the store policy cannot be verified. The support account is a standard Windows
user, so administrators can separately grant access to specific diagnostic logs
when required. Existing independent OpenSSH configurations require review before
managed support can provision them.

## Manual setup

The **Manual Setup** action is available from the **LAN Support** dialog. A manual
connection profile is keyed by its SmartStock device ID and saved
under the maintenance Windows user's profile. It records the device and store
names at the time of saving, LAN addresses, support account and verified device
host public key. If a device is renamed or moved, open its profile and save it
again. The device ID remains available for exact lookup. Cloudflare is unnecessary
for this workflow.

### One-time setup

1. On the maintenance PC, generate a dedicated Ed25519 operator key. Reserve the
   IPv4 addresses of the maintenance PC and the device on the same store subnet.
   Keep the private key under the maintenance Windows user's account. For
   passphrase-protected keys, unlock the key in the Windows SSH agent when signing
   in for maintenance.

   ```powershell
   ssh-keygen -t ed25519 -f "$env:USERPROFILE\.ssh\smartstock_lan_support"
   ssh-add "$env:USERPROFILE\.ssh\smartstock_lan_support"
   ```

2. Select the approved device in **Device Management → LAN Support** and use
   **Export Windows Setup**. Transfer the script and only the operator's `.pub`
   key file to the target device. An administrator runs the script there once
   with an enabled local standard Windows support account. Grant that account
   read access to the SmartStock logs needed for the pilot. OpenSSH is installed
   as a Windows feature if necessary.

   ```powershell
   .\install-lan-support.ps1 -DeviceAddress 192.168.1.20 -MaintenanceAddress 192.168.1.10 -SupportUser stocksupport -OperatorPublicKeyFile .\smartstock_lan_support.pub
   ```

3. Confirm the device's identity in person or through a trusted channel and copy
   the host public key emitted by setup into its **LAN Support** dialog on the
   maintenance PC. Save the other connection details alongside it.

Use a device with an unused Windows OpenSSH service for the first pilot. Setup
preserves existing SSH configurations, including SmartStock's Cloudflare
loopback setup. A device already using OpenSSH needs its configuration reviewed
before LAN support can be added.

### Connect and diagnose

From the SmartStock repository on the maintenance PC:

```powershell
.\SmartStock\tools\connect-lan-support.ps1 -Device "Front Register" -Test
.\SmartStock\tools\connect-lan-support.ps1 -Device "Front Register"
.\SmartStock\tools\connect-lan-support.ps1 -Device "Front Register" -Command "hostname"
```

The connection ID is available in the dialog and can be used in place of a name.
Supply `-Store` if more than one saved device has the same name. Codex can run
the same command while working from this Windows maintenance PC under the
enrolled user. A successful `-Test` verifies authentication and remote command
execution. SSH provides access to the Windows shell under the support account.

OpenSSH starts with Windows. It listens on TCP 22222 on the selected LAN
address and requires the approved key, account and source IPv4 address. Verify
access after restarting the target, denial from a second maintenance source,
rejection of unapproved keys, and a host-key mismatch. Also check that the
support account can read the intended application logs.

Run `install-lan-support.ps1 -Disable` as administrator on the device to stop
and disable the SSH service and remove its LAN rule. Run the same setup command
with a replacement public key to rotate operator access. To revoke an operator
who already has an open session, terminate that Windows session as well.
Removing the saved profile in Device Management removes it from the maintenance
PC. Device access is enforced by Windows.
