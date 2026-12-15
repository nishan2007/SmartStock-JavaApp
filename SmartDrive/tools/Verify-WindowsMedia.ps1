param([Parameter(Mandatory)][string]$Path)
$ErrorActionPreference = 'Stop'
# Microsoft Windows 11 x64 English (US), build 26300.9457.
# https://www.microsoft.com/en-us/software-download/windows11
$expected = 'BD4307DF32BC8AF33B39CCECB1174AEB345386630F89A2B86C7A4E36B55EA650'
if ((Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ne $expected) {
    throw 'The bundled Windows11.iso differs from the verified Windows 11 English image. Replace it or browse to separate trusted installation media.'
}
