package app.yourneeds.foliocue

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class LevelControllerTest {
    private val active = listOf(LevelMode.Gentle, LevelMode.Balanced, LevelMode.Night)

    private fun run(dsp: LevelController, x: ShortArray, mode: LevelMode, chunk: Int = x.size): ShortArray {
        val result = ShortArray(x.size)
        val out = ShortArray(chunk + dsp.maxPendingSamples)
        var written = 0
        var read = 0
        while (read < x.size) {
            val n = minOf(chunk, x.size - read)
            val samples = x.copyOfRange(read, read + n)
            val count = dsp.process(samples, n, mode, out)
            out.copyInto(result, written, 0, count)
            read += n
            written += count
            assertEquals(read - written, dsp.pendingSamples)
            assertTrue(dsp.pendingSamples in 0..dsp.maxPendingSamples)
        }
        val tail = dsp.drain(out)
        out.copyInto(result, written, 0, tail)
        assertEquals(x.size, written + tail)
        assertEquals(0, dsp.pendingSamples)
        assertEquals(0, dsp.drain(out))
        return result
    }

    @Test fun stereoMatchesPrototypeAcrossSpeechSilenceAndPeak() {
        // Deterministic two-channel sawtooth, measured with the original 44.1 kHz
        // floating point prototype. One LSB accommodates integer rounding differences.
        val source = ShortArray(2 * 88_237) { sample ->
            val i = sample / 2
            val level = when {
                i < 22_050 -> 18
                i < 32_000 -> 0
                i < 56_500 -> 310
                else -> 26
            }
            val phase = if (sample % 2 == 0) i % 101 - 50 else i % 83 - 41
            (phase * level).toShort()
        }
        source[2 * 57_884] = Short.MIN_VALUE
        val positions = intArrayOf(111, 3132, 9957, 21816, 32079, 33003, 38944, 55001, 56882,
            56980, 57601, 57884, 58169, 62130, 78942, 88198, 88199, 88236)
        val expected = listOf(
            intArrayOf(-721, -921, 183, -1116, 4606, 9822, 2250, 1453, -539,
                -591, -330, -21915, 765, -608, 234, -599, -575, 313),
            intArrayOf(-726, -1100, 274, -1912, 5935, 10132, 1165, 881, -329,
                -361, -202, -13414, 469, -376, 268, -830, -797, 436),
            intArrayOf(-732, -1293, 366, -2544, 5478, 7040, 715, 669, -252,
                -276, -155, -10283, 360, -291, 329, -1037, -996, 544),
        )
        for ((m, mode) in active.withIndex()) {
            val actual = run(LevelController(44_100, 2), source, mode, 514)
            for ((j, position) in positions.withIndex()) {
                assertEquals("$mode at $position", expected[m][j].toDouble(), actual[2 * position].toDouble(), 1.0)
            }
        }
    }

    @Test fun partialFinalBlocksAndRatesDoNotChangeTimingOrChannelBalance() {
        for (rate in listOf(3_200, 8_000, 11_025, 16_000, 22_050, 32_000, 44_100, 48_000, 96_000, 192_000)) {
            val x = ShortArray((rate / 7 + 37) * 2) { sample ->
                val value = (sample / 2 % 91 - 45) * 12
                (if (sample % 2 == 0) value else -value / 2).toShort()
            }
            x[x.size - 2] = Short.MIN_VALUE
            x[x.size - 1] = 16384
            val y = run(LevelController(rate, 2), x, LevelMode.Night, 134)
            assertArrayEquals(run(LevelController(rate, 2), x, LevelMode.Night), y)
            assertTrue(y[y.size - 2] < -10000)
            for (i in y.indices step 2) {
                assertTrue(abs(y[i] + 2 * y[i + 1]) <= 1)
                assertTrue(abs(y[i].toInt()) <= 26029)
            }
        }
    }

    @Test fun monoAndDuplicatedStereoMatchEvenWithSingleFrameChunks() {
        val x = ShortArray(4_201) { ((it % 47 - 23) * 19).toShort() }
        val duplicated = ShortArray(2 * x.size) { x[it / 2] }
        val y = run(LevelController(16_000, 1), x, LevelMode.Balanced, 1)
        val stereo = run(LevelController(16_000, 2), duplicated, LevelMode.Balanced, 430)
        assertArrayEquals(ShortArray(2 * y.size) { y[it / 2] }, stereo)
        for (mode in active) {
            val short = run(LevelController(44_100, 1), shortArrayOf(Short.MIN_VALUE), mode)
            assertEquals(-26029, short.single().toInt())
        }
    }

    @Test fun offIsBitExactAndSwitchingDoesNotDropOrDuplicateSamples() {
        val dsp = LevelController(48_000, 1)
        val x = ShortArray(65_536) { it.toShort() }
        assertArrayEquals(x, run(dsp, x, LevelMode.Off, 503))
        val out = ShortArray(x.size + dsp.maxPendingSamples)
        val tone = ShortArray(12_083) { if (it % 2 == 0) 500 else -500 }
        var consumed = 0
        var emitted = 0
        for (mode in active) {
            val count = dsp.process(tone, tone.size, mode, out)
            consumed += tone.size
            emitted += count
            assertEquals(consumed, emitted + dsp.pendingSamples)
            assertTrue(abs(out[count - 1].toInt()) > 500)
        }
        val pending = dsp.pendingSamples
        val n = dsp.process(x, x.size, LevelMode.Off, out)
        assertEquals(consumed + x.size, emitted + n)
        assertEquals(0, dsp.pendingSamples)
        assertEquals(500.0, out[pending - 1].toDouble(), 2.0)
        assertArrayEquals(x, out.copyOfRange(pending, n))
        assertEquals(0, dsp.drain(out))
    }

    @Test fun resetDropsBufferedAudioAndTrackTransferKeepsOnlyLevelHistory() {
        val previous = LevelController(44_100, 1)
        val x = ShortArray(44_100) { ((it % 100 - 50) * 12).toShort() }
        val last = run(previous, x, LevelMode.Balanced).last()
        assertTrue(last > x.last())
        val next = LevelController(48_000, 2)
        val test = shortArrayOf(x.last(), x.last())
        val out = ShortArray(next.maxPendingSamples + test.size)
        assertEquals(0, next.process(test, 2, LevelMode.Gentle, out))
        next.restoreFrom(previous)
        previous.reset()
        assertEquals(0, next.pendingSamples)
        assertEquals(last.toDouble(), run(next, test, LevelMode.Balanced)[0].toDouble(), 2.0)
        next.process(test, 2, LevelMode.Night, out)
        next.reset()
        assertEquals(0, next.drain(out))
        assertArrayEquals(test, run(next, test, LevelMode.Night))
    }

    @Test fun silenceDoesNotRaiseTheNoiseFloor() {
        for (mode in active) {
            val noise = ShortArray(48_000) { (it % 3 - 1).toShort() }
            assertArrayEquals(noise, run(LevelController(48_000, 1), noise, mode))
        }
    }
}
