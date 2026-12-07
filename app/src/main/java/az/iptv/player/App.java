package az.iptv.player;

import android.app.Application;
import android.os.Build;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;

/** Tətbiq çökəndə xətanın mətnini fayla yazır; növbəti açılışda MainActivity onu göstərir. */
public class App extends Application {
    static final String CRASH_FILE = "last_crash.txt";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String info = "Versiya: " + BuildConfig.VERSION_NAME
                        + " | Android " + Build.VERSION.RELEASE + " | " + Build.MANUFACTURER + " " + Build.MODEL
                        + " | Thread: " + t.getName() + "\n\n" + sw;
                try (FileWriter w = new FileWriter(new File(getFilesDir(), CRASH_FILE))) { w.write(info); }
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }
}
