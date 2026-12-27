package io.rustics.gram;

import android.content.SharedPreferences;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** The complete allowlist for a portable settings document. */
final class SettingsFile {
    static final int MAX_BYTES=8192;
    private static final String FORMAT="rusticsgram.settings";
    private static final String[] KEYS={"ui.language","theme","ui.scale","chat.textSize",
            "chat.pattern","accessibility.highContrast","accessibility.reduceMotion","chat.openUnread","markdown"};
    private static final Object[] DEFAULTS={"ru","system",100,1,true,false,false,true,true};
    private final Map<String,Object> values;
    private final int[] limits;

    private SettingsFile(Map<String,Object> values,int[] limits) {
        this.values=Collections.unmodifiableMap(values);
        this.limits=limits==null?null:limits.clone();
    }

    static SettingsFile snapshot(SharedPreferences prefs,int[] limits) throws IOException {
        Map<String,?> stored=prefs.getAll();
        Map<String,Object> values=new LinkedHashMap<>();
        for(int i=0;i<KEYS.length;i++) {
            Object value=stored.containsKey(KEYS[i])?stored.get(KEYS[i]):DEFAULTS[i];
            validate(KEYS[i],value);
            values.put(KEYS[i],value);
        }
        checkLimits(limits);
        return new SettingsFile(values,limits);
    }

