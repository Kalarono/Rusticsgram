package io.rustics.gram;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ReleaseClientTest {
    static final String HASH="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    static final String APK="app-lite-x86_64-release.apk";
    static final String TAG="v9.1.1";
    private static final String ROOT="https://github.com/artkovalsky/Rusticsgram/releases/download/"+TAG+"/";
    private static final String CDN="https://release-assets.githubusercontent.com/github-production-release-asset/1499503858/11111111-2222-3333-4444-555555555555?sig=example";
    private static final String SUMS=HASH+"  "+APK+"\n";

    static String metadata() throws Exception {
        JSONArray files=new JSONArray();
        for(String name:new String[]{APK,"SHA256SUMS"}){
            files.put(new JSONObject().put("name",name).put("browser_download_url",ROOT+name)
                    .put("state","uploaded").put("size",name.equals(APK)?3:SUMS.length())
                    .put("digest",name.equals(APK)?"sha256:"+HASH:JSONObject.NULL));
        }
        return new JSONArray().put(new JSONObject().put("tag_name",TAG).put("assets",files)
                .put("prerelease",false).put("draft",false).put("body","Three changes")).toString();
    }

    static GithubReleases.Release release() throws Exception {
        return GithubReleases.select(metadata(),"1.0.0","alpha","lite","x86_64");
    }

    static final class Fake extends ReleaseClient {
        final ArrayDeque<String> bodies=new ArrayDeque<>();
        final List<String> urls=new ArrayList<>();
        int closed;
        Fake(String... responses){bodies.addAll(Arrays.asList(responses));}
        @Override HttpURLConnection open(URL url){
            urls.add(url.toString());
            String body=bodies.removeFirst();
            return new HttpURLConnection(url){
                @Override public void connect(){}
                @Override public boolean usingProxy(){return false;}
                @Override public void disconnect(){closed++;}
                @Override public int getResponseCode(){
                    assertFalse(getInstanceFollowRedirects());
                    assertNull(getRequestProperty("Authorization"));
                    assertTrue(getConnectTimeout()>0 && getReadTimeout()>0);
                    if(body.startsWith("redirect:"))return 302;
                    if(body.startsWith("error:"))return Integer.parseInt(body.substring(6));
                    return 200;
                }
                @Override public String getHeaderField(String key){
                    return "Location".equals(key) && body.startsWith("redirect:")?body.substring(9):null;
                }
                @Override public InputStream getInputStream(){
                    return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
                }
            };
        }
    }

    @Test public void metadataUsesOnlyOfficialApiAndEnforcesRateLimits() throws Exception {
        Fake client=new Fake(metadata(),"error:403","error:429","redirect:"+CDN);
        assertEquals(TAG,client.lookup("1.0.0","stable","lite","x86_64").tag);
        assertEquals("https://api.github.com/repos/artkovalsky/Rusticsgram/releases?per_page=100",client.urls.get(0));
        for(int i=0;i<2;i++)assertThrows(ReleaseClient.RateLimit.class,
                ()->client.lookup("1.0.0","alpha","lite","x86_64"));
        assertThrows(IOException.class,()->client.lookup("1.0.0","alpha","lite","x86_64"));
        assertEquals(4,client.closed);
    }

    @Test public void checksBothDigestsAndReportsProgressBeforeHandingOff() throws Exception {
        Fake client=new Fake("redirect:"+CDN,SUMS,"redirect:"+CDN,"abc");
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        long[] bytes={0};
        assertEquals(HASH,client.transfer(release(),output,n->bytes[0]=n));
        assertEquals("abc",output.toString("UTF-8"));
        assertEquals(3L,bytes[0]);
        assertEquals(Arrays.asList(ROOT+"SHA256SUMS",CDN,ROOT+APK,CDN),client.urls);
        assertEquals(4,client.closed);
    }

    @Test public void verifiesByteCountAndOptionalDigestOfChecksumListBeforeRequestingApk() throws Exception {
        JSONArray catalog=new JSONArray(metadata());
        JSONObject sums=catalog.getJSONObject(0).getJSONArray("assets").getJSONObject(1);
        for(int i=0;i<2;i++){
            if(i==0)sums.put("digest","sha256:"+HASH);
            else sums.put("digest",JSONObject.NULL).put("size",SUMS.length()+1);
            GithubReleases.Release invalid=GithubReleases.select(catalog.toString(),"1.0.0","alpha","lite","x86_64");
            Fake client=new Fake(SUMS,"abc");
            assertThrows(ReleaseClient.Invalid.class,()->client.transfer(invalid,new ByteArrayOutputStream(),n->{}));
            assertEquals(1,client.urls.size());
        }
        sums.put("size",SUMS.length()).put("digest","sha256:173baa1fc1c0efcf10de30bdbeeba0810ce9bf7aaa81bb6196e5504fba9ddef2");
        GithubReleases.Release valid=GithubReleases.select(catalog.toString(),"1.0.0","alpha","lite","x86_64");
        assertEquals(HASH,new Fake(SUMS,"abc").transfer(valid,new ByteArrayOutputStream(),n->{}));
    }

    @Test public void rejectsHostsOrRepoChangesWithoutContactingThem() throws Exception {
        for(String url:new String[]{CDN.replace("https:","http:"),CDN.replace("1499503858","146"),
                CDN.replace(".com/",".com.example/"),CDN.replace(".com/",".com@evil.com/"),
                CDN.replace(".com/",".com:8443/"),CDN.replace("/1111","/../1111"),CDN+"#path"}){
            Fake client=new Fake("redirect:"+url);
            assertThrows(IOException.class,()->client.transfer(release(),new ByteArrayOutputStream(),n->{}));
            assertEquals(1,client.urls.size());
            assertEquals(1,client.closed);
        }
        Fake twice=new Fake("redirect:"+CDN,"redirect:"+CDN);
        assertThrows(IOException.class,()->twice.transfer(release(),new ByteArrayOutputStream(),n->{}));
        assertEquals(2,twice.closed);
    }

    @Test public void refusesOversizeAndCorruptOrInterruptedResponses() throws Exception {
        for(String sums:new String[]{"",SUMS+SUMS,SUMS.replace("ba78","0000"),new String(new char[131073])}){
            Fake client=new Fake(sums);
            assertThrows(ReleaseClient.Invalid.class,()->client.transfer(release(),new ByteArrayOutputStream(),n->{}));
            assertEquals(1,client.closed);
        }
        for(String value:new String[]{"abx","abcd"}){
            Fake client=new Fake(SUMS,value);
            assertThrows(ReleaseClient.Invalid.class,()->client.transfer(release(),new ByteArrayOutputStream(),n->{}));
            assertEquals(2,client.closed);
        }
        Fake partial=new Fake(SUMS,"ab");
        assertThrows(ReleaseClient.Interrupted.class,()->partial.transfer(release(),new ByteArrayOutputStream(),n->{}));
        assertEquals(2,partial.closed);
    }
}
