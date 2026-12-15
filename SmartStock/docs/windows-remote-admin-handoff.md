# Windows handoff for Remote Admin store switching

**15 December 2026 · Windows 1.1.204 · Server installation pending**

The published 1.1.203 was built before the Mac merge. Install **1.1.204
(101204)** on the active Windows server first. The hosted Remote Admin
endpoint is **remote.deckers.gy** on HTTPS port **443**. Until the primary
connects, its health check returns 503.

### Hosted connection

The production primary at location 1 opens an outbound WebSocket over TLS.
The Worker verifies a new signed challenge against the approved server's
public key in its protected `PRIMARY_SPKI` binding. A change of server key
requires operator verification of the replacement key and binding update.
Never upload a private key. The Worker holds pending requests in memory,
and the server checks its primary role on every call. No inbound firewall
change, separate Windows service or public register listener is needed.
Set the service JVM option `-Dsmartstock.remote.disabled=true` to disable
the connector on restart. Remove the Worker binding to disable new connections.

The hosted route list covers device enrollment, employee sign-in, store
switching, reports, catalog lookup, status and update checks. Local-only
actions and routes outside that list stay unavailable. Run the tests in
`cloudflare/smartstock-remote-admin/test` with the sibling update Worker's
Wrangler dependencies installed. Validate the live endpoint after installing
the server update, then use the Mac acceptance steps below.

The Mac desktop was upgraded from 1.0.79 to the published 1.1.202
(build 101202, Mac release 480). Its existing profile and background service
were left alone. No live gateway, Windows service, store database, DNS,
tunnel, device enrollment or release selection was changed for this handoff.

## What Windows needs

The combined `codex/v1-schema-baseline` branch includes the Mac work through
`51e07272` and the Windows 1.1.203 changes. Commit
`73e66b1` contains the shared server and client fix. The follow-up adds
the local database restriction and repeatable tests. Windows release 479
also says 1.1.202, but predates the fix. Reinstalling it will leave the
old switching code in place.

- The old `POST /v1/sessions/switch-store` path tried to use a store switch
  as a new authentication source. PostgreSQL rejected the session.
  `LanApiServer.rotateRemoteSession` now revokes the old token and creates
  its replacement in one transaction. It retains the sign-in method and
  expiry limits. A denied switch leaves the current session usable.
- The session follows the selected store. The device keeps its approved
  enrollment store. An active employee must have access to the selected
  location. The gateway checks this on subsequent requests and continues
  to block physical register actions.
- Setup, readiness and the running gateway now use the same local PostgreSQL
  check. A pooled cloud URL in an old gateway configuration will be refused.
  Keep the service account, local store profile, credentials and identity
  on the authorized primary. No change to the allowed authentication
  sources or production data is needed for the switch fix.

## Validate from the Windows clone

Check the working tree first and preserve any local work. From a clean
clone, validate the combined branch.

```powershell
git status --short --branch
git fetch origin
git switch codex/v1-schema-baseline
git pull --ff-only origin codex/v1-schema-baseline
git log -2 --oneline
git merge-base --is-ancestor 51e07272 HEAD
if ($LASTEXITCODE -ne 0) { throw "Missing the store switching fix" }

$pgBin = 'C:\Program Files\PostgreSQL\17\bin'
mvn -q -f SmartStock/pom.xml "-Dsmartstock.test.remoteAdminPgBin=$pgBin" test
if ($LASTEXITCODE -ne 0) { throw "SmartStock tests failed" }
[xml]$report = Get-Content -Raw SmartStock/target/surefire-reports/TEST-services.RemoteAdminHttpsIntegrationTest.xml
if ($report.testsuite.tests -ne 3 -or $report.testsuite.skipped -ne 0) { throw "All three HTTPS cases must run" }
mvn -q -f SmartStock/pom.xml "-Djava.awt.headless=false" "-Dtest=RemoteAdminMenuTest" test
if ($LASTEXITCODE -ne 0) { throw "Remote Admin menu test failed" }
git diff --check
```

