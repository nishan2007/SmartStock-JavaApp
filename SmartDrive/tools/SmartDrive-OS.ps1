# SmartDrive OS Gen2 provisioning and private services media.
function Test-DrivePrivateIPv4([string]$Address, [int]$Prefix=32) {
    if ($Address -notmatch '^\d+\.\d+\.\d+\.\d+$' -or !($Address -as [ipaddress]) -or
        ([ipaddress]$Address).ToString() -ne $Address -or $Prefix -gt 32) { return $false }
    return (($Address -match '^10\.' -and $Prefix -ge 8) -or
        ($Address -match '^172\.(1[6-9]|2\d|3[01])\.' -and $Prefix -ge 12) -or
        ($Address -match '^192\.168\.' -and $Prefix -ge 16))
}

function Get-DriveHttpsOrigin([string]$Value) {
    $url = $Value -as [Uri]
    if (!$url -or !$url.IsAbsoluteUri -or $url.Scheme -ne 'https' -or $url.UserInfo -or
        $url.Host -notmatch '^[a-z0-9.-]+$' -or $Value.TrimEnd('/') -ne $url.GetLeftPart([UriPartial]::Authority)) {
        throw 'Use approved HTTPS origins with no credentials, paths, queries or fragments.'
    }
    return $url.GetLeftPart([UriPartial]::Authority)
}

function Get-DriveApplianceSeed {
    if ($env:SD_VM -notmatch '^[A-Za-z][A-Za-z0-9-]{0,14}$' -or $env:SD_VM.EndsWith('-') -or
        $env:SD_VM -match '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$' -or
        $env:SD_Share -notmatch '^[A-Za-z][A-Za-z0-9_-]{0,39}$' -or
        $env:SD_Share -match '^(ScanIntake|global|homes|printers|CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$' -or
        $env:SD_Local -notmatch '^[1-9][0-9]{0,8}$' -or [string]::IsNullOrWhiteSpace($env:SD_Name) -or
        $env:SD_Name.Length -gt 100 -or $env:SD_Name -match '[\x00-\x1f\x7f]') {
        throw 'Use a valid hostname (1-15 characters), share name, store name and numeric SmartStock store ID.'
    }
    if ($env:SD_LAN -notmatch '^([0-9.]+)/([1-9][0-9]?)$' -or
        !(Test-DrivePrivateIPv4 $Matches[1] ([int]$Matches[2])) -or !(Test-DrivePrivateIPv4 $env:SD_Connector)) {
        throw 'Specify a private IPv4 client subnet in CIDR notation and the private IPv4 address of the HTTPS connector.'
    }
    # No passwords, private keys or account tokens go on the DVD.
    return [ordered]@{
        version=1; server=$env:SD_VM; share=$env:SD_Share; store=$env:SD_Local; name=$env:SD_Name
        network=$env:SD_LAN; connector=$env:SD_Connector
        publicOrigin=Get-DriveHttpsOrigin $env:SD_Public
        employeeOrigin=Get-DriveHttpsOrigin $env:SD_Employee
        employeeServer=Get-DriveHttpsOrigin $env:SD_API
    }
}

function Get-DriveNetworkRange([string]$Cidr) {
    if ($Cidr -notmatch '^([0-9.]+)/([1-9][0-9]?)$' -or !(Test-DrivePrivateIPv4 $Matches[1] ([int]$Matches[2]))) {
        throw 'Use a private IPv4 address and prefix for the copier network.'
    }
    $octets = ([ipaddress]$Matches[1]).GetAddressBytes()
    [long]$address = 0
    foreach ($octet in $octets) { $address = $address * 256 + $octet }
    [long]$size = [Math]::Pow(2,32 - [int]$Matches[2])
    $first = $address - ($address % $size)
    [pscustomobject]@{Address=$address;First=$first;Last=($first + $size - 1)}
}

