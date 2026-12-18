# Finds which old TLS settings the ERP's SQL Server needs (see SqlTlsProbe.java). Changes nothing.
#
#   .\tools\sql-tls-probe.ps1                       # uses .env, JAVA_HOME and the driver in ~/.m2
#   .\tools\sql-tls-probe.ps1 -EnvFile D:\x\.env -DriverJar D:\x\mssql-jdbc.jar
#
# Set JAVA_HOME to the Java the API runs on (Java 25).
param(
    [string]$EnvFile = (Join-Path $PSScriptRoot '..\.env'),
    [string]$DriverJar = ''
)

if (-not $DriverJar) {
    $DriverJar = Get-ChildItem "$env:USERPROFILE\.m2\repository\com\microsoft\sqlserver\mssql-jdbc" -Recurse -Filter 'mssql-jdbc-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object LastWriteTime | Select-Object -Last 1 -ExpandProperty FullName
}
if (-not $DriverJar -or -not (Test-Path $DriverJar)) { Write-Host 'mssql-jdbc jar not found; pass -DriverJar'; exit 1 }
if (-not (Test-Path $EnvFile)) { Write-Host "No .env at $EnvFile; pass -EnvFile"; exit 1 }
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
$probe = Join-Path $PSScriptRoot 'SqlTlsProbe.java'

Write-Host "Java: $java"
Write-Host "Driver: $DriverJar"
$names = 'Java defaults', 'RSA+SHA-1 handshake signatures only (sha1)', '+ TLS 1.0/1.1, TLS_RSA (true)', '+ 3DES (3des)', '+ RC4 (rc4)', 'nothing disabled, SSLv3 too (all)'
for ($level = 0; $level -lt $names.Count; $level++) {
    Write-Host ''
    Write-Host "Level $level - $($names[$level])"
    & $java -cp $DriverJar $probe $level (Resolve-Path $EnvFile).Path
}
