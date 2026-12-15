# Independent AI model updates

## SmartStudio Image Gen

Image Gen runs the store server's FLUX.2 Klein 4B pilot runtime on demand.
On Windows, the SmartStock background account looks for
`%LOCALAPPDATA%\SmartStudio-AI-Pilot`. For a different layout, set the background
JVM property `smartstock.imageGenRuntime` to the approved runtime directory.
It contains `runtime/sd-cli.exe`, `flux-2-klein-4b-Q4_0.gguf`,
`Qwen3-4B-Q4_K_M.gguf`, and `flux2-vae.safetensors`. Retain the runtime and model
notices and give the background account read and execute access. Text-only
outputs have a 1,024-pixel long edge. Jobs with reference photos use a
512-pixel long edge and resize references to at most 384 pixels to keep the
inference workload practical.

Update the store server and paired SmartStudio clients. Then grant selected staff
**SmartStudio → Image Gen → Generate images** in role permissions. Verify a
prompt, two reference photos, and a follow-up edit on a paired workstation. Open
the same private session from a second workstation and confirm that **Copy image**
pastes into a SmartStudio design. Preserve the store database and the active
profile's `studio-image-gen` directory together during a server replacement.

An approved server can also expose **Qwen Image Edit** in SmartStudio. It uses
Qwen Image Edit 2511 Q2_K, the Qwen2.5-VL 7B Q4_K_S text encoder and vision
projector, and the Qwen Image VAE with six sampling steps. Place the
verified assets under `qwen-image-edit-2511` in the runtime directory. Write the
`benchmark-passed` marker only after verifying the installed runtime generates
a usable reference edit with the disk-backed Vulkan configuration on that
server. Preserve `verified-assets.json`, `verified-q2.json`, and the
Apache notices with the weights. Qwen requires a reference image and shares the
existing Image Gen queue and permissions.

## SmartStock photo and PDF models

SmartStock application and installer packages omit the Fast and Best ONNX model
files. The ONNX runtime, model notice and licences remain in the application.
An administrator opens **Status > AI Models** to install, check for updates, or
repair either model. Each model downloads independently from Deckers hosting.
No model is downloaded automatically. After installation photo processing works
offline on the store server. Registers and SmartStudio send photos to that server.

## PDF OCR

On an x64 Windows store server, an administrator can open **Status > AI Models**
and select **Install PDF OCR**. SmartStock downloads Tesseract 5.5.4 and English
language data to the server, verifies both sizes and SHA-256 digests, and tests
recognition before activating them. The download runs in the background, so the
administrator can close the dialog. Workstations can use **Check server OCR…**
in SmartStudio after installation finishes.

