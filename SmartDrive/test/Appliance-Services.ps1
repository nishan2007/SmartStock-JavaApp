# Isolated host fixtures. No Hyper-V or production credentials are accessed.
$ErrorActionPreference = 'Stop'
$folder = Join-Path ([IO.Path]::GetTempPath()) ('DriveServicesTest-' + [guid]::NewGuid())
$tool = "$PSScriptRoot\..\tools\Set-DriveOSServices.ps1"
$events = [Collections.Generic.List[string]]::new()
$state = 'Off'
$seed = @{version=1; server='DriveTest'; store='1'; servicesId='d'*32; publicOrigin='https://drive.example.test'}
function Get-VM { param($Name,$Id,$ErrorAction)
    [pscustomobject]@{Id='fixture'; State=$state; Heartbeat='OkApplicationsHealthy'}
}
function Get-VMHardDiskDrive { param($VM)
    [pscustomobject]@{Path="$folder\SmartDrive-OS.vhdx"}
    [pscustomobject]@{Path="$folder\SmartDrive-Data.vhdx"}
}
function Get-VMFirmware { param($VM) [pscustomobject]@{SecureBoot='On';SecureBootTemplate='MicrosoftUEFICertificateAuthority'} }
function Get-VMSecurity { param($VM) [pscustomobject]@{TpmEnabled=$true} }
function Get-VMDvdDrive { param($VM) [pscustomobject]@{Path=$null} }
function Set-VMDvdDrive { param($VMDvdDrive,$Path,[switch]$Passthru,$ErrorAction)
    if (!$Path) { $events.Add('eject'); return }
    if (!$Passthru) { throw 'Expected a drive object.' }
    $text = [Text.Encoding]::UTF8.GetString([IO.File]::ReadAllBytes($Path))
    if (!$text.Contains('SDAUTH') -or !$text.Contains($seed.servicesId) -or !$text.Contains('"sync":"keep"') -or
        !$text.Contains('"clientSecret":"fixture-private"')) { throw 'Unexpected private services media.' }
    $events.Add('attach')
    return [pscustomobject]@{Path=$Path}
}
function Start-VM { param($VM) $events.Add('start') }
function Wait-VM { param($VM,$For,$Timeout,$ErrorAction) $events.Add('wait') }
function Read-Host { param($Prompt,[switch]$AsSecureString)
    if ($AsSecureString) { return ConvertTo-SecureString 'fixture-private' -AsPlainText -Force }
    return 'sample-id'
}
try {
    $null = New-Item -ItemType Directory -Path $folder
    $seed | ConvertTo-Json | Set-Content -LiteralPath "$folder\Setup.json" -Encoding UTF8
    # Use a fixture copy so the ACL helper can be replaced without changing the shipping tools.
    Copy-Item -LiteralPath $tool -Destination $folder
    $library = Get-Content -LiteralPath "$PSScriptRoot\..\tools\SmartDrive-OS.ps1" -Raw
    ($library + "`nfunction Protect-DriveApplianceFolder { param(`$Folder) `$events.Add('protect') }") |
        Set-Content -LiteralPath "$folder\SmartDrive-OS.ps1" -Encoding UTF8
    $entry = "$folder\Set-DriveOSServices.ps1"
    & $entry -OneDrive -WhatIf
    if ($events.Count) { throw 'Planning mutated a VM.' }
    $state = 'Running'
    try { & $entry -OneDrive; throw 'Running machine accepted.' }
    catch { if ($_.Exception.Message -notlike 'Power off*') { throw } }
    $state = 'Off'
    $env:SD_AppSecret='fixture-previous'
    & $entry -OneDrive
    if (($events -join ',') -ne 'protect,attach,start,wait,eject' -or $env:SD_AppSecret -ne 'fixture-previous' -or
        @(Get-ChildItem -LiteralPath $folder -Directory -Force).Count) { throw 'Update, cleanup or environment restoration failed.' }
    Write-Output 'SmartDrive OS service update fixtures passed.'
} finally {
    if ((Split-Path $folder -Leaf) -match '^DriveServicesTest-[0-9a-f-]{36}$' -and (Resolve-Path -LiteralPath $folder).Path -eq $folder) {
        Remove-Item -LiteralPath $folder -Recurse -Force
    }
}
