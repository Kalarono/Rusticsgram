package io.rustics.gram;

import android.util.Base64;
import java.util.HashMap;
import org.json.JSONObject;

/** TDLib fetches a complete segment. The media engine still needs its original segment and part IDs. */
final class GroupStream {
    private final GroupSession call;
    private final HashMap<Long,Pending> waiting=new HashMap<>();
    private long next;

    GroupStream(GroupSession call){this.call=call;}

    private final class Pending implements Runnable {
        final long ticket=++next;
        final boolean clock;
        final long id;
        final int part;
        Pending(boolean clock,long id,int part){this.clock=clock;this.id=id;this.part=part;}
        boolean start(){
            if(waiting.size()>=32){answer(null);return false;}
            waiting.put(ticket,this);
            call.main.postDelayed(this,10000);
            return true;
        }
        @Override public void run(){if(waiting.remove(ticket)==this)answer(null);}
        void answer(JSONObject e){
            call.main.removeCallbacks(this);
            try{
                if(clock){
                    call.media.clock(e==null?0:e.optLong("time"));
                    return;
                }
                String status=e==null?"notReady":e.optString("status");
                byte[] data=null;
                if("success".equals(status)){
                    String raw=e.optString("data");
                    if(!raw.isEmpty() && raw.length()<=2*1024*1024){
                        try{data=Base64.decode(raw,Base64.DEFAULT);}catch(IllegalArgumentException ignored){}
                    }
                    if(data==null || data.length==0)status="resync";
                }
                call.media.segment(id,part,status,data);
            }catch(Exception | LinkageError failed){call.fail(R.string.group_cut);}
        }
    }

    private boolean active(){
        return call.phase==GroupSession.Phase.CONNECT || call.phase==GroupSession.Phase.LIVE;
    }
    void clock(){
        if(!active())return;
        Pending request=new Pending(true,0,0);
        if(request.start())call.command("clock","request",request.ticket);
    }
    void segment(long id,int part,long timestamp,int scale,int channel,String quality){
        if(!active())return;
        Pending request=new Pending(false,id,part);
        if(request.start())call.command("segment","request",request.ticket,"time",timestamp,
                "scale",scale,"channel",channel,"quality",quality);
    }
    void receive(JSONObject e){
        Pending request=waiting.get(e.optLong("request"));
        if(request==null || request.clock!=e.optString("stage").equals("clock"))return;
        waiting.remove(request.ticket);
        request.answer(e);
    }
    void close(){waiting.clear();}
}
