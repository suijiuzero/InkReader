$ErrorActionPreference = 'Stop'
$utf8 = New-Object System.Text.UTF8Encoding($false)
[Console]::InputEncoding = $utf8
[Console]::OutputEncoding = $utf8
$voice = New-Object -ComObject SAPI.SpVoice
$tokens = $voice.GetVoices()
$local = $null
$japanese = $null
$nanami = $null
$male = $null
$female = $null
for ($i = 0; $i -lt $tokens.Count; $i++) {
    $candidate = $tokens.Item($i)
    if ($candidate.Id.EndsWith('\Local-Yunxi')) { $male = $candidate }
    if ($candidate.Id.EndsWith('\TTS_MS_ZH-CN_HUIHUI_11.0')) { $female = $candidate }
    if ($candidate.Id.EndsWith('\Local-Xiaoxiao')) { $local = $candidate }
    if ($candidate.Id.EndsWith('\Local-Nanami')) { $japanese = $candidate; $nanami = $candidate }
}
if ($null -eq $local) { throw 'Local Xiaoxiao voice not installed' }
if ($null -eq $japanese) {
    for ($i = 0; $i -lt $tokens.Count; $i++) {
        $candidate = $tokens.Item($i)
        if ($candidate.Id -match '\\(?:Local-|TTS_MS_)' -and
            (($candidate.GetAttribute('Language') -split ';') -contains '411')) { $japanese = $candidate; break }
    }
}
$languages = @('zh-CN','en-US')
if ($null -ne $japanese) { $languages += 'ja-JP' }
$models = @('auto','xiaoxiao')
if ($null -ne $nanami) { $models += 'nanami' }
$audioDir = Join-Path $PSScriptRoot '.runtime\audio'
[IO.Directory]::CreateDirectory($audioDir) | Out-Null
while ($null -ne ($line = [Console]::ReadLine())) {
    $path = Join-Path $audioDir (([Guid]::NewGuid().ToString('N')) + '.wav')
    $stream = $null
    $failure = 'request_invalid'
    try {
        $request = $line | ConvertFrom-Json
        $selected = $local
        $name = 'Xiaoxiao'
        $source = 'pc_xiaoxiao'
        $failure = 'sapi_select_failed'
        if ($request.model -eq 'three_male' -or $request.model -eq 'three_female') {
            $selected = if ($request.model -eq 'three_male') { $male } else { $female }
            if ($null -eq $selected) { throw 'Dialogue voice unavailable' }
            $name = $selected.GetDescription()
            $source = if ($request.model -eq 'three_male') { 'pc_system_male' } else { 'pc_system_female' }
        } elseif ($request.model -eq 'nanami') {
            if ($null -eq $nanami) { throw 'Local Nanami voice not installed' }
            $selected = $nanami
            $name = $nanami.GetDescription()
            $source = 'pc_nanami'
        } elseif ($request.model -ne 'xiaoxiao' -and ($request.language -eq 'ja-JP' -or $request.text -match '[\u3041-\u3096\u309d\u309e\u30a1-\u30fa\u30fd\u30fe\uff66-\uff9d]')) {
            if ($null -eq $japanese) { throw 'Local Japanese voice not installed' }
            $selected = $japanese
            $name = $japanese.GetDescription()
            $source = if ($null -ne $nanami -and $japanese.Id -eq $nanami.Id) { 'pc_nanami' } else { 'pc_system_ja' }
        }
        $voice.Voice = $selected
        $failure = 'sapi_output_failed'
        $stream = New-Object -ComObject SAPI.SpFileStream
        $stream.Open($path, 3, $false)
        $voice.AudioOutputStream = $stream
        $voice.Rate = [int][Math]::Round([Math]::Log([double]$request.rate, 2) * 5)
        $pitch = [int][Math]::Round([Math]::Log([double]$request.pitch, 2) * 10)
        # Non-speaking XML 1.0 forbidden controls occasionally occur in imported text.
        # Preserve all printable characters and legal whitespace; replace only these controls.
        $safeText = ([string]$request.text) -replace '[\x00-\x08\x0B\x0C\x0E-\x1F]', ' '
        $escaped = [Security.SecurityElement]::Escape($safeText)
        # Only our escaped text enters SAPI XML. Book markup is never evaluated.
        $xml = '<pitch absmiddle="' + $pitch + '">' + $escaped + '</pitch>'
        $failure = 'sapi_speak_failed'
        $voice.Speak($xml, 8) | Out-Null
        $stream.Close()
        $stream = $null
        $failure = 'sapi_read_failed'
        $encoded = [Convert]::ToBase64String([IO.File]::ReadAllBytes($path))
        [Console]::WriteLine((@{ok=$true; audio=$encoded; voice=$name; source=$source; languages=$languages; models=$models; three_voice=($null -ne $male -and $null -ne $female)} | ConvertTo-Json -Compress))
    } catch {
        [Console]::WriteLine((@{ok=$false; error=$failure; hresult=[int]$_.Exception.HResult} | ConvertTo-Json -Compress))
    } finally {
        if ($null -ne $stream) { try { $stream.Close() } catch {} }
        if ([IO.File]::Exists($path)) { [IO.File]::Delete($path) }
    }
}
