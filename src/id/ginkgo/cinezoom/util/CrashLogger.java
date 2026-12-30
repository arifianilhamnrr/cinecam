package id.ginkgo.cinezoom.util;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/** Writes the last uncaught exception to a file that the settings sheet can show. */
public final class CrashLogger {
    private CrashLogger() {}

    public static File logFile(Context context) {
        File dir = context.getExternalFilesDir(null);
        return dir == null ? null : new File(dir, "last_crash.txt");
    }

    public static String versionName(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    public static void install(Context context) {
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                File file = logFile(app);
                if (file != null) {
                    StringWriter trace = new StringWriter();
                    e.printStackTrace(new PrintWriter(trace));
                    try (FileOutputStream out = new FileOutputStream(file)) {
                        out.write(("v" + versionName(app) + " [" + t.getName() + "]\n" + trace)
                                .getBytes(StandardCharsets.UTF_8));
                    }
                }
            } catch (Exception ignored) {
            }
            if (previous != null) previous.uncaughtException(t, e);
        });
    }
}
