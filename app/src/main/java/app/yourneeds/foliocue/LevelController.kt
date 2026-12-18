package app.yourneeds.foliocue

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Speech levelling for interleaved PCM16. All counts are samples (not bytes or channel frames).
 * Confined to one audio thread. No allocation, I/O or preference access while processing PCM.
 * The K-weighted signal is only used for metering. Both original channels receive the same gain.
 */
internal class LevelController(val sampleRate: Int, val channels: Int) {
    init {
        require(sampleRate in 100..768_000 && channels in 1..2)
    }

    private class Profile(
        val slowWeight: Double, val fastWeight: Double, val limit: Double,
        downSeconds: Double, upSeconds: Double, target: Double,
    ) {
        val down = 1.0 - exp(-.01 / downSeconds)
        val up = 1.0 - exp(-.01 / upSeconds)
        val reference = 10.0.pow((target + .691) / 10.0)
    }

    private companion object {
        // Long/short correction, gain bound (dB), down/up seconds and detector reference.
        val gentle = Profile(.40, .30, 3.5, .075, .530, -21.70)
        val balanced = Profile(.80, .75, 7.5, .045, .240, -22.25)
        val night = Profile(.97, .95, 9.5, .025, .165, -22.45)
        val gate = 10.0.pow((-49.0 + .691) / 10.0)
        val slowStep = 1.0 - exp(-.01 / 6.0)
        val release = exp(-.01 / .28)
        val ceiling = 10.0.pow(-2.0 / 20.0)
    }

    private class Block(size: Int) {
        val pcm = ShortArray(size)
        var count = 0
        var fromDb = 0.0
        var toDb = 0.0
        var trimDb = 0.0
    }

    // A gain ramp needs the peak of its own block plus two future blocks at *each*
    // endpoint. Its far endpoint therefore needs the third following block.
    private val blocks = Array(4) { Block(((sampleRate + 99) / 100) * channels) }
    val maxPendingSamples = blocks.size * blocks[0].pcm.size
    var pendingSamples = 0
        private set
    private var head = 0
    private var ready = 0
    private var remainder = 0
    private val left = KWeighting(sampleRate)
    private val right = KWeighting(sampleRate)
    private val window = DoubleArray(32)
    private var total = 0.0
    private var cursor = 0
    private var filled = 0
    private var quiet = 0
    private var profile: Profile? = null
    private var slow = 0.0
    private var gainDb = 0.0
    private var attenuation = 0.0
    private var startGain = 0.0
    private val fadeFrames = sampleRate / 50
    private var fadeIn = 0

    /** Drop delayed audio on a seek or change of publication. */
    fun reset() {
        for (b in blocks) b.count = 0
        head = 0
        ready = 0
        pendingSamples = 0
        remainder = 0
        left.clear()
        right.clear()
        window.fill(0.0)
        total = 0.0
        cursor = 0
        filled = 0
        quiet = 0
        profile = null
        slow = 0.0
        gainDb = 0.0
        attenuation = 0.0
        startGain = 0.0
        fadeIn = 0
    }

    /** Consecutive tracks may change sample rate or channel count. Never copy PCM or filter history. */
    fun restoreFrom(previous: LevelController) {
        require(previous !== this)
        reset()
        profile = previous.profile
        slow = previous.slow
        gainDb = previous.gainDb
        attenuation = previous.attenuation
    }

    /** Supply complete channel frames and a separate output buffer with room for pendingSamples too. */
    fun process(input: ShortArray, sampleCount: Int, mode: LevelMode, output: ShortArray): Int {
        require(sampleCount in 0..input.size && sampleCount % channels == 0)
        require(output.size >= sampleCount + pendingSamples && input !== output)
        if (sampleCount == 0) return 0
        val requested = when (mode) {
            LevelMode.Gentle -> gentle
            LevelMode.Balanced -> balanced
            LevelMode.Night -> night
            LevelMode.Off -> {
                // Return to dry on the delayed tail. All new samples, including full scale,
                // bypass both the level detector and peak limiter unchanged.
                val tail = if (profile == null) 0 else flush(output, fadeOut = true).also { reset() }
                fadeIn = fadeFrames
                input.copyInto(output, tail, 0, sampleCount)
                return tail + sampleCount
            }
        }
        if (profile == null) slow = requested.reference
        profile = requested
        var offset = 0
        var written = 0
        while (offset < sampleCount) {
            val b = block(ready)
            // Carry fractional frames so e.g. 22.05 kHz alternates 220 and 221.
            val size = ((sampleRate + remainder) / 100) * channels
            val take = minOf(sampleCount - offset, size - b.count)
            input.copyInto(b.pcm, b.count, offset, offset + take)
            b.count += take
            offset += take
            pendingSamples += take
            if (b.count == size) {
                remainder = (sampleRate + remainder) % 100
                analyse(b, requested)
                ready++
                if (ready == blocks.size) written += emit(output, written, 0)
            }
        }
        return written
    }

    /** Emit even a single final frame. Retain the envelope for a contiguous next track. */
    fun drain(output: ShortArray): Int = flush(output, fadeOut = false)

