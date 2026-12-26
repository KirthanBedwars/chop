package dev.spliceleaf.editor;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.UUID;
import java.util.function.Consumer;

public final class TermuxResult extends BroadcastReceiver {
    static final String PERMISSION = "com.termux.permission.RUN_COMMAND";
    private static String token;
    private static Consumer<String> callback;
    private static PendingIntent reply;

    static void run(Context context, boolean claude, String request, Consumer<String> result) {
        if (callback != null) {
            result.accept("A Termux request is already running.");
            return;
        }
        String id = UUID.randomUUID().toString();
        token = id;
        callback = result;
        String prefix = "com.termux.RUN_COMMAND_";
        String root = "/data/data/com.termux/files/usr/";
        String[] args = claude ? new String[]{"-p", "--tools", "", "--output-format", "text"}
                : new String[]{"exec", "--ephemeral", "--skip-git-repo-check", "--sandbox", "read-only", "-"};
        Intent response = new Intent(context, TermuxResult.class).setAction(id);
        reply = PendingIntent.getBroadcast(context, 0, response, PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
        Intent command = new Intent("com.termux.RUN_COMMAND").setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra(prefix + "PATH", root + "bin/" + (claude ? "claude" : "codex"))
                .putExtra(prefix + "WORKDIR", root + "tmp").putExtra(prefix + "BACKGROUND", true)
                .putExtra(prefix + "ARGUMENTS", args).putExtra(prefix + "STDIN", request + "\n")
                .putExtra(prefix + "PENDING_INTENT", reply);
        try {
            if (context.startService(command) == null) throw new IllegalStateException();
            new Handler(Looper.getMainLooper()).postDelayed(() -> finish(id, "Termux timed out. Check CLI login and external app settings."), 180000);
        } catch (RuntimeException error) { finish(id, "Cannot start Termux. Check installation and RUN_COMMAND permission."); }
    }

    private static void finish(String id, String text) {
        if (callback == null || !token.equals(id)) return;
        Consumer<String> result = callback;
        callback = null;
        reply.cancel();
        result.accept(text);
    }

    @Override public void onReceive(Context context, Intent intent) {
        Bundle data = intent.getBundleExtra("result");
        String text = data != null && data.getInt("exitCode", -1) == 0 ? data.getString("stdout", "").trim() : "";
        finish(intent.getAction(), text.isEmpty() ? "CLI failed. Check login, executable path and allow-external-apps in Termux." : text);
    }
}
