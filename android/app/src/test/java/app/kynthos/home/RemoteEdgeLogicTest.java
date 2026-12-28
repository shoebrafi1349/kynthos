package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

/** Round 62: the TV's end-of-row bump on its way to the phone. */
public class RemoteEdgeLogicTest {
    @Test
    public void readsAnEdgeAndItsDirection() {
        RemoteEdgeLogic.Edge e = RemoteEdgeLogic.parse("{\"kind\":\"remote.edge\",\"seq\":7,\"dir\":\"left\"}");
        assertEquals(7, e.seq);
        assertEquals(RemoteEdgeLogic.Dir.LEFT, e.dir);
    }

    @Test
    public void aQuietAnswerOrJunkIsNoEdge() {
        assertNull(RemoteEdgeLogic.parse("{\"kind\":null,\"seq\":3}"));
        assertNull(RemoteEdgeLogic.parse("{\"kind\":\"remote.edge\",\"seq\":3,\"dir\":\"sideways\"}"));
        assertNull(RemoteEdgeLogic.parse("[1]"));
        assertNull(RemoteEdgeLogic.parse("not json"));
        assertNull(RemoteEdgeLogic.parse(null));
    }

    @Test
    public void theCursorFollowsThePcsCounter() {
        assertEquals(3, RemoteEdgeLogic.nextCursor(0, "{\"kind\":null,\"seq\":3}"));
        assertEquals(9, RemoteEdgeLogic.nextCursor(5, "{\"kind\":\"remote.edge\",\"seq\":9,\"dir\":\"up\"}"));
        assertEquals(5, RemoteEdgeLogic.nextCursor(5, "garbage"));
    }

    @Test
    public void onlyArrowKeysHaveAName() {
        assertEquals("right", RemoteEdgeLogic.nameOfKey(android.view.KeyEvent.KEYCODE_DPAD_RIGHT));
        assertNull(RemoteEdgeLogic.nameOfKey(android.view.KeyEvent.KEYCODE_BACK));
    }

    @Test
    public void failuresBackOffToAMinute() {
        long wait = 0;
        for (int i = 0; i < 10; i++) wait = RemoteEdgeLogic.backoff(wait);
        assertEquals(RemoteEdgeLogic.BACKOFF_MAX_MS, wait);
        assertEquals(RemoteEdgeLogic.BACKOFF_FIRST_MS, RemoteEdgeLogic.backoff(0));
    }

    @Test
    public void thePadNudgesTowardTheEdge() {
        assertArrayEquals(new int[]{-8, 0}, RemoteEdgeLogic.nudge(RemoteEdgeLogic.Dir.LEFT, 8));
        assertArrayEquals(new int[]{0, 8}, RemoteEdgeLogic.nudge(RemoteEdgeLogic.Dir.DOWN, 8));
    }
}