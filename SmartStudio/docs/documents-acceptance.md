# SmartStudio Documents release checks

These checks remain open. The automated runs used two installations on one Windows computer, synthetic HTTPS sessions, a disposable PostgreSQL database, simulated backup storage and a virtual PDF printer. Record the date, build, test workstation labels, printer model, results and any discrepancies in the release test record. Keep customer files, credentials and recovery material out of the repository.

## Prepare a nonproduction environment

- Use two independent supported Windows computers without Office or LibreOffice, labelled A and B. Use a separate test server that stays on when A shuts down. Choose a compatible SmartStock build with document revision support.
- Use a full installation on A and upgrade a version without Documents on B. The isolated installer checks in [the operating guide](documents.md) deliberately skip normal system registration. Verify shortcuts, startup, existing workspaces and file associations on the standard test installations separately.
- Pair both devices through the normal setup screen. Use two different test employees permitted to access the same test store. Give B access to that store from another assigned store. Prepare an employee with no access to the first store.

## Save, shut down and continue

1. On A create **Handoff letter** in Documents. Add a heading, the text **Created on A**, a small embedded picture, a table with two rows and an explicit page break. Type **Second page** on page 2. Confirm the preview shows two pages. Save to the shared store and record the displayed save time.
2. Close the app and power off A. On B search the shared library by store and name. Open the letter, edit a table cell and add **Updated on B**. Confirm the picture remains editable. Save, close the app and power off B.
3. Restart A and reopen through Recent. Confirm both employees’ edits, one shared identity and the earlier content under History. Repeat in the other direction. Neither transfer should require a local export or access to the other workstation.
4. On each display check typing, mouse drag selection, keyboard selection, copying formatted and plain text, zoom, page width and whole page. Check at normal and increased Windows display scaling. Confirm the caret stays visible while typing across page boundaries.
5. Save as a reusable template. Start a new copy on B and save it independently. Reopen the template and verify that its content and history are unchanged.

## Failure and recovery

- Open the same revision on A and B. Save different changes from B first. A must show a conflict with the editor and time. Save A’s work as a separate copy and verify both. Repeat with **Reopen latest** and verify that cancelling the discard keeps A’s text.
- Disconnect only the test client during a save. The client must retain edits without claiming an unconfirmed shared save. Reconnect and check the shared revision before retrying. Verify that a partial document never appears.
- After **Local draft only** appears, end the disposable test session unexpectedly. Sign in as a different employee and verify that the draft, title and preview are absent. Sign in as the original employee and recover the draft. Verify the original revision is still checked on save.
- Remove B’s store assignment while the shared document and its preview are open. Wait for the access check with the server reachable. Confirm the preview closes, the document disappears and the draft cannot be reopened without access. Reinstate access on the test server and confirm the unsaved edits can be recovered. Repeat with device access disabled.
- Test an older server separately. An unsupported shared library must show the update instruction. Local editing and explicit export must remain available. Verify existing SmartStudio clients still open their other workspaces on the upgraded server.
- Use a test backup provider to recover the shared library into a separate test profile. Check the latest version and an earlier version on both computers, then restore the earlier content as a fresh revision. Never restore over the live store.

## Microsoft Word and physical printers

- On a separate Word-equipped test computer run the [Word comparison](documents.md#compare-layouts-with-microsoft-word) and visually compare the paired PDFs. Open a Word-authored DOC and DOCX in SmartStudio. Include a résumé, section breaks, review markup, text boxes, headers, page fields and a table. Edit copies, export them, then reopen in Word. Check for repair warnings, lost content, shifted page breaks and font changes. Keep the originals for comparison.
- With permission to use a test printer, preview the handoff letter with an unsaved change. Print page 2 alone, then both pages. Verify the selected range, copies, visible margins, orientation, colour and page order. Check Letter, Legal and A4 on supported devices. Confirm media mismatch warnings before continuing.
- On a duplex-capable test printer check both sides and binding direction. Verify unsupported options are refused. Cancel once before submission and once during a multi-page job. Record any pages the printer had already accepted. Confirm the library still contains the last saved version.

Record each result independently. An unavailable device or untested case remains open.
