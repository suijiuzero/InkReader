param([switch]$Quiet)
$ErrorActionPreference = 'Stop'
$pythonPath = $null
if (Test-Path -LiteralPath 'E:\python\python.exe') { $pythonPath = 'E:\python\python.exe' }
if (-not $pythonPath) {
    $pythonCommand = Get-Command pythonw.exe,python.exe -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($pythonCommand) { $pythonPath = $pythonCommand.Source }
}
if (-not $pythonPath) { throw 'Please install Python 3.10 or newer.' }
$runtimeDir = Join-Path $PSScriptRoot '.runtime'
if (-not (Test-Path -LiteralPath $runtimeDir)) { New-Item -ItemType Directory -Path $runtimeDir | Out-Null }
$stdoutLog = Join-Path $runtimeDir 'bridge-stdout.log'
$stderrLog = Join-Path $runtimeDir 'bridge-stderr.log'
$portFile = Join-Path $runtimeDir 'port'

function Test-VoicePort([int]$p) {
    if ($p -le 0 -or $p -gt 65535) { return $false }
    try {
        $configPath = Join-Path $runtimeDir 'config.json'
        if (-not (Test-Path -LiteralPath $configPath)) { return $false }
        $config = Get-Content -LiteralPath $configPath -Raw | ConvertFrom-Json
        if (-not $config.key -or -not $config.id) { return $false }
        $health = Invoke-RestMethod -Uri "http://127.0.0.1:$p/v1/health" -Headers @{Authorization = "Bearer $($config.key)"} -TimeoutSec 1
        return $health.service -ceq 'INKREADER_VOICE_V1' -and $health.id -ceq $config.id
    } catch {
        return $false
    }
}

$activePort = 0
if (Test-Path -LiteralPath $portFile) {
    $raw = (Get-Content -LiteralPath $portFile -Raw -ErrorAction SilentlyContinue)
    if ($raw -and [int]::TryParse($raw.Trim(), [ref]$activePort) -and (Test-VoicePort $activePort)) {
        if (-not $Quiet) { Start-Process "http://127.0.0.1:$activePort/" }
        exit 0
    }
}
if (Test-VoicePort 37262) {
    $activePort = 37262
} else {
    if (Test-Path -LiteralPath $portFile) { Remove-Item -LiteralPath $portFile -Force -ErrorAction SilentlyContinue }
    $proc = Start-Process -FilePath $pythonPath -ArgumentList ('"' + (Join-Path $PSScriptRoot 'bridge.py') + '"') -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -RedirectStandardOutput $stdoutLog -RedirectStandardError $stderrLog -PassThru
    $deadline = (Get-Date).AddSeconds(10)
    $ready = $false
    while ((Get-Date) -lt $deadline) {
        if ($proc.HasExited) { break }
        Start-Sleep -Milliseconds 200
        if (Test-Path -LiteralPath $portFile) {
            $raw = (Get-Content -LiteralPath $portFile -Raw -ErrorAction SilentlyContinue)
            if ($raw -and [int]::TryParse($raw.Trim(), [ref]$activePort) -and (Test-VoicePort $activePort)) {
                $ready = $true
                break
            }
        }
    }
    if (-not $ready) {
        $err = if (Test-Path -LiteralPath $stderrLog) { Get-Content -LiteralPath $stderrLog -Raw } else { '' }
        throw ("Voice bridge failed to start. " + $err)
    }
}
if (-not $Quiet) { Start-Process "http://127.0.0.1:$activePort/" }
