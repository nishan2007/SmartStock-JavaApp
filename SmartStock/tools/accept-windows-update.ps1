param(
    [Parameter(Mandatory=$true)][string]$Artifact,
    [Parameter(Mandatory=$true)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$Version,
    [Parameter(Mandatory=$true)][string]$Fixture,
    [Parameter(Mandatory=$true)][string]$RunDirectory
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$Artifact = (Resolve-Path -LiteralPath $Artifact).Path
$Fixture = (Resolve-Path -LiteralPath $Fixture).Path
$RunDirectory = [IO.Path]::GetFullPath($RunDirectory)
if ($RunDirectory.StartsWith($Fixture.TrimEnd('\')+'\',[StringComparison]::OrdinalIgnoreCase)) {
    throw 'The isolated update run directory must be outside the acceptance fixture.'
}
if (Test-Path -LiteralPath $RunDirectory) { throw 'Use a new directory for the isolated update check.' }
New-Item -ItemType Directory -Path $RunDirectory | Out-Null
$RunDirectory = (Resolve-Path -LiteralPath $RunDirectory).Path
$app = Join-Path $RunDirectory 'SmartStock'
robocopy $Fixture $app /E /XJ /MT:8 /NFL /NDL /NJH /NJS /NP
if ($LASTEXITCODE -ge 8) { throw 'Could not copy the Windows acceptance fixture.' }
$appDir = Join-Path $app 'app'
$previous = @(Get-ChildItem -LiteralPath $appDir -Filter 'inventory-management-*.jar' -File)
if ($previous.Count -ne 1) { throw 'The fixture must contain exactly one installed SmartStock application JAR.' }
$previous = $previous[0]
$nextName = "inventory-management-$Version.jar"
if ($previous.Name -eq $nextName) { throw 'The fixture already runs the version under test.' }
$oldHash = (Get-FileHash -LiteralPath $previous.FullName).Hash
$desktop = Join-Path $app 'SmartStock.exe'
$java = Join-Path $app 'runtime/bin/java.exe'
foreach ($file in @($desktop,$java)) {
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "The fixture is missing $file." }
}
foreach ($name in @('SmartStock.cfg','SmartStockServer.cfg')) {
    if (!(Select-String -LiteralPath (Join-Path $appDir $name) -SimpleMatch $previous.Name -Quiet)) {
        throw "The fixture launcher $name does not point to the installed JAR."
    }
}

$profile = Join-Path $RunDirectory 'profile'
$models = Join-Path $RunDirectory 'models'
$backup = Join-Path $RunDirectory 'backup'
New-Item -ItemType Directory -Path $profile,$models | Out-Null
$sentinel = Join-Path $models 'preserve.txt'
Set-Content -LiteralPath $sentinel -Value 'Preserve installed models'
$modelHash = (Get-FileHash -LiteralPath $sentinel).Hash
$runner = Join-Path $RunDirectory $previous.Name
Copy-Item -LiteralPath $previous.FullName -Destination $runner
$manifest = Join-Path $RunDirectory 'update.properties'
@("current.jar=$($previous.Name)",'install.layout=jar-dir','relaunch=false','sync.service.required=false',
    "app.dir=$appDir","java.bin=$java","backup.dir=$backup","models.dir=$models","release.zip=$Artifact","version=$Version") |
    ForEach-Object { $_.Replace('\','/') } | Set-Content -LiteralPath $manifest -Encoding ASCII
& $java "-Duser.home=$profile" '-Djava.awt.headless=true' '-cp' $runner 'app.SmartStockUpdater' $manifest
if ($LASTEXITCODE) { throw 'The isolated Windows update failed.' }
$archive = [IO.Compression.ZipFile]::OpenRead($Artifact)
try {
    $entry = $archive.GetEntry($nextName)
    if (!$entry) { throw 'The ZIP is missing the expected update JAR.' }
    $stream = $entry.Open()
    try { $nextHash = (Get-FileHash -InputStream $stream).Hash } finally { $stream.Dispose() }
} finally { $archive.Dispose() }
$next = Join-Path $appDir $nextName
if ((Get-FileHash -LiteralPath $next).Hash -ne $nextHash -or
    (Get-FileHash -LiteralPath (Join-Path $backup $previous.Name)).Hash -ne $oldHash -or
    (Get-FileHash -LiteralPath $sentinel).Hash -ne $modelHash) {
    throw 'The installed JAR, rollback backup, or model preservation check failed.'
}

$savedOptions = $env:JAVA_TOOL_OPTIONS
$process = $null
try {
    $env:JAVA_TOOL_OPTIONS = ('"-Duser.home={0}" -Dsmartstock.environment=development -Dsmartstock.db.mode=client' -f $profile)
    $process = Start-Process -FilePath $desktop -WorkingDirectory $app -WindowStyle Hidden -PassThru
    $log = Join-Path $profile '.smartstock/app-startup.log'
    $ready = $false
    for ($second = 0; $second -lt 60; $second++) {
        if ((Test-Path -LiteralPath $log) -and (Select-String -LiteralPath $log -SimpleMatch 'WelcomeFrame visible=true' -Quiet)) {
            $ready = $true
            break
        }
        if ($process.HasExited) { break }
        Start-Sleep -Seconds 1
    }
    if (!$ready) { throw 'The updated native launcher did not reach the welcome screen.' }
} finally {
    if ($process -and !$process.HasExited) { Stop-Process -Id $process.Id }
    $env:JAVA_TOOL_OPTIONS = $savedOptions
}

$rollback = Join-Path $RunDirectory 'VerifyRollback.java'
@'
import java.nio.file.Path;

class VerifyRollback {
    public static void main(String[] args) throws Exception {
        var restore = Class.forName("app.SmartStockUpdater")
                .getDeclaredMethod("restoreBackup", Path.class, Path.class);
        restore.setAccessible(true);
        restore.invoke(null, Path.of(args[0]), Path.of(args[1]));
    }
}
'@ | Set-Content -LiteralPath $rollback -Encoding ASCII
# Use the accepted update JAR to exercise the release's rollback code.
$rollbackRunner = Join-Path $RunDirectory $nextName
Copy-Item -LiteralPath $next -Destination $rollbackRunner
& javac --release 17 -d $RunDirectory $rollback
if ($LASTEXITCODE) { throw 'Could not compile the rollback check.' }
& $java "-Duser.home=$profile" -cp "$rollbackRunner;$RunDirectory" VerifyRollback $appDir $backup
if ($LASTEXITCODE -or (Get-FileHash -LiteralPath $previous.FullName).Hash -ne $oldHash -or
    (Get-FileHash -LiteralPath $sentinel).Hash -ne $modelHash) {
    throw 'Rollback did not restore the previous JAR and preserve models.'
}
foreach ($name in @('SmartStock.cfg','SmartStockServer.cfg')) {
    if (!(Select-String -LiteralPath (Join-Path $appDir $name) -SimpleMatch $previous.Name -Quiet)) {
        throw "Rollback did not restore the launcher $name."
    }
}
Write-Host "Isolated Windows upgrade, native launch, and rollback passed for $Version."
