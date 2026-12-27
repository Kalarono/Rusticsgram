package io.rustics.gram;

import java.io.IOException;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Parses the official GitHub releases response used by the Android updater. */
final class GithubReleases {
    private static final String ROOT="https://github.com/artkovalsky/Rusticsgram/releases/download/";
    private static final long APK_LIMIT=128L*1024*1024, SUMS_LIMIT=128L*1024;
    private static final String NUMBER="(0|[1-9][0-9]{0,8})";
    private static final Pattern VERSION=Pattern.compile("v"+NUMBER+"\\."+NUMBER+"\\."+NUMBER+"(?:-(alpha|beta)\\."+NUMBER+")?");
    private static final Pattern DIGEST=Pattern.compile("sha256:([0-9a-fA-F]{64})");
    private static final Pattern SUM_LINE=Pattern.compile("([0-9a-fA-F]{64}) [ *](.*)");
    private static final Pattern SAFE_NAME=Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    static final class Release {
        final String tag,version,channel,notes,apk,url,sumsUrl,digest,sumsDigest;
        final long size,sumsSize;
        private Release(String tag,String channel,String notes,String apk,String url,String sumsUrl,
                        String digest,long size,String sumsDigest,long sumsSize) {
            this.tag=tag; this.version=tag.substring(1); this.channel=channel; this.notes=notes;
            this.apk=apk; this.url=url; this.sumsUrl=sumsUrl; this.digest=digest; this.size=size;
            this.sumsDigest=sumsDigest; this.sumsSize=sumsSize;
        }
    }

    static final class Unavailable extends IOException {
        Unavailable() { super("No safe compatible release assets available"); }
    }

    private static final class Version implements Comparable<Version> {
        final int major,minor,patch,stage,serial;
        final String channel;
        Version(Matcher m) {
            major=Integer.parseInt(m.group(1)); minor=Integer.parseInt(m.group(2)); patch=Integer.parseInt(m.group(3));
            channel=m.group(4)==null?"stable":m.group(4);
            stage=channel.equals("alpha")?0:channel.equals("beta")?1:2;
            serial=m.group(5)==null?0:Integer.parseInt(m.group(5));
        }
        @Override public int compareTo(Version other) {
            int c=Integer.compare(major,other.major);
            if(c==0)c=Integer.compare(minor,other.minor);
            if(c==0)c=Integer.compare(patch,other.patch);
            if(c==0)c=Integer.compare(stage,other.stage);
            if(c==0)c=Integer.compare(serial,other.serial);
            return c;
        }
    }
    private static Version parse(String tag) {
        if(tag==null)return null;
        Matcher m=VERSION.matcher(tag);
        return m.matches()?new Version(m):null;
    }
    static boolean newer(String current,String proposed) {
        Version a=parse("v"+current), b=parse("v"+proposed);
        return a!=null && b!=null && b.compareTo(a)>0;
    }

    private static boolean accepts(String channel,String candidate) {
        return "stable".equals(candidate) || ("beta".equals(channel) && "beta".equals(candidate))
            || "alpha".equals(channel);
    }
    private static boolean flag(JSONObject o,String key,boolean expected) {
        return Boolean.valueOf(expected).equals(o.opt(key));
    }
    static Release select(String json,String installed,String channel,String flavor,String abi) throws IOException {
        Version current=parse("v"+installed);
        if(current==null || !("alpha".equals(channel)||"beta".equals(channel)||"stable".equals(channel))
            || !("lite".equals(flavor)||"calls".equals(flavor))
            || !("arm64-v8a".equals(abi)||"armeabi-v7a".equals(abi)||"x86".equals(abi)||"x86_64".equals(abi)))
            throw new IOException("Invalid update selection");
        final JSONArray list;
        try { list=new JSONArray(json); } catch(JSONException | NullPointerException e) { throw new IOException("Invalid releases JSON",e); }
        Set<String> seen=new HashSet<>(), duplicates=new HashSet<>();
        for(int i=0;i<list.length();i++) {
            JSONObject item=list.optJSONObject(i);
            if(item==null)continue;
            String tag=item.optString("tag_name","");
            if(!seen.add(tag))duplicates.add(tag);
        }
        Release best=null;
        Version bestVersion=null;
        boolean newer=false;
        for(int i=0;i<list.length();i++) {
            JSONObject item=list.optJSONObject(i);
            if(item==null || !flag(item,"draft",false))continue;
            String tag=item.optString("tag_name","");
            Version version=parse(tag);
            if(version==null || !flag(item,"prerelease",!version.channel.equals("stable"))
                || !accepts(channel,version.channel) || version.compareTo(current)<=0)continue;
            newer=true;
            if(duplicates.contains(tag))continue;
            Release release=assets(item,tag,version.channel,flavor,abi);
            if(release!=null && (bestVersion==null || version.compareTo(bestVersion)>0)) {
                best=release; bestVersion=version;
            }
        }
        if(best==null && newer)throw new Unavailable();
        return best;
    }

