package app.yourneeds.foliocue

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class LevelPipelineTest {
    private fun source(size: Int) = ShortArray(size) { i ->
        (sin(i * .05) * if (i < size / 2) 800.0 else 21000.0).toInt().toShort()
    }.apply { this[lastIndex] = -26548 }

    private fun pcm(x: ShortArray, from: Int = 0, to: Int = x.size) =
        ByteBuffer.allocateDirect((to - from) * 2).order(ByteOrder.nativeOrder()).apply {
            asShortBuffer().put(x, from, to - from)
        }

    private fun ByteBuffer.readSamples(): ShortArray {
        val x = ShortArray(remaining() / 2)
        asShortBuffer().get(x)
        position(limit())
        return x
    }

    private fun format(channels: Int) = AudioProcessor.AudioFormat(44100, channels, C.ENCODING_PCM_16BIT)

    // Exercise the real chain with the sender callback replaced by a backpressured receiver.
    private fun runChain(x: ShortArray, channels: Int, mode: LevelMode, airplay: Boolean): ShortArray {
        val received = ArrayList<Short>()
        var attempts = 0
        val sender = if (airplay) SenderProcessor(5, AirPlayClock(0, 1f, 0)) { block, rate, generation ->
            assertEquals(44100, rate)
            assertEquals(5L, generation)
            if (++attempts % 5 == 1) false else {
                received.addAll(block.toList())
                true
            }
        } else null
        val chain = NarrationChain(LevelSession().also { it.mode = mode }, sender)
        val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))
        pipeline.configure(format(channels))
        pipeline.flush()
        val local = ArrayList<Short>()
        fun consume() { local.addAll(pipeline.output.readSamples().toList()) }
        var n = 0
        while (n < x.size) {
            val end = minOf(n + 1117 * channels, x.size)
            val chunk = pcm(x, n, end)
            var retries = 0
            while (chunk.hasRemaining()) {
                check(retries++ < 15)
                pipeline.queueInput(chunk)
                consume()
            }
            n = end
        }
        pipeline.queueEndOfStream()
        var tries = 0
        while (!pipeline.isEnded) {
            check(tries++ < 30)
            consume()
        }
        pipeline.reset()
        assertEquals(x.size, local.size)
        if (!airplay) return local.toShortArray()
        assertTrue(local.all { it.toInt() == 0 })
        assertEquals(x.size * 2 / channels, received.size)
        return received.toShortArray()
    }

    @Test fun streamsDownloadsAndAirplayReceiveTheSameSignalIncludingTheLastPartialBlock() {
        for (channels in 1..2) {
            val x = source(25041 * channels)
            for (mode in LevelMode.entries) {
                val local = runChain(x, channels, mode, airplay = false)
                val sent = runChain(x, channels, mode, airplay = true)
                if (mode == LevelMode.Off) assertArrayEquals(x, local)
                else assertFalse(x.contentEquals(local))
                assertTrue(local.last() < 0)
                val expected = if (channels == 1) ShortArray(x.size * 2) { local[it / 2] } else local
                assertArrayEquals(expected, sent)
            }
        }
    }

    @Test fun liveChangesKeepEveryFrameAndSwitchingOffRestoresUnmodifiedInput() {
        val session = LevelSession()
        val processor = LevelProcessor(session)
        processor.configure(format(2))
        processor.flush()
        val x = source(7078)
        var total = 0
        val modes = LevelMode.entries + LevelMode.Off
        for (mode in modes) {
            session.mode = mode
            processor.queueInput(pcm(x))
            val y = processor.output.readSamples()
            total += y.size
            if (mode == LevelMode.Off) assertArrayEquals(x, y.takeLast(x.size).toShortArray())
        }
        processor.queueEndOfStream()
        assertTrue(processor.isEnded)
        assertEquals(x.size * modes.size, total)
    }

    @Test fun seekDropsLookaheadAndEndOfStreamDoesNotOverwriteUnreadOutput() {
        val processor = LevelProcessor(LevelSession().apply { mode = LevelMode.Balanced })
        processor.configure(format(1))
        processor.flush()
        processor.queueInput(pcm(source(300)))
        assertFalse(processor.output.hasRemaining())
        processor.flush()
        processor.queueInput(pcm(ShortArray(2243)))
        processor.queueEndOfStream()
        val first = processor.output.readSamples()
        val tail = processor.output.readSamples()
        assertTrue(first.isNotEmpty() && tail.isNotEmpty())
        assertArrayEquals(ShortArray(2243), first + tail)
        assertTrue(processor.isEnded)
    }
}
