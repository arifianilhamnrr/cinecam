package id.ginkgo.cinezoom.segmentation;

import android.content.Context;

/** Loads the models once; every stream (viewfinder, photo, video) gets its own segmenter. */
public final class Segmenters {
    private static boolean loaded = false;
    private static ProbabilityModel person;
    private static FaceModel face;
    private static ObjectModel object;

    private Segmenters() {}

    private static synchronized void load(Context context) {
        if (loaded) return;
        person = TfliteSelfieModel.load(context);
        face = TfliteFaceModel.load(context);
        object = TfliteObjectModel.load(context);
        loaded = true;
    }

    public static SceneSegmenter create(Context context, boolean thorough) {
        load(context);
        return new SceneSegmenter(person, face, object, thorough);
    }

    /** True once the models are loaded and faces come from them rather than the camera. */
    public static synchronized boolean detectsFaces() {
        return person != null && face != null;
    }
}
