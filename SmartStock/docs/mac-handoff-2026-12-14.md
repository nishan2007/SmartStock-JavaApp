# Mac handoff · 14 December 2026

The shared SmartStock source is **1.1.202** (build **101202**) on
`codex/v1-schema-baseline`. This checkpoint includes SmartStudio 0.1.141
and SmartDrive changes. No Mac package or live upgrade is implied.

The last change to the Mac packaging script was `f9c18a50` (1.1.23).
I used that as the comparison point because the installed Mac version
could not be verified. Check About on the Mac and record the old checkout
before pulling. If the Mac was already at 1.1.153, start with the second
group below.

## Pull and compare

From the Mac clone root, check for local edits first. Preserve any work
on its own branch before switching. With a clean tree, run

```sh
old_mac=$(git rev-parse HEAD)
git fetch origin
git switch codex/v1-schema-baseline
git pull --ff-only origin codex/v1-schema-baseline
git diff --stat "$old_mac" HEAD
git diff --name-status f9c18a50 HEAD -- SmartStock SmartStudio SmartDrive
git diff --name-only f9c18a50 HEAD -- SmartStock/database/migrations
```

The first diff shows the actual checkout delta. The next two list every
changed project file and migration since the packaging baseline. For
individual release details see the `release-notes-*.txt` files in each
application directory. Work on a separate Mac branch if Windows work continues.

## Shared changes through 1.1.153

- **Orders and checkout.** Custom inventory search and variants, mixed-size
  orders, holds, grouped slips, shirt design and quote import, public Orders
  workspace and barcode lookup. Business customers can charge outstanding
  balances subject to credit approval. Review deposits, reversals and cancellations.
- **Customers and inventory.** Online accounts, reviews, customer history,
  account types, multiple phones, loyalty, per-store custom stock, loss and
  expense ledgers, signed expense checkout, transfers, product tags, merges,
  product photos and ad review.
- **Staff and accounting.** Balance sheet workspaces and history, sales tasks,
  payroll requests, phone minutes, displays, store keys, mobile permissions,
  remembered devices and overseas digital items.
- **Studio and server.** Photo and printing workflows, SmartDrive access,
  server PDF OCR and scan corrections. The OCR installer described in 1.1.152
  targets Windows x64. Version 1.1.153 resolves the 1.1.152 build collision.

## Changes after 1.1.153 through 1.1.202

- **Custom orders.** Desktop and phone intake, quick picks, area pricing,
  heating settings, mixed colours and sizes, SKU scanning, notes, private
  attachments, photo previews, amendments, individual and group edits,
  delivery from invoices, spoil photos and confirmation. Cross-store orders
  now involve peer requests, stock and tills. Check credit holds, store
  expenses, customer files and photo framing, USD documents and receipt layouts.
- **Staff and administration.** Store assignments and daily lunch settings,
  schedule exports, store key requests, manager overrides, web session checks,
  device approvals, display power schedules, auto-launch and LAN support.
  Enforce permissions on the server when checking these workflows.
- **Web and network.** Deckers staff tools, Orders, customers, inventory,
  permits, overseas orders, balance sheets, timeclock, storefront and photo
  queue changes. Managed network and storefront enrollment have separate
  connectors. Web Status groups Deckers, Customer Website, PICS and Store
  Infrastructure. Check public page health and photo uploads separately.
  Approved phones need Web Status enabled and Device Management access.
- **Data and operations.** Base SQL, seed data, 24 new ordered migrations
  since 1.1.153, schema checks, LAN APIs, reference sync and backup restore
  changed. Verify that restored loyalty records are preserved once. Windows
  service control, updater shutdown, release verification and rollback tooling
  need separate platform checks.
- **SmartStudio and SmartDrive.** Server OCR, Word editing, recovery, preview
  and printing, saved designs, cards, badges, banners, cut output, plaques,
  sublimation mockups, optional image generation and shared template access.
  SmartDrive now handles sublimation in file identity, import, migration,
  preview and indexing. Studio still pins SmartStock **1.1.197** in its POM.
  A clean Mac Maven cache may lack that artifact. Resolve or test that
  dependency separately before building Studio.

## Bring SmartStock up on macOS

1. Use a full JDK 17 or later with `jpackage`, Maven, Python 3, ripgrep and
   Apple's icon and disk image tools. Check that Maven uses the intended JDK
   and architecture. Run from the repository root.

   ```sh
   java -version
   mvn -version
   command -v jpackage python3 sips iconutil hdiutil rg
   mvn -q -f SmartStock/pom.xml test
   bash SmartStock/tools/security-check.sh
   git diff --check
   bash SmartStock/tools/package-macos-release.sh
   ```

2. Inspect the app, ZIP and DMG under `SmartStock/target/release-mac`.
   Check runtime dependencies including WebP and jsoup, bundled web assets,
   icons, updater launcher, permissions and signing. Keep AI weights in the
   active store profile, outside the app and rollback folders. Include
   runtime libraries, notices and licences. Check Windows-specific helpers
   such as DirectML, managed support and auto-launch for Mac fallback behavior.
3. Use a test store with a verified backup. Update the server first and
   check pending migrations and LAN HTTPS before registers and Studio.
   Keep PostgreSQL and privileged cloud credentials off registers. If the
   Mac is a register, reconnect it to the updated server. Reload Deckers.
   Gateway deployment and public cutover are separate operations.
4. Test the installed app on the target Mac. Check launch, Keychain, pairing,
   login, role restrictions, mobile sessions, order edits, cross-store stock
   and payments, files, printing, restart, updater replacement and rollback.
   Validate actual printers, drawer and NFC reader separately. Confirm the
   store profile and models survive. Record any failures with the Mac version,
   CPU architecture, JDK, app build and redacted logs.

Follow [release packaging and publishing](release-packaging-publishing.md)
and the [Mac installer guide](../installer/macos/README.md) before distribution.
This handoff does not authorize publication, production migrations or installation.