    byte[] encode() throws IOException {
        StringWriter out=new StringWriter();
        try(JsonWriter writer=new JsonWriter(out)) {
            writer.beginObject().name("format").value(FORMAT).name("version").value(1);
            writer.name("interface").beginObject();
            for(String key:KEYS) {
                Object value=values.get(key);
                writer.name(key);
                if(value instanceof String) writer.value((String)value);
                else if(value instanceof Integer) writer.value((Integer)value);
                else writer.value((Boolean)value);
            }
            writer.endObject();
            if(limits!=null) writer.name("downloadLimits").beginObject()
                    .name("wifi").value(limits[0]).name("mobile").value(limits[1]).endObject();
            writer.endObject();
        }
        byte[] bytes=out.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_BYTES) throw invalid();
        return bytes;
    }

    static SettingsFile read(InputStream input) throws IOException {
        if(input==null) throw invalid();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        byte[] buffer=new byte[1024];
        int n;
        while((n=input.read(buffer))!=-1) {
            if(n==0) throw invalid();
            if(bytes.size()+n>MAX_BYTES) throw invalid();
            bytes.write(buffer,0,n);
        }
        java.nio.charset.CharsetDecoder decoder=StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try(JsonReader reader=new JsonReader(new InputStreamReader(
                new java.io.ByteArrayInputStream(bytes.toByteArray()),decoder))) {
            reader.setLenient(false);
            expect(reader,JsonToken.BEGIN_OBJECT);
            reader.beginObject();
            Map<String,Object> root=new LinkedHashMap<>();
            while(reader.hasNext()) {
                String name=reader.nextName();
                if(root.containsKey(name)) throw invalid();
                switch(name) {
                    case "format": root.put(name,string(reader)); break;
                    case "version": root.put(name,integer(reader)); break;
                    case "interface": root.put(name,readInterface(reader)); break;
                    case "downloadLimits": root.put(name,readLimits(reader)); break;
                    default: throw invalid();
                }
            }
            reader.endObject();
            expect(reader,JsonToken.END_DOCUMENT);
            if(!FORMAT.equals(root.get("format")) || !Integer.valueOf(1).equals(root.get("version"))
                    || !root.containsKey("interface")) throw invalid();
            @SuppressWarnings("unchecked") Map<String,Object> values=(Map<String,Object>)root.get("interface");
            int[] limits=(int[])root.get("downloadLimits");
            checkLimits(limits);
            return new SettingsFile(values,limits);
        } catch(RuntimeException malformed) {
            throw new IOException("Invalid settings document",malformed);
        }
    }

    private static Map<String,Object> readInterface(JsonReader reader) throws IOException {
        expect(reader,JsonToken.BEGIN_OBJECT);
        reader.beginObject();
        Map<String,Object> values=new LinkedHashMap<>();
        while(reader.hasNext()) {
            String key=reader.nextName();
            if(values.containsKey(key)) throw invalid();
            int index=index(key);
            Object value;
            if(index<0) throw invalid();
            if(DEFAULTS[index] instanceof String) value=string(reader);
            else if(DEFAULTS[index] instanceof Integer) value=integer(reader);
            else {
                expect(reader,JsonToken.BOOLEAN);
                value=reader.nextBoolean();
            }
            validate(key,value);
            values.put(key,value);
        }
        reader.endObject();
        if(values.size()!=KEYS.length) throw invalid();
        return values;
    }

    private static int[] readLimits(JsonReader reader) throws IOException {
        expect(reader,JsonToken.BEGIN_OBJECT);
        reader.beginObject();
        Map<String,Integer> values=new LinkedHashMap<>();
        while(reader.hasNext()) {
            String key=reader.nextName();
            if((!key.equals("wifi") && !key.equals("mobile")) || values.containsKey(key)) throw invalid();
            values.put(key,integer(reader));
        }
        reader.endObject();
        if(values.size()!=2) throw invalid();
        return new int[]{values.get("wifi"),values.get("mobile")};
    }

    private static String string(JsonReader reader) throws IOException {
        expect(reader,JsonToken.STRING);
        return reader.nextString();
    }

    private static int integer(JsonReader reader) throws IOException {
        expect(reader,JsonToken.NUMBER);
        String text=reader.nextString();
        if(!text.matches("0|[1-9][0-9]{0,9}")) throw invalid();
        try { return Integer.parseInt(text); }
        catch(NumberFormatException e) { throw invalid(); }
    }

    private static void expect(JsonReader reader,JsonToken token) throws IOException {
        if(reader.peek()!=token) throw invalid();
    }

    private static int index(String key) {
        for(int i=0;i<KEYS.length;i++) if(KEYS[i].equals(key)) return i;
        return -1;
    }

    private static void validate(String key,Object value) throws IOException {
        int i=index(key);
        if(i<0 || value==null || value.getClass()!=DEFAULTS[i].getClass()) throw invalid();
        switch(key) {
            case "ui.language": if(!value.equals("ru") && !value.equals("en")) throw invalid(); break;
            case "theme": if(!value.equals("system") && !value.equals("light") && !value.equals("dark")) throw invalid(); break;
            case "ui.scale": {
                int scale=(Integer)value;
                if(scale!=90 && scale!=100 && scale!=110 && scale!=120) throw invalid();
                break;
            }
            case "chat.textSize": {
                int size=(Integer)value;
                if(size<0 || size>2) throw invalid();
                break;
            }
            default: break;
        }
    }

    private static void checkLimits(int[] limits) throws IOException {
        if(limits!=null && (limits.length!=2 || !AutoDownload.portableSize(limits[0])
                || !AutoDownload.portableSize(limits[1]))) throw invalid();
    }

    private static IOException invalid() { return new IOException("Invalid settings document"); }

    int[] limits() { return limits==null?null:limits.clone(); }

    void writeInterface(SharedPreferences.Editor editor) {
        for(String key:KEYS) {
            Object value=values.get(key);
            if(value instanceof String) editor.putString(key,(String)value);
            else if(value instanceof Integer) editor.putInt(key,(Integer)value);
            else editor.putBoolean(key,(Boolean)value);
        }
    }

    /** Restore only the allowlisted keys, including their prior absence. */
    static void restoreInterface(SharedPreferences.Editor editor,Map<String,?> previous) {
        for(String key:KEYS) {
            Object value=previous.get(key);
            if(value==null) editor.remove(key);
            else if(value instanceof String) editor.putString(key,(String)value);
            else if(value instanceof Integer) editor.putInt(key,(Integer)value);
            else if(value instanceof Boolean) editor.putBoolean(key,(Boolean)value);
            else throw new IllegalStateException("Unexpected settings type");
        }
    }
}
