param(
    [Parameter(Mandatory=$true)][string]$AcceptanceFixture,
    [string]$WorkRoot = (Join-Path $env:LOCALAPPDATA 'SmartStock/release-runs'),
    [string]$ArchiveDirectory,
    [switch]$Publish
)
$ErrorActionPreference = 'Stop'
$stock = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$fixture = (Resolve-Path -LiteralPath $AcceptanceFixture).Path
$version = ([xml](Get-Content -Raw -LiteralPath (Join-Path $stock 'pom.xml'))).project.version
if ($version -notmatch '^(\d+)\.(\d+)\.(\d+)$') { throw 'Use the shared Maven release version.' }
$build = [int]$Matches[1]*100000 + [int]$Matches[2]*1000 + [int]$Matches[3]
$notes = Join-Path $stock "release-notes-$version.txt"
if (!(Test-Path -LiteralPath $notes -PathType Leaf)) { throw "Create release-notes-$version.txt before packaging." }
$run = Join-Path ([IO.Path]::GetFullPath($WorkRoot)) ("$version-"+[guid]::NewGuid().ToString('N'))
$buildDirectory = Join-Path $run 'maven'
$output = Join-Path $run 'release'
$acceptance = Join-Path $run 'acceptance'
$archive = if ($ArchiveDirectory) { Join-Path ([IO.Path]::GetFullPath($ArchiveDirectory)) $version }
if ($archive -and (Test-Path -LiteralPath $archive)) { throw "The release archive already exists: $archive" }
New-Item -ItemType Directory -Path $run -Force | Out-Null
Write-Host "Release working directory: $run"

Push-Location $stock
try {
    git diff HEAD --check
    if ($LASTEXITCODE) { throw 'Git whitespace check failed.' }
    & "$env:ProgramFiles/Git/bin/bash.exe" tools/security-check.sh
    if ($LASTEXITCODE) { throw 'Repository security check failed.' }
} finally { Pop-Location }

$web = Start-Job -ArgumentList $stock,(Join-Path $run 'web-tests.log') -ScriptBlock {
    param($Stock,$Log)
    Set-Location (Split-Path -Parent $Stock)
    $files = @(Get-ChildItem -LiteralPath (Join-Path $Stock 'test/web') -Filter '*.test.*' -File |
        Select-Object -ExpandProperty FullName)
    if (!$files.Count) { throw 'No web tests found.' }
    $files += Join-Path $Stock 'tools/publish-verified-release.test.mjs'
    $files += Join-Path $Stock 'tools/hosted-release-retention.test.mjs'
    & node --test @files *> $Log
    if ($LASTEXITCODE) { throw 'Web tests failed.' }
}
try {
    & (Join-Path $PSScriptRoot 'package-windows-release.ps1') -UpdateOnly -BuildDirectory $buildDirectory -OutputDirectory $output
    Wait-Job -Job $web | Out-Null
    if ($web.State -ne 'Completed') {
        Get-Content -LiteralPath (Join-Path $run 'web-tests.log') -Tail 30 -ErrorAction SilentlyContinue
        Receive-Job -Job $web
        throw 'Web tests failed.'
    }
} finally {
    if ($web.State -notin @('Completed','Failed','Stopped')) { Stop-Job -Job $web }
    Remove-Job -Job $web
}

$artifact = Join-Path $output "smartstock-windows-$version.zip"
$releaseArguments = @{Artifact=$artifact;Version=$version}
if ($Publish) {
    $releaseArguments += @{Kind='update';BuildNumber=$build;ReleaseNotes=$notes;BuildDirectory=$buildDirectory;
        AcceptanceFixture=$fixture;AcceptanceDirectory=$acceptance}
    & (Join-Path $PSScriptRoot 'publish-verified-release-windows.ps1') @releaseArguments
} else {
    & node (Join-Path $PSScriptRoot 'verify-app-update.mjs') $artifact $version
    if ($LASTEXITCODE) { throw 'Packaged archive verification failed.' }
    $releaseArguments += @{Fixture=$fixture;RunDirectory=$acceptance}
    & (Join-Path $PSScriptRoot 'accept-windows-update.ps1') @releaseArguments
}
Write-Host "Accepted update ZIP: $artifact"
if ($archive) {
    $pendingArchive = $archive+'.partial-'+[guid]::NewGuid().ToString('N')
    New-Item -ItemType Directory -Path $pendingArchive | Out-Null
    $files = @(Get-ChildItem -LiteralPath $output -File)
    foreach ($file in $files) {
        $destination = Join-Path $pendingArchive $file.Name
        [IO.File]::Copy($file.FullName,$destination)
        if ((Get-FileHash -LiteralPath $destination).Hash -ne (Get-FileHash -LiteralPath $file.FullName).Hash) {
            throw "The accepted release is in $output, but archive verification failed for $($file.Name)."
        }
    }
    Copy-Item -LiteralPath $notes,(Join-Path $run 'web-tests.log') -Destination $pendingArchive
    [IO.Directory]::Move($pendingArchive,$archive)
    Write-Host "Archived and verified release files: $archive"
}
