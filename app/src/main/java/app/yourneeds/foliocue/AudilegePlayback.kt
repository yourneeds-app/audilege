package app.yourneeds.foliocue

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** The reader, mini-player and Android media session share one media clock and one set of commands. */
internal object AudilegePlayback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var context: Context? = null
    private var focus: AudioFocusRequest? = null
    private var resumeAfterFocus = false
    private var job: Job? = null
    private var load: Job? = null
    private var chapterSearch: Job? = null
    private var retryStep: Int? = null
    private var narration: Narration? = null
    private var levels = LevelSession()
    private var streamingBuffer: StreamingBuffer? = null
    private var fillBuffer: Job? = null

    private fun releaseBuffer() {
        fillBuffer?.cancel()
        fillBuffer = null
        streamingBuffer?.close()
        streamingBuffer = null
    }
    private var routeJob: Job? = null
    private var routeRevision = 0L
    private var switchingToPhone = false
    private var heldAnchor: String? = null
    private var heldFraction = 0.0
    private data class ChapterRequest(val index: Int, val anchor: String?, val resumeSaved: Boolean, val cfi: String?,
        val elapsed: Int?, val serverSeconds: Double? = null, val userJump: Boolean = false)
    private var requestedChapter: ChapterRequest? = null
    private var listenMode by mutableStateOf(false)
    val listenEligible get() = listenMode
    var outputName by mutableStateOf<String?>(null)
        private set
    var outputId by mutableStateOf<String?>(null)
        private set
    var connectingOutput by mutableStateOf<String?>(null)
        private set
    var outputError by mutableStateOf<Int?>(null)
        private set
    var outputVolume by mutableIntStateOf(25)
        private set
    var localEqualizerUnavailable by mutableStateOf(false)
        private set
    private var sync: ReadingSync? = null
    private val flushing = mutableSetOf<ReadingSync>()
    private var readerVisible = false
    var activeBook by mutableStateOf<OpenBook?>(null)
        private set
    var chapter by mutableIntStateOf(0)
        private set
    var playing by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var failureMessage by mutableStateOf<Int?>(null)
        private set
    val failed get() = failureMessage != null
    var noNarration by mutableStateOf(false)
        private set
    private var clockIndex = -1
    private var clockPositionMs = 0
    private var readAlongListener: ((Int, Int) -> Unit)? = null
    val anchor get() = narration?.anchor ?: heldAnchor
    val fraction get() = narration?.fraction ?: heldFraction
    var progress by mutableStateOf<TrackProgress?>(null)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var sleepEndChapter by mutableStateOf(false)
        private set
    var sleepUntil by mutableLongStateOf(0L)
        private set
    val skipSeconds: Int get() = prefs?.getInt("skipSeconds", 15)?.coerceIn(5,120) ?: 15
    private val prefs get() = context?.getSharedPreferences("reader", Context.MODE_PRIVATE)
    private var lastPersist = 0L
    private var lastCheckpointMs = -1
    private var lastCheckpointFinished = false
    private var awaitingPlay = false
    private var explicitSeek = false
    private var sleepJob: Job? = null
    private var finishedTitle = false
    private var lastProgressSync = 0L
    private var playbackOrigin: TrackProgress? = null
    var hasPlaybackProgress = false
        private set
    private var rewindOnPlay = false
    private var pausedAt = 0L
    private var journal: PlaybackJournal? = null
    private var replayUntilMs = 0
    private val listeningMeter = ListeningMeter()
    private var listeningStats: ListeningStats? = null
    private var pendingListeningMs = 0L
    private var statisticsSync: Job? = null
    private var lastStatisticsSync = 0L
    var service: PlaybackService? = null
    var startPending = false

    fun connect(book: OpenBook, context: Context, sync: ReadingSync?) {
        this.context = context.applicationContext
        if (listeningStats == null) listeningStats = ListeningStats(context.applicationContext)
        if (activeBook != null && activeBook?.file != book.file) stop()
        this.sync = sync
        readerVisible = true
    }

    fun readerVisible(visible: Boolean) {
        readerVisible = visible
        if (visible) readAlongListener?.invoke(clockIndex, clockPositionMs)
    }

    fun observeReadAlongClock(listener: (Int, Int) -> Unit): () -> Unit {
        readAlongListener = listener
        if (readerVisible) listener(clockIndex, clockPositionMs)
        return { if (readAlongListener === listener) readAlongListener = null }
    }

    private fun sampleClock(index: Int, positionMs: Int) {
        clockIndex = index
        clockPositionMs = positionMs
        if (readerVisible) readAlongListener?.invoke(index, positionMs)
    }

    fun setListenEligible(eligible: Boolean) {
        if (listenMode && !eligible && chapterSearch?.isActive == true) {
            chapterSearch?.cancel()
            loading = false
            if (playing && narration?.finished == false) narration?.setPlaying(true, speed) else pause()
        }
        listenMode = eligible
        if (!eligible) localMode()
    }

    fun localMode() {
        if (outputId != null || connectingOutput != null || switchingToPhone) leaveRoute(null, resumeOnPhone = false)
    }

    fun changeOutputVolume(value: Int) {
        if (outputId == null) return
        AirPlaySender.setVolume(value)
        outputVolume = AirPlaySender.volume
        service?.refresh(force = true)
    }

    private var selectedSpeaker: AirPlaySpeaker? = null
    fun reconnectSpeaker() {
        selectedSpeaker?.takeIf { it.id == outputId }?.let { routeTo(it, true) }
    }
    fun selectOutput(speaker: AirPlaySpeaker?) = routeTo(speaker, false)
    private fun routeTo(speaker: AirPlaySpeaker?, reconnect: Boolean) {
        if (speaker == null) {
            outputError = null
            if (outputId != null || connectingOutput != null) {
                recordPosition(AudioCheckpoint.Output)
                leaveRoute(null, resumeOnPhone = playing)
            }
            return
        }
        val ctx = context ?: return
        if (!listenEligible || (!reconnect && outputId == speaker.id)) return
        selectedSpeaker = speaker
        recordPosition(AudioCheckpoint.Output)
        val revision = ++routeRevision
        routeJob?.cancel()
        freezeChapter()
        switchingToPhone = false
        releaseBuffer()
        outputError = null
        outputId = null
        outputName = null
        connectingOutput = speaker.name
        loading = activeBook != null
        service?.refresh(force = true)
        routeJob = scope.launch {
            val connected = try { AirPlaySender.connect(ctx, speaker) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { false }
            if (revision != routeRevision) return@launch
            if (!connected) {
                leaveRoute(R.string.route_connection_failed, resumeOnPhone = false)
                return@launch
            }
            outputId = speaker.id
            outputName = speaker.name
            outputVolume = AirPlaySender.volume
            connectingOutput = null
            reopenRequested()
            service?.refresh(force = true)
            while (isActive && revision == routeRevision) {
                delay(200)
                if (!AirPlaySender.connected) {
                    leaveRoute(R.string.route_lost, resumeOnPhone = false)
                    return@launch
                }
            }
        }
    }

    private fun freezeChapter() {
        val current = narration
        if (current != null && !failed) {
            heldAnchor = current.anchor
            heldFraction = current.fraction
            progress = current.progress()
            checkpoint()
            requestedChapter = ChapterRequest(chapter, heldAnchor, false, null, progress?.elapsedMs)
        }
        job?.cancel()
        load?.cancel()
        chapterSearch?.cancel()
        current?.close()
        narration = null
    }

    private fun reopenRequested() {
        requestedChapter?.let { openChapter(it.index, it.anchor, it.resumeSaved, it.cfi, it.elapsed, it.serverSeconds, it.userJump) }
    }

    private fun leaveRoute(reason: Int?, resumeOnPhone: Boolean) {
        val revision = ++routeRevision
        routeJob?.cancel()
        freezeChapter()
        if (!resumeOnPhone) {
            playing = false
            abandonFocus()
        }
        switchingToPhone = true
        connectingOutput = null
        outputName = null
        outputId = null
        outputError = reason
        loading = activeBook != null
        service?.refresh(force = true)
        routeJob = scope.launch {
            try { AirPlaySender.disconnect() } finally {
                if (revision == routeRevision) {
                    switchingToPhone = false
                    reopenRequested()
                    service?.refresh(force = true)
                }
            }
        }
    }

    fun start(context: Context, book: OpenBook, index: Int, anchor: String?, resumeSaved: Boolean, bridge: ReadingSync?,
        cfi: String? = null, serverSeconds: Double? = null, elapsedMs: Int? = null, playWhenReady: Boolean = true) {
        if (index !in book.publication.spine.indices) return
        this.context = context.applicationContext
        if (listeningStats == null) listeningStats = ListeningStats(context.applicationContext)
        if (activeBook != null && activeBook?.file != book.file) {
            val visible = readerVisible
            stop()
            readerVisible = visible
        }
        sync = bridge
        setListenEligible(book.mode == Mode.Listen)
        activeBook = book.copy(mode = Mode.Listen, resumeSession = true, startChapter = null)
        journal = prefs?.let { PlaybackJournal(it, book.file, book.online) }
        speed = journal?.rate ?: 1f
        if (!playWhenReady) {
            playing = false
            abandonFocus()
            openChapter(index, anchor, resumeSaved, cfi, elapsedOverride = elapsedMs, serverSeconds = serverSeconds)
            return
        }
        val focusGranted = requestFocus()
        if (!focusGranted || !requestService()) {
            freezeChapter()
            chapter = index
            progress = null
            heldAnchor = anchor
            requestedChapter = ChapterRequest(index, anchor, resumeSaved, cfi, elapsedMs, serverSeconds, elapsedMs != null)
            chapterFailure(if (focusGranted) R.string.playback_service_unavailable else R.string.audio_focus_unavailable)
            return
        }
        playing = true
        openChapter(index, anchor, resumeSaved, cfi, elapsedOverride = elapsedMs, serverSeconds = serverSeconds, userJump = elapsedMs != null)
    }

    private fun openChapter(index: Int, anchor: String?, resumeSaved: Boolean, cfi: String? = null, elapsedOverride: Int? = null,
        serverSeconds: Double? = null, userJump: Boolean = false) {
        flushListeningStats()
        listeningMeter.reset()
        val opened = activeBook ?: return
        val ctx = context ?: return
        job?.cancel()
        load?.cancel()
        chapterSearch?.cancel()
        retryStep = null
        narration?.close()
        narration = null
        requestedChapter = ChapterRequest(index, anchor, resumeSaved, cfi, elapsedOverride, serverSeconds, userJump)
        heldAnchor = anchor
        if (elapsedOverride == null) {
            heldFraction = 0.0
            rewindOnPlay = false
            replayUntilMs = 0
        }
        sampleClock(-1, 0)
        if (elapsedOverride == null || chapter != index) progress = null
        failureMessage = null
        noNarration = false
        loading = true
        chapter = index
        awaitingPlay = false
        explicitSeek = userJump
        if (connectingOutput != null || switchingToPhone) return
        val remoteGeneration = outputId?.let { AirPlaySender.generation }
        if (remoteGeneration != null) AirPlaySender.metadata(opened.publication.title, opened.publication.author)
        lastCheckpointMs = -1
        lastCheckpointFinished = false
        finishedTitle = false
        hasPlaybackProgress = false
        val key = keyOf(opened.file.absolutePath)
        val publication = opened.publication
        fillBuffer?.cancel()
        if (streamingBuffer?.book !== publication) releaseBuffer()
        if (userJump) levels.forget()
        val scan = listenMode
        job = scope.launch {
            try {
                val target = if (scan) withContext(Dispatchers.IO) { publication.findNarratedSection(index, 1) } else index
                if (target != index && scan && !listenMode) {
                    openChapter(index, anchor, resumeSaved, cfi, elapsedOverride, serverSeconds, userJump)
                    return@launch
                }
                if (target != null && target != index) {
                    // An anchor, CFI and elapsed time belong to their original spine document.
                    openChapter(target, null, false, userJump = userJump)
                    return@launch
                }
                val marks = if (target == null) emptyList() else withContext(Dispatchers.IO) {
                    publication.cues(publication.spine[index]).also { cues ->
                        // Narration still works if a damaged XHTML resource has no usable text locator.
                        try { publication.prepareNarrationLocations(index, cues) } catch (_: Exception) { }
                    }
                }
                if (marks.isEmpty()) {
                    loading = false
                    noNarration = true
                    pause()
                    return@launch
                }
                val resolvedAnchor = anchor ?: cfi?.let { withContext(Dispatchers.IO) { publication.narrationAnchor(index,it,marks) } }
                val marked = resolvedAnchor?.let { target -> marks.indexOfFirst { it.fragment == target }.takeIf { it >= 0 } }
                val saved = prefs?.getInt("$key.cue.$index", 0) ?: 0
                val fallback = if (resumeSaved && anchor == null && cfi == null) saved else 0
                val engine = Narration(ctx, marks, marked ?: fallback, ::sampleClock,
                    ::onFailure, levels, remoteGeneration, nextSectionUsesAudio = { audio ->
                        withContext(Dispatchers.IO) {
                            try { publication.nextSectionUsesAudio(index, audio) }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (_: Exception) { true } // Keep the clip boundary if the next overlay cannot be checked.
                        }
                    }) {
                    localEqualizerUnavailable = it
                }
                narration = engine
                if (elapsedOverride != null) {
                    engine.seek(elapsedOverride)
                } else if (serverSeconds != null && anchor != null && marked != null) {
                    val cue = marks[marked]
                    elapsedWithinCue(serverSeconds, publication.narrationSeconds(index, anchor),
                        cue.end - cue.start, engine.progress().elapsedMs)?.let(engine::seek)
                } else if (resumeSaved && cfi == null) {
                    val exact = matchingAudioElapsed(prefs?.getInt("$key.elapsed.$index", -1) ?: -1,
                        marks.getOrNull(saved)?.fragment, anchor, cfi)
                    if (exact != null) {
                        replayUntilMs = prefs?.getInt("$key.replayUntil.$index", 0) ?: 0
                        engine.seek(resumePosition(exact))
                    } else if (marked != null) {
                        engine.seek(resumePosition(engine.progress().elapsedMs))
                    }
                }
                if (index == 0 && elapsedOverride == null && (serverSeconds ?: 0.0) <= 0.0 &&
                    engine.progress().elapsedMs == 0 && (prefs?.getInt("$key.elapsed.0", -1) ?: -1) <= 0) {
                    val intro = (journal?.introSeconds ?: 0) * 1000
                    if (intro in 1 until engine.progress().durationMs) engine.seek(intro)
                }
                progress = engine.progress()
                playbackOrigin = progress
                // Browsing a saved position must not start a service, take audio focus or fill the
                // network buffer. Keep the clock available for scrubbing until Play is pressed.
                if (!playing && !userJump) {
                    awaitingPlay = true
                    loading = false
                    snapshotFlow { playing }.first { it }
                    awaitingPlay = false
                }
                attach(opened, engine, userJump)
                var lastUI = 0L
                var nextFill = 0L
                while (isActive) {
                    if (!playing) snapshotFlow { playing }.first { it }
                    val now = SystemClock.elapsedRealtime()
                    if (sleepUntil != 0L && now >= sleepUntil) expireTimer()
                    if (playing && !loading && !failed && !engine.finished) {
                        if (engine.tick()) attach(opened, engine)
                        if (engine.finished) {
                            hasPlaybackProgress = true
                            if (chapter == opened.publication.spine.lastIndex) finishedTitle = true
                            checkpoint()
                            if (sleepEndChapter) {
                                recordPosition(AudioCheckpoint.Timer)
                                sleep(0)
                                val hasMoreNarration = (chapter + 1 until publication.spine.size).any(publication::mayHaveNarration)
                                if (hasMoreNarration) pause() else finishBook()
                            } else stepChapter(1, completed = true)
                            if (!isActive) return@launch
                        }
                        if (now - lastPersist >= 10_000) checkpoint()
                        val buffer = streamingBuffer
                        if (buffer != null && publication.audioStream != null && now >= nextFill && fillBuffer?.isActive != true && !loading) {
                            nextFill = now + 5_000
                            val cue = engine.index
                            val position = buffer.position
                            val horizon = streamWindowMs(speed)
                            fillBuffer = scope.launch {
                                try {
                                    val window = withContext(Dispatchers.IO) {
                                        listeningWindow(index, cue, position, horizon, publication.spine.size) { i ->
                                            if (i == index) marks else publication.cues(publication.spine[i])
                                        }
                                    }
                                    publication.keepBufferedChapters(window)
                                    buffer.queue(window.paths)
                                    for ((i, cues) in window.chapters) {
                                        if (i != index) withContext(Dispatchers.IO) {
                                            publication.prepareNarrationLocations(i, cues)
                                        }
                                    }
                                    publication.keepBufferedChapters(window)
                                } catch (cancel: CancellationException) { throw cancel }
                                  catch (_: Exception) { /* Current playback can consume the existing buffer. */ }
                            }
                        }
                    }
                    if (isActive && !failed && now - lastUI >= 250) {
                        progress = engine.progress()
                        if (playing && !loading && !failed && progress != playbackOrigin) hasPlaybackProgress = true
                        sampleListeningStats(now)
                        lastUI = now
                        service?.refresh()
                    }
                    delay(when {
                        loading || failed -> 200L
                        !readerVisible -> 100L
                        listenMode -> 50L
                        else -> 32L
                    })
                }
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { if (isActive) chapterFailure() }
        }
    }

    private fun attach(opened: OpenBook, engine: Narration, userJump: Boolean = false) {
        val ctx = context ?: return
        load?.cancel()
        loading = true
        load = scope.launch {
            try {
                engine.setPlaying(playing, speed)
                val source = opened.publication.audioStream
                val path = engine.audio
                val local = if (outputId == null) {
                    streamingBuffer ?: StreamingBuffer(ctx, opened.publication, levels).also { streamingBuffer = it }
                } else null
                if (source != null && local != null) {
                    retryStreamOpen {
                        // Bound initial preparation only. A playing book keeps its tunnel buffer.
                        if (withTimeoutOrNull(20_000L) { engine.attach(local); true } != true) {
                            local.reset()
                            throw java.io.IOException("Stream preparation timed out")
                        }
                    }
                } else if (source != null) {
                    val stream = withContext(Dispatchers.IO) { source(path) }
                    engine.attachRemote(stream) { source(path) }
                } else if (local != null && local.reuseDownload(path)) {
                    engine.attach(local)
                } else {
                    val part = File.createTempFile("audilege-audio-", ".part", ctx.cacheDir)
                    var retained = false
                    try {
                        withContext(Dispatchers.IO) {
                            val input = opened.publication.open(path) ?: error("Missing audio file")
                            input.use { from -> part.outputStream().use { to -> from.copyTo(to) } }
                        }
                        if (local != null) engine.attach(local, part) else engine.attachRemote(part)
                        retained = true
                    } finally { if (!retained) part.delete() }
                }
                engine.setPlaying(playing, speed)
                loading = false
                if (userJump) {
                    hasPlaybackProgress = true
                    checkpoint(syncNow = !playing)
                }
                service?.refresh(force = true)
            } catch (cancel: CancellationException) { throw cancel }
              catch (failure: Exception) {
                  if (isActive && narration === engine) {
                      android.util.Log.w("AudilegePlayback", "Audio preparation failed: " +
                          failure.javaClass.simpleName + " at " + failure.stackTrace.firstOrNull())
                      onFailure()
                  }
              }
        }
    }

    private fun onFailure() {
        if (outputId != null) {
            leaveRoute(if (AirPlaySender.connected) R.string.route_audio_failed else R.string.route_lost, resumeOnPhone = false)
            return
        }
        chapterFailure()
    }

    private fun chapterFailure(message: Int = R.string.audio_error) {
        fillBuffer?.cancel()
        failureMessage = message
        noNarration = false
        loading = false
        pause()
    }

    fun toggle() { if (playing) pause() else resume() }

    private fun resumePosition(positionMs: Int): Int {
        val opened = activeBook
        if (opened != null && !opened.publication.audioOnly && prefs?.getBoolean("sentenceResume", false) == true &&
            pausedAt > 0 && SystemClock.elapsedRealtime() - pausedAt >= 30_000) {
            narration?.sentenceStart(maxOf(positionMs, replayUntilMs), opened.publication.sentenceGroups(chapter))?.let {
                replayUntilMs = maxOf(positionMs, replayUntilMs)
                return it.coerceIn(0, positionMs)
            }
        }
        val rewind = prefs?.getInt("resumeRewindSeconds", 0) ?: 0
        val target = resumeAfterPauseMs(positionMs, replayUntilMs, rewind)
        replayUntilMs = if (rewind > 0) maxOf(positionMs, replayUntilMs) else 0
        return target
    }

    fun resume() {
        val opened = activeBook ?: return
        if (playing) return
        if (sleepUntil != 0L && SystemClock.elapsedRealtime() >= sleepUntil) sleep(0)
        if (!requestFocus()) { failureMessage = R.string.audio_focus_unavailable; return }
        if (!requestService()) { chapterFailure(R.string.playback_service_unavailable); return }
        playing = true
        if (connectingOutput != null || switchingToPhone || chapterSearch?.isActive == true) {
            if (rewindOnPlay) requestedChapter?.let { request ->
                request.elapsed?.let { requestedChapter = request.copy(elapsed = resumePosition(it)) }
            }
            rewindOnPlay = false
            service?.refresh(force = true)
            return
        }
        val step = retryStep
        if (failed && step != null) {
            stepChapter(step, completed = narration?.finished == true)
        } else if (narration?.finished == true && canChapterBy(1)) {
            stepChapter(1, completed = true)
        } else if (failed || job?.isActive != true || (narration == null && !loading) || narration?.finished == true) {
            val completed = narration?.finished == true
            val engine = narration
            if (engine == null && requestedChapter != null) reopenRequested()
            else if (engine != null && !completed)
                openChapter(chapter, engine.anchor, false, elapsedOverride = progress?.elapsedMs, userJump = explicitSeek)
            else openChapter(chapter, null, !completed)
        } else narration?.let { engine ->
            if (rewindOnPlay) {
                val position = engine.progress().elapsedMs
                val target = resumePosition(position)
                if (target != position) {
                    if (engine.seek(target)) attach(opened, engine)
                    progress = engine.progress()
                }
            }
            engine.setPlaying(true, speed)
        }
        rewindOnPlay = false
        service?.refresh(force = true)
    }

    fun pause(releaseFocus: Boolean = true) {
        if (playing && !loading && !failed &&
            runCatching { narration?.progress()?.let { it != playbackOrigin } }.getOrNull() == true) {
            hasPlaybackProgress = true
        }
        sampleListeningStats(SystemClock.elapsedRealtime())
        listeningMeter.reset()
        if (playing) {
            rewindOnPlay = releaseFocus && !loading && !failed && narration?.finished == false
            pausedAt = if (rewindOnPlay) SystemClock.elapsedRealtime() else 0
        }
        playing = false
        runCatching { narration?.setPlaying(false, speed) }
        if (!failed && !loading) runCatching { narration?.progress() }.getOrNull()?.let { progress = it }
        if (releaseFocus) abandonFocus()
        checkpoint(syncNow = true)
        requestStatisticsSync(force = true)
        service?.refresh(force = true)
    }

    fun changeSpeed(value: Float) {
        speed = value.coerceIn(0.75f, 2f)
        journal?.rate = speed
        if (playing && !loading) narration?.setPlaying(true, speed)
        service?.refresh(force = true)
    }

    fun seekAnchor(anchor: String): Boolean {
        if (loading || failed || job?.isActive != true) return false
        val elapsed = narration?.timeForAnchor(anchor) ?: return false
        seekTo(elapsed)
        if (!playing) resume()
        return true
    }

    private var previousPosition by mutableStateOf<Pair<Int, Int>?>(null)
    val canUndoJump: Boolean get() = previousPosition != null && !loading

    fun recordPosition(reason: AudioCheckpoint) {
        if (failed || loading) return
        val elapsed = narration?.progress()?.elapsedMs ?: return
        journal?.record(chapter, elapsed, reason)
        if (reason == AudioCheckpoint.Jump) previousPosition = chapter to elapsed
    }

    fun undoJump() {
        val (previousChapter, elapsed) = previousPosition ?: return
        if (loading) return
        previousPosition = null
        if (previousChapter == chapter && !failed) seekTo(elapsed, remember = false)
        else openChapter(previousChapter, null, false, elapsedOverride = elapsed, userJump = true)
    }

    fun seekTo(elapsedMs: Int, remember: Boolean = true) {
        val engine = narration ?: return
        if (failed || loading) return
        val opened = activeBook ?: return
        val current = engine.progress()
        if (remember && elapsedMs.coerceIn(0, current.durationMs) != current.elapsedMs) recordPosition(AudioCheckpoint.Jump)
        rewindOnPlay = false
        replayUntilMs = 0
        sampleListeningStats(SystemClock.elapsedRealtime())
        listeningMeter.reset()
        hasPlaybackProgress = true
        explicitSeek = true
        if (engine.seek(elapsedMs) && !awaitingPlay) attach(opened, engine, userJump = true)
        progress = engine.progress()
        checkpoint(syncNow = !playing)
        service?.refresh(force = true)
    }

    fun skip(direction: Int) = seekTo((progress?.elapsedMs ?: 0) + direction * skipSeconds * 1000, remember = false)

    fun canChapterBy(direction: Int): Boolean {
        val book = activeBook?.publication ?: return false
        if (loading) return false
        if (direction != 1 && direction != -1) return false
        val start = chapter + direction
        if (!listenMode) return start in book.spine.indices
        val candidates = if (direction == 1) start..book.spine.lastIndex else start downTo 0
        return candidates.any(book::mayHaveNarration)
    }

    fun chapterBy(delta: Int) = stepChapter(delta, completed = false)

    fun selectChapter(index: Int, anchor: String?, elapsedMs: Int? = null) {
        val book = activeBook?.publication ?: return
        if (index !in book.spine.indices) return
        recordPosition(AudioCheckpoint.Jump)
        checkpoint()
        openChapter(index, anchor, false, elapsedOverride = elapsedMs, userJump = true)
    }

    private fun stepChapter(direction: Int, completed: Boolean) {
        val book = activeBook?.publication ?: return
        if (!canChapterBy(direction)) {
            if (completed) finishBook()
            return
        }
        if (!completed) recordPosition(AudioCheckpoint.Jump)
        checkpoint()
        val start = chapter + direction
        if (!listenMode && !completed) {
            openChapter(start, null, false, userJump = true)
            return
        }
        chapterSearch?.cancel()
        narration?.setPlaying(false, speed)
        loading = true
        failureMessage = null
        chapterSearch = scope.launch {
            try {
                val target = withContext(Dispatchers.IO) { book.findNarratedSection(start, direction) }
                loading = false
                retryStep = null
                if (target != null) openChapter(target, null, false, userJump = !completed)
                else if (completed) finishBook()
                else if (playing) narration?.setPlaying(true, speed)
                service?.refresh(force = true)
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) {
                  retryStep = direction
                  chapterFailure()
              }
        }
    }

    data class Completion(val file: File, val queueId: Long?)
    var completion: Completion? by mutableStateOf(null)
        private set

    fun consumeCompletion(event: Completion) {
        if (completion === event) completion = null
    }

    private fun finishBook() {
        val finished = activeBook ?: return
        val online = finished.online?.takeIf { it.catalog.supportsSharedQueue }
        finishedTitle = true
        lastCheckpointMs = -1
        pause()
        stop(savePosition = false)
        completion = Completion(finished.file, online?.detail?.id)
        // The queue is a reading list. Never open another title as a side effect of finishing one.
        if (online != null) scope.launch(Dispatchers.IO) {
            try { online.catalog.queue("queue", online.detail.id, remove = true) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* An offline queue must not hold the player open. */ }
        }
    }

    private fun expireTimer() {
        sleep(0)
        if (playing) {
            recordPosition(AudioCheckpoint.Timer)
            pause()
        } else resumeAfterFocus = false
    }

    fun sleep(minutes: Int) {
        sleepJob?.cancel()
        sleepJob = null
        sleepEndChapter = minutes < 0
        sleepUntil = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0L
        if (minutes > 0) sleepJob = scope.launch {
            delay(minutes * 60_000L)
            expireTimer()
        }
    }

    fun savePosition(file: File) {
        if (activeBook?.file == file) checkpoint()
    }

    private fun progressCandidate(book: OpenBook, engine: Narration, at: TrackProgress): org.json.JSONObject? {
        val candidate = book.publication.progressPayload(chapter, null, engine.anchor, engine.fractionAt(at), true,
            if (listenEligible) Mode.Listen else Mode.Follow, engine.offsetInCueMs(at))
        if (explicitSeek && !finishedTitle) candidate?.put("explicitSeek", true)
        return if (finishedTitle) candidate?.put("percentage", 100.0) else candidate
    }

    private fun checkpoint(syncNow: Boolean = false) {
        flushListeningStats()
        if (failed || loading) return
        val book = activeBook ?: return
        val engine = narration ?: return
        val key = keyOf(book.file.absolutePath)
        val p = runCatching { engine.progress() }.getOrNull() ?: return
        lastPersist = SystemClock.elapsedRealtime()
        if (playing && p != playbackOrigin) hasPlaybackProgress = true
        if (hasPlaybackProgress && shouldStorePosition(chapter, p.elapsedMs, explicitSeek, finishedTitle) &&
            (lastCheckpointMs != p.elapsedMs || lastCheckpointFinished != engine.finished || explicitSeek)) {
            lastCheckpointMs = p.elapsedMs
            lastCheckpointFinished = engine.finished
            val chapterFraction = engine.fractionAt(p)
            val candidate = progressCandidate(book, engine, p)
            prefs?.edit()?.also {
                if (candidate != null) it.putString("$key.passage", candidate.toString())
                sync?.remote?.let { remote -> it.putString("$key.audioServer", remote.toString()) }
            }
                ?.putInt("$key.chapter",chapter)?.putInt("$key.cue.$chapter", engine.index)
                ?.also { edit -> book.publication.narrationAfter(chapter)?.let { after -> edit.putLong("$key.remainingSeconds", (after + p.durationMs - p.elapsedMs).coerceAtLeast(0)/1000) } }
                ?.putInt("$key.elapsed.$chapter",p.elapsedMs)
                ?.putInt("$key.replayUntil.$chapter", replayUntilMs.takeIf { it > p.elapsedMs } ?: 0)
                ?.putFloat("$key.shelfPercent", if (finishedTitle) 100f else
                    ((chapter + chapterFraction) * 100 / book.publication.spine.size).toFloat().coerceIn(0f,100f))
                ?.putLong("$key.shelfProgressAt", System.currentTimeMillis())
                ?.apply()
            candidate?.let { sync?.remember(it) }
            explicitSeek = false
        }
        val bridge = sync ?: return
        if (bridge.pending != null && (syncNow || (!readerVisible && lastPersist - lastProgressSync >= 60_000)) &&
            flushing.add(bridge)) scope.launch {
            lastProgressSync = SystemClock.elapsedRealtime()
            try {
                do {
                    val submitted = bridge.pending ?: break
                    val result = bridge.flush()
                } while (result == SyncState.Pending && bridge.pending !== submitted)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // The pending position is durable and retried by the next checkpoint or reconnect.
            } finally { flushing.remove(bridge) }
        }
    }

    fun stop(savePosition: Boolean = true) {
        completion = null
        sampleListeningStats(SystemClock.elapsedRealtime())
        if (savePosition) checkpoint(syncNow = true) else flushListeningStats()
        requestStatisticsSync(force = true)
        listeningMeter.reset()
        abandonFocus()
        job?.cancel()
        load?.cancel()
        chapterSearch?.cancel()
        chapterSearch = null
        retryStep = null
        job = null
        load = null
        narration?.close()
        narration = null
        val wasRouted = outputId != null || connectingOutput != null || switchingToPhone
        releaseBuffer()
        levels = LevelSession()
        ++routeRevision
        routeJob?.cancel()
        routeJob = null
        listenMode = false
        switchingToPhone = false
        outputId = null
        outputName = null
        connectingOutput = null
        outputError = null
        requestedChapter = null
        rewindOnPlay = false
        replayUntilMs = 0
        heldAnchor = null
        heldFraction = 0.0
        if (wasRouted) scope.launch { AirPlaySender.disconnect() }
        sync = null
        readerVisible = false
        activeBook = null
        journal = null
        pausedAt = 0
        previousPosition = null
        startPending = false
        playing = false
        failureMessage = null
        noNarration = false
        loading = false
        sampleClock(-1, 0)
        progress = null
        sleep(0)
        service?.stopSession()
    }

    private fun sampleListeningStats(now: Long) {
        val position = runCatching { narration?.progress()?.elapsedMs }.getOrNull() ?: 0
        pendingListeningMs += listeningMeter.sample(now, position, playing && !loading && !failed, speed)
    }

    private fun flushListeningStats() {
        val book = activeBook ?: return
        if (pendingListeningMs > 0) listeningStats?.record(book, pendingListeningMs)
        pendingListeningMs = 0
        requestStatisticsSync()
    }

    private fun requestStatisticsSync(force: Boolean = false) {
        val book = activeBook ?: return
        val endpoint = book.online?.catalog ?: return
        val store = listeningStats ?: return
        val profile = book.file.parentFile?.name ?: return
        val now = SystemClock.elapsedRealtime()
        if (statisticsSync?.isActive == true || (!force && now - lastStatisticsSync < 60_000)) return
        lastStatisticsSync = now
        statisticsSync = scope.launch { store.synchronize(profile, endpoint, discover = false) }
    }

    private fun requestService(): Boolean {
        val ctx = context ?: return false
        if (service?.foreground == true) return true
        try {
            ctx.startForegroundService(Intent(ctx, PlaybackService::class.java))
            startPending = true
            return true
        } catch (_: IllegalStateException) {
            return false
        }
    }

    private fun requestFocus(): Boolean {
        val ctx = context ?: return false
        val manager = ctx.getSystemService(AudioManager::class.java)
        if (focus != null) return true
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        resumeAfterFocus = playing || resumeAfterFocus
                        pause(releaseFocus = false)
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> if (resumeAfterFocus) {
                        resumeAfterFocus = false
                        resume()
                    }
                }
            }.build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focus = request
        return true
    }

    private fun abandonFocus() {
        resumeAfterFocus = false
        val old = focus ?: return
        focus = null
        context?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(old)
    }
}
