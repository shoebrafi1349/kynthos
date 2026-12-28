package app.kynthos.home;

import app.kynthos.stream.preferences.PreferenceConfiguration;

/**
 * Pure stream-configuration overrides for the resolved profile preset.
 * Only VERY_POOR changes audio channels, packet size, or codec preference;
 * all other presets preserve existing behaviour.
 */
public final class StreamOverrides {
    public static final int DEFAULT_MAX_PACKET_SIZE = 1392;
    public static final int VERY_POOR_MAX_PACKET_SIZE = 1024;

    private StreamOverrides() {}

    /** Packet size for the resolved preset, keeping {@code currentPacketSize} for other presets. */
    public static int maxPacketSize(StreamPlan.Preset preset, int currentPacketSize) {
        return preset == StreamPlan.Preset.VERY_POOR ? VERY_POOR_MAX_PACKET_SIZE : currentPacketSize;
    }

    /** True when the preset requires stereo audio instead of the saved audio setting. */
    public static boolean forceStereo(StreamPlan.Preset preset) {
        return preset == StreamPlan.Preset.VERY_POOR;
    }

    /**
     * Preference video format before MediaCodec decoder discovery.
     * VERY_POOR selects AUTO so HEVC capability is probed without forcing a missing codec or
     * locking into FORCE_H264 / FORCE_AV1. Other presets keep {@code currentOption}.
     */
    public static PreferenceConfiguration.FormatOption videoFormatOption(
            StreamPlan.Preset preset, PreferenceConfiguration.FormatOption currentOption) {
        if (preset != StreamPlan.Preset.VERY_POOR) {
            return currentOption;
        }
        return PreferenceConfiguration.FormatOption.AUTO;
    }

    /**
     * Resolves supported video format flags without importing JNI classes directly.
     * For VERY_POOR: returns {@code h264Mask | h265Mask} when the device can decode HEVC
     * (preferring HEVC with H.264 fallback), or {@code h264Mask} otherwise (never forcing HEVC).
     * Other presets return {@code currentSupportedFormats} unchanged.
     */
    public static int resolveSupportedVideoFormats(
            StreamPlan.Preset preset,
            int currentSupportedFormats,
            boolean deviceCanDecodeHevc,
            int h264Mask,
            int h265Mask) {
        if (preset != StreamPlan.Preset.VERY_POOR) {
            return currentSupportedFormats;
        }
        return deviceCanDecodeHevc ? (h264Mask | h265Mask) : h264Mask;
    }

    /** Pure resolved override values for stream configuration and unit tests. */
    static final class Decision {
        final int maxPacketSize;
        final boolean stereoAudio;
        final boolean preferHevc;
        final int supportedVideoFormats;

        Decision(int maxPacketSize, boolean stereoAudio, boolean preferHevc, int supportedVideoFormats) {
            this.maxPacketSize = maxPacketSize;
            this.stereoAudio = stereoAudio;
            this.preferHevc = preferHevc;
            this.supportedVideoFormats = supportedVideoFormats;
        }
    }

    /** Computes all stream overrides for a preset in one pure step. */
    static Decision resolve(
            StreamPlan.Preset preset,
            int currentPacketSize,
            int currentSupportedFormats,
            boolean deviceCanDecodeHevc,
            int h264Mask,
            int h265Mask) {
        boolean veryPoor = preset == StreamPlan.Preset.VERY_POOR;
        int packetSize = maxPacketSize(preset, currentPacketSize);
        int formats = resolveSupportedVideoFormats(
                preset, currentSupportedFormats, deviceCanDecodeHevc, h264Mask, h265Mask);
        return new Decision(packetSize, veryPoor, veryPoor && deviceCanDecodeHevc, formats);
    }
}
