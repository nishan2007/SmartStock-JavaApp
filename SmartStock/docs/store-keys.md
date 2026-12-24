# Store keys

Store Keys tracks physical key custody. Each store’s PostgreSQL database is the authority for its keys. Use a live authenticated connection from an enrolled store computer.

## Setup and operation

1. In **Store Locations**, select the current location and choose **Store Keys**. The same screen is available under **Employee > Store Keys** and on the main menu.
2. Choose **More > Set key count** to create numbered slots, then rename each key as needed.
3. Select an active, returned key by clicking its name, then choose **Pair NFC card** below the list. Present a blank supported card or that key's existing SmartStock key card. Blank cards are written and read back before the pairing is saved. Employee badges are rejected without being overwritten. Attach the card to its physical key.
4. Sign into SmartStock using the employee's normal badge/login. Select an available key or choose **Tap key tag** and present its tag. Choose **Confirm take** when you physically have the key. One employee may hold several keys.
5. Select a key marked **With you**, or scan its tag, and choose **Confirm return** when you physically return the key. An employee can return their own keys.
6. Authorized managers can choose **Record for employee**, select the employee, and record checkout or return. **More > Recover key** is a separate forced return requiring a reason and confirmation that management physically recovered the key. It does not require employee participation.

Double-click a key's name or status to see its store, current custody, checkout time, NFC pairing and history. The status includes the holder's name when your role can see it. Self-service history shows your own transactions. **More > History** searches across keys. Single-key history requires an updated server at the store that owns the key.

Pairing replacement immediately invalidates the old card. A key must be returned before re-pairing or retirement. Reduce the count by selecting the specific returned keys and choosing **Retire key**; history remains intact and later additions receive new numbers.

If a save is unconfirmed, use **Retry last save** to resubmit the same request ID, or **Refresh** to inspect server state before another action. No offline transactions are queued. A card written before a failed pairing save can be presented again; its existing key identifier is reused.

## Manage keys from another store

From Skeldon, open **Store Keys** to see Skeldon’s keys, then select the **Rosehall** tab to see Rosehall’s keys. You can also open Store Keys from a selected row in **Store Locations**. The screen loads the selected store’s keys and eligible employees from its server. **Tap key tag** looks up the key across your accessible stores regardless of the selected tab and opens the same confirmation as selecting a key. The confirmation shows which store owns the key and the store where you are recording the handoff.

Employees with Store Keys self-service permission can take or return their own keys from either store. Availability describes custody. Confirm the transaction when the physical handoff occurs. Authorized managers can configure keys, pair tags, and record handoffs for employees. The employee and the manager who recorded the handoff both appear in the owning store’s history. Use the owning store’s register for forced recovery.

Pair before handing out the key. Use a blank card or that key’s existing SmartStock card on the NFC reader attached to the computer where you are working. Attach the paired card to the physical key at the destination store. The key list shows whether the card was paired successfully.

### Server setup

Update the SmartStock Server service at both stores and the computer opening Store Keys. In production, the managed network broker automatically provisions a Store Keys route when a store’s registered primary server comes online and completes network provisioning. The same process applies to existing and newly added stores. The first provisioning check runs after server startup, with periodic retries. The employee needs a linked account, access to both stores, and the applicable Store Keys permissions.

The broker verifies the source and destination against the existing Supabase server registry. It sends the request through the destination’s managed Cloudflare tunnel. The destination checks the employee’s account, store assignment and permission and commits changes to its local PostgreSQL database. This routing feature needs the updated network broker and store server packages. It uses the existing cloud registry schema.

If a route is still setting up, check that the destination server is online, assigned to the right store, registered as PRIMARY, and has completed managed network provisioning. A store location record alone has no running server to receive requests. See [Automatic store network provisioning](automatic-store-network-provisioning.md).

#### Explicit private routes

An existing explicit route takes precedence over automatic routing. For a deployment using a separate private network between servers, configure the destination’s authenticated HTTPS LAN API, normally on TCP 8443. Its hostname must resolve over that route and match its certificate. Use the verified server certificate’s SHA-256 fingerprint for a self-signed certificate. Standard certificate trust applies if the fingerprint is omitted.