The runtime lives under `~/.smartstock/profiles/<environment>/ocr-runtime`.
SmartStock retains the current runtime if an install or repair fails. It needs
internet access to GitHub for installation and can recognize pages offline
afterward. The portable [Subtitle Edit build of Tesseract 5.5.4](https://github.com/SubtitleEdit/support-files/releases/tag/tesseract554)
and the [Tesseract project's English language data](https://github.com/tesseract-ocr/tessdata_fast/tree/65727574dfcd264acbb0c3e07860e4e9e9b22185)
are pinned in SmartStock. See the [PDF Editor setup guide](../../SmartStudio/docs/pdf-editor.md)
for other server platforms and custom language configurations.

On a Mac store server, install Tesseract and the required language data on the
server account. SmartStock checks `/opt/homebrew/bin/tesseract` and
`/usr/local/bin/tesseract` even when Finder or the service has a limited
search path. To select another executable, set `executable` to its absolute
path in `~/.smartstock/profiles/<environment>/studio-ocr.properties`. Use
`dataDirectory` and `language` for custom language files. Refresh **AI Models**
to run a local recognition check. The Mac does not fetch the Windows runtime.

## Storage and compatibility

Models live at `~/.smartstock/profiles/<environment>/ai-models`, under the same
server account and `user.home` used by the desktop and background service. They
are outside application, update staging and rollback directories. Files are named
by SHA-256; each quality has an atomically replaced active descriptor. Prior
versions are retained. Changing the service account/home requires transferring
this directory with the store profile; a register's profile is not the server's.

The schema-v1 catalogue contains exactly one entry for Fast and Best, with
`quality`, `version`, `objectKey`, `sizeBytes`, `sha256`, and `compatibility`.
Object keys are `models/<fast|best>/<sha256>.onnx`. Supported inference contracts
are `isnet-1024-v1` and `birefnet-1024-imagenet-v1`. New weights must conform to
those input/output and preprocessing contracts; a different architecture requires
an application change and a new compatibility identifier. Keep notices/licences
current when changing weights.

The server caches the last supported catalogue. Installed models remain usable
when hosting is unavailable. A download checks the hosted catalogue, validates
the selected entry, checks byte size and SHA-256, and atomically activates the
verified file. Failed, truncated or interrupted downloads leave the previous
active descriptor intact and remove partial files. Retry restarts the download;
v1 does not resume partial transfers. Same-quality duplicate requests share one
job; a filesystem lock also prevents another server process installing it at the
same time. Different qualities can download independently. In-flight inference
continues against its original immutable file.

## Hosting and publishing

Use the existing private `smartstock-updates` R2 bucket and update-download
Worker. Configure `SMARTSTOCK_UPDATE_R2_WORKER_URL` and
`SMARTSTOCK_UPDATE_R2_SIGNING_SECRET` on the **server** using its protected
`r2-update.properties` or environment. No hosting secret or signed URL is returned
to registers. The update-download Worker already streams signed objects and
needs no change. The protected installer portal must receive the multipart model
upload changes before the first Best model publication. No database migration is
required for model storage.

The release operator needs Node.js and the update Worker's existing Wrangler
dependency and authenticated Cloudflare publishing access. Stage/download the
existing pinned model files with `tools/stage-studio-models.ps1` (Windows) or
`tools/stage-studio-models.sh` (macOS), outside the application packaging input.
Use the checked-in catalogue for the initial publication:

```text
node SmartStock/tools/publish-studio-models.mjs SmartStock/src/models/catalogue-v1.json <staged-model-directory>
```

Best exceeds the current Wrangler 300 MiB upload limit. It uses the portal's
protected multipart uploader with the existing `SMARTSTOCK_INSTALLER_PUBLISH_KEY`;
Windows can load that key through `tools/publish-studio-models-windows.ps1`.
Fast and the small catalogue files use Wrangler. The publisher verifies supplied
files before uploading anything. It reuses
verified remote objects, uploads missing objects, downloads them again, and
verifies their size and SHA-256. It then uploads and verifies an immutable
catalogue snapshot before replacing `models/catalogue-v1.json`, and reads back
that live catalogue. A directory can contain only the changed model if the
other catalogue entry is already hosted and passes download verification.
Normal SmartStock release publishing never uploads these model files or changes
the model catalogue. The model publisher does not modify app release metadata.
App publication checks the catalogue and its verified immutable snapshot first.
See [packaging and publishing](release-packaging-publishing.md) for the full
workflow and the 1.1.1/build 101001 release commands.

Authenticated POST LAN interfaces are `/v1/studio/models/status`,
`/v1/studio/models/refresh`, and `/v1/studio/models/install` (body: `quality`).
All require a paired device, valid employee session and server-verified ADMIN
role. Status includes availability, installed/available version, size, action,
and job state/byte progress. Install returns immediately; status polls the job.
Photo-review requests use `output: "review-jpeg"` on the existing authenticated
photo-processing endpoint; existing PNG clients retain their behavior.

## Migration and rollout

1. Publish and verify the separate model objects and catalogue **before** making
   the first model-free application release available. Verify the store server's
   signing configuration using an administrator's model catalogue refresh.
2. Windows' downloaded updater and the new macOS downloaded updater verify and
   preserve legacy models from both desktop and service copies before replacing
   app files. Migration failure aborts the update without deleting originals.
3. **Older macOS native updaters run the installed application code**, so they
   cannot execute this new pre-update migration on their first upgrade. Before
   updating those installations, run the small, JDK-only
   `smartstock-ai-model-migration.jar` emitted beside the release artifacts, with
   the server's bundled Java and home. Stop at any migration error:

   ```text
   <server-java> -Duser.home=<store-server-home> -jar smartstock-ai-model-migration.jar <installed-app-jar-directory> production <service-app-directory>
   ```

   On macOS the app JAR directory is normally
   `/Applications/SmartStock.app/Contents/app`; inspect the actual bundle. Omit
   the service argument if no separate service copy exists. Use `development`
   for a development profile. The helper copies verified files and retains the
   originals. Distribute/check the helper's SHA-256 alongside the release.
   Subsequent updates run the new updater directly from the verified release.
4. Inspect update ZIPs and installer app images for absence of `.onnx` files and
   presence of runtime/notices/licences. The historical 1.0.221/1.0.223 patch
   packagers are retired because their old application code expects bundled
   models; use the normal current Windows release packager.
5. Verify on installed Windows and macOS applications that desktop/service
   paths agree, existing models survive update and rollback, administrator-only
   downloads work, and Fast/Best produce usable photos offline. Packaging and
   unit tests do not substitute for these installed-app and service checks.

No publication or deployment is performed merely by building these changes.

## Validation commands

```text
mvn -q -f SmartStock/pom.xml test
node --test SmartStock/tools/publish-studio-models.test.mjs
node --test SmartStock/cloudflare/smartstock-update-download/test/worker.test.mjs
git diff --check
```

Run `SmartStock/tools/security-check.sh` through Git Bash/WSL on Windows.
Use the platform's normal packaging script with a separate validation output
directory and without its publishing option.
