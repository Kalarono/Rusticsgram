package io.rustics.gram;

import android.app.Application;

public final class RusticsApp extends Application {
    @Override public void onCreate(){
        super.onCreate();
        CrashReport.install(this);
        Texts.configure(this);
    }
}
