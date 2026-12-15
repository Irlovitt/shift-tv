package com.limelight.preferences;

/**
 * Stream settings used by the decoder. Shift sets these itself instead of Moonlight's settings
 * screen; field names match Moonlight's PreferenceConfiguration.
 */
public class PreferenceConfiguration {
    public enum FormatOption { AUTO, FORCE_AV1, FORCE_HEVC, FORCE_H264 }

    public static final int FRAME_PACING_MIN_LATENCY = 0;
    public static final int FRAME_PACING_BALANCED = 1;
    public static final int FRAME_PACING_CAP_FPS = 2;
    public static final int FRAME_PACING_MAX_SMOOTHNESS = 3;

    public int width = 1920;
    public int height = 1080;
    public int fps = 60;
    public int bitrate = 20000;
    public FormatOption videoFormat = FormatOption.AUTO;
    public boolean fullRange = false;
    public int framePacing = FRAME_PACING_BALANCED;
    public boolean enablePerfOverlay = false;
}
