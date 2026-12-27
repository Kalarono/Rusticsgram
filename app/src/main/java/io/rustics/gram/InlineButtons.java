package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

final class InlineButtons extends LinearLayout {
    interface Press {
        void button(long message,int row,int column,JSONObject value);
        default boolean switchInline(boolean choose){return false;}
        default boolean miniApp(){return false;}
    }

    private final Ui ui;
    private final Press press;
    private int width;
    private String previous="";
    private long message;
    private JSONArray current;

    InlineButtons(Ui ui,Press press,int width){
        super(ui.ctx);
        this.ui=ui;
        this.press=press;
        this.width=width;
        setOrientation(VERTICAL);
    }

    void bind(long id,JSONArray keyboard){
        message=id;
        current=keyboard;
        if(keyboard==null || keyboard.length()==0){
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        String signature=keyboard.toString()+press.switchInline(false)+press.switchInline(true)+press.miniApp();
        if(previous.equals(signature))return;
        previous=signature;
        removeAllViews();
        float fontScale=getResources().getConfiguration().fontScale;
        int maxColumns=Math.max(1,width/ui.dp(Math.round(52*Math.max(1f,fontScale))));
        for(int i=0;i<keyboard.length();i++){
            JSONArray line=keyboard.optJSONArray(i);
            if(line==null)continue;
            LinearLayout strip=null;
            for(int j=0;j<line.length();j++){
                JSONObject entry=line.optJSONObject(j);
                if(entry==null)continue;
                if(strip==null || strip.getChildCount()==maxColumns){
                    strip=ui.row();
                    addView(strip,Ui.FILL,Ui.WRAP);
                }
                int row=i,column=j;
                Button button=ui.button(entry.optString("text"),false,
                        ()->press.button(message,row,column,entry));
                button.setTextSize(13);
                button.setMaxLines(2);
                button.setEllipsize(TextUtils.TruncateAt.END);
                button.setFocusable(false);
                boolean enabled=supported(entry) || (switchInline(entry) && press.switchInline(entry.optBoolean("choose")))
                    || (press.miniApp() && BotMini.inline(entry));
                button.setEnabled(enabled);
                if(!enabled)button.setTextColor(ui.muted);
                ui.pad(button,4,4);
                ui.touch(button,ui.tint,10);
                LayoutParams cell=new LayoutParams(0,Ui.WRAP,1);
                cell.setMargins(ui.dp(2),ui.dp(4),ui.dp(2),0);
                strip.addView(button,cell);
            }
        }
    }

    void resize(int width){
        if(this.width==width)return;
        this.width=width;
        previous="";
        if(current!=null)bind(message,current);
    }

    private static boolean supported(JSONObject entry){
        if(!(entry.opt("value") instanceof String))return false;
        String value=entry.optString("value");
        switch(entry.optString("type")){
            case "inlineKeyboardButtonTypeUrl":return RichText.safeUrl(value);
            case "inlineKeyboardButtonTypeLoginUrl":return BotLogin.button(entry);
            case "inlineKeyboardButtonTypeCallback":return true;
            case "inlineKeyboardButtonTypeCopyText":return !value.isEmpty();
            default:return false;
        }
    }

    static boolean switchInline(JSONObject entry){
        return "inlineKeyboardButtonTypeSwitchInline".equals(entry.optString("type"))
            && entry.opt("value") instanceof String
            && (!entry.optBoolean("choose") || entry.optJSONObject("types")!=null);
    }

    static boolean currentSwitch(Ui.Rows rows,JSONObject source){
        if(source==null)return false;
        JSONObject item=rows.getItem(rows.index(source.optLong("id")));
        if(item==null || item.optBoolean("pending") || item.optBoolean("timed") || item.optBoolean("ephemeral"))return false;
        JSONArray keyboard=item.optJSONArray("inlineKeyboard");
        JSONArray line=keyboard==null?null:keyboard.optJSONArray(source.optInt("row",-1));
        JSONObject current=line==null?null:line.optJSONObject(source.optInt("column",-1));
        JSONObject original=source.optJSONObject("button");
        if(current==null || original==null || !switchInline(current))return false;
        JSONObject a=current.optJSONObject("types"), b=original.optJSONObject("types");
        return current.optString("type").equals(original.optString("type"))
            && current.optString("text").equals(original.optString("text"))
            && current.optString("value").equals(original.optString("value"))
            && current.optBoolean("choose")==original.optBoolean("choose")
            && (a==null?b==null:b!=null && a.toString().equals(b.toString()));
    }

    private static boolean currentLink(Ui.Rows rows,JSONObject event){
        JSONObject source=event.optJSONObject("source");
        if(source==null)return false;
        JSONObject item=rows.getItem(rows.index(source.optLong("id")));
        if(item==null || item.optBoolean("timed") || item.optBoolean("ephemeral") || item.optBoolean("pending"))
            return false;
        JSONArray keyboard=item.optJSONArray("inlineKeyboard");
        JSONArray line=keyboard==null?null:keyboard.optJSONArray(source.optInt("row",-1));
        JSONObject current=line==null?null:line.optJSONObject(source.optInt("column",-1));
        JSONObject original=source.optJSONObject("button");
        if(current==null || original==null || !supported(current)
                || !current.optString("type").equals(original.optString("type"))
                || !current.optString("text").equals(original.optString("text"))
                || !current.optString("value").equals(original.optString("value")))return false;
        String type=current.optString("type");
        return "inlineKeyboardButtonTypeCallback".equals(type)
                || ("inlineKeyboardButtonTypeUrl".equals(type) && current.optString("value").equals(event.optString("url")));
    }

    static void answer(MainActivity host,View owner,Ui.Rows rows,JSONObject event){
        if(!owner.isShown() || !owner.isAttachedToWindow())return;
        if(event.has("copy")){
            host.getSystemService(ClipboardManager.class).setPrimaryClip(
                    ClipData.newPlainText("Rusticsgram",event.optString("copy")));
            if(android.os.Build.VERSION.SDK_INT<33)host.notice(Texts.get(R.string.ui_copied));
            return;
        }
        String text=event.optString("text"), url=event.optString("url");
        if(RichText.safeUrl(url)){
            if(!currentLink(rows,event))return;
            Dialogs.alert(host).setTitle(Texts.get(R.string.ui_open_link))
                    .setMessage(text.isEmpty()?url:text+"\n\n"+url)
                    .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                    .setPositiveButton(Texts.get(R.string.ui_open),(dialog,which)->{
                        if(owner.isShown() && owner.isAttachedToWindow() && currentLink(rows,event))
                            RichText.openWebUrl(host,url);
                    }).show();
        }else if(!text.isEmpty() && event.optBoolean("alert")){
            Dialogs.alert(host).setTitle(Texts.get(R.string.ui_bot_response)).setMessage(text)
                    .setPositiveButton(android.R.string.ok,null).show();
        }else if(!text.isEmpty()){
            Toast.makeText(host,text,Toast.LENGTH_SHORT).show();
        }else if(!url.isEmpty()){
            host.notice(Texts.get(R.string.ui_link_not_supported));
        }
    }
}
