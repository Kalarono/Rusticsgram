package io.rustics.gram;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

interface GroupMedia {
    enum Link { CONNECTING, CONNECTED, CLOSED }
    interface Events {
        void state(boolean presentation, Link link);
        void frame(byte[] i420, int width, int height, int rotation, boolean screen, long ssrc);
        void clock();
        void segment(long segmentId, int partId, long timestamp, int scale, int channel, String quality);
        void participants();
    }

    String create(Context app, long chat, Events events) throws Exception;
    void connect(String payload, boolean presentation) throws Exception;
    boolean rtc() throws Exception;
    void sources(boolean microphone, CallMedia.Lens camera, int shareWidth, int shareHeight) throws Exception;
    String presentation() throws Exception;
    void endPresentation() throws Exception;
    void share(byte[] i420, int width, int height, long timestampMs) throws Exception;
    void watch(long participant, JSONObject info) throws Exception;
    void participants(JSONArray list) throws Exception;
    void clock(long timestamp) throws Exception;
    void segment(long segmentId, int partId, String status, byte[] data) throws Exception;
    void stop();
}
