package dev.spliceleaf.editor

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.net.Uri
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.effect.*
import androidx.media3.transformer.*
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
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
            setSpan(ForegroundColorSpan(Color.parseColor(style.getString("color"))), 0, length, 0)
            if (style.optInt("weight") >= 600) setSpan(StyleSpan(Typeface.BOLD), 0, length, 0)
        }
        override fun getText(timeUs: Long) = if (timeUs / 1e6 >= start && timeUs / 1e6 < end) label else empty
        override fun getOverlaySettings(timeUs: Long) = settings
    }

    private fun visuals(clip: JSONObject, width: Int, height: Int): List<Effect> {
        val values = clip.optJSONObject("effects") ?: JSONObject()
        val position = clip.getJSONObject("position")
        val effects = mutableListOf<Effect>(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))
        val length = clip.number("duration")
        val keys = values.optJSONArray("keyframes")
        val zooms = mutableListOf(0f to values.number("zoom", 100f))
        if (keys != null) for (index in 0 until keys.length()) {
            val key = keys.getJSONObject(index)
            zooms.add(key.number("at") to key.number("zoom"))
        }
        zooms.add(length to values.number("zoomEnd", 100f))
        effects.add(MatrixTransformation { time ->
            val seconds = time / 1_000_000f
            val index = zooms.indexOfFirst { it.first >= seconds }.let { if (it < 0) zooms.lastIndex else maxOf(1, it) }
            val left = zooms[index - 1]
            val right = zooms[index]
            val fraction = ((seconds - left.first) / maxOf(0.001f, right.first - left.first)).coerceIn(0f, 1f)
            val scale = position.number("scale", 1f) * (left.second + fraction * (right.second - left.second)) / 100
            Matrix().apply {
                setScale(scale, scale)
                postTranslate(2 * position.number("x") / width, -2 * position.number("y") / height)
            }
        })
        val saturation = values.number("saturation", 100f) - 100
        if (saturation != 0f) effects.add(HslAdjustment.Builder().adjustSaturation(saturation).build())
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
            val seconds = time / 1_000_000f
            val mix = minOf(if (enter > 0) seconds / enter else 1f, if (exit > 0) (length - seconds) / exit else 1f).coerceIn(0f, 1f)
            val gain = contrast * mix
            fun offset(channel: Int) = mix * bias + (1 - mix) * tint[channel]
            floatArrayOf(gain,0f,0f,0f, 0f,gain,0f,0f, 0f,0f,gain,0f, offset(0),offset(1),offset(2),1f)
        })
        return effects
    }

    fun composition(request: JSONObject, source: (String) -> File): Composition {
        val width = request.getInt("width")
        val height = request.getInt("height")
        val rows = request.getJSONArray("clips")
        val clips = List(rows.length()) { rows.getJSONObject(it) }.sortedBy { it.getDouble("start") }
        val visual = clips.filter { it.getString("kind") in listOf("video", "image") }
        require(visual.isNotEmpty()) { "Add video or an image before exporting." }
        val sequences = mutableListOf<EditedMediaItemSequence>()
        val tracks = listOf(visual) + clips.filter { it.getString("kind") == "audio" }.groupBy { it.getInt("track") }.values
        for ((index, track) in tracks.withIndex()) {
            val sequence = EditedMediaItemSequence.Builder()
            var cursor = 0.0
            for (clip in track) {
                val gap = clip.getDouble("start") - cursor
                if (index > 0 && gap > 0.002) sequence.addGap((gap * 1e6).roundToLong())
                else require(abs(gap) < 0.003) { "Export needs one continuous picture track and no overlapping clips on an audio track." }
                val duration = clip.getDouble("duration")
                cursor = clip.getDouble("start") + duration
                val rate = clip.number("rate", 1f)
                val values = clip.optJSONObject("effects") ?: JSONObject()
                require(values.number("fadeIn") == 0f && values.number("fadeOut") == 0f) { "Audio fades are preview-only. Reset them to export." }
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
                if (index == 0) {
                    if (rate != 1f) effects.add(SpeedChangeEffect(rate))
                    effects.addAll(visuals(clip, width, height))
                }
                val level = if (values.optBoolean("muted")) 0 else values.optInt("gain", 100)
                val edit = EditedMediaItem.Builder(item.build()).setRemoveVideo(index > 0)
                    .setEffects(Effects(Media.audio(level, rate), effects))
                if (image) edit.setFrameRate(30)
                sequence.addItem(edit.build())
            }
            if (index == 0) require(cursor >= request.getDouble("duration") - 0.005) { "Shorten audio or text extending past the picture track." }
            sequences.add(sequence.build())
        }
        val captions = clips.filter { it.getString("kind") == "text" }.map { Caption(it, width, height) }
        val result = Composition.Builder(sequences)
        if (captions.isNotEmpty()) result.setEffects(Effects(emptyList(), listOf(OverlayEffect(captions))))
        return result.build()
    }
}
