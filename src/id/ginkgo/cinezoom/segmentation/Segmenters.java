package id.ginkgo.cinezoom.segmentation;

import android.content.Context;

/** Loads the model once and shares it between the viewfinder and photo processing. */
public final class Segmenters {
    private static SubjectSegmenter shared;

    private Segmenters() {}

    public static synchronized SubjectSegmenter get(Context context) {
        if (shared == null) shared = new SubjectSegmenter(TfliteSelfieModel.load(context));
        return shared;
    }
}
