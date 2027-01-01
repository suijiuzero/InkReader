package com.inkreader.tts

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.media.MediaPlayer
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import com.inkreader.InkApp
import com.inkreader.MainActivity
import com.inkreader.R
import com.inkreader.data.model.Chapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import com.inkreader.data.repo.BookRepository.PlaybackEdit
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.widget.Toast
import java.io.File
import java.util.Locale

/**
 * 朗读服务：持有 TextToSpeech 引擎，逐句朗读并广播当前句区间，
 * UI 据此做高亮跟随与自动翻页。前台运行 + MediaSession，
 * 因此支持后台朗读、通知栏控制与耳机线控。
 */
class TtsService : Service(), TextToSpeech.OnInitListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, error ->
            Toast.makeText(this, error.localizedMessage ?: getString(R.string.action_unknown_error), Toast.LENGTH_LONG).show()
            stopEverything()
        })

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaSession: MediaSessionCompat? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var sleepJob: Job? = null
    private var tickJob: Job? = null

    private var bookId = 0L
    private var bookTitle = ""
    private var chapters: List<Chapter> = emptyList()
    private var bookProgress = SpeechBookProgress(0) { 0 }
    private var chapterPos = 0
    private var text = ""
    private var readTextLength = 0
    private var chapterLanguage = "zh-CN"
    private var phoneLanguage: String? = null
    private var sentences: List<IntRange> = emptyList()
    private var baseSentences: List<IntRange> = emptyList()
    private val pageBoundariesByChapter = linkedMapOf<Int, IntArray>()
    private var pendingPageBoundaryUpdate = false
    private var actualSpeechOffset = -1
    private var lastComputerFailure: String? = null
    private var sentencePos = 0
    private var sleepMode = SleepMode.OFF
    private var started = false
    private var wantPlaying = false
    private var contentReady = false
    private var playbackGeneration = 0L
    private var requestGeneration = 0L
    private var queuedThrough = -1
    private var bookJob: Job? = null
    private var chapterJob: Job? = null
    private var sleepDeadline = 0L
    private val computerClient by lazy { ComputerVoiceClient(this) }
    private var computer: ComputerVoice? = null
    private var computerModel = ComputerVoiceModel.AUTO
    private var computerThreeEnabled = false
    private var computerThreeChoice = ThreeVoiceChoice()
    private var preparationJob: Job? = null
    private var preparationPlan: ThreePreparationPlan? = null
    private var preparationBody: Pair<Int, PreparedChapter>? = null
    private var nextPreparationAt = 0L
    private var pendingComputer: ComputerVoice? = null
    private var voiceRefreshPending = false
    private data class PreparedChapter(val body: String, val ranges: List<IntRange>, val language: String)

    private fun resetPreparation() {
        preparationJob?.cancel(); preparationJob = null
        preparationPlan = null
        preparationBody = null
        nextPreparationAt = 0L
        TtsBus.update { it.copy(threeVoiceStatus = "", threeVoicePlaying = false) }
    }
    private fun snapshotVoicePreferences() {
        computerModel = computerClient.model
        computerThreeEnabled = computerModel.supportsThreeVoice && computerClient.threeVoice
        computerThreeChoice = computerClient.threeChoice
    }
    private var computerJob: Job? = null
    private var nextAudio: Pair<ComputerPrefetchKey, Deferred<ComputerAudio>>? = null
    // HttpURLConnection is blocking: cancellation of a speculative coroutine does not
    // necessarily abort synthesis on the PC. Serialize reader requests through completion.
    private val computerRequestMutex = Mutex()
    private var player: MediaPlayer? = null
    private var playerFile: File? = null
    private var playerPrepared = false
    private var playerOrigin: PlaybackOrigin? = null
    private var playerIsNeural = false
    private var computerProbeJob: Job? = null
    private var nextComputerProbeAt = 0L
    private var lastComputerNetwork = ""
    private var networkProbeWanted = false

    private val repo get() = (application as InkApp).container.repo
    private val prefs get() = (application as InkApp).container.prefs

    // ==================== 生命周期 ====================

    private var editing = false
    private val beforeEdit: (Long) -> PlaybackEdit? = { id ->
        if (!started || editing || id != bookId) null else {
            val source = chapters.getOrNull(chapterPos)?.takeIf { contentReady }
            val position = playbackOffset()
            val fraction = if (source != null) bookProgress.fraction(chapterPos, position) else 0f
            editing = true
            val generation = ++requestGeneration
            bookJob?.cancel()
            chapterJob?.cancel()
            computerProbeJob?.cancel()
            stopTicker()
            invalidateQueue()
            resetPreparation()
            contentReady = false
            chapters = emptyList()
            sentences = emptyList()
            baseSentences = emptyList()
            pageBoundariesByChapter.clear()
            pendingPageBoundaryUpdate = false
            TtsBus.update { it.copy(playing = false, buffering = false, speechOffset = -1) }
            updatePlaybackState(false)
            val reload: () -> Unit = {
                if (started && editing && generation == requestGeneration && bookId == id) {
                    editing = false
                    beginBook(0, 0, restored = true)
                }
            }
            PlaybackEdit(source, position, fraction, reload)
        }
    }

    override fun onCreate() {
        super.onCreate()
        repo.pausePlaybackForEdit = beforeEdit
        tts = TextToSpeech(this, this)
        val session = MediaSessionCompat(this, "InkReaderTTS").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = resumeSpeaking()
                override fun onPause() = pauseSpeaking()
                override fun onStop() = stopEverything()
                override fun onSkipToNext() = jumpSentence(1)
                override fun onSkipToPrevious() = jumpSentence(-1)
            })
            setActive(true)
        }
        mediaSession = session
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            TtsBus.update { it.copy(engineMissing = true, ready = false) }
            return
        }
        val engine = tts ?: return
        val result = engine.setLanguage(Locale.CHINESE)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.getDefault())
        }
        engine.setOnUtteranceProgressListener(progressListener)
        val p = prefs.load()
        engine.setSpeechRate(p.ttsRate.coerceIn(0.5f, 2.5f))
        engine.setPitch(p.ttsPitch.coerceIn(0.5f, 2f))
        ttsReady = true
        TtsBus.update { it.copy(ready = true, engineMissing = false) }
        if (started && contentReady && wantPlaying) speakCurrent()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                editing = false
                bookJob?.cancel()
                chapterJob?.cancel()
                requestGeneration++
                invalidateQueue()
                contentReady = false
                wantPlaying = true
                snapshotVoicePreferences()
                resetPreparation()
                pendingComputer = null
                voiceRefreshPending = false
                computer = null
                lastComputerNetwork = ""; networkProbeWanted = false
                bookId = intent.getLongExtra(EXTRA_BOOK, 0L)
                chapters = emptyList()
                text = ""
                sentences = emptyList(); baseSentences = emptyList()
                pageBoundariesByChapter.clear(); pendingPageBoundaryUpdate = false
                actualSpeechOffset = -1; lastComputerFailure = null
                sentencePos = 0
                val requestedChapter = intent.getIntExtra(EXTRA_CHAPTER, 0)
                intent.getIntArrayExtra(EXTRA_PAGE_BOUNDARIES)?.let { rememberPageBoundaries(requestedChapter, it) }
                val offset = intent.getIntExtra(EXTRA_OFFSET, 0)
                val modeName = intent.getStringExtra(EXTRA_SLEEP)
                sleepMode = runCatching { SleepMode.valueOf(modeName ?: "OFF") }.getOrDefault(SleepMode.OFF)
                if (bookId <= 0L) {
                    stopEverything()
                    return START_NOT_STICKY
                }
                startAsForeground()
                started = true
                applySleepTimer(reset = true)
                beginBook(requestedChapter, offset)
            }

            ACTION_PAUSE, ACTION_RESUME, ACTION_NEXT, ACTION_PREV -> {
                if (!started) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                when (intent.action) {
                    ACTION_PAUSE -> pauseSpeaking()
                    ACTION_RESUME -> resumeSpeaking()
                    ACTION_NEXT -> jumpSentence(1)
                    ACTION_PREV -> jumpSentence(-1)
                }
            }

            ACTION_REFRESH_VOICE -> {
                if (started && contentReady) {
                    if (wantPlaying && (player != null || computerJob?.isActive == true || computer == null && queuedThrough >= sentencePos)) {
                        voiceRefreshPending = true
                        clearNextComputerAudio()
                    } else {
                        snapshotVoicePreferences()
                        voiceRefreshPending = false
                        loadChapter(chapterPos, SpeechCursor.offset(sentences, sentencePos, text.length))
                    }
                } else if (started) snapshotVoicePreferences()
                else stopSelf()
            }
            ACTION_PAGE_BOUNDARIES -> {
                val chapter = intent.getIntExtra(EXTRA_CHAPTER, -1)
                val boundaries = intent.getIntArrayExtra(EXTRA_PAGE_BOUNDARIES)
                if (started && intent.getLongExtra(EXTRA_BOOK, 0L) == bookId && boundaries != null &&
                    chapter >= 0 && (!contentReady || chapter in (chapterPos - 1)..(chapterPos + 1))) {
                    receivePageBoundaries(chapter, boundaries)
                }
            }
            ACTION_SEEK -> {
                val target = intent.getIntExtra(EXTRA_CHAPTER, -1)
                if (started && target in chapters.indices && intent.getLongExtra(EXTRA_BOOK, 0) == bookId) {
                    val offset = intent.getIntExtra(EXTRA_OFFSET, 0)
                    if (intent.getBooleanExtra(EXTRA_SEEK_RESUME, false)) wantPlaying = true
                    if (target != chapterPos || !contentReady) {
                        if (contentReady) saveProgress()
                        loadChapter(target, offset)
                    } else if (sentences.isNotEmpty()) {
                        actualSpeechOffset = -1
                        invalidateQueue()
                        resetPreparation()
                        if (computerModel.wireName == "breeze") rebuildPageUnits(offset)
                        sentencePos = listeningSlot(sentences, offset)
                        queuedThrough = sentencePos - 1
                        publishState()
                        saveProgress()
                        if (wantPlaying) speakCurrent()
                    }
                } else if (!started) stopSelf()
            }
            ACTION_STOP -> stopEverything()
            ACTION_SET_RATE -> {
                val r = intent.getFloatExtra(EXTRA_RATE, 1f)
                val p = intent.getFloatExtra(EXTRA_PITCH, 1f)
                tts?.setSpeechRate(r.coerceIn(0.5f, 2.5f))
                tts?.setPitch(p.coerceIn(0.5f, 2f))
                prefs.saveVoice(r, p)
                TtsBus.update { it.copy(rate = r, pitch = p) }
                if (started) {
                    resetPreparation()
                    // Apply new rate/pitch to the next unit; keep the current audible
                    // PCM/TTS intact, and discard any old-rate prefetched audio.
                    clearNextComputerAudio()
                    if (wantPlaying && playerPrepared) computer?.let { prefetchComputer(sentencePos + 1, it) }
                    if (wantPlaying && player == null && computerJob?.isActive != true && queuedThrough < sentencePos)
                        speakCurrent()
                }
            }

            ACTION_SET_SLEEP -> {
                val modeName = intent.getStringExtra(EXTRA_SLEEP)
                sleepMode = runCatching { SleepMode.valueOf(modeName ?: "OFF") }.getOrDefault(SleepMode.OFF)
                prefs.saveTimer(sleepMode.minutes)
                applySleepTimer(reset = true)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (repo.pausePlaybackForEdit === beforeEdit) repo.pausePlaybackForEdit = null
        releaseResources()
        scope.cancel()
        TtsBus.reset()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    // ==================== 播放控制 ====================

    private fun beginBook(chapterIndex: Int, offset: Int, restored: Boolean = false) {
        val requestedBook = bookId
        val generation = requestGeneration
        bookJob = scope.launch {
            val (bk, chs) = repo.playbackSnapshot(requestedBook)
            if (!isActive || generation != requestGeneration || !started) return@launch
            if (bk == null || chs.isEmpty()) {
                stopEverything(); return@launch
            }
            val (titles, progress) = withContext(Dispatchers.Default) {
                chs.map { it.title } to SpeechBookProgress(chs.size) { chs[it].charCount }
            }
            val settings = prefs.load()
            TtsBus.update { it.copy(book = bk, titles = titles,
                rate = settings.ttsRate, pitch = settings.ttsPitch) }
            bookTitle = bk.title
            chapters = chs
            bookProgress = progress
            chapterPos = (if (restored) bk.lastChapterIndex else chapterIndex).coerceIn(0, chs.lastIndex)
            loadChapter(chapterPos, if (restored) bk.lastCharOffset else offset)
        }
    }

    private fun loadChapter(index: Int, offset: Int = 0, continuation: Boolean = false) {
        if (index !in chapters.indices) {
            stopEverything()
            return
        }
        chapterJob?.cancel()
        computerProbeJob?.cancel(); computerProbeJob = null
        invalidateQueue()
        if (!continuation) resetPreparation()
        contentReady = false
        val generation = ++requestGeneration
        val ch = chapters[index]
        chapterJob = scope.launch {
            val body = repo.chapterText(ch)
            val connected = if (!computerModel.usesComputer) null else if (continuation) computer ?: pendingComputer
                else withContext(Dispatchers.IO) { computerClient.connect() }
            val prepared = withContext(Dispatchers.Default) {
                PreparedChapter(body, SentenceSplitter.split(body), SpeechLanguage.chapter(body)) to
                    (body.indexOfLast { !it.isWhitespace() } + 1).coerceAtLeast(1)
            }
            // Layout callbacks may replace the page window during a large chapter split.
            var cuts: IntArray?
            var units: List<IntRange>
            var layoutModel: String
            do {
                layoutModel = computerModel.wireName
                cuts = pageBoundariesByChapter[index]
                val snapshot = cuts ?: intArrayOf()
                units = withContext(Dispatchers.Default) {
                    if (layoutModel == "breeze") BreezeSpeechUnits.split(body, prepared.first.ranges, snapshot, offset)
                    else PageSpeechBoundaries.split(body, prepared.first.ranges, snapshot)
                }
            } while (cuts !== pageBoundariesByChapter[index] || layoutModel != computerModel.wireName)
            if (!isActive || generation != requestGeneration || !started) return@launch
            if (!continuation) nextComputerProbeAt = SystemClock.elapsedRealtime() + 12_000
            computer = connected
            if (connected != null) {
                computerModel = BasicVoiceCatalog.resolve(connected, computerModel)
                computerThreeEnabled = computerModel.supportsThreeVoice && computerThreeChoice.needsPreparation
            }
            pendingComputer = null
            actualSpeechOffset = -1
            lastComputerFailure = null
            pendingPageBoundaryUpdate = false
            TtsBus.update { it.copy(computerVoice = connected != null, computerModel = computerModel.title,
                actualVoiceLabel = "", actualVoiceDetail = "", speechOffset = -1) }
            chapterPos = index
            text = body
            readTextLength = prepared.second
            chapterLanguage = prepared.first.language
            baseSentences = prepared.first.ranges
            sentences = units
            sentencePos = SpeechCursor.seek(sentences, offset)
            pageBoundariesByChapter.keys.retainAll { it in (index - 1)..(index + 1) }
            contentReady = true
            if (computerThreeEnabled) {
                TtsBus.update { it.copy(threeVoiceStatus = if (connected == null) "电脑未连接 · 暂用单声"
                    else if (!computerThreeChoice.supportedBy(connected)) "电脑尚未支持所选模型 · 暂用单声"
                    else "正在预热 · 已缓存的片段可立即使用", threeVoicePlaying = false) }
            }
            queuedThrough = sentencePos - 1
            TtsBus.update {
                it.copy(
                    body = body, active = true, playing = wantPlaying, bookId = bookId, bookTitle = bookTitle,
                    chapterIndex = index, chapterTitle = ch.title, totalChapters = chapters.size,
                    sentenceStart = sentences.getOrNull(sentencePos)?.first ?: -1,
                    sentenceEnd = sentences.getOrNull(sentencePos)?.last ?: -1,
                    chapterProgress = progressOf()
                )
            }
            updateMetadata(ch.title)
            if (sentencePos >= sentences.size) {
                // Empty chapter or resume after the last audible character.
                nextChapter()
                return@launch
            }
            applySleepTimer()
            saveProgress()
            publishState()
            if (wantPlaying) speakCurrent()
        }
    }

    private fun speakCurrent() {
        if (!contentReady || !wantPlaying || !started) { return }
        if (sentencePos !in sentences.indices) {
            nextChapter(); return
        }
        if (!computerModel.usesComputer) { computer = null; pendingComputer = null }
        if (computer != null && computerModel.usesComputer) {
            speakComputer()
            return
        }
        if (!ttsReady) {
            if (computerClient.enabled && computerModel.usesComputer) startTicker()
            return
        }
        enqueueAhead()
        if (!wantPlaying) return
        publishState()
        startTicker()
    }

    private fun invalidateQueue() {
        playbackGeneration++
        queuedThrough = sentencePos - 1
        tts?.stop()
        clearComputerPlayback()
    }

    private fun clearComputerPlayback() {
        computerJob?.cancel(); computerJob = null
        preparationJob?.cancel(); preparationJob = null
        clearNextComputerAudio()
        runCatching { player?.release() }; player = null
        playerFile?.delete(); playerFile = null
        playerPrepared = false; playerOrigin = null; playerIsNeural = false
    }

    private fun clearNextComputerAudio() {
        nextAudio?.second?.cancel(); nextAudio = null
    }

    private suspend fun requestComputerAudio(voice: ComputerVoice, piece: String, rate: Float, pitch: Float,
        language: String, model: ComputerVoiceModel, contextPair: Pair<String, String>?, choice: ThreeVoiceChoice): ComputerAudio =
        computerRequestMutex.withLock {
            withContext(Dispatchers.IO) {
                computerClient.synthesizeAudio(voice, piece, rate, pitch, language, model, contextPair, choice)
            }
        }

    /** One playing sentence and one bounded prefetch. Every callback belongs to one generation. */
    private fun dialogueContext(range: IntRange, voice: ComputerVoice): Pair<String, String>? =
        DialogueWindow.around(text, range, computerThreeEnabled && BasicVoiceCatalog.resolve(voice, computerModel).supportsThreeVoice, computerThreeChoice.supportedBy(voice))

    private fun speakComputer() {
        val voice = computer ?: return
        if (!computerModel.usesComputer || computerJob?.isActive == true || player != null) return
        val generation = playbackGeneration
        val index = sentencePos
        val range = sentences[index]
        val piece = text.substring(range.first, range.last + 1)
        val contextPair = dialogueContext(range, voice)
        val language = SpeechLanguage.sentence(piece, chapterLanguage)
        val model = computerModel
        val choice = computerThreeChoice
        val settings = prefs.load()
        scheduleThreePreparation(index, voice, settings.ttsRate, settings.ttsPitch)
        val key = ComputerPrefetchKey(generation, chapterPos, index, model.wireName, settings.ttsRate, settings.ttsPitch)
        val cached = nextAudio?.takeIf { it.first == key }?.second
        if (cached != null) nextAudio = null else clearNextComputerAudio()
        TtsBus.update { it.copy(buffering = true, actualVoiceLabel = "", actualVoiceDetail = "正在请求电脑音频", threeVoicePlaying = false) }
        publishState()
        startTicker()
        computerJob = scope.launch {
            try {
                suspend fun request(): ComputerAudio = requestComputerAudio(voice, piece, settings.ttsRate, settings.ttsPitch, language, model, contextPair, choice)
                // A failed speculative prefetch is not proof that the live connection is gone.
                // Try the current unit directly once, before falling back to phone TTS.
                val prefetched = if (cached == null) null else try { cached.await() }
                    catch (c: CancellationException) { if (!isActive) throw c else null }
                    catch (_: Exception) { null }
                val result = prefetched ?: try { request() } catch (failure: ComputerVoiceFailure) {
                    if (!failure.retryable) throw failure
                    delay(250)
                    request()
                }
                if (!isActive || generation != playbackGeneration || !started || !wantPlaying) return@launch
                // As soon as the current WAV arrives, start the next synthesis, before
                // copying the current PCM to disk or preparing the MediaPlayer.
                if (model.wireName == "breeze") prefetchComputer(index + 1, voice)
                var staged: File? = null
                val file = try {
                    withContext(Dispatchers.IO) {
                        File.createTempFile("computer-voice-", ".wav", cacheDir).also {
                            staged = it
                            it.writeBytes(result.bytes)
                        }
                    }
                } catch (failure: Throwable) {
                    staged?.delete()
                    throw failure
                }
                if (!isActive || generation != playbackGeneration || !started || !wantPlaying) {
                    file.delete()
                    return@launch
                }
                playerFile = file
                val audio = MediaPlayer()
                player = audio
                playerPrepared = false
                playerOrigin = actualComputerOrigin(result, model)
                playerIsNeural = result.mode == "neural"
                audio.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                audio.setDataSource(file.path)
                audio.setOnPreparedListener {
                    if (generation == playbackGeneration && started && player === audio) {
                        playerPrepared = true
                        if (wantPlaying) {
                            startComputerPlayer(audio, index)
                            prefetchComputer(index + 1, voice)
                        }
                    }
                }
                audio.setOnCompletionListener {
                    if (generation == playbackGeneration && started && player === audio) {
                        audio.release(); player = null; playerPrepared = false; playerOrigin = null
                        playerFile?.delete(); playerFile = null
                        finishSpokenUnit(index)
                        if (wantPlaying) {
                            if (!applyPendingVoiceAtBoundary()) { applyPendingComputer(); speakCurrent() }
                        } else { publishState(); saveProgress() }
                    }
                }
                audio.setOnErrorListener { _, _, _ ->
                    if (generation == playbackGeneration && player === audio) computerFailed("media_error")
                    true
                }
                audio.prepareAsync()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (generation == playbackGeneration && started && wantPlaying)
                    computerFailed((error as? ComputerVoiceFailure)?.code ?: "media_error")
            }
        }
    }

    private fun startComputerPlayer(audio: MediaPlayer, index: Int) {
        val origin = playerOrigin ?: return
        audio.start()
        actualSpeechOffset = sentences.getOrNull(index)?.let { range ->
            range.firstOrNull { !text[it].isWhitespace() } ?: range.first
        } ?: -1
        lastComputerFailure = null
        TtsBus.update { it.copy(buffering = false, threeVoicePlaying = playerIsNeural,
            actualVoiceLabel = origin.label, actualVoiceDetail = origin.detail, speechOffset = actualSpeechOffset) }
        publishState()
        startTicker()
    }

    /** Current/neighbor page boundaries are real Paginator UTF-16 end offsets. */
    private fun rememberPageBoundaries(chapter: Int, raw: IntArray): Boolean {
        if (chapter < 0) return false
        val clean = raw.asSequence().filter { it > 0 }.distinct().sorted().take(16_384).toList().toIntArray()
        val prior = pageBoundariesByChapter[chapter]
        if (prior?.contentEquals(clean) == true) return false
        if (pageBoundariesByChapter.size >= 5 && chapter !in pageBoundariesByChapter)
            pageBoundariesByChapter.keys.firstOrNull()?.let { pageBoundariesByChapter.remove(it) }
        pageBoundariesByChapter[chapter] = clean
        return true
    }

    private fun receivePageBoundaries(chapter: Int, raw: IntArray) {
        if (!rememberPageBoundaries(chapter, raw) || !contentReady || chapter != chapterPos) return
        // An already started PCM cannot be sliced at guessed timestamps. Finish
        // the committed unit; new units use the exact new layout boundaries.
        pendingPageBoundaryUpdate = true
        clearNextComputerAudio()
        val hasSubmittedUnit = player != null || computerJob?.isActive == true ||
            (wantPlaying && queuedThrough >= sentencePos)
        if (!hasSubmittedUnit) {
            val offset = SpeechCursor.offset(sentences, sentencePos, text.length)
            invalidateQueue()
            rebuildPageUnits(offset)
            publishState()
            if (wantPlaying) speakCurrent()
        }
    }

    private fun rebuildPageUnits(offset: Int) {
        // The already-consumed offset is also a cut: removing an old page break
        // must never merge it into a previously spoken portion and replay it.
        val resume = offset.coerceIn(0, text.length).let { i ->
            if (i in 1 until text.length && Character.isHighSurrogate(text[i-1]) && Character.isLowSurrogate(text[i])) i-1 else i
        }
        // Hard resume cut differs from visual page cuts: whitespace coalescing
        // must not join consumed nonblank chars to an unconsumed blank tail.
        val hard = baseSentences.flatMap { range ->
            if (resume > range.first && resume <= range.last)
                listOf(range.first until resume, resume..range.last).filter { part -> part.any { !text[it].isWhitespace() } }
            else listOf(range)
        }
        val cuts = pageBoundariesByChapter[chapterPos] ?: intArrayOf()
        sentences = if (computerModel.wireName == "breeze") BreezeSpeechUnits.split(text, baseSentences, cuts, resume)
            else PageSpeechBoundaries.split(text, hard, cuts)
        sentencePos = SpeechCursor.seek(sentences, resume)
        queuedThrough = sentencePos - 1
        pendingPageBoundaryUpdate = false
        resetPreparation()
    }

    private fun finishSpokenUnit(index: Int) {
        val end = sentences.getOrNull(index)?.last?.plus(1) ?: text.length
        saveProgress(end)
        sentencePos = index + 1
        if (pendingPageBoundaryUpdate) {
            invalidateQueue()
            rebuildPageUnits(end)
        }
    }

    private fun prefetchComputer(index: Int, voice: ComputerVoice) {
        if (!canPrefetchComputer(index, sentences.size, wantPlaying && started && contentReady,
                pendingPageBoundaryUpdate || voiceRefreshPending || pendingComputer != null || networkProbeWanted)) return
        val route = computer ?: return
        if (route.id != voice.id || route.host != voice.host || route.port != voice.port) return
        val settings = prefs.load()
        val rate = settings.ttsRate
        val pitch = settings.ttsPitch
        val key = ComputerPrefetchKey(playbackGeneration, chapterPos, index, computerModel.wireName, rate, pitch)
        if (nextAudio?.first == key) return
        clearNextComputerAudio()
        val range = sentences[index]
        val piece = text.substring(range.first, range.last + 1)
        val contextPair = dialogueContext(range, route)
        val language = SpeechLanguage.sentence(piece, chapterLanguage)
        // async is supervised by the service scope; a failure is consumed at the sentence boundary.
        val model = computerModel
        val choice = computerThreeChoice
        nextAudio = key to scope.async { requestComputerAudio(route, piece, rate, pitch, language, model, contextPair, choice) }
    }

    /** Prepares a bounded moving window from the listening location, ahead of playback.
     * Only confirmed ready/ineligible units advance the contiguous cursor. Late units
     * are not fed back into the forward lane; they become candidates in the backfill scan.
     */
    private fun scheduleThreePreparation(index: Int, voice: ComputerVoice, rate: Float, pitch: Float) {
        val choice = computerThreeChoice
        if (!wantPlaying || !BasicVoiceCatalog.resolve(voice, computerModel).supportsThreeVoice || !computerThreeEnabled || !choice.supportedBy(voice)) return
        if (preparationJob?.isActive == true || SystemClock.elapsedRealtime() < nextPreparationAt) return
        val live = sentences.getOrNull(index) ?: return
        val plan = preparationPlan ?: ThreePreparationPlan.start(chapterPos, live.first, text.length, chapters.size)
            .also { preparationPlan = it }
        val ahead = ThreeCursor(chapterPos, sentences.getOrNull(index + 1)?.first ?: text.length)
        val reserve = if (text.length - ahead.offset > 1500) ThreeCursor(chapterPos, ahead.offset + 1000)
            else if (chapterPos + 1 < chapters.size) ThreeCursor(chapterPos + 1) else ahead
        plan.stayAhead(ahead, reserve)
        if (plan.finished) return
        val generation = playbackGeneration
        val model = computerModel
        val target = plan.cursor
        val ch = chapters.getOrNull(target.chapter) ?: return
        val currentBody = if (target.chapter == chapterPos) PreparedChapter(text, sentences, chapterLanguage) else null
        preparationJob = scope.launch {
            try {
                val source = currentBody ?: preparationBody?.takeIf { it.first == target.chapter }?.second
                    ?: withContext(Dispatchers.IO) {
                        val body = repo.chapterText(ch)
                        PreparedChapter(body, SentenceSplitter.split(body), SpeechLanguage.chapter(body))
                    }.also { preparationBody = target.chapter to it }
                if (!isActive || generation != playbackGeneration || !wantPlaying) return@launch
                val first = source.ranges.binarySearchBy(target.offset) { it.first }.let { if (it < 0) -it - 1 else it }
                val units = source.ranges.subList(first, minOf(first + 8, source.ranges.size))
                if (units.isEmpty()) {
                    plan.advance(ThreeCursor(target.chapter + 1))
                    nextPreparationAt = SystemClock.elapsedRealtime() + 500L
                    if (plan.finished) TtsBus.update { it.copy(threeVoiceStatus = "前向及回补扫描完成 · 缓存仍按容量管理") }
                    return@launch
                }
                var ready = 0
                var prefixReady = true
                var retry = 2_000L
                var status = "queued"
                for (range in units) {
                    if (!isActive || generation != playbackGeneration || !wantPlaying) return@launch
                    if (!plan.backfilling && ThreeCursor(target.chapter, range.first) <=
                            ThreeCursor(chapterPos, sentences.getOrNull(sentencePos)?.first ?: text.length)) break
                    val piece = source.body.substring(range)
                    val ctx = DialogueWindow.around(source.body, range, true, true) ?: continue
                    val lang = SpeechLanguage.sentence(piece, source.language)
                    val result = if (lang != "zh-CN") ThreePreparationResult("ineligible") else
                        withContext(Dispatchers.IO) { computerClient.prepareThreeState(voice, piece, rate, pitch,
                            lang, model, ctx, choice) }
                    if (!isActive || generation != playbackGeneration || !wantPlaying) return@launch
                    status = result.status
                    retry = maxOf(retry, result.retryAfterMs)
                    if (result.ready) ready++
                    if (prefixReady && (result.ready || result.skipped)) {
                        plan.advance(ThreeCursor(target.chapter, range.last + 1))
                    } else prefixReady = false
                    if (status == "deferred" || status == "unavailable") break
                }
                val title = if (plan.backfilling) "回补第${target.chapter + 1}章" else "预热第${target.chapter + 1}章"
                val summary = when (status) {
                    "deferred" -> "$title · 资源繁忙，未就绪时使用单声"
                    "unavailable" -> "$title · 模型暂不可用，保留单声"
                    else -> "$title · 已就绪 $ready/${units.size} 个片段"
                }
                TtsBus.update { it.copy(threeVoiceStatus = summary) }
                nextPreparationAt = SystemClock.elapsedRealtime() + retry.coerceIn(1_000L, 120_000L)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (generation == playbackGeneration) {
                    nextPreparationAt = SystemClock.elapsedRealtime() + 15_000L
                    TtsBus.update { it.copy(threeVoiceStatus = "预热暂不可用 · 不影响原朗读") }
                }
            }
        }
    }

    /** Move the already-authenticated route only at a sentence boundary.
     * The current PCM/player is retained; stale prefetch is discarded.
     */
    private fun applyPendingComputer() {
        val connected = pendingComputer ?: return
        pendingComputer = null
        computer = connected
        computerModel = BasicVoiceCatalog.resolve(connected, computerModel)
        computerThreeEnabled = computerModel.supportsThreeVoice && computerThreeChoice.needsPreparation
        clearNextComputerAudio()
        preparationJob?.cancel(); preparationJob = null
        nextPreparationAt = 0L
        TtsBus.update { it.copy(computerVoice = true, computerModel = computerModel.title, threeVoiceStatus = if (computerThreeEnabled)
            "电脑语音可用 · 继续预热" else "") }
    }

    private fun computerFailed(reason: String = "connection_failed") {
        val route = computer
        computer = null
        lastComputerFailure = reason
        invalidateQueue()
        if (route != null && computerModel.usesComputer && keepRouteAfterFailure(reason)) {
            // Deliver this unit once on the phone. Reuse the proven route at the next
            // boundary; do not rediscover the LAN or replay this failed sentence.
            if (pendingComputer == null) pendingComputer = route
            val origin = phonePlaybackOrigin(computerModel, reason)
            TtsBus.update { it.copy(computerVoice = true, buffering = false, threeVoicePlaying = false,
                actualVoiceLabel = "", actualVoiceDetail = origin.detail, threeVoiceStatus = origin.detail) }
            if (ttsReady) speakCurrent() else if (TtsBus.state.value.engineMissing) pauseSpeaking() else startTicker()
            return
        }
        nextComputerProbeAt = SystemClock.elapsedRealtime() + 5_000
        if (pendingComputer != null && computerModel.usesComputer) {
            applyPendingComputer()
            TtsBus.update { it.copy(buffering = false, threeVoicePlaying = false) }
            speakCurrent()
            return
        }
        TtsBus.update { it.copy(computerVoice = false, buffering = false, threeVoicePlaying = false,
            actualVoiceLabel = "", actualVoiceDetail = phonePlaybackOrigin(computerModel, reason).detail,
            threeVoiceStatus = if (computerThreeEnabled) "电脑语音中断 · 自动重连" else "") }
        if (ttsReady) speakCurrent() else if (computerClient.enabled && computerModel.usesComputer) startTicker() else pauseSpeaking()
    }

    private fun enqueueAhead() {
        val engine = tts ?: return
        if (phoneLanguage != chapterLanguage) {
            val result = engine.setLanguage(if (chapterLanguage == "ja-JP") Locale.JAPANESE else Locale.CHINESE)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                if (chapterLanguage == "ja-JP") {
                    Toast.makeText(this, "手机尚未安装日语语音，请使用电脑日语音色或安装手机日语语音", Toast.LENGTH_LONG).show()
                    pauseSpeaking()
                    return
                }
                engine.setLanguage(Locale.getDefault()) // Preserve the existing Chinese/English fallback.
            }
            phoneLanguage = chapterLanguage
        }
        // On a known paginated reader submit exactly one unit. On a layout
        // change we can switch at a verified completion without a queued unit
        // already speaking beyond the new boundary.
        val prefetch = if (pendingComputer != null || pageBoundariesByChapter.containsKey(chapterPos)) 0 else PREFETCH
        val end = minOf(sentences.lastIndex, sentencePos + prefetch)
        while (queuedThrough < end) {
            val index = queuedThrough + 1
            val range = sentences[index]
            val piece = text.substring(range.first, range.last + 1)
            if (engine.speak(piece, TextToSpeech.QUEUE_ADD, null, utteranceId(index)) == TextToSpeech.ERROR) {
                pauseSpeaking()
                return
            }
            queuedThrough = index
        }
    }

    private fun pauseSpeaking() {
        wantPlaying = false
        val audio = player
        if (audio != null) {
            if (playerPrepared) runCatching { if (audio.isPlaying) audio.pause() }
            // Keep already generated PCM so resume continues its real position.
            clearNextComputerAudio()
            preparationJob?.cancel(); preparationJob = null
        } else {
            val at = actualSpeechOffset.takeIf { it in (sentences.getOrNull(sentencePos) ?: IntRange.EMPTY) }
            invalidateQueue()
            // Phone TTS exposes the actual range start, which is the safe
            // resumable boundary (the engine cannot supply exact sample pause).
            if (computer == null && at != null) rebuildPageUnits(at)
        }
        stopTicker()
        TtsBus.update { it.copy(playing = false, buffering = false, threeVoicePlaying = false) }
        updateNotification()
        updatePlaybackState(false)
    }

    private fun resumeSpeaking() {
        if (!TtsBus.state.value.active) return
        wantPlaying = true
        if (!contentReady) return
        if (applyPendingVoiceAtBoundary()) return
        player?.let { audio ->
            if (playerPrepared) {
                startComputerPlayer(audio, sentencePos)
                computer?.let { voice -> prefetchComputer(sentencePos + 1, voice) }
            } else TtsBus.update { it.copy(playing = true, buffering = true) }
            return
        }
        applyPendingComputer()
        queuedThrough = sentencePos - 1
        TtsBus.update { it.copy(playing = true) }
        speakCurrent()
        updateNotification()
        updatePlaybackState(true)
    }

    private fun jumpSentence(delta: Int) {
        if (!TtsBus.state.value.active || !contentReady) return
        actualSpeechOffset = -1
        invalidateQueue()
        resetPreparation()
        val target = sentencePos + delta
        if (target < 0) {
            // 回上一章末尾
            if (chapterPos > 0) {
                loadChapter(chapterPos - 1, -1)
                return
            }
            sentencePos = 0
        } else if (target >= sentences.size) {
            nextChapter(); return
        } else {
            sentencePos = target
        }
        queuedThrough = sentencePos - 1
        publishState()
        saveProgress()
        if (wantPlaying) speakCurrent()
    }

    /** A selection change takes effect after the current spoken unit, never by restarting it mid-line. */
    private fun applyPendingVoiceAtBoundary(): Boolean {
        if (!voiceRefreshPending || !started || !contentReady) return false
        if (sentencePos >= sentences.size) {
            nextChapter()
        } else {
            voiceRefreshPending = false
            snapshotVoicePreferences()
            loadChapter(chapterPos, SpeechCursor.offset(sentences, sentencePos, text.length))
        }
        return true
    }

    private fun nextChapter() {
        saveProgress()
        val next = chapterPos + 1
        if (next >= chapters.size) {
            stopEverything()
            return
        }
        if (sleepMode == SleepMode.CHAPTER_END) {
            stopEverything()
            return
        }
        val refresh = voiceRefreshPending
        if (refresh) { voiceRefreshPending = false; snapshotVoicePreferences() }
        loadChapter(next, 0, continuation = !refresh)
    }

    private fun stopEverything() {
        saveProgress()
        releaseResources()
        TtsBus.reset()
        stopSelf()
    }

    private fun releaseResources() {
        started = false
        wantPlaying = false
        contentReady = false
        requestGeneration++
        playbackGeneration++
        clearComputerPlayback()
        resetPreparation()
        pendingComputer = null
        voiceRefreshPending = false
        computer = null
        pageBoundariesByChapter.clear(); baseSentences = emptyList(); pendingPageBoundaryUpdate = false
        actualSpeechOffset = -1; lastComputerFailure = null
        lastComputerNetwork = ""; networkProbeWanted = false
        computerProbeJob?.cancel(); computerProbeJob = null
        bookJob?.cancel(); bookJob = null
        chapterJob?.cancel(); chapterJob = null
        stopTicker()
        sleepJob?.cancel(); sleepJob = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
        runCatching { mediaSession?.release() }
        mediaSession = null
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
        started = false
        stopForegroundCompat()
    }

    // ==================== TTS 回调 ====================

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            scope.launch {
                val idx = parseId(utteranceId) ?: return@launch
                if (!started || !wantPlaying) return@launch
                sentencePos = idx
                actualSpeechOffset = sentences.getOrNull(idx)?.first ?: -1
                val origin = phonePlaybackOrigin(computerModel, lastComputerFailure)
                TtsBus.update { it.copy(computerVoice = pendingComputer != null, threeVoicePlaying = false,
                    actualVoiceLabel = origin.label, actualVoiceDetail = origin.detail, speechOffset = actualSpeechOffset) }
                publishState()
            }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            scope.launch {
                val idx = parseId(utteranceId) ?: return@launch
                if (!started || !wantPlaying || idx != sentencePos || computer != null) return@launch
                val range = sentences.getOrNull(idx) ?: return@launch
                val offset = (range.first + start).coerceIn(range.first, range.last)
                if (offset >= actualSpeechOffset) {
                    actualSpeechOffset = offset
                    TtsBus.update { it.copy(speechOffset = offset, chapterProgress = progressOf()) }
                }
            }
        }

        override fun onDone(utteranceId: String?) {
            scope.launch {
                val idx = parseId(utteranceId) ?: return@launch
                if (!started || !wantPlaying || idx < sentencePos) return@launch
                finishSpokenUnit(idx)
                if (sentencePos < sentences.size) {
                    if (applyPendingVoiceAtBoundary()) return@launch
                    if (pendingComputer != null && computerModel.usesComputer) {
                        invalidateQueue()
                        applyPendingComputer()
                        speakCurrent()
                    } else {
                        enqueueAhead()
                        publishState()
                    }
                } else {
                    nextChapter()
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            scope.launch {
                val idx = parseId(utteranceId)
                if (idx == null || !started || !wantPlaying) return@launch
                pauseSpeaking()
            }
        }
    }

    private fun publishState() {
        val range = sentences.getOrNull(sentencePos)
        TtsBus.update {
            it.copy(
                active = true,
                playing = wantPlaying,
                bookId = bookId,
                bookTitle = bookTitle,
                chapterIndex = chapterPos,
                chapterTitle = chapters.getOrNull(chapterPos)?.title ?: "",
                totalChapters = chapters.size,
                sentenceStart = range?.first ?: -1,
                sentenceEnd = range?.last ?: -1,
                speechOffset = actualSpeechOffset,
                chapterProgress = progressOf()
            )
        }
        updateNotification()
        updatePlaybackState(wantPlaying)
    }

    private fun playbackOffset(): Int {
        val range = sentences.getOrNull(sentencePos)
        return if (range != null && actualSpeechOffset in range) actualSpeechOffset
            else SpeechCursor.offset(sentences, sentencePos, text.length)
    }

    private fun progressOf(): Float =
        (playbackOffset().toFloat() / text.length.coerceAtLeast(1)).coerceIn(0f, 1f)

    // ==================== 定时关闭 ====================

    private fun applySleepTimer(reset: Boolean = false) {
        if (!reset && sleepJob?.isActive == true) return
        sleepJob?.cancel()
        TtsBus.update { it.copy(sleepMode = sleepMode) }
        if (sleepMode == SleepMode.OFF || sleepMode == SleepMode.CHAPTER_END) {
            sleepDeadline = 0L
            TtsBus.update { it.copy(sleepRemainingMs = 0L) }
            return
        }
        val ms = sleepMode.minutes * 60_000L
        if (reset || sleepDeadline == 0L) sleepDeadline = SystemClock.elapsedRealtime() + ms
        val endAt = sleepDeadline
        sleepJob = scope.launch {
            while (isActive) {
                val remain = endAt - SystemClock.elapsedRealtime()
                if (remain <= 0) {
                    stopEverything()
                    break
                }
                TtsBus.update { it.copy(sleepRemainingMs = remain) }
                delay(1000)
            }
        }
    }

    private fun startTicker() {
        if (tickJob?.isActive == true) return
        acquireWakeLock()
        tickJob = scope.launch {
            while (isActive) {
                delay(3000)
                saveProgress()
                var networkChanged = false
                if (computerClient.enabled && computerModel.usesComputer) {
                    val network = withContext(Dispatchers.IO) { computerClient.networkFingerprint() }
                    networkChanged = lastComputerNetwork.isNotEmpty() && network != lastComputerNetwork
                    if (networkChanged) {
                        // Existing audible PCM keeps playing. A stale pending route must not
                        // be applied after a new Wi-Fi/hotspot/VPN transition.
                        pendingComputer = null
                        clearNextComputerAudio()
                        nextComputerProbeAt = 0L
                        networkProbeWanted = true
                    }
                    lastComputerNetwork = network
                } else { lastComputerNetwork = ""; networkProbeWanted = false }
                if (!networkChanged) computer?.let { connected ->
                    val settings = prefs.load()
                    scheduleThreePreparation(sentencePos, connected, settings.ttsRate, settings.ttsPitch)
                }
                if ((computer == null || networkProbeWanted) && pendingComputer == null && computerClient.enabled && computerModel.usesComputer && wantPlaying && contentReady &&
                    computerProbeJob?.isActive != true && SystemClock.elapsedRealtime() >= nextComputerProbeAt) {
                    val generation = requestGeneration
                    nextComputerProbeAt = SystemClock.elapsedRealtime() + 15_000
                    computerProbeJob = scope.launch {
                        val connected = withContext(Dispatchers.IO) { computerClient.connect() }
                        if (connected != null && isActive && generation == requestGeneration && started && wantPlaying && computerClient.enabled && computerModel.usesComputer) {
                            networkProbeWanted = false
                            val previous = computer
                            if (previous == null || previous.host != connected.host || previous.port != connected.port) {
                                // Let the active phone or PC utterance finish first. Never
                                // restart a sentence merely because its LAN address changed.
                                pendingComputer = connected
                                clearNextComputerAudio()
                                if (player == null && computerJob?.isActive != true && (!ttsReady || queuedThrough < sentencePos)) {
                                    invalidateQueue()
                                    applyPendingComputer()
                                    speakCurrent()
                                }
                            } else computer = connected
                        }
                    }
                }
            }
        }
    }

    private fun stopTicker() {
        tickJob?.cancel(); tickJob = null
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "InkReader::tts").apply {
                setReferenceCounted(false)
                acquire(2 * 60 * 60 * 1000L)
            }
        }
    }

    private fun saveProgress(readEnd: Int? = null) {
        if (!contentReady || bookId <= 0L || chapters.isEmpty()) return
        val idx = chapterPos
        val off = (readEnd ?: playbackOffset()).coerceIn(0, text.length)
        val ch = chapters[idx]
        // 整本书进度：已完成章节字数 + 当前章内偏移
        val progress = bookProgress.fraction(idx, off)
        val savedBookId = bookId
        val token = repo.newProgressToken(savedBookId)
        val chapterRead = ((readEnd ?: off).toFloat() / readTextLength.coerceAtLeast(1)).coerceIn(0f, 1f)
        (application as InkApp).container.scope.launch {
            repo.updateProgress(savedBookId, idx, off, progress, token,
                mapOf(ch.id to com.inkreader.data.model.ChapterRead(ch.fileName, chapterRead)), expected = ch)
        }
        TtsBus.update { it.copy(chapterIndex = idx) }
    }

    // ==================== 前台通知 ====================

    private fun startAsForeground() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID, notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun buildNotification(): android.app.Notification {
        val s = TtsBus.state.value
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_BOOK, bookId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, InkApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(s.chapterTitle.ifBlank { bookTitle })
            .setContentText(bookTitle)
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                R.drawable.ic_prev, getString(R.string.tts_prev_sentence),
                actionIntent(ACTION_PREV, 11)
            )
            .addAction(
                if (s.playing) R.drawable.ic_pause else R.drawable.ic_play,
                getString(if (s.playing) R.string.tts_pause else R.string.tts_resume),
                actionIntent(if (s.playing) ACTION_PAUSE else ACTION_RESUME, 12)
            )
            .addAction(
                R.drawable.ic_next, getString(R.string.tts_next_sentence),
                actionIntent(ACTION_NEXT, 13)
            )
            .addAction(
                R.drawable.ic_close, getString(R.string.tts_stop),
                actionIntent(ACTION_STOP, 14)
            )
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        return builder.build()
    }

    private fun actionIntent(action: String, code: Int): PendingIntent =
        PendingIntent.getService(
            this, code,
            Intent(this, TtsService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun updateNotification() {
        if (!started) return
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.notify(NOTIF_ID, buildNotification())
        }
    }

    private fun updateMetadata(chapterTitle: String) {
        mediaSession?.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, chapterTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, bookTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, getString(R.string.app_name))
                .build()
        )
    }

    private fun updatePlaybackState(playing: Boolean) {
        mediaSession?.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_STOP
                )
                .setState(
                    if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                    sentencePos.toLong(), 1f
                )
                .build()
        )
    }

    private fun utteranceId(index: Int) = "ink_${playbackGeneration}_$index"
    private fun parseId(id: String?): Int? =
        id?.takeIf { it.startsWith("ink_${playbackGeneration}_") }
            ?.substringAfterLast('_')?.toIntOrNull()?.takeIf { it in sentences.indices }

    companion object {
        const val ACTION_START = "com.inkreader.tts.START"
        const val ACTION_PAUSE = "com.inkreader.tts.PAUSE"
        const val ACTION_RESUME = "com.inkreader.tts.RESUME"
        const val ACTION_STOP = "com.inkreader.tts.STOP"
        const val ACTION_NEXT = "com.inkreader.tts.NEXT"
        const val ACTION_PREV = "com.inkreader.tts.PREV"
        const val ACTION_SET_RATE = "com.inkreader.tts.SET_RATE"
        const val ACTION_SET_SLEEP = "com.inkreader.tts.SET_SLEEP"

        const val EXTRA_BOOK = "book_id"
        const val EXTRA_CHAPTER = "chapter_index"
        const val EXTRA_PAGE_BOUNDARIES = "page_boundaries"
        const val ACTION_PAGE_BOUNDARIES = "com.inkreader.tts.PAGE_BOUNDARIES"
        const val EXTRA_OFFSET = "offset"
        const val EXTRA_RATE = "rate"
        const val EXTRA_PITCH = "pitch"
        const val EXTRA_SLEEP = "sleep"
        const val EXTRA_OPEN_BOOK = "open_book"

        private const val NOTIF_ID = 20261008
        private const val PREFETCH = 2

        fun startReading(context: Context, bookId: Long, chapterIndex: Int, offset: Int, sleep: SleepMode,
                         pageBoundaries: IntArray = intArrayOf()) {
            val i = Intent(context, TtsService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_BOOK, bookId)
                putExtra(EXTRA_CHAPTER, chapterIndex)
                putExtra(EXTRA_OFFSET, offset)
                putExtra(EXTRA_SLEEP, sleep.name)
                if (pageBoundaries.isNotEmpty()) putExtra(EXTRA_PAGE_BOUNDARIES, pageBoundaries)
            }
            startServiceCompat(context, i)
        }

        const val ACTION_REFRESH_VOICE = "com.inkreader.tts.REFRESH_VOICE"
        private const val ACTION_SEEK = "com.inkreader.tts.SEEK"
        private const val EXTRA_SEEK_RESUME = "seek_resume"

        fun seek(context: Context, book: Long, chapter: Int, offset: Int, resume: Boolean = false) {
            startServiceCompat(context, Intent(context, TtsService::class.java).apply {
                action = ACTION_SEEK
                putExtra(EXTRA_BOOK, book)
                putExtra(EXTRA_CHAPTER, chapter)
                putExtra(EXTRA_OFFSET, offset)
                putExtra(EXTRA_SEEK_RESUME, resume)
            })
        }

        fun send(context: Context, action: String) {
            startServiceCompat(context, Intent(context, TtsService::class.java).setAction(action))
        }

        fun setVoice(context: Context, rate: Float, pitch: Float) {
            val i = Intent(context, TtsService::class.java).apply {
                action = ACTION_SET_RATE
                putExtra(EXTRA_RATE, rate)
                putExtra(EXTRA_PITCH, pitch)
            }
            startServiceCompat(context, i)
        }

        fun setSleep(context: Context, mode: SleepMode) {
            val i = Intent(context, TtsService::class.java).apply {
                action = ACTION_SET_SLEEP
                putExtra(EXTRA_SLEEP, mode.name)
            }
            startServiceCompat(context, i)
        }

        /**
         * 只有「开始朗读」需要把服务提升为前台服务；
         * 暂停/上下句/停止这类控制动作用普通 startService——
         * 服务此时已在前台，进程不受后台启动限制，
         * 同时避免每次控制都触发「5 秒内必须再次 startForeground」的约束。
         */
        private fun startServiceCompat(context: Context, intent: Intent) {
            runCatching {
                val needForeground = intent.action == ACTION_START &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                if (needForeground) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }
    }
}
