package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class DrawStrokeTest {
    private static DrawStroke longStroke(int points) {
        DrawStroke s = new DrawStroke(7, 0xFFFF2D55, 90, false);
        for (int i = 0; i < points; i++) s.add(9000 + i % 1000, 2000 + i % 1000);
        return s;
    }

    @Test
    public void aBatchIsPlainJsonWithTheStrokeSettings() {
        DrawStroke s = new DrawStroke(3, 0xFFFF2D55, 90, false);
        s.add(100, 200);
        s.add(300, 400);
        String b = new DrawStroke.Batcher(s).next();
        assertEquals("{\"s\":3,\"c\":\"#FF2D55\",\"w\":0.0090,\"e\":false,\"p\":[0.0100,0.0200,0.0300,0.0400]}", b);
    }

    @Test
    public void theEraserIsMarked() {
        DrawStroke s = new DrawStroke(1, 0xFF000000, 200, true);
        s.add(1, 2);
        assertTrue(new DrawStroke.Batcher(s).next().contains("\"e\":true"));
    }

    @Test
    public void everyBatchStaysUnderTheTwoKilobyteLimit() {
        List<String> batches = DrawStroke.allBatches(longStroke(3000));
        assertTrue(batches.size() > 10);
        for (String b : batches) assertTrue(b.length() + " bytes", b.length() <= DrawStroke.MAX_BYTES);
    }

    @Test
    public void everyPointIsSentAndEachLaterBatchRepeatsTheLastPointOfTheOneBefore() {
        DrawStroke s = longStroke(1000);
        List<String> batches = DrawStroke.allBatches(s);
        int pairs = 0;
        String prevLast = null;
        for (String b : batches) {
            String[] nums = b.substring(b.indexOf("[") + 1, b.indexOf("]")).split(",");
            pairs += nums.length / 2;
            String first = nums[0] + "," + nums[1];
            if (prevLast != null) assertEquals(prevLast, first);
            prevLast = nums[nums.length - 2] + "," + nums[nums.length - 1];
        }
        // Each batch after the first carries one repeated point.
        assertEquals(1000 + batches.size() - 1, pairs);
    }

    @Test
    public void aBatcherHandsOutNothingMoreOnceItIsEmpty() {
        DrawStroke s = longStroke(5);
        DrawStroke.Batcher b = new DrawStroke.Batcher(s);
        assertTrue(b.hasPending());
        assertNotNull(b.next());
        assertFalse(b.hasPending());
        assertNull(b.next());
    }

    @Test
    public void pointsAddedLaterGoInALaterBatch() {
        DrawStroke s = new DrawStroke(1, 0xFFFFFFFF, 90, false);
        s.add(10, 10);
        DrawStroke.Batcher b = new DrawStroke.Batcher(s);
        b.next();
        s.add(20, 20);
        assertTrue(b.next().endsWith("\"p\":[0.0010,0.0010,0.0020,0.0020]}"));
    }

    @Test
    public void aSinglePointStrokeIsStillABatch() {
        DrawStroke s = new DrawStroke(1, 0xFFFFFFFF, 90, false);
        s.add(5, 6);
        assertTrue(new DrawStroke.Batcher(s).next().endsWith("\"p\":[0.0005,0.0006]}"));
    }

    @Test
    public void fractionsAreWrittenWithFourDecimalsAndClamped() {
        assertEquals("0", DrawStroke.fraction(0));
        assertEquals("1", DrawStroke.fraction(10000));
        assertEquals("1", DrawStroke.fraction(15000));
        assertEquals("0", DrawStroke.fraction(-4));
        assertEquals("0.5000", DrawStroke.fraction(5000));
    }

    @Test
    public void penWidthIsKeptInRange() {
        assertEquals(DrawStroke.MIN_WIDTH, new DrawStroke(1, 0, 1, false).width);
        assertEquals(DrawStroke.MAX_WIDTH, new DrawStroke(1, 0, 99999, false).width);
    }

    @Test
    public void theSmootherDropsPointsThatBarelyMoved() {
        DrawStroke.Smoother sm = new DrawStroke.Smoother();
        assertNotNull(sm.accept(1000, 1000));
        assertNull(sm.accept(1005, 1003));
    }

    @Test
    public void theSmootherLagsBehindAJumpButFollowsIt() {
        DrawStroke.Smoother sm = new DrawStroke.Smoother();
        sm.accept(0, 0);
        int[] p = sm.accept(1000, 0);
        assertNotNull(p);
        assertTrue(p[0] > 0 && p[0] < 1000);
    }

    @Test
    public void theSmootherEndsExactlyWhereTheFingerLifted() {
        DrawStroke.Smoother sm = new DrawStroke.Smoother();
        sm.accept(0, 0);
        sm.accept(1000, 0);
        int[] end = sm.finish(1000, 0);
        assertEquals(1000, end[0]);
        assertNull(sm.finish(1000, 0));
    }
}
