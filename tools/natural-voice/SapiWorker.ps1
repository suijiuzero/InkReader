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
while ($null -ne ($line = [Console]::ReadLine())) {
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
        # Keep speech entirely in memory, including when the worker is preempted.
        $stream = New-Object -ComObject SAPI.SpMemoryStream
        $format = New-Object -ComObject SAPI.SpAudioFormat
        $format.Type = 22  # SAFT22kHz16BitMono
        $stream.Format = $format
        $voice.AllowAudioOutputFormatChangesOnNextSet = $false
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
        $failure = 'sapi_read_failed'
        [byte[]]$pcm = $stream.GetData()
        # A page edge or sentence splitter can leave just a quote or ellipsis.
        # SAPI intentionally emits no samples for this input. Keep the original
        # cursor/offset and render an 80-ms pause, never mask empty spoken text.
        if ($pcm.Length -eq 0 -and $safeText -match '^[\p{P}\p{Z}\s]+$') {
            $pcm = [byte[]]::new(3528)  # 22050 Hz, mono 16-bit, 80 ms
        }
        if ($pcm.Length -eq 0 -or $pcm.Length % 2 -ne 0) { throw 'Invalid PCM' }
        $buffer = [IO.MemoryStream]::new()
        $writer = [IO.BinaryWriter]::new($buffer)
        try {
            $writer.Write([Text.Encoding]::ASCII.GetBytes('RIFF'))
            $writer.Write([int](36 + $pcm.Length))
            $writer.Write([Text.Encoding]::ASCII.GetBytes('WAVEfmt '))
            $writer.Write([int]16)
            $writer.Write([int16]1)
            $writer.Write([int16]1)
            $writer.Write([int]22050)
            $writer.Write([int]44100)
            $writer.Write([int16]2)
            $writer.Write([int16]16)
            $writer.Write([Text.Encoding]::ASCII.GetBytes('data'))
            $writer.Write([int]$pcm.Length)
            $writer.Write($pcm)
            $writer.Flush()
            $encoded = [Convert]::ToBase64String($buffer.ToArray())
        } finally { $writer.Dispose(); $buffer.Dispose() }
        [Console]::WriteLine((@{ok=$true; audio=$encoded; voice=$name; source=$source; languages=$languages; models=$models; three_voice=($null -ne $male -and $null -ne $female)} | ConvertTo-Json -Compress))
    } catch {
        [Console]::WriteLine((@{ok=$false; error=$failure; hresult=[int]$_.Exception.HResult} | ConvertTo-Json -Compress))
    } finally {
        if ($null -ne $stream) { [void][Runtime.InteropServices.Marshal]::ReleaseComObject($stream) }
        $pcm = $null
        $encoded = $null
    }
}
