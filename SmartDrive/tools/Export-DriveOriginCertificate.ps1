# Export only the public certificate after checking the SHA-256 seen on the VM console.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ipaddress]$Address,
    [Parameter(Mandatory)][string]$OriginName,
    [Parameter(Mandatory)][string]$Fingerprint,
    [Parameter(Mandatory)][string]$Destination
)
$ErrorActionPreference = 'Stop'
$pin = $Fingerprint.Replace(':','').Replace(' ','')
if ($pin -notmatch '^[a-fA-F0-9]{64}$' -or $OriginName -notmatch '^[a-zA-Z0-9.-]+$' -or
    $Address.ToString() -notmatch '^(10\.|172\.(1[6-9]|2[0-9]|3[0-1])\.|192\.168\.)') {
    throw 'Use the private guest IPv4 address, public origin hostname and full console SHA-256 fingerprint.'
}
if (!('DriveOriginCertificate' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
public static class DriveOriginCertificate {
    public static byte[] Fetch(IPAddress address, string name, string pin) {
        using (var client = new TcpClient()) {
            if (!client.ConnectAsync(address, 4178).Wait(10000)) throw new TimeoutException();
            client.ReceiveTimeout = client.SendTimeout = 10000;
            using (var stream = new SslStream(client.GetStream(), false, (sender, cert, chain, errors) => {
                if (cert == null || (errors & ~SslPolicyErrors.RemoteCertificateChainErrors) != 0) return false;
                using (var sha = SHA256.Create())
                using (var leaf = new X509Certificate2(cert)) {
                    string actual = BitConverter.ToString(sha.ComputeHash(leaf.RawData)).Replace("-", "");
                    return DateTime.Now >= leaf.NotBefore && DateTime.Now <= leaf.NotAfter &&
                        string.Equals(actual, pin, StringComparison.OrdinalIgnoreCase);
                }
            })) {
                stream.AuthenticateAsClient(name, null, System.Security.Authentication.SslProtocols.Tls12, false);
                return stream.RemoteCertificate.GetRawCertData();
            }
        }
    }
}
'@
}
$bytes = [DriveOriginCertificate]::Fetch($Address,$OriginName,$pin)
$pem = "-----BEGIN CERTIFICATE-----" + [Environment]::NewLine +
    [Convert]::ToBase64String($bytes,[Base64FormattingOptions]::InsertLineBreaks) +
    [Environment]::NewLine + "-----END CERTIFICATE-----" + [Environment]::NewLine
$outputPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Destination)
$file = [IO.File]::Open($outputPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
try {
    $buffer = [Text.Encoding]::ASCII.GetBytes($pem)
    $file.Write($buffer,0,$buffer.Length)
} finally { $file.Dispose() }
Write-Output "Verified public certificate saved to $outputPath. Configure trust on the connector only."
