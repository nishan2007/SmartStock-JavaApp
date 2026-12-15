param([Parameter(Mandatory)][string]$Image,[string]$SecondImage)
$ErrorActionPreference='Stop'
$studio=Split-Path $PSScriptRoot -Parent
$stock=Join-Path (Split-Path $studio -Parent) 'SmartStock'
$classes=Join-Path $studio ('target/document-handoff-'+[guid]::NewGuid())
New-Item -ItemType Directory -Path $classes -Force | Out-Null
$classpath="$classes;$stock\target\classes;$Image\app\*;$Image\app\lib\*"
& javac --release 17 -encoding UTF-8 -cp $classpath -d $classes "$stock\test\services\DocumentStoreFixture.java" "$studio\src\test\java\gy\deckers\studio\DocumentHandoffProbe.java"
if($LASTEXITCODE){throw 'Compile the SmartStock server before running the document handoff check.'}
if($SecondImage){
    $store=Join-Path $classes 'fixture-store'
    foreach($step in @('create','revise','verify')){
        $app=if($step -eq 'revise'){$SecondImage}else{$Image}
        $cp="$classes;$stock\target\classes;$app\app\*;$app\app\lib\*"
        & "$app\runtime\bin\java.exe" -cp $cp gy.deckers.studio.DocumentHandoffProbe $step $store
        if($LASTEXITCODE){throw "Documents handoff failed during $step."}
    }
    return
}
& "$Image\runtime\bin\java.exe" -cp $classpath gy.deckers.studio.DocumentHandoffProbe
if($LASTEXITCODE){throw 'Documents handoff check failed.'}
