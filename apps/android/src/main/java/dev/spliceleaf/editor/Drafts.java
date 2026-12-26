package dev.spliceleaf.editor;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class Drafts {
    private final SharedPreferences prefs;
    String id;

    Drafts(SharedPreferences prefs) {
        this.prefs = prefs;
        id = prefs.getString("active", UUID.randomUUID().toString());
    }

    List<String> ids() {
        List<String> keys = new ArrayList<>();
        for (String key : prefs.getAll().keySet()) if (key.startsWith("cut:")) keys.add(key.substring(4));
        keys.sort((left, right) -> Long.compare(prefs.getLong("time:" + right, 0), prefs.getLong("time:" + left, 0)));
        return keys;
    }

    String title(String key) { return prefs.getString("title:" + key, "Untitled"); }
    String prompt() { return prefs.getString("prompt:" + id, ""); }

    void save(Cut cut, String prompt) {
        JSONArray rows = new JSONArray();
        for (Cut.Clip clip : cut.clips) {
            rows.put(new JSONArray().put(clip.uri()).put(clip.name()).put(clip.start()).put(clip.end()));
        }
        try {
            JSONObject data = new JSONObject().put("clips", rows).put("index", cut.selected).put("mute", cut.muted);
            JSONArray cues = new JSONArray();
            for (Cut.Caption cue : cut.captions) cues.put(new JSONArray().put(cue.source()).put(cue.start()).put(cue.end()).put(cue.text()));
            data.put("cues", cues).put("title", cut.title).put("image", cut.image).put("music", cut.music).put("inset", cut.inset)
                    .put("voice", cut.voice).put("filter", cut.filter).put("height", cut.height).put("speed", cut.speed)
                    .put("musicLevel", cut.musicLevel).put("voiceLevel", cut.voiceLevel).put("originalLevel", cut.originalLevel)
                    .put("zoomStart", cut.zoomStart).put("zoomEnd", cut.zoomEnd).put("fade", cut.fadeMs);
            SharedPreferences.Editor editor = prefs.edit().putString("active", id).putString("prompt:" + id, prompt);
            if (!cut.clips.isEmpty() || !prompt.isEmpty() || prefs.contains("cut:" + id)) {
                editor.putString("cut:" + id, data.toString()).putLong("time:" + id, System.currentTimeMillis());
                if (!cut.clips.isEmpty()) editor.putString("title:" + id, cut.clips.get(0).name());
            }
            editor.apply();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    Cut load(String key) throws JSONException {
        Cut cut = new Cut();
        String saved = prefs.getString("cut:" + key, null);
        if (saved != null) {
            JSONObject data = new JSONObject(saved);
            JSONArray rows = data.getJSONArray("clips");
            for (int index = 0; index < rows.length(); index++) {
                JSONArray row = rows.getJSONArray(index);
                cut.clips.add(new Cut.Clip(row.getString(0), row.getString(1), row.getLong(2), row.getLong(3)));
            }
            cut.selected = Math.max(0, Math.min(data.getInt("index"), cut.clips.size() - 1));
            cut.muted = data.getBoolean("mute");
            cut.title = data.optString("title");
            cut.image = data.optString("image");
            cut.inset = data.optString("inset");
            cut.music = data.optString("music");
            cut.voice = data.optString("voice");
            cut.filter = data.optString("filter", "natural");
            cut.height = data.optInt("height");
            cut.speed = (float) data.optDouble("speed", 1);
            cut.musicLevel = data.optInt("musicLevel", 30);
            cut.voiceLevel = data.optInt("voiceLevel", 100);
            cut.originalLevel = data.optInt("originalLevel", 100);
            cut.zoomStart = data.optInt("zoomStart", 100);
            cut.zoomEnd = data.optInt("zoomEnd", 100);
            cut.fadeMs = data.optInt("fade");
            JSONArray cues = data.optJSONArray("cues");
            if (cues != null) for (int index = 0; index < cues.length(); index++) {
                JSONArray cue = cues.getJSONArray(index);
                cut.captions.add(new Cut.Caption(cue.getString(0), cue.getLong(1), cue.getLong(2), cue.getString(3)));
            }
        }
        id = key;
        return cut;
    }
}
