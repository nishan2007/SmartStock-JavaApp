# Shared templates in SmartStudio

## Live editing and badge handoff

Update the SmartStock server and each SmartStudio client together. Open the
same shared badge, business card, label, bill book or sublimation template while
signed in to the same server. The editor joins automatically on SmartDrive and
the server library. **Live** shows the number of connected editors. A local
export, a Design Space job and a document in the separate Word editor use
their existing workflows.

For a badge, leave the first editor open until the other computer shows the
same details and photo. Both computers must be signed in at the same store.
The second employee can correct the fields, review both sides and print with
their own printer. **New person / clear details** clears the current person
for everyone. Use it before starting another person. Switching workspaces
keeps the template open. Close the file or sign out to leave.

The server keeps live drafts in memory. The last normal close drops the room.
After a crash or connection loss a participant expires after 30 seconds without
contact. Reopen an expired session to reconnect. A server restart drops all
rooms. Filled badge fields and personal photos stay out of the template.
Optional print records, saved permits and submission history keep their existing
retention rules. Everyone who joins can see details loaded into the badge.

Active editors check for changes every half second. A single idle editor
checks about every two seconds and resumes faster checks when someone joins.
Local changes bypass the idle delay. Dragging sends the final position after
release. Each editor allows one request at a time. Publication updates send
only changed pages, metadata and new artwork after the initial sync.
Use matching SmartStudio builds on all participating computers.

Separate properties and
non-overlapping text changes can merge. Edits to the same property or overlapping
text can replace each other. Check the final preview before printing. A remote
design change resets local undo history. Print setup stays local. Use **Save**
to keep design changes after the session. Existing revision checks still apply
when another computer has already saved. An oversized draft or new image can
pause live sync. Save and reopen the shared file on both computers in that case.

SmartStock 1.1.37 and SmartStudio 0.1.26 extend the authenticated LAN library to all three template categories. Update the server first, then clients. Building these updates does not install them or restart the live server.

The server profile owns the files under studio-templates. Categories and store locations are isolated. Computers use the authenticated HTTPS LAN API and keep a local cache for opening templates offline. Shared saves require an online session and server-enforced management permission. Conflicting saves are rejected.

The first online session automatically imports the existing badge folder and existing business-card and label .sspub libraries. Migration checkpoints each file, retries failures, deduplicates identical designs, and leaves originals unchanged. It snapshots the existing library once; later files must be imported and saved through SmartStudio. Raw Publisher documents elsewhere on disk are not automatically converted. Reusable publication templates exclude customer merge records and order links. Pages, separate objects, assets and editable properties remain in the archive; sharing does not flatten them.

The server queues immutable revisions and recovery catalogs for the configured OneDrive provider. It verifies uploaded bytes by downloading and hashing them. Pending or failed backup status is displayed and retried. OneDrive provides off-site recovery; the server remains the live editing authority. Fonts still need to be available on each editing computer and are not redistributed in these packages.

Business cards and Labels show shared-library status and a searchable template picker. Export template file remains available for an explicit local copy. Offline changes can be exported locally; reconnect before saving to the shared library.

Automated checks cover chunked archives, category/store isolation, upload ownership, validation, verified backup retry, conflicts, cached reads, interrupted migration, deduplication, old-server detection and sign-out cancellation. Deployment acceptance still requires two actual clients, the production LAN, and a real OneDrive revision and recovery catalog.

## Store folders (SmartStock 1.1.38 / SmartStudio 0.1.27)

Every template category defaults to the signed-in store folder. The picker has a
named store selector and All accessible stores view. Store ownership and sharing
can be changed with Store ownership / sharing. New designs belong to the signed-in
store regardless of the browsing folder. The creation store is retained for history.
A shared design appears in every selected store folder without duplicating its
artwork. Content edits preserve its current associations. Staff can browse stores
assigned to their account and designs explicitly shared to those stores. Changing
ownership or sharing requires template management permission and access to the
owner and destination stores; the server enforces this on every operation.

New physical partitions include the configured store name, such as store-1-Skeldon.
Existing partitions retain their paths. Renaming a store or changing a template's
owner changes its displayed store folder; the original physical revisions remain
in the creation partition so backup identities and history stay stable. Category
and stable store IDs keep identically named stores and templates separate. The
verified recovery catalog carries the current ownership/sharing metadata; use it
together with the referenced revision envelope during recovery.

This is organization within one server library. Automatic live synchronization
between independent store servers is not added by the store selector. Clients
must connect to the server holding the shared library. OneDrive remains recovery
storage, not a live cross-server editing service.
