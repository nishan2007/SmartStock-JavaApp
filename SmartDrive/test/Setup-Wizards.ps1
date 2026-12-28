# Run in a dedicated Windows PowerShell process. No provisioning or enrollment.
$ErrorActionPreference = 'Stop'
$source = (Resolve-Path "$PSScriptRoot\..").Path
$root = Join-Path ([IO.Path]::GetTempPath()) ('DriveSetupTest-' + [guid]::NewGuid())
try {
    & "$source\installer\windows\Copy-AppPayload.ps1" -SourceRoot $source -Destination $root
    Copy-Item "$source\installer\setup\Server.ps1","$source\installer\setup\Client.ps1" -Destination $root
    function Get-VM {}
    function Get-VMSwitch {
        if ($global:CreatedSwitch) { $global:CreatedSwitch }
        [pscustomobject]@{Name='FixtureSwitch';SwitchType='External';NetAdapterInterfaceDescription='LAN'}
        [pscustomobject]@{Name='HB';SwitchType='External';NetAdapterInterfaceDescription='Unplugged'}
        [pscustomobject]@{Name='Internal';SwitchType='Internal';NetAdapterInterfaceDescription='LAN'}
        [pscustomobject]@{Name='Isolated';SwitchType='External';NetAdapterInterfaceDescription='LAN'}
    }
    function Get-NetAdapter {
        [pscustomobject]@{Name='Ethernet 2';InterfaceType=6;InterfaceGuid=$guid;InterfaceDescription='Unbound';Status='Up'}
        [pscustomobject]@{Name='Wi-Fi';InterfaceType=71;InterfaceGuid=$guid;InterfaceDescription='Wireless';Status='Up'}
        [pscustomobject]@{Name='Bound';InterfaceType=6;InterfaceGuid=$guid;InterfaceDescription='Bound';Status='Up'}
        [pscustomobject]@{InterfaceDescription='LAN';Status='Up'}
        [pscustomobject]@{InterfaceDescription='Unplugged';Status='Disconnected'}
    }
    function Get-VMNetworkAdapter { param([switch]$ManagementOS)
        if ($global:CreatedSwitch) { [pscustomobject]@{SwitchName=$global:CreatedSwitch.Name} }
        foreach ($id in 'FixtureSwitch','HB','Internal') { [pscustomobject]@{SwitchName=$id} }
    }
    function Get-VMNetworkAdapterVlan { [pscustomobject]@{OperationMode='Access';AccessVlanId=75} }
    $guid = [guid]::NewGuid()
    function Get-NetAdapterBinding { param($Name,$ComponentID)
        if ($ComponentID -ne 'vms_pp') { throw 'Wrong binding.' }
        [pscustomobject]@{Enabled=($Name -eq 'Bound')}
    }
    function New-VMSwitch { param($Name,$NetAdapterName,$AllowManagementOS)
        if ($Name -ne 'Fixture-LAN' -or $NetAdapterName -ne 'Ethernet 2' -or !$AllowManagementOS) { throw 'Unsafe switch request.' }
        $global:CreatedSwitch = [pscustomobject]@{Name=$Name;SwitchType='External';NetAdapterInterfaceDescription='Unbound'}
        $global:CreatedSwitch
    }
    & "$root\tools\Host-Switches.ps1" -OutputFile "$root\switches.txt"
    if ((Get-Content "$root\switches.txt.adapters" -Raw).Trim() -ne "$guid|Ethernet 2") { throw 'Wrong adapter list.' }
    if ((Get-Content "$root\switches.txt" -Raw).Trim() -ne 'FixtureSwitch') { throw 'Wrong switch list.' }
    function Get-Volume { param($DriveLetter) [pscustomobject]@{FileSystem='NTFS';SizeRemaining=1TB} }
    function New-VHD { throw 'Unexpected VHD creation.' }
    function New-VM { throw 'Unexpected VM creation.' }
    function Set-VMKeyProtector { throw 'Unexpected VM command.' }
    function Enable-VMTPM { throw 'Unexpected VM command.' }
    function Get-VMSecurity { throw 'Unexpected VM command.' }
    function Set-VMFirmware { throw 'Unexpected VM command.' }
    $env:SD_Mode='Host'; $env:SD_VM='Fixture'; $env:SD_Root=$root; $env:SD_GB='350'
    $env:SD_Switch='FixtureSwitch'; $env:SD_ISO="$root\fixture.iso"
    [IO.File]::WriteAllText($env:SD_ISO,'fixture')
    $env:SD_MediaPath=$env:SD_ISO
    $env:SD_Switch='Deckersdrive'
    try { & "$root\Server.ps1" -PlanOnly; throw 'Missing switch accepted.' }
    catch { if ($_.Exception.Message -notlike '*external switch*') { throw } }
    $env:SD_Switch='FixtureSwitch'
    try { & "$root\Server.ps1" -PlanOnly; throw 'Tampered media accepted.' }
    catch { if ($_.Exception.Message -notlike '*differs from the verified*') { throw } }
    $env:SD_MediaPath=$null
    $plan = & "$root\Server.ps1" -PlanOnly
    if ($plan.MaximumBytes -ne 350000000000L) { throw 'Wrong configured disk size.' }
    $env:SD_Mode='Appliance'; $env:SD_Name='Sample'; $env:SD_Local='1'; $env:SD_Share='Drive'
    $env:SD_Connector='192.168.1.5'; $env:SD_Public='https://drive.example.test'; $env:SD_LAN='192.168.1.0/24'
    $env:SD_Employee='https://employees.example.test'; $env:SD_API='https://stock.example.test'
    $media = @{}
    foreach ($file in 'SmartDrive-OS.vhdx','SmartDrive-Data.vhdx') {
        [IO.File]::WriteAllText("$root\$file",$file)
        $media[$file]=@{bytes=$file.Length;sha256=(Get-FileHash -LiteralPath "$root\$file").Hash}
    }
    $media | ConvertTo-Json | Set-Content -LiteralPath "$root\images.json"
    foreach ($cmd in 'Resize-VHD','Get-VHD','Set-VHD','Test-VHD','Set-VM','Set-VMProcessor','Get-VMFirmware',
            'Get-VMHardDiskDrive','Add-VMHardDiskDrive','Add-VMDvdDrive','Set-VMDvdDrive','Start-VM','Wait-VM',
            'Set-VMNetworkAdapter','Add-VMNetworkAdapter','Set-VMNetworkAdapterVlan') {
        Set-Item -Path "Function:\$cmd" -Value { throw 'Unexpected VM mutation during appliance planning.' }
    }
    $plan = & "$root\Server.ps1" -PlanOnly
    if ($plan.DataDisk -ne "$root\Fixture\SmartDrive-Data.vhdx" -or (Test-Path "$root\Fixture")) { throw 'Invalid OS plan.' }
    $env:SD_Canon='yes'
    function Check-CopierPlan([string]$Address, [string]$Selected, [string]$Vlan, [string]$Expected='') {
        $env:SD_CanonReceiver=$Address; $env:SD_CanonSwitch=$Selected; $env:SD_CanonVlan=$Vlan
        try { $null = & "$root\Server.ps1" -PlanOnly }
        catch { if ($Expected -and $_.Exception.Message -match $Expected) { return }; throw }
        if ($Expected) { throw "Missing copier setup rejection for $Address $Selected $Vlan" }
    }
    Check-CopierPlan '192.168.80.1/24' 'Isolated' ''
    Check-CopierPlan '10.80.0.1/24' '' '80'
    Check-CopierPlan '192.168.1.33/24' '' '80' 'overlaps'
    Check-CopierPlan '192.168.0.1/16' '' '80' 'overlaps'
    Check-CopierPlan '192.168.80.255/24' '' '80' 'host address'
    Check-CopierPlan '8.8.8.8/24' '' '80' 'private IPv4'
    Check-CopierPlan '10.80.0.1/24' 'Isolated' '80' 'either'
    Check-CopierPlan '10.80.0.1/24' '' '' 'either'
    Check-CopierPlan '10.80.0.1/24' '' '4095' 'either'
    Check-CopierPlan '10.80.0.1/24' '' '75' 'shared'
    Check-CopierPlan '10.80.0.1/24' 'FixtureSwitch' '' 'separate'
    Check-CopierPlan '10.80.0.1/24' 'HB' '' 'physical link'
    Check-CopierPlan '10.80.0.1/24' 'Internal' '' 'existing external'
    $env:SD_Canon='no'
    # Use the same commands in read-only preflight. The command stubs above
    # reject every VM change. Neither plan may create the destination folder.
    function Get-Service { [pscustomobject]@{Status='Running'} }
    function Get-CimInstance { [pscustomobject]@{FreePhysicalMemory=6MB} }
    $preview = @{VMName='Fixture';ParentFolder=$root;StaffSwitch='FixtureSwitch';StaffNetwork='192.168.1.0/24'
        Connector='192.168.1.5';CopierReceiver='192.168.80.1/24';CopierVlan='80'}
    $checks = & "$source\tools\Test-DriveOSHost.ps1" @preview
    foreach ($check in 'Storage','New folder','New VM','Staff LAN','Canon adapter') {
        if (!($checks | Where-Object { $_.Check -eq $check -and $_.State -eq 'Pass' })) { throw "Failed preflight check $check" }
    }
    $preview.CopierVlan='75'
    $checks = & "$source\tools\Test-DriveOSHost.ps1" @preview
    if (!($checks | Where-Object { $_.Check -eq 'Canon adapter' -and $_.State -eq 'Blocked' }) -or (Test-Path "$root\Fixture")) {
        throw 'Unsafe copier preflight.'
    }
    [IO.File]::AppendAllText("$root\SmartDrive-OS.vhdx",'x')
    try { & "$root\Server.ps1" -PlanOnly; throw 'Tampered appliance accepted.' }
    catch { if ($_.Exception.Message -notlike '*verification failed*') { throw } }
    $env:SD_Mode='Host'
    $env:SD_CreateSwitch='confirmed'; $env:SD_AdapterName='Ethernet 2'; $env:SD_AdapterId=$guid; $env:SD_Switch='Fixture-LAN'
    $null = & "$root\Server.ps1" -PlanOnly
    if ($global:CreatedSwitch) { throw 'Planning changed the switch.' }
    . "$root\tools\Host-Switches.ps1"
    try { New-SmartDriveHostSwitch Fixture-LAN 'Ethernet 2' ([guid]::NewGuid()); throw 'Changed adapter accepted.' }
    catch { if ($_.Exception.Message -notlike '*adapter changed*') { throw } }
    New-SmartDriveHostSwitch Fixture-LAN 'Ethernet 2' $guid
    if ('Fixture-LAN' -notin @(Get-SmartDriveSwitch) -or @(Get-SmartDriveFreeAdapter).Count) { throw 'Switch not verified.' }
    try { New-SmartDriveHostSwitch Fixture-LAN 'Ethernet 2' $guid; throw 'Duplicate switch accepted.' }
    catch { if ($_.Exception.Message -notlike '*already exists*') { throw } }
    $env:SD_Mode='Guest'; $env:SD_Name='Skeldon'; $env:SD_Local='1'; $env:SD_Share='DeckersDrive'
    $env:SD_Parent=$root; $env:SD_LAN='192.168.1.0/24'; $env:SD_Office='no'
    $env:SD_Public='https://drive.example.org'; $env:SD_Employee='https://employees.example.org'
    $env:SD_API='https://stock.example.org'; $env:SD_Remote='2'; $env:SD_RemoteName='Rosheall'
    $env:SD_Peer='https://remote.example.org'; $env:SD_Listen='192.168.1.60'; $env:SD_Connector='192.168.1.10'
    $env:SD_Cert="$root\test.pem"; $env:SD_Key="$root\test.key"
    $env:SD_Publish='a'*64; $env:SD_Token='b'*64; $env:SD_ClientId='fixture'; $env:SD_ClientSecret='fixture-secret'
    & "$root\Server.ps1" -PlanOnly
    $raw=Get-Content -LiteralPath "$root\installation.json" -Raw
    $config=$raw | ConvertFrom-Json
    if ($raw.Contains('fixture-secret') -or $config.crossStore.peers[0].store -ne '2' -or
        $config.storeNames.'1' -ne 'Skeldon' -or $config.originTls.allowedAddresses[0] -ne '192.168.1.10' -or
        $config.office -or ($env:SMARTDRIVE_SYNC_JSON | ConvertFrom-Json).peers.'2'.token -ne ('b'*64)) { throw 'Invalid guest setup.' }
    $env:SD_LAN='0.0.0.0/0'
    try { & "$root\Server.ps1" -PlanOnly; throw 'Unexpected LAN acceptance.' }
    catch { if ($_.Exception.Message -notlike '*private IPv4*') { throw } }
    $env:SD_Letter='Z'; $env:SD_Code='x'*32
    function Get-PSDrive { param($Name,$ErrorAction) }
    function Test-Path { param($LiteralPath) return ($LiteralPath -eq 'Z:\') }
    function New-Object {
        param($ComObject)
        if ($ComObject -ne 'WScript.Shell') { throw 'Unexpected COM object.' }
        $shell = [pscustomobject]@{}
        $shell | Add-Member ScriptMethod CreateShortcut {
            param($path)
            $link = [pscustomobject]@{TargetPath='';Description=''}
            $link | Add-Member ScriptMethod Save { $global:SetupTargets += @($this.TargetPath) }
            return $link
        }
        return $shell
    }
    $global:SetupTargets=@()
    Set-Content -LiteralPath "$root\tools\Enroll-Workstation.ps1" -Value 'param($PublicOrigin,$DriveLetter,[SecureString]$EnrollmentCode)
        if ($EnrollmentCode.Length -ne 32 -or $env:SD_Code -or $DriveLetter -ne "Z") { throw "Invalid enrollment" }'
    & "$root\Client.ps1"
    if (($global:SetupTargets -join ',') -ne 'Z:\,https://drive.example.org/employees/drive/') { throw 'Incorrect shortcut targets.' }
    Write-Output 'Host plan, guest configuration, subnet rejection, enrollment and shortcut fixtures passed.'
} finally {
    if ((Resolve-Path -LiteralPath $root).Path -eq $root -and (Split-Path $root -Leaf) -match '^DriveSetupTest-[0-9a-f-]{36}$') {
        Remove-Item -LiteralPath $root -Recurse -Force
    }
}
