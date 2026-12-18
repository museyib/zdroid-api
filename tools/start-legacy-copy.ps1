# Starts a TEST COPY of the legacy service (..\service) under IIS Express, for LegacyParityCheck.
#
# - The original service folder is never changed: it is copied to target\legacy-service.
# - In the copy only:
#     * the connection string comes from ZDROID_LEGACY_CONNSTR, built here from .env
#       (ZDROID_DB_USER / ZDROID_DB_PASSWORD) for the local test database; it is never printed;
#     * login() does not check the password, so no real user's password is needed.
# - It writes to the database like the real service: LegacyParityCheck calls only read actions;
#   WriteParityCheck calls write actions inside a database snapshot that it reverts.
# - No connection pooling, so reverting the snapshot (which disconnects everyone) leaves no dead connections.
#
# Usage (from zdroid-api):  .\tools\start-legacy-copy.ps1 [-Port 8091] [-Database BMSB1_T] [-Server localhost,1433]
# Stop it with:             Stop-Process -Id <pid printed below>

param(
    [int]$Port = 8091,
    [string]$Database = "BMSB1_T",
    [string]$Server = "localhost,1433"
)
$ErrorActionPreference = "Stop"

if ($Database -ne "BMSB1_T") { throw "This copy is for the test database only." }
$root = Split-Path -Parent $PSScriptRoot
$source = Join-Path (Split-Path -Parent $root) "service"
$copy = Join-Path $root "target\legacy-service"
$iis = "C:\Program Files\IIS Express\iisexpress.exe"
if (-not (Test-Path $iis)) { throw "IIS Express not found at $iis" }

if (Test-Path $copy) { Remove-Item -Recurse -Force $copy }
New-Item -ItemType Directory -Force (Split-Path -Parent $copy) | Out-Null
Copy-Item -Recurse $source $copy

$utf8Bom = New-Object Text.UTF8Encoding $true

# 1. Connection string from the environment.
$page = Join-Path $copy "zdroid.aspx.cs"
$t = [IO.File]::ReadAllText($page)
$start = $t.IndexOf('connStr = "Password=')
$archive = $t.IndexOf('if(request.archive)', $start)
$end = $t.IndexOf('Max Pool Size=200";', $archive)
if ($start -lt 0 -or $archive -lt 0 -or $end -lt 0) { throw "zdroid.aspx.cs changed: connection string block not found" }
$end += 'Max Pool Size=200";'.Length
$t = $t.Substring(0, $start) + 'connStr = Environment.GetEnvironmentVariable("ZDROID_LEGACY_CONNSTR"); // TEST COPY' + $t.Substring($end)
[IO.File]::WriteAllText($page, $t, $utf8Bom)

# 2. No password check.
$adp = Join-Path $copy "App_Code\DataAdp.cs"
$u = [IO.File]::ReadAllText($adp)
$check = "+ `"' AND PASS_WORD =N'`" + pPsw + `"' AND TERMINAL_FLAG=1"
if (-not $u.Contains($check)) { throw "DataAdp.cs changed: password check not found" }
$u = $u.Replace($check, "+ `"' /* TEST COPY: password not checked */ AND TERMINAL_FLAG=1")
[IO.File]::WriteAllText($adp, $u, $utf8Bom)

# 3. Start IIS Express with the connection string in its environment only.
$kv = @{}
Get-Content (Join-Path $root ".env") | Where-Object { $_ -match '^\s*[^#].*=' } | ForEach-Object {
    $p = $_ -split '=', 2; $kv[$p[0].Trim()] = $p[1].Trim()
}
$env:ZDROID_LEGACY_CONNSTR = "Data Source=$Server;Initial Catalog=$Database;User ID=$($kv['ZDROID_DB_USER']);Password=$($kv['ZDROID_DB_PASSWORD']);TrustServerCertificate=True;Pooling=False"
try {
    $log = Join-Path $root "target\legacy-service.log"
    $proc = Start-Process -FilePath $iis -ArgumentList "/path:`"$copy`"", "/port:$Port", "/clr:v4.0", "/systray:false" `
        -RedirectStandardOutput $log -WindowStyle Hidden -PassThru
} finally {
    Remove-Item Env:\ZDROID_LEGACY_CONNSTR
}
Start-Sleep -Seconds 3
if ($proc.HasExited) { throw "IIS Express exited; see $log" }
Write-Output "Legacy test copy running: http://localhost:$Port/zdroid.aspx  (pid $($proc.Id))"
