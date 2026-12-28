param([switch]$PlanOnly)
$ErrorActionPreference = 'Stop'
$tools = Join-Path $PSScriptRoot 'tools'
$installer = Join-Path $PSScriptRoot 'installer\windows'
$appliance = $env:SD_Mode -eq 'Appliance'
if ($appliance -or $env:SD_Mode -eq 'Host') {
    $name = $env:SD_VM
    $switch = $env:SD_Switch
    $iso = $env:SD_ISO
    $parent = $env:SD_Root
    if ($name -notmatch '^[A-Za-z][A-Za-z0-9-]{0,39}$' -or $parent -notmatch '^[A-Za-z]:\\' -or
        $env:SD_GB -notmatch '^[1-9]\d{0,4}$' -or [int]$env:SD_GB -gt 64000) { throw 'Check VM name, local storage folder and data disk capacity (1 to 64000 GB).' }
    if ($appliance) {
        . "$tools\SmartDrive-OS.ps1"
        $seed = Get-DriveApplianceSeed
        try { $services = Get-DriveApplianceServices $seed } finally {
            foreach ($key in 'Publish','Token','ClientSecret','ClientId','AppSecret') {
                [Environment]::SetEnvironmentVariable('SD_' + $key,$null,'Process')
            }
        }
        if ([int]$env:SD_GB -lt 8) { throw 'Allow at least 8 GB for SmartDrive OS data.' }
        if ($parent -match '[*?\[\]]' -or $parent.Substring(2).Contains(':') -or [IO.Path]::GetFullPath($parent) -ne $parent) {
            throw 'Specify a local folder without wildcards or relative path segments.'
        }
    } elseif ($iso -notmatch '^[A-Za-z]:\\.+\.iso$' -or !(Test-Path -LiteralPath $iso -PathType Leaf)) { throw 'Select an existing local Windows installation ISO.' }
    $folder = Join-Path $parent $name
    $vmPath = Join-Path $folder 'VM'
    $data = Join-Path $folder 'Data.vhdx'
    if ($appliance) { $data = Join-Path $folder 'SmartDrive-Data.vhdx' }
    if (Test-Path -LiteralPath $folder) { throw 'The VM storage folder already exists. Review it before proceeding with a new name or location.' }
    if (Get-VM | Where-Object Name -EQ $name) { throw 'This virtual machine already exists.' }
    . "$tools\Host-Switches.ps1"
    $createSwitch = $env:SD_CreateSwitch -eq 'confirmed'
    if ($createSwitch) {
        if ($switch -ne "$name-LAN") { throw 'Invalid new switch name.' }
        $selection = @{SwitchName=$switch;AdapterName=$env:SD_AdapterName;AdapterId=$env:SD_AdapterId}
        Get-Command New-VMSwitch -ErrorAction Stop | Out-Null
        New-SmartDriveHostSwitch @selection -WhatIf
    } elseif (!$switch -or $switch -notin @(Get-SmartDriveSwitch)) {
        throw 'The external switch is no longer connected. Go back to the network page and refresh the list.'
    }
    foreach ($cmd in 'New-VHD','New-VM','Set-VMKeyProtector','Enable-VMTPM','Get-VMSecurity','Set-VMFirmware') {
        if (!(Get-Command $cmd -ErrorAction SilentlyContinue)) { throw 'Install Hyper-V management tools with virtual TPM support.' }
    }
    $capacity = [int]$env:SD_GB
    $plan = & "$tools\Manage-Storage.ps1" -Action Plan -PilotPath $data -PilotGB $capacity
    if ($plan.HostFileSystem -notin 'NTFS','ReFS') { throw 'Use an NTFS or ReFS host volume.' }
    if ($appliance) {
        $copierPlan = $null
        if ($env:SD_Canon -eq 'yes') { $copierPlan = Get-DriveCopierPlan $seed $switch -CreatingSwitch:$createSwitch }
        foreach ($command in 'Resize-VHD','Get-VHD','Set-VHD','Test-VHD','Set-VM','Set-VMProcessor','Get-VMFirmware',
            'Get-VMHardDiskDrive','Add-VMHardDiskDrive','Add-VMDvdDrive','Set-VMDvdDrive','Start-VM','Wait-VM') {
            Get-Command $command -ErrorAction Stop | Out-Null
        }
        if ($plan.HostFreeBytes -lt ($plan.MaximumBytes + 5GB)) { throw 'Allow space for the data capacity plus 5 GiB for SmartDrive OS and headroom.' }
        $manifest = Join-Path $PSScriptRoot 'images.json'
        Test-DriveApplianceImages $PSScriptRoot $manifest
        if ($PlanOnly) { return $plan }
        if ($createSwitch) { New-SmartDriveHostSwitch @selection }
        Initialize-DriveAppliance $name $folder $switch $plan.MaximumBytes $PSScriptRoot $manifest $seed $services $copierPlan
        return
    }
    if ($plan.HostFreeBytes -lt ($plan.MaximumBytes + 85GB)) { throw 'Allow space for the selected data capacity plus 85 GiB for Windows and headroom.' }
    if ($iso -eq $env:SD_MediaPath) {
        & "$tools\Verify-WindowsMedia.ps1" -Path $iso
    }
    if ($PlanOnly) { return $plan }
    if ($createSwitch) { New-SmartDriveHostSwitch @selection }
    & "$tools\Manage-Storage.ps1" -Action CreatePilot -PilotPath $data -PilotGB $capacity
    & "$tools\Initialize-VM.ps1" -Name $name -Root $vmPath -SwitchName $switch -WindowsIso $iso -DataDisk $data
    return
}
if ($env:SD_Mode -ne 'Guest') { throw 'Select the Hyper-V host or guest step.' }
$node = Join-Path $env:ProgramFiles 'nodejs\node.exe'
if ($PlanOnly) { $node = (Get-Command node.exe).Source }
if (!(Test-Path -LiteralPath $node -PathType Leaf)) { throw 'Install 64-bit Node.js 24 for all users in Program Files before guest setup.' }
if ([int]((& $node -v).TrimStart('v').Split('.')[0]) -lt 22) { throw 'Install Node.js 24 for all users.' }
$local = $env:SD_Local
$remote = $env:SD_Remote
if ($local -notmatch '^[1-9]\d{0,8}$' -or !$env:SD_Name) { throw 'Supply the local store name and numeric SmartStock ID.' }
if ($env:SD_Parent -notmatch '^[A-Za-z]:\\' -or !(Test-Path -LiteralPath ($env:SD_Parent.Substring(0,3)))) { throw 'Select a mounted local volume for the data folder.' }
$network = $env:SD_LAN
if ($network -notmatch '^((10|192\.168|172\.(1[6-9]|2\d|3[01]))\.[0-9.]+)/(\d{1,2})$') { throw 'Enter a private IPv4 subnet in CIDR notation.' }
$prefix = [int]$Matches[4]
$address = $Matches[1]
$minimum = if ($address.StartsWith('10.')) { 8 } elseif ($address.StartsWith('172.')) { 12 } else { 16 }
if ($prefix -lt $minimum -or $prefix -gt 32 -or $address.Split('.').Count -ne 4 -or
    !($address -as [ipaddress]) -or ([ipaddress]$address).ToString() -ne $address) { throw 'Invalid private LAN subnet.' }
