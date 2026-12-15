# SmartStudio Documents implementation plan

**Status** Implemented in the working tree and undergoing verification. No release has been published. See [Documents](documents.md) for the operating and packaging guide and [release checks](documents-acceptance.md) for the outstanding workstation tests.

## Implementation record

- Selected the Windows x64 LibreOfficeKit engine after comparing a native child frame with drawing page tiles in Swing. The child frame accepted text but did not reliably display the document. The tile implementation renders into the workspace and runs in a separate process. The installer stages the tested build, interpreter, dictionaries and licences.
- Extended Design Space's server-managed job transport for DOCX, keeping document bytes and history separate from design templates. Tests use a temporary store and a simulated backup provider. They exercise permissions, concurrent save conflicts, content verification and recovery of current and historical files.
- Verified typing, bold text, immediate saves, two-column layout, English spelling suggestions, pictures, tables, encrypted local drafts and PDF output with automated tests. A two-page binary DOC fixture opened with its text intact.
- Repeated the installed compatibility probe on both full and upgraded images. Formatted paste retained bold text, undo and redo worked after a page break, and editing a binary DOC produced an independent DOCX. Both installations preserved the final edit in a 32-section document with alternating portrait Letter and landscape A4 pages. Across the three output PDFs, all 36 pages matched on text, dimensions and visible bounds within the documented tolerances. Desktop Word comparison remains outstanding.
- Three additional tests ran with the installed engine. The DOCX assertions covered font family and size, colour, highlight, italic, strikeout, underline, alignment, paragraph spacing, first-line indent and tabs. Adding and deleting rows and columns produced the expected table grids. A hyperlink, header and footer survived export, and the reopened document rendered different page numbers on pages 1 and 2.
- Tested a synthetic DOCX after editing. The saved package retained the comment and anchor, tracked insertion and deletion, text box, header and page number field. A separate test terminated the document worker after a draft snapshot and verified that the recovered document could be edited and saved again.
- Ran both directions of the handoff on one Windows host with separate SmartStudio processes, the actual pinned HTTPS client and server routes, and a disposable PostgreSQL database. The test uses preassigned employee sessions and devices. It checks a second store, revoked employee access, blocked devices, direct reads by unauthorized staff, stale saves, interrupted uploads and a lost commit reply.
- Tested saving a revision, changing it and restoring the original bytes. The server stores distinct revision IDs and backup envelopes even when the underlying DOCX bytes match. Restoring the test backup recovered the current version and both prior records.
- Built and ran isolated full and update installers on Windows. An older read-only launcher initially blocked the update. The revised installer replaced it and preserved the existing Java runtime. A handoff test used separate processes from the two installations and a shared test store.
- Forced an upgrade failure during engine extraction. The original installer removed the previous JARs and left a mismatched launcher configuration. Setup now preserves replaced program files until successful completion. Both a locked configuration and an engine extraction failure restored all 230 files in the test baseline by SHA-256. The previous app launched after each failure, then the retry succeeded. The new installations passed handoff and Windows virtual printing. A forced process kill or power loss still requires checking the retained rollback folder.
- Rebuilt both installers and verified the installed application JARs matched the tested build. Repeated the HTTPS handoff in both directions with SmartDrive absent and with an unreachable SmartDrive origin configured. Each run also restored a simulated backup into a separate store folder and reopened the recovered revision through HTTPS for DOCX and PDF checks.
- Verified that restoring earlier content rejects a stale editor even when the checksum matches. Tested interruption on the second chunk of a picture template larger than 1 MiB, followed by a successful retry and a separately editable copy.
- Removed a test employee’s store assignment while the shared letter was open with unsaved edits. The background HTTPS access check closed the editor and retained the edits in an encrypted draft. A separate Swing test checked offline editing, dismissal of an open print preview and retention of the source access requirement on a template copy.
- Ran both installed images through Microsoft Print to PDF. The probe verified pre-submission cancellation and printed page 2 of an unsaved two-page letter. The resulting single page matched the preview dimensions and text extent. One initial concurrent run returned an empty file. Both images passed individually and twice concurrently after the probe started assigning unique job names and waiting for output before reading. In-progress cancellation, physical paper handling and duplex remain unverified.
- Still required for deployment sign-off are independent clean machines, paired HTTPS access with real store permissions, physical print jobs and layout comparisons in Microsoft Word. The Windows test host has LibreOffice installed for development. The test verifies the engine path in each application image.

