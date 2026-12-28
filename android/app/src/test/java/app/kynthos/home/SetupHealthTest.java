package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Unit tests for the Setup and health report model and its pure helpers. */
public class SetupHealthTest {
    private static final String SAMPLE_JSON = "{"
            + "\"checked_at\":\"18:42\","
            + "\"ready\":7,"
            + "\"total\":9,"
            + "\"unknown_report_field\":\"ignored\","
            + "\"items\":["
            + "{\"id\":\"host\",\"title\":\"Streaming host\",\"status\":\"ready\",\"optional\":false,"
            + "\"summary\":\"Apollo is running.\",\"purpose\":\"Keeps games streamable.\","
            + "\"steps\":[\"Open Apollo\",\"Check status\"],"
            + "\"links\":[{\"label\":\"Apollo guide\",\"url\":\"https://example.org/apollo\"}],"
            + "\"fix\":{\"label\":\"Restart host\",\"admin\":false},"
            + "\"detail\":{\"port\":47990}},"
            + "{\"id\":\"firewall\",\"title\":\"Windows Firewall\",\"status\":\"needs\",\"optional\":false,"
            + "\"summary\":\"Port 47984 is blocked.\",\"purpose\":\"Allows the phone to connect.\","
            + "\"steps\":[\"Allow Kynthos through the firewall\"],"
            + "\"links\":[],"
            + "\"fix\":{\"label\":\"Allow ports\",\"admin\":true},"
            + "\"extra_unknown_field\":{\"nested\":true}},"
            + "{\"id\":\"gpu\",\"title\":\"Graphics driver\",\"status\":\"problem\",\"optional\":false,"
            + "\"summary\":\"Driver crashed earlier.\",\"purpose\":\"Needed for hardware encoding.\","
            + "\"steps\":[\"Update the driver\",\"Restart the PC\"],"
            + "\"links\":[{\"label\":\"Driver page\",\"url\":\"https://example.org/gpu\"}],"
            + "\"fix\":null},"
            + "{\"id\":\"lights\",\"title\":\"PC lights\",\"status\":\"optional\",\"optional\":true,"
            + "\"summary\":\"Another app controls the lights.\",\"purpose\":\"Lets the phone toggle lights.\","
            + "\"steps\":[\"Hand over control\"],"
            + "\"links\":[],"
            + "\"fix\":{\"label\":\"Take over\",\"admin\":true}},"
            + "{\"id\":\"wake\",\"title\":\"Wake on LAN\",\"status\":\"ready\",\"optional\":false,"
            + "\"summary\":\"Ethernet wake is enabled.\",\"purpose\":\"Wakes the PC from sleep.\","
            + "\"steps\":[],\"links\":[],\"fix\":null},"
            + "{\"id\":\"audio\",\"title\":\"Virtual audio\",\"status\":\"ready\",\"optional\":false,"
            + "\"summary\":\"Audio sink installed.\",\"purpose\":\"Sends game sound to the phone.\","
            + "\"steps\":[],\"links\":[],\"fix\":null},"
            + "{\"id\":\"hdr\",\"title\":\"HDR display\",\"status\":\"ready\",\"optional\":true,"
            + "\"summary\":\"Virtual HDR display ready.\",\"purpose\":\"Matches phone HDR.\","
            + "\"steps\":[],\"links\":[],\"fix\":null},"
            + "{\"id\":\"tailscale\",\"title\":\"Away tunnel\",\"status\":\"ready\",\"optional\":false,"
            + "\"summary\":\"Connected.\",\"purpose\":\"Play away from home.\","
            + "\"steps\":[],\"links\":[],\"fix\":null},"
            + "{\"id\":\"service\",\"title\":\"Kynthos service\",\"status\":\"ready\",\"optional\":false,"
            + "\"summary\":\"Running in background.\",\"purpose\":\"Keeps controls reachable.\","
            + "\"steps\":[],\"links\":[],\"fix\":null}"
            + "]"
            + "}";

