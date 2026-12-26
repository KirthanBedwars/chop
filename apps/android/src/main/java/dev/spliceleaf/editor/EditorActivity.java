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

@androidx.media3.common.util.UnstableApi
public final class EditorActivity extends Activity implements Player.Listener {
    private static final int IMPORT = 1, EXPORT = 2;
    private static final int MINT = 0xffadfac4, INK = 0xff101614, PANEL = 0xff25302c;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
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
        undo = action(transport, "Undo", () -> { cut = history.pop(); refresh(0); });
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
        LinearLayout assistant = row();
        body.addView(assistant);
        assistant.addView(text("Local commands", 15), new LinearLayout.LayoutParams(0, -2, 1));
        action(assistant, "Ask another app", this::ask);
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
        undo.setAlpha(history.isEmpty() ? 0.45f : 1f);
        export.setAlpha(blank ? 0.45f : 1f);
        mute.setText(cut.muted ? "Unmute all" : "Mute all");
        timeline.removeAllViews();
        List<MediaItem> items = new ArrayList<>();
        long total = 0;
        for (Cut.Clip clip : cut.clips) {
            int index = items.size();
            items.add(Media.item(clip));
            total += clip.duration();
            Button card = action(timeline, (index + 1) + "   " + seconds(clip.duration()) + "\n" + clip.name(), () -> {
                player.pause();
                player.seekTo(index, 0);
                select(index);
            });
            card.setMaxWidth(dp(180));
            card.setMaxLines(2);
            card.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        heading.setText("Timeline  ·  " + seconds(total));
        int selected = cut.selected;
        player.setVolume(cut.muted ? 0 : 1);
        if (blank) player.clearMediaItems();
        else {
            player.setMediaItems(items, selected, position);
            player.prepare();
            select(selected);
        }
        status.setText(blank ? "Your original videos stay untouched." : "Scrub within a clip, then set its in or out point.");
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
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("video/mp4")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "Spliceleaf.mp4"), EXPORT);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || busy) return;
        if (request == EXPORT && data.getData() != null) { render(data.getData()); return; }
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
    @Override protected void onStop() { handler.removeCallbacks(tick); super.onStop(); }
    @Override protected void onDestroy() {
        if (exportDialog != null) exportDialog.dismiss();
        if (transformer != null) transformer.cancel();
        if (renderFile != null) renderFile.delete();
        worker.shutdown();
        player.release();
        super.onDestroy();
    }
}
