# Orders web workspace

Public address: **https://ordersmanagement.deckers.gy**. The workspace works in
iPhone Safari over Wi-Fi or mobile data. Safari's Share > Add to Home Screen adds
its standalone shortcut with the Orders name and Deckers icon.

The Cloudflare Worker serves only Orders assets and forwards allowlisted employee
authentication and Orders requests through the existing store tunnel. The gateway
stays bound to loopback; PostgreSQL remains the local store authority. The active
store server, employee gateway, and tunnel must be online. Order data is not cached
for offline use.

## Pair a browser

1. On the store server, open **Orders Dashboard > Pair Orders Device** using an
   account with the existing device-management permission.
2. Start the shared employee gateway if needed and wait until it is running.
3. Enter a browser name, select **Generate Activation QR**, and scan it on the
   intended iPhone/browser. The QR uses the public Orders URL, expires after ten
   minutes, and can be redeemed once. Its token stays in the URL fragment until
   redeemed; it is not sent in asset URLs or referrers.
4. Sign in with the employee account and complete authenticator verification if
   required by the existing employee gateway policy.

Browser approval and revocation are shared with the employee gateway. Approval
alone grants no employee permissions. Revoking a browser or stopping that gateway
prevents subsequent Orders requests. The LAN picture-app QR cannot authorize this
public site; pair again using the new Orders flow.

## Permissions and operations

- Remote sign-in requires the existing `ACCESS_EMPLOYEE_WEB` permission.
- Queue, delivered orders, and details require `ORDERS_MANAGER_DASHBOARD` or
  `MANAGE_CUSTOM_ORDERS`.
- Assignment and status changes additionally require `MANAGE_CUSTOM_ORDERS` or
  `CUSTOM_ORDER_OVERRIDES`, enforced by the server on every request.
- Employees must be assigned to the active server's store. Client-supplied store
  identifiers cannot select a different store. Overseas orders are excluded.
- Assignments reuse the desktop domain service, transactions, validation, and
  audit history. All authenticated remote reads and writes require a CSRF token.
  The gateway checks the origin, browser approval, active user, permissions, and
  session expiry. No server credentials are sent to the iPhone.

The workspace supports active-order search and status filters, summary metrics,
seven days of delivered orders, details, and assignment/status updates. Creation,
pricing, payments, line production/delivery, returns, and cancellation continue
through the existing desktop workflows.

## Cross-store orders

Use **Assign to another store** on a saved custom order and choose the inventory
store for each stock-backed item. A stock change stays pending until the
destination confirms the deduction. Each item can change stock sources before
production or delivery starts. The original store owns the order. Both stores
can see the balance, history, files, and proofs and can record delivery with
the line-delivery permission. Cross-store rows are highlighted in Orders.

On the assigned store's desktop, open **Cross-store Orders** and use **Register
actions** to take payments, reverse payments, issue refunds, return items, or
cancel an order with the existing permissions. Cash entries appear in the
drawer where the money was handled. Check a pending transaction before
repeating it. Either store can update production, due dates, notes, and item
instructions. The assigned store can duplicate or remove editable units and
finalize pricing for saved items. Catalog replacements and changes to print
add-ons during final pricing use the original store's editor.

This workflow requires an active employee gateway and a managed store peer
route on both store servers. Use the updated network provisioner and rerun
managed network provisioning on each participating server to receive the
dedicated custom-order peer credential. The assigned store refreshes its shared
queue in the background. Previously opened details remain available with a
stale indicator if the origin is temporarily unreachable. Delivery and file
access require a live connection to the originating store.

## Deployment and verification

`cloudflare/smartstock-orders/wrangler.json` binds the public custom domain.
Deploy with the repository's installed Wrangler using that config. Assets have
an explicit allowlist.

Install the updated SmartStock server through the normal approved deployment
workflow. Publishing this Worker does not update the installed Java server.
`/employees/health` reports `SERVER_UPDATE_REQUIRED` until the store gateway
supports Orders, or `STORE_UNAVAILABLE` when it is offline. The frontend shows
that state before accepting a sign-in.

From the repository root, run:

- `node --test SmartStock/test/web/orders.test.cjs`
- `node --test SmartStock/cloudflare/smartstock-orders/test/gateway.test.mjs`
- The normal Maven, security, and whitespace gates.

Live verification still requires a separate iPhone: scan the new QR, switch to
mobile data, sign in, open an order, save an assignment, inspect the audit record,
and confirm revocation denies further requests. Also check Add to Home Screen.

## Printed order label scanning

Use **Scan label** next to search to scan the Code 128 barcode printed on custom
order labels and slips. A matching active order opens immediately. If the order
is not in the loaded queue, the authenticated `/orders/lookup` endpoint performs
an exact lookup at the employee's assigned store, including historical delivered
orders. Delivered and cancelled orders remain read-only in the assignment form.
Typing an order number and pressing Enter follows the same lookup, including
keyboard-style barcode scanners.

The scanner uses the rear camera, with a take/choose-photo fallback. Decoding
runs entirely on the device; camera frames and photos are not uploaded. Camera
tracks and decoding stop when the scanner closes, the page becomes hidden, or
the employee signs out. Safari camera permission is required for live scanning.
Physical iPhone camera and printed-label verification remain separate checks.

The vendored `orders-barcode.js` is the npm `@zxing/browser@0.1.5` UMD bundle.
Its package SHA-512 integrity was verified before extraction. Bundle SHA-256:
`b5ad3df920738ca7adcb74508d7e6b6a5b9024993fb9a0c702da1ad8964eca07`.
MIT and bundled ZXing/text-encoding licenses accompany it in
`orders-barcode-LICENSE.txt`. No external CDN is needed at runtime.
The decoder test fixture was generated using SmartStock's
`ReceiptBarcodeRenderer.renderCode128("CO-1042", 552, 112)` with sample data.

## SmartStock branding

Orders uses the shared `DeckersPalette` purple (#7022a8), orange (#ff5b00), lime
status accent, and light surfaces. Signed-in company details come from
`ServerCompanyCustomizationRepository.loadReceiptSettingsForLocation`, including
the saved company name/logo, motto, and location contact/address lines. No separate
company profile is maintained by this web app. Only bounded PNG/JPEG logos are
returned inline through the authenticated dashboard response. Before sign-in, `/employees/branding` loads only the company identity already
published by SmartStock at www.deckers.gy. It forwards no employee cookies, and
returns only company name, logo, motto, address, phone, and email. The installed Java server must include this branding update.

The pre-login branding route remains independent of the installed employee gateway
so the login page can show company branding while the gateway is being updated.
The iPhone icon uses versioned `orders-icon-v2-*` PNGs rendered from the editable
`orders-icon-source.svg`: an order clipboard, barcode, and completion checkmark.
If an existing iPhone Home Screen shortcut retains its old icon, remove that
shortcut and add Orders again from the refreshed Safari page.
