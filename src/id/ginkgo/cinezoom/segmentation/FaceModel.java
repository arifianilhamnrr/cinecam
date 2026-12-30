package id.ginkgo.cinezoom.segmentation;

import java.util.List;

/** Finds faces in a square image. */
public interface FaceModel {
    int size();

    /** @param argb {@code size() * size()} pixels */
    List<FaceBox> detect(int[] argb);
}
