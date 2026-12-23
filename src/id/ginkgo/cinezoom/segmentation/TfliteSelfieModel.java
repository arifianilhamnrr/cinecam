package id.ginkgo.cinezoom.segmentation;

import android.content.Context;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** MediaPipe Selfie Segmentation (Apache 2.0) on TensorFlow Lite. Fully offline. */
public final class TfliteSelfieModel implements ProbabilityModel {
    private static final String TAG = "CineZoom.Segment";
    private static final String ASSET = "selfie_segmenter.tflite";
    private static final int SIZE = 256;

    private final Interpreter interpreter;
    private final ByteBuffer input = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder());
    private final ByteBuffer output = ByteBuffer.allocateDirect(SIZE * SIZE * 4).order(ByteOrder.nativeOrder());

    private TfliteSelfieModel(Interpreter interpreter) {
        this.interpreter = interpreter;
    }

    /** @return null when this phone cannot load the library or model. */
    public static TfliteSelfieModel load(Context context) {
        try (InputStream in = context.getAssets().open(ASSET)) {
            byte[] bytes = new byte[in.available()];
            int read = 0;
            while (read < bytes.length) {
                int n = in.read(bytes, read, bytes.length - read);
                if (n < 0) break;
                read += n;
            }
            ByteBuffer model = ByteBuffer.allocateDirect(read).order(ByteOrder.nativeOrder());
            model.put(bytes, 0, read);
            model.rewind();
            Interpreter.Options options = new Interpreter.Options();
            options.setNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
            return new TfliteSelfieModel(new Interpreter(model, options));
        } catch (Throwable e) {
            Log.w(TAG, "Segmentation model unavailable", e);
            return null;
        }
    }

    @Override
    public int size() {
        return SIZE;
    }

    @Override
    public synchronized float[] predict(int[] argb) {
        try {
            input.rewind();
            for (int i = 0; i < SIZE * SIZE; i++) {
                int p = argb[i];
                input.putFloat(((p >> 16) & 0xFF) / 255f);
                input.putFloat(((p >> 8) & 0xFF) / 255f);
                input.putFloat((p & 0xFF) / 255f);
            }
            input.rewind();
            output.rewind();
            interpreter.run(input, output);
            output.rewind();
            FloatBuffer floats = output.asFloatBuffer();
            float[] result = new float[SIZE * SIZE];
            floats.get(result);
            return result;
        } catch (Throwable e) {
            Log.w(TAG, "Segmentation failed", e);
            return null;
        }
    }
}
