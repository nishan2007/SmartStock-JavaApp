$ErrorActionPreference = 'Stop'
$letter = $env:SD_Letter
$origin = $env:SD_Public
if ($letter -cnotmatch '^[D-Z]$') { throw 'Choose a drive letter from D through Z.' }
$target = $null
if (![Uri]::TryCreate($origin,[UriKind]::Absolute,[ref]$target) -or $target.Scheme -ne 'https' -or
    $target.UserInfo -or $target.Query -or $target.Fragment -or $target.AbsolutePath -ne '/') {
    throw 'Enter the approved HTTPS SmartDrive address without a path.'
}
if ($env:SD_Code -cnotmatch '^[A-Za-z0-9_-]{32}$') { throw 'Enter the 32-character workstation code.' }
$secret = ConvertTo-SecureString $env:SD_Code -AsPlainText -Force
$env:SD_Code = $null
try {
    if (Get-PSDrive -Name $letter -ErrorAction SilentlyContinue) { throw 'This drive letter is already in use.' }
    $desktop = [Environment]::GetFolderPath('Desktop')
    $drive = Join-Path $desktop 'SmartDrive Files.lnk'
    $web = Join-Path $desktop 'SmartDrive Web.url'
    if ((Test-Path -LiteralPath $drive) -or (Test-Path -LiteralPath $web)) { throw 'A SmartDrive desktop shortcut already exists. Preserve or rename it before setup.' }
    $shell = New-Object -ComObject WScript.Shell
    $shortcut = $shell.CreateShortcut($drive)
    $shortcut.TargetPath = $letter + ':\'
    $shortcut.Description = 'SmartDrive shared files'
    $browser = $shell.CreateShortcut($web)
    $browser.TargetPath = $target.GetLeftPart([UriPartial]::Authority) + '/employees/drive/'
    $enroll = Join-Path $PSScriptRoot 'tools\Enroll-Workstation.ps1'
    & $enroll -PublicOrigin $origin -DriveLetter $letter -EnrollmentCode $secret
    if (!(Test-Path -LiteralPath ($letter + ':\'))) { throw 'The new drive could not be reached. Check the LAN connection and the saved workstation credential.' }
    $shortcut.Save()
    $browser.Save()
} finally { $secret.Dispose() }
