package id.ginkgo.cinezoom.model;

import android.net.Uri;

public class MediaItem {
    public final long id;
    public final Uri uri;
    public final String displayName;
    public final String mimeType;
    public final boolean isVideo;
    public final long dateAddedSec;
    public final long sizeBytes;
    public final int width;
    public final int height;
    public final long durationMs;

    public MediaItem(
            long id,
            Uri uri,
            String displayName,
            String mimeType,
            boolean isVideo,
            long dateAddedSec,
            long sizeBytes,
            int width,
            int height,
            long durationMs) {
        this.id = id;
        this.uri = uri;
        this.displayName = displayName;
        this.mimeType = mimeType;
        this.isVideo = isVideo;
        this.dateAddedSec = dateAddedSec;
        this.sizeBytes = sizeBytes;
        this.width = width;
        this.height = height;
        this.durationMs = durationMs;
    }
}
