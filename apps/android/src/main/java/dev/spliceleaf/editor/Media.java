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

    static Transformer render(Context context, Cut cut, File file, Transformer.Listener listener) {
        EditedMediaItemSequence.Builder sequence = new EditedMediaItemSequence.Builder();
        for (Cut.Clip clip : cut.clips) {
            sequence.addItem(new EditedMediaItem.Builder(item(clip)).setRemoveAudio(cut.muted).build());
        }
        Composition composition = new Composition.Builder(sequence.build()).build();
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
