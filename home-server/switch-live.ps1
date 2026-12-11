# One-time switch from the foreground tunnel/server to the hidden autostart stack.
# Starts a new hidden tunnel, confirms it, replaces the old server with the
# hidden one, then stops the old foreground cloudflared processes.
# Result is written to switch-result.txt

param(
    [string]$Root = ""
)

$ErrorActionPreference = 'Continue'

try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
} catch { }

if (-not $Root) { $Root = $PSScriptRoot }
$Start = Join-Path $Root 'start-hidden.ps1'
$Result = Join-Path $Root 'switch-result.txt'
$UrlFile = Join-Path $Root 'tunnel-url.txt'

function Note {
    param([string]$Message)
    $line = (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + ' ' + $Message
    Add-Content -Path $Result -Value $line -Encoding UTF8
}

Set-Content -Path $Result -Value '' -Encoding UTF8
Note 'switch: begin'

$oldCloudflared = @()
try {
    $oldCloudflared = @(Get-CimInstance Win32_Process | Where-Object { $_.Name -eq 'cloudflared.exe' } | ForEach-Object { $_.ProcessId })
} catch { }
Note ('switch: old cloudflared pids ' + ($oldCloudflared -join ','))

# 1. hidden tunnel on top of the still-running old server
$oldUrl = ''
if (Test-Path $UrlFile) { $oldUrl = (Get-Content -Raw -Path $UrlFile).Trim() }
Note ('switch: previous url ' + $oldUrl)

& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $Start -ReplaceExisting
Note 'switch: start-hidden.ps1 -ReplaceExisting returned'

$newUrl = ''
if (Test-Path $UrlFile) { $newUrl = (Get-Content -Raw -Path $UrlFile).Trim() }
Note ('switch: new url ' + $newUrl)

$alive = $false
for ($i = 0; $i -lt 10; $i++) {
    try {
        $response = Invoke-WebRequest -UseBasicParsing -Uri ($newUrl + '/health') -TimeoutSec 10
        if ($response.StatusCode -eq 200) { $alive = $true; break }
    } catch { }
    Start-Sleep -Seconds 3
}
Note ('switch: new url health ' + $alive)

if (-not $alive) {
    Note 'switch: aborted, new tunnel is not reachable, old stack left running'
    return
}

# 2. stop the old foreground server processes
$oldServers = @()
try {
    $oldServers = @(Get-CimInstance Win32_Process | Where-Object { ($_.Name -eq 'python.exe' -or $_.Name -eq 'pythonw.exe') -and $_.CommandLine -like '*server.py*' } | ForEach-Object { $_.ProcessId })
} catch { }
Note ('switch: old server pids ' + ($oldServers -join ','))
foreach ($processId in $oldServers) {
    try { Stop-Process -Id $processId -Force; Note ('switch: stopped server ' + $processId) } catch { Note ('switch: stop failed ' + $processId) }
}

Start-Sleep -Seconds 2

# 3. hidden server on port 8787 (server only, so the fresh URL is not clobbered)
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $Start -ServerOnly
Note 'switch: start-hidden.ps1 -ServerOnly returned'

$listening = $false
for ($i = 0; $i -lt 15; $i++) {
    try {
        $conn = Get-NetTCPConnection -LocalPort 8787 -State Listen -ErrorAction Stop
        if ($conn) { $listening = $true; break }
    } catch { }
    Start-Sleep -Seconds 2
}
Note ('switch: port 8787 listening ' + $listening)

if (-not $listening) {
    Note 'switch: EMERGENCY, starting server.py with a console so the tunnel keeps working'
    $python = $null
    $cmd = Get-Command 'python.exe' -ErrorAction SilentlyContinue
    if ($cmd) { $python = $cmd.Source }
    if ($python) {
        Start-Process -FilePath $python -ArgumentList '-u', 'server.py' -WorkingDirectory $Root
    }
    Start-Sleep -Seconds 5
}

# 4. stop the old foreground tunnels
foreach ($processId in $oldCloudflared) {
    try { Stop-Process -Id $processId -Force; Note ('switch: stopped cloudflared ' + $processId) } catch { }
}

Start-Sleep -Seconds 3

$final = $false
for ($i = 0; $i -lt 10; $i++) {
    try {
        $response = Invoke-WebRequest -UseBasicParsing -Uri ($newUrl + '/health') -TimeoutSec 10
        if ($response.StatusCode -eq 200) { $final = $true; break }
    } catch { }
    Start-Sleep -Seconds 3
}
Note ('switch: final health ' + $final)
Note ('switch: done, url ' + $newUrl)