## The workflow to deliver

1. On computer A, sign in to SmartStudio, choose **Documents**, then select **Blank document**, **Open shared** or **Import Word file**.
2. Type and format a letter, add a logo and a table, and check its pages in Print Preview. Editing stays inside SmartStudio.
3. Press Ctrl+S. For a new document, choose a name and an authorized store in the shared library. Show the store, last saved time and **Saved to shared library** only after the server confirms the revision.
4. Close SmartStudio and switch off A. On computer B, sign in with access to that store, search the shared library, and open the letter. Continue editing the same document, print it and save.
5. Reopen on A and see B's changes. No local path, mapped drive, manual copying or open session on A is required.

Target every supported SmartStudio Windows installation, including upgrades. Editing and local export work without internet. Sharing needs a connection to the store service. Cross-store access follows existing store assignments and routing. This plan supports sequential editing and detects simultaneous changes. Live co-authoring is a separate project.

## Everyday Word features required for the first complete release

| Area | Required behavior |
| --- | --- |
| File | New, reusable templates, shared Open and Recent, import DOCX and legacy DOC, Save, Save As, export DOCX and PDF, print, close and recover drafts. Create an independent document when using a template. Preserve the imported original. |
| Editing | Click and type directly on pages, keyboard selection, drag selection, cut, copy, formatted or plain paste, select all, undo and redo, find and replace, English spellcheck with suggestions and word count. Support common Word keyboard shortcuts. |
| Home | Font family and size, bold, italic, underline, strikeout, superscript, subscript, text colour, highlight, clear formatting, normal and heading styles, format painter, alignment, indents, tabs, line and paragraph spacing, bullets and numbering. |
| Insert | Pictures with resize, crop, positioning and wrapping, tables with row and column operations, borders, shading and merged cells, hyperlinks, symbols, date, page breaks, headers, footers and page numbers. |
| Layout and view | Letter, Legal and A4, custom size, margins, portrait and landscape, section breaks, columns, ruler, zoom, page width, whole page, page navigation and visible page count. Reflow as the user types. |
| Print | Preview the current edits, choose printer, paper, page range, copies, colour and duplex where supported. Warn about clipping or mismatched media and allow cancellation. Keep Save independent of Print. |

Test headers, fields, comments, tracked changes, text boxes and other imported content for preservation. Where editing could lose content, explain the limitation before saving and offer read-only preview or a separate copy. Never silently flatten a document. Advanced review tools, mail merge and real-time collaboration are outside the initial scope. Never run document macros.

## Implementation sequence

### 1. Prove the editor and installer together

The earlier local conversion exercise demonstrated text substitution and PDF generation. It did not demonstrate interactive editing or Word layout fidelity. Resolve this before building the full ribbon.

- Prototype a locally bundled word-processing engine with an embeddable editing surface. Evaluate LibreOfficeKit with a native bridge against an embeddable editor SDK using the same fixtures. Check redistribution terms, notices, update support, offline operation, package size, accessibility and performance before choosing. Do not depend on a system Office installation or launch a separate editor window.
- Define a Java adapter for document sessions, input, selection state, commands, undo, pagination, page rendering, DOCX serialization, PDF export and disposal. Keep engine-specific code out of Swing actions. Isolate native processing so a crash can be recovered from a draft.
- Use synthetic letters, résumés, multisection documents, tables, images and legacy DOC files. Type across a page break, undo, save as DOCX, reopen in Word and compare page layout with the preview. Check keyboard focus, clipboard, scaling and long documents on a clean Windows machine.
- **Decision gate** Record the engine, supported platforms, measured results and gaps. Reject a conversion-only solution. If neither engine passes, resolve the specific licensing or editing gap before committing to distribution.

### 2. Build one shared Documents library

Use the existing shared **Design Space jobs** workflow as the model for editable work. Reuse the picker conventions, store selection, authenticated HTTPS LAN transport and revision checks in `SharedPublicationLibrary`, `LanApiClient`, `LanApiServer` and `StudioTemplateLibraryRouter`. Extract reusable transport logic without changing existing job or template formats.

