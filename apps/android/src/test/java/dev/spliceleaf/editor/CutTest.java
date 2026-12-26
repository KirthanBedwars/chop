package dev.spliceleaf.editor;

import org.junit.Test;
import static org.junit.Assert.*;

public class CutTest {
    private final Cut cut = new Cut();

    public CutTest() {
        cut.clips.add(new Cut.Clip("uri", "Video", 500, 6500));
    }

    @Test public void splitUsesTrimmedTime() {
        cut.edit("Trim from 1 to 5 seconds", 0);
        cut.edit("split at 2.25s", 0);
        assertEquals(3750, cut.clips.get(0).end());
        assertEquals(3750, cut.clips.get(1).start());
        assertEquals(5500, cut.clips.get(1).end());
        cut.edit("keep last 1s", 0);
        assertEquals(4500, cut.clips.get(1).start());
    }

    @Test public void invalidEditsAreAtomic() {
        Cut original = cut.copy();
        for (String input : new String[]{"split at 6", "trim 3 to 2", "earlier", "keep last 9", "unknown"}) {
            assertThrows(IllegalArgumentException.class, () -> cut.edit(input, 0));
            assertEquals(original.clips, cut.clips);
        }
    }

    @Test public void selectionSurvivesMovementAndDeletion() {
        cut.edit("split", 2000);
        cut.edit("earlier", 0);
        assertEquals(2500, cut.clips.get(0).start());
        cut.edit("delete", 0);
        cut.edit("delete", 0);
        assertEquals(0, cut.selected);
        assertTrue(cut.clips.isEmpty());
    }

    @Test public void assistantPlanIsAtomicAndDoesNotShareSources() {
        String request = cut.request("Shorten this");
        assertFalse(request.contains("uri"));
        assertFalse(request.contains("Video"));
        assertThrows(IllegalArgumentException.class, () -> cut.apply("duplicate; select 3", 0));
        Cut result = cut.apply("split at 2; select 1; delete; mute", 0);
        assertTrue(result.muted);
        assertEquals(4000, result.clips.get(0).duration());
        assertEquals(6000, cut.clips.get(0).duration());
        assertFalse(cut.muted);
    }

    @Test public void captionsFollowSourceThroughCutsAndSpeedChanges() {
        cut.captions.add(new Cut.Caption("uri", 2600, 3100, "hello"));
        Cut result = cut.apply("split at 2; earlier; speed 2", 0);
        assertEquals(3000, result.duration());
        assertEquals("", result.captionAt(49));
        assertEquals("hello", result.captionAt(50));
        assertEquals("", result.captionAt(300));
        assertEquals("", result.captionAt(2000));
        result.captions.clear();
        assertEquals(1, cut.captions.size());
    }

    @Test public void effectCommandsPreserveSnapshotAndCapitalization() {
        cut.music = "content://private";
        Cut result = cut.apply("title My Story; filter mono; fade 500; zoom 110 180; speed 0.5", 0);
        assertEquals("My Story", result.title);
        assertEquals(12000, result.duration());
        assertEquals(110, result.zoomStart);
        assertEquals(180, result.zoomEnd);
        assertEquals(500, result.fadeMs);
        assertEquals("mono", result.filter);
        assertEquals("natural", cut.filter);
        assertFalse(result.request("go").contains("private"));
        assertThrows(IllegalArgumentException.class, () -> result.apply("zoom 50 200", 0));
        assertThrows(IllegalArgumentException.class, () -> result.apply("speed 0", 0));
    }
}
