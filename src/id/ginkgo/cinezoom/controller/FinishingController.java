package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.net.Uri;
import android.util.Log;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import id.ginkgo.cinezoom.gl.VideoFinisher;
import id.ginkgo.cinezoom.util.ProcessingNotifier;
import id.ginkgo.cinezoom.view.CameraScreenView;

/**
 * Runs the finishing pass on recorded videos, one at a time, and reports progress in the
 * status bar notification center so the camera viewfinder stays uncluttered. The unprocessed
 * recording is only removed after the finished one has been written.
 */
public final class FinishingController {
    private static final String TAG = "CineZoom.Finishing";

    private final Activity activity;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private Runnable onSaved;

    public FinishingController(Activity activity, CameraScreenView view) {
        this.activity = activity;
    }

    public void setOnSaved(Runnable onSaved) {
        this.onSaved = onSaved;
    }

    public void finishVideo(VideoFinisher.Job job) {
        ProcessingNotifier.showVideoProcessing(activity, "Finishing video…", -1);
        // Not tied to the activity: the work goes on if the user leaves the camera screen
        executor.execute(() -> {
            Uri result = null;
            try {
                result = new VideoFinisher(activity).process(job,
                        percent -> ProcessingNotifier.showVideoProcessing(activity, "Finishing video…", percent));
                if (result != null) activity.getContentResolver().delete(job.source, null, null);
            } catch (Throwable e) {
                Log.e(TAG, "Finishing failed", e);
            }
            final boolean done = result != null;
            ProcessingNotifier.clearVideoProcessing(activity);
            activity.runOnUiThread(() -> {
                if (!done) {
                    Toast.makeText(activity, "Finishing gagal, video asli tetap tersimpan",
                            Toast.LENGTH_SHORT).show();
                }
                if (onSaved != null) onSaved.run();
            });
        });
    }
}
