package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.net.Uri;
import android.util.Log;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import id.ginkgo.cinezoom.gl.VideoFinisher;
import id.ginkgo.cinezoom.view.CameraScreenView;

/**
 * Runs the finishing pass on recorded videos, one at a time, and shows its progress. The
 * unprocessed recording is only removed after the finished one has been written.
 */
public final class FinishingController {
    private static final String TAG = "CineZoom.Finishing";

    private final Activity activity;
    private final CameraScreenView view;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private Runnable onSaved;

    public FinishingController(Activity activity, CameraScreenView view) {
        this.activity = activity;
        this.view = view;
    }

    public void setOnSaved(Runnable onSaved) {
        this.onSaved = onSaved;
    }

    public void finishVideo(VideoFinisher.Job job) {
        view.showProgress("Finishing video…");
        // Not tied to the activity: the work goes on if the user leaves the camera screen
        executor.execute(() -> {
            Uri result = null;
            try {
                result = new VideoFinisher(activity).process(job,
                        percent -> activity.runOnUiThread(() -> view.showProgress("Finishing video " + percent + "%")));
                if (result != null) activity.getContentResolver().delete(job.source, null, null);
            } catch (Throwable e) {
                Log.e(TAG, "Finishing failed", e);
            }
            final boolean done = result != null;
            activity.runOnUiThread(() -> {
                view.hideProgress();
                Toast.makeText(activity, done ? "Video finishing selesai"
                        : "Finishing gagal, video asli tetap tersimpan", Toast.LENGTH_SHORT).show();
                if (onSaved != null) onSaved.run();
            });
        });
    }
}
