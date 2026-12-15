#Requires -Version 5.1
#Requires -RunAsAdministrator
[CmdletBinding(DefaultParameterSetName = 'Install')]
param(
    [Parameter(Mandatory, ParameterSetName = 'Install')][string]$DeviceAddress,
    [Parameter(Mandatory, ParameterSetName = 'Install')][string]$MaintenanceAddress,
    [Parameter(Mandatory, ParameterSetName = 'Install')][ValidatePattern('^[a-zA-Z][a-zA-Z0-9._-]{0,19}$')][string]$SupportUser,
    [Parameter(Mandatory, ParameterSetName = 'Install')][string]$OperatorPublicKeyFile,
    [Parameter(ParameterSetName = 'Install')][switch]$Reconfigure,
    [Parameter(Mandatory, ParameterSetName = 'Disable')][switch]$Disable
)

$ErrorActionPreference = 'Stop'
$port = 22222
$rule = 'SmartStock-LAN-Support-SSH'
$openSsh = Join-Path $env:SystemRoot 'System32\OpenSSH'
$sshDirectory = Join-Path $env:ProgramData 'ssh'
$config = Join-Path $sshDirectory 'sshd_config'
$marker = '# Managed by SmartStock LAN Support v1'
$keysDirectory = Join-Path $env:ProgramFiles 'SmartStock LAN Support'
$keys = Join-Path $keysDirectory 'authorized_keys'

function Get-PrivateIPv4([string]$Address) {
    $parsed = [Net.IPAddress]::None
    if (-not [Net.IPAddress]::TryParse($Address, [ref]$parsed) -or
        $parsed.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork -or
        $parsed.ToString() -cne $Address) {
        throw "Expected an IPv4 address in dotted decimal: $Address"
    }
    $octets = $parsed.GetAddressBytes()
    if ($octets[0] -ne 10 -and
        -not ($octets[0] -eq 172 -and $octets[1] -ge 16 -and $octets[1] -le 31) -and
        -not ($octets[0] -eq 192 -and $octets[1] -eq 168)) {
        throw "Expected a private store LAN address: $Address"
    }
    $octets
}

function Assert-OrdinaryPaths {
    $hostKey = Join-Path $sshDirectory 'ssh_host_ed25519_key'
    foreach ($path in @($sshDirectory, $config, $keysDirectory, $keys, $hostKey, "$hostKey.pub")) {
        $item = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
        if ($item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Refusing to modify a redirected path: $path"
        }
    }
}

function Assert-AdministratorWriteAccess([string]$Path) {
    $trusted = @('S-1-5-18', 'S-1-5-32-544', 'S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464')
    $trusted += ([Security.Principal.WindowsIdentity]::GetCurrent()).User.Value
    $acl = Get-Acl -LiteralPath $Path
    if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -notin $trusted) {
        throw "Expected Windows administrators to own $Path"
    }
    $writeRights = [Security.AccessControl.FileSystemRights]'Write, Delete, DeleteSubdirectoriesAndFiles, ChangePermissions, TakeOwnership'
    foreach ($entry in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        if ($entry.AccessControlType -eq 'Allow' -and $entry.IdentityReference.Value -notin $trusted -and
            -not ($entry.PropagationFlags -band [Security.AccessControl.PropagationFlags]::InheritOnly) -and
            (($entry.FileSystemRights -band $writeRights) -or ([int]$entry.FileSystemRights -band 0x50000000))) {
            throw "Only Windows administrators may modify $Path"
        }
    }
}

function Disable-Support {
    Set-Service -Name sshd -StartupType Disabled
    try {
        Stop-Service -Name sshd
    } finally {
        Get-NetFirewallRule -Name $rule -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    }
}

Assert-OrdinaryPaths
$hasConfig = Test-Path -LiteralPath $config
$managed = $hasConfig -and (Get-Content -LiteralPath $config -TotalCount 1) -ceq $marker
if ($hasConfig -and -not $managed) {
    throw 'This device already has a separate OpenSSH configuration. Review it before migrating to SmartStock LAN Support.'
}
if ($Disable) {
    if (-not $managed) { throw 'No SmartStock LAN Support installation was found.' }
    Assert-AdministratorWriteAccess $sshDirectory
    Assert-AdministratorWriteAccess $config
    Disable-Support
    Write-Output 'SmartStock LAN Support is disabled.'
    return
}

