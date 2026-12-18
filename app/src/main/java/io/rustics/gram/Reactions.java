package io.rustics.gram;

import android.app.AlertDialog;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

final class Reactions {
    interface Choice { void choose(JSONObject type, boolean remove); }
    static String label(JSONObject type) {
        if(type==null)return "";
        switch(type.optString("@type")) {
            case "reactionTypeEmoji": return type.optString("emoji");
            case "reactionTypeCustomEmoji": return "✨";
            case "reactionTypePaid": return "⭐";
            default: return "";
        }
    }
    private static boolean same(JSONObject a, JSONObject b) {
        if(a==null || b==null || !a.optString("@type").equals(b.optString("@type")))return false;
        return a.optString("emoji").equals(b.optString("emoji")) && a.optString("custom_emoji_id").equals(b.optString("custom_emoji_id"));
    }
    static String summary(JSONArray reactions) {
        StringBuilder text=new StringBuilder();
        if(reactions!=null)for(int i=0;i<reactions.length();i++) {
            JSONObject r=reactions.optJSONObject(i); if(r==null)continue;
            String emoji=label(r.optJSONObject("type")); if(emoji.isEmpty())continue;
            if(text.length()>0)text.append("  ");
            text.append(emoji).append(' ').append(r.optInt("total_count"));
            if(r.optBoolean("is_chosen"))text.append(" ✓");
        }
        return text.toString();
    }
    static void show(MainActivity host, JSONObject available, JSONArray current, Choice choice) {
        ArrayList<JSONObject> types=new ArrayList<>();
        ArrayList<Boolean> selected=new ArrayList<>();
        if(current!=null)for(int i=0;i<current.length();i++) {
            JSONObject r=current.optJSONObject(i); if(r==null || !r.optBoolean("is_chosen"))continue;
            JSONObject t=r.optJSONObject("type");
            if(t!=null && !t.optString("@type").equals("reactionTypePaid")) {types.add(t);selected.add(true);}
        }
        for(String key:new String[]{"top_reactions","recent_reactions","popular_reactions"}) {
            JSONArray list=available.optJSONArray(key); if(list==null)continue;
            for(int i=0;i<list.length();i++) {
                JSONObject r=list.optJSONObject(i), t=r==null?null:r.optJSONObject("type");
                if(t==null || r.optBoolean("needs_premium") || label(t).isEmpty() || t.optString("@type").equals("reactionTypePaid"))continue;
                boolean found=false; for(JSONObject old:types)if(same(old,t)){found=true;break;}
                if(!found){types.add(t);selected.add(false);}
            }
        }
        if(types.isEmpty()){host.notice("Нет доступных реакций");return;}
        String[] labels=new String[types.size()];
        for(int i=0;i<labels.length;i++)labels[i]=label(types.get(i))+(selected.get(i)?"  ✓":"");
        new AlertDialog.Builder(host).setTitle("Реакция").setItems(labels,(d,i)->choice.choose(types.get(i),selected.get(i))).setNegativeButton("Отмена",null).show();
    }
}
