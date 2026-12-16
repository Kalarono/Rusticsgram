package io.rustics.gram;

import android.app.Activity;
import android.content.Context;
import org.json.JSONObject;

public final class Calls {
    public interface Sink {
        void send(JSONObject request);
        void error(String text);
    }
    public Calls(Activity activity, Sink sink) {}
    public static void backgroundUpdate(Context app, JSONObject update) {}
    public static void clearIncoming(Context app) {}
    public void resumeIncoming() {}
    static boolean ringing(){return false;}
    public static boolean available() { return false; }
    public boolean prepare() { return false; }
    public boolean active() { return false; }
    public void background(boolean paused) {}
    public void dial(long userId) {}
    public void update(JSONObject update) {}
    public void permission(boolean granted) {}
    public void stop() {}
}
