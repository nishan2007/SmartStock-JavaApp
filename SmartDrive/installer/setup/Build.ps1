[CmdletBinding()]
param([string]$Output,[string]$WindowsIso,[string]$AppliancePath,[switch]$IncludeApplianceKit)
if (!$Output) { $Output = Join-Path $PSScriptRoot '..\..\target\installers' }
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$source = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$version = [version]([xml](Get-Content -Raw -LiteralPath "$source\..\SmartStock\pom.xml")).project.version
$number = $version.Major * 100000 + $version.Minor * 1000 + $version.Build
if (!$AppliancePath) { $AppliancePath = Join-Path $source 'target\os' }
$images = [ordered]@{}
if (!(Test-Path -LiteralPath "$AppliancePath\SHA256SUMS")) { throw 'Build SmartDrive OS first with os/build.sh or specify -AppliancePath.' }
$AppliancePath = (Resolve-Path -LiteralPath $AppliancePath).ProviderPath
if ((Get-Content -LiteralPath "$AppliancePath\Version.txt" -Raw).Trim() -ne "SmartDrive OS $version (build $number)") {
    throw 'Rebuild SmartDrive OS for the current shared Maven version.'
}
$digests = Get-Content -LiteralPath "$AppliancePath\SHA256SUMS"
$mediaFiles = 'SmartDrive-OS.vhdx','SmartDrive-Data.vhdx'
if ($IncludeApplianceKit) {
    if ($WindowsIso) { throw 'Build Windows guest media separately from the SmartDrive OS kit.' }
    if ((Test-Path -LiteralPath $Output) -and @(Get-ChildItem -LiteralPath $Output -Force).Count) {
        throw 'Choose an empty kit destination to avoid including private media or a previous build.'
    }
    $mediaFiles += 'SmartDrive-OS.iso','Version.txt','Alpine-packages.txt','Runtime-packages.txt'
    if ($digests.Count -ne $mediaFiles.Count) { throw 'Unexpected appliance manifest entries.' }
}
foreach ($name in $mediaFiles) {
    $file = Get-Item -LiteralPath (Join-Path $AppliancePath $name)
    $hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash
    if ("$hash  $name" -notin $digests -or $file.Length -eq 0 -or
        ($file.Extension -in '.iso','.vhdx' -and $file.Length -lt 1MB)) { throw "Invalid SmartDrive OS media: $name" }
    if ($file.Extension -eq '.vhdx') { $images[$name] = @{bytes=$file.Length;sha256=$hash} }
}
$compiler = (Get-Command iscc.exe -ErrorAction Stop).Source
$destination = [IO.Directory]::CreateDirectory($Output).FullName
if ($WindowsIso) {
    $media = Join-Path $destination 'Windows11.iso'
    if (Test-Path -LiteralPath $media) { throw 'Choose a new output folder to preserve existing installation media.' }
    & "$source\tools\Verify-WindowsMedia.ps1" -Path $WindowsIso
}
$stage = Join-Path ([IO.Path]::GetTempPath()) ('SmartDriveBuild-' + [guid]::NewGuid())
[void][IO.Directory]::CreateDirectory($stage)
try {
    foreach ($role in 'Server','Client') {
        $payload = Join-Path $stage $role
        if ($role -eq 'Server') {
            & "$source\installer\windows\Copy-AppPayload.ps1" -SourceRoot $source -Destination $payload
        } else {
            [void][IO.Directory]::CreateDirectory("$payload\tools")
            foreach ($name in 'Enroll-Workstation.ps1','Connect-Workstation.ps1','WindowsDriveCredential.cs') {
                Copy-Item -LiteralPath "$source\tools\$name" -Destination "$payload\tools"
            }
        }
        Copy-Item -LiteralPath "$PSScriptRoot\$role.ps1" -Destination $payload
        foreach ($file in Get-ChildItem -LiteralPath $payload -File -Recurse -Force) {
            if ($file.Name -in 'config.example.json','config.setup.example.json','package.json','storage-icon.png') { continue }
            if ($file.Extension -notin '.js','.mjs','.css','.html','.cs','.ps1','.md') { throw "Unexpected payload file $($file.Name)" }
        }
        if ($role -eq 'Server') {
            $images | ConvertTo-Json | Set-Content -LiteralPath "$payload\images.json" -Encoding ascii
            foreach ($name in $images.Keys) { Copy-Item -LiteralPath "$AppliancePath\$name" -Destination $payload }
        }
        $zip = Join-Path $stage 'drive.zip'
        [IO.Compression.ZipFile]::CreateFromDirectory($payload,$zip)
        & $compiler /Q "/D$role" "/DRole=$role" "/DStage=$stage" "/DAppVer=$version" "/DBuildNo=$number" "/O$stage" "$PSScriptRoot\SmartDrive.iss"
        if ($LASTEXITCODE) { throw "Compilation failed for $role" }
        $exe = Join-Path $stage "SmartDrive-$role-Setup.exe"
        $log = Join-Path $stage "$role.log"
        $arguments = "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /VERIFYONLY /LOG=""$log"""
        if ($role -eq 'Server') { $arguments += ' /CURRENTUSER' }
        $probe = Start-Process -FilePath $exe -ArgumentList $arguments -Wait -PassThru -WindowStyle Hidden
        if ($probe.ExitCode -ne 0 -or !(Select-String -LiteralPath $log -SimpleMatch "SmartDrive $role payload completed successfully." -Quiet)) {
            Get-Content -LiteralPath $log -Tail 24
            throw "Embedded verification failed for $role ($($probe.ExitCode))"
        }
        Remove-Item -LiteralPath $zip
    }
    $checksums = foreach ($role in 'Server','Client') {
        $name = "SmartDrive-$role-Setup.exe"
        Copy-Item -LiteralPath (Join-Path $stage $name) -Destination $destination -Force
        $path = Join-Path $destination $name
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $path).Hash
        if ($hash -ne (Get-FileHash -LiteralPath (Join-Path $stage $name)).Hash) { throw 'Output verification failed.' }
        Write-Host "$path ($((Get-Item -LiteralPath $path).Length) bytes)"
        "$hash  $name"
    }
    if ($WindowsIso) {
        [IO.File]::Copy((Resolve-Path -LiteralPath $WindowsIso).Path,$media,$false)
        & "$source\tools\Verify-WindowsMedia.ps1" -Path $media
        $checksums += "$((Get-FileHash -LiteralPath $media -Algorithm SHA256).Hash)  Windows11.iso"
    }
    $checksums | Set-Content -Encoding ascii -LiteralPath (Join-Path $destination 'SHA256SUMS.txt')
    Copy-Item -LiteralPath "$PSScriptRoot\SETUP.md" -Destination $destination -Force
    if ($IncludeApplianceKit) {
        # Never copy a directory of potentially private ISOs or configuration.
        $folder = Join-Path $destination 'images'
        $null = New-Item -ItemType Directory -Path $folder
        foreach ($name in $mediaFiles) {
            $target = Join-Path $folder $name
            [IO.File]::Copy((Join-Path $AppliancePath $name),$target,$false)
            if ("$((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash)  $name" -notin $digests) {
                throw "Kit copy did not match the original appliance manifest: $name"
            }
        }
        [IO.File]::WriteAllText("$folder\SHA256SUMS",($digests -join "`n") + "`n",[Text.Encoding]::ASCII)
        foreach ($file in 'Export-DriveOriginCertificate.ps1','SmartDrive-OS.ps1','Set-DriveOSServices.ps1',
            'Test-DriveOSHost.ps1','Host-Switches.ps1') {
            Copy-Item -LiteralPath (Join-Path "$source\tools" $file) -Destination $destination
        }
        $guide = [IO.File]::ReadAllText("$source\os\README.md").Replace('../installer/setup/SETUP.md','SETUP.md')
        [IO.File]::WriteAllText("$destination\SmartDrive-OS.md",$guide,[Text.UTF8Encoding]::new($false))
        $all = foreach ($item in Get-ChildItem -LiteralPath $destination -Recurse -File | Sort-Object FullName) {
            $relative = $item.FullName.Substring($destination.TrimEnd('\').Length + 1).Replace('\','/')
            "$((Get-FileHash -LiteralPath $item.FullName -Algorithm SHA256).Hash)  $relative"
        }
        $all | Set-Content -LiteralPath "$destination\KIT-SHA256.txt" -Encoding ascii
    }
    $checksums
} finally {
    if ((Resolve-Path -LiteralPath $stage).Path -eq $stage -and (Split-Path $stage -Leaf) -match '^SmartDriveBuild-[0-9a-f-]{36}$') {
        Remove-Item -LiteralPath $stage -Recurse -Force
    }
}
