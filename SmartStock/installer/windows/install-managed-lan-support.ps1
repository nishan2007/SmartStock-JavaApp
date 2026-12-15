#Requires -Version 5.1
#Requires -RunAsAdministrator
[CmdletBinding(DefaultParameterSetName='Install')]
param(
    [Parameter(ParameterSetName='Install')][string]$TrustFile,
    [Parameter(Mandatory,ParameterSetName='Reconcile')][switch]$Reconcile,
    [Parameter(Mandatory,ParameterSetName='Remove')][switch]$Remove
)

$ErrorActionPreference = 'Stop'
$task = 'SmartStockManagedLanSupport'
$root = Join-Path $env:ProgramData 'SmartStockLanSupport'
$private = Join-Path $root 'private'
$settingsPath = Join-Path $private 'enrollment.json'
$currentPath = Join-Path $private 'active-policy.json'
$ownsListener = Join-Path $private 'managed-listener'
$setup = Join-Path $private 'install-lan-support.ps1'
$serviceScript = Join-Path $private 'install-managed-lan-support.ps1'
$accountName = 'smartstocksupport'
$sshConfig = Join-Path $env:ProgramData 'ssh\sshd_config'
$trusted = @('S-1-5-18','S-1-5-32-544')

function Open-ProtectedFolder([string]$Path, [bool]$PublicRead) {
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction SilentlyContinue
    if (-not $item) {
        $acl = New-Object Security.AccessControl.DirectorySecurity
        $acl.SetOwner([Security.Principal.SecurityIdentifier]'S-1-5-32-544')
        $acl.SetAccessRuleProtection($true,$false)
        foreach ($sid in $trusted) {
            $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
                [Security.Principal.SecurityIdentifier]$sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
        }
        if ($PublicRead) {
            $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
                [Security.Principal.SecurityIdentifier]'S-1-5-32-545','ReadAndExecute','ContainerInherit,ObjectInherit','None','Allow'))
        }
        [IO.Directory]::CreateDirectory($Path,$acl) | Out-Null
        $item = Get-Item -LiteralPath $Path -Force
    }
    if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'The Windows LAN support directory is unsafe.'
    }
    $acl = Get-Acl -LiteralPath $Path
    if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -notin $trusted -or -not $acl.AreAccessRulesProtected) {
        throw 'The Windows LAN support directory is unsafe.'
    }
    foreach ($rule in $acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier])) {
        if ($rule.AccessControlType -ne 'Allow' -or $rule.IdentityReference.Value -in $trusted) { continue }
        if (-not $PublicRead -or $rule.IdentityReference.Value -ne 'S-1-5-32-545' -or
            ($rule.FileSystemRights -band (-bnot [Security.AccessControl.FileSystemRights]'ReadAndExecute,Synchronize'))) {
            throw 'The Windows LAN support directory has unexpected permissions.'
        }
    }
    foreach ($child in Get-ChildItem -LiteralPath $Path -Force) {
        if ($child.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Windows LAN support contains a redirected path.' }
    }
}

function New-RandomHex {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    [BitConverter]::ToString($bytes).Replace('-','').ToLowerInvariant()
}

function Write-ProtectedJson([string]$Path, $Value) {
    $temporary = Join-Path $private ([guid]::NewGuid().ToString() + '.tmp')
    $backup = $temporary + '.previous'
    try {
        [IO.File]::WriteAllText($temporary,(ConvertTo-Json -InputObject $Value -Compress))
        if (Test-Path -LiteralPath $Path) {
            [IO.File]::Replace($temporary,$Path,$backup)
        } else {
            [IO.File]::Move($temporary,$Path)
        }
    } finally {
        foreach ($file in @($temporary,$backup)) {
            if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file -Force }
        }
    }
}

function Read-Trust($Trust) {
    $address = [Net.IPAddress]::None
    if (-not [Net.IPAddress]::TryParse([string]$Trust.address,[ref]$address) -or
        $address.ToString() -cne $Trust.address -or $address.AddressFamily -ne 'InterNetwork') {
        throw 'The enrollment file needs the store server private IPv4 address.'
    }
    $bytes = $address.GetAddressBytes()
    if ($bytes[0] -ne 10 -and -not ($bytes[0] -eq 192 -and $bytes[1] -eq 168) -and
        -not ($bytes[0] -eq 172 -and $bytes[1] -ge 16 -and $bytes[1] -le 31)) {
        throw 'Windows LAN support only accepts a private store server address.'
    }
    if ($Trust.port -notmatch '^[0-9]{1,5}$' -or [int]$Trust.port -lt 1 -or [int]$Trust.port -gt 65535 -or
        $Trust.fingerprint -notmatch '^[0-9a-fA-F]{64}$') {
        throw 'The enrollment file needs a valid HTTPS port and store certificate fingerprint.'
    }
}

