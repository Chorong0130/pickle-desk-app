# pickle-home-server: hidden autostart of server.py + Cloudflare quick tunnel
# and automatic reporting of the new trycloudflare.com URL to a private
# ntfy.sh topic. No window is opened. Safe to run repeatedly (idempotent).
#
# -Port / -MetricsPort / -NtfyTopic exist only for self-test runs.
# Production is started by start-hidden.vbs with no arguments.

param(
    [int]$Port = 8787,
    [int]$MetricsPort = 20241,
    [string]$NtfyTopic = "",
    [switch]$ReplaceExisting,
    [switch]$ServerOnly
)

$ErrorActionPreference = 'Continue'

try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
} catch { }

$Root = $PSScriptRoot
if (-not $Root) { $Root = Split-Path -Parent $MyInvocation.MyCommand.Definition }

$MainPort = 8787
$IsMain = ($Port -eq $MainPort)

$LogPath    = Join-Path $Root 'start-hidden.log'
$AlertPath  = Join-Path $Root 'tunnel-alert.json'
$StatePath  = Join-Path $Root 'tunnel-report.json'
$UrlPath    = Join-Path $Root 'tunnel-url.txt'
$NtfyServer = 'https://ntfy.sh'

if ($IsMain) {
    $TunnelLog = 'tunnel.log'
    $TunnelOut = 'cloudflared.out.log'
    $TunnelErr = 'cloudflared.err.log'
    $ServerOut = 'server.out.log'
    $ServerErr = 'server.err.log'
} else {
    $TunnelLog = 'tunnel-selftest.log'
    $TunnelOut = 'cloudflared-selftest.out.log'
    $TunnelErr = 'cloudflared-selftest.err.log'
    $ServerOut = 'server-selftest.out.log'
    $ServerErr = 'server-selftest.err.log'
}

function Write-Log {
    param([string]$Message)
    $line = (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + ' ' + $Message
    try { Add-Content -Path $LogPath -Value $line -Encoding UTF8 } catch { }
}

function Resolve-HostName {
    if ($env:COMPUTERNAME) { return $env:COMPUTERNAME }
    try { return [System.Net.Dns]::GetHostName() } catch { return 'unknown' }
}

function Resolve-Python {
    $candidates = New-Object System.Collections.ArrayList
    $patterns = @(
        (Join-Path $env:LOCALAPPDATA 'Python\pythoncore-*\pythonw.exe'),
        (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python*\pythonw.exe'),
        (Join-Path $env:LOCALAPPDATA 'Python\bin\pythonw.exe'),
        (Join-Path $env:ProgramFiles 'Python*\pythonw.exe'),
        (Join-Path $env:LOCALAPPDATA 'Python\pythoncore-*\python.exe'),
        (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python*\python.exe'),
        (Join-Path $env:LOCALAPPDATA 'Python\bin\python.exe'),
        (Join-Path $env:ProgramFiles 'Python*\python.exe')
    )
    foreach ($pattern in $patterns) {
        foreach ($item in (Get-Item -Path $pattern -ErrorAction SilentlyContinue)) {
            if ($item -and $item.FullName) { [void]$candidates.Add($item.FullName) }
        }
    }
    foreach ($name in @('pythonw.exe', 'python.exe')) {
        $cmd = Get-Command $name -ErrorAction SilentlyContinue
        if ($cmd -and $cmd.Source) { [void]$candidates.Add($cmd.Source) }
    }
    foreach ($candidate in $candidates) {
        if ($candidate -and ($candidate -notlike '*\WindowsApps\*') -and (Test-Path $candidate)) {
            return $candidate
        }
    }
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path $candidate)) { return $candidate }
    }
    return $null
}

function Test-PortListening {
    param([int]$Number)
    try {
        $conn = Get-NetTCPConnection -LocalPort $Number -State Listen -ErrorAction Stop
        if ($conn) { return $true }
    } catch { }
    try {
        $lines = & netstat -ano -p tcp 2>$null | Select-String (':' + $Number + '\s')
        foreach ($line in $lines) {
            if ($line.Line -match '\sLISTENING\s') { return $true }
        }
    } catch { }
    return $false
}

function Test-HealthUrl {
    param([string]$BaseUrl)
    if (-not $BaseUrl) { return $false }
    try {
        $response = Invoke-WebRequest -UseBasicParsing -Uri ($BaseUrl.TrimEnd('/') + '/health') -TimeoutSec 10
        return ($response.StatusCode -eq 200)
    } catch { return $false }
}

