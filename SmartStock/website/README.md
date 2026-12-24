# SmartStock website

For customer login, verified contact preferences, receipts, rewards and the
handoff to `upload.deckers.gy`, see [Accounts](../docs/customer-online-accounts.md)
and [Document Queue](../docs/document-queue.md). Upload-host pages and API
handlers live in `../cloudflare/smartstock-storefront/src`.

This is the editable React/TypeScript website source, moved from `storefront`
into the existing `website` directory. Run `pnpm install --frozen-lockfile`,
`pnpm build`, and `pnpm test` here.

`pnpm build` writes generated browser assets to `../src/storefront-web` so Maven
can package them inside the Java application. Do not edit that generated bundle.
The Java API stays in `../src/services/Storefront*`; Cloudflare routing stays in
`../cloudflare/smartstock-storefront`; database extensions stay in
`../database/storefront`. These follow the existing application layout.

Company identity comes from `company_info` (name, primary and secondary mottos,
company logo), with address, phone and email from the selected `locations` row,
matching Company Preferences. Snapshots carry those public fields to backup
servers. Company logo manifests stay server-side; the browser gets a same-origin
image endpoint. Only registered, active company-logo raster assets are eligible.
Missing images fall back to the saved company name. Preferences supply plain
text. The enquiry panel builds email and call links only from a single
recognised email address or phone number.

## Storefront navigation

The home page leads with Stationery, Arts & Crafts, School Supplies and Office
Supplies. `src/shop.mjs` matches these departments against each store’s published
product names, categories and tags. Products may appear in more than one
department. Exam papers listed as books go to School Supplies. Ledgers and
receipt books go to Office Supplies. The shop displays the legacy category
“Stationary” as “Stationery” and accepts both spellings in shared links.
Shop all retains every published product, including unmatched categories.
Filters and sorting travel with the shop URL. The store selection
and shopping bag remain local to the shopper.

Business & Branding is next to Office Supplies and uses the existing
`/shop/business` address. [business.ts](src/business.ts) selects one example
per business need from the current store's published catalogue. The print
links lead to that store's active services. Where a store has no billbook
listing, the page offers an enquiry through Business Printing if enabled.
Gift, uniform and office selections exclude sold-out products. The item view
uses the same photos, options and prices as the original catalogue.

`src/serviceDirectory.mjs` combines the named services with published custom
items, hides paused services and keeps the store’s existing service URLs.
Home and Custom Services share the item cards in `src/CustomItemGrid.tsx`.
`src/customGroups.ts` groups active products by type and retains each quote topic.
Custom Services puts active embroidery, laser engraving and sublimation links
above the item cards for shoppers who want to choose a technique.
The store’s configured campaign has its own slide after supplies and custom work.
Store flags control account, quotation, order and browse-only workflows.
The browse-only shirt catalogue supports cut, colour and size filters. A matched
variant opens in the designer, with existing saved designs taking precedence.

### Embroidery and laser engraving

Each page starts with the store’s published range. Selecting a project type
reveals preparation notes and a short checklist from [serviceGuides.ts](src/serviceGuides.ts).
Customers can also bring their own shirts or keepsakes, ask about fabric,
bags and other items, or start an engraving enquiry with a sketch.
The embroidery page reuses the shirt catalogue but keeps the enquiry under
Embroidery. Other published embroidery items appear under **Bags & more**.
The engraving page keeps the plaque designer and offers a separate pricing enquiry.

In browse-only mode, customers can copy a draft or open it in their email app.
The page labels a different branch explicitly if it provides the contact.
The store receives nothing until the customer sends the message. Where online
quotes are enabled, the signed-in form includes the chosen project type and
any item details. The existing service name and availability controls still apply.

`src/storefront.css` holds the public page layouts and responsive styles. The
original logo, Deckers orange and purple sit alongside locally served Outfit
and DM Sans. See [imagery and font credits](imagery.md) for sources and prompts.
For a frontend-only release, pair the JS and CSS paths from the same built
`index.html` in `withFrontendAssets`. Older two-argument wrappers resolve the
matching stylesheet from the static asset binding.

## Review the Deckers catalogues locally