function Assert-DriveCopierPlan($Seed, [string]$StaffSwitch, $Plan) {
    $link = $Seed.copier
    if (!$Plan -and !$link) { return }
    if (!$Plan -or !$link -or $link.mac -cnotmatch '^02[a-f0-9]{10}$' -or
        $link.staffMac -cnotmatch '^02[a-f0-9]{10}$' -or $link.mac -eq $link.staffMac) {
        throw 'Missing copier network configuration or invalid adapter identity.'
    }
    if ($Plan.RestrictedPilot) {
        if (!$StaffSwitch -or $StaffSwitch -ne $Plan.SwitchName -or $StaffSwitch -match '[*?\[\]\x00-\x1f]' -or
            $Plan.Vlan -or $link.receiver -or !$link.pilotDhcpServer -or $link.pilotDhcpServer -ne $Plan.DhcpServer -or
            !$Plan.Sources -or @($Plan.Sources).Count -gt 12 -or [int]($Seed.network.Split('/')[1]) -lt 16) {
            throw 'A restricted LAN pilot requires a pinned DHCP server, two untagged adapters and explicit copier addresses.'
        }
        $range = Get-DriveNetworkRange $Seed.network
        $seen = @{}
        foreach ($ip in @($Seed.connector,$Plan.DhcpServer) + @($Plan.Sources)) {
            $number = (Get-DriveNetworkRange ($ip + '/32')).Address
            if ($number -le $range.First -or $number -ge $range.Last -or $seen[$ip]) {
                throw 'The connector, DHCP server and copier IPs must be distinct private hosts on the pilot LAN.'
            }
            $seen[$ip] = $true
        }
        return
    }
    $lan = Get-DriveNetworkRange $link.receiver
    if ($lan.Address -le $lan.First -or $lan.Address -ge $lan.Last) {
        throw 'Use a host address for the copier receiver, not the network or broadcast address.'
    }
    foreach ($cidr in $Seed.network,($Seed.connector + '/32')) {
        $other = Get-DriveNetworkRange $cidr
        if ($lan.First -le $other.Last -and $other.First -le $lan.Last) {
            throw 'The copier network overlaps the staff LAN or HTTPS connector.'
        }
    }
    if (!$StaffSwitch -or [string]::IsNullOrWhiteSpace($Plan.SwitchName) -or
        $Plan.SwitchName -match '[*?\[\]\x00-\x1f]' -or $Plan.SwitchName.Trim() -ne $Plan.SwitchName -or
        ($Plan.Vlan -eq 0 -and $Plan.SwitchName -eq $StaffSwitch) -or
        ($Plan.Vlan -ne 0 -and ($Plan.SwitchName -ne $StaffSwitch -or $Plan.Vlan -lt 2 -or $Plan.Vlan -gt 4094))) {
        throw 'Choose a separate external switch or a tagged copier VLAN on the staff switch.'
    }
}

function Assert-DriveCopierSwitch($Plan) {
    $external = @(Get-VMSwitch -ErrorAction Stop | Where-Object Name -EQ $Plan.SwitchName)
    if ($external.Count -ne 1 -or $external[0].SwitchType -ne 'External') {
        throw 'The copier switch must be an existing external Hyper-V switch.'
    }
    $descriptions = @($external[0].NetAdapterInterfaceDescription) + @($external[0].NetAdapterInterfaceDescriptions)
    if (!(Get-NetAdapter -ErrorAction Stop | Where-Object { $_.Status -eq 'Up' -and $_.InterfaceDescription -in $descriptions })) {
        throw 'The copier switch has no active physical link.'
    }
    $management = @(Get-VMNetworkAdapter -ManagementOS -ErrorAction Stop | Where-Object SwitchName -EQ $Plan.SwitchName)
    if ($Plan.RestrictedPilot) {
        if ($management.Count -ne 1 -or !$external[0].AllowManagementOS -or
            (Get-VMNetworkAdapterVlan -VMNetworkAdapter $management[0] -ErrorAction Stop).OperationMode -ne 'Untagged') {
            throw 'A restricted pilot requires one untagged host adapter on the selected external switch.'
        }
        foreach ($command in 'Get-VMNetworkAdapterExtendedAcl','Add-VMNetworkAdapterExtendedAcl') {
            Get-Command $command -ErrorAction Stop | Out-Null
        }
        return
    }
    if (!$Plan.Vlan -and ($management.Count -or $external[0].AllowManagementOS)) {
        throw 'The dedicated copier switch must have Windows host access disabled.'
    }
    foreach ($nic in $management) {
        $vlan = Get-VMNetworkAdapterVlan -VMNetworkAdapter $nic -ErrorAction Stop
        if ($vlan.OperationMode -ne 'Untagged' -and
            !($vlan.OperationMode -eq 'Access' -and $vlan.AccessVlanId -ne $Plan.Vlan)) {
            throw 'The copier VLAN is shared with the Windows host or host isolation cannot be verified.'
        }
    }
}

