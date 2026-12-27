package dev.spliceleaf.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.net.Uri
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import androidx.media3.effect.*
import androidx.media3.transformer.*
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToLong

@androidx.media3.common.util.UnstableApi
internal object Movie {
    private fun JSONObject.number(key: String, fallback: Float = 0f) = optDouble(key, fallback.toDouble()).toFloat()

    private class Caption(val clip: JSONObject, width: Int, height: Int) : TextOverlay() {
        private val start = clip.getDouble("start")
        private val end = start + clip.getDouble("duration")
        private val style = clip.getJSONObject("typography")
        private val position = clip.getJSONObject("position")
        private val scale = position.number("scale", 1f) * style.number("size") / TEXT_SIZE_PIXELS
        private val settings = StaticOverlaySettings.Builder().setScale(scale, scale)
            .setBackgroundFrameAnchor(2 * position.number("x") / width, -2 * position.number("y") / height).build()
        private val empty = SpannableString(" ")
        private val label = SpannableString(clip.getString("text").ifEmpty { " " }).apply {
            val family = when (style.optString("font")) {
                "Menlo" -> "monospace"
                "Georgia" -> "serif"
                else -> "sans-serif"
            }
            setSpan(TypefaceSpan(family), 0, length, 0)
            setSpan(ForegroundColorSpan(Color.parseColor(style.getString("color"))), 0, length, 0)
            if (style.optInt("weight") >= 600) setSpan(StyleSpan(Typeface.BOLD), 0, length, 0)
        }
        override fun getText(timeUs: Long) = if (timeUs / 1e6 >= start && timeUs / 1e6 < end) label else empty
        override fun getOverlaySettings(timeUs: Long) = settings
    }

