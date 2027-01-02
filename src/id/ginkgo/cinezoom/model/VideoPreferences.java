package id.ginkgo.cinezoom.model;

/** The part of the settings that decides the video format. */
public interface VideoPreferences {
    int getVideoResolution();
    int getVideoFps();
    default boolean isDualCamEnabled() { return false; }
}
