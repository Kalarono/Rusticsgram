package io.rustics.gram;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import android.webkit.WebView;
import java.util.Collections;
import java.util.Set;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

// Never expose a Java object to page scripts. The injected proxy speaks the
// Telegram WebView protocol, but the only native entry point is an origin-bound
// string port. Validation here also applies to direct writes to that port.
final class MiniBridge {
    private static final String PORT="RusticsMiniPort";
    private static final String SCRIPT="""
        (function() {
          if (window !== window.top || !window.RusticsMiniPort) return;
          const port = window.RusticsMiniPort;
          port.onmessage = function(event) {
            const message = JSON.parse(event.data);
            if (window.Telegram && window.Telegram.WebView) {
              window.Telegram.WebView.receiveEvent(message.type, message.data);
            }
          };
          window.TelegramWebviewProxy = { postEvent: function(type, raw) {
            if (typeof type !== 'string' || !/^web_app_[a-z_]{1,60}$/.test(type)) return;
            if (raw && (typeof raw !== 'string' || raw.length > 32768)) return;
            let fields, value = '';
            try { fields = raw ? JSON.parse(raw) || {} : {}; } catch (_) { return; }
            if (type === 'web_app_data_send') {
              if (typeof fields.data !== 'string') return;
              value = fields.data;
            } else if (type === 'web_app_setup_back_button') {
              value = fields.is_visible === true ? '1' : '0';
            } else if (type === 'web_app_setup_main_button' && fields.is_visible === true) {
              if (typeof fields.text !== 'string') return;
              value = (fields.is_active === false ? '0' : '1') + fields.text;
            }
            port.postMessage(type + '\\n' + value);
          }};
        })();
        """;

    static final class Command {
        final String name,value;
        Command(String name,String value){this.name=name;this.value=value;}
    }
    interface Receiver { void receive(Command command); }

    static boolean trusted(String site,boolean main,String origin,String current){
        return main && site!=null && site.equals(BotMini.domain(origin)) && site.equals(BotMini.domain(current));
    }

    // Keep untrusted nested JSON out of Android's recursive JSON decoder.
    // The first newline separates the command from its exact, untrimmed value.
    static Command parse(String raw){
        if(raw==null || raw.length()>4200)return null;
        int split=raw.indexOf('\n');
        if(split<1 || split>68)return null;
        String name=raw.substring(0,split),value=raw.substring(split+1);
        switch(name){
            case "web_app_ready":case "web_app_close":case "web_app_request_theme":
            case "web_app_request_viewport":case "web_app_expand":
            case "web_app_request_safe_area":case "web_app_request_content_safe_area":
                if(!value.isEmpty())return null;
                break;
            case "web_app_setup_back_button":
                if(!value.equals("0") && !value.equals("1"))return null;
                break;
            case "web_app_setup_main_button":
                if(value.isEmpty())break;
                if((value.charAt(0)!='0' && value.charAt(0)!='1') || value.length()>129
                        || value.substring(1).trim().isEmpty())return null;
                for(int i=1;i<value.length();){
                    int c=value.codePointAt(i);i+=Character.charCount(c);
                    if(Character.isISOControl(c) || Character.getType(c)==Character.FORMAT
                            || Character.getType(c)==Character.SURROGATE || c==0x2028 || c==0x2029)return null;
                }
                break;
            case "web_app_data_send":
                if(!BotMini.validData(value))return null;
                break;
            default:return null;
        }
        return new Command(name,value);
    }

    private final String site;
    private final WebView view;
    private final Receiver receiver;
    private ScriptHandler script;
    private JavaScriptReplyProxy reply;
    private boolean bound;

    MiniBridge(String site,WebView view,Receiver receiver){
        this.site=site;this.view=view;this.receiver=receiver;
    }
    void install(){
        Set<String> origins=Collections.singleton("https://"+site);
        WebViewCompat.addWebMessageListener(view,PORT,origins,(source,message,origin,main,proxy)->{
            if(!bound || source!=view || origin==null || !trusted(site,main,origin.toString(),view.getUrl())
                    || message.getType()!=WebMessageCompat.TYPE_STRING)return;
            Command command=parse(message.getData());
            if(command!=null)reply=proxy;
            receiver.receive(command);
        });
        bound=true;
        script=WebViewCompat.addDocumentStartJavaScript(view,SCRIPT,origins);
    }
    void send(String type,JSONObject data){
        if(!bound || reply==null || !site.equals(BotMini.domain(view.getUrl())))return;
        try{reply.postMessage(obj("type",type,"data",data).toString());}
        catch(RuntimeException ignored){reset();}
    }
    void reset(){reply=null;}
    void close(){
        reset();
        if(!bound)return;
        bound=false;
        try{if(script!=null)script.remove();}catch(RuntimeException ignored){}
        try{WebViewCompat.removeWebMessageListener(view,PORT);}catch(RuntimeException ignored){}
    }
}
