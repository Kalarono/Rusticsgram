package io.rustics.gram;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

/** Local room data, accessed only on the ordered transport thread. */
final class RoomStore {
    private static final int MAX_BYTES=1024*1024;
    private static final int MAX_POSITIONS=128;
    private final Vault vault;
    private final SharedPreferences storage;
    private final int slot,epoch;
    private final String name;
    private long owner,request,chat,topic,visibleChat,visibleTopic,lastSubmitted;
    private final HashMap<Long,String> sending=new HashMap<>();
    private final HashSet<String> live=new HashSet<>();
    private final LinkedHashMap<String,Boolean> early=new LinkedHashMap<>();

    RoomStore(Context app,Vault vault,int slot,int epoch){
        this.slot=slot;
        this.epoch=epoch;
        this.vault=vault;
        name="rooms.v1."+slot;
        storage=app.getSharedPreferences(name,Context.MODE_PRIVATE);
    }

    JSONObject event(JSONObject e){
        switch(e.optString("event")){
            case "sent":return acknowledge(e);
            case "roomDelivery":return delivery(e);
            case "auth":
                String stage=e.optString("stage");
                if(!"Ready".equals(stage)){
                    owner=request=visibleChat=0;
                    clearAttempts();
                }
                if("LoggingOut".equals(stage) || "WaitPhoneNumber".equals(stage))
                    storage.edit().remove("sealed").commit();
                break;
            case "me":
                if(owner!=e.optLong("id")){
                    request=0;
                    clearAttempts();
                }
                owner=e.optLong("id");
                break;
            case "history":
                JSONObject row=e.optJSONObject("chat");
                visibleChat=row!=null && row.optInt("secret")==0?row.optLong("id"):0;
                visibleTopic=e.optLong("topic");
                break;
        }
        return null;
    }

    private void clearAttempts(){
        lastSubmitted=0;
        sending.clear();
        live.clear();
        early.clear();
    }

    // TDLib can finish a message before returning the temporary ID to sendMessage.
    private JSONObject delivery(JSONObject e){
        long id=e.optLong("chat"),temp=e.optLong("pendingId");
        if(owner<=0 || id==0 || temp==0)return null;
        String ticket=id+":"+temp;
        try{
            JSONObject rooms=read(),box=rooms.optJSONObject("outbox");
            JSONObject held=box==null?null:box.optJSONObject(ticket);
            if(held==null){
                if(!sending.isEmpty()){
                    if(early.size()>=64)early.remove(early.keySet().iterator().next());
                    early.put(ticket,e.optBoolean("ok"));
                }
                return null;
            }
            String key=held.optString("room");
            if(e.optBoolean("ok"))box.remove(ticket);
            else held.put("rejected",true);
            if(box.length()==0)rooms.remove("outbox");
            write(rooms);
            live.remove(ticket);
            return key.equals(chat+":"+topic)?view(rooms,rooms.optJSONObject(key)):null;
        }catch(Exception unavailable){
            live.remove(ticket);
            return request>0?obj("event","roomData","request",request,"owner",owner,
                    "chat",chat,"topic",topic,"error",true):null;
        }
    }

