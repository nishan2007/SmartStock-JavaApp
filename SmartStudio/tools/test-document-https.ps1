param([Parameter(Mandatory)][string]$Image,[Parameter(Mandatory)][string]$SecondImage,[switch]$WithSmartDrive,
      [string]$PgBin='C:\Program Files\PostgreSQL\17\bin')
$ErrorActionPreference='Stop'
$studio=Split-Path $PSScriptRoot -Parent
$stock=Join-Path (Split-Path $studio -Parent) 'SmartStock'
$root=Join-Path $studio ('target/documents-https-'+[guid]::NewGuid())
$classes=Join-Path $root 'classes'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
$server="$classes;$stock\target\classes;$stock\target\dependency\*"
& javac --release 17 -encoding UTF-8 -cp "$server;$Image\app\*;$Image\app\lib\*" -d $classes "$stock\test\services\DocumentHttpsProbe.java" "$studio\src\test\java\gy\deckers\studio\DocumentHandoffProbe.java"
if($LASTEXITCODE){throw 'Compile the server and copy Maven dependencies before running the HTTPS probe.'}
$listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
$listener.Start()
$port=$listener.LocalEndpoint.Port
$listener.Stop()
$data=Join-Path $root 'pg'
$pw=Join-Path $root 'password'
[IO.File]::WriteAllText($pw,[guid]::NewGuid().ToString('N'))
try {
    & "$PgBin\initdb.exe" -D $data -U documents_probe -A scram-sha-256 "--pwfile=$pw" --no-locale -E UTF8 | Out-Null
    if($LASTEXITCODE){throw 'Could not initialize temporary PostgreSQL cluster.'}
    # Give the background server its own output handles even when the caller captures this script.
    $options=@('-D',('"'+$data+'"'),'-l',('"'+$root+'\server.log"'),'-o',('"-p '+$port+' -h 127.0.0.1"'),'-w','start')
    $controller=Start-Process -FilePath "$PgBin\pg_ctl.exe" -ArgumentList $options -WindowStyle Hidden -PassThru -RedirectStandardOutput "$root\start.log" -RedirectStandardError "$root\start-error.log"
    if(!$controller.WaitForExit(90000) -or $controller.ExitCode){throw "Could not start temporary PostgreSQL cluster in $data."}
    try {
        $previousOrigin=$env:SMARTDRIVE_STUDIO_ORIGIN
        try {
            # Documents must work even when a configured design drive is unreachable.
            $env:SMARTDRIVE_STUDIO_ORIGIN=if($WithSmartDrive){'https://127.0.0.1:1'}else{$null}
            & java "-Duser.home=$root" -cp $server services.DocumentHttpsProbe $port $Image $SecondImage
            if($LASTEXITCODE){throw 'Document HTTPS check failed.'}
        } finally {
            $env:SMARTDRIVE_STUDIO_ORIGIN=$previousOrigin
        }
    } finally {
        & "$PgBin\pg_ctl.exe" -D $data -m fast -w stop
        if($LASTEXITCODE){throw "Check the test cluster at $data"}
    }
} finally {
    if(Test-Path -LiteralPath $pw){Remove-Item -LiteralPath $pw}
}
