param([Parameter(Mandatory)][string]$Image,[string]$SecondImage,[switch]$CompareInWord)
$ErrorActionPreference='Stop'
$studio=Split-Path $PSScriptRoot -Parent
$root=Join-Path $studio ('target/documents-compatibility-'+[guid]::NewGuid())
New-Item -ItemType Directory -Path $root | Out-Null
Write-Output "Synthetic test files in $root"
$cp="$root;$Image\app\*;$Image\app\lib\*"
$java=Join-Path $Image 'runtime/bin/java.exe'
& javac --release 17 -encoding UTF-8 -cp $cp -d $root "$studio/src/test/java/gy/deckers/studio/DocumentCompatibilityProbe.java"
if($LASTEXITCODE){throw 'Unable to compile the document compatibility probe.'}
& $java "-Duser.home=$root" -cp $cp gy.deckers.studio.DocumentCompatibilityProbe $root
if($LASTEXITCODE){throw 'SmartStudio document compatibility check failed.'}
if($SecondImage){
    $second=Join-Path $root 'second'
    New-Item -ItemType Directory -Path $second | Out-Null
    $secondCp="$root;$SecondImage\app\*;$SecondImage\app\lib\*"
    & "$SecondImage/runtime/bin/java.exe" "-Duser.home=$second" -cp $secondCp gy.deckers.studio.DocumentCompatibilityProbe $second
    if($LASTEXITCODE){throw 'Second installation compatibility check failed.'}
    & $java "-Duser.home=$root" -cp $cp gy.deckers.studio.DocumentCompatibilityProbe $root compare $second
    if($LASTEXITCODE){throw 'Full and upgraded installations produced different results.'}
}
if(!$CompareInWord){
    Write-Output 'Microsoft Word comparison was not requested.'
    return
}
if(![type]::GetTypeFromProgID('Word.Application')){throw 'Microsoft Word desktop is required for -CompareInWord.'}
$word=New-Object -ComObject Word.Application
try{
    $word.Visible=$false
    $word.DisplayAlerts=0
    $word.AutomationSecurity=3
    $documents=$word.Documents
    try{
        foreach($name in @('Letter','Imported','Sections')){
            $doc=$documents.Open("$root\$name.docx",$false,$true,$false)
            try{
                $doc.Repaginate()
                $doc.ExportAsFixedFormat("$root\$name-word.pdf",17)
            } finally {
                $doc.Close(0)
                [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($doc)
            }
        }
    } finally {[void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($documents)}
} finally {
    $word.Quit(0)
    [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($word)
}
& $java "-Duser.home=$root" -cp $cp gy.deckers.studio.DocumentCompatibilityProbe $root compare word
if($LASTEXITCODE){throw "Compare the SmartStudio and Microsoft Word PDFs in $root."}
