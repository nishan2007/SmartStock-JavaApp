# Read-only checks for a new SmartDrive OS installation. Run on the Hyper-V host.
[CmdletBinding()]
param(
    [string]$VMName='DeckersDrive',
    [string]$ParentFolder='D:\SmartDrive',
    [ValidateRange(8,64000)][int]$DataGB=300,
    [string]$StaffSwitch,
    [string]$StaffNetwork,
    [string]$Connector,
    [string]$CopierReceiver,
    [string]$CopierSwitch,
    [string]$CopierVlan
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\SmartDrive-OS.ps1"
. "$PSScriptRoot\Host-Switches.ps1"

function Write-DriveHostCheck([string]$Check, [string]$State, [string]$Detail) {
    [pscustomobject]@{Check=$Check;State=$State;Detail=$Detail}
}
$principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
if ($principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-DriveHostCheck 'Administrator' 'Pass' 'Elevated session.'
} else {
    Write-DriveHostCheck 'Administrator' 'Blocked' 'Run setup and repeat this check as an administrator.'
}
try {
    if ((Get-Service -Name vmms).Status -ne 'Running') { throw 'Start the Hyper-V management service.' }
    foreach ($cmd in 'New-VM','Get-VM','Test-VHD','Resize-VHD','Set-VHD','Set-VMFirmware','Set-VMKeyProtector',
        'Enable-VMTPM','Get-VMSecurity','Wait-VM') { Get-Command $cmd -ErrorAction Stop | Out-Null }
    Write-DriveHostCheck 'Hyper-V' 'Pass' 'Management service and deployment commands available.'
} catch { Write-DriveHostCheck 'Hyper-V' 'Blocked' $_.Exception.Message }
try {
    $os = Get-CimInstance -ClassName Win32_OperatingSystem
    $available = [long]$os.FreePhysicalMemory * 1KB
    if ($available -lt 2GB) { throw 'Less than 2 GiB of free physical memory for the guest.' }
    Write-DriveHostCheck 'Memory' 'Pass' ('{0:N1} GiB free now. Allow 2 GiB plus host headroom.' -f ($available / 1GB))
} catch { Write-DriveHostCheck 'Memory' 'Check' $_.Exception.Message }

try {
    if ($ParentFolder -notmatch '^[A-Za-z]:\\' -or $ParentFolder -match '[*?\[\]]' -or
        $ParentFolder.Substring(2).Contains(':') -or [IO.Path]::GetFullPath($ParentFolder) -ne $ParentFolder) {
        throw 'Choose an absolute local parent folder without wildcards or relative segments.'
    }
    $volume = Get-Volume -DriveLetter $ParentFolder[0]
    $required = ($DataGB * 1000000000L) + 5GB
    if ($volume.FileSystem -notin 'NTFS','ReFS' -or $volume.SizeRemaining -lt $required) {
        throw "Allow $DataGB decimal GB plus 5 GiB on a local NTFS or ReFS volume."
    }
    Write-DriveHostCheck 'Storage' 'Pass' ('{0} has {1:N1} GiB free. Setup needs {2:N1} GiB.' -f
        $volume.DriveLetter,($volume.SizeRemaining / 1GB),($required / 1GB))
    if ($VMName -notmatch '^[A-Za-z][A-Za-z0-9-]{0,14}$' -or $VMName.EndsWith('-') -or
        $VMName -match '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$') { throw 'Choose a valid new VM hostname up to 15 characters.' }
    $folder = Join-Path $ParentFolder $VMName
    if (Test-Path -LiteralPath $folder) { throw "$folder already exists. Choose a different VM name or parent folder." }
    Write-DriveHostCheck 'New folder' 'Pass' "$folder is unused."
} catch { Write-DriveHostCheck 'VM storage' 'Blocked' $_.Exception.Message }
try {
    if (Get-VM -ErrorAction Stop | Where-Object Name -EQ $VMName) { throw "$VMName is already registered in Hyper-V." }
    Write-DriveHostCheck 'New VM' 'Pass' "No VM named $VMName. Verify LAN hostname and DNS availability separately."
} catch { Write-DriveHostCheck 'New VM' 'Blocked' $_.Exception.Message }
try {
    $availableSwitches = @(Get-SmartDriveSwitch)
    if ($StaffSwitch -and $StaffSwitch -notin $availableSwitches) { throw 'Selected staff switch unavailable.' }
    if (!$availableSwitches.Count) {
        if (!(Get-SmartDriveFreeAdapter)) { throw 'No active external staff switch or free wired adapter.' }
        Write-DriveHostCheck 'Staff LAN' 'Check' 'A wired adapter is available. Create a switch only during a maintenance window.'
    } else {
        Write-DriveHostCheck 'Staff LAN' 'Pass' ('Active external switches with host access include ' + ($availableSwitches -join ', '))
    }
} catch { Write-DriveHostCheck 'Staff LAN' 'Blocked' $_.Exception.Message }

if ($CopierReceiver -or $CopierSwitch -or $CopierVlan) {
    try {
        if (!$StaffSwitch -or !$StaffNetwork -or !$Connector -or !$CopierReceiver) {
            throw 'Provide StaffSwitch, StaffNetwork, Connector, CopierReceiver and exactly one of CopierSwitch or CopierVlan.'
        }
        $seed = [ordered]@{network=$StaffNetwork; connector=$Connector}
        $null = Get-DriveCopierPlan $seed $StaffSwitch -Receiver $CopierReceiver -Dedicated $CopierSwitch -Tag $CopierVlan
        Write-DriveHostCheck 'Canon adapter' 'Pass' 'Selected switch, receiver and subnet passed local checks.'
        Write-DriveHostCheck 'Physical network' 'Check' 'Verify physical isolation, no routing, reserved IPs and copier NTLMv2 support before use.'
    } catch { Write-DriveHostCheck 'Canon adapter' 'Blocked' $_.Exception.Message }
} else {
    Write-DriveHostCheck 'Canon adapter' 'Off' 'No copier network supplied. Only encrypted SMB3 will be available.'
}
Write-DriveHostCheck 'Store services' 'Check' 'Verify DHCP, DNS, connector, employee access, ClamAV, peer and OneDrive on the test VM.'