After `pnpm build`, run `node test/real-catalog-preview.mjs` for public listings.
The server binds only to the IPv4 loopback address. The default links are
[Skeldon](http://127.0.0.1:5194/shop/?storeId=1) and
[Rose Hall](http://127.0.0.1:5194/shop/?storeId=2). Set
`STOREFRONT_PREVIEW_PORT` to use a different free local port.

For the shared catalogue review on an already authorized Skeldon client, use
`node test/real-catalog-preview.mjs --shared-stock`. This keeps the public range
intact and adds Rose Hall availability for verified matches. The older
`--with-store-stock` mode is a separate inventory preview that can include
local product rows without website listings. Both modes use the installed
client session and the normal LAN permissions for Store Stock, catalogue
lookups and item images. It cannot pair or sign in a register. The helper
requires a JDK and the matching Maven classes and runtime libraries. From
`SmartStock` run `mvn -q compile dependency:copy-dependencies -DincludeScope=runtime`
if these are missing. For an isolated Maven build set `SMARTSTOCK_PREVIEW_BUILD`
to its output directory containing `classes` and `dependency`.

- The preview reads the public Deckers catalogue once per branch on startup.
  The staff option also reads photos for matching shirt styles. The shared
  preview searches all published SKUs, subdividing any search that reaches
  the 500-row limit. Once a current search fully covers an active shared SKU,
  no recorded quantity means zero available at that store. Ambiguous or
  conflicting matches stay unverified. The older photo preview is a selection only.
  The displayed sync time is in Guyana.
- The shared shop combines published products, custom items and shirt sizes.
  Use [All stores](http://127.0.0.1:5194/shop/?viewStore=all#shop) for combined
  availability. Select a store for the local stock line and the name of another
  store with stock. A transfer enquiry prepares a message for the customer.
  It never sends a message, places an order, moves inventory or reserves stock.
- Every browser request stays on loopback. The server fetches allowlisted
  public photos on demand. It keeps snapshots and photos in memory, disables
  ordering, sign-in and uploads, and rejects other API operations. No store
  records, credentials or photographs are written into the website bundle.
  Keep the staff preview local. Stop it with Ctrl+C and restart for fresh data.
- With this review running, `node test/real-preview-check.mjs` checks the real
  branch links, images, filters and service pages in a new browser context.
  It uses the same Playwright settings as the layout checks below. Leave
  `STOREFRONT_TEST_OUTPUT` unset unless you want local review screenshots.

### Checking a preview against older servers

A Store Stock search only returns inventory rows. The optional staff
check verifies that each zero default corresponds to a synced product
without an inventory row. It never adds or overrides availability.
An authorized operator
on the Skeldon server can run the read-only query in
`test/checked-catalog.sql`. It requires the current verified product and
inventory sync, checks both row counts and returns one JSON value with
only the matching published IDs and SKUs that lack a Rose Hall balance.
Keep server credentials on the server. Keep the result out of source control.

Pipe that value into `node test/real-catalog-preview.mjs --shared-stock --checked-catalog`
on the authorized preview client. A wrong location, changed SKU, duplicate,
conflicting balance or mismatched sync time fails the check. The input is
consumed at startup and never exposed through an HTTP endpoint.
Once the branch servers supply their own availability, the ordinary
`--shared-stock` preview uses those results directly.

## Shared catalogue and stock

The website fetches the public catalogues and preserves the publishing store's
photo and product identifiers. Each branch keeps its own prices and ordering
permissions. The store server checks recent published listings from the other
branch against local inventory, subtracting reservations for regular products.
Product sync copies the catalogue details while stock stays with the store
that owns it. After a unique active product match, a missing inventory row
means zero available for sale, as in SmartStock's View Inventory. It does
not create a balance or record a physical count. A missing product, a
conflicting identity or a stale source remains unverified. A permanent
product key can resolve an empty size label when the SKU, name and colour
agree. Conflicting sizes are never combined. The key is stripped from the
public response.

The optional `stockForListings` field contains only availability labels keyed
by the publishing location, item and, where applicable, variant. Custom item
matching uses stable item and variant keys when offered by both servers.

Only a confirmed sellout at every location earns a sold-out watermark.
An unverified, stale or backup balance gets a stock check prompt. During a
rolling upgrade older stores can still display shared listings, but they
cannot report local stock for missing listings until the updated SmartStock
server is installed there. The staff preview is a snapshot and does not
install server changes.

## Synthetic test storefront

`node test/preview-server.mjs` starts a loopback-only synthetic preview on port
5180. Its company preferences are deliberately labeled examples. It does not
read the running store database or send email. See `../docs/storefront-testing.md`.

Open [the local store](http://127.0.0.1:5180/shop/) after building. Try searching
for “pink mug” or “polo”. The second preview store has different stock and pauses
embroidery and engraving. Set `STOREFRONT_PREVIEW_BROWSE_ONLY=true` before
starting the preview to check contact-only ordering. The optional
`STOREFRONT_PREVIEW_PORT` changes the loopback port.

After building, run `node test/storefront-layout-browser.mjs` for responsive
layout checks against an isolated preview on a temporary port. As with the
other browser checks, install Playwright or point `CODEX_NODE_MODULES` to
the directory containing it. The test uses Edge on Windows and Playwright’s
Chromium elsewhere. Set `STOREFRONT_BROWSER` for an alternate executable.
Set `STOREFRONT_TEST_OUTPUT` to a separate output folder to save the desktop
and mobile homepage screenshots.

The September 25 Windows test installer predates the company-branding changes;
build a new candidate before installation testing of these changes.