# Explicit administrator-only pilot provisioning. Never selected as a
# fallback by the regular isolated-network installer.
function Get-DriveRestrictedPilotPlan($Seed, [string]$StaffSwitch, [string]$DhcpServer, [string[]]$CopierAddresses) {
    if ($Seed.copier) { throw 'Choose a single copier network mode before installation.' }
    $plan = [pscustomobject]@{RestrictedPilot=$true;SwitchName=$StaffSwitch;Vlan=0;DhcpServer=$DhcpServer;Sources=$CopierAddresses}
    $Seed.copier = [ordered]@{pilotDhcpServer=$DhcpServer
        mac='02' + [guid]::NewGuid().ToString('N').Substring(0,10)
        staffMac='02' + [guid]::NewGuid().ToString('N').Substring(0,10)}
    Assert-DriveCopierPlan $Seed $StaffSwitch $plan
    Assert-DriveCopierSwitch $plan
    return $plan
}

function Get-DrivePilotRules($Plan) {
    # Deny by default in both directions. DHCP replies must be from the
    # site's DHCP server. Only a client request may start an SMB session
    # (enforced separately inside the guest by connection tracking).
    $weight = 0
    foreach ($direction in 'Inbound','Outbound') {
        @{Direction=$direction;Action='Deny';Weight=(++$weight)}
    }
    foreach ($direction in 'Inbound','Outbound') {
        @{Direction=$direction;Action='Allow';Weight=(++$weight);RemoteIPAddress=($Plan.DhcpServer + '/32')
            Protocol='UDP';LocalPort='68';RemotePort='67'}
        if ($direction -eq 'Outbound') {
            @{Direction=$direction;Action='Allow';Weight=(++$weight);RemoteIPAddress='255.255.255.255/32'
                Protocol='UDP';LocalPort='68';RemotePort='67'}
        }
        foreach ($ip in $Plan.Sources) {
            foreach ($port in '139','445') {
                @{Direction=$direction;Action='Allow';Weight=(++$weight);RemoteIPAddress=($ip + '/32')
                    Protocol='TCP';LocalPort=$port}
            }
        }
    }
}

function Set-DrivePilotRules($Nic, $Plan) {
    if (!$Plan.RestrictedPilot -or $Nic.Name -ne 'Canon intake' -or $Nic.SwitchName -ne $Plan.SwitchName -or
        @(Get-VMNetworkAdapterExtendedAcl -VMNetworkAdapter $Nic -ErrorAction Stop).Count) {
        throw 'Only a new, unconfigured pilot intake adapter can receive these access rules.'
    }
    $rules = @(Get-DrivePilotRules $Plan)
    foreach ($rule in $rules) {
        Add-VMNetworkAdapterExtendedAcl -VMNetworkAdapter $Nic @rule -ErrorAction Stop
    }
    $actual = @(Get-VMNetworkAdapterExtendedAcl -VMNetworkAdapter $Nic -ErrorAction Stop)
    if ($actual.Count -ne $rules.Count) { throw 'Pilot ACL count mismatch. VM startup blocked.' }
    foreach ($rule in $rules) {
        $items = @($actual | Where-Object Weight -EQ $rule.Weight)
        if ($items.Count -ne 1) { throw 'Missing or duplicate pilot ACL priority.' }
        foreach ($field in $rule.Keys) {
            $value = [string]$items[0].$field
            if ($field -eq 'RemoteIPAddress') { $value = $value -replace '^([0-9.]+)$','$1/32' }
            if ($field -eq 'Protocol') { $value = $value -replace '^6$','TCP' -replace '^17$','UDP' }
            if ($value -ne [string]$rule[$field]) { throw "Pilot ACL verification failed for $field at priority $($rule.Weight) ($value)." }
        }
    }
}

