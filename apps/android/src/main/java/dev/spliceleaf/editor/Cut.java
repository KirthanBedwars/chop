package dev.spliceleaf.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Cut {
    record Clip(String uri, String name, long start, long end) {
        Clip {
            if (start < 0 || end <= start) throw new IllegalArgumentException("Invalid clip range");
        }
        long duration() { return end - start; }
    }

    final List<Clip> clips = new ArrayList<>();
    record Caption(String source, long start, long end, String text) {}
    final List<Caption> captions = new ArrayList<>();
    String title = "", image = "", music = "", voice = "", filter = "natural";
    String inset = "";
    int height, musicLevel = 30, voiceLevel = 100, originalLevel = 100;
    int zoomStart = 100, zoomEnd = 100, fadeMs;
    float speed = 1f;
    int selected;
    boolean muted;

    Cut copy() {
        Cut result = new Cut();
        result.clips.addAll(clips);
        result.selected = selected;
        result.muted = muted;
        result.captions.addAll(captions);
        result.title = title;
        result.image = image;
        result.inset = inset;
        result.music = music;
        result.voice = voice;
        result.filter = filter;
        result.height = height;
        result.musicLevel = musicLevel;
        result.voiceLevel = voiceLevel;
        result.originalLevel = originalLevel;
        result.zoomStart = zoomStart;
        result.zoomEnd = zoomEnd;
        result.fadeMs = fadeMs;
        result.speed = speed;
        return result;
    }

    long duration() {
        long total = 0;
        for (Clip clip : clips) total += clip.duration();
        return Math.round(total / (double) speed);
    }

    String captionAt(long outputMs) {
        long time = Math.round(outputMs * (double) speed);
        for (Clip clip : clips) {
            if (time < clip.duration()) {
                long sourceTime = time + clip.start();
                for (Caption cue : captions) {
                    if (cue.source.equals(clip.uri()) && cue.start <= sourceTime && cue.end > sourceTime) return cue.text;
                }
                return "";
            }
            time -= clip.duration();
        }
        return "";
    }

    private static final String TIME = "(\\d+(?:\\.\\d{1,3})?)(?:\\s*(?:s|seconds?))?";
    private static final Pattern RANGE = Pattern.compile("(?:trim|keep)(?: from)? " + TIME + " (?:to|-) " + TIME);
    private static final Pattern POINT = Pattern.compile("(split at|keep first|keep last) " + TIME);

    String request(String prompt) {
        StringBuilder timeline = new StringBuilder();
        for (int index = 0; index < clips.size(); index++) {
            timeline.append(index + 1).append(": ").append(clips.get(index).duration()).append(" ms; ");
        }
        return "Translate my video edit into one line of semicolon-separated commands only, without markdown. "
                + "Timeline (clip: duration): " + timeline + "Selected: " + (selected + 1) + ". Audio muted: " + muted
                + ". Commands: select N (1-based), trim A to B, split at A, keep first A, keep last A, "
                + "duplicate, earlier, later, delete, reverse order, mute, unmute. A and B are seconds relative "
                + "to the current trimmed clip, 3 decimals max. Leave at least 0.1s per clip. After a split "
                + "or duplicate the second part is selected. Indices change after each operation. Mute applies "
                + "to the entire sequence. Other global commands: speed 0.5/1/1.5/2 (choose one), filter natural/mono/invert, "
                + "fade 0/250/500/1000 (milliseconds), title TEXT, clear title, zoom START END (each integer 100-200 percent). "
                + "Current speed " + speed + ", filter " + filter + ". At most 64 commands. If impossible, explain why instead. Request: " + prompt;
    }

    Cut apply(String input, long position) {
        String[] commands = input.split(";", -1);
        if (commands.length > 64) throw new IllegalArgumentException("Use at most 64 edits at once");
        Cut result = copy();
        for (String command : commands) {
            result.edit(command, position);
            position = 0;
        }
        return result;
    }

    void edit(String input, long position) {
        if (clips.isEmpty()) throw new IllegalArgumentException("Add a video first");
        Clip clip = clips.get(selected);
        String command = input.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (command.matches("speed (0\\.5|1|1\\.5|2)")) { speed = Float.parseFloat(command.substring(6)); return; }
        if (command.matches("filter (natural|mono|invert)")) { filter = command.substring(7); return; }
        if (command.matches("fade (0|250|500|1000)")) { fadeMs = Integer.parseInt(command.substring(5)); return; }
        if (command.matches("zoom (1[0-9]{2}|200) (1[0-9]{2}|200)")) {
            zoomStart = Integer.parseInt(command.substring(5, 8));
            zoomEnd = Integer.parseInt(command.substring(9));
            return;
        }
        if (command.equals("clear title")) { title = ""; return; }
        if (command.startsWith("title ") && input.trim().length() <= 126) { title = input.trim().substring(6).trim(); return; }
        if (command.matches("select [0-9]{1,8}")) {
            int index = Integer.parseInt(command.substring(7)) - 1;
            if (index < 0 || index >= clips.size()) throw new IllegalArgumentException("Clip not found");
            selected = index;
            return;
        }
        Matcher range = RANGE.matcher(command);
        Matcher point = POINT.matcher(command);
        if (range.matches()) {
            trim(clip, millis(range.group(1)), millis(range.group(2)));
            return;
        }
        if (point.matches()) {
            position = millis(point.group(2));
            command = point.group(1);
        }
        switch (command) {
            case "set in" -> trim(clip, position, clip.duration());
            case "set out", "keep first" -> trim(clip, 0, position);
            case "keep last" -> trim(clip, clip.duration() - position, clip.duration());
            case "split", "split at" -> {
                if (position > clip.duration() - 100) throw new IllegalArgumentException("Leave 0.1 seconds after the split");
                trim(clip, 0, position);
                clips.add(++selected, new Clip(clip.uri, clip.name, clip.start + position, clip.end));
            }
            case "duplicate" -> clips.add(++selected, clip);
            case "earlier", "later" -> {
                int target = selected + (command.equals("earlier") ? -1 : 1);
                if (target < 0 || target >= clips.size()) throw new IllegalArgumentException("Already at the edge");
                Collections.swap(clips, selected, target);
                selected = target;
            }
            case "delete" -> {
                clips.remove(selected);
                selected = Math.max(0, Math.min(selected, clips.size() - 1));
            }
            case "mute", "unmute" -> muted = command.equals("mute");
            case "reverse order" -> {
                Collections.reverse(clips);
                selected = clips.size() - 1 - selected;
            }
            default -> throw new IllegalArgumentException("Try: trim 1 to 4, split at 2.5, keep last 3s, reverse order or mute");
        }
    }

    private static long millis(String seconds) {
        return Math.round(Double.parseDouble(seconds) * 1000);
    }

    private void trim(Clip clip, long from, long to) {
        if (from < 0 || to > clip.duration() || to <= from || to - from < 100)
            throw new IllegalArgumentException("Keep at least 0.1 seconds within the selected clip");
        clips.set(selected, new Clip(clip.uri, clip.name, clip.start + from, clip.start + to));
    }
}
