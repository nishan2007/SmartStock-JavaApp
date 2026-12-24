# Deckers employee workspace

The shared mobile workspace provides the plum, lavender and warm-white Deckers
home, employee login, MFA, app search, account controls and a standalone web-app
manifest. The permanent Time Clock root opens this home. Existing staff-app
addresses remain valid. The Add Item and Receiving Inventory tiles belong to the
same grid as every other authorized app.

## Web Status

In Mobile Management, enable **Administration · Web Status** on the approved
device. The employee needs Device Management permission and an assignment to
the selected store. Each request checks the current grant, role and assignment.

Open **Web Status** to view store server usage, public connections and local
services grouped under Deckers Web App, Customer Website, PICS Web App and
Store Infrastructure. The PICS page check reads the public uploader without
sending a photo. Photo uploads share the Storefront listener and report their
own request counts and server errors. A running listener does not verify the
entire upload route. Tap a row for details or choose **Issues** to include stopped services,
current failures and recorded HTTP server errors. The screen checks every 15
seconds while visible. Phones share a read-only snapshot for up to five seconds.
Start, Stop and Restart remain available only on the active server console.
If the employee gateway itself is down, use the desktop screen to diagnose it.

## Approval and authorization

Device Management → Mobile Management remains the single approval authority.
The existing device, app-grant, credential and single-use handoff records are
reused. No new database schema, device approval, register credential, or cloud
store database is introduced.

The workspace requires an employee session before listing apps. Both listing and
opening an app check its current device grant and current employee permissions.
An administrator enabling an app for a phone does not grant that employee a role
permission. Existing app APIs retain their authorization and MFA requirements.
Changing grants or revoking a phone applies to subsequent protected requests;
returning to the workspace refreshes its available apps.

Each store uses its approved employee session for all workspace screens.
`DeckersScreens` supplies the existing templates and controllers as mounted
screens inside the same document, with scoped DOM/CSS and a persistent Deckers
header, Home action and Account navigation. There are no child iframes and no
page navigation when opening a tile. Screen exit removes listeners, timers,
observers and camera streams. Existing unsaved-change guards run before leaving.

Screen requests go to the active store and use that store's employee cookie. The server validates
current employee permissions, current device grants, session expiry and CSRF on
every screen operation, then dispatches through the existing workflow services.
Mobile operations use the parent employee session identity without a second
mobile login. Scheduler keeps an internal, non-bearer bookkeeping row for its
existing idempotency table; no second browser token or scheduler login is issued.
The common login honors either configured employee or scheduler MFA requirement.
Independent legacy app addresses and authentication remain available until phone
acceptance is complete. Order Design includes an order-number chooser.

Installed iPhone web apps can use **Use existing iPhone pairing** to connect the
Deckers workspace to the existing approved device. The `WORKSPACE` link purpose
does not become an app grant and cannot authorize an app API. It only links the
isolated browser storage to the same device record. Employee sign-in still applies.

## Employees

Enable **Employees** in Mobile Management for the approved device. The signed-in
employee also needs `EMPLOYEE_MANAGEMENT` and an assignment to the selected
store. Employee History has a separate grant. The `EMPLOYEES` screen uses the
authenticated workspace `staff` route and the store's existing administration,
application, payroll settings and badge services.

The directory opens first. Applications includes the registration QR, review
history, applicant messages, internal notes and hiring. The count includes open
applications and hires awaiting activation. Use the store's registration settings
to enable the public portal. The phone can download a badge PDF for printing.
Confirm the print only after it succeeds. Magnetic stripe writing and NFC
programming and testing use the connected desktop register.

Run `node SmartStock/tools/test-staff-workspace.cjs` with Playwright and Chrome
for an isolated screen check. Set `STAFF_PREVIEW` to an existing output folder
to capture the mobile views. The fixture uses fictional records and no store.

## Override Codes

Enable **Override Codes** for the manager's approved browser in **Device Management → Mobile Management**. In Deckers, select the destination store and open **Override Codes**. Enter a reason, generate a code, and copy it to share with the employee. The store derives the available approvals from the signed-in employee's permissions at that store.

The register employee can enter the code in **Make a Sale** or in an applicable manager approval dialog. The first eligible register session attaches the code to the current transaction. Enter it within 10 minutes and use it within 30 minutes of entry. A custom-order override follows the saved order across edits. Use **End Override** on the register or **Revoke** in Deckers to end it early.

## New custom orders

