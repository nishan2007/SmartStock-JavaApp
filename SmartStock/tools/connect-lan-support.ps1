#Requires -Version 5.1
[CmdletBinding()]
param(
    [Parameter(Mandatory, Position = 0)][string]$Device,
    [string]$Store,
    [string]$Command,
    [string]$IdentityFile,
    [switch]$Test
)

$ErrorActionPreference = 'Stop'
if ($Test -and $Command) { throw 'Choose either Test or Command.' }
$base = Join-Path $env:USERPROFILE '.smartstock\lan-support'
$root = Join-Path $base 'devices'
$managedDirectory = Join-Path $base 'managed-targets.json'
$id = [guid]::Empty
$byId = [guid]::TryParse($Device, [ref]$id)
if (Test-Path -LiteralPath $managedDirectory -PathType Leaf) {
    $managedMatches = @((Get-Content -LiteralPath $managedDirectory -Raw -Encoding UTF8 | ConvertFrom-Json) | Where-Object {
        (($byId -and $_.deviceId -eq $id.ToString()) -or (-not $byId -and $_.deviceName -eq $Device)) -and
        (-not $Store -or $_.storeName -eq $Store)
    })
    if ($managedMatches.Count -gt 1) { throw 'More than one assignment matches. Specify the store or the device ID.' }
    $record = $managedMatches | Select-Object -First 1
    if ($record -and -not $IdentityFile) { $IdentityFile = Join-Path $base 'operator\identity' }
}
if (-not $record -and $byId) {
    $path = Join-Path $root ($id.ToString() + '.json')
    if (Test-Path -LiteralPath $path -PathType Leaf) {
        $record = Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($Store -and $record.storeName -ne $Store) { throw 'This connection belongs to a different store.' }
    }
} elseif (-not $record -and (Test-Path -LiteralPath $root -PathType Container)) {
    $matchesByName = @(Get-ChildItem -LiteralPath $root -Filter '*.json' -File | ForEach-Object {
        $recordId = [guid]::Empty
        if ([guid]::TryParseExact($_.BaseName, 'D', [ref]$recordId)) {
            $candidate = Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json
            if ($candidate.deviceName -eq $Device -and (-not $Store -or $candidate.storeName -eq $Store)) {
                $candidate
            }
        }
    })
    if ($matchesByName.Count -gt 1) {
        throw 'More than one connection matches. Specify its store or the connection ID from Device Management.'
    }
    $record = $matchesByName | Select-Object -First 1
}
if (-not $record) { throw 'No saved LAN support connection matches this device in Device Management.' }
if (-not $IdentityFile) { $IdentityFile = Join-Path $env:USERPROFILE '.ssh\smartstock_lan_support' }

$octet = '(?:0|[1-9][0-9]?|1[0-9]{2}|2[0-4][0-9]|25[0-5])'
$addressPattern = ("^(?:10\.{0}|172\.(?:1[6-9]|2[0-9]|3[01])|192\.168)\.{0}\.{0}$" -f $octet)
if ($record.deviceAddress -cnotmatch $addressPattern -or $record.maintenanceAddress -cnotmatch $addressPattern -or
    $record.deviceAddress -eq $record.maintenanceAddress -or
    $record.supportUser -cnotmatch '^[a-zA-Z][a-zA-Z0-9._-]{0,19}$' -or
    $record.hostKey -cnotmatch '^ssh-ed25519 [A-Za-z0-9+/]{68}$') {
    throw 'Invalid saved connection. Review its details in Device Management.'
}
if (-not (Get-NetIPAddress -AddressFamily IPv4 -IPAddress $record.maintenanceAddress -AddressState Preferred -ErrorAction SilentlyContinue)) {
    throw 'This computer does not have the saved maintenance address. Connect to the store LAN and check its IPv4 reservation.'
}

$ssh = Join-Path $env:SystemRoot 'System32\OpenSSH\ssh.exe'
$keygen = Join-Path $env:SystemRoot 'System32\OpenSSH\ssh-keygen.exe'
$identity = (Resolve-Path -LiteralPath $IdentityFile).Path.Replace('\', '/')
$directory = Join-Path ([IO.Path]::GetTempPath()) ('smartstock-lan-' + [guid]::NewGuid())
New-Item -ItemType Directory -Path $directory | Out-Null
$knownHosts = Join-Path $directory 'known_hosts'
$config = Join-Path $directory 'config'
try {
    Set-Content -LiteralPath $knownHosts -Encoding ASCII -Value ('[{0}]:22222 {1}' -f $record.deviceAddress, $record.hostKey)
    & $keygen -l -f $knownHosts | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'The saved device host public key is invalid.' }
    $knownHostsPath = $knownHosts.Replace('\', '/')
    $settings = @"
Host smartstock-lan-device
    HostName $($record.deviceAddress)
    BindAddress $($record.maintenanceAddress)
    Port 22222
    User $($record.supportUser)
    IdentityFile "$identity"
    HostKeyAlgorithms ssh-ed25519
    UserKnownHostsFile "$knownHostsPath"
    GlobalKnownHostsFile none
    StrictHostKeyChecking yes
    UpdateHostKeys no
    BatchMode yes
    IdentitiesOnly yes
    ForwardAgent no
    ClearAllForwardings yes
    ConnectTimeout 5
"@
    [IO.File]::WriteAllText($config, $settings)
    $arguments = @('-F', $config, 'smartstock-lan-device')
    if ($Test) { $arguments += 'hostname' }
    if ($Command) { $arguments += $Command }
    & $ssh @arguments
    $exitCode = $LASTEXITCODE
} finally {
    Remove-Item -LiteralPath $knownHosts, $config -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $directory -Force
}
exit $exitCode
