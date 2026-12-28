package io.rustics.gram;

import android.app.Activity;
import android.content.Context;
import org.json.JSONObject;

public final class Calls {
    public interface Sink {
        void send(JSONObject request);
        default void group(JSONObject request){}
        void error(String text);
    }
    public Calls(Context context, Sink sink) {}
    public static void backgroundUpdate(Context app, JSONObject update) {}
    public static void clearIncoming(Context app) {}
    public void resumeIncoming() {}
    static boolean ringing(){return false;}
    public static boolean available() { return false; }
    public boolean prepare() { return false; }
    public boolean active() { return false; }
    public void attach(Activity activity) {}
    public void detach(Activity activity) {}
    public void foreground(Activity activity,boolean visible) {}
    public void resetAccount() {}
    public void dial(long userId) {}
    public void dial(long userId,boolean video) {}
    public void update(JSONObject update) {}
    public void openGroup(long owner,long chat,long generation,String title) {}
    public void groupEvent(JSONObject event) {}
    public boolean groupResult(Activity host,int code,int result,android.content.Intent data){return false;}
    public void permission(Activity host,int code,boolean granted,boolean interrupted) {}
    public void stop() {}
}
