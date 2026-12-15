param([string]$BuildDirectory)
$ErrorActionPreference='Stop'
$env:PSModulePath = "$env:WINDIR\System32\WindowsPowerShell\v1.0\Modules"
Import-Module Microsoft.PowerShell.Utility
Import-Module Microsoft.PowerShell.Archive
Add-Type -AssemblyName System.IO.Compression.FileSystem
[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12
$taskRoot=Split-Path $PSScriptRoot -Parent
if (!$BuildDirectory) { $BuildDirectory=Join-Path $taskRoot 'target' }
$taskCache=Join-Path $env:LOCALAPPDATA 'SmartStock/release-cache/directml'
$taskOutput=Join-Path $BuildDirectory 'native-resources/studio-directml'
New-Item -ItemType Directory -Force -Path $taskCache,$taskOutput | Out-Null
$packages=@(
    @{id='microsoft.ml.onnxruntime.directml';version='1.24.4';hash='57e9f11b73437bef7a309496135d4c1f96b1a8e9ddba60013fa27bfc1d788681'},
    @{id='microsoft.ai.directml';version='1.15.4';hash='4e7cb7ddce8cf837a7a75dc029209b520ca0101470fcdf275c1f49736a3615b9'})
foreach($package in $packages){
    $archive=Join-Path $taskCache ($package.id+'-'+$package.version+'-'+$package.hash+'.zip')
    if(!(Test-Path -LiteralPath $archive) -or (Get-FileHash -LiteralPath $archive).Hash -ne $package.hash){
        $download=$archive+'.'+[guid]::NewGuid().ToString('N')+'.download'
        try {
            $legacy=Join-Path $taskRoot ('target/directml-cache/'+$package.id+'.zip')
            if ((Test-Path -LiteralPath $legacy) -and (Get-FileHash -LiteralPath $legacy).Hash -eq $package.hash) {
                Copy-Item -LiteralPath $legacy -Destination $download
            } else {
                Invoke-WebRequest -UseBasicParsing -TimeoutSec 120 -Uri ('https://api.nuget.org/v3-flatcontainer/'+$package.id+'/'+$package.version+'/'+$package.id+'.'+$package.version+'.nupkg') -OutFile $download
            }
            if((Get-FileHash -LiteralPath $download).Hash -ne $package.hash){throw 'DirectML package checksum mismatch'}
            if (Test-Path -LiteralPath $archive) {
                if ((Get-FileHash -LiteralPath $archive).Hash -ne $package.hash) {
                    $invalid=$download+'.invalid'
                    try { [IO.File]::Replace($download,$archive,$invalid) }
                    catch { if ((Get-FileHash -LiteralPath $archive).Hash -ne $package.hash) { throw } }
                    finally { if (Test-Path -LiteralPath $invalid) { Remove-Item -LiteralPath $invalid } }
                }
            } else {
                try { [IO.File]::Move($download,$archive) }
                catch { if (!(Test-Path -LiteralPath $archive) -or (Get-FileHash -LiteralPath $archive).Hash -ne $package.hash) { throw } }
            }
        } finally {
            if (Test-Path -LiteralPath $download) { Remove-Item -LiteralPath $download }
        }
    }
    if((Get-FileHash $archive).Hash.ToLowerInvariant() -ne $package.hash){throw 'DirectML package checksum mismatch'}
    $zip=[IO.Compression.ZipFile]::OpenRead($archive)
    try {
        $entries=@{}
        foreach($notice in @('LICENSE','LICENSE.txt','LICENSE-CODE.txt','ThirdPartyNotices.txt')){
            if($zip.GetEntry($notice)){$entries[$notice]=$package.id+'-'+$notice}
        }
        if($package.id -eq 'microsoft.ai.directml'){$entries['bin/x64-win/DirectML.dll']='DirectML.dll'}
        else{$entries['runtimes/win-x64/native/onnxruntime.dll']='onnxruntime.dll'}
        foreach($entryName in $entries.Keys){
            $entry=$zip.GetEntry($entryName);if(!$entry){throw 'Pinned runtime package layout changed'}
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,(Join-Path $taskOutput $entries[$entryName]),$true)
        }
    } finally {$zip.Dispose()}
}
Get-ChildItem $taskOutput -Filter *.dll | ForEach-Object { $_.Name+'='+ (Get-FileHash $_.FullName).Hash.ToLowerInvariant() } | Set-Content (Join-Path $taskOutput 'sha256.properties') -Encoding ASCII