$device = Get-PrivateIPv4 $DeviceAddress
$operator = Get-PrivateIPv4 $MaintenanceAddress
if ($DeviceAddress -eq $MaintenanceAddress) {
    throw 'Choose the address of a separate maintenance computer.'
}
$interface = Get-NetIPAddress -AddressFamily IPv4 -IPAddress $DeviceAddress -AddressState Preferred
$profile = Get-NetConnectionProfile -InterfaceIndex $interface.InterfaceIndex
if ($profile.NetworkCategory -notin 'Private', 'DomainAuthenticated') {
    throw 'Choose an active interface on the trusted store network.'
}
$firewallProfile = @{Private = 'Private'; DomainAuthenticated = 'Domain'}[[string]$profile.NetworkCategory]
if ((Get-NetFirewallProfile -Name $firewallProfile -PolicyStore ActiveStore).Enabled -ne 'True') {
    throw 'Windows Firewall must be enabled for the store LAN interface.'
}
for ($index = 0; $index -lt $interface.PrefixLength; $index++) {
    $octet = [int][Math]::Floor($index / 8)
    $mask = 128 -shr ($index % 8)
    if (($device[$octet] -band $mask) -ne ($operator[$octet] -band $mask)) {
        throw 'The maintenance computer must be on the same IPv4 subnet as this device.'
    }
}

$account = Get-LocalUser -Name $SupportUser
$administrators = Get-LocalGroup -SID 'S-1-5-32-544'
if (-not $account.Enabled -or
    (Get-LocalGroupMember -Group $administrators.Name | Where-Object SID -eq $account.SID)) {
    throw 'Choose an enabled local support account outside the Administrators group.'
}
if ($administrators.Name -match '["\r\n*?!,]') {
    throw 'The local Administrators group name cannot be represented in the SSH configuration.'
}
$publicKey = (Get-Content -LiteralPath $OperatorPublicKeyFile -Raw).Trim()
if ($publicKey -cnotmatch '^ssh-ed25519 ([A-Za-z0-9+/]{68})(?:[ \t][^\r\n]*)?$') {
    throw 'Supply a single OpenSSH Ed25519 public key file.'
}
$publicKey = 'ssh-ed25519 ' + $Matches[1]

$capability = Get-WindowsCapability -Online -Name 'OpenSSH.Server~~~~0.0.1.0'
if ($capability.State -ne 'Installed') {
    $install = Add-WindowsCapability -Online -Name $capability.Name
    if ($install.RestartNeeded) { throw 'Restart Windows and rerun setup to finish installing OpenSSH.' }
}
$sshd = Join-Path $openSsh 'sshd.exe'
$keygen = Join-Path $openSsh 'ssh-keygen.exe'
& $keygen -l -f (Resolve-Path -LiteralPath $OperatorPublicKeyFile).Path | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'The approved public key is invalid.' }
$service = Get-CimInstance Win32_Service -Filter "Name = 'sshd'"
if (-not $service -or $service.PathName.Trim('"') -ine $sshd -or $service.StartName -ine 'LocalSystem') {
    throw 'Expected the Windows OpenSSH service with its default executable and service account.'
}
Assert-OrdinaryPaths
if (-not $managed -and ($service.State -ne 'Stopped' -or (Test-Path -LiteralPath $config))) {
    throw 'Review the existing OpenSSH service and configuration before migrating this device.'
}

