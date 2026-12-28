package io.rustics.gram;

import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Message;
import android.os.SystemClock;
import android.view.View;
import android.webkit.*;
import androidx.webkit.Profile;
import androidx.webkit.WebStorageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import java.io.ByteArrayInputStream;
import java.util.Locale;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

final class MiniPage implements BotMini.Page {
    // This profile is never used by an ordinary browser or by the Android
    // default WebView. We clear the dedicated profile before and after use.
    private static final String PROFILE="rusticsgram_mini_v1";
    private final MainActivity host;
    private BotMini.Callbacks events;
    private WebView web;
    private MiniWindow window;
    private MiniBridge bridge;
    private MiniStorage storage;
    private long nextNotice;
    private final Runnable timeout=this::fail;

    MiniPage(MainActivity host){this.host=host;}
    @Override public boolean supported(){
        try{
            return WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                && WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)
                && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        }catch(RuntimeException | LinkageError unavailable){return false;}
    }

    static boolean allowed(String site,String url,boolean top){
        String domain=BotMini.domain(url);
        return domain!=null && (!top || domain.equals(site));
    }

    @SuppressWarnings({"deprecation","SetJavaScriptEnabled"})
    static void harden(android.webkit.WebView view){
        android.webkit.WebSettings settings=view.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        settings.setGeolocationEnabled(false);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setSaveFormData(false);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        view.setSaveEnabled(false);
        view.setSaveFromParentEnabled(false);
        if(android.os.Build.VERSION.SDK_INT>=26)
            view.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if(android.os.Build.VERSION.SDK_INT>=30)
            view.setImportantForContentCapture(android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
    }

    private boolean current(){return events!=null && events.current();}
    private void fail(){
        if(events!=null)events.failed();
    }
    private void notice(int message){
        long now=SystemClock.elapsedRealtime();
        if(current() && now>=nextNotice){
            nextNotice=now+3000;
            host.notice(Texts.get(message));
        }
    }

    @Override public void open(String site,String url,BotMini.Callbacks events){
        if(this.events!=null || !events.current() || !allowed(site,url,true) || !supported()){
            events.failed();return;
        }
        this.events=events;
        try{
            web=new WebView(host);
            WebViewCompat.setProfile(web,PROFILE);
            Profile profile=WebViewCompat.getProfile(web);
            if(!PROFILE.equals(profile.getName())){fail();return;}
            profile.getCookieManager().setAcceptThirdPartyCookies(web,false);
            harden(web);
            web.setBackgroundColor(host.ui.panel);
            web.setWebViewClient(new Client(site));
            web.setWebChromeClient(new Chrome());
            web.setDownloadListener((address,agent,disposition,mime,length)->notice(R.string.mini_unsupported));
            web.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                if(r-l!=or-ol || b-t!=ob-ot)viewport();
            });
            window=new MiniWindow(host,site,new MiniWindow.Actions(){
                public void close(){if(current())events.close();}
                public void send(String name){MiniPage.this.send(name);}
            });
            window.show(web);
            bridge=new MiniBridge(site,web,this::event);
            bridge.install();
            storage=new MiniStorage(done->WebStorageCompat.deleteBrowsingData(profile.getWebStorage(),done));
            host.main.postDelayed(timeout,30000);
            if(!storage.begin(()->{
                if(!current()){close();return;}
                try{web.loadUrl(url);}catch(RuntimeException | LinkageError error){fail();}
            }))fail();
        }catch(RuntimeException | LinkageError unavailable){fail();}
    }

    private static String hex(int color){return String.format(Locale.ROOT,"#%06x",color & 0xFFFFFF);}
    private JSONObject theme(){
        Ui ui=host.ui;
        return obj("bg_color",hex(ui.surface),"text_color",hex(ui.ink),"hint_color",hex(ui.muted),
            "link_color",hex(ui.accent),"button_color","#007766","button_text_color","#ffffff",
            "secondary_bg_color",hex(ui.panel),"header_bg_color",hex(ui.panel),
            "destructive_text_color",hex(ui.warning));
    }
    private void viewport(){
        if(!current() || bridge==null || web.getHeight()==0)return;
        float density=host.getResources().getDisplayMetrics().density;
        bridge.send("viewport_changed",obj("height",web.getHeight()/density,"width",web.getWidth()/density,
            "is_state_stable",true,"is_expanded",true));
    }

    private void ready(){
        if(current()){
            host.main.removeCallbacks(timeout);
            window.ready();
        }
    }
    private void event(MiniBridge.Command command){
        if(!current())return;
        if(command==null){notice(R.string.mini_unsupported);return;}
        switch(command.name){
            case "web_app_ready":ready();break;
            case "web_app_close":events.close();break;
            case "web_app_data_send":events.data(command.value);break;
            case "web_app_setup_back_button":window.back(command.value.equals("1"));break;
            case "web_app_setup_main_button":window.main(command.value);break;
            case "web_app_request_theme":bridge.send("theme_changed",obj("theme_params",theme()));break;
            case "web_app_request_viewport":case "web_app_expand":viewport();break;
            case "web_app_request_safe_area":case "web_app_request_content_safe_area":
                // Native controls and system bars are already outside the web surface.
                String type=command.name.equals("web_app_request_safe_area")?"safe_area_changed":"content_safe_area_changed";
                bridge.send(type,obj("top",0,"right",0,"bottom",0,"left",0));
                break;
        }
    }
    private void send(String name){
        if(current() && bridge!=null)bridge.send(name,new JSONObject());
    }

    @Override public void close(){
        events=null;
        host.main.removeCallbacks(timeout);
        if(bridge!=null){bridge.close();bridge=null;}
        if(window!=null){window.dismiss();window=null;}
        WebView view=web;web=null;
        if(view!=null){
            try{
                view.stopLoading();
                view.setDownloadListener(null);
                view.setWebChromeClient(null);
                view.setWebViewClient(null);
            }catch(RuntimeException | LinkageError ignored){}
            try{view.destroy();}catch(RuntimeException | LinkageError ignored){}
        }
        if(storage!=null){storage.end();storage=null;}
    }

    static WebResourceResponse intercept(String site,String url,boolean top,String method){
        // A form POST can skip shouldOverrideUrlLoading. Reject the initial
        // main-frame request before any redirect can forward its body.
        if((!top || "GET".equals(method)) && allowed(site,url,top))return null;
        return new WebResourceResponse("text/plain","utf-8",403,"Blocked",null,new ByteArrayInputStream(new byte[0]));
    }

    private final class Client extends WebViewClient {
        private final String site;
        Client(String site){this.site=site;}
        private boolean block(String url,boolean top){
            if(!current())return true;
            if(allowed(site,url,top))return false;
            if(top)notice(R.string.mini_blocked);
            return true;
        }
        @Override public boolean shouldOverrideUrlLoading(WebView v,String url){
            return block(url,true);
        }
        @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest request){
            if(request.isForMainFrame() && !"GET".equals(request.getMethod())){
                notice(R.string.mini_blocked);return true;
            }
            return block(request.getUrl().toString(),request.isForMainFrame());
        }

        // WebView runs this callback on a worker thread. Use only immutable data.
        @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
            return intercept(site,request.getUrl().toString(),request.isForMainFrame(),request.getMethod());
        }

        @Override public void onPageStarted(WebView v,String url,Bitmap icon){
            if(!current())return;
            if(!allowed(site,url,true)){fail();return;}
            bridge.reset();
            window.reset();
            host.main.removeCallbacks(timeout);
            host.main.postDelayed(timeout,30000);
        }
        @Override public void onPageFinished(WebView v,String url){
            if(!current())return;
            if(!allowed(site,url,true) || !allowed(site,v.getUrl(),true)){fail();return;}
            ready();
        }
        @Override public void onReceivedError(WebView v,WebResourceRequest request,WebResourceError error){
            if(request.isForMainFrame())fail();
        }
        @Override public void onReceivedHttpError(WebView v,WebResourceRequest request,WebResourceResponse error){
            if(request.isForMainFrame())fail();
        }
        @Override public void onReceivedSslError(WebView v,SslErrorHandler handler,SslError error){
            handler.cancel();
            fail();
        }
        @Override public void onReceivedHttpAuthRequest(WebView v,HttpAuthHandler handler,String host,String realm){
            handler.cancel();
        }
        @Override public void onReceivedClientCertRequest(WebView v,ClientCertRequest request){request.cancel();}
        @Override public void onFormResubmission(WebView v,Message dontResend,Message resend){dontResend.sendToTarget();}
        @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail detail){
            fail();return true;
        }
        @androidx.annotation.RequiresApi(27)
        @Override public void onSafeBrowsingHit(WebView v,WebResourceRequest request,int threat,SafeBrowsingResponse callback){
            callback.backToSafety(false);
            if(request.isForMainFrame())fail();
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override public void onPermissionRequest(PermissionRequest request){
            request.deny();
            notice(R.string.mini_unsupported);
        }
        @Override public void onGeolocationPermissionsShowPrompt(String origin,GeolocationPermissions.Callback callback){
            callback.invoke(origin,false,false);
        }
        @Override public boolean onCreateWindow(WebView v,boolean dialog,boolean gesture,Message result){
            notice(R.string.mini_blocked);return false;
        }
        @Override public boolean onShowFileChooser(WebView v,ValueCallback<Uri[]> callback,FileChooserParams params){
            callback.onReceiveValue(null);
            notice(R.string.mini_unsupported);return true;
        }
        @Override public void onShowCustomView(View view,CustomViewCallback callback){callback.onCustomViewHidden();}
        @Override public boolean onJsAlert(WebView v,String url,String message,JsResult result){result.cancel();return true;}
        @Override public boolean onJsConfirm(WebView v,String url,String message,JsResult result){result.cancel();return true;}
        @Override public boolean onJsPrompt(WebView v,String url,String message,String value,JsPromptResult result){
            result.cancel();return true;
        }
        @Override public boolean onJsBeforeUnload(WebView v,String url,String message,JsResult result){
            result.confirm();return true;
        }
        @Override public boolean onConsoleMessage(ConsoleMessage message){return true;}
    }
}
