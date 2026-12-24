$ErrorActionPreference='Stop'
$workspace=Join-Path $HOME 'Deckers-Social-Media'
$settings=Join-Path $workspace '.codex'
$manifest=Join-Path $settings 'config.toml'
$node=(Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
if(!(Test-Path -LiteralPath $node) -or [int](& $node -p 'process.versions.node.split(".")[0]') -lt 20){throw 'Node.js 20+ required.'}
if((Test-Path -LiteralPath $workspace) -and !(Test-Path -LiteralPath (Join-Path $workspace '.deckers-managed'))){
    throw 'Existing unmanaged workspace. Choose a new directory.'
}
if((Test-Path -LiteralPath $manifest) -and (Get-Content -LiteralPath $manifest -First 1) -ne '# Deckers local bridge only'){throw 'Preserve existing MCP configuration.'}
$null=New-Item -ItemType Directory -Force -Path $settings
Set-Content -LiteralPath (Join-Path $workspace '.deckers-managed') -Value '1'
foreach($name in 'bridge.mjs','AGENTS.md','Control.ps1','README.md'){
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot $name) -Destination (Join-Path $workspace $name)
}
$entry=Join-Path $workspace 'bridge.mjs'
$config=@"
# Deckers local bridge only
[mcp_servers.deckers_smartstock]
command = '$node'
cwd = '$workspace'
args = ['$entry', '--workspace-only']
startup_timeout_sec = 20
tool_timeout_sec = 45
"@
[IO.File]::WriteAllText($manifest,$config,[Text.UTF8Encoding]::new($false))
if(!(Test-Path -LiteralPath (Join-Path $workspace 'Posts.md'))){
    Set-Content -LiteralPath (Join-Path $workspace 'Posts.md') -Value "# Confirmed Deckers publications"
}
Write-Output $workspace
& $node $entry bridge_status
