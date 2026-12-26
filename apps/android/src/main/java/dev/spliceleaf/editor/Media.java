package dev.spliceleaf.editor;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.Transformer;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import androidx.media3.common.Effect;
import androidx.media3.common.audio.*;
import androidx.media3.effect.*;
import androidx.media3.transformer.Effects;
import android.text.SpannableString;
import android.graphics.Matrix;
import androidx.media3.common.util.Size;
import androidx.media3.common.VideoCompositorSettings;

@androidx.media3.common.util.UnstableApi
final class Media {
    static Cut.Clip inspect(Context context, Uri uri) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String name = "Video";
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) name = cursor.getString(0);
        }
        MediaMetadataRetriever metadata = new MediaMetadataRetriever();
        try {
            metadata.setDataSource(context, uri);
            if (!"yes".equals(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)))
                throw new IOException("No video track");
            long duration = Long.parseLong(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            resolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return new Cut.Clip(uri.toString(), name, 0, duration);
        } finally {
            metadata.release();
        }
    }

    static MediaItem item(Cut.Clip clip) {
        return new MediaItem.Builder().setUri(clip.uri()).setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clip.start())
                        .setEndPositionMs(clip.end()).build()).build();
    }

    private static List<AudioProcessor> audio(int level, float speed) {
        List<AudioProcessor> processors = new ArrayList<>();
        if (level != 100) {
            ChannelMixingAudioProcessor mixer = new ChannelMixingAudioProcessor();
            for (int channels = 1; channels <= 2; channels++)
                mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(channels, channels).scaleBy(level / 100f));
            processors.add(mixer);
        }
        if (speed != 1) {
            SonicAudioProcessor sonic = new SonicAudioProcessor();
            sonic.setSpeed(speed);
            processors.add(sonic);
        }
        return processors;
    }

    private static void track(List<EditedMediaItemSequence> tracks, String uri, int volume, long duration) {
        if (uri.isEmpty() || volume == 0) return;
        MediaItem source = new MediaItem.Builder().setUri(uri).setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setEndPositionMs(duration).build()).build();
        EditedMediaItem sound = new EditedMediaItem.Builder(source).setRemoveVideo(true)
                .setEffects(new Effects(audio(volume, 1), Collections.emptyList())).build();
        tracks.add(new EditedMediaItemSequence.Builder(sound).build());
    }

    private static TextOverlay label(Cut cut, boolean subtitles) {
        return new TextOverlay() {
            private int width = 720;
            private float scale = 1;
            private String previous;
            private SpannableString cached;

            @Override public void configure(androidx.media3.common.util.Size size) {
                width = size.getWidth();
                previous = null;
            }

            @Override public SpannableString getText(long timeUs) {
                String value = subtitles ? cut.captionAt(timeUs / 1000) : cut.title;
                if (!value.equals(previous)) {
                    previous = value;
                    cached = new SpannableString(value.isEmpty() ? " " : value);
                    cached.setSpan(new android.text.style.ForegroundColorSpan(0xffffffff), 0, cached.length(), 0);
                    if (!value.isEmpty()) cached.setSpan(new android.text.style.BackgroundColorSpan(0x99000000), 0, cached.length(), 0);
                    android.graphics.Paint paint = new android.graphics.Paint();
                    paint.setTextSize(TEXT_SIZE_PIXELS);
                    scale = Math.min(width / (subtitles ? 950f : 720f), width * 0.9f / Math.max(1, paint.measureText(cached.toString())));
                }
                return cached;
            }

            @Override public StaticOverlaySettings getOverlaySettings(long timeUs) {
                getText(timeUs);
                return new StaticOverlaySettings.Builder().setScale(scale, scale)
                        .setBackgroundFrameAnchor(0, subtitles ? -0.72f : 0.72f).build();
            }
        };
    }

    private static List<Effect> visuals(Context context, Cut cut) {
        List<Effect> effects = new ArrayList<>();
        if (cut.height > 0) effects.add(Presentation.createForHeight(cut.height));
        if (cut.filter.equals("mono")) effects.add(RgbFilter.createGrayscaleFilter());
        if (cut.filter.equals("invert")) effects.add(RgbFilter.createInvertedFilter());
        long duration = cut.duration();
        if (cut.zoomStart != 100 || cut.zoomEnd != 100) effects.add((MatrixTransformation) timeUs -> {
            float fraction = Math.min(1, timeUs / (1000f * duration));
            float zoom = (cut.zoomStart + fraction * (cut.zoomEnd - cut.zoomStart)) / 100f;
            Matrix matrix = new Matrix();
            matrix.setScale(zoom, zoom);
            return matrix;
        });
        if (cut.fadeMs > 0) effects.add((RgbMatrix) (timeUs, hdr) -> {
            double local = timeUs * (double) cut.speed / 1000;
            float gain = 1;
            for (Cut.Clip clip : cut.clips) {
                if (local <= clip.duration()) {
                    double ramp = Math.min(clip.duration() / 2.0, cut.fadeMs * cut.speed);
                    gain = (float) Math.max(0, Math.min(1, Math.min(local, clip.duration() - local) / ramp));
                    break;
                }
                local -= clip.duration();
            }
            return new float[]{gain,0,0,0, 0,gain,0,0, 0,0,gain,0, 0,0,0,1};
        });
        List<TextureOverlay> layers = new ArrayList<>();
        if (!cut.image.isEmpty()) layers.add(BitmapOverlay.createStaticBitmapOverlay(context, Uri.parse(cut.image),
                new StaticOverlaySettings.Builder().setBackgroundFrameAnchor(0.93f, 0.93f)
                        .setOverlayFrameAnchor(1, 1).setScale(0.25f, 0.25f).build()));
        if (!cut.title.isEmpty()) layers.add(label(cut, false));
        if (!cut.captions.isEmpty()) layers.add(label(cut, true));
        if (!layers.isEmpty()) effects.add(new OverlayEffect(layers));
        return effects;
    }

    static Transformer render(Context context, Cut cut, File file, Transformer.Listener listener) {
        EditedMediaItemSequence.Builder sequence = new EditedMediaItemSequence.Builder();
        for (Cut.Clip clip : cut.clips) {
            List<Effect> timing = new ArrayList<>();
            if (cut.speed != 1) timing.add(new SpeedChangeEffect(cut.speed));
            sequence.addItem(new EditedMediaItem.Builder(item(clip)).setRemoveAudio(cut.muted)
                    .setEffects(new Effects(audio(cut.originalLevel, cut.speed), timing)).build());
        }
        List<EditedMediaItemSequence> tracks = new ArrayList<>();
        if (!cut.inset.isEmpty()) {
            EditedMediaItem inset = new EditedMediaItem.Builder(MediaItem.fromUri(cut.inset)).setRemoveAudio(true).build();
            tracks.add(new EditedMediaItemSequence.Builder(inset).setIsLooping(true).build());
        }
        tracks.add(sequence.build());
        if (!cut.muted) {
            track(tracks, cut.music, cut.musicLevel, cut.duration());
            track(tracks, cut.voice, cut.voiceLevel, cut.duration());
        }
        Composition.Builder builder = new Composition.Builder(tracks);
        if (!cut.inset.isEmpty()) builder.setVideoCompositorSettings(new VideoCompositorSettings() {
            private float scale = 0.3f;
            @Override public Size getOutputSize(List<Size> sizes) {
                Size main = sizes.get(1), inset = sizes.get(0);
                scale = 0.32f * Math.min((float) main.getWidth() / inset.getWidth(), (float) main.getHeight() / inset.getHeight());
                return main;
            }
            @Override public StaticOverlaySettings getOverlaySettings(int input, long timeUs) {
                StaticOverlaySettings.Builder settings = new StaticOverlaySettings.Builder();
                if (input == 0) settings.setScale(scale, scale).setBackgroundFrameAnchor(-0.92f, -0.92f).setOverlayFrameAnchor(-1, -1);
                return settings.build();
            }
        });
        Composition composition = builder
                .setEffects(new Effects(Collections.emptyList(), visuals(context, cut))).build();
        Transformer transformer = new Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(listener).build();
        transformer.start(composition, file.getAbsolutePath());
        return transformer;
    }

    static void copy(ContentResolver resolver, File file, Uri target) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             OutputStream output = resolver.openOutputStream(target, "wt")) {
            if (output == null) throw new IOException("Destination unavailable");
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }
}