$setup = @{
    installationName=$env:SD_Share; dataParent=$env:SD_Parent; serverName=$env:COMPUTERNAME
    storeIds=@($local); storeNames=@{$local=$env:SD_Name}
    publicOrigin=$env:SD_Public; employeeOrigin=$env:SD_Employee; employeeServer=$env:SD_API
    office=($env:SD_Office -eq 'yes')
}
if ($setup.office) { $setup.Remove('office') }
if ($env:SD_Listen) {
    $setup.originTls=@{listenAddress=$env:SD_Listen; allowedAddresses=@($env:SD_Connector)
        certificatePath=$env:SD_Cert; privateKeyPath=$env:SD_Key}
}
$env:SMARTDRIVE_SYNC_JSON = $null
if ($remote) {
    if ($remote -eq $local -or $remote -notmatch '^[1-9]\d{0,8}$' -or !$env:SD_RemoteName -or
        $env:SD_Publish -cnotmatch '^[a-f0-9]{64}$' -or $env:SD_Token -cnotmatch '^[a-f0-9]{64}$' -or
        $env:SD_Publish -eq $env:SD_Token -or !$env:SD_ClientId -or !$env:SD_ClientSecret) {
        throw 'Use a different remote store, two distinct 64-character lowercase hex sync keys, and both Cloudflare Access credentials.'
    }
    $setup.storeNames[$remote] = $env:SD_RemoteName
    $setup.crossStore = @{publish=@($local); peers=@(@{store=$remote;origin=$env:SD_Peer})}
    $env:SMARTDRIVE_SYNC_JSON = @{publish=@{$local=$env:SD_Publish};peers=@{$remote=@{
        token=$env:SD_Token;clientId=$env:SD_ClientId;clientSecret=$env:SD_ClientSecret
    }}} | ConvertTo-Json -Depth 6 -Compress
}
$env:SD_Publish=$env:SD_Token=$env:SD_ClientId=$env:SD_ClientSecret=$null
$inputFile = Join-Path $PSScriptRoot 'wizard.json'
$config = Join-Path $PSScriptRoot 'installation.json'
$setup | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $inputFile -Encoding UTF8
& $node "$tools\configure-installation.mjs" $inputFile $config
if ($LASTEXITCODE) { throw 'Check the store, hostname, HTTPS origins and storage settings.' }
if ($PlanOnly) { return }
if (Test-Path -LiteralPath (Join-Path ([Environment]::GetFolderPath('Desktop')) ($env:SD_Share + ' Management.lnk'))) {
    throw 'Review the existing management desktop shortcut before setting up this server.'
}
if (Test-Path -LiteralPath 'C:\ProgramData\SmartDrive') { throw 'Service state already exists. Use the maintenance tools to review the existing installation.' }
if (Get-NetTCPConnection -State Listen -LocalPort 4178 -ErrorAction SilentlyContinue) { throw 'TCP port 4178 is in use.' }
foreach ($rule in 'SmartDrive-SMB','SmartDrive-Discovery','SmartDrive-DiscoveryMetadata') {
    if (Get-NetFirewallRule -Name $rule -ErrorAction SilentlyContinue) { throw 'SmartDrive firewall rules already exist. Review the previous installation.' }
}
$shares = @{ConfigPath=$config; ClientNetworks=@($network); NodePath=$node}
$service = @{ConfigPath=$config; NodePath=$node}
& "$installer\Initialize-Shares.ps1" @shares -WhatIf
& "$installer\Install-Service.ps1" @service -WhatIf
& "$installer\Initialize-Shares.ps1" @shares
& "$installer\Install-Service.ps1" @service
$env:SMARTDRIVE_SYNC_JSON = $null
& 'C:\Program Files\SmartDrive\tools\Install-ManagementShortcut.ps1' -ConfigPath $config -Guest
