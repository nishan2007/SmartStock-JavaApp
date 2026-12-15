# SmartStock 1.1.202 for Apple silicon

The [Mac handoff](mac-handoff-2026-12-14.md) at `34e755f` and Windows release
479 both use build **101202**. This Mac branch includes subsequent shared
server and gateway fixes. Check the deployed code when planning a rollout.
The matching version number alone cannot confirm that a gateway has the fixes.

## Published update

SmartStock's in-app feed selects **release 480** for `mac`. It is optional.
The Windows feed still selects release 479. The Mac update uses the private
`smartstock-updates` bucket and a short-lived download URL issued by the server.
Its object key is `mac/1.1.202/<ZIP SHA-256>/smartstock-mac-1.1.202.zip`.
The public installer selection did not change.

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| `smartstock-mac-1.1.202.zip` | 170,189,970 | `cbbb5af30dcd64299481bea94b25301ec4ccc2c8b3d76e8bcdad6c45f8953cfb` |
| Internal `smartstock-mac-1.1.202.dmg` | 176,319,851 | `b06e39a14c301df77f873f4b14bb352e967234c198af67223759d432c5166c7f` |
| `smartstock-ai-model-migration.jar` | 3,311 | `d8f3d3a399029bfb0ac419e810f4468720fd5cd256c6625d1ecc9db0cf717fb1` |

The bundle has an ad hoc signature. The public installer needs Developer ID
Application signing, Apple notarization and the protected installer publisher
key. Preserve the published ZIP unchanged. Use a new build for any replacement
update with different bytes.

## Rollout

See the [Windows Remote Admin handoff](windows-remote-admin-handoff.md)
for the server fix, repeatable HTTPS checks and deployment status.

1. Verify a fresh store backup and its restore before upgrading the server.
   Leave production credentials on the server. Keep separate checkouts on
   Mac and Windows.
2. Check the app and service for legacy AI models before the first update.
   On older Macs, follow the [model migration steps](ai-model-updates.md)
   before replacing the app. Use the server account's home and actual profile.
   If the old runtime lacks `bin/java`, use a full JDK 17 or later or the
   Java executable in the verified new app at
   `Contents/runtime/Contents/Home/bin/java`. Check the helper's SHA-256 first.
3. Update the server, confirm the schema check succeeds twice, check HTTPS
   health and reload Deckers. Update registers and Studio clients afterwards.
   A schema mismatch warrants investigation. Never overwrite its fingerprint
   to make a failing check pass.
4. Deploy the matching gateway code before relying on Remote Admin store
   switching. The original gateway used an unsupported authentication source
   when switching stores. The corrected gateway rotates the session in one
   transaction and preserves the sign-in method and expiry limits.
5. Configure the remote HTTPS hostname, usually on port 443. Enroll from the
   welcome screen and approve the device in Device Management. Confirm access
   to the assigned stores, then test revocation. A different gateway requires
   new approval. Keep LAN discovery and register transfers on the store network.

## Mac operation

- Use the [Mac installer guide](../installer/macos/README.md) for initial setup
  and service repair. The in-app ZIP is for existing installations. The
  internal DMG and the public download portal have separate release steps.
- Mac login checks for a USB smart-card interface before polling. A separate
  process handles PC/SC requests. For a non-USB PC/SC reader, launch the app
  with the Java option `-Dsmartstock.mac.nfc.nonUsb=true`. Verify a real tap,
  login, logout and read-back on the target reader.
- Use **Status → AI Models** to install Fast and Best on the server. Keep
  model files in the active profile. For local OCR, follow the
  [Mac Tesseract setup](ai-model-updates.md).
- For a failed app replacement, retain the previous bundle and the profile.
  Restoring the app does not undo database migrations. Use a verified backup
  and the store recovery procedure if a data restore is necessary.

## Verification

Tested on Apple silicon with macOS 27.3 and JDK 17.0.19. The default Maven
suite reported 1,840 tests, including 284 skipped. Additional database, Swing,
OCR, model and large-file runs brought coverage to 1,834 distinct passing
cases and 24 skipped. The additional runs include 18 cases discovered only
with the optional fixtures. SmartStudio passed 473 tests with 19 skipped,
SmartDrive passed 63 with 3 skipped, and all 181 update and Worker tests and
84 website tests passed.

- Verified signatures and permissions for the original app, the extracted
  ZIP and a DMG installation in an isolated Applications directory. Launched
  the native app, tested a disposable Keychain entry, forced an NFC helper
  failure and checked recovery. A copy of 1.0.79 upgraded, rolled back and
  upgraded again while retaining its test profile and both models.
- Exercised approval, PIN login, store selection and switching, session
  invalidation, role changes, revocation and physical-operation denials over
  loopback HTTPS. Used isolated gateways and PostgreSQL 17 and 18. Tested the
  graphical login and store switch with synthetic employees and stores.
- Restored a verified synthetic PostgreSQL 17 backup, checked inventory and
  ran the upgrade twice. The second run made no schema changes. Preparing
  the old fixture required deferring two print add-on table definitions until
  their referenced keys existed. A clean PostgreSQL 18 installation and a
  repair preserved the selected profile. The cloud schema rehearsal used
  local stand-ins for Auth and Storage.
- Verified the hosted model catalogue, downloaded Fast and Best through
  Remote Admin, compared the bytes and ran offline inference with the bundled
  Java runtime. Reopened a 5,348,562,759-byte ZIP64 artwork file with a 384 MiB
  heap.
- Verified the R2 object by full downloads, byte comparison, size and SHA-256
  before publishing. Read back the live release and checked the Mac and
  Windows selections. An isolated gateway using the returned release record
  and a local feed fixture rejected an unlisted path and served a signed link
  to the identical hosted ZIP.

No live store migration, gateway deployment, production register transaction
or service restart was performed. Installation checks simulated elevation
and launchd registration. Check the deployed gateway, Windows services, real
printers, drawer, NFC hardware, mobile devices and store backup procedures
separately before a store-wide rollout.
