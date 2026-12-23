package id.ginkgo.cinezoom.segmentation;

import android.content.Context;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Loading and buffer handling shared by the bundled TensorFlow Lite models. */
abstract class TfliteModel {
    static final String TAG = "CineZoom.Model";

    final Interpreter interpreter;

    TfliteModel(Interpreter interpreter) {
        this.interpreter = interpreter;
    }

    /** @return null when this phone cannot load the library or the model. */
    static Interpreter open(Context context, String asset) {
        try (InputStream in = context.getAssets().open(asset)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(1 << 20);
            byte[] chunk = new byte[1 << 16];
            for (int n = in.read(chunk); n >= 0; n = in.read(chunk)) bytes.write(chunk, 0, n);
            ByteBuffer model = buffer(bytes.size());
            model.put(bytes.toByteArray());
            model.rewind();
            Interpreter.Options options = new Interpreter.Options();
            options.setNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
            return new Interpreter(model, options);
        } catch (Throwable e) {
            Log.w(TAG, "Model unavailable: " + asset, e);
            return null;
        }
    }

    static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    static void putRgb(ByteBuffer input, int argb, float offset, float scale) {
        input.putFloat(((argb >> 16) & 0xFF) * scale + offset);
        input.putFloat(((argb >> 8) & 0xFF) * scale + offset);
        input.putFloat((argb & 0xFF) * scale + offset);
    }

    static float[] floats(ByteBuffer output, int count) {
        output.rewind();
        float[] result = new float[count];
        output.asFloatBuffer().get(result);
        return result;
    }
}