    @Test
    public void parsesFullSampleReportIncludingNullFixAndUnknownFields() {
        SetupHealth.Report r = SetupHealth.fromJson(SAMPLE_JSON);
        assertNotNull(r);
        assertEquals("18:42", r.checked_at);
        assertEquals(7, r.ready);
        assertEquals(9, r.total);
        assertNotNull(r.items);
        assertEquals(9, r.items.size());

        SetupHealth.Item host = r.items.get(0);
        assertEquals("host", host.id);
        assertEquals("Streaming host", host.title);
        assertEquals("ready", host.status);
        assertFalse(host.optional);
        assertEquals("Apollo is running.", host.summary);
        assertEquals("Keeps games streamable.", host.purpose);
        assertEquals(Arrays.asList("Open Apollo", "Check status"), host.steps);
        assertEquals(1, host.links.size());
        assertEquals("Apollo guide", host.links.get(0).label);
        assertEquals("https://example.org/apollo", host.links.get(0).url);
        assertNotNull(host.fix);
        assertEquals("Restart host", host.fix.label);
        assertFalse(host.fix.admin);
        assertNotNull(host.detail);
        assertEquals(47990, host.detail.get("port").getAsInt());

        SetupHealth.Item firewall = r.items.get(1);
        assertEquals("firewall", firewall.id);
        assertNotNull(firewall.fix);
        assertEquals("Allow ports", firewall.fix.label);
        assertTrue(firewall.fix.admin);

        SetupHealth.Item gpu = r.items.get(2);
        assertEquals("gpu", gpu.id);
        assertNull(gpu.fix);
    }

    @Test
    public void fromJsonReturnsNullForNullOrBlankInput() {
        assertNull(SetupHealth.fromJson(null));
        assertNull(SetupHealth.fromJson(""));
        assertNull(SetupHealth.fromJson("   \n\t "));
    }

    @Test
    public void pillWordMapsEveryStatusCleanly() {
        assertEquals("Ready", SetupHealth.pillWord(SetupHealth.STATUS_READY));
        assertEquals("Needs setup", SetupHealth.pillWord(SetupHealth.STATUS_NEEDS));
        assertEquals("Problem", SetupHealth.pillWord(SetupHealth.STATUS_PROBLEM));
        assertEquals("Optional", SetupHealth.pillWord(SetupHealth.STATUS_OPTIONAL));
        assertEquals("Optional", SetupHealth.pillWord(null));
        assertEquals("Optional", SetupHealth.pillWord("unknown"));
    }

    @Test
    public void ringTextAndProgressFormatAndClampNumbers() {
        SetupHealth.Report r = SetupHealth.fromJson(SAMPLE_JSON);
        assertEquals("7/9", SetupHealth.ringText(r));
        assertEquals(7f / 9f, SetupHealth.ringProgress(r), 0.0001f);

        assertEquals("0/0", SetupHealth.ringText(null));
        assertEquals(0f, SetupHealth.ringProgress(null), 0.0001f);

        SetupHealth.Report zeroTotal = reportWithCounts(3, 0);
        assertEquals("3/0", SetupHealth.ringText(zeroTotal));
        assertEquals(0f, SetupHealth.ringProgress(zeroTotal), 0.0001f);

        SetupHealth.Report overReady = reportWithCounts(12, 9);
        assertEquals(1f, SetupHealth.ringProgress(overReady), 0.0001f);

        SetupHealth.Report negative = reportWithCounts(-2, -5);
        assertEquals("0/0", SetupHealth.ringText(negative));
        assertEquals(0f, SetupHealth.ringProgress(negative), 0.0001f);

        SetupHealth.Report negativeReady = reportWithCounts(-1, 4);
        assertEquals("0/4", SetupHealth.ringText(negativeReady));
        assertEquals(0f, SetupHealth.ringProgress(negativeReady), 0.0001f);
    }

    @Test
    public void overallTonePicksWorstStatusAcrossItems() {
        assertEquals(SetupHealth.Tone.OK, SetupHealth.overallTone(null));

        SetupHealth.Report empty = new SetupHealth.Report();
        assertEquals(SetupHealth.Tone.OK, SetupHealth.overallTone(empty));

        SetupHealth.Report sample = SetupHealth.fromJson(SAMPLE_JSON);
        assertEquals(SetupHealth.Tone.PROBLEM, SetupHealth.overallTone(sample));

        SetupHealth.Report needsOnly = reportWithStatuses(
                SetupHealth.STATUS_READY,
                null,
                SetupHealth.STATUS_NEEDS,
                SetupHealth.STATUS_OPTIONAL);
        assertEquals(SetupHealth.Tone.WARN, SetupHealth.overallTone(needsOnly));

        SetupHealth.Report allGood = reportWithStatuses(
                SetupHealth.STATUS_READY,
                SetupHealth.STATUS_OPTIONAL);
        assertEquals(SetupHealth.Tone.OK, SetupHealth.overallTone(allGood));

        SetupHealth.Report problemAfterNeeds = reportWithStatuses(
                SetupHealth.STATUS_NEEDS,
                SetupHealth.STATUS_PROBLEM);
        assertEquals(SetupHealth.Tone.PROBLEM, SetupHealth.overallTone(problemAfterNeeds));
    }