    private fun visuals(clip: JSONObject, width: Int, height: Int, layered: Boolean): List<Effect> {
        val values = clip.optJSONObject("effects") ?: JSONObject()
        val position = clip.getJSONObject("position")
        val effects = mutableListOf<Effect>()
        if (!layered) effects.add(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))
        val start = clip.number("start")
        val length = clip.number("duration")
        val keys = values.optJSONArray("keyframes")
        val zooms = mutableListOf(0f to values.number("zoom", 100f))
        if (keys != null) for (index in 0 until keys.length()) {
            val key = keys.getJSONObject(index)
            zooms.add(key.number("at") * length to key.number("zoom"))
        }
        zooms.add(length to values.number("zoomEnd", 100f))
        effects.add(MatrixTransformation { time ->
            val seconds = time / 1_000_000f - start
            val index = zooms.indexOfFirst { it.first >= seconds }.let { if (it < 0) zooms.lastIndex else maxOf(1, it) }
            val left = zooms[index - 1]
            val right = zooms[index]
            val fraction = ((seconds - left.first) / maxOf(0.001f, right.first - left.first)).coerceIn(0f, 1f)
            val scale = (if (layered) 1f else position.number("scale", 1f)) * (left.second + fraction * (right.second - left.second)) / 100
            Matrix().apply {
                setScale(scale, scale)
                if (!layered) postTranslate(2 * position.number("x") / width, -2 * position.number("y") / height)
            }
        })
        val saturation = values.number("saturation", 100f) / 100
        val contrast = values.number("contrast", 100f) / 100
        val bias = values.number("brightness") / 100 + (1 - contrast) / 2
        val enter = values.number("enter")
        val exit = values.number("exit")
        val tint = when (values.optString("transition")) {
            "White" -> floatArrayOf(1f, 1f, 1f)
            "Warm" -> floatArrayOf(1f, 0.7f, 0.45f)
            else -> floatArrayOf(0f, 0f, 0f)
        }
        effects.add(RgbMatrix { time, _ ->
            val seconds = time / 1_000_000f - start
            val mix = minOf(if (enter > 0) seconds / enter else 1f, if (exit > 0) (length - seconds) / exit else 1f).coerceIn(0f, 1f)
            val gain = contrast * mix
            fun offset(channel: Int) = mix * bias + (1 - mix) * tint[channel]
            val red = .213f * (1 - saturation) * gain
            val green = .715f * (1 - saturation) * gain
            val blue = .072f * (1 - saturation) * gain
            val chroma = saturation * gain
            floatArrayOf(red + chroma,red,red,0f, green,green + chroma,green,0f, blue,blue,blue + chroma,0f,
                offset(0),offset(1),offset(2),1f)
        })
        return effects
    }

    private fun JSONObject.end() = getDouble("start") + getDouble("duration")

    private fun lanes(clips: List<JSONObject>): List<List<JSONObject>> {
        return clips.groupBy { it.getInt("track") }.toSortedMap(reverseOrder()).values.flatMap { track ->
            val lanes = mutableListOf<MutableList<JSONObject>>()
            for (clip in track) {
                val lane = lanes.firstOrNull { it.last().end() <= clip.getDouble("start") + .000001 }
                if (lane == null) lanes.add(mutableListOf(clip)) else lane.add(clip)
            }
            lanes.reversed()
        }
    }

    private class Layers(val tracks: List<List<JSONObject>>, val width: Int, val height: Int) : VideoCompositorSettings {
        private val hidden = StaticOverlaySettings.Builder().setAlphaScale(0f).build()
        private var sizes = emptyList<Size>()

        override fun getOutputSize(inputSizes: List<Size>): Size {
            sizes = inputSizes.toList()
            return Size(width, height)
        }

        override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): StaticOverlaySettings {
            val time = presentationTimeUs / 1e6
            val clip = tracks[inputId].firstOrNull { it.getDouble("start") <= time && time < it.end() } ?: return hidden
            val position = clip.getJSONObject("position")
            val size = sizes[inputId]
            val scale = position.number("scale", 1f) * minOf(width.toFloat() / size.width, height.toFloat() / size.height)
            val horizontal = 2 * position.number("x") / width
            val vertical = -2 * position.number("y") / height
            val anchorX = horizontal.coerceIn(-1f, 1f)
            val anchorY = vertical.coerceIn(-1f, 1f)
            val offsetX = (anchorX - horizontal) * width / (scale * size.width)
            val offsetY = (anchorY - vertical) * height / (scale * size.height)
            if (offsetX !in -1f..1f || offsetY !in -1f..1f) return hidden
            return StaticOverlaySettings.Builder().setScale(scale, scale).setBackgroundFrameAnchor(anchorX, anchorY)
                .setOverlayFrameAnchor(offsetX, offsetY).build()
        }
    }

    private fun spacer(cache: File, length: Double, width: Int, height: Int): EditedMediaItem {
        val file = File(cache, "empty-frame.png")
        if (!file.isFile) {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.BLACK)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
        val source = MediaItem.Builder().setUri(Uri.fromFile(file)).setImageDurationMs((length * 1000).roundToLong()).build()
        val fit = Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT)
        return EditedMediaItem.Builder(source).setFrameRate(30).setEffects(Effects(emptyList(), listOf(fit))).build()
    }

    fun composition(request: JSONObject, cache: File, source: (String) -> File): Composition {
        val width = request.getInt("width")
        val height = request.getInt("height")
        val rows = request.getJSONArray("clips")
        val clips = List(rows.length()) { rows.getJSONObject(it) }.sortedBy { it.getDouble("start") }
        val visual = clips.filter { it.getString("kind") in listOf("video", "image") }
        val total = request.getDouble("duration")
        require(total > 0) { "Add a clip before exporting." }
        val sequences = mutableListOf<EditedMediaItemSequence>()
        val pictures = lanes(visual).ifEmpty { listOf(emptyList()) }
        val tracks = pictures + lanes(clips.filter { it.getString("kind") == "audio" })
        for ((index, track) in tracks.withIndex()) {
            val picture = index < pictures.size
            val sequence = EditedMediaItemSequence.Builder()
            var cursor = 0.0
            for (clip in track) {
                val gap = clip.getDouble("start") - cursor
                if (gap >= .001) {
                    if (picture) sequence.addItem(spacer(cache, gap, width, height))
                    else sequence.addGap((gap * 1e6).roundToLong())
                }
                val duration = clip.getDouble("duration")
                cursor = clip.getDouble("start") + duration
                val rate = clip.number("rate", 1f)
                val values = clip.optJSONObject("effects") ?: JSONObject()
                val file = source(clip.getString("media"))
                require(file.isFile) { "Source file missing" }
                val item = MediaItem.Builder().setUri(Uri.fromFile(file))
                val image = clip.getString("kind") == "image"
                if (image) item.setImageDurationMs((duration * 1000).roundToLong())
                else {
                    val start = clip.getDouble("offset")
                    item.setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs((start * 1000).roundToLong())
                        .setEndPositionMs(((start + duration * rate) * 1000).roundToLong()).build())
                }
                val effects = mutableListOf<Effect>()
                if (picture) {
                    if (rate != 1f) effects.add(SpeedChangeEffect(rate))
                    effects.addAll(visuals(clip, width, height, pictures.size > 1))
                }
                val level = if (values.optBoolean("muted")) 0 else values.optInt("gain", 100)
                val audio = Media.audio(100, rate)
                val fadeIn = values.optDouble("fadeIn", 0.0)
                val fadeOut = values.optDouble("fadeOut", 0.0)
                if (level != 100 || fadeIn > 0 || fadeOut > 0)
                    audio.add(AudioEnvelope(duration, fadeIn, fadeOut, level / 100.0))
                val edit = EditedMediaItem.Builder(item.build()).setRemoveVideo(!picture)
                    .setEffects(Effects(audio, effects))
                if (image) edit.setFrameRate(30)
                sequence.addItem(edit.build())
            }
            if (picture && total - cursor >= .001) sequence.addItem(spacer(cache, total - cursor, width, height))
            sequences.add(sequence.build())
        }
        val captions = clips.filter { it.getString("kind") == "text" }.sortedBy { it.getInt("track") }.map { Caption(it, width, height) }
        val result = Composition.Builder(sequences).experimentalSetForceAudioTrack(true)
        if (pictures.size > 1) result.setVideoCompositorSettings(Layers(pictures, width, height))
        if (captions.isNotEmpty()) result.setEffects(Effects(emptyList(), listOf(OverlayEffect(captions))))
        return result.build()
    }
}