function Get-UrlFromLogs {
    $names = @($TunnelLog, $TunnelErr, $TunnelOut)
    $newest = $null
    $newestTime = [datetime]::MinValue
    foreach ($name in $names) {
        $file = Join-Path $Root $name
        if (-not (Test-Path $file)) { continue }
        $text = ''
        try { $text = Get-Content -Raw -Path $file } catch { continue }
        if (-not $text) { continue }
        $found = [regex]::Matches($text, 'https://[a-z0-9-]+\.trycloudflare\.com')
        if ($found.Count -eq 0) { continue }
        $stamp = (Get-Item $file).LastWriteTime
        if ($stamp -gt $newestTime) {
            $newestTime = $stamp
            $newest = $found[$found.Count - 1].Value
        }
    }
    return $newest
}

function Get-UrlFromMetrics {
    param([int]$BasePort)
    for ($number = $BasePort; $number -lt ($BasePort + 10); $number++) {
        try {
            $response = Invoke-WebRequest -UseBasicParsing -Uri ('http://127.0.0.1:' + $number + '/quicktunnel') -TimeoutSec 3
            if ($response.Content -match '"hostname"\s*:\s*"([^"]+)"') {
                return ('https://' + $Matches[1])
            }
        } catch { }
    }
    return $null
}

function Save-Url {
    param([string]$Url)
    try { Set-Content -Path $UrlPath -Value $Url -Encoding ASCII } catch { }
}

# ---------------------------------------------------------------- topic
if (-not $NtfyTopic) {
    if (Test-Path $AlertPath) {
        try {
            $alert = Get-Content -Raw -Path $AlertPath | ConvertFrom-Json
            $NtfyTopic = [string]$alert.ntfy_topic
        } catch { }
    }
}

# ---------------------------------------------------------------- server
if (-not (Test-PortListening $Port)) {
    $python = Resolve-Python
    if ($python) {
        $env:PORT = [string]$Port
        try {
            Start-Process -FilePath $python `
                -ArgumentList '-u', 'server.py' `
                -WorkingDirectory $Root `
                -WindowStyle Hidden `
                -RedirectStandardOutput (Join-Path $Root $ServerOut) `
                -RedirectStandardError (Join-Path $Root $ServerErr) | Out-Null
            Write-Log ("server: started server.py on port " + $Port + " via " + $python)
        } catch {
            Write-Log ("server: start failed: " + $_.Exception.Message)
        }
        for ($i = 0; $i -lt 25; $i++) {
            Start-Sleep -Seconds 1
            if (Test-PortListening $Port) { break }
        }
        if (-not (Test-PortListening $Port)) {
            Write-Log ("server: port " + $Port + " is not listening yet")
        }
    } else {
        Write-Log 'server: python not found, cannot start server.py'
    }
} else {
    Write-Log ("server: already listening on port " + $Port)
}

if ($ServerOnly) {
    Write-Log 'server: server-only run finished'
    return
}

# ---------------------------------------------------------------- tunnel
$Cloudflared = Join-Path $Root 'cloudflared.exe'
if (-not (Test-Path $Cloudflared)) {
    $cmd = Get-Command 'cloudflared.exe' -ErrorAction SilentlyContinue
    if ($cmd -and $cmd.Source) { $Cloudflared = $cmd.Source }
}

$TunnelStarted = $false
$existing = @()
try {
    $existing = @(Get-CimInstance Win32_Process -Filter "Name='cloudflared.exe'" -ErrorAction SilentlyContinue)
} catch { }

if ($IsMain -and $existing.Count -gt 0 -and -not $ReplaceExisting) {
    Write-Log ("tunnel: " + $existing.Count + " cloudflared process(es) already running, keeping them")
} else {
    if ($Cloudflared -and (Test-Path $Cloudflared)) {
        $arguments = @(
            'tunnel',
            '--url', ('http://127.0.0.1:' + $Port),
            '--logfile', $TunnelLog,
            '--loglevel', 'info'
        )
        # A fixed metrics port makes cloudflared exit when the port is taken,
        # so only the self-test pins it; production uses the default range.
        if (-not $IsMain) { $arguments += @('--metrics', ('127.0.0.1:' + $MetricsPort)) }

        # Rotate the log first so the address read back can only belong to
        # the tunnel started here.
        $logFull = Join-Path $Root $TunnelLog
        if (Test-Path $logFull) {
            try { Move-Item -Path $logFull -Destination ($logFull + '.old') -Force } catch { }
        }
        try {
            Start-Process -FilePath $Cloudflared `
                -ArgumentList $arguments `
                -WorkingDirectory $Root `
                -WindowStyle Hidden `
                -RedirectStandardOutput (Join-Path $Root $TunnelOut) `
                -RedirectStandardError (Join-Path $Root $TunnelErr) | Out-Null
            $TunnelStarted = $true
            Write-Log ("tunnel: started cloudflared (" + $Cloudflared + ") for port " + $Port)
        } catch {
            Write-Log ("tunnel: start failed: " + $_.Exception.Message)
        }
    } else {
        Write-Log 'tunnel: cloudflared.exe not found'
    }
}

