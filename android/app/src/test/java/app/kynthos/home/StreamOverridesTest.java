package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.stream.preferences.PreferenceConfiguration;

import org.junit.Test;

/**
 * Unit tests for {@link StreamOverrides}: VERY_POOR forces stereo audio, 1024-byte packets,
 * and prefers HEVC when decodable without forcing an unsupported codec; other presets stay unchanged.
 */
public class StreamOverridesTest {
    private static final int H264 = 1;
    private static final int H265 = 2;
    private static final int AV1 = 4;

    @Test
    public void veryPoorOverridesPacketSizeAudioAndCodecWithHevcSupported() {
        int baseFormats = H264 | H265 | AV1;
        StreamOverrides.Decision d = StreamOverrides.resolve(
                Preset.VERY_POOR, StreamOverrides.DEFAULT_MAX_PACKET_SIZE, baseFormats, true, H264, H265);

        assertEquals(1024, d.maxPacketSize);
        assertTrue(d.stereoAudio);
        assertTrue(d.preferHevc);
        assertEquals(H264 | H265, d.supportedVideoFormats);
        assertEquals(0, d.supportedVideoFormats & AV1);
        assertEquals(PreferenceConfiguration.FormatOption.AUTO,
                StreamOverrides.videoFormatOption(Preset.VERY_POOR, PreferenceConfiguration.FormatOption.FORCE_H264));
    }

    @Test
    public void veryPoorFallsBackToH264WhenHevcUnavailableAndNeverForcesHevc() {
        int baseFormats = H264;
        StreamOverrides.Decision d = StreamOverrides.resolve(
                Preset.VERY_POOR, 1392, baseFormats, false, H264, H265);

        assertEquals(1024, d.maxPacketSize);
        assertTrue(d.stereoAudio);
        assertFalse(d.preferHevc);
        assertEquals(H264, d.supportedVideoFormats);
        assertEquals(0, d.supportedVideoFormats & H265);
    }

    @Test
    public void otherPresetsKeepExistingPacketAudioAndCodecBehaviour() {
        int baseFormats = H264 | H265 | AV1;
        for (Preset p : new Preset[]{Preset.GOOD, Preset.OK, Preset.POOR, null}) {
            StreamOverrides.Decision d = StreamOverrides.resolve(p, 1392, baseFormats, true, H264, H265);
            assertEquals(1392, d.maxPacketSize);
            assertFalse(d.stereoAudio);
            assertFalse(d.preferHevc);
            assertEquals(baseFormats, d.supportedVideoFormats);
            assertEquals(PreferenceConfiguration.FormatOption.FORCE_H264,
                    StreamOverrides.videoFormatOption(p, PreferenceConfiguration.FormatOption.FORCE_H264));
            assertEquals(PreferenceConfiguration.FormatOption.FORCE_AV1,
                    StreamOverrides.videoFormatOption(p, PreferenceConfiguration.FormatOption.FORCE_AV1));
        }
    }
}
