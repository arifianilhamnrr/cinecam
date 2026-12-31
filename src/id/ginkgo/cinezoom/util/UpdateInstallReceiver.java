package id.ginkgo.cinezoom.util;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/** Receives Android PackageInstaller status callbacks for in-app GitHub updates. */
public final class UpdateInstallReceiver extends BroadcastReceiver {
    public static final String ACTION_INSTALL_RESULT = "id.ginkgo.cinezoom.UPDATE_INSTALL_RESULT";

    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_INSTALL_RESULT.equals(intent.getAction())) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION:
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(confirm);
                }
                break;
            case PackageInstaller.STATUS_SUCCESS:
                Toast.makeText(context, "CineZoom berhasil diperbarui!", Toast.LENGTH_LONG).show();
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                Toast.makeText(context, "Update dibatalkan.", Toast.LENGTH_SHORT).show();
                break;
            default:
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                Toast.makeText(context, "Gagal pasang update"
                        + (msg != null && !msg.isEmpty() ? ": " + msg : ""), Toast.LENGTH_LONG).show();
                break;
        }
    }
}
