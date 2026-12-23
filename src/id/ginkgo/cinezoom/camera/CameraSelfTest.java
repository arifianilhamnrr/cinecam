package id.ginkgo.cinezoom.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Proves which cameras really work by opening each one and waiting for a preview frame.
 * Blocking; call from a background thread with the live camera closed.
 */
public final class CameraSelfTest {
    private static final String TAG = "CineZoom.SelfTest";
    private static final long TIMEOUT_MS = 3000L;

    public static final class Result {
        public final Set<String> passed = new LinkedHashSet<>();
        public final Set<String> failed = new LinkedHashSet<>();
    }

    private final CameraManager manager;

    public CameraSelfTest(Context context) {
        manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
    }

    public Result run(List<String> cameraIds) {
        Result result = new Result();
        HandlerThread thread = new HandlerThread("CineZoomSelfTest");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        try {
            for (String id : cameraIds) {
                (streams(id, handler) ? result.passed : result.failed).add(id);
            }
        } finally {
            thread.quitSafely();
        }
        return result;
    }

    @SuppressLint("MissingPermission")
    private boolean streams(String id, Handler handler) {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean gotFrame = new AtomicBoolean(false);
        final CameraDevice[] device = new CameraDevice[1];
        SurfaceTexture texture = new SurfaceTexture(false);
        texture.setDefaultBufferSize(640, 480);
        Surface surface = new Surface(texture);
        try {
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    device[0] = camera;
                    try {
                        startPreview(camera, surface, handler, gotFrame, done);
                    } catch (Exception e) {
                        Log.w(TAG, "Preview failed on camera " + id, e);
                        done.countDown();
                    }
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    done.countDown();
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    done.countDown();
                }
            }, handler);
            done.await(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            Log.w(TAG, "Open failed for camera " + id, e);
        } finally {
            if (device[0] != null) device[0].close();
            surface.release();
            texture.release();
        }
        return gotFrame.get();
    }

    private void startPreview(CameraDevice camera, Surface surface, Handler handler,
                              AtomicBoolean gotFrame, CountDownLatch done) throws Exception {
        CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
        request.addTarget(surface);
        camera.createCaptureSession(new SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                Collections.singletonList(new OutputConfiguration(surface)),
                handler::post,
                new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(CameraCaptureSession session) {
                        try {
                            session.capture(request.build(), new CameraCaptureSession.CaptureCallback() {
                                @Override
                                public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r,
                                                               TotalCaptureResult total) {
                                    gotFrame.set(true);
                                    done.countDown();
                                }

                                @Override
                                public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r,
                                                            android.hardware.camera2.CaptureFailure f) {
                                    done.countDown();
                                }
                            }, handler);
                        } catch (Exception e) {
                            done.countDown();
                        }
                    }

                    @Override
                    public void onConfigureFailed(CameraCaptureSession session) {
                        done.countDown();
                    }
                }));
    }
}
