package app.yourneeds.foliocue

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

internal const val STREAM_WINDOW_MS = 300_000
internal fun streamWindowMs(speed: Float) = (STREAM_WINDOW_MS * speed).toLong()

/** One RAM-only sample queue per playing publication. Chapter changes can adopt its next period. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class StreamingBuffer(context: Context, val book: Publication, levels: LevelSession) {
    private var ownedFile: File? = null
    private val maximumBytes = (Runtime.getRuntime().maxMemory() / 6)
        .coerceIn(8L shl 20, 64L shl 20).toInt()
    private val control = object : DefaultLoadControl(
        DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), STREAM_WINDOW_MS, 2 * STREAM_WINDOW_MS,
        1500, 2500, maximumBytes, false, 0, false
    ) {
        override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
            parameters.bufferedDurationUs < streamWindowMs(parameters.playbackSpeed) * 1000 &&
                super.shouldContinueLoading(parameters)
    }
    private val player = ExoPlayer.Builder(context, NarrationRenderers(context, levels))
        .apply { if (book.audioStream != null) setLoadControl(control) }
        .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), false)
        .setWakeMode(if (book.audioStream == null) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
        .setPauseAtEndOfMediaItems(true).build()
    private var ready: CompletableDeferred<Unit>? = null
    private var closed = false
    private var generation = 0L
    var onError: (() -> Unit)? = null
    var onSession: ((Int) -> Unit)? = null
    val sessionId get() = player.audioSessionId
    val position get() = player.currentPosition.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    val duration get() = player.duration.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    var ended = false
        private set

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY || state == Player.STATE_ENDED) ready?.complete(Unit)
                if (state == Player.STATE_ENDED) ended = true
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) ended = true
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) { onSession?.invoke(audioSessionId) }
            override fun onPlayerError(error: PlaybackException) {
                if (ready?.completeExceptionally(IOException(error)) != true) onError?.invoke()
            }
        })
    }

    private suspend fun source(path: String): ProgressiveMediaSource {
        val resolve = requireNotNull(book.audioStream)
        val stream = withContext(Dispatchers.IO) { resolve(path) }
        val item = MediaItem.Builder().setMediaId(path).setUri(stream.url.toString()).build()
        return ProgressiveMediaSource.Factory(DataSource.Factory { OrbitAudioDataSource(stream) { resolve(path) } })
            .setLoadErrorHandlingPolicy(networkRetry).createMediaSource(item)
    }

    /** Consecutive overlay sections often refer to the same large entry in an EPUB. */
    fun reuseDownload(path: String): Boolean {
        val file = ownedFile ?: return false
        if (player.currentMediaItem?.mediaId == path && player.playerError == null && file.isFile) return true
        // Release the previous extraction before allocating the next one.
        reset()
        return false
    }

    suspend fun open(path: String, start: Int, file: File? = null) {
        generation++
        player.pause()
        ended = false
        val index = (player.currentMediaItemIndex.coerceAtLeast(0) until player.mediaItemCount)
            .firstOrNull { player.getMediaItemAt(it).mediaId == path }
        val signal = CompletableDeferred<Unit>()
        ready = signal
        try {
            if (file != null) {
                // A download can be an audio entry extracted from an EPUB. Keep the temporary
                // file available for Media3 to reopen on a seek until this source is replaced.
                val item = MediaItem.Builder().setMediaId(path).setUri(Uri.fromFile(file)).build()
                val local = ProgressiveMediaSource.Factory(FileDataSource.Factory()).createMediaSource(item)
                player.setMediaSource(local, start.toLong())
                ownedFile = file
            } else if (index == null || player.playerError != null) {
                player.setMediaSource(source(path), start.toLong())
            } else {
                if (index != player.currentMediaItemIndex || kotlin.math.abs(position - start) > 30 ||
                    player.playbackState == Player.STATE_ENDED) player.seekTo(index, start.toLong())
                if (index > 0) player.removeMediaItems(0, index)
            }
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (player.playbackState != Player.STATE_READY) signal.await()
        } finally { if (ready === signal) ready = null }
    }

    /** Resolve later files while there is connectivity. The player reads their samples into the same window. */
    suspend fun queue(paths: List<String>) {
        val revision = generation
        if (closed || player.currentMediaItem?.mediaId != paths.firstOrNull()) return
        var index = player.currentMediaItemIndex + 1
        for (path in paths.drop(1)) {
            if (index >= player.mediaItemCount || player.getMediaItemAt(index).mediaId != path) {
                val next = source(path)
                if (closed || revision != generation) return
                if (index < player.mediaItemCount) player.removeMediaItems(index, player.mediaItemCount)
                player.addMediaSource(next)
            }
            index++
        }
    }

    fun play(wanted: Boolean, speed: Float) {
        if (player.playbackParameters.speed != speed) player.setPlaybackSpeed(speed)
        player.playWhenReady = wanted && !ended
    }

    fun seek(ms: Int) {
        ended = false
        player.seekTo(ms.toLong())
    }

    fun detach() {
        generation++
        onError = null
        onSession = null
        player.pause()
    }

    fun reset() {
        detach()
        player.stop()
        player.clearMediaItems()
        ownedFile?.delete()
        ownedFile = null
    }

    fun close() {
        closed = true
        detach()
        player.release()
        ownedFile?.delete()
        ownedFile = null
        book.clearBufferedChapters()
    }

    private companion object {
        val networkRetry = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val disconnected = generateSequence<Throwable>(info.exception) { it.cause }.any {
                    it is SocketException || it is SocketTimeoutException || it is UnknownHostException || it is EOFException
                }
                return when {
                    disconnected -> info.errorCount.coerceIn(1, 10) * 1000L
                    info.errorCount > 3 -> C.TIME_UNSET
                    else -> super.getRetryDelayMsFor(info)
                }
            }
            override fun getMinimumLoadableRetryCount(dataType: Int) = Int.MAX_VALUE
        }
    }
}
