package id.ginkgo.cinezoom.segmentation;

/** Cuts out whatever object lies under a point, of any kind. */
public interface ObjectModel {
    int size();

    /**
     * @param argb   {@code size() * size()} pixels
     * @param x      point on the object, normalized
     * @return probability per pixel, or null when the model cannot run
     */
    float[] segment(int[] argb, float x, float y);
}
