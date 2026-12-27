package io.rustics.gram;

import android.content.Context;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import javax.net.ssl.HttpsURLConnection;

/** Anonymous reads only. The caller cannot supply a mirror, a token, or a redirect. */
class ReleaseClient {
    private static final String CATALOG="https://api.github.com/repos/artkovalsky/Rusticsgram/releases?per_page=100";
    private static final String CDN="release-assets.githubusercontent.com";
    private static final String PATH="/github-production-release-asset/1499503858/"
            +"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    static final class RateLimit extends IOException {}
    static final class Interrupted extends IOException {}
    static final class Invalid extends IOException {}
    interface Progress { void received(long bytes); }

    static GithubReleases.Release latest(Context context,String channel) throws IOException {
        return new ReleaseClient().lookup(BuildConfig.VERSION_NAME,channel,BuildConfig.FLAVOR,
                ReleasePackage.activeAbi(context));
    }

    GithubReleases.Release lookup(String installed,String channel,String flavor,String abi) throws IOException {
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        read(CATALOG,false,data,4*1024*1024,null,null);
        String json=new String(data.toByteArray(),StandardCharsets.UTF_8);
        try{
            return GithubReleases.select(json,installed,channel,flavor,abi);
        }catch(GithubReleases.Unavailable e){
            throw e;
        }catch(IOException e){
            throw new Invalid();
        }
    }

    HttpURLConnection open(URL url) throws IOException {
        return (HttpsURLConnection)url.openConnection();
    }

    private static URL redirect(String location) throws IOException {
        if(location==null || location.length()>8192)throw new Invalid();
        try{
            URI uri=new URI(location);
            if(!"https".equals(uri.getScheme()) || !CDN.equals(uri.getRawAuthority())
                    || !CDN.equals(uri.getHost()) || uri.getRawFragment()!=null
                    || !uri.getRawPath().matches(PATH))throw new Invalid();
            return uri.toURL();
        }catch(URISyntaxException | IllegalArgumentException bad){
            throw new Invalid();
        }
    }

    private long read(String address,boolean asset,OutputStream output,long limit,
                      MessageDigest digest,Progress progress) throws IOException {
        URL url=new URL(address);
        long deadline=SystemClock.elapsedRealtime()+(digest==null?60000:900000);
        for(int hops=0;hops<=1;hops++){
            check(deadline);
            HttpURLConnection connection=open(url);
            try{
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(20000);
                connection.setRequestProperty("User-Agent","Rusticsgram-Android");
                connection.setRequestProperty("Accept",asset?"application/octet-stream":"application/vnd.github+json");
                int code=connection.getResponseCode();
                if(code==403 || code==429)throw new RateLimit();
                if(code==302 && asset && hops==0){
                    url=redirect(connection.getHeaderField("Location"));
                    continue;
                }
                if(code!=200)throw new IOException();
                try(InputStream input=connection.getInputStream()){
                    byte[] buffer=new byte[32768];
                    long total=0;
                    while(true){
                        check(deadline);
                        int n=input.read(buffer);
                        check(deadline);
                        if(n<0)return total;
                        total+=n;
                        if(total>limit)throw new Invalid();
                        output.write(buffer,0,n);
                        if(digest!=null)digest.update(buffer,0,n);
                        if(progress!=null)progress.received(total);
                    }
                }
            }finally{
                connection.disconnect();
            }
        }
        throw new Invalid();
    }

    static void check(long deadline) throws Interrupted {
        if(Thread.currentThread().isInterrupted() || SystemClock.elapsedRealtime()>=deadline)
            throw new Interrupted();
    }

    static MessageDigest sha256(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }

    static String hex(byte[] digest){
        final String alphabet="0123456789abcdef";
        StringBuilder text=new StringBuilder(digest.length*2);
        for(byte b:digest)text.append(alphabet.charAt((b>>4)&15)).append(alphabet.charAt(b&15));
        return text.toString();
    }

    String transfer(GithubReleases.Release release,OutputStream output,Progress progress) throws IOException {
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        if(read(release.sumsUrl,true,data,release.sumsSize,null,null)!=release.sumsSize)throw new Invalid();
        byte[] raw=data.toByteArray();
        if(!release.sumsDigest.isEmpty() && !hex(sha256().digest(raw)).equals(release.sumsDigest))
            throw new Invalid();
        String sums=new String(raw,StandardCharsets.UTF_8);
        String expected;
        try{expected=GithubReleases.checksum(sums,release.apk);}
        catch(IOException e){throw new Invalid();}
        if(!release.digest.isEmpty() && !release.digest.equals(expected))throw new Invalid();
        MessageDigest digest=sha256();
        long bytes=read(release.url,true,output,release.size,digest,progress);
        if(bytes!=release.size)throw new Interrupted();
        if(!expected.equals(hex(digest.digest())))throw new Invalid();
        return expected;
    }
}
