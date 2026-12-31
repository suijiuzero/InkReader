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
$requiredVoiceProfileVersion = 3
$requiredDialogueRulesVersion = 2
$requiredTextStudioVersion = 1
$requiredNetworkDiscoveryVersion = 2
$requiredPlaybackReportVersion = 1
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

function Get-VoiceHealth([int]$p) {
    if ($p -le 0 -or $p -gt 65535) { return $null }
    try {
        $config = Get-VoiceConfig
        if (-not $config.key -or -not $config.id) { return $null }
        $response = Invoke-RestMethod -Uri "http://127.0.0.1:$p/v1/health" -Headers @{Authorization = "Bearer $($config.key)"} -TimeoutSec 2
        if ($response.service -ceq 'INKREADER_VOICE_V1' -and $response.id -ceq $config.id) { return $response }
    } catch {}
    return $null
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
    if (-not (Get-VoiceHealth $p)) { return $null }
    $ownerId = Get-VoicePortOwner $p
    if (-not $ownerId) { return $null }
    try {
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$ownerId" -ErrorAction Stop
        if (Test-ExactScriptProcess $proc $bridgePath '^pythonw?\.exe$') { return $proc }
    } catch {}
    return $null
}

function Test-VoiceIdle($proc, [int]$p) {
    $ownerId = [int]$proc.ProcessId
    # The legacy API cannot drain. Never kill it while a playback socket or
    # a non-SAPI child (neural worker, resource probe, etc.) is still active.
    try {
        $connections = @(Get-NetTCPConnection -LocalPort $p -OwningProcess $ownerId -ErrorAction Stop | Where-Object { $_.State -in @('Established','SynReceived','CloseWait') })
    } catch {
        $pattern = '^\s*TCP\s+\S+:' + $p + '\s+\S+\s+(ESTABLISHED|SYN_RECEIVED|CLOSE_WAIT)\s+' + $ownerId + '\s*$'
        $connections = @(& netstat.exe -ano -p TCP | Where-Object { $_ -match $pattern })
    }
    if ($connections.Count -gt 0) { return $false }
    try {
        $children = @(Get-CimInstance Win32_Process -Filter "ParentProcessId=$ownerId" -ErrorAction Stop)
        foreach ($child in $children) {
            if (-not (Test-PersistentOwnedHelper $child) -and -not (Test-ConsoleHost $child)) { return $false }
        }
        return $true
    } catch { return $false }
}

