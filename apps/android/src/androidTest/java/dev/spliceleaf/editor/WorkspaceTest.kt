package dev.spliceleaf.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.view.ViewGroup
import android.webkit.WebView
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@androidx.media3.common.util.UnstableApi
class WorkspaceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun launchSampleAndOpenTimeline() {
        ActivityScenario.launch(WorkspaceActivity::class.java).use { scenario ->
            fun evaluate(script: String): String {
                val complete = CountDownLatch(1)
                var result = ""
                scenario.onActivity { activity ->
                    val root = activity.findViewById<ViewGroup>(android.R.id.content)
                    (root.getChildAt(0) as WebView).evaluateJavascript(script) {
                        result = it
                        complete.countDown()
                    }
                }
                assertTrue(complete.await(10, TimeUnit.SECONDS))
                return result
            }
            fun waitFor(condition: String) {
                repeat(100) {
                    if (evaluate("Boolean($condition)") == "true") return
                    Thread.sleep(250)
                }
                fail("Expected $condition, got ${evaluate("document.body.innerText.slice(0,600)")}")
            }
            waitFor("document.querySelector('.guide-sample')")
            evaluate("document.querySelector('.guide-sample').click()")
            waitFor("document.querySelector('.open-timeline:not(:disabled)')")
            evaluate("document.querySelector('.open-timeline').click()")
            waitFor("document.querySelectorAll('.track-clip').length === 2")
            waitFor("document.querySelector('iframe').contentDocument.querySelector('video')?.readyState >= 2")
        }
    }

    @Test fun exportTimedLayerAndAudio() {
        val directory = context.cacheDir
        context.assets.open("Orbit.mp4").use { input -> File(directory, "Orbit.mp4").outputStream().use { input.copyTo(it) } }
        val marker = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        marker.eraseColor(Color.GREEN)
        File(directory, "marker.png").outputStream().use {
            assertTrue(marker.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        marker.recycle()
        val request = JSONObject("""{
            "width": 480, "height": 270, "duration": 2, "clips": [
              {"track":0,"start":0,"duration":2,"offset":0,"kind":"video","media":"Orbit.mp4",
               "position":{"x":0,"y":0,"scale":1},"effects":{"fadeIn":0.25,"fadeOut":0.25}},
              {"track":1,"start":0.5,"duration":1,"kind":"image","media":"marker.png",
               "position":{"x":0,"y":0,"scale":0.5}},
              {"track":2,"start":0.3,"duration":1.4,"kind":"text","text":"Test",
               "position":{"x":0,"y":60,"scale":1},"typography":{"size":36,"color":"#ffffff"}}
            ]
        }""")
        val file = File(directory, "instrumented.mp4")
        file.delete()
        val done = CountDownLatch(1)
        var failure: Exception? = null
        instrumentation.runOnMainSync {
            try {
                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) { done.countDown() }
                    override fun onError(composition: Composition, result: ExportResult, error: ExportException) {
                        failure = error
                        done.countDown()
                    }
                }
                Transformer.Builder(context).setVideoMimeType("video/avc").setAudioMimeType("audio/mp4a-latm")
                    .addListener(listener).build().start(Movie.composition(request, directory) { File(directory, it) }, file.path)
            } catch (error: Exception) {
                failure = error
                done.countDown()
            }
        }
        assertTrue("Timed out waiting for Media3", done.await(90, TimeUnit.SECONDS))
        failure?.let { throw it }
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.path)
            assertEquals("yes", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            assertEquals("yes", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            assertTrue(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 1900..2150)
            val middle = reader.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST)!!
            assertEquals(480, middle.width)
            assertEquals(270, middle.height)
            fun isGreen(pixel: Int) = Color.green(pixel) > 160 && Color.red(pixel) < 90 && Color.blue(pixel) < 90
            assertTrue("Missing image overlay", isGreen(middle.getPixel(240, 135)))
            assertFalse("Image overlay ignored scale", isGreen(middle.getPixel(40, 135)))
            for (time in listOf(200_000L, 1_800_000L)) {
                val frame = reader.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST)!!
                assertFalse("Image present outside the clip at $time", isGreen(frame.getPixel(240, 135)))
            }
            assertTrue("Missing white title", (170..220).any { row -> (180..300).any { column ->
                val pixel = middle.getPixel(column, row)
                minOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) > 205
            } })
        } finally { reader.release() }
    }
}