    private fun flush(output: ShortArray, fadeOut: Boolean): Int {
        require(output.size >= pendingSamples)
        val last = block(ready)
        if (last.count > 0) {
            analyse(last, checkNotNull(profile))
            ready++
        }
        val fade = if (fadeOut) minOf(fadeFrames, pendingSamples / channels) else 0
        var written = 0
        while (ready > 0) written += emit(output, written, fade)
        remainder = 0
        startGain = 0.0
        left.clear()
        right.clear()
        return written
    }

    private fun block(index: Int) = blocks[(head + index) % blocks.size]

    private fun analyse(b: Block, p: Profile) {
        var peak = 0.0
        var sum = 0.0
        var i = 0
        while (i < b.count) {
            val l = b.pcm[i++] / 32768.0
            val r = if (channels == 1) l else b.pcm[i++] / 32768.0
            peak = maxOf(peak, abs(l), abs(r))
            val u = left.sample(l)
            // Meter mono like the same recording duplicated to both AirPlay channels.
            val v = if (channels == 1) u else right.sample(r)
            sum += u * u + v * v
        }
        val energy = sum / (b.count / channels)
        total += energy
        total -= window[cursor]
        window[cursor] = energy
        cursor = (cursor + 1) % window.size
        filled = minOf(window.size, filled + 1)
        val moment = total / filled
        quiet = if (energy > gate) 0 else minOf(10, quiet + 1)
        b.fromDb = gainDb
        if (moment > gate && quiet < 10) {
            slow += slowStep * (moment - slow)
            val level = 10.0 * log10(slow / p.reference)
            val change = 10.0 * log10(moment / slow)
            val target = (-p.slowWeight * level - p.fastWeight * maxOf(-10.0, change)).coerceIn(-p.limit, p.limit)
            // Do not chase the noise floor during breathing pauses.
            if (target <= gainDb) gainDb += p.down * (target - gainDb)
            else if (energy > gate && moment > slow * .032) gainDb += p.up * (target - gainDb)
        }
        b.toDb = gainDb
        b.trimDb = if (peak == 0.0) 0.0 else
            minOf(0.0, 20.0 * log10(ceiling / peak) - maxOf(b.fromDb, b.toDb))
    }

    private fun trim(index: Int) = if (index < ready) block(index).trimDb else 0.0

    private fun emit(output: ShortArray, offset: Int, fadeOut: Int): Int {
        val b = block(0)
        if (startGain == 0.0) {
            attenuation = minOf(attenuation, trim(0), minOf(.74 * trim(1), .32 * trim(2)))
            startGain = 10.0.pow((b.fromDb + attenuation) / 20.0)
        }
        val hard = minOf(trim(0), trim(1))
        attenuation = minOf(attenuation * release, hard, minOf(.74 * trim(2), .32 * trim(3)))
        val endGain = 10.0.pow((b.toDb + attenuation) / 20.0)
        val delta = (endGain - startGain) / (b.count / channels)
        var i = 0
        while (i < b.count) {
            var gain = startGain + (i / channels) * delta
            if (fadeIn > 0) {
                gain += (1.0 - gain) * fadeIn / fadeFrames
                fadeIn--
            }
            if (fadeOut > 0) {
                val remaining = (pendingSamples - i) / channels
                if (remaining < fadeOut) gain = 1.0 + (gain - 1.0) * remaining / fadeOut
            }
            output[offset + i] = scale(b.pcm[i], gain)
            i++
            if (channels == 2) {
                output[offset + i] = scale(b.pcm[i], gain)
                i++
            }
        }
        startGain = endGain
        pendingSamples -= i
        b.count = 0
        head = (head + 1) % blocks.size
        ready--
        return i
    }

    private fun scale(sample: Short, gain: Double) =
        (sample * gain).roundToInt().coerceIn(-32768, 32767).toShort()

    /** Bilinear high shelf and high pass. Coefficients depend on the actual decoded rate. */
    private class KWeighting(rate: Int) {
        private val k = tan(PI * (1681.974450955533 / rate).coerceAtMost(.45))
        private val q = .7071752369554196
        private val h = 10.0.pow(3.999843853973347 / 20.0)
        private val m = h.pow(.4996667741545416)
        private val a = 1.0 + k / q + k * k
        private val b0 = (h + m * k / q + k * k) / a
        private val b1 = 2.0 * (k * k - h) / a
        private val b2 = (h - m * k / q + k * k) / a
        private val a1 = 2.0 * (k * k - 1.0) / a
        private val a2 = (1.0 - k / q + k * k) / a
        private val p = tan(PI * (38.13547087602444 / rate).coerceAtMost(.45))
        private val d = p / .5003270373238773
        private val d1 = 2.0 * (p * p - 1.0) / (1.0 + d + p * p)
        private val d2 = (1.0 - d + p * p) / (1.0 + d + p * p)
        private var z1 = 0.0
        private var z2 = 0.0
        private var z3 = 0.0
        private var z4 = 0.0

        fun sample(x: Double): Double {
            val u = b0 * x + z1
            z1 = b1 * x - a1 * u + z2
            z2 = b2 * x - a2 * u
            val v = u + z3
            z3 = -2.0 * u - d1 * v + z4
            z4 = u - d2 * v
            return v
        }

        fun clear() {
            z1 = 0.0
            z2 = 0.0
            z3 = 0.0
            z4 = 0.0
        }
    }
}
