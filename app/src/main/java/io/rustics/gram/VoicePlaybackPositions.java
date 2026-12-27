package io.rustics.gram;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;

/** Private, bounded resume positions sealed with the application's Vault key. */
final class VoicePlaybackPositions {
    private static final int LIMIT=100;
    private static final Map<Integer,Integer> revisions=new HashMap<>();
    private final SharedPreferences prefs;
    private final Vault vault;
    private final int slot,revision;
    private long owner;
    private JSONObject state=new JSONObject();
    private JSONObject profiles=new JSONObject();

    VoicePlaybackPositions(Context context,int slot){
        this(context,slot,openVault(context));
    }

    VoicePlaybackPositions(Context context,int slot,Vault vault){
        this.slot=slot;
        this.vault=vault;
        prefs=context.getSharedPreferences("voice_playback",Context.MODE_PRIVATE);
        revision=revision(slot);
    }

    private static Vault openVault(Context context){
        try{return new Vault(context,context.getSharedPreferences("private",Context.MODE_PRIVATE));}
        catch(Exception unavailable){return null;}
    }

    private static synchronized int revision(int slot){
        Integer value=revisions.get(slot);
        return value==null?0:value;
    }

    static synchronized void clear(Context context,int slot){
        revisions.put(slot,revision(slot)+1);
        context.getSharedPreferences("voice_playback",Context.MODE_PRIVATE).edit().remove(name(slot)).commit();
    }

    private static String name(int slot){return "sealed."+slot;}

    private void load(long requested){
        if(owner==requested)return;
        owner=requested;
        state=new JSONObject();
        profiles=new JSONObject();
        if(owner<=0 || vault==null || revision!=revision(slot))return;
        String record=prefs.getString(name(slot),null);
        if(record==null)return;
        try{
            profiles=new JSONObject(vault.unseal(name(slot),record)).optJSONObject("profiles");
            if(profiles==null)profiles=new JSONObject();
            JSONObject stored=profiles.optJSONObject(Long.toString(owner));
            if(stored!=null)state=stored;
        }catch(Exception invalid){ /* An unreadable record is never used. */ }
    }

    private void persist(){
        if(owner<=0 || vault==null || revision!=revision(slot))return;
        try{
            profiles.put(Long.toString(owner),state);
            while(profiles.length()>4)profiles.remove(profiles.keys().next());
            JSONObject envelope=new JSONObject().put("profiles",profiles);
            prefs.edit().putString(name(slot),vault.seal(name(slot),envelope.toString())).apply();
        }catch(Exception unavailable){ /* Keep this session's positions in memory. */ }
    }

    float speed(long requested){
        load(requested);
        float speed=(float)state.optDouble("speed",1);
        return validSpeed(speed)?speed:1f;
    }

    void speed(long requested,float speed){
        if(requested<=0 || !validSpeed(speed))return;
        load(requested);
        try{state.put("speed",(double)speed);persist();}catch(Exception ignored){}
    }

    private static boolean validSpeed(float speed){
        return speed==0.5f || speed==1f || speed==1.5f || speed==2f;
    }

    private JSONArray entries(){JSONArray entries=state.optJSONArray("positions");return entries==null?new JSONArray():entries;}

    int get(long requested,long chat,long message){
        if(requested<=0)return 0;
        load(requested);
        JSONArray entries=entries();
        for(int i=0;i<entries.length();i++){
            JSONObject item=entries.optJSONObject(i);
            if(item!=null && item.optLong("chat")==chat && item.optLong("message")==message)
                return Math.max(0,item.optInt("position"));
        }
        return 0;
    }

    void save(long requested,long chat,long message,int position){
        if(requested<=0 || chat==0 || message<=0)return;
        load(requested);
        JSONArray old=entries(), updated=new JSONArray();
        for(int i=0;i<old.length();i++){
            JSONObject item=old.optJSONObject(i);
            if(item!=null && (item.optLong("chat")!=chat || item.optLong("message")!=message))
                updated.put(item);
        }
        try{
            if(position>0)updated.put(new JSONObject().put("chat",chat).put("message",message).put("position",position));
            while(updated.length()>LIMIT)updated.remove(0);
            state.put("positions",updated);
            persist();
        }catch(Exception ignored){}
    }
}
