package dev.spliceleaf.editor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.transformer.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.media.MediaRecorder;
import android.content.pm.PackageManager;
import android.util.LruCache;

@androidx.media3.common.util.UnstableApi
public final class EditorActivity extends Activity implements Player.Listener {
    private static final int IMPORT = 1, EXPORT = 2;
    private static final int MUSIC = 3, IMAGE = 4, INSET = 5, MIC = 6, TERMUX = 7;
    private final Deque<Cut> future = new ArrayDeque<>();
    private Button redo;
    private TextView layers;
    private android.media.MediaRecorder recorder;
    private File recording;
    private AlertDialog recordingDialog;
    private final String[] keys = {"", ""};
    private final String[] models = {"gpt-4.1-mini", "claude-sonnet-4-5"};
    private static final int MINT = 0xffadfac4, INK = 0xff101614, PANEL = 0xff25302c;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService frames = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> thumbnails = new LruCache<>(48);
    private final Deque<Cut> history = new ArrayDeque<>();
    private final ProgressHolder progress = new ProgressHolder();
    private Drafts drafts;
    private Cut cut = new Cut();
    private ExoPlayer player;
    private Transformer transformer;
    private File renderFile;
    private AlertDialog exportDialog;
    private boolean busy, seeking;
    private LinearLayout timeline, controls;
    private HorizontalScrollView strip;
    private TextureView surface;
    private TextView clock, status, empty, heading;
    private Button play, mute, export, undo;
    private SeekBar seek;
    private EditText prompt;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        drafts = new Drafts(getSharedPreferences("drafts", MODE_PRIVATE));
        player = new ExoPlayer.Builder(this).build();
        player.addListener(this);
        buildScreen();
        open(drafts.id);
        if (state != null && !cut.clips.isEmpty()) player.seekTo(state.getLong("position"));
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private TextView text(String value, int size) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(0xffe6f0eb);
        label.setPadding(dp(4), dp(6), dp(4), dp(6));
        return label;
    }

    private void style(Button button, boolean active) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(active ? MINT : PANEL);
        shape.setCornerRadius(dp(12));
        button.setBackground(shape);
        button.setTextColor(active ? INK : 0xffe6f0eb);
    }

    private Button action(LinearLayout parent, String label, Runnable task) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setMinWidth(dp(54));
        button.setPadding(dp(12), dp(6), dp(12), dp(6));
        style(button, false);
        button.setOnClickListener(view -> { if (!busy) task.run(); });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMargins(dp(3), dp(4), dp(3), dp(4));
        parent.addView(button, params);
        return button;
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(INK);
        scroll.setFitsSystemWindows(true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(12), dp(10), dp(12), dp(24));
        scroll.addView(body);
        LinearLayout top = row();
        body.addView(top);
        top.addView(text("Spliceleaf", 19), new LinearLayout.LayoutParams(0, -2, 1));
        action(top, "Projects", this::projects);
        export = action(top, "Export", this::exportVideo);
        style(export, true);
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(0xff050706);
        body.addView(stage, -1, dp(Math.max(168, Math.min(360, getResources().getConfiguration().screenHeightDp / 3))));
        surface = new TextureView(this);
        stage.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        stage.addOnLayoutChangeListener((view, left, topEdge, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft || bottom - topEdge != oldBottom - oldTop)
                onVideoSizeChanged(player.getVideoSize());
        });
        player.setVideoTextureView(surface);
        empty = text("Start a cut\nChoose videos in playback order", 17);
        empty.setGravity(Gravity.CENTER);
        stage.addView(empty);
        LinearLayout transport = row();
        body.addView(transport);
        play = action(transport, "Play", () -> {
            if (player.isPlaying()) player.pause();
            else {
                if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0, 0);
                player.play();
            }
        });
        clock = text("", 13);
        clock.setGravity(Gravity.CENTER);
        transport.addView(clock, new LinearLayout.LayoutParams(0, -2, 1));
        undo = action(transport, "Undo", () -> { future.push(cut); cut = history.pop(); refresh(0); });
        redo = action(transport, "Redo", () -> { history.push(cut); cut = future.pop(); refresh(0); });
        seek = new SeekBar(this);
        seek.setMax(10000);
        seek.setContentDescription("Selected clip position");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { seeking = true; player.pause(); }
            public void onStopTrackingTouch(SeekBar bar) { seeking = false; }
            public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user && !cut.clips.isEmpty()) player.seekTo(current().duration() * value / 10000);
            }
        });
        body.addView(seek, -1, dp(42));
        LinearLayout header = row();
        body.addView(header);
        heading = text("Timeline", 16);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        style(action(header, "Add video", this::pick), true);
        strip = new HorizontalScrollView(this);
        timeline = row();
        strip.addView(timeline);
        body.addView(strip);
        HorizontalScrollView tools = new HorizontalScrollView(this);
        controls = row();
        tools.addView(controls);
        body.addView(tools);
        for (String command : new String[]{"Set in", "Split", "Set out", "Earlier", "Later", "Duplicate", "Delete"})
            action(controls, command, () -> edit(command));
        mute = action(controls, "Mute all", () -> edit(cut.muted ? "unmute" : "mute"));
        layers = text("", 13);
        layers.setTextColor(MINT);
        body.addView(layers);
        HorizontalScrollView studio = new HorizontalScrollView(this);
        LinearLayout options = row();
        studio.addView(options);
        body.addView(studio);
        action(options, "Layers", this::layerMenu);
        action(options, "Effects", this::effects);
        action(options, "Mix", this::mix);
        action(options, "Captions", this::subtitles);
        action(options, "Render preview", () -> { if (ready()) { player.pause(); render(null); } });
        LinearLayout assistant = row();
        body.addView(assistant);
        assistant.addView(text("Assistant", 15), new LinearLayout.LayoutParams(0, -2, 1));
        action(assistant, "AI chat", this::assistant);
        action(assistant, "Share", this::ask);
        LinearLayout composer = row();
        body.addView(composer);
        prompt = new EditText(this);
        prompt.setSingleLine();
        prompt.setTextSize(15);
        prompt.setHint("Try: keep first 5 seconds");
        prompt.setImeOptions(EditorInfo.IME_ACTION_DONE);
        prompt.setOnEditorActionListener((view, id, event) -> { submit(); return true; });
        composer.addView(prompt, new LinearLayout.LayoutParams(0, -2, 1));
        action(composer, "Apply", this::submit);
        status = text("", 14);
        status.setTextColor(MINT);
        body.addView(status);
        setContentView(scroll);
    }

    private void thumbnail(Button card, Cut.Clip clip) {
        String key = clip.uri() + "#" + clip.start();
        Consumer<Bitmap> display = frame -> card.setCompoundDrawablesWithIntrinsicBounds(null,
                new android.graphics.drawable.BitmapDrawable(getResources(), frame), null, null);
        Bitmap cached = thumbnails.get(key);
        if (cached != null) { display.accept(cached); return; }
        frames.execute(() -> {
            MediaMetadataRetriever reader = new MediaMetadataRetriever();
            try {
                reader.setDataSource(getApplicationContext(), Uri.parse(clip.uri()));
                Bitmap frame;
                if (android.os.Build.VERSION.SDK_INT >= 27) frame = reader.getScaledFrameAtTime(clip.start() * 1000,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC, dp(110), dp(48));
                else frame = reader.getFrameAtTime(clip.start() * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (frame == null) return;
                Bitmap small = android.media.ThumbnailUtils.extractThumbnail(frame, dp(86), dp(42));
                thumbnails.put(key, small);
                runOnUiThread(() -> { if (!isDestroyed() && card.getParent() == timeline) display.accept(small); });
            } catch (RuntimeException ignored) {
                return;
            } finally {
                try { reader.release(); } catch (Exception ignored) {}
            }
        });
    }

    private boolean ready() {
        if (!cut.clips.isEmpty()) return true;
        status.setText("Add a video first");
        return false;
    }

    private void change(Consumer<Cut> operation) {
        Cut next = cut.copy();
        operation.accept(next);
        remember();
        cut = next;
        refresh(0);
    }

    private void choose(String title, String[] values, IntConsumer action) {
        player.pause();
        new AlertDialog.Builder(this).setTitle(title).setItems(values, (dialog, index) -> action.accept(index)).show();
    }

    private void layerMenu() {
        if (!ready()) return;
        choose("Layers · start at project zero", new String[]{"Edit title", "Image watermark", "Loop inset video", "Import music", "Record voiceover",
                "Remove image", "Remove inset", "Remove music", "Remove voiceover"}, index -> {
            switch (index) {
                case 0 -> {
                    EditText field = new EditText(this);
                    field.setText(cut.title);
                    field.setSingleLine();
                    field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(120)});
                    new AlertDialog.Builder(this).setTitle("Title · clear to remove").setView(field)
                            .setPositiveButton("Save", (dialog, which) -> change(next -> next.title = field.getText().toString().trim()))
                            .setNegativeButton("Cancel", null).show();
                }
                case 1, 2, 3 -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .setType(index == 1 ? "image/*" : index == 2 ? "video/*" : "audio/*").addCategory(Intent.CATEGORY_OPENABLE),
                        index == 1 ? IMAGE : index == 2 ? INSET : MUSIC);
                case 4 -> record();
                case 5 -> change(next -> next.image = "");
                case 6 -> change(next -> next.inset = "");
                case 7 -> change(next -> next.music = "");
                case 8 -> change(next -> next.voice = "");
            }
        });
    }

    private void effects() {
        if (!ready()) return;
        String[] options = {"Filter natural", "Filter mono", "Filter invert", "Speed 0.5", "Speed 1", "Speed 1.5", "Speed 2",
                "Fade 0", "Fade 250", "Fade 500", "Fade 1000", "Zoom keyframes"};
        choose("Project effects · fade in ms", options, index -> {
            if (index == options.length - 1) sliders("Zoom keyframes", new String[]{"Start", "End"},
                    new int[]{cut.zoomStart, cut.zoomEnd}, 100, values -> edit("zoom " + values[0] + " " + values[1]));
            else edit(options[index]);
        });
    }

    private void mix() {
        if (ready()) sliders("Audio levels", new String[]{"Original", "Music", "Voice"},
                new int[]{cut.originalLevel, cut.musicLevel, cut.voiceLevel}, 0, values -> change(next -> {
                    next.originalLevel = values[0]; next.musicLevel = values[1]; next.voiceLevel = values[2]; next.muted = false;
                }));
    }

    private void sliders(String title, String[] labels, int[] values, int min, Consumer<int[]> done) {
        player.pause();
        LinearLayout panel = row();
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(12), dp(20), dp(12));
        for (int index = 0; index < values.length; index++) {
            int slot = index;
            TextView label = text(labels[index] + "  " + values[index] + "%", 16);
            panel.addView(label);
            SeekBar slider = new SeekBar(this);
            slider.setContentDescription(labels[index]);
            slider.setMax(100);
            slider.setProgress(values[index] - min);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar bar) {}
                public void onStopTrackingTouch(SeekBar bar) {}
                public void onProgressChanged(SeekBar bar, int value, boolean user) {
                    values[slot] = value + min;
                    label.setText(labels[slot] + "  " + values[slot] + "%");
                }
            });
            panel.addView(slider, -1, dp(48));
        }
        new AlertDialog.Builder(this).setTitle(title).setView(panel).setPositiveButton("Apply", (dialog, which) -> done.accept(values))
                .setNegativeButton("Cancel", null).show();
    }

    private void record() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, MIC);
            return;
        }
        try {
            recording = File.createTempFile("voice-", ".m4a", getFilesDir());
            recorder = new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setOutputFile(recording.getPath());
            recorder.prepare();
            recorder.start();
            recordingDialog = new AlertDialog.Builder(this).setTitle("Recording voiceover").setMessage("Recording from the microphone. Stop to add this take.")
                    .setCancelable(false).setPositiveButton("Stop", (dialog, which) -> stopRecording(true))
                    .setNegativeButton("Discard", (dialog, which) -> stopRecording(false)).show();
        } catch (Exception error) { stopRecording(false); status.setText("Cannot start the microphone."); }
    }

    private void stopRecording(boolean keep) {
        if (recordingDialog != null) recordingDialog.dismiss();
        if (recorder != null) {
            try { recorder.stop(); } catch (RuntimeException error) { keep = false; status.setText("Recording too short."); }
            recorder.release();
            recorder = null;
        }
        if (keep) change(next -> next.voice = Uri.fromFile(recording).toString());
        else if (recording != null) recording.delete();
        recording = null;
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
            status.setText("Permission not granted. This tool is unavailable.");
        } else if (request == MIC) record();
        else if (request == TERMUX) assistant();
    }

    private String chat() {
        return getSharedPreferences("chat", MODE_PRIVATE).getString(drafts.id, "");
    }

    private void chat(String text) {
        getSharedPreferences("chat", MODE_PRIVATE).edit().putString(drafts.id, text.substring(Math.max(0, text.length() - 12000))).apply();
    }

    private void assistant() {
        if (!ready()) return;
        String[] routes = {"OpenAI API", "Claude API", "Codex · Termux", "Claude Code · Termux", "View conversation", "Clear conversation", "Forget session keys"};
        choose("Editing assistant", routes, index -> {
            if (index == 4) {
                new AlertDialog.Builder(this).setTitle("Project conversation").setMessage(chat().isEmpty() ? "No messages yet" : chat()).setPositiveButton("Done", null).show();
                return;
            }
            if (index == 5) { chat(""); return; }
            if (index == 6) { Arrays.fill(keys, ""); status.setText("Keys cleared"); return; }
            String question = prompt.getText().toString().trim();
            if (question.isEmpty()) { status.setText("Type an editing request before choosing AI chat."); return; }
            if (index >= 2 && checkSelfPermission(TermuxResult.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{TermuxResult.PERMISSION}, TERMUX);
                return;
            }
            String request = cut.request("Previous conversation for context:\n" + chat() + "\nNew request: " + question);
            Runnable send = () -> {
                busy = true;
                status.setText("Waiting for " + routes[index] + "…");
                Consumer<String> response = answer -> {
                    if (isDestroyed()) return;
                    busy = false;
                    chat(chat() + "\nYou: " + question + "\n" + routes[index] + ": " + answer + "\n");
                    status.setText("Review the reply before applying.");
                    AlertDialog.Builder review = new AlertDialog.Builder(this).setTitle(routes[index]).setMessage(answer)
                            .setNegativeButton("Close", null).setNeutralButton("Edit reply", (dialog, which) -> prompt.setText(answer));
                    try {
                        cut.apply(answer, 0);
                        review.setPositiveButton("Apply edits", (dialog, which) -> {
                            if (edit(answer) && question.equals(prompt.getText().toString().trim())) { prompt.setText(""); save(); }
                        });
                    } catch (IllegalArgumentException invalid) { status.setText("Reply is not an executable edit. Nothing changed."); }
                    review.show();
                };
                if (index >= 2) TermuxResult.run(this, index == 3, request, response);
                else worker.execute(() -> {
                    try {
                        String answer = Providers.plan(index == 1, keys[index], models[index], request);
                        runOnUiThread(() -> response.accept(answer));
                    } catch (Exception error) { failed(error); }
                });
            };
            String notice = "Sends your request, timeline lengths, settings and project chat history, including other providers’ replies. No media attached. Provider charges may apply.";
            if (index < 2) credentials(index, routes[index], notice, false, send);
            else new AlertDialog.Builder(this).setTitle(routes[index]).setMessage(notice + " Runs your installed CLI in Termux using its account and environment. Use trusted CLI installations only.")
                    .setPositiveButton("Send", (dialog, which) -> send.run()).setNegativeButton("Cancel", null).show();
        });
    }

    private void credentials(int index, String title, String message, boolean speech, Runnable send) {
        LinearLayout fields = row();
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), 0, dp(20), 0);
        EditText secret = new EditText(this);
        secret.setSingleLine();
        secret.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        secret.setSaveEnabled(false);
        secret.setHint("API key · session only");
        secret.setText(keys[index]);
        fields.addView(secret, -1, -2);
        EditText model = new EditText(this);
        model.setSingleLine();
        model.setHint("Model ID");
        model.setText(models[index]);
        if (!speech) fields.addView(model, -1, -2);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setMessage(message).setView(fields)
                .setNegativeButton("Cancel", null).setPositiveButton(speech ? "Upload audio" : "Send", (view, which) -> {
                    keys[index] = secret.getText().toString().trim();
                    models[index] = model.getText().toString().trim();
                    if (keys[index].isEmpty() || (!speech && models[index].isEmpty())) status.setText("Enter an API key and model.");
                    else send.run();
                }).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private void failed(Exception error) {
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            busy = false;
            status.setText(error instanceof java.io.IOException && error.getClass() == java.io.IOException.class
                    ? error.getMessage() : "Request failed. Check connectivity, source format and provider settings.");
        });
    }

    private void subtitles() {
        if (!ready()) return;
        choose("Captions", new String[]{"Transcribe selected clip", "Review or edit transcript", "Clear all captions"}, index -> {
            if (index == 2) { change(next -> next.captions.clear()); return; }
            if (index == 1) {
                if (cut.captions.isEmpty()) { status.setText("No subtitles yet"); return; }
                String[] rows = new String[cut.captions.size()];
                for (int row = 0; row < rows.length; row++) {
                    Cut.Caption cue = cut.captions.get(row);
                    rows[row] = seconds(cue.start()) + "   " + cue.text();
                }
                choose("Transcript · source times", rows, row -> {
                    Cut.Caption cue = cut.captions.get(row);
                    EditText field = new EditText(this);
                    field.setText(cue.text());
                    new AlertDialog.Builder(this).setTitle("Subtitle").setView(field).setNegativeButton("Cancel", null)
                            .setPositiveButton("Save", (dialog, which) -> change(next -> next.captions.set(row,
                                    new Cut.Caption(cue.source(), cue.start(), cue.end(), field.getText().toString())))).show();
                });
                return;
            }
            credentials(0, "OpenAI transcription", "Upload the selected clip’s original AAC audio to OpenAI Whisper, even if muted? This replaces overlapping captions and can incur charges.", true, () -> {
                Cut snapshot = cut.copy();
                busy = true;
                status.setText("Transcribing selected audio…");
                worker.execute(() -> {
                    try {
                        Cut result = Captions.generate(getApplicationContext(), snapshot, keys[0]);
                        runOnUiThread(() -> {
                            if (isDestroyed()) return;
                            busy = false;
                            remember();
                            cut = result;
                            refresh(0);
                        });
                    } catch (Exception error) { failed(error); }
                });
            });
        });
    }

    private void submit() {
        if (!busy && edit(prompt.getText().toString())) { prompt.setText(""); save(); }
    }

    private void ask() {
        String question = prompt.getText().toString().trim();
        if (cut.clips.isEmpty() || question.isEmpty()) {
            status.setText("Add a video and type your editing request first.");
            return;
        }
        player.pause();
        new AlertDialog.Builder(this).setTitle("Share an editing request?")
                .setMessage("The app you choose receives your request, clip lengths, selection and mute state. No video or file names are attached. Review its commands, paste them here and tap Apply.")
                .setNegativeButton("Cancel", null).setPositiveButton("Choose app", (dialog, which) -> {
                    Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, cut.request(question));
                    startActivity(Intent.createChooser(share, "Share editing request"));
                }).show();
    }

    private void save() { drafts.save(cut, prompt.getText().toString()); }

    private void open(String id) {
        try {
            cut = drafts.load(id);
            prompt.setText(drafts.prompt());
            history.clear();
            future.clear();
            refresh(0);
        } catch (org.json.JSONException | IllegalArgumentException error) {
            status.setText("Could not read this draft. Choose another project.");
        }
    }

    private void projects() {
        player.pause();
        save();
        List<String> ids = drafts.ids();
        List<String> titles = new ArrayList<>();
        titles.add("New project");
        for (String id : ids) titles.add(drafts.title(id) + "  ·  " + id.substring(0, 5));
        new AlertDialog.Builder(this).setTitle("Local projects").setItems(titles.toArray(new String[0]),
                (dialog, index) -> open(index == 0 ? UUID.randomUUID().toString() : ids.get(index - 1))).show();
    }

    private Cut.Clip current() { return cut.clips.get(cut.selected); }
    private String seconds(long time) { return String.format(Locale.US, "%.2fs", time / 1000.0); }

    private void remember() {
        future.clear();
        if (history.size() >= 50) history.removeLast();
        history.push(cut);
    }

    private boolean edit(String command) {
        Cut next;
        try { next = cut.apply(command, player.getCurrentPosition()); }
        catch (IllegalArgumentException error) { status.setText(error.getMessage()); return false; }
        remember();
        cut = next;
        refresh(0);
        return true;
    }

    private void refresh(long position) {
        player.pause();
        boolean blank = cut.clips.isEmpty();
        empty.setVisibility(blank ? View.VISIBLE : View.GONE);
        surface.setVisibility(blank ? View.INVISIBLE : View.VISIBLE);
        controls.setVisibility(blank ? View.GONE : View.VISIBLE);
        play.setEnabled(!blank);
        seek.setEnabled(!blank);
        export.setEnabled(!blank);
        undo.setEnabled(!history.isEmpty());
        redo.setEnabled(!future.isEmpty());
        redo.setAlpha(future.isEmpty() ? 0.45f : 1f);
        undo.setAlpha(history.isEmpty() ? 0.45f : 1f);
        export.setAlpha(blank ? 0.45f : 1f);
        mute.setText(cut.muted ? "Unmute all" : "Mute all");
        timeline.removeAllViews();
        List<MediaItem> items = new ArrayList<>();
        for (Cut.Clip clip : cut.clips) {
            int index = items.size();
            items.add(Media.item(clip));
            Button card = action(timeline, (index + 1) + "   " + seconds(clip.duration()) + "\n" + clip.name(), () -> {
                player.pause();
                player.seekTo(index, 0);
                select(index);
            });
            card.setMaxWidth(dp(180));
            card.setMaxLines(2);
            card.setEllipsize(android.text.TextUtils.TruncateAt.END);
            thumbnail(card, clip);
        }
        heading.setText("Timeline  ·  " + seconds(cut.duration()));
        layers.setText(blank ? "" : cut.speed + "×  ·  " + cut.filter + (cut.fadeMs == 0 ? "" : "  ·  Fade " + cut.fadeMs + "ms")
                + "  ·  Zoom " + cut.zoomStart + "–" + cut.zoomEnd + "%"
                + (cut.title.isEmpty() ? "" : "\nTitle  ·  " + cut.title) + (cut.image.isEmpty() ? "" : "  ·  Image")
                + (cut.inset.isEmpty() ? "" : "  ·  Inset video") + (cut.captions.isEmpty() ? "" : "  ·  " + cut.captions.size() + " captions")
                + (cut.muted ? "\nMuted" : "\nOriginal " + cut.originalLevel + "%" + (cut.music.isEmpty() ? "" : "  ·  Music " + cut.musicLevel + "%")
                + (cut.voice.isEmpty() ? "" : "  ·  Voice " + cut.voiceLevel + "%")));
        int selected = cut.selected;
        player.setVolume(cut.muted ? 0 : cut.originalLevel / 100f);
        player.setPlaybackSpeed(cut.speed);
        if (blank) player.clearMediaItems();
        else {
            player.setMediaItems(items, selected, position);
            player.prepare();
            select(selected);
        }
        status.setText(blank ? "Your original videos stay untouched." : "Play checks cuts. Render preview includes effects and audio layers.");
        save();
    }

    private void select(int index) {
        cut.selected = index;
        for (int child = 0; child < timeline.getChildCount(); child++)
            style((Button) timeline.getChildAt(child), child == index);
        View card = timeline.getChildAt(index);
        strip.post(() -> strip.smoothScrollTo(card.getLeft(), 0));
    }

    @Override public void onMediaItemTransition(MediaItem item, int reason) {
        if (item != null && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) select(player.getCurrentMediaItemIndex());
    }

    @Override public void onPlayerError(PlaybackException error) {
        status.setText("Cannot play this source. Check file access or import another video.");
    }

    @Override public void onVideoSizeChanged(VideoSize size) {
        if (size.width == 0 || size.height == 0) return;
        surface.post(() -> {
            View parent = (View) surface.getParent();
            float ratio = size.width * size.pixelWidthHeightRatio / size.height;
            int width = Math.min(parent.getWidth(), Math.round(parent.getHeight() * ratio));
            surface.setLayoutParams(new FrameLayout.LayoutParams(width, Math.round(width / ratio), Gravity.CENTER));
        });
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long duration = cut.clips.isEmpty() ? 0 : current().duration();
            long now = duration == 0 ? 0 : player.getCurrentPosition();
            if (!seeking) seek.setProgress((int) (now * 10000 / Math.max(1, duration)));
            clock.setText(seconds(now) + " / " + seconds(duration));
            play.setText(player.isPlaying() ? "Pause" : "Play");
            if (transformer != null && transformer.getProgress(progress) == Transformer.PROGRESS_STATE_AVAILABLE)
                exportDialog.setMessage("Exporting MP4  ·  " + progress.progress + "%");
            handler.postDelayed(this, 150);
        }
    };

    private void pick() {
        player.pause();
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), IMPORT);
    }

    private void exportVideo() {
        player.pause();
        choose("Export height · device limits apply", new String[]{"Source", "720p", "1080p", "2160p · 4K"}, index -> {
            cut.height = new int[]{0,720,1080,2160}[index];
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("video/mp4")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "Spliceleaf.mp4"), EXPORT);
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || busy) return;
        if (request == EXPORT && data.getData() != null) { render(data.getData()); return; }
        if ((request == MUSIC || request == IMAGE || request == INSET) && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                change(next -> {
                    if (request == MUSIC) next.music = uri.toString();
                    else if (request == IMAGE) next.image = uri.toString();
                    else next.inset = uri.toString();
                });
            } catch (SecurityException error) { status.setText("Choose a document that allows persistent access."); }
            return;
        }
        if (request != IMPORT) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int index = 0; index < data.getClipData().getItemCount(); index++)
                uris.add(data.getClipData().getItemAt(index).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        busy = true;
        status.setText("Reading videos…");
        worker.execute(() -> {
            List<Cut.Clip> clips = new ArrayList<>();
            for (Uri uri : uris) {
                try { clips.add(Media.inspect(getApplicationContext(), uri)); }
                catch (Exception error) { android.util.Log.w("Spliceleaf", "Unreadable video", error); }
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy = false;
                if (!clips.isEmpty()) {
                    remember();
                    cut = cut.copy();
                    cut.selected = cut.clips.size();
                    cut.clips.addAll(clips);
                    refresh(0);
                }
                if (clips.size() != uris.size()) status.setText("Some videos could not be opened. Try local MP4 files.");
            });
        });
    }

    private void render(Uri target) {
        if (cut.clips.isEmpty()) return;
        busy = true;
        exportDialog = new AlertDialog.Builder(this).setTitle("Export video")
                .setMessage("Preparing MP4… Keep this screen open.").setCancelable(false)
                .setNegativeButton("Cancel", (dialog, which) -> {
                    if (transformer != null) {
                        transformer.cancel();
                        finishExport("Export cancelled");
                    }
                }).show();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try {
            renderFile = File.createTempFile("cut-", ".mp4", getCacheDir());
            transformer = Media.render(this, cut, renderFile, new Transformer.Listener() {
                @Override public void onCompleted(Composition composition, ExportResult result) {
                    transformer = null;
                    exportDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                    exportDialog.setMessage("Saving MP4…");
                    File output = renderFile;
                    renderFile = null;
                    if (target == null) {
                        finishExport("Preview ready");
                        VideoView video = new VideoView(EditorActivity.this);
                        video.setVideoPath(output.getPath());
                        video.setMediaController(new MediaController(EditorActivity.this));
                        AlertDialog preview = new AlertDialog.Builder(EditorActivity.this).setView(video).setPositiveButton("Done", null).show();
                        preview.setOnDismissListener(dialog -> { video.stopPlayback(); output.delete(); });
                        video.start();
                        return;
                    }
                    worker.execute(() -> {
                        try {
                            Media.copy(getContentResolver(), output, target);
                            runOnUiThread(() -> finishExport("MP4 saved"));
                        } catch (Exception error) {
                            runOnUiThread(() -> finishExport("Save failed. Check free space and destination."));
                        } finally { output.delete(); }
                    });
                }
                @Override public void onError(Composition composition, ExportResult result, ExportException error) {
                    finishExport("Export failed: " + error.getErrorCodeName());
                }
            });
        } catch (Exception error) { finishExport("Unable to start export. Check storage and source files."); }
    }

    private void finishExport(String message) {
        transformer = null;
        if (renderFile != null) renderFile.delete();
        renderFile = null;
        busy = false;
        if (isDestroyed()) return;
        exportDialog.dismiss();
        exportDialog = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putLong("position", player.getCurrentPosition());
        super.onSaveInstanceState(state);
    }
    @Override protected void onStart() { super.onStart(); handler.post(tick); }
    @Override protected void onPause() { player.pause(); save(); super.onPause(); }
    @Override protected void onStop() {
        if (recorder != null) stopRecording(false);
        handler.removeCallbacks(tick);
        super.onStop();
    }
    @Override protected void onDestroy() {
        if (exportDialog != null) exportDialog.dismiss();
        if (transformer != null) transformer.cancel();
        if (renderFile != null) renderFile.delete();
        worker.shutdown();
        frames.shutdownNow();
        player.release();
        super.onDestroy();
    }
}
