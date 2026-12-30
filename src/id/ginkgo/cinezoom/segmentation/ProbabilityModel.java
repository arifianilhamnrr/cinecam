package id.ginkgo.cinezoom.segmentation;

/** A model that says for every pixel how likely it belongs to a person. */
public interface ProbabilityModel {
    /** Width and height of the model input and output. */
    int size();

    /**
     * @param argb {@code size() * size()} upright pixels
     * @return {@code size() * size()} probabilities, or null when the model cannot run
     */
    float[] predict(int[] argb);
}
