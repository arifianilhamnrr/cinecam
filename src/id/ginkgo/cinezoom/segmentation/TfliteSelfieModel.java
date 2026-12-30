package id.ginkgo.cinezoom.segmentation;

import android.content.Context;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.nio.ByteBuffer;

/** People: MediaPipe Selfie Segmentation (Apache 2.0). */
final class TfliteSelfieModel extends TfliteModel implements ProbabilityModel {
    private static final int SIZE = 256;
    private final ByteBuffer input = buffer(SIZE * SIZE * 3 * 4);
    private final ByteBuffer output = buffer(SIZE * SIZE * 4);

    private TfliteSelfieModel(Interpreter interpreter) {
        super(interpreter);
    }

    static TfliteSelfieModel load(Context context) {
        Interpreter i = open(context, "selfie_segmenter.tflite");
        return i == null ? null : new TfliteSelfieModel(i);
    }

    @Override
    public int size() {
        return SIZE;
    }

    @Override
    public synchronized float[] predict(int[] argb) {
        try {
            input.rewind();
            for (int i = 0; i < SIZE * SIZE; i++) putRgb(input, argb[i], 0f, 1f / 255f);
            input.rewind();
            output.rewind();
            interpreter.run(input, output);
            return floats(output, SIZE * SIZE);
        } catch (Throwable e) {
            Log.w(TAG, "Person segmentation failed", e);
            return null;
        }
    }
}
