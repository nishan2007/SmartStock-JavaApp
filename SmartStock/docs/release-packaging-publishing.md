# SmartStock packaging and publishing

`pom.xml` is the shared SmartStock version source. Windows and macOS use the
same version and commit. Build numbers use `major * 100000 + minor * 1000 + patch`:
SmartStock **1.1.1** is build **101001**. SmartStudio has its own version/channel;
when rebuilding it, use the current SmartStock client dependency.

## Prepare an application release

From the repository root, inspect Git status and preserve unrelated changes.
Update the Maven version and matching `SmartStock/release-notes-<version>.txt`.
Run Maven tests, the repository security check, and the whitespace check.

On Windows, build the standard all-in-one installer and updater ZIP without
publication:

```powershell
./SmartStock/tools/package-windows-release.ps1 -OutputDirectory ./SmartStock/target/release-windows-1.1.1
node SmartStock/tools/verify-app-update.mjs SmartStock/target/release-windows-1.1.1/smartstock-windows-1.1.1.zip 1.1.1
```

Use `-UpdateOnly` for an update ZIP only. Use `-RegisterOnly` when a separate
register installer is needed; build it in a separate output directory so the
exact standard release artifacts and checksums remain intact. The normal
all-in-one installer also supports register setup. Neither build installs or
updates the running store.

### Faster Windows update releases

From the repository root, use a checkout prepared for the release and an
isolated Windows app fixture running the previous release:

```powershell
./SmartStock/tools/release-windows-update.ps1 -AcceptanceFixture C:/ReleaseFixtures/SmartStock -ArchiveDirectory D:/SmartStockReleases -Publish
```

The fixture is a disposable native SmartStock app directory containing
`SmartStock.exe`, `app`, and `runtime`. Prepare it from a verified installation
of the previous release. Keep its JAR, dependencies, and both launcher configs
in sync. Each run copies the fixture and launches against a fresh Development
profile. The fixture can be reused for retries of the same version.

The script creates a unique run under `%LOCALAPPDATA%/SmartStock/release-runs`.
Pass `-WorkRoot` to choose another fast local drive. Pinned DirectML downloads
are reused from `%LOCALAPPDATA%/SmartStock/release-cache/directml`, with SHA-256
checks on reuse. Maven packages and runs Java tests once while the browser
tests run alongside it. With `-ArchiveDirectory`, the tool copies the accepted
ZIP and model migration bridge with their sidecars to a new versioned directory
after acceptance, then checks the copied files against the originals. Local
artifacts and logs remain available under the run directory.

With `-Publish`, the hosted catalogue check and exact ZIP upload and download
verification run alongside the isolated Windows update, native launch, and
rollback checks. The release row is created after both checks pass. A failed
acceptance can leave a staged, unlisted ZIP. Omit `-Publish` for a local-only
acceptance run. This workflow covers the Windows updater and desktop launch.
Live server, store hardware, and platform-specific checks still apply.

### Local Windows disk usage

After verified publication, the Windows publisher tracks update ZIPs and
SmartStudio update EXEs separately under `%LOCALAPPDATA%/SmartStock/release-retention`.
Use the default `release-runs` root and a separate output folder per version.
The publisher keeps the two highest recorded versions per app. It checks the
package hashes before removing older recorded packages and generated binaries
in their dedicated build and test directories. Logs and sidecars remain.
If a retained package changes or goes missing, inspect the warning before
the next release. Cleanup failures do not undo a successful publication.

This applies to managed local release runs and recognized scratch paths only.
Custom archives, hosted downloads, installed apps, macOS packages, unpublished
builds and unrecorded packages are outside automatic cleanup. Keep any long-term
copies outside the working folders using `-ArchiveDirectory`.

On macOS, run `bash SmartStock/tools/package-macos-release.sh`. Inspect the app
bundle, update ZIP, and DMG. Build/install validation must take place on macOS;
a Windows build or Bash syntax check does not validate a Mac release. If signing
or notarization changes artifact bytes, verify and publish those final bytes.
The [Mac installer guide](../installer/macos/README.md) describes
`SMARTSTOCK_MAC_RELEASE_DIR` and the separate signed output. The default build
uses ad hoc signing for internal use. Public installers need Developer ID
signing and Apple notarization. Check the processor architecture, run the
installed app, and verify both upgrade and rollback against a disposable
copy of the previous installation.

Every application update/installer excludes `.onnx` model weights, retains the
ONNX runtime and licences, and uses persistent profile models. All packaging
entrypoints enforce the split. The historical catalog/photo-review patch
packagers are retired. The generic Bash register packager follows the same
split and build-number convention; prefer native packaging for distribution.

Package output includes `smartstock-ai-model-migration.jar`. Save its SHA-256
alongside the exact release artifacts and distribute it to older Macs before
their first model-free upgrade. Follow [AI model migration](ai-model-updates.md).

Test the installed app and service in an isolated profile, including model
migration, independent Fast/Best installation, offline processing, administrator
enforcement, update and rollback. Verify relevant database and hardware flows
separately. Record outstanding checks instead of treating a successful build as
proof of an installed release.

When testing an Inno Setup updater with an isolated `/DIR`, preserve and restore
the existing desktop and Start Menu shortcuts and verify their targets afterward.
`/NOICONS` does not prevent every existing shortcut from being refreshed to the
isolated path. Keep the live application files and service configuration untouched.

