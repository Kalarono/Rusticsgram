package io.rustics.gram;

import org.json.JSONArray;
import org.json.JSONObject;

final class ChatPins {
    private ChatPins() {}

    static JSONObject position(JSONObject chat,long folder) {
        if(chat==null || (folder!=0 && folder!=-1))return null;
        JSONArray positions=chat.optJSONArray("positions");
        if(positions==null)return null;
        String type=folder==0?"chatListMain":"chatListArchive";
        for(int i=0;i<positions.length();i++){
            JSONObject position=positions.optJSONObject(i);
            if(position==null || position.optLong("order")<=0)continue;
            JSONObject list=position.optJSONObject("list");
            if(list!=null && type.equals(list.optString("@type")))return position;
        }
        return null;
    }

    static Boolean state(JSONObject chat,long folder) {
        JSONObject position=position(chat,folder);
        if(position==null || !(position.opt("is_pinned") instanceof Boolean))return null;
        return position.optBoolean("is_pinned");
    }

    static boolean canApply(JSONObject list,JSONObject chat,long folder,boolean wasPinned) {
        if(list==null || !list.has("folder") || list.optLong("folder",Long.MIN_VALUE)!=folder
                || !list.optString("query").isEmpty())return false;
        Boolean state=state(chat,folder);
        return state!=null && state==wasPinned;
    }

}
