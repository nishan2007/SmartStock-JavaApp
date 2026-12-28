# Run from an elevated Windows PowerShell console in the protected VM folder.
# The VM must be powered off. Omitted services retain their existing settings.
[CmdletBinding(SupportsShouldProcess=$true)]
param(
    [string]$Folder=$PSScriptRoot,
    [switch]$CrossStore, [switch]$OneDrive,
    [switch]$RemoveCrossStore, [switch]$RemoveOneDrive
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\SmartDrive-OS.ps1"
if ((!$CrossStore -and !$OneDrive -and !$RemoveCrossStore -and !$RemoveOneDrive) -or
    ($CrossStore -and $RemoveCrossStore) -or ($OneDrive -and $RemoveOneDrive)) {
    throw 'Choose -CrossStore, -OneDrive, -RemoveCrossStore or -RemoveOneDrive without conflicting actions.'
}
$Folder = (Resolve-Path -LiteralPath $Folder).Path
if ($Folder -notmatch '^[A-Za-z]:\\' -or ((Get-Item -LiteralPath $Folder).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    throw 'Select the protected local VM folder.'
}
$seed = Get-Content -LiteralPath (Join-Path $Folder 'Setup.json') -Raw -Encoding UTF8 | ConvertFrom-Json
if ($seed.version -ne 1 -or $seed.server -notmatch '^[a-zA-Z][a-zA-Z0-9-]{0,14}$' -or
    $seed.store -notmatch '^[1-9]\d{0,8}$' -or ($seed.servicesId -and $seed.servicesId -cnotmatch '^[a-f0-9]{32}$')) {
    throw 'Expected the original SmartDrive OS setup metadata.'
}
$vm = Get-VM -Name $seed.server -ErrorAction Stop
$paths = @(Get-VMHardDiskDrive -VM $vm | ForEach-Object { $_.Path })
if ($vm.State -ne 'Off' -or $paths.Count -ne 2 -or
    (Join-Path $Folder 'SmartDrive-OS.vhdx') -notin $paths -or
    (Join-Path $Folder 'SmartDrive-Data.vhdx') -notin $paths) {
    throw 'Power off the matching VM and verify its two standalone disks before changing services.'
}
$firmware = Get-VMFirmware -VM $vm
if ([string]$firmware.SecureBoot -ne 'On' -or $firmware.SecureBootTemplate -ne 'MicrosoftUEFICertificateAuthority' -or
    !(Get-VMSecurity -VM $vm).TpmEnabled) { throw 'Verify SmartDrive OS Secure Boot and virtual TPM settings.' }
$drives = @(Get-VMDvdDrive -VM $vm)
if (@($drives | Where-Object { $_.Path -and $_.Path -ne (Join-Path $Folder 'Setup.iso') }).Count) {
    throw 'Eject other media before changing services.'
}
$empty = $drives | Where-Object { !$_.Path } | Select-Object -First 1
if (!$PSCmdlet.ShouldProcess($seed.server, 'Update selected SmartDrive services and start the powered-off VM')) { return }
function Read-DriveServiceSecret([string]$Prompt) {
    $secure = Read-Host -Prompt $Prompt -AsSecureString
    try { return [Net.NetworkCredential]::new('', $secure).Password } finally { $secure.Dispose() }
}
# Restore the invoking console's environment even when validation fails.
$names = 'Remote','RemoteName','Peer','Publish','Token','ClientId','ClientSecret','OneDrive','Tenant','AppId','AppSecret','DriveId','FolderId'
$original = @{}
foreach ($field in $names) { $original[$field] = [Environment]::GetEnvironmentVariable('SD_' + $field) }
try {
    $env:SD_Remote=$null; $env:SD_OneDrive='no'
    if ($CrossStore) {
        $env:SD_Remote = Read-Host 'Peer store ID'
        if (!$env:SD_Remote) { throw 'A peer store ID is required.' }
        $env:SD_RemoteName = Read-Host 'Peer store name'
        $env:SD_Peer = Read-Host 'Peer tunnel HTTPS origin'
        $env:SD_Publish = Read-DriveServiceSecret 'Local publishing key'
        $env:SD_Token = Read-DriveServiceSecret 'Peer publishing key'
        $env:SD_ClientId = Read-DriveServiceSecret 'Peer Access client ID'
        $env:SD_ClientSecret = Read-DriveServiceSecret 'Peer Access client secret'
    }
    if ($OneDrive) {
        $env:SD_OneDrive='yes'
        $env:SD_Tenant = Read-Host 'Microsoft tenant ID'
        $env:SD_AppId = Read-Host 'Application ID'
        $env:SD_AppSecret = Read-DriveServiceSecret 'Application secret value'
        $env:SD_DriveId = Read-Host 'Company drive ID'
        $env:SD_FolderId = Read-Host 'Backup folder item ID'
    }
    $services = Get-DriveApplianceServices $seed -Existing
    if (!$CrossStore -and !$RemoveCrossStore) { $services.sync = 'keep' }
    if (!$OneDrive -and !$RemoveOneDrive) { $services.oneDrive = 'keep' }
} finally {
    foreach ($field in $names) { [Environment]::SetEnvironmentVariable('SD_' + $field,$original[$field],'Process') }
}
# Create a new restricted staging directory even if the host has changed
# inheritance on the VM folder since the initial installation.
$stage = Join-Path $Folder ('Private-' + [guid]::NewGuid())
$null = New-Item -ItemType Directory -Path $stage
try {
    Protect-DriveApplianceFolder $stage
    Start-DriveApplianceWithServices $vm $stage $services $empty
} finally {
    if (!(Get-ChildItem -LiteralPath $stage -Force)) { [IO.Directory]::Delete($stage) }
}
Write-Output 'SmartDrive OS confirmed startup. Verify the selected services in Management.'
