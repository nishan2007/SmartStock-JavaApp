param()
$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'
$root = Join-Path $env:USERPROFILE '.smartstock\network-provisioning'
$config = Get-Content -Raw -LiteralPath (Join-Path $root 'bootstrap.json') | ConvertFrom-Json
. (Join-Path $root 'SmartStock.ps1')
$address=$null
if ($config.lanAddress) {
    try {$address=Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -eq $config.lanAddress -and $_.AddressState -eq 'Preferred' }}
    catch {Write-Warning 'The LAN address could not be confirmed. Managed remote access setup will continue.'}
}
function Set-Connector {
    param([string]$TaskName,[string]$FileName,[string]$TunnelId,[string]$Token)
    if ($TunnelId -notmatch '^[0-9a-fA-F-]{36}$' -or $Token -notmatch '^[A-Za-z0-9+/=_-]{32,4096}$') {
        throw 'Invalid connector manifest.'
    }
    $cloudflared=Join-Path (Split-Path $config.jar) 'dependency\cloudflared\windows-amd64\cloudflared.exe'
    if ((Get-FileHash -LiteralPath $cloudflared -Algorithm SHA256).Hash.ToLowerInvariant() -ne 'c29eee2b121f5436a642eed69fd9767da7e7b8c510fa50aaa130337f931357b5') {throw 'Packaged tunnel client integrity check failed.'}
    $tokenPath=Join-Path $root ($FileName+'-token')
    $idPath=Join-Path $root ($FileName+'-id')
    $stampPath=Join-Path $root ($FileName+'-started')
    $arguments='tunnel --no-autoupdate run --token-file "'+$tokenPath+'"'
    $task=Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
    if ($task -and ($task.Actions.Count -ne 1 -or $task.Actions[0].Execute -ne $cloudflared -or $task.Actions[0].Arguments -cne $arguments)) {
        throw 'An unrelated task uses the managed tunnel task name.'
    }
    $changed= -not (Test-Path -LiteralPath $tokenPath) -or (Get-Content -Raw -LiteralPath $tokenPath).Trim() -cne $Token
    if ($changed) {
        # The protected directory is restricted to the server account and SYSTEM.
        Set-Content -LiteralPath ($tokenPath+'.new') -Value $Token -NoNewline -Encoding ASCII
        Move-Item -LiteralPath ($tokenPath+'.new') -Destination $tokenPath -Force
    }
    $stamp=$TunnelId+' '+(Get-FileHash -LiteralPath $tokenPath -Algorithm SHA256).Hash
    $restart= -not (Test-Path -LiteralPath $stampPath) -or (Get-Content -Raw -LiteralPath $stampPath).Trim() -ne $stamp
    if ($restart -and $task -and $task.State -eq 'Running') {Stop-ScheduledTask -TaskName $TaskName}
    if (-not $task) {
        $action=New-ScheduledTaskAction -Execute $cloudflared -Argument $arguments
        $principal=New-ScheduledTaskPrincipal -UserId ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -LogonType Interactive -RunLevel Limited
        $options=New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1)
        Register-ScheduledTask -TaskName $TaskName -Action $action -Principal $principal -Settings $options | Out-Null
    }
    if (-not $task -or $restart -or $task.State -ne 'Running') {Start-ScheduledTask -TaskName $TaskName}
    if ($restart) {
        Set-Content -LiteralPath $idPath -Value $TunnelId -Encoding ASCII
        Set-Content -LiteralPath $stampPath -Value $stamp -Encoding ASCII
    }
}
# Set up the employee tunnel independently of the LAN browser certificate.
function Set-ManagedTunnel {
    # Trust only the public register certificate for this connector's loopback hop.
    $public=[IO.File]::ReadAllBytes((Join-Path $env:USERPROFILE '.smartstock\lan-api.cer'))
    $sha=[Security.Cryptography.SHA256]::Create()
    try {$certificateHash=[BitConverter]::ToString($sha.ComputeHash($public)).Replace('-','').ToLowerInvariant()}
    finally {$sha.Dispose()}
    $caPath=Join-Path $root ('register-upstream-'+$certificateHash+'.pem')
    $pem="-----BEGIN CERTIFICATE-----`n"+[Convert]::ToBase64String($public,[Base64FormattingOptions]::InsertLineBreaks)+"`n-----END CERTIFICATE-----`n"
    if (!(Test-Path -LiteralPath $caPath) -or (Get-Content -Raw -LiteralPath $caPath).Trim() -ne $pem.Trim()) {
        Set-Content -LiteralPath ($caPath+'.new') -Value $pem -Encoding ASCII
        Move-Item -LiteralPath ($caPath+'.new') -Destination $caPath -Force
    }
    $upstream=[Security.Cryptography.X509Certificates.X509Certificate2]::new($public)
    $tlsName=$upstream.GetNameInfo([Security.Cryptography.X509Certificates.X509NameType]::DnsName,$false)
    $hostKeys=@(Get-ChildItem -LiteralPath (Join-Path $env:ProgramData 'ssh') -Filter 'ssh_host_*_key.pub' -ErrorAction SilentlyContinue | ForEach-Object {
        try {
            $parts=(Get-Content -Raw -LiteralPath $_.FullName -ErrorAction Stop).Trim().Split(' ',[StringSplitOptions]::RemoveEmptyEntries)
            if($parts.Count -ge 2){$parts[0]+' '+$parts[1]}
        } catch {Write-Warning 'A local SSH public key was unreadable. Connector setup will continue.'}
    })
    $request=@{
        lanAddress=if($address){$config.lanAddress}else{$null};caPath=$caPath;upstreamTlsName=$tlsName
        storeKeyRouting=[bool]$config.storeKeyRouting
        storePeerRouting=[bool]$config.storeKeyRouting
        storefrontRouting=[bool]$config.storefrontRouting
        enrollStorefront=[bool]$config.enrollStorefront
        independentRoutes=$true
    }
    if($hostKeys.Count){$request.sshHostKeys=$hostKeys}
    $manifest=Invoke-SmartStockNetwork '/v1/provision' $request
    if ($manifest.remoteReady) {
        $sshMarker=Join-Path $root 'managed-ssh-keys.enabled'
        if(Test-Path -LiteralPath $sshMarker){
            $owner=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
            if((Get-Content -Raw -LiteralPath $sshMarker).Trim() -ne $owner){throw 'Managed SSH marker belongs to another server account.'}
            $sshDirectory=Join-Path $env:USERPROFILE '.ssh'
            New-Item -ItemType Directory -Force -Path $sshDirectory | Out-Null
            & icacls.exe $sshDirectory /inheritance:r /grant:r ('*'+$owner+':(OI)(CI)F') '*S-1-5-18:(OI)(CI)F' | Out-Null
            if($LASTEXITCODE -ne 0){throw 'Could not protect the SSH key directory.'}
            $keys=@($manifest.sshPublicKeys)
            if($keys.Count -gt 4 -or @($keys | Where-Object {$_ -notmatch '^(ssh-ed25519|ssh-rsa) [A-Za-z0-9+/=]{40,8192}$'}).Count){throw 'Invalid approved SSH public keys.'}
            $authorized=Join-Path $sshDirectory 'authorized_keys'
            $existingKeys=if(Test-Path -LiteralPath $authorized){Get-Content -Raw -LiteralPath $authorized}else{''}
            $existingKeys=[regex]::Replace($existingKeys,'(?ms)^# BEGIN SMARTSTOCK MANAGED NETWORK\r?\n.*?^# END SMARTSTOCK MANAGED NETWORK\r?\n?','').TrimEnd()
            $block=if($keys.Count){"`n# BEGIN SMARTSTOCK MANAGED NETWORK`n"+($keys -join "`n")+"`n# END SMARTSTOCK MANAGED NETWORK`n"}else{"`n"}
            Set-Content -LiteralPath $authorized -Value ($existingKeys+$block) -Encoding ASCII
            & icacls.exe $authorized /inheritance:r /grant:r ('*'+$owner+':F') '*S-1-5-18:F' | Out-Null
            if($LASTEXITCODE -ne 0){throw 'Could not protect the SSH authorization file.'}
        }
        Set-Connector 'SmartStockManagedNetworkTunnel' 'connector' $manifest.tunnelId $manifest.tunnelToken
        $employeeSettings=Join-Path $env:USERPROFILE '.smartstock\employee-web.properties'
        $lines=@(if(Test-Path -LiteralPath $employeeSettings){Get-Content -LiteralPath $employeeSettings})
        $oldOrigin=@($lines | Where-Object {$_ -match '^\s*public\.origin\s*='})
        $expectedOrigin='public.origin=https://'+$manifest.websiteHost
        if(-not $oldOrigin.Count -or ($oldOrigin.Count -eq 1 -and $oldOrigin[0] -match '^public\.origin=https://store-\d+-web\.deckers\.gy$')) {
            if($oldOrigin.Count -ne 1 -or $oldOrigin[0] -ne $expectedOrigin){
                if ((Test-Path -LiteralPath $employeeSettings) -and -not (Test-Path -LiteralPath ($employeeSettings+'.before-provisioning'))) {
                    Copy-Item -LiteralPath $employeeSettings -Destination ($employeeSettings+'.before-provisioning')
                }
                $next=@($lines | Where-Object {$_ -notmatch '^\s*public\.origin\s*='})+@($expectedOrigin)
                [IO.File]::WriteAllLines($employeeSettings+'.new',[string[]]$next,[Text.UTF8Encoding]::new($false))
                Move-Item -LiteralPath ($employeeSettings+'.new') -Destination $employeeSettings -Force
            }
        } else {Write-Output 'Preserved the existing employee website origin during managed routing setup.'}
        $sshd=Get-Service -Name sshd -ErrorAction SilentlyContinue
        if (-not $sshd -or $sshd.Status -ne 'Running') {Write-Warning 'The protected administrator route is configured, but OpenSSH Server must be installed and running with approved administrator keys before SSH access works.'}
    }
    if ($manifest.storefrontTunnelId) {
        try {Set-Connector 'SmartStockManagedStorefrontTunnel' 'storefront-connector' $manifest.storefrontTunnelId $manifest.storefrontTunnelToken}
        catch {Write-Warning 'Managed storefront connector could not start. Setup will retry.'; $manifest.storefrontError='Managed storefront connector could not start.'}
    }
    # Publish an allowlisted, secret-free status summary atomically.
    $manifest | Select-Object lanHost,lanReady,lanError,websiteHost,adminHost,generation,remoteReady,remoteError,tunnelId,storefrontHost,storefrontTunnelId,storefrontError | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $root 'endpoints.json.new') -Encoding UTF8
    Move-Item -LiteralPath (Join-Path $root 'endpoints.json.new') -Destination (Join-Path $root 'endpoints.json') -Force
    return $manifest.lanReady
}
try { $lanReady=Set-ManagedTunnel }
catch { Write-Warning 'Managed tunnel provisioning will retry. Check the store registration and broker configuration.' }
if (!$address -or $lanReady -eq $false) {return}
if ($lanReady -eq $true) {
    $certificateStamp=Join-Path $root 'certificate-checked'
    $keystore=Join-Path $env:USERPROFILE ('.smartstock\mobile-web-'+$config.lanHost+'.p12')
    if ((Test-Path -LiteralPath $keystore) -and (Test-Path -LiteralPath $certificateStamp) -and
        (Get-Item -LiteralPath $certificateStamp).LastWriteTimeUtc -gt [DateTime]::UtcNow.AddHours(-1)) {return}
}