    private JSONObject acknowledge(JSONObject e){
        long token=e.optLong("token");
        String key=sending.get(token);
        if(key==null || !key.startsWith(e.optLong("chat")+":"))return null;
        sending.remove(token);
        boolean visible=key.equals(chat+":"+topic);
        try{
            JSONObject rooms=read(),room=rooms.optJSONObject(key);
            JSONObject held=room==null?null:room.optJSONObject("uncertain");
            if(held==null || held.optLong("token")!=token)return null;
            long temp=e.optLong("pendingId");
            String ticket=e.optLong("chat")+":"+temp;
            boolean queued=e.optBoolean("ok") && temp!=0;
            Boolean terminal=queued?early.remove(ticket):null;
            if(sending.isEmpty())early.clear();
            if(queued && terminal==null){
                // Keep each queued text independently. A process restart loses the live
                // set, so unconfirmed copies can then be checked without auto-retrying.
                JSONObject box=rooms.optJSONObject("outbox");
                if(box==null)rooms.put("outbox",box=new JSONObject());
                if(box.has(ticket))throw new IOException();
                box.put(ticket,held.put("room",key).put("pendingId",temp));
                room.remove("uncertain");
            }else if(terminal!=null?terminal:e.optBoolean("ok"))room.remove("uncertain");
            else if(!queued && !room.has("draft")){
                room.remove("uncertain");
                held.remove("token");
                room.put("draft",held);
            }else held.put("rejected",true);
            rooms.put(key,room.length()==0?null:room);
            write(rooms);
            if(queued && terminal==null)live.add(ticket);
            return visible?view(rooms,room):null;
        }catch(Exception unavailable){
            return visible?obj("event","roomData","request",request,"owner",owner,
                    "chat",chat,"topic",topic,"error",true):null;
        }
    }

    private JSONObject read()throws Exception{
        String record=storage.getString("sealed",null);
        if(record==null)return new JSONObject();
        if(record.length()>MAX_BYTES)throw new IOException();
        JSONObject state=new JSONObject(vault.unseal(name,record));
        return state.getLong("owner")==owner?state.getJSONObject("rooms"):new JSONObject();
    }

    private void write(JSONObject rooms)throws Exception{
        String record=vault.seal(name,obj("owner",owner,"rooms",rooms).toString());
        if(record.length()>MAX_BYTES)throw new IOException();
        String previous=storage.getString("sealed",null);
        // The conversation may already be gone when its last save completes.
        // Retry only the local commit, never the command or the Telegram request.
        for(int attempt=0;attempt<2;attempt++){
            if(storage.edit().putString("sealed",record).commit())return;
            // A failed commit can still publish its new value to in-process readers.
            if(!storage.edit().putString("sealed",previous).commit())break;
        }
        throw new IOException();
    }

    private boolean matches(JSONObject c){
        return owner>0 && c.optLong("owner")==owner && c.optInt("slot")==slot
                && c.optInt("epoch",-1)==epoch && c.optLong("request")>0;
    }

    private JSONObject reviewCopy(JSONObject rooms,JSONObject room){
        JSONObject held=room.optJSONObject("uncertain");
        JSONObject box=rooms.optJSONObject("outbox");
        if(held!=null || box==null)return held;
        String key=chat+":"+topic;
        for(Iterator<String> it=box.keys();it.hasNext();){
            String ticket=it.next();
            JSONObject copy=box.optJSONObject(ticket);
            if(!live.contains(ticket) && copy!=null && key.equals(copy.optString("room")))return copy;
        }
        return null;
    }

    private JSONObject view(JSONObject rooms,JSONObject room){
        if(room==null)room=new JSONObject();
        JSONObject held=reviewCopy(rooms,room);
        return obj("event","roomData","request",request,"owner",owner,"chat",chat,"topic",topic,
                "draft",room.optJSONObject("draft"),"uncertain",held,
                "message",room.optLong("message"),"offset",room.optInt("offset"),
                "waiting",held!=null && (chat+":"+topic).equals(sending.get(held.optLong("token"))));
    }

    private static void forgetPosition(JSONObject rooms,String key)throws Exception{
        JSONObject entry=rooms.optJSONObject(key);
        if(entry==null)return;
        entry.remove("message");
        entry.remove("offset");
        if(entry.length()==0)rooms.remove(key);
    }

    private void position(JSONObject rooms,String key,JSONObject room,JSONObject c)throws Exception{
        long message=c.optLong("message");
        int offset=message>0?Math.max(-32768,Math.min(0,c.optInt("offset"))):0;
        if(message<0 || (room.optLong("message")==message && room.optInt("offset")==offset))return;
        JSONArray recent=rooms.optJSONArray("recent");
        if(recent==null)recent=new JSONArray();
        for(int i=recent.length()-1;i>=0;i--)if(key.equals(recent.optString(i)))recent.remove(i);
        if(message==0)forgetPosition(rooms,key);
        else{
            recent.put(key);
            rooms.put(key,room.put("message",message).put("offset",offset));
            if(recent.length()>MAX_POSITIONS)forgetPosition(rooms,(String)recent.remove(0));
        }
        rooms.put("recent",recent);
        write(rooms);
    }

