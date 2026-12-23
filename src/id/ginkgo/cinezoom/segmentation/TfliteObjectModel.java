package id.ginkgo.cinezoom.segmentation;

import android.content.Context;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.nio.ByteBuffer;

/**
 * Any object under a point: MediaPipe Magic Touch interactive segmentation (Apache 2.0).
 * The fourth input channel marks the point with a small disc.
 */
final class TfliteObjectModel extends TfliteModel implements ObjectModel {
    private static final int SIZE = 512;
    private static final int RADIUS = 8;
    private final ByteBuffer input = buffer(SIZE * SIZE * 4 * 4);
    private final ByteBuffer output = buffer(SIZE * SIZE * 4);

    private TfliteObjectModel(Interpreter interpreter) {
        super(interpreter);
    }

    static TfliteObjectModel load(Context context) {
        Interpreter i = open(context, "object_segmenter.tflite");
        return i == null ? null : new TfliteObjectModel(i);
    }

    @Override
    public int size() {
        return SIZE;
    }

    @Override
    public synchronized float[] segment(int[] argb, float x, float y) {
        try {
            float px = x * SIZE;
            float py = y * SIZE;
            input.rewind();
            for (int row = 0; row < SIZE; row++) {
                float dy = row - py;
                for (int col = 0; col < SIZE; col++) {
                    float dx = col - px;
                    putRgb(input, argb[row * SIZE + col], 0f, 1f / 255f);
                    input.putFloat(dx * dx + dy * dy <= RADIUS * RADIUS ? 1f : 0f);
                }
            }
            input.rewind();
            output.rewind();
            interpreter.run(input, output);
            return floats(output, SIZE * SIZE);
        } catch (Throwable e) {
            Log.w(TAG, "Object segmentation failed", e);
            return null;
        }
    }
}
