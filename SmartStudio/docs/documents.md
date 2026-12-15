# Documents in SmartStudio

## Continue a document on another computer

1. Sign in and open **Documents**. Choose **Blank document**, **Open shared document** or **Import Word file**. Import leaves the original on disk.
2. Type on the page. Use Home to format the text and Insert to add a picture or table. Use Layout → Page setup for paper, margins, orientation and columns. Dimensions are in millimetres. The optional View ruler uses inches.
3. Press **Ctrl+S**, give the document a name, then choose a store. Wait for **Saved to shared library**. If the status says **Local draft only**, the changes are still on this computer.
4. On the other computer, sign in with access to that store. Choose **Documents → Open shared document**. Search by name or store. The most recently updated files are listed first.
5. Edit and press **Ctrl+S** to update the same document. Use **Ctrl+Shift+S** to make a separate shared copy. Check **Reusable template** to offer a new copy the next time someone opens it.

The first computer can be switched off. Both computers need a connection to the same store service and access to the relevant store. The shared library does not require a mapped drive. SmartDrive template settings do not change where these documents are saved.

## Printing, export and recovery

- **Ctrl+P** previews a snapshot including unsaved edits. Review the page count, select Print and check printer paper and duplex settings. Use **Cancel printing** while the job is being sent. Pages already handed to the printer may still print. Printing does not save changes to the library.
- **File → Word copy** exports an editable DOCX file. **File → PDF** exports fixed pages. A local export does not update the shared original.
- **File → History** opens earlier saved content. Open a copy to inspect it or choose Restore to library to replace the current content after confirming. If another computer saved in the meantime, refresh before proceeding.
- If another person has updated the document, the conflict dialog shows the staff number and save time. Choose **Save a copy** to keep both versions, **Reopen latest** to load the shared version after confirming any discard, or **Keep editing**. There is no live simultaneous editing.
- During editing, SmartStudio periodically saves a Windows-protected local recovery copy. After a crash, sign back in on the same computer under the same account and choose **Recover local draft**. Shared drafts require an access check. Saving to the library or deliberately discarding the draft clears it.
- SmartStudio checks access to an open shared document every 30 seconds while the editor is ready. A connection failure leaves local editing available. When the server denies access, SmartStudio hides the page, dismisses the preview and attempts to protect pending edits in a local draft before closing the editor. Copies started from shared templates or history still require source access for recovery until saved independently. After access is restored, sign back in and choose **Recover local draft**.
- **Ctrl+V** pastes formatted text when supported. **Ctrl+Shift+V** pastes plain text. In Review, use **Check word** to see English suggestions for the word at the cursor.

Word files may paginate differently when fonts are missing. Refresh shared fonts before opening the document. Keep original Word files, especially when they contain review markup, unusual fields, forms or complex drawings. Review a DOCX export before relying on it. Password-protected files, macros, embedded OLE objects and linked resources are outside this workflow.

## Deployment and verification

Deploy a compatible SmartStock server before enabling shared saves. The server accepts the DOCUMENTS category through the authenticated Studio library API. It stores immutable DOCX content, metadata and revision history in the active store profile under `studio-templates/documents`. It uses the existing private backup queue. Do not copy workstation caches to other registers.

The server must advertise `documentRevisions` when listing documents. Each save checks the opened revision at commit time. An older editor session must reopen after a restore even when the restored file has the same checksum. If the save acknowledgement is lost, the client checks the server-issued upload ID and checksum against the shared revision before showing success.

For Windows builds, provide the tested LibreOffice 26.8.1.1 x64 tree on the build computer. The default is the LibreOffice folder under Program Files. Use `-DocumentEnginePath` on `tools/package-windows.ps1` to specify a separate build tree. Use a clean distribution. The staging script checks the core DLL, Python bridge and interpreter hashes, copies the runtime and licence files, and includes them in both installer types. The document worker uses private per-session profiles. The receiving computer needs no separate office installation.

Run these checks from the repository root using PowerShell after building the current SmartStock and SmartStudio modules. Supply the Java runtime directory and a disposable prior app image in the indicated variables.