$keyPath = $keys.Replace('\', '/')
$hostKeyPath = (Join-Path $sshDirectory 'ssh_host_ed25519_key').Replace('\', '/')
$settings = @"
$marker
AddressFamily inet
Port $port
ListenAddress $DeviceAddress
HostKey "$hostKeyPath"
PubkeyAuthentication yes
PasswordAuthentication no
AuthenticationMethods publickey
AllowUsers $($account.Name.ToLowerInvariant())@$MaintenanceAddress
DenyGroups "$($administrators.Name.ToLowerInvariant())"
AuthorizedKeysFile "$keyPath"
DisableForwarding yes
PermitUserEnvironment no
LogLevel VERBOSE
"@
if ($managed -and (Get-Content -LiteralPath $config -Raw).TrimEnd() -cne $settings.TrimEnd()) {
    if (-not $Reconfigure) { throw 'The requested settings differ from the installed configuration.' }
    Assert-AdministratorWriteAccess $config
    Disable-Support
}

$createSshDirectory = -not (Test-Path -LiteralPath $sshDirectory)
foreach ($path in @($sshDirectory, $keysDirectory, $config, $keys)) {
    if (Test-Path -LiteralPath $path) { Assert-AdministratorWriteAccess $path }
}
New-Item -ItemType Directory -Path $sshDirectory, $keysDirectory -Force | Out-Null
if ($createSshDirectory) {
    & icacls.exe $sshDirectory /inheritance:r /grant:r '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not protect the OpenSSH host key directory.' }
}
Assert-AdministratorWriteAccess $sshDirectory
Assert-AdministratorWriteAccess $keysDirectory
$hostKeyFile = Join-Path $sshDirectory 'ssh_host_ed25519_key'
if (-not (Test-Path -LiteralPath $hostKeyFile)) {
    if (Test-Path -LiteralPath "$hostKeyFile.pub") { throw 'The OpenSSH host key pair is incomplete.' }
    $generator = Start-Process -FilePath $keygen -ArgumentList "-q -t ed25519 -N `"`" -f `"$hostKeyFile`"" -Wait -PassThru -WindowStyle Hidden
    if ($generator.ExitCode -ne 0) { throw 'Could not generate the device host key.' }
}
Assert-AdministratorWriteAccess $hostKeyFile
Assert-AdministratorWriteAccess "$hostKeyFile.pub"
$installedHostKey = (& $keygen -y -f $hostKeyFile) -split ' '
if ($LASTEXITCODE -ne 0 -or $installedHostKey.Count -lt 2) { throw 'Could not read the device host identity.' }
$hostPublicKey = $installedHostKey[0..1] -join ' '

try {
    if (-not $managed -or $Reconfigure) {
        [IO.File]::WriteAllText($config, $settings + [Environment]::NewLine)
        & icacls.exe $config /inheritance:r /grant:r '*S-1-5-18:F' '*S-1-5-32-544:F' | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not protect the OpenSSH configuration.' }
    }
    Set-Content -LiteralPath $keys -Value $publicKey -Encoding ASCII
    & icacls.exe $keys /reset | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not reset approved key permissions.' }
    & icacls.exe $keys /inheritance:r /grant:r '*S-1-5-18:F' '*S-1-5-32-544:F' ('*' + $account.SID.Value + ':R') | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not protect the approved key.' }
    & $keygen -l -f $keys | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'The approved public key is invalid.' }
    & $sshd -t -f $config
    if ($LASTEXITCODE -ne 0) { throw 'OpenSSH rejected the LAN support configuration.' }

    Get-NetFirewallRule -Name $rule -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    $firewall = @{
        Name = $rule; DisplayName = 'SmartStock LAN Support SSH'; Direction = 'Inbound'; Action = 'Allow'
        Protocol = 'TCP'; LocalPort = $port; LocalAddress = $DeviceAddress; RemoteAddress = $MaintenanceAddress
        Profile = @('Private', 'Domain'); InterfaceAlias = $interface.InterfaceAlias; Program = $sshd
    }
    New-NetFirewallRule @firewall | Out-Null
    Get-NetFirewallRule -Name $rule -PolicyStore ActiveStore | Out-Null
    if ($Reconfigure) {
        Set-Service -Name sshd -StartupType Manual
    } else {
        & sc.exe config sshd start= delayed-auto | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not configure OpenSSH to start after Windows boots.' }
        & sc.exe failure sshd reset= 86400 actions= restart/5000/restart/15000/restart/60000 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not configure OpenSSH to retry after a service failure.' }
    }
    Start-Service -Name sshd
    if (-not (Get-NetTCPConnection -LocalAddress $DeviceAddress -LocalPort $port -State Listen -ErrorAction SilentlyContinue)) {
        throw 'OpenSSH did not start listening on the configured store LAN address.'
    }
} catch {
    Disable-Support
    throw
}

Write-Output ('SmartStock LAN Support is listening on {0}:{1} for {2} from {3}.' -f $DeviceAddress, $port, $account.Name, $MaintenanceAddress)
Write-Output 'Transfer this device host public key to the maintenance computer through a trusted channel.'
Write-Output $hostPublicKey
