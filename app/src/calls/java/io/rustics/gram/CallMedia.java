package io.rustics.gram;

import android.content.Context;
import org.json.JSONObject;

/** One voice transport. Signalling and all application state stay in Calls. */
interface CallMedia {
    interface Events {
        void signaling(byte[] data);
        void connected();
        void failed();
    }

    void prepare(Context app) throws Exception;
    JSONObject protocol() throws Exception;
    void open(long user,Events events) throws Exception;
    void start(JSONObject state,boolean outgoing) throws Exception;
    void audio(boolean enabled) throws Exception;
    void signal(byte[] data) throws Exception;
    void stop();
}