```powershell
mvn -q -f SmartStock/pom.xml test
mvn -q -f SmartStudio/pom.xml package
./SmartStudio/tools/test-document-installer.ps1 -RuntimePath $runtime
./SmartStudio/tools/test-document-installer.ps1 -RuntimePath $runtime -UpdateOnly -Baseline $previousImage
```

These checks build isolated installers without production shortcuts or registry changes. They run installed Java and the packaged engine against a local store fixture, then verify a second editor can read, change and print the document to PDF.

### Windows installation rollback

The update check first locks the old launcher configuration, then separately blocks extraction of the Documents engine after replacement files have been written. For each failure it compares the complete prior file set and SHA-256 hashes and launches the previous version. It then retries installation without either obstruction.

Setup temporarily moves the files it replaces and obsolete versioned SmartStudio and SmartStock JARs into `.smartstudio-rollback` under the installation folder. The update installer leaves the Java runtime in place. Setup restores the previous files on a normal installer failure and removes the temporary copies on success. Documents, drafts and store data remain outside the installation folder.

If the computer loses power or setup is forcibly terminated, automatic recovery may not run. A retained rollback folder prevents another installation from overwriting it. Preserve that folder and the setup log for administrator recovery. Verify the previous installation before retrying. This protects program files during setup. Use document history or store backups for document recovery.

### Shared library and printing checks

For the authenticated loopback check, set `$full` and `$upgrade` to the isolated installation directories printed by the preceding commands. Supply `-PgBin` if PostgreSQL 17 is installed outside its default directory.

```powershell
mvn -q -f SmartStock/pom.xml dependency:copy-dependencies
./SmartStudio/tools/test-document-https.ps1 -Image $full -SecondImage $upgrade
./SmartStudio/tools/test-document-https.ps1 -Image $upgrade -SecondImage $full -WithSmartDrive
./SmartStudio/tools/test-document-print.ps1 -Image $full
./SmartStudio/tools/test-document-print.ps1 -Image $upgrade
./SmartStudio/tools/test-document-compatibility.ps1 -Image $full -SecondImage $upgrade
```

The probe starts a disposable loopback PostgreSQL cluster with a minimal schema, installs the SmartStock HTTPS routes and starts a fresh Java process per client session. It uses temporary certificate pins and synthetic paired device and employee sessions. It exercises access removal, interrupted uploads, lost replies, cross-store editing, stale saves, history and PDF output. It skips initial pairing, interactive login, production schema provisioning and off-site backup. Verify those workflows separately on independent test workstations along with Microsoft Word compatibility and physical printing.

The print probe requires Microsoft Print to PDF on its standard virtual port. It prints page 2 of a two-page unsaved document to a temporary PDF and compares the output dimensions and text position with the preview. It also verifies that cancelling before submission creates no output. The probe never falls back to the default printer.

### Compare layouts with Microsoft Word

The compatibility probe generates synthetic test files in a new directory under `SmartStudio/target`. It exercises formatted paste, undo and redo across a page break, legacy DOC conversion, and 32 alternating portrait Letter and landscape A4 sections. It verifies the last page renders and retains its edit. The second installation runs independently with its own bundled Java and document engine.

On a Windows test computer with desktop Word and a Java 17 development kit, run the following from the repository root. Set `$image` to the installed SmartStudio folder.

```powershell
./SmartStudio/tools/test-document-compatibility.ps1 -Image $image -CompareInWord
```

This option opens the generated DOCX copies read-only in Word with macros disabled and exports Word PDFs. The comparison checks page count, text on each page, paper dimensions within 1.5 points and visible bounds within 6 points at 72 dpi. Compare the paired PDFs visually for font substitution, line wrapping and alignment. The binary DOC fixture is generated by the bundled converter. Include representative Word-authored documents in the separate interoperability check. Running without `-CompareInWord` cannot certify Microsoft Word compatibility.

For offline backup recovery, an administrator can download the private catalog and revision envelopes for the store. Name each envelope with its catalog backup ID followed by `.json`. Run the server class `services.StudioDocumentRecovery` with the catalog file, envelope directory and a new empty destination path that does not exist yet. It checks the document hashes and reconstructs heads and history in a separate folder. Verify restored documents in a test profile before any live recovery.