# ---------------------------------------------------------------- URL
$PublicUrl = $null

if ($TunnelStarted) {
    # Only the address this run created counts; an older tunnel that is still
    # up would otherwise answer first and hide the new one.
    $fresh = $null
    for ($i = 0; $i -lt 45; $i++) {
        $fresh = Get-UrlFromLogs
        if ($fresh) { break }
        Start-Sleep -Seconds 2
    }
    if ($fresh) {
        for ($i = 0; $i -lt 30; $i++) {
            if (Test-HealthUrl $fresh) { $PublicUrl = $fresh.TrimEnd('/'); break }
            Start-Sleep -Seconds 3
        }
        if (-not $PublicUrl) { Write-Log ('url: new tunnel ' + $fresh + ' never answered /health') }
    } else {
        Write-Log 'url: no address appeared in the tunnel log'
    }
}

if (-not $PublicUrl) {
    $Deadline = (Get-Date).AddSeconds(60)
    $Seen = New-Object System.Collections.ArrayList
    while (-not $PublicUrl -and (Get-Date) -lt $Deadline) {
        $candidates = New-Object System.Collections.ArrayList
        $metricUrl = Get-UrlFromMetrics $MetricsPort
        if ($metricUrl) { [void]$candidates.Add($metricUrl) }
        $logUrl = Get-UrlFromLogs
        if ($logUrl) { [void]$candidates.Add($logUrl) }
        if (Test-Path $UrlPath) {
            try {
                $saved = (Get-Content -Raw -Path $UrlPath).Trim()
                if ($saved) { [void]$candidates.Add($saved) }
            } catch { }
        }
        foreach ($candidate in $candidates) {
            if (-not $Seen.Contains($candidate)) { [void]$Seen.Add($candidate) }
            if (Test-HealthUrl $candidate) { $PublicUrl = $candidate.TrimEnd('/'); break }
        }
        if (-not $PublicUrl) { Start-Sleep -Seconds 4 }
    }
    if (-not $PublicUrl) {
        Write-Log ('url: no reachable tunnel URL (tried: ' + ($Seen -join ', ') + ')')
        return
    }
}

Save-Url $PublicUrl
Write-Log ("url: " + $PublicUrl + " answered /health 200")

# ---------------------------------------------------------------- report
$HostName = Resolve-HostName
$Now = Get-Date
$ShouldReport = $true

if (Test-Path $StatePath) {
    try {
        $state = Get-Content -Raw -Path $StatePath | ConvertFrom-Json
        $lastUrl = [string]$state.url
        $lastAt = [datetime]::MinValue
        $parsed = [datetime]::TryParse([string]$state.reported_at, [ref]$lastAt)
        if ($lastUrl -eq $PublicUrl -and $parsed -and (($Now - $lastAt).TotalMinutes -lt 30)) {
            $ShouldReport = $false
        }
    } catch { }
}

if (-not $NtfyTopic) {
    Write-Log 'report: no ntfy topic configured, skipping'
    return
}

if (-not $ShouldReport) {
    Write-Log 'report: same URL reported less than 30 minutes ago, skipping'
    return
}

$message = "host: $HostName`nport: $Port`ntime: " + $Now.ToString('yyyy-MM-dd HH:mm:ss') + " KST`nurl: $PublicUrl`n"
$sent = $false
for ($attempt = 1; $attempt -le 3; $attempt++) {
    try {
        Invoke-RestMethod -Uri ($NtfyServer + '/' + $NtfyTopic) `
            -Method Post `
            -Body $message `
            -ContentType 'text/plain; charset=utf-8' `
            -Headers @{ Title = ('pickle-home-server ' + $HostName); Tags = 'computer' } `
            -TimeoutSec 20 | Out-Null
        $sent = $true
        break
    } catch {
        Write-Log ("report: attempt " + $attempt + " failed: " + $_.Exception.Message)
        Start-Sleep -Seconds 15
    }
}

if ($sent) {
    Write-Log ("report: posted URL of " + $HostName + " to ntfy")
    try {
        @{ url = $PublicUrl; reported_at = $Now.ToString('o'); host = $HostName; port = $Port } |
            ConvertTo-Json -Compress |
            Set-Content -Path $StatePath -Encoding UTF8
    } catch { }
} else {
    Write-Log 'report: gave up posting to ntfy'
}
