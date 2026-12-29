package io.rustics.gram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.util.concurrent.LinkedBlockingQueue;

/** One ordered TDLib receive loop per process. Shared by the activity and delivery service. */
final class Native {
    static native String step(String command, int timeoutMs);
    private static native void wake();
    interface Listener {
        void onEvent(JSONObject event);
        default boolean audioBusy(){return false;}
        default boolean retryUpload(JSONObject event, File file) { return false; }
    }
    private static Native instance;
    static boolean receiveAlert(android.content.Intent intent,Runnable done) {
        Native client=instance;
        if(client==null || client.listener!=null || !client.readyForPush(client.slot)
                || !client.alertsEnabled() || client.profile==null || client.profile.optLong("id")<=0)return false;
        JSONObject command=client.alerts.command(intent,client.slot);
        if(command==null)return false;
        client.alerts.watch(command,done,client.main);
        client.submit(command);
        client.idleLater(15000);
        return true;
    }
    static Native get(Context context) {
        if (instance == null) instance = new Native(context.getApplicationContext());
        return instance;
    }
    static JSONObject obj(Object... pairs) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
            return o;
        } catch (JSONException ex) { throw new IllegalArgumentException(ex); }
    }

    final SharedPreferences prefs;
    private final Context app;
    private final Alerts alerts;
    final SecondaryProfile secondary;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedBlockingQueue<JSONObject> queue = new LinkedBlockingQueue<>();
    private volatile boolean loaded;
    private Listener listener;
    // TDLib and the microphone service outlive individual Activity windows.
    private Calls callSession;
    private JSONObject auth, screen, connection, profile;
    private String deferredLoginError;
    // Keep the result while the Activity is stopped. Never retain the message text here.
    private JSONObject deferredSent, deferredSticker, deferredSelection;
    private int epoch;
    private int slot;
    private boolean started, switching, retriedClose;

    private Native(Context context) {
        app = context;
        alerts = new Alerts(app);
        prefs = AppSettings.preferences(app);
        slot = AppSettings.selectedSlot(app);
        secondary=new SecondaryProfile(app,this::submit);
        Thread thread = new Thread(this::run, "rustics-td");
        thread.start();
    }

    int slot() { return slot; }
    int epoch() { return epoch; }
    boolean currentConnection(int requestedSlot,int requestedEpoch) {
        return started && !switching && slot==requestedSlot && epoch==requestedEpoch;
    }
    void playerChanged(){if(listener!=null)listener.onEvent(obj("event","player"));}
    Calls calls(){
        if(callSession==null)callSession=new Calls(app,new Calls.Sink(){
            public void send(JSONObject request){submit(obj("cmd","call","request",request));}
            public void group(JSONObject request){submit(request);}
            public void error(String text){notice(text);}
        });
        return callSession;
    }

    boolean audioBusy(){
        return VideoPicture.active() || Calls.ringing() || (listener!=null && listener.audioBusy())
                || (callSession!=null && callSession.active());
    }
    boolean alertsEnabled(){return prefs.getBoolean("alerts",false);}
    boolean readyForPush(int account){
        return started && !switching && slot==account && auth!=null && "Ready".equals(auth.optString("stage"));
    }
    void ensureRunning(){if(!started && !switching)start();}
    void notice(String message){
        if(listener!=null)listener.onEvent(obj("event","notice","text",message));
    }
    private final Runnable idle=this::suspendNetwork;
    private void suspendNetwork(){
        if(listener!=null || switching || !started || !Push.active(app) || Delivery.direct(app))return;
        if(VideoPicture.active() || (callSession!=null && callSession.active()) || Calls.ringing()){
            main.postDelayed(idle,15000);
            return;
        }
        submit(obj("cmd","idle"));
    }
    private void idleLater(long delay){
        main.removeCallbacks(idle);
        if(listener==null && Push.active(app) && !Delivery.direct(app))
            main.postDelayed(idle,delay);
    }
    void pushWake(){
        ensureRunning();
        submit(obj("cmd","wake"));
        idleLater(15000);
    }
    void delivery(String provider){
        main.removeCallbacks(idle);
        if(provider==null || provider.isEmpty())Delivery.stop(app);
        if(provider!=null && !provider.isEmpty() && provider.equals(prefs.getString("push.app","")) && Push.active(app)){
            notice(Texts.get(R.string.ui_delivery_already_configured));
            return;
        }
        if(Push.EMBEDDED.equals(provider) && Push.legacy(app) && Push.active(app) && !Delivery.direct(app)){
            // Keep delivery alive while moving from the old provider to a new endpoint.
            prefs.edit().putBoolean("direct",true).apply();
            if(!Delivery.start(app)){
                Delivery.stop(app);
                notice(Texts.get(R.string.ui_legacy_delivery_is_active_couldnt_start_the));
                return;
            }
        }
        Push.disconnect(app);
        enableAlerts(provider!=null);
        if(provider==null){Calls.clearIncoming(app);return;}
        if(provider.isEmpty()){
            prefs.edit().putBoolean("direct",true).apply();
            if(!Delivery.start(app)){
                Delivery.stop(app);
                if(listener!=null)listener.onEvent(obj("event","error","text",Texts.get(R.string.ui_couldnt_enable_the_notification_service)));
            }
        }else Push.connect(app,provider);
    }
    void enableAlerts(boolean enabled){
        prefs.edit().putBoolean("alerts",enabled).apply();
        if(!enabled || DeviceLock.enabled(app))alerts.clear();
        submit(obj("cmd","alerts","enabled",enabled,"actions",AlertCommand.mode(app,slot)==AlertCommand.ACTIONS));
        secondary.refresh();
    }
    void attach(Listener target) {
        main.removeCallbacks(idle);
        alerts.clear();
        listener = target;
        if (!started) {
            start();
            Push.refresh(app);
        } else {
            Push.restoreRetry(app);
            if (auth != null) target.onEvent(auth);
            if (deferredLoginError != null && listener==target) {
                String message=deferredLoginError;
                deferredLoginError=null;
                target.onEvent(obj("event","error","text",message));
            }
            if (profile != null) target.onEvent(profile);
            if (connection != null) target.onEvent(connection);
            if (screen != null) target.onEvent(screen);
            if (deferredSent != null) {
                target.onEvent(deferredSent);
                deferredSent = null;
            }
            if (deferredSticker != null) {
                target.onEvent(deferredSticker);
                deferredSticker = null;
            }
            if (deferredSelection != null) {
                target.onEvent(deferredSelection);
                deferredSelection = null;
            }
            submit(obj("cmd","resourcePolicy","lightweight",ResourcePolicy.lightweight(),
                    "storiesOff",ResourcePolicy.storiesOff(app)));
            submit(obj("cmd","foreground","active",true));
        }
        secondary.foreground(true);
    }

    void detach(Listener target) {
        if (listener != target) return;
        listener = null;
        if (started) submit(obj("cmd","foreground","active",false));
        secondary.foreground(false);
        idleLater(7000);
    }

    private void start() {
        started = true;
        epoch++;
        deferredLoginError=null;
        deferredSent = deferredSticker = deferredSelection = null;
        prefs.edit().putInt("slot",slot).apply();
        submit(obj("cmd","begin","slot",slot,"epoch",epoch,"background",listener==null));
    }

    void change(int selected, boolean logout) {
        if (switching) return;
        secondary.forget();
        if(callSession!=null)callSession.resetAccount();
        VideoPicture.stopAll();
        MusicService.stopAll();
        if(logout){
            VoicePlaybackPositions.clear(app,slot);
            prefs.edit().remove("notificationMode."+slot).apply();
        }
        if(logout)Push.disconnect(app);
        else Push.pauseForProfile(app);
        Portrait.reset();
        EmojiThumb.reset();
        StickerThumb.reset();
        Calls.clearIncoming(app);
        if(logout)delivery(null);
        alerts.clear();
        slot = selected;
        retriedClose = false;
        deferredLoginError=null;
        deferredSent = deferredSticker = deferredSelection = null;
        screen = auth = connection = profile = null;
        if (started) {
            switching = true;
            submit(obj("cmd", logout ? "logout" : "close"));
        } else start();
    }

    void submit(JSONObject o) {
        queue.add(o);
        if (loaded) wake();
    }

    private void deliver(JSONObject e, int generation) {
        if (generation != epoch) return;
        String type = e.optString("event");
        if(type.equals("groupCall")){
            if(!switching && callSession!=null){
                callSession.groupEvent(e);
                if(!callSession.active() && listener==null)idleLater(15000);
            }
            return;
        }
        if(type.equals("secondaryState") || type.equals("secondaryAlert")){
            if(!switching)secondary.accept(e);
            return;
        }
        if("picture".equals(type) && "stop".equals(e.optString("state")))VideoPicture.revoke(e.optLong("token"));
        if("call".equals(type) && e.optJSONObject("value")!=null &&
                "updateCall".equals(e.optJSONObject("value").optString("@type")))VideoPicture.stopAll();
        if(type.equals("musicFile") || type.equals("musicStopped") || type.equals("musicRemoved")
                || type.equals("musicCaption")){
            if(!switching)MusicService.event(e,epoch);
            return;
        }
        if(type.equals("stickerThumb")){ if(!switching)StickerThumb.deliver(e); return; }
        if(type.equals("emojiThumb")){
            if(!switching)EmojiThumb.deliver(e);
            return;
        }
        if(type.equals("avatar")){
            if(!switching)Portrait.deliver(e);
            return;
        }
        if(type.equals("push")){
            if(e.optString("token").isEmpty()){
                if(!switching)Push.webPushRetired(app,e.optString("revision",""),
                        e.optBoolean("ok"),e.optLong("retryAfter",0));
                return;
            }
            if(!switching && !prefs.getBoolean("push.unavailable",false) && !Push.token(app).isEmpty() && Push.token(app).equals(e.optString("token"))
                    && !prefs.getBoolean("push.server.blocked",false)
                    && prefs.getString("push.revision","").equals(e.optString("revision",""))){
                if(e.optBoolean("ok")){
                    boolean changed=!Push.active(app);
                    Push.finishRegistration(app).putBoolean("push.registered",true).remove("push.server.retry").apply();
                    if(Delivery.direct(app))Delivery.stop(app);
                    if(changed)Push.status(app,Push.web(app)?Push.Status.PLAY_CONNECTED:Push.Status.UNIFIED_CONNECTED);
                    idleLater(15000);
                }else {
                    boolean retryable=e.optBoolean("retryable",false);
                    Push.registrationRejected(app,retryable,e.optLong("retryAfter",0));
                    Push.status(app,retryable?Push.Status.TELEGRAM_RETRY:
                            Push.Status.CHOOSE_PROVIDER);
                }
            }
            return;
        }
        if(type.equals("quickResult")){
            alerts.finish(e);
            return;
        }
        if(type.equals("alert")){
            if(started && !switching && listener==null && alertsEnabled())alerts.update(e);
            return;
        }
        Calls calls = callSession;
        if(type.equals("failure") || type.equals("auth"))deferredLoginError=null;
        if (type.equals("failure") || (type.equals("auth") && !"Ready".equals(e.optString("stage")))) {
            secondary.session(slot,epoch,false);
            VideoPicture.stopAll();
            MusicService.stopAll();
            deferredSent = deferredSticker = deferredSelection = null;
            Portrait.reset();
            EmojiThumb.reset();
            StickerThumb.reset();
            if (calls != null) calls.resetAccount();
            alerts.clear();
        }
        if (type.equals("auth") && e.optString("stage").equals("Closed")) {
            switching = started = false;
            screen = auth = connection = profile = null;
            if (listener != null || Delivery.direct(app)) start();
            return;
        }
        if (type.equals("failure")) {
            switching = started = false;
            screen = auth = connection = profile = null;
        }
        if (switching) {
            // Delayed failures from other requests are not a Closed event. Keep
            // the old account quarantined until TDLib finishes shutting down.
            if (type.equals("error") && !retriedClose) {
                retriedClose = true;
                submit(obj("cmd","close"));
            }
            return;
        }
        if(type.equals("error") && e.has("authRevision")){
            long revision=e.optLong("authRevision");
            if(auth==null || revision<=0 || auth.optLong("revision")!=revision
                    || !auth.optString("stage").startsWith("Wait"))return;
            if(listener==null){
                // Keep only the localized explanation, never the request or the user's input.
                deferredLoginError=e.optString("text");
                return;
            }
        }
        if (type.equals("auth")) {
            auth = e;
            if("Ready".equals(e.optString("stage"))){
                secondary.session(slot,epoch,true);
                Push.resumeForProfile(app);
                idleLater(15000);
            }
            if("WaitPhoneNumber".equals(e.optString("stage")) || "LoggingOut".equals(e.optString("stage"))){
                secondary.forget();
                prefs.edit().remove("notificationMode."+slot).apply();
                VoicePlaybackPositions.clear(app,slot);
                Push.signedOut(app);
                AutoDownload.clear(app,slot);
                Delivery.stop(app);
                Calls.clearIncoming(app);
            }
            if (!"Ready".equals(e.optString("stage"))) screen = profile = null;
        }
        if (type.equals("me")) {
            if(calls!=null && profile!=null && profile.optLong("id")!=e.optLong("id"))calls.resetAccount();
            profile=e;
        }
        if (type.equals("connection")) {
            connection=e;
            if("preview".equals(BuildConfig.BUILD_TYPE) && Push.active(app)){
                String state=e.optString("state");
                if("connectionStateWaitingForNetwork".equals(state) && listener==null)
                    android.util.Log.i("RusticsDelivery","TDLib waiting for network in background");
                if("connectionStateReady".equals(state) && listener!=null)
                    android.util.Log.i("RusticsDelivery","TDLib online in foreground");
            }
        }
        if (type.equals("chats") || type.equals("history") || type.equals("forum")) screen = e;
        if (listener != null) listener.onEvent(e);
        else if(type.equals("musicQueue")){
            MusicService.stopAll();
            submit(obj("cmd","musicStop","session",e.optLong("session")));
        }
        // Only the newest submission can still own the visible composer.
        // Replies from previously open rooms may complete in reverse order.
        else if (type.equals("sent") && (deferredSent==null ||
                e.optLong("token")>deferredSent.optLong("token"))) deferredSent=e;
        else if (type.equals("stickerSent") && (deferredSticker==null ||
                e.optLong("replyToken")>deferredSticker.optLong("replyToken"))) deferredSticker=e;
        else if (type.equals("selectionResult") && e.optBoolean("receipt") && e.isNull("text"))
            deferredSelection=e;
        else if (type.equals("call")) {
            JSONObject update=e.optJSONObject("value");
            if(calls!=null && (calls.active() || update.optString("@extra").startsWith("rustics-call-")))calls.update(update);
            else if(alertsEnabled())Calls.backgroundUpdate(app,update);
            if(audioBusy())MusicService.pauseForOtherAudio();
            idleLater(15000);
        }
    }

    private void returnUpload(JSONObject e, int generation, int account) {
        File file=new File(e.optString("path"));
        if(!UploadFile.reclaim(app,file,account)){
            main.post(()->deliver(obj("event","error","text",Texts.get(R.string.ui_couldnt_restore_attachment)),generation));
            return;
        }
        main.post(()->{
            if(generation==epoch && !switching && listener!=null && listener.retryUpload(e,file))return;
            Media.DECODER.execute(()->UploadFile.discardDraft(app,file));
        });
    }

    static JSONObject rejectedSubmission(JSONObject local,JSONObject failure){
        return obj("event","sent","ok",false,"needsDraftSave",!failure.optBoolean("draftSaved"),
                "chat",local.optLong("chat"),"token",local.optLong("token"));
    }

    private void run() {
        boolean active = false, coldStart = true;
        int generation = 0, account = 0;
        Vault vault = null;
        RoomStore rooms = null;
        for (;;) {
            try {
                JSONObject input = active ? queue.poll() : queue.take();
                if (input != null && "begin".equals(input.optString("cmd"))) {
                    generation = input.getInt("epoch");
                    if (!loaded) {
                        System.loadLibrary("tdjson");
                        System.loadLibrary("rustics");
                        loaded = true;
                    }
                    account=input.getInt("slot");
                    boolean background=input.optBoolean("background");
                    vault = new Vault(app, prefs);
                    rooms = new RoomStore(app,vault,account,generation);
                    input = vault.account(account);
                    input.put("slot",account);
                    input.put("background",background);
                    input.put("lightweight",ResourcePolicy.lightweight());
                    input.put("storiesOff",ResourcePolicy.storiesOff(app));
                    input.put("alerts",alertsEnabled());
                    input.put("actions",AlertCommand.mode(app,account)==AlertCommand.ACTIONS);
                    input.put("pending",UploadFile.recover(app,account,coldStart));
                    coldStart=false;
                    active = true;
                }
                if(input!=null && "secondaryStart".equals(input.optString("cmd"))){
                    int slot=input.optInt("slot");
                    long token=input.optLong("token");
                    if(!active || input.optInt("primary")!=account || input.optInt("epoch",-1)!=generation
                            || !secondary.requested(token))continue;
                    try{
                        input=vault.secondary(account,slot,token);
                    }catch(Exception unavailable){
                        // Failure to open the extra account must not interrupt the primary.
                        int current=generation;
                        main.post(()->deliver(obj("event","secondaryState","slot",slot,
                                "token",token,"stage","error"),current));
                        continue;
                    }
                    if(!secondary.requested(token))continue;
                }
                if(input!=null && "album".equals(input.optString("cmd"))){
                    JSONArray items=input.optJSONArray("items");
                    int origin=input.optInt("epoch",-1);
                    if(!active || origin!=generation || !UploadFile.markAlbum(app,items,account)){
                        UploadFile.discardAlbum(app,items);
                        main.post(()->deliver(obj("event","error","text",Texts.get(R.string.ui_couldnt_prepare_the_album_for_sending)),origin));
                        continue;
                    }
                }else if(input!=null && input.opt("file") instanceof String){
                    File file=new File(input.optString("file"));
                    if("shareDocument".equals(input.optString("cmd"))
                            && (input.optInt("epoch",-1)!=generation || input.optInt("slot")!=account)){
                        UploadFile.discardDraft(app,file);
                        continue;
                    }
                    if(!active || !UploadFile.mark(app,file,account)){
                        UploadFile.discardDraft(app,file);
                        int current=generation;
                        main.post(()->deliver(obj("event","error","text",Texts.get(R.string.ui_couldnt_prepare_file_for_sending)),current));
                        continue;
                    }
                }
                if (!active) continue;
                if(input!=null && "roomData".equals(input.optString("cmd"))){
                    JSONObject reply=rooms.command(input);
                    final int current=generation;
                    if(reply!=null)main.post(()->deliver(reply,current));
                    continue;
                }
                if(input!=null && "text".equals(input.optString("cmd")) && input.has("local")){
                    // The durable copy must precede the JNI call. Never submit the local envelope to TDLib.
                    JSONObject local=(JSONObject)input.remove("local");
                    JSONObject failed=rooms.command(local);
                    if(failed!=null){
                        final int current=generation;
                        JSONObject rejected=rejectedSubmission(local,failed);
                        main.post(()->{deliver(rejected,current);deliver(failed,current);});
                        continue;
                    }
                }
                if(input!=null && "qrLogin".equals(input.optString("cmd"))){
                    try{input.put("other",vault.otherUsers(account));}
                    catch(Exception unavailable){
                        final int current=generation;
                        final long revision=input.optLong("revision");
                        main.post(()->deliver(obj("event","error","text",
                                Texts.get(R.string.ui_to_log_in_with_a_qr_code),"authRevision",revision),current));
                        continue;
                    }
                }
                String response = step(input == null ? null : input.toString(), input == null ? 30000 : 0);
                if (response == null) continue;
                JSONArray events = new JSONArray(response);
                final int current = generation;
                for (int i = 0; i < events.length(); i++) {
                    JSONObject e = events.getJSONObject(i);
                    if("secondaryState".equals(e.optString("event")) || "secondaryAlert".equals(e.optString("event"))){
                        main.post(()->deliver(e,current));
                        continue;
                    }
                    JSONObject roomUpdate=rooms.event(e);
                    if("me".equals(e.optString("event")) || "auth".equals(e.optString("event"))){
                        try{vault.rememberIdentity(account,e);}
                        catch(Exception unavailable){prefs.edit().remove("qr.user."+account).apply();}
                    }
                    if ("auth".equals(e.optString("event")) && "Closed".equals(e.optString("stage"))) active = false;
                    if ("cleanup".equals(e.optString("event"))) UploadFile.cleanup(app,new File(e.optString("path")));
                    else if ("retryUpload".equals(e.optString("event"))) returnUpload(e,current,account);
                    else if(!"roomDelivery".equals(e.optString("event")))main.post(() -> deliver(e,current));
                    if(roomUpdate!=null)main.post(()->deliver(roomUpdate,current));
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception | LinkageError failure) {
                active = false;
                final int failed = generation;
                String error = failure instanceof LinkageError ? Texts.get(R.string.ui_couldnt_load_libraries_for_this_processor)
                        : Texts.get(R.string.ui_couldnt_open_storage_or_start_the_client);
                main.post(() -> deliver(obj("event","failure","text",error),failed));
            }
        }
    }
}
