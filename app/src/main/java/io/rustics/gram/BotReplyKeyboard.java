package io.rustics.gram;

import android.text.TextUtils;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import org.json.JSONArray;
import org.json.JSONObject;

final class BotReplyKeyboard extends ScrollView {
    interface Press {
        void button(long message,long revision,int row,int column);
    }

    private final Ui ui;
    private final LinearLayout keys;
    private final Press press;
    private long message, revision;
    private boolean persistent;
    private String placeholder="";
    private JSONArray rows;

    JSONObject button(int row,int column){
        JSONArray line=rows==null?null:rows.optJSONArray(row);
        return line==null?null:line.optJSONObject(column);
    }

    String shareKind(int row,int column){
        JSONObject key=button(row,column);
        if(key==null || !key.optBoolean("enabled"))return "";
        String kind=key.optString("kind");
        return kind.equals("contact") || kind.equals("location")?kind:"";
    }

    BotReplyKeyboard(Ui ui,Press press){
        super(ui.ctx);
        this.ui=ui;
        this.press=press;
        setBackgroundColor(ui.tint);
        setFillViewport(false);
        keys=ui.col();
        ui.pad(keys,7,5);
        addView(keys,Ui.FILL,Ui.WRAP);
        setVisibility(GONE);
    }

    long message(){return message;}
    long revision(){return revision;}
    boolean persistent(){return persistent;}
    String placeholder(){return placeholder;}

    void bind(JSONObject snapshot){
        JSONArray rows=snapshot==null?null:snapshot.optJSONArray("rows");
        long id=rows==null || rows.length()==0?0:snapshot.optLong("message");
        long version=id==0?0:snapshot.optLong("revision");
        if(id==message && version==revision)return;
        message=id;
        revision=version;
        this.rows=rows;
        persistent=id!=0 && snapshot.optBoolean("isPersistent");
        placeholder=id==0?"":snapshot.optString("placeholder");
        keys.removeAllViews();
        scrollTo(0,0);
        if(id==0)return;
        int width=ui.ctx.getResources().getDisplayMetrics().widthPixels-ui.dp(14);
        int limit=Math.max(1,width/ui.dp(52));
        for(int i=0;i<rows.length();i++){
            JSONArray line=rows.optJSONArray(i);
            if(line==null)continue;
            LinearLayout strip=null;
            for(int j=0;j<line.length();j++){
                JSONObject entry=line.optJSONObject(j);
                if(entry==null)continue;
                if(strip==null || strip.getChildCount()==limit){
                    strip=ui.row();
                    keys.addView(strip,Ui.FILL,Ui.WRAP);
                }
                int row=i,column=j;
                String label=entry.optString("text");
                Button button=ui.button(label,false,()->press.button(id,version,row,column));
                button.setTextColor(entry.optBoolean("enabled")?ui.ink:ui.muted);
                button.setEnabled(entry.optBoolean("enabled"));
                button.setTextSize(EmojiRuns.count(label,null)>0?21:15);
                button.setMaxLines(2);
                button.setEllipsize(TextUtils.TruncateAt.END);
                ui.pad(button,4,4);
                ui.touch(button,ui.panel,10);
                LinearLayout.LayoutParams cell=new LinearLayout.LayoutParams(0,Ui.WRAP,1);
                cell.setMargins(ui.dp(2),ui.dp(2),ui.dp(2),ui.dp(2));
                strip.addView(button,cell);
            }
        }
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int limit=Math.min(ui.dp(190),ui.ctx.getResources().getDisplayMetrics().heightPixels/3);
        if(MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED)
            limit=Math.min(limit,MeasureSpec.getSize(heightSpec));
        super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
    }
}
