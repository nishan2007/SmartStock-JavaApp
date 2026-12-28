param([ValidateSet('Server','Client')][string]$Role, [switch]$VerifyOnly)
$ErrorActionPreference = 'Stop'
function Write-SetupMessage([string]$Message) {
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'failure.txt'),$Message,[Text.Encoding]::UTF8)
}
try {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $root = Join-Path $PSScriptRoot ('payload-' + [guid]::NewGuid())
    [IO.Compression.ZipFile]::ExtractToDirectory((Join-Path $PSScriptRoot 'drive.zip'), $root)
    $files = if ($Role -eq 'Server') {
        'Server.ps1','tools\Initialize-VM.ps1','tools\Manage-Storage.ps1','tools\configure-installation.mjs',
        'tools\SmartDrive-OS.ps1','tools\Set-DriveOSServices.ps1','tools\Export-DriveOriginCertificate.ps1','SmartDrive-OS.vhdx','SmartDrive-Data.vhdx','images.json',
        'installer\windows\Install-Service.ps1','installer\windows\Initialize-Shares.ps1',
        'src\main.js','src\cross-store.js','web\app.js','package.json'
    } else {
        'Client.ps1','tools\WindowsDriveCredential.cs','tools\Connect-Workstation.ps1','tools\Enroll-Workstation.ps1'
    }
    foreach ($file in $files) {
        if (!(Test-Path -LiteralPath (Join-Path $root $file) -PathType Leaf)) { throw "Missing setup file $file" }
    }
    if ($VerifyOnly) {
        if ($Role -eq 'Server') {
            . "$root\tools\SmartDrive-OS.ps1"
            Test-DriveApplianceImages $root "$root\images.json"
        }
        foreach ($script in Get-ChildItem -LiteralPath $root -Recurse -Filter '*.ps1') {
            $issues = $null
            [void][Management.Automation.Language.Parser]::ParseFile($script.FullName,[ref]$null,[ref]$issues)
            if ($issues) { throw "PowerShell syntax error in $($script.Name)" }
        }
        if ($Role -eq 'Client') {
            if (@(Get-ChildItem -LiteralPath $root -File -Recurse).Count -ne 4) { throw 'Unexpected client payload.' }
            Add-Type -Path (Join-Path $root 'tools\WindowsDriveCredential.cs')
        }
        Write-SetupMessage "Hyper-V $([char]0x00e9) switch unavailable."
        exit 0
    }
    & (Join-Path $root ($Role + '.ps1'))
    exit 0
} catch {
    $reason = $_.Exception.Message
    if ($_.Exception -is [Net.WebException]) { $reason = 'Enrollment failed. Check the HTTPS address and request a fresh code if needed.' }
    Write-SetupMessage $reason
    exit 1
}
