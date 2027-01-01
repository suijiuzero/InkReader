param([switch]$Quiet,[switch]$Studio)
$ErrorActionPreference = 'Stop'
$bridgePath = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot 'bridge.py'))
$sapiPath = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot 'SapiWorker.ps1'))
$evidencePath = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot 'local_evidence.py'))
$runtimeDir = Join-Path $PSScriptRoot '.runtime'
$configPath = Join-Path $runtimeDir 'config.json'
$portFile = Join-Path $runtimeDir 'port'
$stdoutLog = Join-Path $runtimeDir 'bridge-stdout.log'
$stderrLog = Join-Path $runtimeDir 'bridge-stderr.log'
$pythonPath = $null
# Optional interpreter preference is stored only in local configuration.
$optionalRuntime = Join-Path $runtimeDir 'optional-runtime.json'
if (Test-Path -LiteralPath $optionalRuntime -PathType Leaf) {
    try {
        $localOptions = Get-Content -LiteralPath $optionalRuntime -Raw | ConvertFrom-Json
        $candidatePython = [string]$localOptions.python_exe
        if ($candidatePython -and [IO.Path]::IsPathRooted($candidatePython) -and (Test-Path -LiteralPath $candidatePython -PathType Leaf)) { $pythonPath = $candidatePython }
    } catch {}
}
if (-not $pythonPath) {
    $pythonCommand = Get-Command pythonw.exe,python.exe -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($pythonCommand) { $pythonPath = $pythonCommand.Source }
}
if (-not $pythonPath) { throw 'Please install Python 3.10 or newer.' }
if (-not (Test-Path -LiteralPath $runtimeDir)) { New-Item -ItemType Directory -Path $runtimeDir | Out-Null }

function Get-VoiceConfig {
    if (-not (Test-Path -LiteralPath $configPath)) { return $null }
    try { return Get-Content -LiteralPath $configPath -Raw | ConvertFrom-Json } catch { return $null }
}

function Get-LauncherSignature([string]$secret,[string]$message) {
    $mac = [Security.Cryptography.HMACSHA256]::new([Text.Encoding]::ASCII.GetBytes($secret))
    try {
        return [BitConverter]::ToString($mac.ComputeHash([Text.Encoding]::ASCII.GetBytes($message))).Replace('-','').ToLowerInvariant()
    } finally { $mac.Dispose() }
}

function Get-VoiceHealth([int]$p) {
    if ($p -le 0 -or $p -gt 65535) { return $null }
    try {
        $config = Get-VoiceConfig
        if ($config.id -cnotmatch '^[a-f0-9]{32}$') { return $null }
        $ownerFile = Join-Path $env:LOCALAPPDATA "InkReaderVoice\$($config.id)-$p.owner"
        if (-not (Test-Path -LiteralPath $ownerFile -PathType Leaf)) { return $null }
        $secret = [IO.File]::ReadAllText($ownerFile)
        if ($secret -cnotmatch '^[a-f0-9]{64}$') { return $null }
        $nonce = [Guid]::NewGuid().ToString('N')
        $response = Invoke-RestMethod -Uri "http://127.0.0.1:$p/local/launcher?nonce=$nonce" -MaximumRedirection 0 -TimeoutSec 2
        if ($response.service -isnot [string] -or $response.id -isnot [string] -or
            $response.challenge -isnot [string] -or $response.proof -isnot [string] -or
            $response.service -cne 'INKREADER_VOICE_V1' -or $response.id -cne $config.id -or
            $response.challenge -cnotmatch '^[a-f0-9]{48}$' -or $response.proof -cnotmatch '^[a-f0-9]{64}$') { return $null }
        $expected = Get-LauncherSignature $secret ("owner-v1:{0}:{1}:{2}:{3}" -f $config.id,$p,$nonce,$response.challenge)
        if ($response.proof -cne $expected) { return $null }
        $signature = Get-LauncherSignature $secret ("open-v1:" + $response.challenge)
        return [pscustomobject]@{ Ticket = "$($response.challenge).$signature" }
    } catch { return $null }
}

function Get-VoicePortOwner([int]$p) {
    # Only the process which actually owns the authenticated listening socket.
    try {
        $owners = @(Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction Stop | Select-Object -ExpandProperty OwningProcess -Unique)
    } catch {
        $pattern = '^\s*TCP\s+\S+:' + $p + '\s+\S+\s+LISTENING\s+(\d+)\s*$'
        $owners = @(& netstat.exe -ano -p TCP | ForEach-Object { if ($_ -match $pattern) { [int]$Matches[1] } } | Sort-Object -Unique)
    }
    if ($owners.Count -ne 1) { return $null }
    return [int]$owners[0]
}

function Test-ExactScriptProcess($proc, [string]$path, [string]$exePattern) {
    if ($null -eq $proc -or $proc.Name -notmatch $exePattern) { return $false }
    $pattern = '(?i)(?:^|\s)"?' + [regex]::Escape($path) + '"?(?=\s|$)'
    return [bool]($proc.CommandLine -match $pattern)
}

