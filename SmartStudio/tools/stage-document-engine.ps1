param([Parameter(Mandatory)][string]$Source, [Parameter(Mandatory)][string]$Image)
$ErrorActionPreference = 'Stop'
# Keep the engine outside runtime so both first installs and update-only builds include it.
$destination = Join-Path $Image 'documents'
$hashes = @{
    'program\mergedlo.dll' = '017D0C21B6E45E54C0194B58017853D8C653059CC643643C3EB831A4D309331F'
    'program\python.exe' = 'B5689B53440C1C3C491A3D967A3A1F70B3694DCDF3623B5D0FB30E728DC35932'
    'program\python-core-3.13.15\bin\python.exe' = 'C8443DD73561EF6C6BADEE158C5B3725D99C8680E966C486DCE75C2CEF7287F5'
    'program\pyuno.pyd' = '5E2AADFCE1EB2616FEB85A7C33BC4137A7A28A20D993479842559AB938C14122'
}
foreach ($name in $hashes.Keys) {
    if ((Get-FileHash -LiteralPath (Join-Path $Source $name) -Algorithm SHA256).Hash -ne $hashes[$name]) {
        throw "Documents requires the tested LibreOffice 26.8.1.1 x64 build. Check -DocumentEnginePath ($name)."
    }
}
New-Item -ItemType Directory -Path $destination | Out-Null
foreach ($dir in @('program','presets','share')) {
    $from = Join-Path $Source $dir
    $to = Join-Path $destination $dir
    & robocopy.exe $from $to /E /XJ /R:1 /W:1 /NFL /NDL /NJH /NJS /NP /XD __pycache__ /XF *.pyc *.onnx *.gguf *.safetensors *.pth *.pt
    if ($LASTEXITCODE -ge 8) {throw "Failed to stage Documents $dir."}
}
foreach ($file in @('CREDITS.fodt','LICENSE.html','license.txt','NOTICE','update-settings.ini')) {
    Copy-Item -LiteralPath (Join-Path $Source $file) -Destination $destination
}
foreach ($file in @('msvcp140.dll','vcruntime140.dll','vcruntime140_1.dll')) {
    Copy-Item -LiteralPath (Join-Path $Image "runtime\bin\$file") -Destination (Join-Path $destination 'program')
}
foreach ($name in $hashes.Keys) {
    if ((Get-FileHash -LiteralPath (Join-Path $destination $name)).Hash -ne $hashes[$name]) {
        throw "Documents engine copy verification failed for $name."
    }
}
@'
SmartStudio Documents uses the unmodified LibreOffice 26.8.1.1 x64 runtime.
The Document Foundation and contributors. See LICENSE.html, license.txt, NOTICE and CREDITS.fodt.
Source for this build is available at https://github.com/LibreOffice/core/tree/bf6ef2662401c7d6dce671ab4deb26ee0af3a7c1
and https://download.documentfoundation.org/libreoffice/src/26.8.1/
'@ | Set-Content -LiteralPath (Join-Path $destination 'SOURCE.txt') -Encoding utf8
