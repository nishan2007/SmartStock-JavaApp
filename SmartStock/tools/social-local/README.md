# Deckers SmartStock desktop connection

Open the local folder Deckers-Social-Media in ChatGPT desktop Work / Codex and trust the folder only after reviewing it. Start a new task there. The project-scoped MCP server uses local standard input/output. It opens no listening port. An ordinary cloud Project does not inherit this configuration. If the runtime does not load local MCP, the equivalent command from this folder in PowerShell 7 is:

    node .\bridge.mjs catalog_search '{"branch":1,"query":"flask"}'
    node .\bridge.mjs bridge_status
    node .\bridge.mjs employee_status '{"branch":1,"alias":"harry","platform":"Instagram"}'

Install or refresh the managed files by running Install.ps1 from SmartStock/tools/social-local with Node 20+ on PATH. The installed copy is independent of Git. Re-run after a change to Node's location. The installer replaces the managed instructions, README, control script, bridge and its scoped MCP configuration. It preserves Posts.md.

## Controls on this computer

    .\Control.ps1 Status
    .\Control.ps1 Log
    .\Control.ps1 Disable
    .\Control.ps1 Enable

Disabled blocks new calls, including storefront reads. The per-user log in %LOCALAPPDATA%\DeckersSocial records time, operation and branch only. Treat the local Windows account as a trust boundary. Use a trusted workspace. Data returned to ChatGPT can leave this computer for model processing. Never attach credentials or pairing files. Unpaired branches use only public catalogue reads, with queries filtered locally. Paired branches require the LAN service and fail closed.

## One-time private branch pairing

Requires the updated primary SmartStock server running at each branch. There is no cloud relay. Use the store's trusted LAN or existing secure private network. No deployment, release or network changes are performed by this installer.

1. The server administrator provides the HTTPS address and the public lan-api.cer from the server account's .smartstock directory over a trusted channel. Verify its SHA-256 fingerprint against the server console. Never copy a keystore. Use separate certificates and grants per branch.
2. On the desktop run the following with the actual server and verified certificate. Repeat with branch 2 for Rose Hall.

       .\Control.ps1 Pair -Branch 1 -Server STORE_HOST -Port 8443 -Certificate PATH_TO_lan-api.cer

3. Only transfer the generated approval-1.properties to the trusted administrator. The desktop credential remains protected by Windows DPAPI in branch-1.json. On the store server the administrator checks the requesting machine, branch and digest out of band, sets enabled=true and optionally adds employee.harry, employee.javeena and employee.ashley properties equal to the confirmed numeric SmartStock user IDs. Omit uncertain matches. No names or IDs are inferred from social profiles.
4. Install that approval file as social-reader.properties under the active server account's .smartstock/profiles/production directory. Restrict write access to administrators and the server owner. The grant is checked on every read. Only one desktop grant per server. Set enabled=false or remove the grant to revoke immediately. Review lan_api_request_audit for /v1/social/read. No SQL, arbitrary URLs, customer details, payroll, costs or posting actions are exposed.
5. Verify catalog_search shows SmartStock LAN and the correct location. Check a known inventory item, item_photo and a mapped employee before relying on these tools. Employee status means the mapped SmartStock account is active, hired and assigned to that store. Status alone never authorizes tagging. Supply Instagram, TikTok, Facebook or LinkedIn as platform and check for approvedProfile immediately before tagging. Missing approval means skip the tag. The inventory quantity is on hand, not an order guarantee. Use Control.ps1 Unpair -Branch 1 only after revoking the server grant. Certificate changes require re-pairing.

For clients that ignore project settings, register the public catalogue once from the installed folder using `codex mcp add deckers_catalogue -- (Get-Command node.exe).Source (Resolve-Path .\bridge.mjs).Path --public-only`. This desktop-wide registration cannot use the branch credentials. The local project exposes the four tools through its own configuration or via the commands above. After moving Node, remove the old registration and re-register.

For removal, revoke both grants, unpair, disable, run `codex mcp remove deckers_catalogue` if registered and remove this folder's managed configuration. Preserve Posts.md. No startup service is needed. Run node --test test.mjs pairing.test.mjs in the repository tool folder for the offline bridge tests.