    JSONObject command(JSONObject c){
        String action=c.optString("action");
        long id=c.optLong("chat"),thread=c.optLong("topic"),serial=c.optLong("request");
        long revision=c.optLong("revision");
        JSONObject failed=obj("event","roomData","request",serial,"owner",owner,"chat",id,"topic",thread,
                "error",true,"action",action,"revision",revision);
        if(!matches(c))return "sending".equals(action)?failed:null;
        if("read".equals(action)){
            if(id==0 || visibleChat!=id || visibleTopic!=thread)return null;
            request=serial;
            chat=id;
            topic=thread;
        }else if(request!=serial || chat!=id || topic!=thread)return "sending".equals(action)?failed:null;
        try{
            JSONObject rooms=read();
            String key=chat+":"+topic;
            JSONObject room=rooms.optJSONObject(key);
            if(room==null)room=new JSONObject();
            if("read".equals(action))return view(rooms,room);
            if("position".equals(action)){
                position(rooms,key,room,c);
                return null;
            }
            if("resolve".equals(action)){
                JSONObject held=reviewCopy(rooms,room);
                long token=c.optLong("token"),temp=c.optLong("pendingId");
                if(held==null || held.optLong("token")!=token || held.optLong("pendingId")!=temp
                        || key.equals(sending.get(token))
                        || c.optBoolean("restore") && room.has("draft"))return view(rooms,room);
                if(temp==0)room.remove("uncertain");
                else{
                    JSONObject box=rooms.getJSONObject("outbox");
                    box.remove(id+":"+temp);
                    if(box.length()==0)rooms.remove("outbox");
                }
                if(c.optBoolean("restore")){
                    held.remove("token");
                    held.remove("rejected");
                    held.remove("room");
                    held.remove("pendingId");
                    room.put("draft",held);
                }
                rooms.put(key,room.length()==0?null:room);
                write(rooms);
                return view(rooms,room);
            }
            if("sending".equals(action)){
                long token=c.optLong("token");
                if(token<=0 || visibleChat!=id || visibleTopic!=thread || reviewCopy(rooms,room)!=null
                        || sending.containsKey(token))return failed;
                JSONObject copy=new JSONObject(c.getJSONObject("draft").toString()).put("token",token);
                room.remove("draft");
                room.put("uncertain",copy);
                rooms.put(key,room);
                try{
                    write(rooms);
                }catch(Exception notSubmitted){
                    // The user can leave before the UI learns there was no dispatch.
                    // Try to keep the input as a draft, never as an outgoing attempt.
                    room.remove("uncertain");
                    room.put("draft",c.getJSONObject("draft"));
                    write(rooms);
                    return failed.put("draftSaved",true);
                }
                lastSubmitted=token;
                sending.put(token,key);
            }else if("save".equals(action)){
                JSONObject draft=c.getJSONObject("draft");
                // Edits can reach this worker before the composer sees the result.
                // A reply target belongs to the send only if it passed the journal.
                if(lastSubmitted!=0 && c.optLong("afterToken")==lastSubmitted && draft.optLong("reply")!=0)
                    draft=new JSONObject(draft.toString()).put("reply",0);
                JSONObject receipt=revision>0?obj("event","roomData","action","save","request",serial,
                        "owner",owner,"chat",id,"topic",thread,"revision",revision):null;
                if(draft.optString("text").isEmpty() && draft.optLong("reply")==0){
                    if(!room.has("draft"))return receipt;
                    room.remove("draft");
                }else room.put("draft",draft);
                rooms.put(key,room.length()==0?null:room);
                write(rooms);
                return receipt;
            }
            return null;
        }catch(Exception unavailable){
            return failed;
        }
    }
}