Open **Orders → New custom order** on an approved Deckers device. The current
employee needs **Create Custom Order**. **Manual Custom Order Entry** also enables
manual base items. Search or scan the store catalog, choose quantities by variant,
and add printing from the current material and size presets or enter custom dimensions
and a print price. Use **Customize each item** on an add-on to enter a different name
or instruction for each physical item in each size.

The store quotes the cart again before submission. A price change requires review
before placing the order. Select an existing customer or create a new account,
set the due date, and place the order. The server records zero down payment and
the full outstanding balance. Accounts that require deposit or credit authorization
still follow the store's account rules. Staff collect payments through the existing
register workflow.

For company-use orders, employees with **Record Stock Expense** can choose
**Business order · Store expense** in the cart or select the expense account on
the due date screen. Enter the
representative's name and sign on the review screen. The order posts to the
selected store's expense ledger with zero down payment and zero balance due.

## Store selection

The store serving the workspace is the initial **Workspace store**. A registered
Rosehall workspace starts at Rosehall. Changing **Workspace store** sets the
default for the session. **Open next app at** applies to one screen and its
related actions. Returning Home restores the workspace store. All screens use
the same Deckers interface while their operations run on the selected store server.

Cross-store use requires a working managed web tunnel, device approval, and a
matching employee account at the selected store. Company-approved browsers can
use the shared Deckers sign-in to start a session at the selected store. The
destination checks the employee's local assignment, permissions, and MFA
requirement before issuing its own session. An older session without verified
assurance or a store with a stronger MFA requirement still prompts for sign-in.
Existing role and LAN Wi-Fi requirements apply.
The separate store selector inside Overseas Orders uses its documented
server-to-server routing when used to change stores from an open Overseas screen.

### Company browser approval

When company approval is enabled on `deckersapps.deckers.gy`, issue and manage
Deckers browser approvals in Mobile Management on the server behind that address.
That list is the authority for every participating store in the shared workspace.
A company-approved browser can switch stores without another pairing QR. Each
store still checks the employee's assignment, permissions, and sign-in or MFA.
Revoking a company browser or changing its app grants affects subsequent requests at
every participating store. Existing approval on the shared address is reused. A
browser that was paired only on a store-specific hostname needs a company pairing
or re-pair link once. Standalone store-specific pages retain their local approval.

Update the shared Employee Web server and all participating store servers first.
Set `SMARTSTOCK_COMPANY_DEVICE_AUTHORITY=true` in the shared Employee Web server's
service environment only. Restart that service so company pairing links open the
shared address. Then enable `COMPANY_DEVICE_APPROVAL` in the Deckers gateway and
include each participating store in `STORE_NETWORKS`. Verify a company pairing,
cross-store sign-in, assigned-store access, LAN-only workflows, and central
revocation before broad use. If the approval authority is unreachable, the shared
workspace cannot verify approval at another store.

The production Deckers gateway has company approval enabled. When a selected store
returns HTTP 503 with `DEVICE_APPROVAL_UNAVAILABLE` during session lookup, workspace
loading or screen opening, the gateway repeats that read at the same store after
1, 3 and 7 seconds. It stops scheduling retries after 14 seconds to leave room for
the store's approval lookup. Each attempt checks current approval. Login, MFA,
logout and screen API operations are never replayed. If the error persists, check
the selected server log for `Company device approval unavailable` and compare it
with requests to `/employees/mobile-management/company-device` on the shared gateway.
This error alone does not mean the browser needs to be paired again.

## Store network check

On the shared Deckers address and managed store workspaces, the browser checks the
configured workspace store and stores assigned to the signed-in employee. It uses
each store's `store-N-lan.deckers.gy` DNS name over HTTPS on port 8444 and verifies
that the responding primary identifies itself as that store. The check sends no
cookies and provides no authorization. When a different store is reachable and
opening a LAN-only app at the workspace store fails, Deckers offers to switch
stores. Store sign-in, device approval and the current store's own LAN proof still
apply after switching. When more than one store responds, use the store selector.

Every participating store needs its managed LAN hostname, trusted HTTPS listener,
and managed staff website. Use the [store network provisioning guide](automatic-store-network-provisioning.md)
to publish the correct private IP for each store. The browser uses DNS each time
it checks the network, so no browser configuration changes when the store IP changes.
Run **Status → Mobile Item Web App** on each store server to confirm its LAN
listener is enabled. Update the server behind the shared Deckers address for
the browser policy and launcher. The shared Deckers gateway serves both the
workspace page and its launcher from that server.

All existing LAN-only workflows, including Add Item and Receiving Inventory,
remain selectable in the grid. Tapping one obtains an authenticated, short-lived
challenge bound to the employee, device, app and source origin. The browser then
contacts the store's HTTPS Mobile Items UI listener directly, without cookies.
Only a non-forwarded local peer on that listener can verify the challenge.
Public staff gateways do not expose the verification endpoint.