function Stop-ManagedListener {
    if (-not (Test-Path -LiteralPath $ownsListener)) { return }
    if ((Test-Path -LiteralPath $sshConfig) -and
        (Get-Content -LiteralPath $sshConfig -TotalCount 1) -ceq '# Managed by SmartStock LAN Support v1') {
        $service = Get-Service -Name sshd -ErrorAction SilentlyContinue
        if ($service -and ($service.Status -ne 'Stopped' -or $service.StartType -ne 'Disabled')) { & $setup -Disable | Out-Null }
    }
    $account = Get-LocalUser -Name $accountName -ErrorAction SilentlyContinue
    if ($account -and $account.Enabled) {
        Disable-LocalUser -InputObject $account
        foreach ($process in Get-CimInstance Win32_Process) {
            $owner = Invoke-CimMethod -InputObject $process -MethodName GetOwnerSid -ErrorAction SilentlyContinue
            if ($owner.Sid -eq $account.SID.Value) { Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue }
        }
    }
    if (Test-Path -LiteralPath $currentPath) { Remove-Item -LiteralPath $currentPath -Force }
}

if ($TrustFile -eq 'none') { $TrustFile = $null }
if ($TrustFile -and -not (Test-Path -LiteralPath $TrustFile -PathType Leaf)) { throw 'The specified store enrollment file was not found.' }
$existingRoot = Get-Item -LiteralPath $root -Force -ErrorAction SilentlyContinue
if (-not $existingRoot -and -not $TrustFile -and -not $Reconcile) { return }
Open-ProtectedFolder $root $true
Open-ProtectedFolder $private $false
if (-not $Reconcile -and -not $TrustFile -and -not (Test-Path -LiteralPath $settingsPath)) { return }

if ($Remove) {
    Stop-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $task -Confirm:$false -ErrorAction SilentlyContinue
    Stop-ManagedListener
    return
}

if (-not $Reconcile) {
    if ($TrustFile -and (Test-Path -LiteralPath $TrustFile -PathType Leaf)) {
        if ((Get-Item -LiteralPath $TrustFile).Length -gt 4096) { throw 'Invalid store enrollment file.' }
        $trust = Get-Content -LiteralPath $TrustFile -Raw -Encoding UTF8 | ConvertFrom-Json
        Read-Trust $trust
        if (Test-Path -LiteralPath $settingsPath) {
            $previous = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json
            if ($previous.fingerprint -ine $trust.fingerprint) {
                throw 'This PC is enrolled with a different store authority.'
            }
            $token = $previous.token
        } else {
            $token = New-RandomHex
        }
        Write-ProtectedJson $settingsPath @{
            address=$trust.address; port=[int]$trust.port; fingerprint=$trust.fingerprint.ToLowerInvariant(); token=$token
        }
    }
    $settings = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json
    Read-Trust $settings
    if ($settings.token -cnotmatch '^[0-9a-f]{64}$') { throw 'Invalid Windows enrollment credential.' }
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $machine = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::ASCII.GetBytes($settings.token))).Replace('-','').ToLowerInvariant()
    } finally { $sha.Dispose() }
    Set-Content -LiteralPath (Join-Path $root 'machine-id.txt') -Value $machine -Encoding ASCII
    Stop-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue
    Copy-Item -LiteralPath $PSCommandPath -Destination $serviceScript -Force
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'install-lan-support.ps1') -Destination $setup -Force
    $action = New-ScheduledTaskAction -Execute (Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe') -Argument ('-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $serviceScript + '" -Reconcile') -WorkingDirectory $private
    $triggers = @((New-ScheduledTaskTrigger -AtStartup),
        (New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 1)))
    $principal = New-ScheduledTaskPrincipal -UserId SYSTEM -LogonType ServiceAccount -RunLevel Highest
    $options = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 2) -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
    Register-ScheduledTask -TaskName $task -Action $action -Trigger $triggers -Principal $principal -Settings $options -Force | Out-Null
    Start-ScheduledTask -TaskName $task
    return
}

