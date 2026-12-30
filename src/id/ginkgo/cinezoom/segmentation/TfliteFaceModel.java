package id.ginkgo.cinezoom.segmentation;

import android.content.Context;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Faces up to about 5 m away: MediaPipe BlazeFace full range (Apache 2.0). */
final class TfliteFaceModel extends TfliteModel implements FaceModel {
    private static final int ANCHORS = BlazeFace.GRID * BlazeFace.GRID;
    private final ByteBuffer input = buffer(BlazeFace.INPUT * BlazeFace.INPUT * 3 * 4);
    private final ByteBuffer boxes = buffer(ANCHORS * BlazeFace.VALUES * 4);
    private final ByteBuffer scores = buffer(ANCHORS * 4);
    private final int boxOutput;

    private TfliteFaceModel(Interpreter interpreter) {
        super(interpreter);
        boxOutput = interpreter.getOutputTensor(0).shape()[2] == BlazeFace.VALUES ? 0 : 1;
    }

    static TfliteFaceModel load(Context context) {
        Interpreter i = open(context, "face_detector.tflite");
        return i == null ? null : new TfliteFaceModel(i);
    }

    @Override
    public int size() {
        return BlazeFace.INPUT;
    }

    @Override
    public synchronized List<FaceBox> detect(int[] argb) {
        try {
            input.rewind();
            for (int i = 0; i < BlazeFace.INPUT * BlazeFace.INPUT; i++) {
                putRgb(input, argb[i], -1f, 1f / 127.5f);
            }
            input.rewind();
            boxes.rewind();
            scores.rewind();
            Map<Integer, Object> outputs = new HashMap<>();
            outputs.put(boxOutput, boxes);
            outputs.put(1 - boxOutput, scores);
            interpreter.runForMultipleInputsOutputs(new Object[]{input}, outputs);
            return BlazeFace.decode(floats(boxes, ANCHORS * BlazeFace.VALUES), floats(scores, ANCHORS));
        } catch (Throwable e) {
            Log.w(TAG, "Face detection failed", e);
            return Collections.emptyList();
        }
    }
}