function Stop-IdleLegacyVoice([int]$p) {
    $proc = Get-ExactLegacyOwner $p
    if (-not $proc) { throw 'Refusing to stop an unverified process. Close the original voice server manually, then retry.' }
    $ownerId = [int]$proc.ProcessId
    $deadline = (Get-Date).AddSeconds(30)
    $consecutive = 0
    do {
        $fresh = Get-ExactLegacyOwner $p
        if (-not $fresh -or $fresh.ProcessId -ne $ownerId -or $fresh.CreationDate -ne $proc.CreationDate) {
            throw 'Voice endpoint changed while waiting. Please retry.'
        }
        if ($fresh -and (Test-VoiceIdle $fresh $p)) { $consecutive++ } else { $consecutive = 0 }
        if ($consecutive -ge 3) { break }
        Start-Sleep -Milliseconds 400
    } while ((Get-Date) -lt $deadline)
    if ($consecutive -lt 3) { return $false }
    $helpers = @(Get-CimInstance Win32_Process -Filter "ParentProcessId=$ownerId" -ErrorAction Stop | Where-Object { Test-PersistentOwnedHelper $_ })
    # Refuse PID reuse or a newly active session immediately before stopping.
    $fresh = Get-ExactLegacyOwner $p
    if (-not $fresh -or $fresh.ProcessId -ne $ownerId -or $fresh.CreationDate -ne $proc.CreationDate -or -not (Test-VoiceIdle $fresh $p)) { return $false }
    Stop-Process -Id $ownerId -ErrorAction Stop
    # stdin EOF normally lets SAPI exit itself. Only clean up a still-live
    # verified direct child of this exact legacy bridge.
    Start-Sleep -Milliseconds 1200
    foreach ($child in $helpers) {
        $childId = [int]$child.ProcessId
        $live = Get-CimInstance Win32_Process -Filter "ProcessId=$childId" -ErrorAction SilentlyContinue
        if ($live -and $live.CreationDate -eq $child.CreationDate -and $live.ParentProcessId -eq $ownerId -and (Test-PersistentOwnedHelper $live)) {
            Stop-Process -Id $childId -ErrorAction SilentlyContinue
        }
    }
    $deadline = (Get-Date).AddSeconds(8)
    while ((Get-Date) -lt $deadline -and (Get-VoicePortOwner $p)) { Start-Sleep -Milliseconds 200 }
    if (Get-VoicePortOwner $p) { throw 'Legacy voice listener did not release its port. Please retry.' }
    return $true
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
    # A browser-managed old release has a graceful local exit API. Unlike the
    # older bridge, an established watch socket is healthy and not playback.
    $owner = Get-ExactLegacyOwner $p
    if (-not $owner) {
        if (-not (Get-VoicePortOwner $p)) { return $true }
        throw 'Refusing to update an unverified voice process.'
    }
    $deadline = (Get-Date).AddSeconds(35)
    $stable = 0
    $prior = ''
    do {
        try {
            $status = Invoke-RestMethod -Uri "http://127.0.0.1:$p/local/status" -TimeoutSec 2
            if ($status.console.closing -and [int]$status.console.tabs -eq 0) {
                return Wait-OriginalVoiceExit $owner $p
            }
            $fresh = Get-ExactLegacyOwner $p
            if (-not $fresh) {
                if (-not (Get-VoicePortOwner $p)) { return Wait-OriginalVoiceExit $owner $p }
                return $false
            }
            if ($fresh.ProcessId -ne $owner.ProcessId -or $fresh.CreationDate -ne $owner.CreationDate) { return $false }
            $busy = ([int]$status.playback.active -gt 0)
            foreach ($name in @('qwen','cosy')) {
                $engine = $status.engines.$name
                if ($engine.running -or $engine.status -in @('running','preparing')) { $busy = $true }
            }
            $signature = "$($status.playback.neural):$($status.playback.system):$($status.playback.fallback):$($status.playback.failed)"
            if (-not $busy -and $signature -eq $prior) { $stable++ } else { $stable = 0 }
            $prior = $signature
            if ($stable -ge 6) { break }
        } catch {
            if (-not (Get-VoicePortOwner $p)) { return Wait-OriginalVoiceExit $owner $p }
            return $false
        }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    if ($stable -lt 6) { return $false }
    # Register a short-lived authenticated local control session then request
    # normal shutdown, which drains owned workers and releases its lease.
    # The page token remains in local memory and is never printed.
    $config = Get-VoiceConfig
    $health = Get-VoiceHealth $p
    $fresh = Get-ExactLegacyOwner $p
    if (-not $health -or -not $config.key -or ([int]$health.voiceProfileVersion -ge $requiredVoiceProfileVersion -and [int]$health.dialogueRulesVersion -ge $requiredDialogueRulesVersion -and [int]$health.textStudioVersion -ge $requiredTextStudioVersion -and [int]$health.networkDiscoveryVersion -ge $requiredNetworkDiscoveryVersion -and [int]$health.playbackReportVersion -ge $requiredPlaybackReportVersion) -or -not $fresh -or
        $fresh.ProcessId -ne $owner.ProcessId -or $fresh.CreationDate -ne $owner.CreationDate) { return $false }
    $latest = Invoke-RestMethod -Uri "http://127.0.0.1:$p/local/status" -TimeoutSec 2
    if ([int]$latest.playback.active -gt 0 -or $latest.engines.qwen.running -or $latest.engines.cosy.running) { return $false }
    $page = (Invoke-WebRequest -Uri "http://127.0.0.1:$p/" -UseBasicParsing -TimeoutSec 3).Content
    $match = [regex]::Match($page,'name="csrf"\s+value="([A-Za-z0-9_-]{32,80})"')
    if (-not $match.Success) { return $false }
    $header = @{ 'X-InkReader-Console' = $match.Groups[1].Value }
    $body = @{ session = [Guid]::NewGuid().ToString('N') } | ConvertTo-Json -Compress
    $requested = $false
    try {
        $null = Invoke-RestMethod -Uri "http://127.0.0.1:$p/local/console/pulse" -Method Post -Headers $header -ContentType 'application/json' -Body $body -TimeoutSec 3
        $null = Invoke-RestMethod -Uri "http://127.0.0.1:$p/local/console/exit" -Method Post -Headers $header -ContentType 'application/json' -Body $body -TimeoutSec 3
        $requested = $true
    } finally {
        if (-not $requested) {
            try { $null = Invoke-RestMethod -Uri "http://127.0.0.1:$p/local/console/leave" -Method Post -Headers $header -ContentType 'application/json' -Body $body -TimeoutSec 2 } catch {}
        }
    }
    if (Wait-OriginalVoiceExit $owner $p) { return $true }
    throw 'InkReader is still finishing its own workers. Retry after shutdown.'
}

function Claim-VoiceConsole([int]$p) {
    $config = Get-VoiceConfig
    if (-not $config.key) { throw 'Voice pairing configuration could not be read.' }
    $result = Invoke-RestMethod -Uri "http://127.0.0.1:$p/local/console/claim" -Method Post -Headers @{ Authorization = "Bearer $($config.key)" } -ContentType 'application/json' -Body '{}' -TimeoutSec 3
    # Claim authorizes only this local launcher. Browser tabs establish their own leases.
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
    if ($health -and (-not $health.consoleLifecycle -or [int]$health.voiceProfileVersion -lt $requiredVoiceProfileVersion -or [int]$health.dialogueRulesVersion -lt $requiredDialogueRulesVersion -or [int]$health.textStudioVersion -lt $requiredTextStudioVersion -or [int]$health.networkDiscoveryVersion -lt $requiredNetworkDiscoveryVersion -or [int]$health.playbackReportVersion -lt $requiredPlaybackReportVersion)) {
        if (-not $Quiet) { Write-Host 'Updating the old InkReader voice service. Waiting for any active request to finish...' }
        $updated = if ($health.consoleLifecycle) { Stop-IdleManagedVoice $activePort } else { Stop-IdleLegacyVoice $activePort }
        if (-not $updated) {
            if ($Quiet) { return }
            throw 'InkReader voice is still synthesizing. Pause listening and retry the same launcher.'
        }
        $preferredPort = $activePort
        $activePort = 0
        $health = $null
    }
    if (-not $health) {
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
                    if ($response -and $response.consoleLifecycle -and [int]$response.voiceProfileVersion -ge $requiredVoiceProfileVersion -and [int]$response.dialogueRulesVersion -ge $requiredDialogueRulesVersion -and [int]$response.textStudioVersion -ge $requiredTextStudioVersion -and [int]$response.networkDiscoveryVersion -ge $requiredNetworkDiscoveryVersion -and [int]$response.playbackReportVersion -ge $requiredPlaybackReportVersion) { $activePort = $candidate; $health = $response; break }
                }
            }
        }
        if (-not $health) { throw 'InkReader voice failed to start the updated console. See the local bridge logs.' }
    }
    if (-not $Quiet) {
        Claim-VoiceConsole $activePort
        $consoleUrl = "http://127.0.0.1:$activePort/"
        if ($Studio) { $consoleUrl += "#studio" }
        Start-Process $consoleUrl
    }
} finally {
    if ($locked) { $lock.ReleaseMutex() }
    $lock.Dispose()
}
