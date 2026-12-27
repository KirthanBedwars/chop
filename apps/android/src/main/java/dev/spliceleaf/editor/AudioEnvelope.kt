package dev.spliceleaf.editor

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

@androidx.media3.common.util.UnstableApi
internal class AudioEnvelope(
    private val duration: Double,
    private val fadeIn: Double,
    private val fadeOut: Double,
    private val gain: Double
) : BaseAudioProcessor() {
    private var frame = 0L

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT)
            throw AudioProcessor.UnhandledAudioFormatException(input)
        return input
    }

    override fun onFlush() { frame = 0 }

    override fun queueInput(input: ByteBuffer) {
        val output = replaceOutputBuffer(input.remaining()).order(ByteOrder.nativeOrder())
        input.order(ByteOrder.nativeOrder())
        val format = inputAudioFormat
        val floating = format.encoding == C.ENCODING_PCM_FLOAT
        while (input.remaining() >= format.bytesPerFrame) {
            val seconds = frame.toDouble() / format.sampleRate
            val level = gain * minOf(1.0, if (fadeIn > 0) seconds / fadeIn else 1.0,
                if (fadeOut > 0) (duration - seconds) / fadeOut else 1.0).coerceAtLeast(0.0)
            repeat(format.channelCount) {
                if (floating) output.putFloat((input.float * level).coerceIn(-1.0, 1.0).toFloat())
                else output.putShort((input.short * level).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            frame++
        }
        output.flip()
    }
}
