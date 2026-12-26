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
    int selected;
    boolean muted;

    Cut copy() {
        Cut result = new Cut();
        result.clips.addAll(clips);
        result.selected = selected;
        result.muted = muted;
        return result;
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
                + "to the entire sequence. At most 64 commands. If impossible, explain why instead. Request: " + prompt;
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
