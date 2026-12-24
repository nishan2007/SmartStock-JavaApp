[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Status','Enable','Disable','Pair','Unpair','Log')][string]$Action,
    [ValidateSet(1,2)][int]$Branch,
    [string]$Server,
    [ValidateRange(1,65535)][int]$Port=8443,
    [string]$Certificate
)
$ErrorActionPreference='Stop'
$root=Join-Path $env:LOCALAPPDATA DeckersSocial
$null=New-Item -ItemType Directory -Force -Path $root
$disabled=Join-Path $root 'disabled'
$config=Join-Path $root "branch-$Branch.json"
$approval=Join-Path $root "approval-$Branch.properties"
switch ($Action) {
    'Status' {
        [pscustomobject]@{
            Enabled=!(Test-Path -LiteralPath $disabled)
            SkeldonConfigured=Test-Path -LiteralPath (Join-Path $root 'branch-1.json')
            RoseHallConfigured=Test-Path -LiteralPath (Join-Path $root 'branch-2.json')
        }
    }
    'Disable' { Set-Content -LiteralPath $disabled -Value 'disabled' }
    'Enable' { if(Test-Path -LiteralPath $disabled){Remove-Item -LiteralPath $disabled} }
    'Log' { Get-Content -LiteralPath (Join-Path $root 'activity.log') -Tail 50 }
    'Pair' {
        if(!$Branch -or !$Certificate -or $Server -notmatch '^[a-zA-Z0-9.-]+$'){throw 'Specify branch, server hostname and the trusted lan-api.cer file.'}
        if(Test-Path -LiteralPath $config){throw 'Already configured. Revoke at the store and unpair before rotating.'}
        $cert=[System.Security.Cryptography.X509Certificates.X509Certificate2]::new((Resolve-Path -LiteralPath $Certificate).Path)
        if($cert.NotAfter -le (Get-Date) -or $cert.NotBefore -gt (Get-Date)){throw 'Certificate outside validity period.'}
        $random=[byte[]]::new(32)
        $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($random) } finally { $rng.Dispose() }
        $token='social_'+[BitConverter]::ToString($random).Replace('-','').ToLowerInvariant()
        $sha=[Security.Cryptography.SHA256]::Create()
        try { $digest=[BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::ASCII.GetBytes($token))).Replace('-','').ToLowerInvariant() }
        finally { $sha.Dispose() }
        $protected=ConvertFrom-SecureString (ConvertTo-SecureString $token -AsPlainText -Force)
        $json=@{host=$Server;port=$Port;certificate=[Convert]::ToBase64String($cert.RawData);secret=$protected} | ConvertTo-Json
        Set-Content -LiteralPath $config -Value $json -Encoding Ascii
        Set-Content -LiteralPath $approval -Value @('enabled=false',"location=$Branch","sha256=$digest") -Encoding Ascii
        Write-Output "The server administrator must approve $approval. Never copy branch-$Branch.json."
    }
    'Unpair' {
        if(!$Branch){throw 'Specify the branch number.'}
        foreach($file in @($config,$approval)){
            if(Test-Path -LiteralPath $file){Remove-Item -LiteralPath $file}
        }
        Write-Output 'Revoke the grant at the store as well. Unpaired branches use public listings only.'
    }
}
