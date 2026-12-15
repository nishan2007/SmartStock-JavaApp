# SmartStock on macOS

Use the DMG for an installed Mac or the in-app update for an existing installation.
For a server built from source, use the [source installer](#install-from-source).
Always update the store server before registers and reload Deckers after the
server restarts.

## Build a Mac release

Use a local output directory outside any folder managed by a file sync provider.
Finder metadata added by those providers can invalidate a signed bundle. Each
build needs a new output directory.

```bash
export SMARTSTOCK_MAC_RELEASE_DIR="$HOME/SmartStockReleases/mac/build-$(date +%Y%m%d-%H%M%S)"
bash SmartStock/tools/package-macos-release.sh
```

Follow [packaging and publishing](../../docs/release-packaging-publishing.md)
for installed acceptance and verified publication. The output includes the
app, update ZIP, internal DMG and model migration helper. Verify their checksum
files from the release directory with `shasum -a 256 -c *.sha256`. The app
uses the build JDK's processor architecture. Check the launcher before distribution with
`file SmartStock.app/Contents/MacOS/SmartStock`.

Use the shared Maven version and build number on every platform
(`1.1.202` = `101202`). Packages exclude AI weights. Follow the
[first-upgrade instructions](../../docs/ai-model-updates.md) to preserve
older models before applying the update.

## Sign and notarize

Public distribution requires an Apple Developer ID Application identity and
notarization. Save the notary profile interactively to avoid typing credentials
in a shell command.

```bash
xcrun notarytool store-credentials SmartStockNotary

DEVELOPER_ID_APPLICATION="Developer ID Application: Your Name (TEAMID)" \
bash SmartStock/tools/notarize-macos-release.sh
```

Keep the same `SMARTSTOCK_MAC_RELEASE_DIR` in the shell. The script writes a
separate `notarized.*` directory, staples the tickets and computes new
checksums. Repeat installed acceptance and the full upload and download
verification on those bytes. If the update ZIP has already shipped, publish
only the verified installer through the installer publisher. Leave the
existing ZIP and release row unchanged.

## Install from source

Run these commands from the repository root on the target computer. The
installer uses Homebrew, Java 17 or newer and Maven. It runs the LAN boundary
and security checks and builds the app before writing connection settings.
Exit the desktop app first. Keep your store backup available during upgrades.

The installer uses the active profile. A new Mac starts in development.
To select production explicitly, set `SMARTSTOCK_ENVIRONMENT=production` on
the command. A successful selection persists for Finder and the background
service. Settings and backups are under `~/.smartstock/profiles/<profile>/`.
Development can import a previous unscoped configuration.

### Store server

```bash
SMARTSTOCK_ENVIRONMENT=production SmartStock/installer/macos/install.command server
```

The installer starts the local PostgreSQL service, creates or repairs the
database and role, and uses SmartStock’s local provisioner to apply the
baseline, ordered migrations and schema checks. This step does not perform a
cloud restore. PostgreSQL listens on loopback. Registers use the authenticated
HTTPS service on port 8443.

Fresh production installs use `smartstock` and `smartstock_server`. Development
uses `smartstock_dev` and `smartstock_dev_server`. Repair keeps the selected
database. Optional overrides are `SMARTSTOCK_DB_NAME`, `SMARTSTOCK_DB_USER`,
`SMARTSTOCK_DB_PASSWORD`, `SMARTSTOCK_DB_PORT` and `SMARTSTOCK_SYNC_INTERVAL`.
Provide any secret through a protected environment. Leaving the password unset
uses an existing credential or generates one for a new server.

The server password stays in Keychain. The profile’s `database-credentials.txt`
records the loopback URL and username. The installer writes `database.properties`,
the service launcher, and a scheduled encrypted backup for that profile.
Start the desktop with `SmartStock/target/run-smartstock-server.command`.

### Register or Remote Admin

```bash
SmartStock/installer/macos/install.command client
SMARTSTOCK_LAN_SERVER_HOST=admin.example.com SmartStock/installer/macos/install.command remote-admin
```

Choose one role on each device. Use the store's actual gateway hostname for
Remote Admin. The default HTTPS ports are 8443 for registers and 443 for
Remote Admin. Set `SMARTSTOCK_LAN_API_PORT` for a custom port. Neither mode
needs PostgreSQL or server credentials. Launch
`SmartStock/target/run-smartstock-client.command` and enroll from the welcome
screen. A register can discover its store using an administrator's temporary
phrase. Remote Admin always uses the configured gateway. Changing gateways
requires fresh enrollment and approval.

### Repair a server

Rerun the server command in the same profile without a reset. The installer
backs up the previous settings, validates the existing data schema and
rebuilds the launchers. If migration validation fails, keep the database
intact and review the reported discrepancy.

### Reset a disposable database

A reset permanently deletes the selected local database. Verify the active
profile and database name and confirm you have a restorable backup before
using the explicit reset option.

```bash
SMARTSTOCK_CONFIRM_RESET=YES SmartStock/installer/macos/install.command server --reset-local-db
```
