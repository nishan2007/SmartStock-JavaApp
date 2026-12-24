# Automatic store network provisioning

The central Cloudflare broker is deployed. The application-side integration is staged
source and has not been published or installed as an application update. Skeldon's
separately installed renewal remains active. A live Skeldon pilot verified signed
registry authorization and issued a trusted certificate through the broker, without
changing the running browser identity or website settings. Rosehall has not been piloted.

## Assigned store addresses

For the database location ID `N`, the broker assigns:

| Purpose | Hostname | Destination |
| --- | --- | --- |
| Store Wi-Fi / LAN | `store-N-lan.deckers.gy` | Reserved private IPv4, browser HTTPS port 8444 |
| Staff website / Deckers home-screen app | `store-N-web.deckers.gy` | Outbound tunnel, loopback employee listener on 8450, `/employees` only |
| Administrator maintenance | `store-N-admin.deckers.gy` | Outbound tunnel, loopback SSH on 22, Cloudflare Access and existing SSH authorization |
| Store Keys relay | `store-N-keys.deckers.gy` | Outbound tunnel, loopback HTTPS on 8451, exact `/v1/store-keys/peer` path |

These are distinct security boundaries. Neither the HTTPS register API on 8443 nor the
LAN browser listener, database, printers, cash drawers or network probe is tunneled.
Cloudflare holds the website edge certificate. The store generates and keeps its own
LAN certificate private key. The tunnel validates its HTTPS upstream using the public
register certificate and a certificate-matching server name; TLS verification stays on.

The broker uses the existing cloud **coordination registry**, not the live POS database.
Each request is signed with the existing register TLS identity. The broker checks its
fingerprint, store assignment, PRIMARY role and generation against the registry on every
operation. Requests expire after two minutes and cannot be replayed. The store cannot
choose another store's hostname or alter unrelated DNS. A replacement server fences the
previous connector before moving its DNS records; old live SSH sessions still require
explicit termination during handover. Registry unavailability denies new cloud changes
and does not stop local store operations.

The Store Keys relay reuses managed remote provisioning when `PROVISION_STORE_KEYS` is
enabled and the server reports the dedicated listener running. The broker verifies
the source’s signed request and both server registrations, including the destination
generation. It signs the forwarded request using a credential for that destination.
The server saves that credential in its OS credential store. An unenrolled, fenced,
or offline destination cannot serve keys through the broker. The destination’s live
database remains the authority, and register HTTPS port 8443 stays on the LAN.

## Central deployment requirements

Deploy `cloudflare/smartstock-network-provisioner` as a separate production Worker with
its `StoreNetwork` Durable Object binding. Configure these values through deployment
settings or the secret manager, never committed files:

- `CF_ACCOUNT_ID`, `CF_ZONE_ID`: the approved Deckers account and zone.
- `CF_API_TOKEN`: central token restricted to that zone's DNS editing and the account's
  Tunnel and Access application/policy operations. It is never sent to store servers.
- `SUPABASE_URL`, `SUPABASE_SERVER_KEY`: production coordination project and server-only
  RPC credential. This credential is not an employee token and never goes to registers.
- `ADMIN_ACCESS_POLICY_ID`: a pre-approved reusable **Allow** policy with explicit users
  or groups. Require provider MFA or configure independent MFA on the policy for
  every login with an authenticator app or security key. Email PIN alone cannot
  satisfy the provider MFA rule. Keep MFA enabled on the administrator applications.
  No Everyone or Bypass policy.
- `ADMIN_ACCESS_TEAM`: the Cloudflare Access team name.
- `ADMIN_SSH_PUBLIC_KEYS_JSON`: approved maintenance **public** keys, without comments or
  authorized-keys options. Private SSH keys remain only on authorized operator computers.

The production configuration enables LAN and remote provisioning following operator
approval of central credentials and an owner-only MFA policy. Older installed server
code can complete the LAN pilot but cannot enable remote routes: the broker requires
the updated client's managed-routing capability. No production store tunnel has been
created by the broker yet. New deployments must review CA terms, token permissions and
the actual Access policy before enabling either flag.
No broad zone credential needs to be installed on Rosehall or future store servers.

## Windows server onboarding and updates

### Managed SmartStock and storefront connectors

In this candidate, completing Server Setup schedules provisioning in the background.
A new Windows primary with untouched Employee Web settings gets its fixed managed
staff address. Existing installations keep their saved Employee Web setting and
origin. The wizard checks the managed employee listener with a store-specific
health response. Pending health does not prevent local register setup.

The packaged server uses `SmartStockManagedNetworkTunnel` for SmartStock and
`SmartStockManagedStorefrontTunnel` for approved storefront origins. Each has its
own connector ID and protected token. During a pilot the legacy tasks may still
run. Removing them requires a verified route inventory and a separate cutover.
Windows still starts the installed background server at sign-in to its service
account. Test both the restart and sign-in sequence on each isolated server.