Opening a stock screen and every subsequent stock operation require a fresh
verified proof, consumed once. Device and employee authorization are rechecked
before the existing local workflow runs. Proofs expire after 30 seconds, are memory-only, and are bounded in number.
They do not queue inventory changes or contain pairing/session credentials.

If the listener cannot be verified, the browser shows **Connect to the store
network** and names the store it tried. Camera, certificate trust, browser local-network
permissions, and the listener's installed state remain real-phone verification
steps. The original standalone stock APIs retain their LAN boundary. The shared screen
API requires the verified direct-LAN proof for every stock request.

## Delivery and verification

Ship the Java services and shared-mobile resources together with the updated
Time Clock, Orders, Inventory, Customer Accounts, Balance Sheet and Overseas
workers. Existing native app resources and services are retained. This work does
not remove the individual apps. Deployment receipts are recorded in the release notes.

`DeckersScreensTest` checks all screen controllers and app-operation boundaries.
`DeckersWorkspaceTest` tests the device/role intersection and proof binding/replay.
`MobileDeviceServiceTest` exercises approval, mutable grants, revocation and
installed-workspace linking on the explicitly isolated mobile test database.
`PhoneMinutesIntegrationTest` exercises real HTTPS employee handlers and LAN
preflight/proof verification against a disposable local database and TLS profile.
It also opens all 14 screen descriptors and exercises stock and Scheduler through
one parent employee session, missing CSRF, cross-app denial and proof replay.
It also changes app grants through the actual Mobile Management HTTPS API,
observes workspace visibility, completes a verified Receiving launch, rejects
proof replay, checks employee-role revocation and revokes the phone through that
same administration API. No second device approval is created.
Gateway tests cover assets, checked origins, cookies and blocked public probes.

`node SmartStock/tools/preview-deckers-workspace.mjs 4173` starts a loopback-only UI
fixture with production HTML, CSS, JavaScript, icons and fictitious employee data.
It never connects to a store database or Supabase. Browser scenarios use
`?scenario=login`, `mfa`, `unapproved`, `limited` or `empty`. Its app destination
and authentication responses are fixtures, not a production store deployment.

Visual evidence and the selected reference are in `output/deckers-workspace/` at
the repository root. The existing project-level design QA files are preserved;
the feature report is `docs/deckers-workspace-design-qa.md`.

## Brand assets

The header uses the existing `Images/Deckers.png` unchanged. Orders and Inventory
reuse their existing web-app PNGs. The remaining charcoal tiles use the existing
bundled Font Awesome font and retain its license. No new external font or icon
request is required.

The home-screen icons are saved in `src/shared-mobile/deckers-180.png`,
`deckers-192.png`, and `deckers-512.png`. They were prepared with built-in image
generation from the existing Deckers logo, then resized for the manifest. Prompt:
“Create a production web app home-screen icon PNG, square 1024x1024, completely
flat uniform dark charcoal #25272b background. Place the exact attached existing
Deckers multicolor wordmark centered, unchanged in lettering spelling shape and
color, preserve its original wide aspect ratio and include the whole logo.
Wordmark should occupy 84 percent of square width with generous charcoal top and
bottom padding. No other symbols letters labels borders gradients shadows bevels
rounded corners phone frame or UI. This is asset preparation using an existing
brand logo, not a logo redesign.”

## Per-device sign-in persistence

Login persistence is controlled by administrators in **Device Management → Mobile Management**. Select a phone, toggle **Keep employees signed in on this device**, then review/save the change. The default is off. The employee login has no persistence checkbox and employee-supplied preferences are ignored.

The server reads the approved device policy when sign-in completes, including after MFA. A policy change ends that device's existing workspace sessions, requiring a fresh login. Other devices keep their own policy and sessions. Renaming/editing apps from an older client preserves the existing login policy.

Off uses a Secure HttpOnly browser-session cookie and an authenticated keepalive logout on page exit/reload. App switching does not log out. Crash, force-stop or network loss can prevent the exit request; 15-minute idle and eight-hour maximum limits remain the fallback. On uses a persistent Secure HttpOnly cookie and rolling 400-day inactivity limit. Device revocation, account disablement and employee permissions still apply on requests.

The device-policy migration is included in the local baseline and both existing-store upgrade paths. No browser/Auth tokens are copied to registers or cloud mirrors. Real iPhone close/reopen and force-stop behavior remain separate installed-device acceptance checks.
