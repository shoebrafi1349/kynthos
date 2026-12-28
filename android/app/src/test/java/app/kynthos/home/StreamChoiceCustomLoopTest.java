package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * 2026-11-29: with Custom chosen, preset() asked the resolver, the resolver asked cap(), and cap() asked preset() again
 * until the stack ran out (the S24 crashed on the Play page and at stream start). These must finish.
 */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class StreamChoiceCustomLoopTest {
    @Test
    public void customChoiceResolvesWithoutLoopingForEver() {
        Context c = ApplicationProvider.getApplicationContext();
        StreamChoice.setRememberPerNetwork(c, false);
        StreamChoice.setQualityGlobal(c, "good");
        StreamPlan.Network now = StreamChoice.network(c);

        assertEquals(StreamPlan.Preset.GOOD, StreamChoice.preset(c, now));
        assertNotNull(StreamChoice.cap(c, now));
        StreamResolver.Result r = StreamResolver.resolve(c, null);
        assertEquals(StreamPlan.Preset.GOOD, r.preset);
        assertNotNull(r.step);
    }

    @Test
    public void customChosenPerNetworkResolvesToo() {
        Context c = ApplicationProvider.getApplicationContext();
        StreamChoice.setRememberPerNetwork(c, true);
        StreamChoice.setQualityForNetwork(c, StreamChoice.currentNetKey(c), "good");
        StreamPlan.Network now = StreamChoice.network(c);

        assertEquals(StreamPlan.Preset.GOOD, StreamChoice.preset(c, now));
        assertNotNull(StreamResolver.resolve(c, null).step);
    }
}