- Add a document-specific client and server store for **DOCUMENTS**. Keep editable DOCX bytes as the working file. Do not run them through publication cleanup, SSPUB validation or template migration. Derive previews from the saved revision and regenerate them when needed.
- Give each file a stable ID, owning store, display name, size, content hash, revision, editor and modification time. Recent items store identity and resolve the latest authorized revision on open. Support search, store filtering, refresh and Save As with a new ID. Display store and editor to distinguish similar names.
- Reuse the list, metadata and chunked read/write protocol. Validate size, offsets, ownership and SHA-256. Stage incomplete uploads privately, verify the DOCX package, then atomically commit only if the expected revision still matches. Retry interrupted saves safely and expire abandoned uploads. Recheck access at commit.
- Apply server-side company, user, device and store permissions to discovery, reads, revisions and writes. Keep database and cloud credentials on the server. Verify access across permitted stores and deny unauthorized IDs even if requested directly.
- Keep one authoritative copy. Like Design Space, use server-managed jobs even where SmartDrive handles design templates. Test both SmartDrive configurations explicitly. Do not create a second writable mirror or treat an unavailable library as empty. If SmartDrive browsing is added, resolve the same file ID and revision through the authorized service.
- Extend store backup and restore to cover document bytes, metadata and revision history. Restore an earlier version as a new revision. Verify restored files reopen. If database schema changes are needed, include base SQL, ordered migrations, provisioning, applicable reference sync and prepared statement indexes.

**First end-to-end milestone** Save one editable paragraph on A and edit it on B with A powered off. Prove this before expanding the formatting tools.

### 3. Integrate the workspace and editing commands

- Register Documents in `StudioWorkspaceChooser`, `StudioVisuals` and `SmartStudio`. Use the shared Deckers components and responsive ribbon. Give the page canvas most of the window. Show page, word count, zoom, current store and save state.
- Implement File, Home, Insert, Layout, Review and View commands in the order of the feature table. Keep selection, toolbar state and keyboard shortcuts synchronized. Use shared fonts where available and warn about substitutions that affect pagination.
- Route Ctrl+S to the shared original and Ctrl+Shift+S to a new shared copy. Make local export explicit. Convert DOC imports into editable DOCX copies. Prompt before discarding edits on close, sign-out, update or document replacement.
- Use the same layout engine for editing, preview and PDF output. Reuse `PrintCheck` and the PDF Editor print flow for media checks and printer setup. Ctrl+P must include unsaved edits without publishing them.

### 4. Handle failures without losing work

| Situation | Expected result |
| --- | --- |
| B saves while A is still editing | Reject A's stale save. Preserve A's edits and offer Save a Copy or reopen the latest revision after confirmation. Show who saved and when. |
| Network drops or server is too old | Show **Local draft only** or **Server update required**. Keep editing available. On reconnect verify the latest revision before submitting. |
| App or engine crashes | Recover a private per-user draft tied to the original ID and revision. Never present it as a shared save. Clear recovered drafts after confirmed save or explicit discard. |
| Sign-out or permission change | Stop pending work, close the session and prevent another user from seeing content, cached previews, recent titles or recovery files. Reauthorize before restoring drafts. |
| Unsafe, corrupt or protected file | Bound file and decompression sizes, block macros, automatic external fetches and embedded execution, and return a useful error without modifying the source. |

### 5. Package and verify on real computers

- Extend `SmartStudio/tools/package-windows.ps1` for full installation and the first update from a version lacking the engine. Include native dependencies, dictionaries, permitted fonts and notices. Pin compatible versions, verify hashes, and test rollback. Keep customer files outside installation and rollback directories.
- Deploy server support before enabling shared saves. Test old clients against the updated server and new clients against older servers. Preserve all existing workspaces.
- Add automated editor round-trip, permission, interrupted transfer, concurrent save, library routing, print rendering and Swing layout tests. Run SmartStudio and SmartStock Maven tests, the repository security check and `git diff --check`.
- On two clean Windows computers without Word or LibreOffice, test a full install on one and an upgrade on the other. Complete the opening workflow in both directions. Repeat with a second authorized employee, a denied account, a permitted remote store, a network interruption and restored backup.
- Compare printed output with preview on actual printers for single and double-sided jobs, page ranges and supported paper sizes. Verify DOCX interoperability separately on a machine with Microsoft Word. Record results and outstanding compatibility issues before release approval.

**Release criterion** All required editing features work inside the installed application, a shared save survives the originating computer going offline, and no tested conflict, interruption or permission failure silently overwrites or exposes another user's work.
