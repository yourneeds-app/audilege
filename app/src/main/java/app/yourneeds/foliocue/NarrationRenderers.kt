package app.yourneeds.foliocue

import android.content.Context
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/** Apply the same speech envelope in source time for streams, downloads and AirPlay.
 * Only the AirPlay sender consumes the time-stretched output and replaces it with silence. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class NarrationRenderers(
    context: Context,
    private val levels: LevelSession,
    private val sender: SenderProcessor? = null,
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
        // Preserve the device's channel layout locally. The remote sender expects mono or stereo.
        val chain = if (sender == null) NarrationChain(levels, null) else {
            val downmix = ChannelMixingAudioProcessor().apply {
                putChannelMixingMatrix(ChannelMixingMatrix.create(1, 1))
                putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2))
                for (channels in 3..6) putChannelMixingMatrix(ChannelMixingMatrix.createForConstantPower(channels, 2))
            }
            NarrationChain(levels, sender, downmix)
        }
        val sink = DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(chain)
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(false)
            .build()
        // Compressed passthrough would skip both levelling and the sender's PCM tap.
        return object : ForwardingAudioSink(sink) {
            override fun supportsFormat(format: Format): Boolean =
                format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)
            override fun getFormatSupport(format: Format): Int =
                if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
                else AudioSink.SINK_FORMAT_UNSUPPORTED
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class NarrationChain(
    levels: LevelSession,
    private val sender: SenderProcessor?,
    vararg preprocessors: AudioProcessor,
) : DefaultAudioSink.DefaultAudioProcessorChain(
    *preprocessors,
    LevelProcessor(levels),
) {
    override fun getAudioProcessors(): Array<AudioProcessor> {
        val processors = super.getAudioProcessors()
        return if (sender == null) processors else processors + sender
    }
}
