package app.yourneeds.foliocue

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/** One publication's setting and last drained envelope. Never transfer PCM to a new decoder. */
internal class LevelSession {
    @Volatile var mode = LevelMode.Off
        set(value) {
            if (value != field) forget()
            field = value
        }
    private val last = AtomicReference<LevelController?>()

    fun forget() { last.set(null) }
    fun complete(drained: LevelController) { last.set(drained) }
    fun begin(rate: Int, channels: Int): LevelController =
        LevelController(rate, channels).also { next ->
            last.getAndSet(null)?.let { next.restoreFrom(it) }
        }
}

/** Media3 keeps this in the graph even when bypassed, so no change requires a seek or reprepare. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LevelProcessor(private val session: LevelSession) : BaseAudioProcessor() {
    private var level: LevelController? = null
    private var source = ShortArray(0)
    private var result = ShortArray(0)
    private var tail = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.sampleRate in 100..768_000 && inputAudioFormat.channelCount in 1..2) inputAudioFormat
        else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun onFlush() {
        // A seek discards both lookahead and old audio. Only a drained EOS can carry over gain.
        level = null
        tail = 0
    }

    override fun onReset() {
        source = ShortArray(0)
        result = ShortArray(0)
    }

    override fun queueInput(input: ByteBuffer) {
        if (!input.hasRemaining()) return
        val mode = session.mode
        if (mode == LevelMode.Off && level == null) {
            // No DSP, conversion or delay for the default setting.
            replaceOutputBuffer(input.remaining()).put(input).flip()
            return
        }
        val channels = inputAudioFormat.channelCount
        val count = input.remaining() / (2 * channels) * channels
        if (count == 0) return
        val dsp = level ?: session.begin(inputAudioFormat.sampleRate, channels).also { level = it }
        if (source.size < count) source = ShortArray(count)
        if (result.size < count + dsp.maxPendingSamples) result = ShortArray(count + dsp.maxPendingSamples)
        input.order(ByteOrder.nativeOrder()).asShortBuffer().get(source, 0, count)
        input.position(input.position() + count * 2)
        val written = dsp.process(source, count, mode, result)
        if (written != 0) emit(written)
        if (mode == LevelMode.Off && dsp.pendingSamples == 0) level = null
    }

    private fun emit(count: Int) {
        val bytes = count * 2
        val buffer = replaceOutputBuffer(bytes)
        buffer.asShortBuffer().put(result, 0, count)
        buffer.limit(bytes)
    }

    override fun onQueueEndOfStream() {
        val dsp = level ?: return
        tail = dsp.drain(result)
        level = null
        if (session.mode != LevelMode.Off) session.complete(dsp)
    }

    // Do not overwrite an outstanding output buffer with the last partial control frame.
    override fun getOutput(): ByteBuffer {
        val ready = super.getOutput()
        if (ready.hasRemaining() || tail == 0) return ready
        emit(tail)
        tail = 0
        return super.getOutput()
    }

    override fun isEnded(): Boolean = tail == 0 && super.isEnded()
}