# Pin only this HTTPS request. Transport cannot use a proxy or follow redirects.
try {
    Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;

public static class SmartStockLanSupportRequest {
    public static string Fetch(string address, string fingerprint, string token, string json) {
        var request = (HttpWebRequest)WebRequest.Create(address);
        request.Proxy = null;
        request.AllowAutoRedirect = false;
        request.Timeout = 7000;
        request.ReadWriteTimeout = 7000;
        request.Method = "POST";
        request.ContentType = "application/json";
        request.Headers.Add("X-SmartStock-Device", token);
        request.ServerCertificateValidationCallback = (sender, certificate, chain, errors) => {
            if (certificate == null) return false;
            using (var cert = new X509Certificate2(certificate))
            using (var sha = SHA256.Create()) {
                var now = DateTime.UtcNow;
                return now >= cert.NotBefore.ToUniversalTime() && now <= cert.NotAfter.ToUniversalTime()
                    && String.Equals(BitConverter.ToString(sha.ComputeHash(cert.RawData)).Replace("-", ""),
                                     fingerprint, StringComparison.OrdinalIgnoreCase);
            }
        };
        byte[] body = Encoding.UTF8.GetBytes(json);
        request.ContentLength = body.Length;
        using (var stream = request.GetRequestStream()) stream.Write(body,0,body.Length);
        using (var response = (HttpWebResponse)request.GetResponse())
        using (var reader = new StreamReader(response.GetResponseStream())) {
            char[] result = new char[4097];
            int read = reader.ReadBlock(result,0,result.Length);
            if (read == result.Length) throw new IOException("LAN support policy exceeded the expected length.");
            return new string(result,0,read);
        }
    }
}
'@
    $settings = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json
    Read-Trust $settings
    if ($settings.token -cnotmatch '^[0-9a-f]{64}$') { throw 'Invalid Windows enrollment credential.' }
    $payload = @{}
    if (Test-Path -LiteralPath $currentPath) {
        $active = Get-Content -LiteralPath $currentPath -Raw | ConvertFrom-Json
        if ($active.hostKey -cmatch '^ssh-ed25519 [A-Za-z0-9+/]{68}$') { $payload.hostKey = $active.hostKey }
    }
    $uri = 'https://{0}:{1}/v1/lan-support/policy' -f $settings.address,$settings.port
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    $response = [SmartStockLanSupportRequest]::Fetch($uri,$settings.fingerprint,$settings.token,
        (ConvertTo-Json -InputObject $payload -Compress)) | ConvertFrom-Json
    $policy = $response.data
    if ($response.success -ne $true -or $policy.enabled -ne $true) {
        Stop-ManagedListener
        return
    }
    if ($policy.operatorKey -cnotmatch '^ssh-ed25519 [A-Za-z0-9+/]{68}$') { throw 'Invalid approved key in store policy.' }
    if (-not (Test-Path -LiteralPath $ownsListener)) {
        if ((Test-Path -LiteralPath $sshConfig) -or (Get-LocalUser -Name $accountName -ErrorAction SilentlyContinue)) {
            throw 'A pre-existing OpenSSH configuration or support account requires migration.'
        }
        New-Item -ItemType File -Path $ownsListener | Out-Null
    }
    $account = Get-LocalUser -Name $accountName -ErrorAction SilentlyContinue
    if ($active -and $active.deviceAddress -ceq $policy.deviceAddress -and $active.maintenanceAddress -ceq $policy.maintenanceAddress -and
        $active.operatorKey -ceq $policy.operatorKey -and $account.Enabled -and (Get-Service sshd).Status -eq 'Running') { return }
    Stop-ManagedListener
    if (-not $account) {
        $password = ConvertTo-SecureString ('Aa!9' + (New-RandomHex)) -AsPlainText -Force
        $account = New-LocalUser -Name $accountName -Password $password -PasswordNeverExpires -UserMayNotChangePassword -Description 'Standard account for SmartStock LAN support'
        if (-not (Get-LocalGroupMember -SID 'S-1-5-32-545' | Where-Object SID -eq $account.SID)) {
            Add-LocalGroupMember -SID 'S-1-5-32-545' -Member $account
        }
    } else {
        Enable-LocalUser -InputObject $account
    }
    $operatorKey = Join-Path $private 'operator.pub'
    Set-Content -LiteralPath $operatorKey -Value $policy.operatorKey -Encoding ASCII
    $install = @{
        DeviceAddress=$policy.deviceAddress; MaintenanceAddress=$policy.maintenanceAddress
        SupportUser=$accountName; OperatorPublicKeyFile=$operatorKey; Reconfigure=$true
    }
    $result = & $setup @install
    $hostKey = $result | Where-Object { $_ -cmatch '^ssh-ed25519 [A-Za-z0-9+/]{68}$' } | Select-Object -Last 1
    if (-not $hostKey) { throw 'OpenSSH did not return the Windows host key.' }
    Write-ProtectedJson $currentPath @{
        deviceAddress=$policy.deviceAddress; maintenanceAddress=$policy.maintenanceAddress
        operatorKey=$policy.operatorKey; hostKey=$hostKey
    }
} catch {
    Stop-ManagedListener
    throw
}