The selected LAN adapter is tracked by its hardware address. A new preferred
private IPv4 address on that adapter is reconciled under the same DNS name, with
a 60-second DNS TTL and background reconciliation. If the adapter disappears
or has multiple eligible addresses, the wizard can select it again. Reserve the
address in the router when possible. External connector setup can continue
while the LAN address or its DNS record needs attention. Register LAN discovery
and mobile HTTPS still require separate device verification after a subnet change.

### Isolated rollout settings

Use the two registered test primaries and a mock or isolated DNS zone before any
live route changes. The checked-in opt-in flags are off for the new storefront,
peer routes and managed store directory.

| Setting | Effect |
| --- | --- |
| `PROVISION_STORE_PEERS` | Enables identity-signed broker relay for Overseas Orders and loyalty on eligible Windows primaries. Existing explicitly configured peer secrets take precedence. |
| `PROVISION_STORE_DIRECTORY` and `MANAGED_STORE_DIRECTORY` | Publish each registered primary's store name and ID once the managed employee HTTPS endpoint identifies that store. Allow the Deckers gateway to read the directory through its service binding. |
| `MANAGED_EMPLOYEE_STORE_ID` | Routes the home/sign-in and existing standalone staff Worker paths to the chosen managed primary. Configure and verify company device approval separately on that primary. |
| `PUBLIC_STAFF_STORE_ID` | Store 1 serves the public Scheduler and Careers hosts over its managed network tunnel. Keep the original host headers and verified TLS. Employee apps use `store-1-web.deckers.gy` directly. |
| `SMARTSTOCK_AUXILIARY_ROUTES` | Central JSON map keyed by numeric store ID. `studio`, `scheduler`, `careers` or `wallet` set to `true` prepare only those paths at `store-N-support.deckers.gy`. Test exact public hosts, cookies, source-IP handling, callback paths and origin policy before pointing existing front doors at them. |
| `PROVISION_STOREFRONT` and `STOREFRONT_STORE_IDS` | Approve which store IDs receive a separate storefront connector. The store must have an authorized PRIMARY server. |
| `PROVISION_STOREFRONT_ENROLLMENT` and `MANAGED_STOREFRONT_ENROLLMENT` | Enable first-time enrollment at the broker and storefront Worker respectively. The broker grants each approved primary its own key, and Windows saves it with the protected storefront settings. The Worker reads registrations through the private `StorefrontDirectory` service binding. |
| `MANAGED_STOREFRONT_ORIGINS` and `MANAGED_STUDIO_ORIGINS` | Migrate legacy origins to their named routes after staging. Automatically enrolled stores already use both named routes. |

Configure the broker's `STOREFRONT_SESSION_KEY` secret once for the company. Use
the existing storefront session key if the company already serves customers,
or start with a new random 32-byte key encoded as Base64 for a new company.
Individual stores receive distinct origin keys automatically. The storefront
Worker does not receive the session key. Leave existing explicit origins and
their credentials in place during staged rollout. They take precedence for
their store IDs until migration is approved.

### Reducing directory reads

The network provisioner's optional `ENROLLMENT_REVISIONS` D1 binding uses the
schema in `cloudflare/smartstock-network-provisioner/enrollment-revision.sql`.
Use a separate database per environment. Each row contains a store ID and a
random revision. Keep all credentials out of this table.

The private Worker can reuse an origin for up to 120 seconds within one
running instance. It checks the live primary registration, generation,
certificate fingerprint and current D1 revision on each reuse. Missing or
unreadable revisions send the lookup back to StoreNetwork. If the registry
cannot verify the primary, the directory omits the entry.

Before replacing a server or clearing an enrollment, StoreNetwork deletes
the revision in its serialized provisioning queue. If that write fails,
provisioning must retry before reporting success. To force a fresh read,
delete the affected revision row. Do not restore old revision values.
Deployments without the binding perform direct lookups.

For staging, deploy the broker first so its named service entrypoint exists,
then deploy the storefront Worker with that binding. Enable enrollment on both
staging deployments, approve the two test store IDs centrally, and run each
Windows wizard. Verify the storefront can authenticate and synchronize each
store before enabling any production rollout switches.

The public installer Worker in this checkout serves verified downloads from
its artifact bucket without a store login. Admin Web Status checks that endpoint
independently and reports managed staff HTTPS when available. For legacy live
deployments verify installer behavior before retiring their previous origin.

Pilot both directions for Store Keys, Overseas Orders and loyalty. Check a
lost response after a mutation with its original request ID. Stop each test
connector, change one store's IP, check the other store remains reachable, and
exercise a verified replacement that fences both old connectors. Continue to
verify the OSV binding, SmartDrive, shopper sessions, Studio links and scheduled
jobs before moving any existing public hostname. Keep the old origins available
until store-specific acceptance is complete.

The packaged background server starts the provisioning watcher in production only.
Registers, Development/Test instances and inactive server roles cannot start it.
Registration with the existing Server Setup Wizard and a verified PRIMARY assignment
are prerequisites. The watcher runs outside the Swing event thread and retries every
minute. A cloud provisioning failure does not block LAN startup or local sales.

