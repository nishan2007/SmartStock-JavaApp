param([string]$Image)
$ErrorActionPreference='Stop'
$printer=Get-Printer -Name 'Microsoft Print to PDF'
if($printer.DriverName -ne 'Microsoft Print To PDF' -or $printer.PortName -ne 'PORTPROMPT:'){
    throw 'The Windows virtual PDF printer is unavailable. No fallback printer will be used.'
}
$studio=Split-Path $PSScriptRoot -Parent
if($Image){
    $classes=Join-Path $studio ('target/document-print-'+[guid]::NewGuid())
    New-Item -ItemType Directory -Path $classes | Out-Null
    & mvn -q -f "$studio/pom.xml" dependency:build-classpath "-Dmdep.outputFile=$classes/test-dependencies.txt"
    if($LASTEXITCODE){throw 'Could not resolve test libraries.'}
    $junit=((Get-Content -Raw -LiteralPath "$classes/test-dependencies.txt").Trim().Split(';') |
        Where-Object { [IO.Path]::GetFileName($_) -match '^(junit-|opentest4j-|apiguardian-)' }) -join ';'
    $classpath="$classes;$Image\app\*;$Image\app\lib\*;$junit"
    & javac --release 17 -encoding UTF-8 -cp $classpath -d $classes "$studio/src/test/java/gy/deckers/studio/DocumentWindowsPrintTest.java"
    if($LASTEXITCODE){throw 'Could not compile installed print probe.'}
    & "$Image/runtime/bin/java.exe" "-Duser.home=$classes" '-Dsmartstudio.checkWindowsPdf=true' -cp $classpath gy.deckers.studio.DocumentWindowsPrintTest
    if($LASTEXITCODE){throw 'Installed Windows virtual print check failed.'}
} else {
    & mvn -q -f "$studio/pom.xml" '-Dsmartstudio.checkWindowsPdf=true' '-Dtest=DocumentWindowsPrintTest' test
    if($LASTEXITCODE){throw 'Windows virtual document print check failed.'}
    $report=[xml](Get-Content -Raw -LiteralPath "$studio/target/surefire-reports/TEST-gy.deckers.studio.DocumentWindowsPrintTest.xml")
    if($report.testsuite.tests -ne 1 -or $report.testsuite.skipped -ne 0){throw 'The Windows PDF check did not run.'}
}
Write-Output 'PASS Windows virtual PDF, page range, Letter size, preview text width and pre-print cancellation'
