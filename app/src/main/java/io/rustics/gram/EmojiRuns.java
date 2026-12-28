package io.rustics.gram;

import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

/** Counts short runs of emoji graphemes for the larger chat presentation. */
final class EmojiRuns {
    private static final int EMOJI_VARIANT=0xFE0F, TEXT_VARIANT=0xFE0E, JOINER=0x200D;

    static int count(String text,JSONArray entities){
        if(text.isEmpty() || text.length()>128)return 0;
        int customCount=entities==null?0:entities.length();
        if(customCount>3)return 0;
        for(int i=0;i<customCount;i++){
            JSONObject span=entities.optJSONObject(i);
            JSONObject type=span==null?null:span.optJSONObject("type");
            if(type==null || !type.optString("@type").equals("textEntityTypeCustomEmoji")
                    || type.optString("custom_emoji_id").isEmpty()
                    || type.optString("custom_emoji_id").equals("0"))return 0;
        }

        int count=0, usedCustom=0;
        for(int offset=0;offset<text.length();){
            int cp=text.codePointAt(offset);
            if(Character.isWhitespace(cp) || Character.isSpaceChar(cp)){
                offset+=Character.charCount(cp);
                continue;
            }
            if(++count>3)return 0;
            int customEnd=offset;
            for(int i=0;i<customCount;i++){
                JSONObject entity=entities.optJSONObject(i);
                if(entity.optInt("offset",-1)!=offset)continue;
                int length=entity.optInt("length");
                if(length<=0 || length>text.length()-offset || customEnd!=offset)return 0;
                customEnd=offset+length;
                if(customEnd<text.length() && Character.isLowSurrogate(text.charAt(customEnd)))return 0;
            }
            if(customEnd>offset){
                usedCustom++;
                offset=customEnd;
                continue;
            }
            int end=unicodeEnd(text,offset);
            if(end==offset)return 0;
            offset=end;
        }
        return usedCustom==customCount?count:0;
    }

    private static int unicodeEnd(String text,int start){
        int end=componentEnd(text,start);
        if(end==start)return start;
        while(codeAt(text,end)==JOINER){
            int next=componentEnd(text,end+1);
            if(next==end+1)return start;
            end=next;
        }
        return end;
    }

    private static int componentEnd(String text,int start){
        int cp=codeAt(text,start);
        if(cp<0)return start;
        int next=start+Character.charCount(cp);
        int modifier=codeAt(text,next);
        if(cp=='#' || cp=='*' || (cp>='0' && cp<='9')){
            if(modifier==EMOJI_VARIANT)next++;
            return codeAt(text,next)==0x20E3?next+1:start;
        }
        if(regional(cp))return regional(modifier)?next+2:start;
        if(modifier==TEXT_VARIANT || !isEmoji(cp,modifier==EMOJI_VARIANT))return start;
        if(modifier==EMOJI_VARIANT)next++;
        if(codeAt(text,next)>=0x1F3FB && codeAt(text,next)<=0x1F3FF)next+=2;
        if(cp==0x1F3F4 && codeAt(text,next)>=0xE0020 && codeAt(text,next)<=0xE007E){
            while(codeAt(text,next)>=0xE0020 && codeAt(text,next)<=0xE007E)next+=2;
            if(codeAt(text,next)!=0xE007F)return start;
            next+=2;
        }
        return next;
    }

    private static int codeAt(String text,int offset){
        return offset<text.length()?text.codePointAt(offset):-1;
    }

    private static boolean regional(int cp){return cp>=0x1F1E6 && cp<=0x1F1FF;}

    private static boolean isEmoji(int cp,boolean explicit){
        if(cp<0xA9 || (cp>=0x1F3FB && cp<=0x1F3FF))return false;
        if(Build.VERSION.SDK_INT>=24)return IcuEmoji.hasProperty(cp,explicit);
        // Android 6 lacks access to ICU emoji properties. Cover the common
        // pictographs and text-default symbols marked for emoji display.
        return (cp>=0x1F300 && cp<=0x1FAD6) || (explicit &&
                ((cp>=0x2194 && cp<=0x2B55) || cp==0xA9 || cp==0xAE || cp==0x203C || cp==0x2049));
    }

    @androidx.annotation.RequiresApi(24)
    private static final class IcuEmoji {
        static boolean hasProperty(int cp,boolean explicit){
            return android.icu.lang.UCharacter.hasBinaryProperty(cp,explicit
                    ?android.icu.lang.UProperty.EMOJI:android.icu.lang.UProperty.EMOJI_PRESENTATION);
        }
    }
}