If the server has exactly one usable physical private IPv4 address, setup can select it.
When there is more than one, choose **Store network address** in the final Server Setup
step. Advanced repair can use the machine-local file
`~/.smartstock/network-provisioning/network.properties` with `lan.address=<chosen-IP>`.
Confirm the router reservation when appropriate. The wizard uses the address
advertised by Windows and the watcher republishes a changed preferred address on
the same adapter. Check that staff Wi-Fi can resolve that hostname and reach TCP
8444 on the server.

The watcher uses packaged PowerShell resources, a pinned Posh-ACME release from
PowerShell Gallery, and a custom DNS-01 plugin. The plugin signs narrowly scoped broker
requests using the installed Java runtime. It never receives the central Cloudflare
token. Certificate data and DPAPI passwords stay outside application/rollback folders.
Successful changes reload only the mobile browser listeners, preserving the register
certificate and LAN API. A known standalone legacy renewal task is disabled only after
normal HTTPS verifies the new running browser identity, preventing duplicate renewers
from repeatedly restarting the service. Existing employee origins are preserved during
migration; managed origins are accepted only for this server's assigned store. New
employee listeners follow their managed origin automatically;
the existing administrator's employee-web enable/disable setting is preserved.

The background server provisions the tunnel before requesting or renewing the LAN
browser certificate. After a restart it resumes the installed connector after the
background server authorizes the local store and confirms the PRIMARY role. The
existing Windows background service starts at sign-in to the server account, so a
Windows restart still requires that sign-in. Employee Web App follows its saved
Start or Stop setting.

The connector token is scoped to this server's tunnel. `cloudflared --token-file` needs
an owner-only plaintext token file; its parent directory allows only the server user
and SYSTEM. Tokens never appear in process arguments, endpoint summaries or repository
files. The managed connector task runs under the same logged-in Windows user as the
existing background server. Server shutdown and inactive roles stop the managed connector.

For a new local Windows server account, elevated production setup installs Windows
OpenSSH Server, binds it only to loopback, disables password authentication and limits
login to the server account. It does not overwrite an existing SSH configuration.
The watcher installs only centrally approved public keys into its marked managed block,
preserving unrelated keys. Existing SSH installations need their authorization checked
separately. Domain-account SSH setup is not automated.

Public SSH host keys are published only after a request signed by the registered server;
the broker checks current PRIMARY ownership again on each host-key lookup. The
`tools/connect-store-server.ps1` helper retrieves that verified binding and keeps strict
SSH host-key checking on while connecting through Cloudflare Access. Private host keys
never leave the server. Remote work still requires an authorized session, Access/MFA
login and the operator's approved SSH private key; this does not create an unattended
assistant account. Access can be revoked centrally. Mac server onboarding is not
implemented by this Windows provisioning watcher.

New pairing QR links use the current store's managed website address. Existing shared
`deckersapps.deckers.gy` installations continue using their existing gateway; changing
that single-store gateway is a separate migration. Moving an existing phone to another
origin may require normal administrator re-pairing. Do not silently copy browser sessions
or select a store from an unsigned query parameter.

## Rollout and verification

Validation completed: the Worker security suite, Maven suite and final provisioning/
installer tests passed; repository security and whitespace checks passed. The Windows
packager produced a model-free update ZIP and all-in-one installer with verified sizes
and SHA-256 sidecars. These are validation artifacts using the existing shared version,
not a newly published release. An isolated per-user install with a separate Development/
Test profile launched and opened the packaged server wizard. The test installation was
removed afterward and original shortcuts were verified/restored. This smoke test did
not run production database setup, change live store services, or exercise elevated
OpenSSH installation. Rosehall, iPhone, external Access/MFA/SSH, handover, and hardware
checks below remain outstanding.

Skeldon's already verified static address is saved as its future managed network
selection. Rosehall's address must be detected or selected on that server; do not copy
Skeldon's address to Rosehall.

1. Run Worker security tests, Maven tests and the repository security gate. Build the
   platform package using the release guide; this source change does not authorize release
   publication or replacing live stores' installed applications.
2. Configure the broker's secrets and Access policy, deploy to a pilot environment, and
   verify the real registry RPC and Cloudflare APIs with a registered pilot PRIMARY.
3. Test unsigned, expired, replayed, wrong-store, standby and replaced-server requests.
   Confirm unrelated DNS conflicts stop setup instead of overwriting records.
4. Verify normal DNS and trusted HTTPS from a second device and an iPhone home-screen
   app. Start at the shared Deckers address with another workspace store selected
   and verify that the app finds the store on Wi-Fi and offers the correct switch.
   Confirm an authenticated local-only screen and an off-LAN denial.
5. Verify the actual connector task, approved-user Access/MFA login, unapproved-user
   denial, SSH authorization and pinned host key from outside the store network.
6. Exercise real renewal, restart, store handover and rollback. Check logon-start tasks
   after a Windows restart. Inspect `network-provisioning/last-run.log`, `status.txt` and
   the non-secret `endpoints.json` for readiness; configuration alone is not live proof.

Do not delete identity keystores or models for rollback. Disable central provisioning,
stop the managed connector task, and restore the saved browser/employee settings only
after checking which server is still the approved PRIMARY. Keep a working LAN identity
and a renewal path throughout the rollback.
