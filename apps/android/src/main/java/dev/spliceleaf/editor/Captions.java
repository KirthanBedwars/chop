package dev.spliceleaf.editor;

import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaCodec;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.json.JSONArray;
import org.json.JSONObject;

final class Captions {
    static Cut generate(Context context, Cut cut, String key) throws Exception {
        Cut.Clip clip = cut.clips.get(cut.selected);
        File file = File.createTempFile("speech", ".m4a", context.getCacheDir());
        try {
            long first = extract(context, clip, file);
            JSONArray segments = new JSONObject(Providers.transcribe(file, key)).getJSONArray("segments");
            if (segments.length() == 0) throw new IOException("No speech detected");
            Cut result = cut.copy();
            result.captions.removeIf(cue -> cue.source().equals(clip.uri()) && cue.start() < clip.end() && cue.end() > clip.start());
            for (int index = 0; index < segments.length(); index++) {
                JSONObject row = segments.getJSONObject(index);
                long start = first + Math.round(row.getDouble("start") * 1000);
                long end = Math.min(clip.end(), first + Math.round(row.getDouble("end") * 1000));
                if (end > start) result.captions.add(new Cut.Caption(clip.uri(), start, end, row.getString("text").trim()));
            }
            return result;
        } finally { file.delete(); }
    }

    private static long extract(Context context, Cut.Clip clip, File file) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(context, Uri.parse(clip.uri()), null);
            int track = 0;
            while (track < extractor.getTrackCount() && !"audio/mp4a-latm".equals(extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME))) track++;
            if (track == extractor.getTrackCount()) throw new IOException("Captions require AAC audio");
            extractor.selectTrack(track);
            extractor.seekTo(clip.start() * 1000, MediaExtractor.SEEK_TO_NEXT_SYNC);
            long first = extractor.getSampleTime();
            if (first < clip.start() * 1000 || first >= clip.end() * 1000) throw new IOException("No audio in selection");
            MediaMuxer muxer = new MediaMuxer(file.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            try {
                int output = muxer.addTrack(extractor.getTrackFormat(track));
                muxer.start();
                ByteBuffer buffer = ByteBuffer.allocateDirect(1024 * 256);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                long bytes = 0;
                while (extractor.getSampleTime() >= first && extractor.getSampleTime() < clip.end() * 1000) {
                    int size = extractor.readSampleData(buffer, 0);
                    if (size < 0) break;
                    bytes += size;
                    if (bytes > 23500000) throw new IOException("Audio exceeds 23 MB. Split the clip first.");
                    info.set(0, size, extractor.getSampleTime() - first, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                    muxer.writeSampleData(output, buffer, info);
                    if (!extractor.advance()) break;
                }
                muxer.stop();
                return first / 1000;
            } finally { muxer.release(); }
        } finally { extractor.release(); }
    }
}