Run `SmartStock/tools/security-check.sh` from Git Bash or WSL. Use JDK 17+
and the actual PostgreSQL **binary directory** on the test workstation.
The HTTPS report must show **three tests run, zero failed, zero errors and
zero skipped**. Without an opt-in setting, this suite is skipped.
The test starts a temporary, password-protected PostgreSQL cluster on
loopback and uses synthetic stores, a private test certificate and separate
gateway and desktop JVMs. It needs no store URL, credentials or running
service. Run the graphical test from an interactive desktop session.

## Windows rollout when authorized

1. Identify the Java process serving the approved Remote Admin HTTPS
   endpoint. The standard Windows background service (`app.SyncServiceMain`)
   already hosts `LanApiServer`. The optional standalone
   [gateway](../tools/remote-admin-gateway.env.example) uses
   `app.RemoteGatewayMain` on an authorized primary and accepts only
   Remote Admin devices. Use the existing configuration. Do not start a
   second service, set gateway-only mode on a register listener or promote
   another primary. Updating a browser Worker cannot replace the Java code.
2. Follow the [Windows release procedure](release-packaging-publishing.md)
   with a fresh, unused version and build above 1.1.202 / 101202. Retain
   the published artifacts. Validate the installer, updater, actual
   service copy and rollback on a disposable Windows fixture first.
   Verify exact downloaded bytes, size and SHA-256 before publication.
3. Before a live update, pause writes in the maintenance window, back up
   configuration and PostgreSQL, and verify an isolated restore. Preserve
   the previous app, service, identity and endpoint settings. Update the
   active service before desktops. Check the running JAR against the
   accepted build, server role, schema readiness and HTTPS health at
   `/v1/health`. Confirm the ordinary registers still connect.
4. Use the approved HTTPS hostname with a certificate trusted by the
   desktop runtime, normally on port 443. Keep PostgreSQL and register
   port 8443 private. Operator SSH, mobile web and scheduler addresses
   serve different purposes. Do not create a catch-all public proxy to
   the register API. If the endpoint is unknown, identify it before pairing.

## Acceptance on the installed desktop

- Use a dedicated Remote Admin profile. Changing the role of an existing
  server or register profile can clear its saved credentials. On a new
  gateway, use **Enroll Remote Admin** and approve the device in **Device
  Management**. A host or port change requires fresh approval.
- Sign in as an authorized test employee assigned to both stores. Open the
  session menu and select **Change Store**. Switch from the enrollment
  store to the other store, back, then across again. Confirm the menu,
  **Remote Change Status** and a read-only report agree each time.
  Check the sync status before relying on another store's data. Log out
  and verify that the device assignment is unchanged.
- With test identities, verify unassigned stores are absent, removed
  access takes effect and physical tasks remain unavailable. Avoid live
  sales, drawer operations and production access changes for this check.
- If readiness, login or switching fails, stop the rollout. Preserve
  sanitized diagnostics and revert the affected application and service
  together. Follow the store recovery procedure for schema incompatibility.
  Restoring a JAR cannot undo a database migration.

## Verified on Mac

The installed 1.1.202 client and its bundled JVM ran against the updated
HTTPS handlers in isolated processes. The test covered both server modes
on PostgreSQL 17.11 and 18.3. In each combination the Swing UI completed
Alpha → Beta → Alpha → Beta. All 16 checks of **Remote Change Status**
showed only the selected store's record. A third, unassigned store stayed
hidden. The tests also checked access revocation, old token rejection,
expiry limits, device assignment and physical-operation denials.

The Maven run with the PostgreSQL fixture passed 1,558 tests and skipped
283. Additional graphical and database runs brought the total to 1,636
distinct passing cases. Those runs included fresh setup and cross-store
orders and product sync. For the optional product tests, run
`CrossStoreProductSyncDatabaseTest` against a freshly provisioned disposable
store with `canonical_product_id(integer)`. Use a separate empty database
for `CatalogIdentityMigrationDatabaseTest`.

Live cross-store data, Windows service startup, real gateway TLS,
production device approval and hardware remain separate acceptance checks.
