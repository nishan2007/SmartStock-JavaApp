# Isolated command fixtures. Creates only disposable ordinary files and an IMAPI data ISO.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\..\tools\SmartDrive-OS.ps1"
$root = Join-Path ([IO.Path]::GetTempPath()) ('DriveApplianceTest-' + [guid]::NewGuid())
function Expect-Rejected([scriptblock]$Operation, [string]$Pattern) {
    try { & $Operation } catch { if ($_.Exception.Message -match $Pattern) { return }; throw }
    throw "Expected rejection: $Pattern"
}
$events = [Collections.Generic.List[string]]::new()
function Protect-DriveApplianceFolder { param($Folder) $events.Add('protect') }
function Set-VHD { param($Path,[switch]$ResetDiskIdentifier,[switch]$Force)
    if (!$ResetDiskIdentifier -or !$Force -or !$Path.StartsWith("$root\")) { throw 'Wrong disk reset.' }
    $events.Add('id')
}
function Resize-VHD { param($Path,$SizeBytes)
    if ($Path -notlike '*\SmartDrive-Data.vhdx' -or $SizeBytes -ne 300000000000L) { throw 'Wrong disk resize.' }
    $events.Add('resize')
}
function Get-VHD { param($Path) [pscustomobject]@{VhdType='Dynamic';Size=300000000000L;Attached=$false} }
function Test-VHD { param($Path) return (Test-Path -LiteralPath $Path) }
function New-VM { param($Name,$Generation,$MemoryStartupBytes,$Path,$VHDPath,$SwitchName)
    if ($Generation -ne 2 -or $MemoryStartupBytes -ne 2GB -or $VHDPath -ne "$Path\SmartDrive-OS.vhdx" -or $SwitchName -ne 'Lab') {
        throw 'Wrong VM sizing or connection.'
    }
    $events.Add('create')
    [pscustomobject]@{Id='fixture';Adapters=@([pscustomobject]@{
        SwitchName=$SwitchName;MacAddress='';DynamicMacAddressEnabled=$true;OperationMode='Untagged'
    })}
}
function Get-VMSwitch {
    foreach ($nic in 'Lab','Canon') {
        [pscustomobject]@{Name=$nic;SwitchType='External';NetAdapterInterfaceDescription=$nic;AllowManagementOS=($nic -eq 'Lab')}
    }
}
function Get-NetAdapter {
    foreach ($nic in 'Lab','Canon') { [pscustomobject]@{Status='Up';InterfaceDescription=$nic} }
}
function Get-VMNetworkAdapter { param($VM,[switch]$ManagementOS)
    if ($ManagementOS) { return [pscustomobject]@{SwitchName='Lab';OperationMode='Untagged'} }
    $VM.Adapters
}
function Set-VMNetworkAdapter { param($VMNetworkAdapter,$StaticMacAddress,$DhcpGuard,$RouterGuard,$MacAddressSpoofing)
    if ($StaticMacAddress) {
        $VMNetworkAdapter.MacAddress = $StaticMacAddress
        $VMNetworkAdapter.DynamicMacAddressEnabled = $false
        $events.Add('staff')
    } else {
        $VMNetworkAdapter.DhcpGuard = $DhcpGuard
        $VMNetworkAdapter.RouterGuard = $RouterGuard
        $VMNetworkAdapter.MacAddressSpoofing = $MacAddressSpoofing
        $events.Add('guard')
    }
}
function Add-VMNetworkAdapter { param($VM,$Name,$SwitchName,$StaticMacAddress,[switch]$Passthru)
    if ($Name -ne 'Canon intake' -or !$Passthru) { throw 'Unexpected second adapter.' }
    $adapter = [pscustomobject]@{
        Name=$Name;SwitchName=$SwitchName;MacAddress=$StaticMacAddress;DynamicMacAddressEnabled=$false
        Rules=[Collections.Generic.List[object]]::new()
        DhcpGuard='Off';RouterGuard='Off';MacAddressSpoofing='On';OperationMode='';AccessVlanId=0
    }
    $VM.Adapters += $adapter
    $events.Add('copier-' + $SwitchName)
    $adapter
}
function Add-VMNetworkAdapterExtendedAcl {
    param($VMNetworkAdapter,$Direction,$Action,$Weight,$Protocol,$LocalPort,$RemotePort,$RemoteIPAddress)
    if ($VMNetworkAdapter.Name -ne 'Canon intake' -or $VMNetworkAdapter.DhcpGuard -ne 'On') { throw 'Wrong adapter.' }
    $VMNetworkAdapter.Rules.Add([pscustomobject]@{Direction=$Direction;Action=$Action;Weight=$Weight;Protocol=$Protocol
        LocalPort=$LocalPort;RemotePort=$RemotePort;RemoteIPAddress=$RemoteIPAddress})
    if ($alterRule -and $Weight -eq 1) { $VMNetworkAdapter.Rules[0].Action='Allow' }
}
function Get-VMNetworkAdapterExtendedAcl { param($VMNetworkAdapter)
    $VMNetworkAdapter.Rules
}
function Set-VMNetworkAdapterVlan { param($VMNetworkAdapter,[switch]$Access,[switch]$Untagged,$VlanId)
    if ($Access -eq $Untagged) { throw 'Choose one mode.' }
    if ($Access) {
        $VMNetworkAdapter.OperationMode='Access'
        $VMNetworkAdapter.AccessVlanId = $VlanId + $offset
        $events.Add('access-' + $VlanId)
    } else {
        $VMNetworkAdapter.OperationMode='Untagged'
        $events.Add('untagged')
    }
}
function Get-VMNetworkAdapterVlan { param($VMNetworkAdapter)
    $VMNetworkAdapter
}
function Get-VM { param($Id) [pscustomobject]@{Heartbeat=$heartbeat} }
function Set-VM { param($VM,$AutomaticStartAction,$AutomaticStopAction,$AutomaticCheckpointsEnabled,$ErrorAction)
    $events.Add('auto-' + $AutomaticStartAction)
}
function Set-VMProcessor { param($VM,$Count) if ($Count -ne 2) { throw 'Wrong CPU count.' } }
function Get-VMHardDiskDrive { param($VM) 'boot' }
function Set-VMFirmware { param($VM,$EnableSecureBoot,$SecureBootTemplate,$FirstBootDevice)
    if ($EnableSecureBoot -ne 'On' -or $SecureBootTemplate -ne 'MicrosoftUEFICertificateAuthority' -or
        $FirstBootDevice -ne 'boot') { throw 'Invalid boot policy.' }
    $events.Add('secure')
}
function Get-VMFirmware { param($VM) [pscustomobject]@{SecureBoot='On';SecureBootTemplate='MicrosoftUEFICertificateAuthority'} }
function Set-VMKeyProtector { param($VM,[switch]$NewLocalKeyProtector)
    if (!$NewLocalKeyProtector) { throw 'Missing virtual TPM protector.' }
    $events.Add('protector')
}
function Enable-VMTPM { param($VM) $events.Add('tpm') }
function Get-VMSecurity { param($VM) [pscustomobject]@{TpmEnabled=$tpm} }
function Add-VMHardDiskDrive { param($VM,$Path) $events.Add('data') }
function Add-VMDvdDrive { param($VM,$Path,[switch]$Passthru)
    $contents = [Text.Encoding]::UTF8.GetString([IO.File]::ReadAllBytes($Path))
    if ($Passthru) {
        if (!$contents.Contains('SDAUTH') -or !$contents.Contains('OPTIONS.JSN') -or
            !$contents.Contains('"clientSecret":"fixture-secret"') -or !$contents.Contains('"clientSecret":"fixture-access"') -or
            !$contents.Contains($seed.servicesId)) { throw 'Invalid private DVD.' }
        $events.Add('private')
        return [pscustomobject]@{Path=$Path}
    }
    if (!$contents.Contains('SDSETUP') -or !$contents.Contains('DRIVE.JSN') -or !$contents.Contains('"store":"1"') -or
        $contents.Contains('never-copy') -or $contents.Contains('fixture-secret') -or
        $contents.Contains('fixture-access')) { throw 'Invalid setup media.' }
    $events.Add('dvd')
}
function Set-VMDvdDrive { param($VMDvdDrive,$Path,$ErrorAction)
    if ($Path -or $VMDvdDrive.Path -notlike '*\Services.iso' -or !(Test-Path -LiteralPath $VMDvdDrive.Path)) {
        throw 'Wrong DVD ejected.'
    }
    $events.Add('eject')
}
function Start-VM { param($VM) $events.Add('start') }
function Wait-VM { param($VM,$For,$Timeout,$ErrorAction)
    if ($For -ne 'Heartbeat' -or $Timeout -ne 300) { throw 'Wrong readiness gate.' }
    $events.Add('wait')
}
try {
    $null = New-Item -ItemType Directory -Path $root
    $env:SD_VM='DriveTest'; $env:SD_Local='1'; $env:SD_Name='Sample'; $env:SD_Share='Drive'
    $env:SD_LAN='10.0.2.0/24'; $env:SD_Connector='10.0.2.2'; $env:SD_ClientSecret='never-copy'
    $env:SD_Public='https://drive.example.test'; $env:SD_Employee='https://employees.example.test'
    $env:SD_API='https://stock.example.test'
    $seed = Get-DriveApplianceSeed
    $env:SD_Remote=$null; $env:SD_OneDrive='no'
    if (Get-DriveApplianceServices $seed) { throw 'Unrequested cloud services enabled.' }
    $env:SD_Connector='127.0.0.1'
    Expect-Rejected { Get-DriveApplianceSeed } 'private IPv4'
    $env:SD_Connector='10.0.2.2'; $env:SD_LAN='10.0.2.0/7'
    Expect-Rejected { Get-DriveApplianceSeed } 'private IPv4'
    Expect-Rejected { Get-DriveHttpsOrigin 'https://a:b@store.test/path' } 'HTTPS'
    $images = @{}
    foreach ($name in 'SmartDrive-OS.vhdx','SmartDrive-Data.vhdx') {
        [IO.File]::WriteAllText("$root\$name",$name)
        $images[$name] = @{bytes=$name.Length;sha256=(Get-FileHash -LiteralPath "$root\$name").Hash}
    }
    $manifest = "$root\images.json"
    $images | ConvertTo-Json | Set-Content -LiteralPath $manifest
    $tpm=$true; $heartbeat='OkApplicationsUnknown'
    function Invoke-Fixture([string]$Name) {
        $events.Clear()
        Initialize-DriveAppliance $Name "$root\$Name" Lab 300000000000L $root $manifest $seed
    }
    Invoke-Fixture 'Good'
    if (($events -join ',') -ne 'protect,id,id,resize,create,auto-Nothing,secure,protector,tpm,data,dvd,start,wait,auto-Start') {
        throw "Unexpected activation sequence: $events"
    }
    Expect-Rejected { Invoke-Fixture 'Good' } 'already exists'
    # Force a short source stream after a real IMAPI image has been written.
    # A partial private ISO must be removed without touching existing files.
    $image = New-Object -ComObject IMAPI2FS.MsftFileSystemImage
    try {
        $image.FileSystemsToCreate = 1
        $image.Root.AddTree("$root\Good",$false)
        $result = $image.CreateResultImage()
        $partial = "$root\partial.iso"
        $size = [long]$result.TotalBlocks * $result.BlockSize
        Expect-Rejected { [DriveImageStream]::Save($result.ImageStream,$partial,($size + 1)) } 'Incomplete setup DVD'
        if (Test-Path -LiteralPath $partial) { throw 'Partial private DVD was retained.' }
        [IO.File]::WriteAllText($partial,'keep')
        try { [DriveImageStream]::Save($result.ImageStream,$partial,$size); throw 'Overwrote existing media.' }
        catch [Management.Automation.MethodInvocationException] { }
        if ([IO.File]::ReadAllText($partial) -ne 'keep') { throw 'An existing file was modified.' }
    } finally {
        if ($result) { [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($result) }
        [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($image)
    }
    $tpm=$false
    Expect-Rejected { Invoke-Fixture 'NoTPM' } 'virtual TPM'
    if ($events.Contains('start') -or $events.Contains('data')) { throw 'TPM failure permitted launch.' }
    $tpm=$true; $heartbeat='NoContact'
    Expect-Rejected { Invoke-Fixture 'NoHeartbeat' } 'did not confirm'
    if ($events.Contains('auto-Start')) { throw 'Startup enabled without heartbeat.' }
    $env:SD_Remote='2'; $env:SD_Peer='https://peer.example.test'; $env:SD_RemoteName='Remote'
    $env:SD_Publish='a'*64; $env:SD_Token='a'*64; $env:SD_ClientId='fixture-client'; $env:SD_ClientSecret='fixture-access'
    Expect-Rejected { Get-DriveApplianceServices $seed } 'distinct'
    $env:SD_Token='b'*64; $env:SD_OneDrive='yes'; $env:SD_Tenant='example.test'; $env:SD_AppId='sample-id'
    $env:SD_AppSecret='fixture-secret'; $env:SD_DriveId='sample-drive'; $env:SD_FolderId='../folder'
    Expect-Rejected { Get-DriveApplianceServices $seed } 'folder'
    $env:SD_FolderId='sample-folder'
    $services = Get-DriveApplianceServices $seed
    if ($seed.servicesId -notmatch '^[a-f0-9]{32}$' -or ($seed | ConvertTo-Json) -match 'fixture') { throw 'Bad service binding.' }
    $heartbeat='OkApplicationsHealthy'
    $events.Clear()
    Initialize-DriveAppliance Cloud "$root\Cloud" Lab 300000000000L $root $manifest $seed $services
    if (($events -join ',') -notmatch 'dvd,private,start,wait,eject,auto-Start$' -or (Test-Path "$root\Cloud\Services.iso")) {
        throw 'Private setup media was not removed after confirmed startup.'
    }
    if ((Get-Content -LiteralPath "$root\Cloud\Setup.json" -Raw) -match 'fixture-access|fixture-secret') { throw 'Secret in service binding.' }
    $heartbeat='NoContact'
    $events.Clear()
    Expect-Rejected { Initialize-DriveAppliance CloudFail "$root\CloudFail" Lab 300000000000L $root $manifest $seed $services } 'did not confirm'
    if (!$events.Contains('eject') -or (Test-Path "$root\CloudFail\Services.iso")) { throw 'Failed setup left a private DVD.' }
    $heartbeat='OkApplicationsHealthy'
    $env:SD_Canon='yes'; $env:SD_CanonReceiver='192.168.80.1/24'; $env:SD_CanonSwitch=$null; $env:SD_CanonVlan='80'
    $tagged = Get-DriveCopierPlan $seed Lab
    $offset=0
    $events.Clear()
    Initialize-DriveAppliance Tagged "$root\Tagged" Lab 300000000000L $root $manifest $seed $services $tagged
    $saved = (Get-Content -LiteralPath "$root\Tagged\Setup.json" -Raw | ConvertFrom-Json).copier
    if ($saved.mac -eq $saved.staffMac -or $saved.receiver -ne $env:SD_CanonReceiver -or $saved.mac -ne $seed.copier.mac -or
        ($events -join ',') -notmatch 'staff,copier-Lab,guard,access-80,secure,protector,tpm,data,dvd,private,start,wait,eject,auto-Start$') {
        throw 'Tagged copier setup incomplete.'
    }
    $events.Clear()
    $offset=1
    Expect-Rejected { Initialize-DriveAppliance Wrong "$root\Wrong" Lab 300000000000L $root $manifest $seed $services $tagged } 'VLAN settings'
    if ($events.Contains('start') -or $events.Contains('private')) { throw 'Wrong VLAN permitted startup.' }
    Expect-Rejected { Initialize-DriveAppliance Absent "$root\Absent" Lab 300000000000L $root $manifest $seed } 'Missing copier'
    if (Test-Path "$root\Absent") { throw 'Unpaired configuration wrote to disk.' }
    $events.Clear()
    $env:SD_CanonVlan=$null; $env:SD_CanonSwitch='Canon'
    $dedicated = Get-DriveCopierPlan $seed Lab
    Initialize-DriveAppliance Dedicated "$root\Dedicated" Lab 300000000000L $root $manifest $seed $services $dedicated
    if (($events -join ',') -notmatch 'staff,copier-Canon,guard,untagged,secure,protector,tpm,data,dvd,private,start,wait,eject,auto-Start$') {
        throw 'Dedicated copier setup incomplete.'
    }
    $seed.Remove('copier')
    $events.Clear()
    $pilot=Get-DriveRestrictedPilotPlan $seed Lab '10.0.2.1' @('10.0.2.8','10.0.2.9')
    $rules=@(Get-DrivePilotRules $pilot)
    if ($rules.Count -ne 13 -or $rules[0].Action -ne 'Deny' -or $rules[1].Action -ne 'Deny' -or
        @($rules | Where-Object Protocol -EQ TCP).Count -ne 8 -or @($rules | Where-Object Protocol -EQ UDP).Count -ne 3) {
        throw 'Missing default deny or restricted allow rules.'
    }
    foreach ($rule in $rules) {
        if ($rule.Action -eq 'Allow' -and $rule.Protocol -eq 'TCP' -and
            ($rule.RemoteIPAddress -notin '10.0.2.8/32','10.0.2.9/32' -or $rule.LocalPort -notin '139','445')) {
            throw 'Broad pilot TCP rule.'
        }
    }
    foreach ($bad in '10.0.2.1','10.0.2.2','10.0.2.255','10.0.2.0','10.0.2.9','10.0.3.4','0.0.0.0/0') {
        $pilot.Sources=@('10.0.2.9',$bad)
        Expect-Rejected { Assert-DriveCopierPlan $seed Lab $pilot } 'private'
    }
    $pilot.Sources=@('10.0.2.8','10.0.2.9')
    $alterRule=$true
    Expect-Rejected { Initialize-DriveAppliance BadAcl "$root\BadAcl" Lab 300000000000L $root $manifest $seed $null $pilot } 'ACL verification failed'
    if ($events.Contains('start')) { throw 'VM started despite a modified ACL.' }
    $events.Clear()
    $alterRule=$false
    Initialize-DriveAppliance Pilot "$root\Pilot" Lab 300000000000L $root $manifest $seed $null $pilot
    if (!$events.Contains('start') -or !$events.Contains('untagged')) { throw 'Pilot boot failed.' }
    $seed.Remove('copier')
    [IO.File]::WriteAllText("$root\SmartDrive-OS.vhdx",'XmartDrive-OS.vhdx')
    Expect-Rejected { Invoke-Fixture 'Tampered' } 'verification failed'
    if ($events.Contains('resize') -or $events.Contains('create')) { throw 'Corrupt media accepted.' }
    Write-Output 'Appliance fixtures passed, including separate private DVD, integrity, boot order and failure handling.'
} finally {
    if ((Split-Path $root -Leaf) -match '^DriveApplianceTest-[0-9a-f-]{36}$' -and (Resolve-Path -LiteralPath $root).Path -eq $root) {
        Remove-Item -LiteralPath $root -Recurse -Force
    }
}