function Get-DriveCopierPlan($Seed, [string]$StaffSwitch, [switch]$CreatingSwitch,
        [string]$Receiver=$env:SD_CanonReceiver, [string]$Dedicated=$env:SD_CanonSwitch, [string]$Tag=$env:SD_CanonVlan) {
    if (([bool]$tag -eq [bool]$dedicated) -or ($tag -and ($tag -notmatch '^[1-9][0-9]{0,3}$' -or [int]$tag -lt 2 -or [int]$tag -gt 4094))) {
        throw 'Specify either a dedicated switch name or one isolated VLAN ID from 2 to 4094.'
    }
    if ($tag) { $dedicated = $StaffSwitch }
    $plan = [pscustomobject]@{SwitchName=$dedicated;Vlan=[int]$tag}
    # Only adapter identities and a private receiver address go in Setup.iso.
    $Seed.copier = [ordered]@{receiver=$Receiver
        mac='02' + [guid]::NewGuid().ToString('N').Substring(0,10)
        staffMac='02' + [guid]::NewGuid().ToString('N').Substring(0,10)}
    Assert-DriveCopierPlan $Seed $StaffSwitch $plan
    foreach ($command in 'Get-VMNetworkAdapter','Set-VMNetworkAdapter','Add-VMNetworkAdapter',
        'Set-VMNetworkAdapterVlan','Get-VMNetworkAdapterVlan') { Get-Command $command -ErrorAction Stop | Out-Null }
    if (!$tag -or !$CreatingSwitch) { Assert-DriveCopierSwitch $plan }
    return $plan
}

function Connect-DriveCopierNetwork($VM, [string]$StaffSwitch, $Link, $Plan) {
    $staff = @(Get-VMNetworkAdapter -VM $VM -ErrorAction Stop)
    if ($staff.Count -ne 1 -or $staff[0].SwitchName -ne $StaffSwitch) { throw 'Unexpected staff network adapter.' }
    Set-VMNetworkAdapter -VMNetworkAdapter $staff[0] -StaticMacAddress $Link.staffMac -ErrorAction Stop
    $nic = Add-VMNetworkAdapter -VM $VM -Name 'Canon intake' -SwitchName $Plan.SwitchName -StaticMacAddress $Link.mac -Passthru -ErrorAction Stop
    Set-VMNetworkAdapter -VMNetworkAdapter $nic -DhcpGuard On -RouterGuard On -MacAddressSpoofing Off -ErrorAction Stop
    if ($Plan.RestrictedPilot) { Set-DrivePilotRules $nic $Plan }
    if ($Plan.Vlan) {
        Set-VMNetworkAdapterVlan -VMNetworkAdapter $nic -Access -VlanId $Plan.Vlan -ErrorAction Stop
    } else {
        Set-VMNetworkAdapterVlan -VMNetworkAdapter $nic -Untagged -ErrorAction Stop
    }
    $all = @(Get-VMNetworkAdapter -VM $VM -ErrorAction Stop)
    $staff = @($all | Where-Object MacAddress -EQ $Link.staffMac)
    $copier = @($all | Where-Object MacAddress -EQ $Link.mac)
    if ($all.Count -ne 2 -or $staff.Count -ne 1 -or $copier.Count -ne 1 -or
        $staff[0].SwitchName -ne $StaffSwitch -or $copier[0].SwitchName -ne $Plan.SwitchName -or
        $staff[0].DynamicMacAddressEnabled -or $copier[0].DynamicMacAddressEnabled -or
        [string]$copier[0].DhcpGuard -ne 'On' -or [string]$copier[0].RouterGuard -ne 'On' -or
        [string]$copier[0].MacAddressSpoofing -ne 'Off') { throw 'Could not verify the two isolated network adapters.' }
    $mode = Get-VMNetworkAdapterVlan -VMNetworkAdapter $copier[0] -ErrorAction Stop
    if ((Get-VMNetworkAdapterVlan -VMNetworkAdapter $staff[0] -ErrorAction Stop).OperationMode -ne 'Untagged' -or
        (!$Plan.Vlan -and $mode.OperationMode -ne 'Untagged') -or
        ($Plan.Vlan -and ($mode.OperationMode -ne 'Access' -or $mode.AccessVlanId -ne $Plan.Vlan))) {
        throw 'The staff and copier VLAN settings could not be verified.'
    }
}