    private static Release assets(JSONObject item,String tag,String channel,String flavor,String abi) {
        String apk="app-"+flavor+"-"+abi+"-release.apk";
        JSONArray assets=item.optJSONArray("assets");
        if(assets==null)return null;
        JSONObject apkAsset=null, sumsAsset=null;
        for(int i=0;i<assets.length();i++) {
            JSONObject asset=assets.optJSONObject(i);
            if(asset==null)continue;
            String name=asset.optString("name","");
            if(name.equals(".") || name.equals("..") || name.indexOf('/')>=0 || name.indexOf('\\')>=0)
                return null;
            for(int j=0;j<name.length();j++)if(Character.isISOControl(name.charAt(j)))return null;
            if(name.equals(apk)) {
                if(apkAsset!=null)return null;
                apkAsset=asset;
            } else if(name.equals("SHA256SUMS.txt") || name.equals("SHA256SUMS")) {
                if(sumsAsset!=null)return null;
                sumsAsset=asset;
            }
        }
        if(apkAsset==null || sumsAsset==null)return null;
        String sums=sumsAsset.optString("name","");
        long size=validAsset(apkAsset,tag,apk,APK_LIMIT);
        long sumsSize=validAsset(sumsAsset,tag,sums,SUMS_LIMIT);
        if(size<1 || sumsSize<1)return null;
        String digest=digest(apkAsset), sumsDigest=digest(sumsAsset);
        if(digest==null || sumsDigest==null)return null;
        Object body=item.opt("body");
        String notes=body instanceof String?cleanNotes((String)body):"";
        return new Release(tag,channel,notes,apk,ROOT+tag+"/"+apk,ROOT+tag+"/"+sums,
                digest,size,sumsDigest,sumsSize);
    }

    private static String digest(JSONObject asset) {
        Object raw=asset.opt("digest");
        if(raw==null || raw==JSONObject.NULL)return "";
        if(!(raw instanceof String))return null;
        String value=(String)raw;
        if(value.isEmpty())return "";
        Matcher match=DIGEST.matcher(value);
        return match.matches()?match.group(1).toLowerCase(Locale.US):null;
    }

    private static long validAsset(JSONObject asset,String tag,String name,long limit) {
        if(!"uploaded".equals(asset.opt("state"))
            || !(ROOT+tag+"/"+name).equals(asset.opt("browser_download_url")))return -1;
        Object size=asset.opt("size");
        if(!(size instanceof Number) || !size.toString().matches("[0-9]{1,12}"))return -1;
        try {
            long n=Long.parseLong(size.toString());
            return n>0 && n<=limit?n:-1;
        } catch(NumberFormatException e) { return -1; }
    }

    private static String cleanNotes(String text) {
        StringBuilder out=new StringBuilder();
        for(int i=0;i<text.length() && out.length()<12000;i++) {
            char c=text.charAt(i);
            if(c=='\u061c' || c=='\u200e' || c=='\u200f' || (c>='\u202a' && c<='\u202e')
                || (c>='\u2066' && c<='\u206f'))continue;
            if(Character.isHighSurrogate(c)) {
                if(i+1<text.length() && Character.isLowSurrogate(text.charAt(i+1)) && out.length()<11999)
                    out.append(c).append(text.charAt(++i));
            } else if(!Character.isLowSurrogate(c))out.append(c);
        }
        return out.toString();
    }

    static String checksum(String sums,String apk) throws IOException {
        if(sums==null || apk==null || !SAFE_NAME.matcher(apk).matches() || apk.contains(".."))
            throw new IOException("Invalid checksum input");
        String result=null;
        for(String line:sums.split("\\r?\\n",-1)) {
            Matcher m=SUM_LINE.matcher(line);
            if(m.matches() && apk.equals(m.group(2))) {
                if(result!=null)throw new IOException("Duplicate checksum");
                result=m.group(1).toLowerCase(Locale.US);
            } else if(line.endsWith("  "+apk) || line.endsWith(" *"+apk)) {
                throw new IOException("Invalid checksum line");
            }
        }
        if(result==null)throw new IOException("Missing checksum");
        return result;
    }

    private GithubReleases() {}
}