$env:POSHACME_HOME = Join-Path $root 'acme'
$env:POSHACME_PLUGINS = Join-Path $root 'plugins'
New-Item -ItemType Directory -Force -Path $env:POSHACME_PLUGINS | Out-Null
# Posh-ACME loads each script in this directory, including setup.ps1 if shared.
Copy-Item -LiteralPath (Join-Path $root 'SmartStock.ps1') -Destination (Join-Path $env:POSHACME_PLUGINS 'SmartStock.ps1') -Force
New-Item -ItemType Directory -Force -Path $env:POSHACME_HOME | Out-Null
if (-not (Get-Module -ListAvailable Posh-ACME | Where-Object Version -eq '4.35.0')) {
    [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12
    if (-not (Get-PackageProvider -Name NuGet -ListAvailable -ErrorAction SilentlyContinue)) {
        Install-PackageProvider -Name NuGet -MinimumVersion 2.8.5.201 -Scope CurrentUser -Force | Out-Null
    }
    Install-Module Posh-ACME -RequiredVersion 4.35.0 -Repository PSGallery -Scope CurrentUser -Force
}
Import-Module Posh-ACME -RequiredVersion 4.35.0
Set-PAServer LE_PROD
$credentials = Join-Path $env:USERPROFILE '.smartstock\credentials'
New-Item -ItemType Directory -Force -Path $credentials | Out-Null
$passwordPath = Join-Path $credentials 'mobile-web-keystore-password.dpapi'
if (-not (Test-Path -LiteralPath $passwordPath)) {
    $bytes=New-Object byte[] 32
    $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
    try {$rng.GetBytes($bytes)} finally {$rng.Dispose()}
    ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force | ConvertFrom-SecureString | Set-Content -NoNewline -LiteralPath $passwordPath
    [Array]::Clear($bytes,0,$bytes.Length)
}
$password = Get-Content -Raw -LiteralPath $passwordPath | ConvertTo-SecureString
try {
    $order=if (Get-PAAccount) { Get-PAOrder -MainDomain $config.lanHost -ErrorAction SilentlyContinue }
    if (-not $order) {
        # Central provisioning is enabled only after the operator has reviewed CA terms.
        New-PACertificate -Domain $config.lanHost -Plugin SmartStock -PfxPassSecure $password -AcceptTOS -DnsSleep 60 | Out-Null
    } else {
        Set-PAOrder -MainDomain $config.lanHost
        Submit-Renewal -MainDomain $config.lanHost | Out-Null
    }
    $cert=Get-PACertificate -MainDomain $config.lanHost
    if (-not $cert.PfxFullChain) {throw 'No trusted full-chain certificate was produced.'}
    $target=Join-Path $env:USERPROFILE ('.smartstock\mobile-web-'+$config.lanHost+'.p12')
    $classpath=$config.jar+';'+(Join-Path (Split-Path $config.jar) 'dependency\*')
    if ($config.helperJar) {$classpath=$config.helperJar+';'+$classpath}
    $newHash=(Get-FileHash -LiteralPath $cert.PfxFullChain -Algorithm SHA256).Hash
    $stamp=Join-Path $root 'imported-pfx.sha256'
    $targetStamp=Join-Path $root 'imported-keystore.sha256'
    $intact=(Test-Path -LiteralPath $target) -and (Test-Path -LiteralPath $targetStamp) -and ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -eq (Get-Content -Raw -LiteralPath $targetStamp).Trim())
    if (-not $intact -or -not (Test-Path -LiteralPath $stamp) -or (Get-Content -Raw -LiteralPath $stamp).Trim() -ne $newHash) {
        $ptr=[Runtime.InteropServices.Marshal]::SecureStringToBSTR($password)
        try {
            [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) | & $config.java -cp $classpath services.MobileWebCertificateImporter $cert.PfxFullChain $target $config.lanHost
            if ($LASTEXITCODE -ne 0) {throw 'Browser certificate validation failed.'}
        } finally {[Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)}
        Set-Content -LiteralPath $stamp -Value $newHash -Encoding ASCII
        Set-Content -LiteralPath $targetStamp -Value (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -Encoding ASCII
    }
    $settings=Join-Path $env:USERPROFILE '.smartstock\mobile-web.properties'
    # Keep a rollback copy once; never replace the register keystore or cloud credentials.
    if ((Test-Path -LiteralPath $settings) -and -not (Test-Path -LiteralPath ($settings+'.before-provisioning'))) {
        Copy-Item -LiteralPath $settings -Destination ($settings+'.before-provisioning')
    }
    $lines=if (Test-Path -LiteralPath $settings) {@(Get-Content -LiteralPath $settings | Where-Object {$_ -notmatch '^\s*host\s*='})} else {@()}
    $lines+=('host='+$config.lanHost)
    Set-Content -LiteralPath ($settings+'.new') -Value $lines -Encoding ASCII
    Move-Item -LiteralPath ($settings+'.new') -Destination $settings -Force
    Set-Content -LiteralPath (Join-Path $root 'certificate-checked') -Value ([DateTime]::UtcNow.ToString('o')) -Encoding ASCII
    Write-Output ('Certificate and assigned hostname ready: '+$config.lanHost)
} finally {$password.Dispose()}