function Get-DriveApplianceServices($Seed, [switch]$Existing) {
    $sync = $null
    $backup = $null
    if ($env:SD_Remote) {
        $peer = Get-DriveHttpsOrigin $env:SD_Peer
        if ($env:SD_Remote -notmatch '^[1-9][0-9]{0,8}$' -or $env:SD_Remote -eq $Seed.store -or
            $peer -eq $Seed.publicOrigin -or $peer.Length -gt 512 -or
            [string]::IsNullOrWhiteSpace($env:SD_RemoteName) -or $env:SD_RemoteName.Length -gt 100 -or
            $env:SD_RemoteName -match '[\x00-\x1f\x7f]' -or $env:SD_Publish -cnotmatch '^[a-f0-9]{64}$' -or
            $env:SD_Token -cnotmatch '^[a-f0-9]{64}$' -or $env:SD_Token -eq $env:SD_Publish) {
            throw 'Use a different store and HTTPS address, and two distinct 64-character lowercase hexadecimal keys.'
        }
        foreach ($value in $env:SD_ClientId,$env:SD_ClientSecret) {
            if ([string]::IsNullOrWhiteSpace($value) -or $value.Length -gt 512 -or $value -match '[\x00-\x1f\x7f]') {
                throw 'Supply both remote Cloudflare Access credentials.'
            }
        }
        $sync = [ordered]@{store=$env:SD_Remote; name=$env:SD_RemoteName; origin=$peer; publish=$env:SD_Publish
            token=$env:SD_Token; clientId=$env:SD_ClientId; clientSecret=$env:SD_ClientSecret}
    }
    if ($env:SD_OneDrive -eq 'yes') {
        foreach ($value in $env:SD_Tenant,$env:SD_AppId,$env:SD_DriveId,$env:SD_FolderId) {
            if ($value -notmatch '^[A-Za-z0-9_!.-]{1,512}$' -or $value -in '.','..') {
                throw 'Supply the company OneDrive tenant, application, drive and dedicated backup folder IDs.'
            }
        }
        if ([string]::IsNullOrWhiteSpace($env:SD_AppSecret) -or $env:SD_AppSecret.Length -gt 512 -or
            $env:SD_AppSecret -match '[\x00-\x1f\x7f]') { throw 'Supply the Microsoft application secret value.' }
        $backup = [ordered]@{tenantId=$env:SD_Tenant; clientId=$env:SD_AppId; driveId=$env:SD_DriveId
            folderId=$env:SD_FolderId; clientSecret=$env:SD_AppSecret}
    }
    if (!$Existing) {
        if (!$sync -and !$backup) { return }
        $Seed.servicesId = [guid]::NewGuid().ToString('N')
    }
    return [ordered]@{version=1; server=$Seed.server; store=$Seed.store; servicesId=$Seed.servicesId; sync=$sync; oneDrive=$backup}
}

