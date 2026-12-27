package io.rustics.gram;

import android.app.AlertDialog;
import android.os.SystemClock;
import org.json.JSONObject;

final class BotShare {
    private static final long PRESS_TIMEOUT_MS=30000;
    private final MainActivity host;
    private final Conversation room;
    private Press pressed,active;
    private AlertDialog dialog;
    private long lastToken,tokenAccount;
    private int tokenEpoch,tokenSlot;

    private static final class Press {
        final int slot,epoch,row,column;
        final long account,generation,message,revision,bot,time;
        final String kind;
        long token;
        Press(MainActivity host,Conversation room,long message,long revision,int row,int column,String kind){
            slot=host.client.slot();epoch=host.client.epoch();account=host.currentUser;
            generation=room.attachmentGeneration();bot=room.shareBotId();
            this.message=message;this.revision=revision;this.row=row;this.column=column;this.kind=kind;
            time=SystemClock.elapsedRealtime();
        }
        boolean matches(JSONObject e,Conversation room){
            return e.optLong("chat")==room.id && e.optLong("generation")==generation
                && e.optLong("message")==message && e.optLong("revision")==revision
                && e.optInt("row",-1)==row && e.optInt("column",-1)==column
                && e.optString("kind").equals(kind) && e.optLong("bot")==bot;
        }
    }

    BotShare(MainActivity host,Conversation room){this.host=host;this.room=room;}

    private boolean valid(Press p){
        return p!=null && room.shareContext(p.slot,p.epoch,p.account,p.generation,p.message,
            p.revision,p.row,p.column,p.kind,p.bot);
    }

    void pressed(long message,long revision,int row,int column,String kind){
        close();
        if(kind.isEmpty())return;
        Press p=new Press(host,room,message,revision,row,column,kind);
        if(valid(p))pressed=p;
    }

    void receive(JSONObject e){
        long token=e.optLong("token");
        if(token<=0)return;
        int slot=host.client.slot(),epoch=host.client.epoch();
        long account=host.currentUser;
        if(tokenSlot!=slot || tokenEpoch!=epoch || tokenAccount!=account){
            tokenSlot=slot;tokenEpoch=epoch;tokenAccount=account;lastToken=0;
        }
        if(token<=lastToken)return;
        lastToken=token;
        Press p=pressed;
        pressed=null;
        if(!valid(p) || SystemClock.elapsedRealtime()-p.time>PRESS_TIMEOUT_MS || !p.matches(e,room)){
            host.cmd("botShareCancel","token",token);
            return;
        }
        p.token=token;
        String destination="«"+safe(room.destination())+"» (ID "+p.bot+")";
        if(p.kind.equals("contact")){
            // Rust supplies the reviewed, sanitised contact. Show exactly what it will send.
            String name=(e.optString("firstName")+" "+e.optString("lastName")).trim();
            String phone=MessageCards.phone(e.optString("phone"));
            if(name.isEmpty() || phone==null){host.cmd("botShareCancel","token",token);return;}
            active=p;
            dialog=room.showDialog(Dialogs.alert(host)
                .setTitle(Texts.get(R.string.bot_share_contact_title))
                .setMessage(Texts.get(R.string.bot_share_destination)+" "+destination+"\n\n"
                    +Texts.get(R.string.bot_share_contact_data)+"\n"+name+"\n"+phone)
                .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(Texts.get(R.string.ui_send),(d,w)->confirm(p,null,0)));
            dialog.setOnDismissListener(d->cancel(p));
        }else{
            active=p;
            dialog=MessageCards.botLocation(host,room,destination,new MessageCards.BotLocation(){
                public boolean valid(){return active==p && BotShare.this.valid(p);}
                public void confirm(double[] point,int accuracy){BotShare.this.confirm(p,point,accuracy);}
                public void cancel(){BotShare.this.cancel(p);}
            });
            if(dialog==null)cancel(p);
        }
    }

    private static String safe(String value){
        StringBuilder out=new StringBuilder();
        for(int i=0;i<value.length();){
            int c=value.codePointAt(i);
            i+=Character.charCount(c);
            if(!Character.isISOControl(c) && Character.getType(c)!=Character.FORMAT)out.appendCodePoint(c);
        }
        return out.toString().trim();
    }

    private void confirm(Press p,double[] point,int accuracy){
        if(active!=p)return;
        if(!valid(p) || (p.kind.equals("location") && point==null)){cancel(p);return;}
        active=null;dialog=null;
        if(point==null)host.cmd("botShareConfirm","token",p.token,"generation",p.generation,
            "chat",room.id,"message",p.message,"revision",p.revision,"kind",p.kind);
        else host.cmd("botShareConfirm","token",p.token,"generation",p.generation,
            "chat",room.id,"message",p.message,"revision",p.revision,"kind",p.kind,
            "latitude",point[0],"longitude",point[1],"accuracy",accuracy);
    }

    private void cancel(Press p){
        if(active!=p)return;
        active=null;dialog=null;
        host.cmd("botShareCancel","token",p.token);
    }

    void validate(){
        if(pressed!=null && !valid(pressed))pressed=null;
        if(active!=null && !valid(active))close();
    }

    void close(){
        pressed=null;
        AlertDialog old=dialog;
        if(active!=null)cancel(active);
        if(old!=null && old.isShowing())old.dismiss();
    }
}
