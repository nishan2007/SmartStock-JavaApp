# Cross-store catalog identity

Products, categories, item types, brands and vendors retain their existing local
integer primary keys. A separate immutable `catalog_uid` travels in catalog JSON
snapshots. A receiving server resolves that identity before choosing a local ID,
then rewrites the imported product's foreign keys. Existing inventory, sales,
history and references are never renumbered by this importer.

The local migration backfills legacy products from their original numeric ID and
UTC creation timestamp. Legacy reference identities use their natural keys; item
types include their source category identity. Newly created local rows use random
UUIDs. Old snapshots without UUID fields remain readable. Reference names can
match an existing equivalent local reference, with the source alias retained in
`catalog_source_ids`. Products are never merged merely because names match.

Repeated imports and an imported product subsequently exported back to its origin
resolve to the same identity. Numeric ID collisions allocate an unused local ID;
actual SKU/barcode uniqueness conflicts still roll back and require review.
Stock quantities remain local. Cross-store return restocking resolves the source
product through a verified alias and waits when the mapping is missing or
ambiguous, rather than assuming numeric IDs mean the same product.

The per-store JSON mirror includes identities and aliases for recovery. There is
no new cloud catalog authority or register database credential. No cloud catalog
DDL is required: the existing mirror transports JSON. Fresh local provisioning
and existing local schema upgrade both install the migration.

## Missing custom items at Skeldon and Rosehall

During production sync, each branch checks the other branch's verified snapshot for active,
unarchived custom items. The first run covers earlier additions. For an existing
item, the importer checks the permanent SKU, creation time and barcode before
adding missing active variants or expanding photo galleries. Variants without
barcodes must also match by name, size and colour. Conflicts need review.
The importer
also checks barcodes before inserting the item and its variants in one transaction.
New records receive local IDs and zero stock, sales and reorder balances.

The sync status reports added and pending counts. Look for the source custom
item ID in the server log when a record remains pending. Resolve conflicts at
the store and allow the next cycle to retry. Check Custom Inventory at the receiving branch
for the item, sizes, barcodes, POS setting and local balances. An incoming photo
set must include all local image hashes plus at least one more, with a main
image and public, active assets present in cloud storage. Equal sets, deletions
and competing replacements stay local. Prices, archive status, stock on existing
records and website assignments remain local.

## Rollout and limits

Upgrade both store servers before relying on bidirectional exports of remapped
products. An old server drops the additional identity on imports/exports and
cannot guarantee round-trip matching. Take normal backups before rollout and
verify each server's first completed snapshot and incoming event results.

This handles standard product notifications and identities preserved in full
new-store recovery snapshots. It does not turn the separate one-time Rosehall
additive bootstrap into an arbitrary catalog merge: that path continues to stop
on incompatible existing records. Custom-order item identity, network failures,
expired credentials, simultaneous business edits and duplicate real barcodes
remain separate concerns. New-store recovery must use a verified complete
snapshot; product notifications alone are not a complete historical catalog.

## Validation

`CrossStoreProductSyncDatabaseTest` uses session temporary tables to cover numeric
collisions, reference mapping, repeat imports, return to origin, explicit UUIDs
from different stores, new-store import and stock/barcode preservation.
`CatalogIdentityMigrationDatabaseTest` requires the empty disposable database
`smartstock_catalog_identity_test`, runs transactional public-schema DDL and rolls
it back. It checks SQL/Java legacy identities, migration retries, old snapshot
null identities and immutable UUIDs. Enable these with
`-Dsmartstock.test.productSync=true`; never point migration tests at a live store.

Installed server rollout, live failed-event replay and physical return/restock
verification are separate deployment checks.

## Approved product photos and ads

Photo Studio imports and approved ad assignments enqueue a media-only
`PRODUCT_UPDATED` event in the approval transaction. Its `media_product_id`
field deliberately replaces `product_id`. This keeps older receivers from
applying a full product update, which could change a store's price.
The receiver checks the verified source snapshot and the shared product UUID,
maps the asset to the local image identity and keeps the existing gallery.
Main photo promotions retain the old main image. Ads also update the matching
format in `product_image_coverage`. The receiving store downloads missing
bytes through the normal image mirror. Approvals do not copy draft records,
prices, costs, barcodes or inventory.

During the mixed-version rollout, the Windows task `SmartStockApprovedMedia`
runs every two minutes under the interactive SmartStock server account.
The helper in `tools/java/MediaApprovalBridge.java` checks Skeldon for new
approved, cloud-backed media and processes only media events in Rosehall.
Its JAR contains the helper, `ProductMediaSync` and
`CrossStoreProductSyncService` with its nested classes. It runs first on the
installed application's classpath, outside the installation and rollback
directories. Check the task result and the per-store status file in
`~/.smartstock/maintenance/approved-media`. A legacy sync cycle can mark a
media event failed before the helper picks it up. Check the event again
after the next helper run. Do not resend it as a full product edit.

The helper stops processing when it detects the native media class in
the installed JAR. After both servers have upgraded, verify a fresh approval
and its local file, check that no media events are outstanding, then retire
the compatibility tasks. When replacing a server before that upgrade,
check the task separately from the normal SmartStock service.