An elevated Windows install in Program Files also provisions `SmartStockDeviceAutoLaunch`.
In **Admin → Device Management**, select an approved Windows device, enable **Open SmartStock at Windows sign-in and 7:00 AM**, and save its access settings.
The option starts off. The task runs at Windows sign-in and at 7:00 AM local computer time in an interactive Windows session.
Each run checks the current device permission with the store server before opening Welcome.
For installed acceptance, verify both triggers with an approved standard Windows user, then disable and block the device and confirm scheduled launches leave Welcome closed.

## Publish models separately

For the initial split, first deploy the updated **installer portal** Worker
with its existing protected operator key; its multipart routes now accept private
model objects. Its public installer selection remains independent. The existing
signed **update-download** Worker needs no change for model downloads.

Stage models outside application input, then publish them separately:

```powershell
./SmartStock/tools/stage-studio-models.ps1 -Destination ./SmartStock/target/release-ai-models
./SmartStock/tools/publish-studio-models-windows.ps1 -ModelDirectory ./SmartStock/target/release-ai-models
```

On macOS use the Bash staging tool and `node SmartStock/tools/publish-studio-models.mjs
SmartStock/src/models/catalogue-v1.json <model-directory>`. Supply the existing
protected `SMARTSTOCK_INSTALLER_PUBLISH_KEY` only in the operator environment.
Windows reuses its encrypted `installer-publish-key.dpapi`. Both platforms also
need the update Worker's local Wrangler dependency and authenticated Cloudflare
operator access for object verification and small catalogue publication.

Wrangler object uploads are capped at 300 MiB in the currently installed tool.
Fast can use that path; Best uses the existing protected multipart uploader.
The model publisher downloads and verifies all referenced model objects before
publishing the immutable catalogue snapshot and live catalogue. It reuses valid
remote objects. For a later model-only release, change its catalogue entry and
supply the changed file; no SmartStock app version bump is needed while its
inference compatibility contract remains supported.

Models, signing secrets, DPAPI files and verification downloads never belong in
Git. Application publishing must not stage or upload model weights.

## Publish the prepared application

Publication is a separate action after installed-app acceptance. The publishing
tools verify archive layout, matching app version, model-free content, runtime/
licences, model-management/migration support, and the hosted catalogue snapshot.
They then retain the existing full download/size/SHA-256 verification before
creating app-release metadata or changing the selected installer. Missing model
hosting blocks app publication; an app publisher never publishes models for you.
The catalogue readiness check transfers only catalogue JSON, not the large models.
The model publisher verifies complete model bytes; runtime downloads verify them
again before activation. Still test real administrator downloads before rollout.

For prebuilt Windows 1.1.1, from `SmartStock`:

```powershell
./tools/publish-r2-update-windows.ps1 -Artifact target/release-windows-1.1.1/smartstock-windows-1.1.1.zip -Version 1.1.1 -BuildNumber 101001 -ReleaseNotes release-notes-1.1.1.txt -Installer target/release-windows-1.1.1/smartstock-windows-setup-1.1.1.exe
```

Alternatively, `package-windows-release.ps1 -Publish` builds and publishes when
publication is explicitly requested. Use the protected production publisher
configuration. macOS uses `publish-r2-update.sh <zip> 1.1.1 101001 mac <notes> <dmg>`
with the operator's protected configuration.

To separate R2 staging from feed publication on macOS, run the following
from the repository root with the accepted release directory selected.

```sh
bash SmartStock/tools/publish-r2-update.sh --stage-only \
  "$SMARTSTOCK_MAC_RELEASE_DIR/smartstock-mac-1.1.202.zip" \
  1.1.202 101202 mac SmartStock/release-notes-1.1.202-mac.txt
```

This verifies the hosted catalogue, uploads a content-addressed ZIP, downloads
the entire object and checks byte equality, size and SHA-256. The last line of
output proposes metadata. Staging leaves both the update feed and portal
unchanged. An authorized release operator can verify the exact object through
the signed download service and publish the matching Mac row using a protected
database connection. Check for an existing or newer build first. Read the row
back and check the app's platform and version selection after publication.

Verify published metadata against exact size, SHA-256, version, build and object
path. The app ZIP and permanent first-install selection are separate publications.
If installer publication fails after the app row succeeds, retry only the
installer publisher. Never rebuild different bytes under a published version.

### Latest-only hosted downloads

The repository's verified Windows publisher and full Bash publisher retire older
SmartStock or SmartStudio update rows for the same product and platform after
the verified replacement is published. They keep the metadata as unpublished
history, confirm there are no remaining published references, then remove the
superseded objects from R2. The production SmartStock installer CLI separately
checks the selected manifest before removing older installers for that platform.
Models, register setup and separately pinned SmartStudio setup are independent.
Local build retention is unchanged. Old hosted links stop working after cleanup.

Use the release operator's existing Wrangler login with the update-download
Worker dependencies installed, or configure CLOUDFLARE_ACCOUNT_ID and
CLOUDFLARE_API_TOKEN for R2 object read and write. Keep credentials off registers.
If cleanup fails after publication, check the live selection before retrying.
The next successful run also checks orphaned objects from retired update rows.
Do not publish the same version again just to repeat cleanup.

Stage-only uploads and manual SQL or dashboard changes do not invoke the hooks.
For a manually published update, after full verification and readback, pass the
verified single release JSON object on stdin to
`node SmartStock/tools/hosted-release-retention.mjs` with the same protected
publisher environment. Keep first-install packages available independently.

Update the store server first, then registers. Publishing does not update or
restart running installations.
