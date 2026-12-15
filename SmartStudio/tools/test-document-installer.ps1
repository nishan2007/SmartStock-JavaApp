param([switch]$UpdateOnly,[string]$Baseline,[Parameter(Mandatory)][string]$RuntimePath)
$ErrorActionPreference='Stop'
$studio=Split-Path $PSScriptRoot -Parent
$output=Join-Path $studio ('target\documents-check-'+[guid]::NewGuid())
$install=Join-Path $output 'isolated-installed\SmartStudio'
if($UpdateOnly){
    if(!$Baseline -or !(Test-Path (Join-Path $Baseline 'SmartStudio.exe'))){throw 'Use a known prior test app image as the update baseline.'}
    New-Item -ItemType Directory -Path $install -Force | Out-Null
    & robocopy.exe $Baseline $install /E /XJ /R:1 /W:1 /NFL /NDL /NJH /NJS /NP /XD documents
    if($LASTEXITCODE -ge 8){throw 'Unable to prepare update baseline.'}
    $javaHash=(Get-FileHash -LiteralPath (Join-Path $install 'runtime\bin\java.exe')).Hash
}
& (Join-Path $PSScriptRoot 'package-windows.ps1') -RuntimePath $RuntimePath -OutputDirectory $output -IsolatedCheck -UpdateOnly:$UpdateOnly
$installers=@(Get-ChildItem -LiteralPath $output -Filter 'CHECK-*.exe' -File)
if($installers.Count -ne 1){throw 'Expected exactly one isolated installer.'}
function Test-StudioRollback {
    param([string]$Case)
    $log=Join-Path $output "$Case.log"
    $options=@('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART',('/DIR="'+$install+'"'),('/LOG="'+$log+'"'))
    $attempt=Start-Process -FilePath $installers[0].FullName -ArgumentList $options -WindowStyle Hidden -PassThru -Wait
    if(!$attempt.ExitCode -or !(Select-String -LiteralPath $log -SimpleMatch 'Previous SmartStudio installation restored.' -Quiet)){
        throw "Missing rollback for $Case. Check $log"
    }
    if($Case -eq 'engine-failure' -and (!(Select-String -LiteralPath $log -SimpleMatch "$install\app\SmartStudio.cfg" -Quiet) -or
            !(Select-String -LiteralPath $log -SimpleMatch 'Rolling back changes.' -Quiet))){
        throw "The test did not reach the file installation stage. Check $log"
    }
    Write-Output "Observed setup failure during $Case with exit $($attempt.ExitCode)."
}
function Assert-StudioBaseline {
    param([string]$Case,[hashtable]$Hashes)
    $files=@(Get-ChildItem -LiteralPath $install -Recurse -Force -File)
    if($files.Count -ne $Hashes.Count -or (Test-Path -LiteralPath "$install\.smartstudio-rollback")){
        throw "Unexpected files after $Case."
    }
    foreach($file in $files){
        if((Get-FileHash -LiteralPath $file.FullName).Hash -ne $Hashes[$file.FullName]){
            throw "Rollback mismatch during $Case at $($file.FullName)"
        }
    }
    $screen=Join-Path $output "$Case.png"
    $previous=Start-Process -FilePath "$install\SmartStudio.exe" -ArgumentList ('--check-launch "'+$screen+'"') -WindowStyle Hidden -PassThru
    if(!$previous.WaitForExit(60000) -or $previous.ExitCode -or !(Test-Path -LiteralPath $screen)){
        throw "Previous SmartStudio failed to launch after $Case."
    }
    Write-Output "PASS $Case restored all $($files.Count) original files and launched the previous app."
}
if($UpdateOnly){
    $hashes=@{}
    foreach($file in Get-ChildItem -LiteralPath $install -File -Recurse -Force){
        $hashes[$file.FullName]=(Get-FileHash -LiteralPath $file.FullName).Hash
    }
    $lock=[IO.File]::Open("$install\app\SmartStudio.cfg",'Open','Read','None')
    try{Test-StudioRollback 'locked-file'}finally{$lock.Dispose()}
    Assert-StudioBaseline 'locked-file' $hashes
    # Setup creates directories first. Block a specific file so the app has already been replaced.
    $blocker=Join-Path $install 'documents\program\mergedlo.dll'
    New-Item -ItemType Directory -Path $blocker -Force | Out-Null
    try{Test-StudioRollback 'engine-failure'}finally{
        # Delete only the empty fixture directories, never a tree.
        [IO.Directory]::Delete($blocker)
        [IO.Directory]::Delete((Join-Path $install 'documents\program'))
        [IO.Directory]::Delete((Join-Path $install 'documents'))
    }
    Assert-StudioBaseline 'engine-failure' $hashes
}
$arguments=@('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART',('/DIR="'+$install+'"'),('/LOG="'+$output+'\install.log"'))
$process=Start-Process -FilePath $installers[0].FullName -ArgumentList $arguments -WindowStyle Hidden -PassThru -Wait
if($process.ExitCode){throw "Isolated install failed. See $output\install.log"}
if(Test-Path -LiteralPath "$install\.smartstudio-rollback"){throw 'Successful setup retained rollback files.'}
if($UpdateOnly -and (Get-FileHash -LiteralPath (Join-Path $install 'runtime\bin\java.exe')).Hash -ne $javaHash){throw 'Update replaced the Java runtime.'}
$preview=Join-Path $output 'installed-login.png'
$launch=Start-Process -FilePath (Join-Path $install 'SmartStudio.exe') -ArgumentList "--check-launch `"$preview`"" -WindowStyle Hidden -PassThru
if(!$launch.WaitForExit(60000) -or $launch.ExitCode -or !(Test-Path $preview)){throw 'Installed SmartStudio failed to launch.'}
& (Join-Path $PSScriptRoot 'test-document-handoff.ps1') -Image $install
Write-Output "Verified isolated installation at $install"
