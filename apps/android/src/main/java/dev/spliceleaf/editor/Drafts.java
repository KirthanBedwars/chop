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
        }
        id = key;
        return cut;
    }
}