function Test-PersistentOwnedHelper($proc) {
    if (Test-ExactScriptProcess $proc $sapiPath '^powershell(?:_ise)?\.exe$') { return $true }
    return ((Test-ExactScriptProcess $proc $evidencePath '^pythonw?\.exe$') -and $proc.CommandLine -match '(?:^|\s)--worker(?:\s|$)')
}
function Test-ConsoleHost($proc) {
    return ($proc.Name -ieq 'conhost.exe' -and $proc.ExecutablePath -ieq (Join-Path $env:SystemRoot 'System32\conhost.exe'))
}

function Get-ExactLegacyOwner([int]$p) {
    $ownerId = Get-VoicePortOwner $p
    if (-not $ownerId) { return $null }
    try {
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$ownerId" -ErrorAction Stop
        if (Test-ExactScriptProcess $proc $bridgePath '^pythonw?\.exe$') { return $proc }
    } catch {}
    return $null
}

function Wait-OriginalVoiceExit($owner, [int]$p) {
    # Reopening during the browser's ten-second close grace is normal.
    # Wait for the existing bridge (and its graceful worker cleanup), not for
    # an arbitrary browser process. A different listener is never stopped.
    $deadline = (Get-Date).AddSeconds(40)
    do {
        $live = if ($owner) { Get-CimInstance Win32_Process -Filter "ProcessId=$($owner.ProcessId)" -ErrorAction SilentlyContinue } else { $null }
        $same = $live -and $owner -and $live.CreationDate -eq $owner.CreationDate
        if (-not $same -and -not (Get-VoicePortOwner $p)) { return $true }
        Start-Sleep -Milliseconds 300
    } while ((Get-Date) -lt $deadline)
    return $false
}

function Stop-IdleManagedVoice([int]$p) {
    # Older releases cannot atomically drain both studio jobs and playback.
    # Only wait for a shutdown the owner already requested. Never claim or kill.
    $owner = Get-ExactLegacyOwner $p
    if (-not $owner) { return $false }
    try {
        $status = Invoke-RestMethod -Uri "http://127.0.0.1:$p/local/status" -MaximumRedirection 0 -TimeoutSec 2
        if ($status.studio.active -or [int]$status.playback.active -gt 0) { return $false }
        if ($status.console.closing -and [int]$status.console.tabs -eq 0) {
            return Wait-OriginalVoiceExit $owner $p
        }
    } catch {}
    return $false
}

# Serialize simultaneous double-clicks; neither launcher may stop/start the
# bridge while another is establishing its authenticated listener.
$lock = [System.Threading.Mutex]::new($false, 'Local\InkReaderVoiceLauncherV2')
$locked = $false
try {
    try { $locked = $lock.WaitOne(45000) } catch [Threading.AbandonedMutexException] { $locked = $true }
    if (-not $locked) { throw 'Another InkReader voice launcher is still working; please retry.' }
    $preferredPort = 37262
    if (Test-Path -LiteralPath $portFile) {
        $raw = (Get-Content -LiteralPath $portFile -Raw -ErrorAction SilentlyContinue)
        $candidate = 0
        if ($raw -and [int]::TryParse($raw.Trim(), [ref]$candidate) -and $candidate -gt 0 -and $candidate -le 65535) { $preferredPort = $candidate }
    }
    $activePort = 0
    $health = $null
    foreach ($candidate in @($preferredPort,37262,18762,28762,8762) | Select-Object -Unique) {
        $response = Get-VoiceHealth $candidate
        if ($response) { $activePort = $candidate; $health = $response; break }
    }
    if (-not $health) {
        # Do not start a second writer on the same runtime while an old bridge lives.
        $existing = @(Get-CimInstance Win32_Process -Filter "Name='python.exe' OR Name='pythonw.exe'" -ErrorAction Stop |
            Where-Object { Test-ExactScriptProcess $_ $bridgePath '^pythonw?\.exe$' })
        if ($existing.Count -gt 0 -and -not (Stop-IdleManagedVoice $preferredPort)) {
            if ($Quiet) { return }
            throw 'An earlier InkReader voice service is active. Finish studio jobs and listening, close the old service, then reopen this launcher.'
        }
        # Keep the existing config and port file. The updated bridge tries the
        # same port first; no separate app or pairing key is created.
        $argsLine = '"' + $bridgePath + '" --port ' + $preferredPort
        $proc = Start-Process -FilePath $pythonPath -ArgumentList $argsLine -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -RedirectStandardOutput $stdoutLog -RedirectStandardError $stderrLog -PassThru
        $deadline = (Get-Date).AddSeconds(25)
        while ((Get-Date) -lt $deadline -and -not $proc.HasExited) {
            Start-Sleep -Milliseconds 250
            if (Test-Path -LiteralPath $portFile) {
                $raw = (Get-Content -LiteralPath $portFile -Raw -ErrorAction SilentlyContinue)
                $candidate = 0
                if ($raw -and [int]::TryParse($raw.Trim(), [ref]$candidate)) {
                    $response = Get-VoiceHealth $candidate
                    if ($response) { $activePort = $candidate; $health = $response; break }
                }
            }
        }
        if (-not $health) { throw 'InkReader voice failed to start the updated console. See the local bridge logs.' }
    }
    if (-not $Quiet) {
        $consoleUrl = "http://127.0.0.1:$activePort/#launch=$($health.Ticket)"
        if ($Studio) { $consoleUrl += "&studio=1" }
        Start-Process $consoleUrl
    }
} finally {
    if ($locked) { $lock.ReleaseMutex() }
    $lock.Dispose()
}