    @Test
    public void rowValueShowsReadyCountOrCheckWhenMissing() {
        assertEquals("check", SetupHealth.rowValue(null));
        SetupHealth.Report sample = SetupHealth.fromJson(SAMPLE_JSON);
        assertEquals("7 of 9 ready", SetupHealth.rowValue(sample));
        assertEquals("0 of 0 ready", SetupHealth.rowValue(reportWithCounts(-3, -1)));
    }

    @Test
    public void checkedAtTextTrimsOrLeavesEmpty() {
        assertEquals("", SetupHealth.checkedAtText(null));
        SetupHealth.Report r = new SetupHealth.Report();
        assertEquals("", SetupHealth.checkedAtText(r));
        r.checked_at = "   ";
        assertEquals("", SetupHealth.checkedAtText(r));
        r.checked_at = " 18:42 ";
        assertEquals("Checked at 18:42", SetupHealth.checkedAtText(r));
    }

    @Test
    public void requiredAndOptionalGroupsKeepPcOrderAndSkipNulls() {
        assertTrue(SetupHealth.requiredItems(null).isEmpty());
        assertTrue(SetupHealth.optionalItems(null).isEmpty());

        SetupHealth.Report empty = new SetupHealth.Report();
        assertTrue(SetupHealth.requiredItems(empty).isEmpty());
        assertTrue(SetupHealth.optionalItems(empty).isEmpty());

        SetupHealth.Report sample = SetupHealth.fromJson(SAMPLE_JSON);
        List<SetupHealth.Item> req = SetupHealth.requiredItems(sample);
        List<SetupHealth.Item> opt = SetupHealth.optionalItems(sample);

        assertEquals(Arrays.asList("host", "firewall", "gpu", "wake", "audio", "tailscale", "service"), ids(req));
        assertEquals(Arrays.asList("lights", "hdr"), ids(opt));

        sample.items.add(2, null);
        assertEquals(7, SetupHealth.requiredItems(sample).size());
        assertEquals(2, SetupHealth.optionalItems(sample).size());
    }

    @Test
    public void findItemMatchesIdAndHandlesNulls() {
        assertNull(SetupHealth.findItem(null, "host"));
        SetupHealth.Report empty = new SetupHealth.Report();
        assertNull(SetupHealth.findItem(empty, "host"));

        SetupHealth.Report sample = SetupHealth.fromJson(SAMPLE_JSON);
        assertNull(SetupHealth.findItem(sample, null));
        assertNull(SetupHealth.findItem(sample, "missing"));

        sample.items.add(0, null);
        SetupHealth.Item found = SetupHealth.findItem(sample, "gpu");
        assertNotNull(found);
        assertEquals("Graphics driver", found.title);
    }

    private static SetupHealth.Report reportWithCounts(int ready, int total) {
        SetupHealth.Report r = new SetupHealth.Report();
        r.ready = ready;
        r.total = total;
        return r;
    }

    private static SetupHealth.Report reportWithStatuses(String... statuses) {
        SetupHealth.Report r = new SetupHealth.Report();
        r.items = new ArrayList<>();
        for (int i = 0; i < statuses.length; i++) {
            if (statuses[i] == null) {
                r.items.add(null);
                continue;
            }
            SetupHealth.Item item = new SetupHealth.Item();
            item.id = "item-" + i;
            item.status = statuses[i];
            r.items.add(item);
        }
        return r;
    }

    private static List<String> ids(List<SetupHealth.Item> items) {
        if (items == null) return Collections.emptyList();
        List<String> out = new ArrayList<>(items.size());
        for (SetupHealth.Item item : items) {
            out.add(item.id);
        }
        return out;
    }
}
