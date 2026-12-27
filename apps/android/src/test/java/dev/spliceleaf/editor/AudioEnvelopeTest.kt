package dev.spliceleaf.editor

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.media3.common.util.UnstableApi
class AudioEnvelopeTest {
    private val envelope = AudioEnvelope(1.0, .5, .5, 2.0)

    @Test fun stereoFramesAcrossBuffersAndFlush() {
        envelope.configure(AudioProcessor.AudioFormat(4, 2, C.ENCODING_PCM_16BIT))
        envelope.flush()
        fun process(): List<Int> {
            val input = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
            repeat(2) { input.putShort(20000).putShort(-20000) }
            input.flip()
            envelope.queueInput(input)
            val output = envelope.output
            return List(4) { output.short.toInt() }
        }
        assertEquals(listOf(0, 0, 20000, -20000), process())
        assertEquals(listOf(32767, -32768, 20000, -20000), process())
        envelope.flush()
        assertEquals(listOf(0, 0, 20000, -20000), process())
    }

    @Test fun floatInputClipsAtFullScale() {
        envelope.configure(AudioProcessor.AudioFormat(2, 1, C.ENCODING_PCM_FLOAT))
        envelope.flush()
        val input = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).putFloat(.8f).putFloat(.8f)
        input.flip()
        envelope.queueInput(input)
        val output = envelope.output
        assertEquals(0f, output.float, 0f)
        assertEquals(1f, output.float, 0f)
    }
}
