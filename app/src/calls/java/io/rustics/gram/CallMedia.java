package io.rustics.gram;

import android.content.Context;
import org.json.JSONObject;

/** One peer transport. Signalling and all application state stay in Calls. */
interface CallMedia {
    enum Lens { OFF, FRONT, BACK }

    interface Events {
        void signaling(byte[] data);
        void connected();
        void failed();
        void frame(byte[] i420,int width,int height,int rotation);
        void captured(byte[] i420,int width,int height,int rotation,long capturedAt);
        void remoteCamera(boolean enabled);
    }

    void prepare(Context app) throws Exception;
    JSONObject protocol() throws Exception;
    void open(long user,Events events) throws Exception;
    void start(JSONObject state,boolean outgoing,boolean receiveVideo) throws Exception;
    void audio(boolean enabled) throws Exception;
    void video(boolean receive,Lens lens) throws Exception;
    void signal(byte[] data) throws Exception;
    void stop();
}