Open an interactive terminal on each server under the OS account that runs SmartStock Server. From its server application directory (on Windows, normally `~/.smartstock/sync-service/app`), use the same Java runtime and environment profile as the server. In these Windows examples, replace the JAR filename, location IDs, hostname and fingerprint with the verified server values.

On the destination server, set the incoming secret for source store ID `1`.

```powershell
java "-Dsmartstock.environment=production" -cp "inventory-management-VERSION.jar;dependency/*" services.StoreKeyPeer inbound 1
```

On the source server, set the outbound connection to destination store ID `2`.

```powershell
java "-Dsmartstock.environment=production" -cp "inventory-management-VERSION.jar;dependency/*" services.StoreKeyPeer outbound 2 "https://destination-host:8443" "SERVER_CERTIFICATE_SHA256"
```

Enter the same randomly generated secret of at least 32 characters at both masked prompts. SmartStock saves it in the server account’s credential store. Restart both SmartStock server processes after setting up the direction and then select the destination tab in Store Keys. Repeat with the source and destination reversed and use a new secret for access in the other direction. Keep both server clocks synchronized.

Existing service environment variables take precedence over the saved settings. If using them, set these on the source server with the destination location ID in place of `<targetId>`.

- `SMARTSTOCK_STORE_KEYS_STORE_<targetId>_URL` is the destination HTTPS origin, including the API port if needed.
- `SMARTSTOCK_STORE_KEYS_STORE_<targetId>_KEY` is a unique randomly generated secret of at least 32 characters for this direction.
- `SMARTSTOCK_STORE_KEYS_STORE_<targetId>_SHA256` is the destination API certificate’s SHA-256 fingerprint when using the LAN API’s self-signed certificate. Standard certificate trust applies without a pin. The URL hostname must match the certificate.

On the destination server, set `SMARTSTOCK_STORE_KEYS_PEER_<originId>_KEY` to the same secret, using the source location ID. Keep these values in the server processes and out of register settings and source control. The destination verifies the originating server signature and checks the employee’s active status, store assignment, and permission against its own records. Both servers must be reachable for a change to be confirmed.

## Permissions

All five permissions are initially granted to ADMIN. Grant other roles explicitly in Roles & Permissions:

| Permission | Capability |
| --- | --- |
| `STORE_KEYS_SELF` | Check out keys for yourself, return your keys, view your custody history |
| `STORE_KEYS_ASSIST` | Record checkout and return for employees assigned to this store |
| `STORE_KEYS_CONFIGURE` | Create numbered keys, rename, pair cards and retire returned keys |
| `STORE_KEYS_FORCE_RETURN` | Record physical recovery without the outgoing holder present |
| `STORE_KEYS_HISTORY` | Search all store custody history |

The server checks permissions, active employee status, store assignment, current key version and custody identity. Ordinary staff see availability and their own holder details; authorized management can see all holders. Only history permission exposes the full store history. Audit events retain employee and recording actor names, server timestamps, method and recovery reason, and reject UPDATE/DELETE.

## Storage and recovery

`store_keys`, `store_key_custody` and `store_key_events` are included in company backups and store-scoped recovery mirrors, in dependency order. They stay outside live cross-store reference replication. The destination store’s local `store_key_peer_requests` table keeps retry receipts so a repeated save can return the original result. NFC key payloads use a separate `SSK1` namespace. Pairings retain only the payload hash on the server.

Fresh schema provisioning and the ordered local migration install the same constraints and indexes. Existing stores use the guarded schema-contract upgrade; cloud migration only extends the permission catalog, with custody preserved in generic recovery snapshots.

## Validation

Run `mvn -q -f SmartStock/pom.xml test`, the repository security script through Bash, and `git diff --check`.

The optional `StoreKeysDatabaseTest` and `StoreKeysSchemaTest` require a disposable PostgreSQL cluster on loopback port 55447, user `store_keys_test`, and empty databases `smartstock_store_keys_test` and `smartstock_store_keys_schema_test`. Run them with `-Dsmartstock.keys.test.jdbc=jdbc:postgresql://127.0.0.1:55447/smartstock_store_keys_test`. Never point these tests at a store database. The schema test installs the full baseline and exercises an upgrade; the custody tests cover concurrency, permissions, audit preservation, replacement cards, retirement and replay handling.

Physical reader/card operation and installed-app workflows require separate Windows verification. No release publication, installation, or live-store migration is authorized by source implementation alone.
