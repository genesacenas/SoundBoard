package com.bainamigo.soundboard;

import android.app.Application;
import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

/** Application entry: installs the fleet crash witness. Any uncaught
 *  exception is written to filesDir/crash.txt and read back (then
 *  cleared) on the next launch, so a failure on the phone testifies
 *  instead of vanishing. */
public class App extends Application {

    private static final String CRASH_FILE = "crash.txt";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter sw = new StringWriter();
                error.printStackTrace(new PrintWriter(sw));
                FileOutputStream out = openFileOutput(CRASH_FILE, MODE_PRIVATE);
                out.write(sw.toString().getBytes("UTF-8"));
                out.close();
            } catch (Exception ignored) {
                // Nothing may stand between the witness and the exit.
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    /** Returns the stored crash text and clears it, or null if none. */
    public static String getAndClearCrash(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), CRASH_FILE);
            if (!f.exists()) return null;
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int n = in.read(buf);
            in.close();
            f.delete();
            return n > 0 ? new String(buf, 0, n, "UTF-8") : null;
        } catch (Exception e) {
            return null;
        }
    }
}
