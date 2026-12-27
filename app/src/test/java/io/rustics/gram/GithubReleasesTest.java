package io.rustics.gram;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class GithubReleasesTest {
    private static final String HASH="abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
    private static final String ROOT="https://github.com/artkovalsky/Rusticsgram/releases/download/";
    private static JSONObject asset(String tag,String name,long size) throws Exception {
        return new JSONObject().put("name",name).put("state","uploaded")
            .put("size",size).put("browser_download_url",ROOT+tag+"/"+name)
            .put("digest","sha256:"+HASH.toUpperCase(java.util.Locale.US));
    }
    private static JSONObject release(String tag,boolean prerelease,String flavor,String abi) throws Exception {
        String apk="app-"+flavor+"-"+abi+"-release.apk";
        return new JSONObject().put("tag_name",tag).put("draft",false)
            .put("prerelease",prerelease).put("body","Release notes")
            .put("assets",new JSONArray().put(asset(tag,apk,1234))
                .put(asset(tag,"SHA256SUMS.txt",123)));
    }
    private static GithubReleases.Release select(JSONArray releases,String installed,String channel,String flavor,String abi) throws Exception {
        return GithubReleases.select(releases.toString(),installed,channel,flavor,abi);
    }
    @Test public void selectsOfficialCompatibleRelease() throws Exception {
        GithubReleases.Release found=select(new JSONArray().put(release("v0.5.0-alpha.6",true,"lite","x86_64")),
            "0.4.0","alpha","lite","x86_64");
        assertNotNull(found);
        assertEquals("v0.5.0-alpha.6",found.tag);
        assertEquals("0.5.0-alpha.6",found.version);
        assertEquals("alpha",found.channel);
        assertEquals("app-lite-x86_64-release.apk",found.apk);
        assertEquals(ROOT+"v0.5.0-alpha.6/app-lite-x86_64-release.apk",found.url);
        assertEquals(ROOT+"v0.5.0-alpha.6/SHA256SUMS.txt",found.sumsUrl);
        assertEquals(HASH,found.digest);
        assertEquals(1234,found.size);
        assertEquals("Release notes",found.notes);
    }

    @Test public void ordersVersionsNumericallyAndRespectsChannels() throws Exception {
        JSONArray releases=new JSONArray()
            .put(release("v0.5.0-alpha.9",true,"lite","x86_64"))
            .put(release("v0.5.0-alpha.10",true,"lite","x86_64"))
            .put(release("v0.5.0-beta.1",true,"lite","x86_64"))
            .put(release("v0.5.0",false,"lite","x86_64"))
            .put(release("v0.10.0-alpha.1",true,"lite","x86_64"));
        assertEquals("v0.10.0-alpha.1",select(releases,"0.4.0","alpha","lite","x86_64").tag);
        assertEquals("v0.5.0",select(releases,"0.4.0","beta","lite","x86_64").tag);
        assertEquals("v0.5.0",select(releases,"0.4.0","stable","lite","x86_64").tag);
        JSONArray alphas=new JSONArray().put(releases.getJSONObject(0)).put(releases.getJSONObject(1));
        assertEquals("v0.5.0-alpha.10",select(alphas,"0.5.0-alpha.8","alpha","lite","x86_64").tag);
        assertNull(select(alphas,"0.5.0-alpha.10","alpha","lite","x86_64"));
        assertNull(select(alphas,"0.5.0","alpha","lite","x86_64"));
        assertNull(select(alphas,"0.4.0","beta","lite","x86_64"));
    }

    @Test public void ignoresDraftsMismatchedFlagsAndNonVersionTags() throws Exception {
        JSONObject draft=release("v0.9.0",false,"lite","x86_64").put("draft",true);
        JSONObject mismatch=release("v0.8.0",true,"lite","x86_64");
        JSONArray releases=new JSONArray().put(draft).put(mismatch)
            .put(release("v999999999999999999999.0.0",false,"lite","x86_64"))
            .put(release("v01.0.0",false,"lite","x86_64"))
            .put(release("v1.0.0-rc.1",true,"lite","x86_64"))
            .put(release("nightly",false,"lite","x86_64"));
        assertNull(select(releases,"0.4.0","alpha","lite","x86_64"));
        assertThrows(java.io.IOException.class,()->select(releases,"v0.4.0","alpha","lite","x86_64"));
        assertThrows(java.io.IOException.class,()->select(releases,"0.4.0","nightly","lite","x86_64"));
    }

    @Test public void selectsOnlyRequestedFlavorAndAbi() throws Exception {
        for(String flavor:new String[]{"lite","calls"}) {
            for(String abi:new String[]{"arm64-v8a","armeabi-v7a","x86","x86_64"}) {
                JSONArray releases=new JSONArray().put(release("v1.0.0",false,flavor,abi));
                assertEquals("app-"+flavor+"-"+abi+"-release.apk",select(releases,"0.4.0","stable",flavor,abi).apk);
            }
        }
        JSONArray releases=new JSONArray().put(release("v1.0.0",false,"calls","arm64-v8a"));
        assertThrows(GithubReleases.Unavailable.class,()->select(releases,"0.4.0","stable","lite","arm64-v8a"));
        assertThrows(java.io.IOException.class,()->select(releases,"0.4.0","stable","lite","universal"));
    }

    @Test public void rejectsUnsafeAssetsAndAmbiguousNames() throws Exception {
        String tag="v1.0.0";
        JSONObject rel=release(tag,false,"lite","x86_64");
        JSONArray assets=rel.getJSONArray("assets");
        JSONObject apk=assets.getJSONObject(0);
        String url=apk.getString("browser_download_url");
        for(String bad:new String[]{"https://evil.example/file.apk",url+"?download=1",
                url.replace("/v1.0.0/","/v0.9.0/"),url.replace("app-lite","../app-lite")}) {
            apk.put("browser_download_url",bad);
            assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
        }
        apk.put("browser_download_url",url);
        for(long bad:new long[]{0,-1,128L*1024*1024+1}) {
            apk.put("size",bad);
            assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
        }
        apk.put("size",1234).put("state","starter");
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
        apk.put("state","uploaded").put("digest","sha256:wrong");
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
        apk.put("digest",JSONObject.NULL);
        assertEquals("",select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64").digest);
        assets.put(asset(tag,"SHA256SUMS",100));
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
    }

    @Test public void rejectsInvalidSumsAndDuplicateReleaseTags() throws Exception {
        JSONObject rel=release("v1.0.0",false,"lite","x86_64");
        JSONObject sums=rel.getJSONArray("assets").getJSONObject(1);
        sums.put("size",128L*1024+1);
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
        sums.put("size",123).put("digest","sha256:bad");
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
        sums.put("digest",JSONObject.NULL);
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel).put(rel),"0.4.0","stable","lite","x86_64"));
    }

    @Test public void choosesNewestSafeCompatibleRelease() throws Exception {
        JSONObject unsafe=release("v2.0.0",false,"calls","x86_64");
        JSONObject safe=release("v1.0.0",false,"lite","x86_64");
        assertEquals("v1.0.0",select(new JSONArray().put(unsafe).put(safe),"0.4.0","stable","lite","x86_64").tag);
    }

    @Test public void stripsBidiControlsAndLimitsNotes() throws Exception {
        JSONObject rel=release("v1.0.0",false,"lite","x86_64");
        StringBuilder body=new StringBuilder("hello\u202eworld\u2066");
        for(int i=0;i<13000;i++)body.append('x');
        rel.put("body",body.toString());
        String notes=select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64").notes;
        assertTrue(notes.startsWith("helloworld"));
        assertEquals(12000,notes.length());
    }

    @Test public void checksExactlyOneGnuChecksumForTheRequestedBasename() throws Exception {
        String apk="app-lite-x86_64-release.apk";
        String lines=HASH.toUpperCase(java.util.Locale.US)+"  tdjson-android-x86.zip\r\n"
            +HASH.toUpperCase(java.util.Locale.US)+"  "+apk+"\r\n";
        assertEquals(HASH,GithubReleases.checksum(lines,apk));
        assertEquals(HASH,GithubReleases.checksum(HASH+" *"+apk+"\n",apk));
        assertThrows(java.io.IOException.class,()->GithubReleases.checksum(lines+HASH+"  "+apk,apk));
        assertThrows(java.io.IOException.class,()->GithubReleases.checksum(HASH+"  other.apk",apk));
        assertThrows(java.io.IOException.class,()->GithubReleases.checksum("bad  "+apk,apk));
        assertThrows(java.io.IOException.class,()->GithubReleases.checksum(HASH+"  ../"+apk,"../"+apk));
    }


    @Test public void rejectsDuplicateApksAndPathNames() throws Exception {
        JSONObject rel=release("v1.0.0",false,"lite","x86_64");
        JSONArray assets=rel.getJSONArray("assets");
        assets.put(asset("v1.0.0","app-lite-x86_64-release.apk",1234));
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
        JSONObject path=release("v1.0.0",false,"lite","x86_64");
        path.getJSONArray("assets").put(asset("v1.0.0","../app-lite-x86_64-release.apk",1234));
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(path),"0.4.0","stable","lite","x86_64"));
    }

    @Test public void rejectsMalformedResponsesAndUnofficialSums() throws Exception {
        assertThrows(java.io.IOException.class,()->GithubReleases.select("{broken","0.4.0","stable","lite","x86_64"));
        JSONObject rel=release("v1.0.0",false,"lite","x86_64");
        JSONObject sums=rel.getJSONArray("assets").getJSONObject(1);
        sums.put("browser_download_url","https://github.com/other/repo/releases/download/v1.0.0/SHA256SUMS.txt");
        assertThrows(GithubReleases.Unavailable.class,()->select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64"));
        sums.put("name","SHA256SUMS").put("browser_download_url",ROOT+"v1.0.0/SHA256SUMS");
        assertEquals(ROOT+"v1.0.0/SHA256SUMS",select(new JSONArray().put(rel),"0.4.0","stable","lite","x86_64").sumsUrl);
    }

}