function New-DriveSetupMedia($Seed, [string]$Path, [switch]$Private) {
    if (!(Test-Path -LiteralPath $Path -IsValid) -or (Test-Path -LiteralPath $Path)) { throw 'Select a new local setup ISO path.' }
    if (!('DriveImageStream' -as [type])) {
        Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
public static class DriveImageStream {
    public static void Save(object image, string path, long length) {
        IStream stream = (IStream)image;
        byte[] block = new byte[65536];
        IntPtr size = Marshal.AllocCoTaskMem(4);
        bool created = false;
        try {
            using (var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None)) {
                created = true;
                while (length > 0) {
                    int count = (int)Math.Min(block.Length, length);
                    stream.Read(block, count, size);
                    int read = Marshal.ReadInt32(size);
                    if (read <= 0 || read > count) throw new IOException("Incomplete setup DVD.");
                    output.Write(block, 0, read);
                    length -= read;
                }
                output.Flush(true);
            }
        } catch {
            // A failed write may already contain private integration settings.
            // Never delete another writer's file after a CreateNew collision.
            if (created) File.Delete(path);
            throw;
        } finally { Marshal.FreeCoTaskMem(size); }
    }
}
'@
    }
    # Private staging inherits the protected VM folder ACL, never the user's TEMP.
    $base = if ($Private) { [IO.Path]::GetDirectoryName($Path) } else { [IO.Path]::GetTempPath() }
    $stage = Join-Path $base ('DriveSeed-' + [guid]::NewGuid())
    $null = [IO.Directory]::CreateDirectory($stage)
    $file = Join-Path $stage 'DRIVE.JSN'
    try {
        if ($Private) { $file = Join-Path $stage 'OPTIONS.JSN' }
        [IO.File]::WriteAllText($file, ($Seed | ConvertTo-Json -Depth 5 -Compress), [Text.UTF8Encoding]::new($false))
        if ((Get-Item -LiteralPath $file).Length -gt 8192) { throw 'Setup metadata exceeds 8 KiB.' }
        $image = New-Object -ComObject IMAPI2FS.MsftFileSystemImage
        $image.FileSystemsToCreate = 1
        $image.VolumeName = if ($Private) { 'SDAUTH' } else { 'SDSETUP' }
        $image.Root.AddTree($stage, $false)
        $result = $image.CreateResultImage()
        [DriveImageStream]::Save($result.ImageStream, $Path, ([long]$result.TotalBlocks * $result.BlockSize))
    } finally {
        if ($result) { [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($result) }
        if ($image) { [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($image) }
        [IO.File]::Delete($file)
        [IO.Directory]::Delete($stage)
    }
}

function Test-DriveApplianceImages([string]$Path, [string]$Manifest) {
    $expected = Get-Content -LiteralPath $Manifest -Raw | ConvertFrom-Json
    foreach ($name in 'SmartDrive-OS.vhdx','SmartDrive-Data.vhdx') {
        $disk = Join-Path $Path $name
        $entry = $expected.$name
        if (!$entry -or $entry.sha256 -notmatch '^[a-f0-9]{64}$' -or
            (Get-Item -LiteralPath $disk).Length -ne $entry.bytes -or
            (Get-FileHash -LiteralPath $disk -Algorithm SHA256).Hash -ne $entry.sha256) {
            throw "SmartDrive OS image verification failed for $name."
        }
    }
}

function Protect-DriveApplianceFolder([string]$Folder) {
    & "$env:SystemRoot\System32\icacls.exe" $Folder /inheritance:r /grant:r '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' | Out-Null
    if ($LASTEXITCODE) { throw 'Could not protect the VM folder.' }
}

function Start-DriveApplianceWithServices($VM, [string]$Folder, $Services, $EmptyDrive=$null) {
    $drive = $null
    $written = $false
    $privateDvd = Join-Path $Folder 'Services.iso'
    if ($Services -and (Test-Path -LiteralPath $privateDvd)) {
        throw 'Review the existing private services DVD before provisioning.'
    }
    try {
        if ($Services) {
            New-DriveSetupMedia $Services $privateDvd -Private
            $written = $true
            if ($EmptyDrive) {
                $drive = Set-VMDvdDrive -VMDvdDrive $EmptyDrive -Path $privateDvd -Passthru -ErrorAction Stop
            } else {
                $drive = Add-VMDvdDrive -VM $VM -Path $privateDvd -Passthru -ErrorAction Stop
            }
            if (!$drive) { throw 'The private services DVD was not attached.' }
        }
        Start-VM -VM $VM
        Wait-VM -VM $VM -For Heartbeat -Timeout 300 -ErrorAction Stop
        if ([string](Get-VM -Id $VM.Id).Heartbeat -notin 'OkApplicationsHealthy','OkApplicationsUnknown') {
            throw 'SmartDrive OS did not confirm startup. Check the VM console and DHCP.'
        }
    } finally {
        try {
            if ($drive) { Set-VMDvdDrive -VMDvdDrive $drive -Path $null -ErrorAction Stop }
            if ($written) { [IO.File]::Delete($privateDvd) }
        } catch {
            throw "Private media cleanup failed. Eject the services DVD and remove $privateDvd before reusing or copying the VM."
        }
    }
}

function Initialize-DriveAppliance([string]$Name, [string]$Folder, [string]$SwitchName,
        [long]$Bytes, [string]$Media, [string]$Manifest, $Seed, $Services=$null, $CopierPlan=$null) {
    Assert-DriveCopierPlan $Seed $SwitchName $CopierPlan
    if ($CopierPlan) { Assert-DriveCopierSwitch $CopierPlan }
    $system = Join-Path $Folder 'SmartDrive-OS.vhdx'
    $data = Join-Path $Folder 'SmartDrive-Data.vhdx'
    $dvd = Join-Path $Folder 'Setup.iso'
    $vm = $null
    try {
        # New-Item without -Force rejects an existing folder, including a concurrent install.
        $null = New-Item -ItemType Directory -Path $Folder -ErrorAction Stop
        Protect-DriveApplianceFolder $Folder
        foreach ($file in $system,$data) {
            [IO.File]::Copy((Join-Path $Media ([IO.Path]::GetFileName($file))),$file,$false)
        }
        Test-DriveApplianceImages $Folder $Manifest
        foreach ($tool in 'Export-DriveOriginCertificate.ps1','SmartDrive-OS.ps1','Set-DriveOSServices.ps1') {
            [IO.File]::Copy((Join-Path $PSScriptRoot $tool),(Join-Path $Folder $tool),$false)
        }
        [IO.File]::WriteAllText((Join-Path $Folder 'Setup.json'),($Seed | ConvertTo-Json -Compress),[Text.UTF8Encoding]::new($false))
        New-DriveSetupMedia $Seed $dvd
        foreach ($file in $system,$data) { Set-VHD -Path $file -ResetDiskIdentifier -Force }
        Resize-VHD -Path $data -SizeBytes $Bytes
        foreach ($file in $system,$data) {
            $disk = Get-VHD -Path $file
            if ($disk.Attached -or $disk.ParentPath -or $disk.VhdType -ne 'Dynamic' -or
                ($file -eq $data -and $disk.Size -ne $Bytes) -or !(Test-VHD -Path $file)) {
                throw 'The standalone SmartDrive OS disks could not be verified.'
            }
        }
        $vm = New-VM -Name $Name -Generation 2 -MemoryStartupBytes 2GB -Path $Folder -VHDPath $system -SwitchName $SwitchName
        Set-VM -VM $vm -AutomaticStartAction Nothing -AutomaticStopAction ShutDown -AutomaticCheckpointsEnabled $false
        if ($CopierPlan) { Connect-DriveCopierNetwork $vm $SwitchName $Seed.copier $CopierPlan }
        Set-VMProcessor -VM $vm -Count 2
        $boot = Get-VMHardDiskDrive -VM $vm
        Set-VMFirmware -VM $vm -EnableSecureBoot On -SecureBootTemplate MicrosoftUEFICertificateAuthority -FirstBootDevice $boot
        Set-VMKeyProtector -VM $vm -NewLocalKeyProtector
        Enable-VMTPM -VM $vm
        $firmware = Get-VMFirmware -VM $vm
        if (!(Get-VMSecurity -VM $vm).TpmEnabled -or [string]$firmware.SecureBoot -ne 'On' -or
            $firmware.SecureBootTemplate -ne 'MicrosoftUEFICertificateAuthority') {
            throw 'Secure Boot or virtual TPM verification failed.'
        }
        Add-VMHardDiskDrive -VM $vm -Path $data
        Add-VMDvdDrive -VM $vm -Path $dvd
        Start-DriveApplianceWithServices $vm $Folder $Services
        Set-VM -VM $vm -AutomaticStartAction Start
    } catch {
        if ($vm) { Set-VM -VM $vm -AutomaticStartAction Nothing -ErrorAction SilentlyContinue }
        throw "SmartDrive OS setup failed. Inspect the retained VM console and folder before retrying. $($_.Exception.Message)"
    }
}
