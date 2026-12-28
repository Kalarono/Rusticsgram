package io.rustics.gram;

import android.webkit.WebSettings;
import android.webkit.WebView;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,34})
public class MiniPageTest {
    private static final String SITE="games.example.org",ORIGIN="https://"+SITE,URL=ORIGIN+"/play#auth";
    @Test public void onlyTheConfirmedTopFrameCanUseThePort(){
        assertTrue(MiniBridge.trusted(SITE,true,ORIGIN,URL));
        assertTrue(MiniBridge.trusted(SITE,true,ORIGIN+":443/",URL));
        assertFalse(MiniBridge.trusted(SITE,false,ORIGIN,URL));
        for(String bad:new String[]{null,"","https://sub."+SITE,"https://"+SITE+".evil.net",
                "https://"+SITE+"@evil.net","https://x@"+SITE,"http://"+SITE,"https://"+SITE+":444",
                "null","file:///tmp/x","javascript:alert(1)","content://"+SITE,"data:text/plain,x",
                "intent://"+SITE,"blob:"+URL,ORIGIN+"\\@other.org/","about:blank"}){
            assertFalse(bad,MiniBridge.trusted(SITE,true,bad,URL));
            assertFalse(bad,MiniBridge.trusted(SITE,true,ORIGIN,bad));
        }
    }

    @Test public void navigationAndNetworkAreDifferentTrustBoundaries(){
        assertTrue(MiniPage.allowed(SITE,URL,true));
        assertTrue(MiniPage.allowed(SITE,"https://cdn.example.org/picture.jpg",false));
        assertFalse(MiniPage.allowed(SITE,"https://cdn.example.org/other",true));
        for(String url:new String[]{"http://cdn.example.org","file:///android_asset/index",
                "intent://evil.net","content://address.book","https://127.0.0.1/x","https://t.me/bot","data:,x"}){
            assertFalse(url,MiniPage.allowed(SITE,url,true));
            assertFalse(url,MiniPage.allowed(SITE,url,false));
        }
    }

    @Test public void aTopLevelFormCannotPostEvenToARedirectOnTheApprovedHost(){
        assertNotNull(MiniPage.intercept(SITE,ORIGIN+"/form",true,"POST"));
        assertNotNull(MiniPage.intercept(SITE,ORIGIN+"/form",true,"PUT"));
        assertNotNull(MiniPage.intercept(SITE,ORIGIN+"/form",true,null));
        assertNotNull(MiniPage.intercept(SITE,"https://other.example.org",true,"GET"));
        assertNull(MiniPage.intercept(SITE,URL,true,"GET"));
        assertNull(MiniPage.intercept(SITE,ORIGIN+"/api",false,"POST"));
        assertNotNull(MiniPage.intercept(SITE,"file:///etc/hosts",false,"GET"));
    }

    @Test public void pageMessagesUseAnAllowlistAndKeepThePayloadExact(){
        String value=" \n\"🚦\"\\n\n\tend ";
        MiniBridge.Command command=MiniBridge.parse("web_app_data_send\n"+value);
        assertNotNull(command);
        assertEquals("web_app_data_send",command.name);
        assertEquals(value,command.value);
        assertNotNull(MiniBridge.parse("web_app_setup_main_button\n1Continue"));
        assertNotNull(MiniBridge.parse("web_app_setup_main_button\n"));
        assertNotNull(MiniBridge.parse("web_app_setup_back_button\n0"));
        for(String bad:new String[]{null,"","web_app_close","web_app_close\nextra","web_app_ready\nx",
                "web_app_setup_back_button\n2","web_app_setup_main_button\nbad",
                "web_app_setup_main_button\n1pay\nclose","web_app_setup_main_button\n0\u202espoof",
                "web_app_setup_main_button\n1","web_app_data_send\n","web_app_data_send\nx\0",
                "web_app_data_send\n"+"я".repeat(2049),"web_app_open_invoice\nx","web_app_open_link\nx",
                "web_app_request_phone\n","web_app_request_write_access\n","web_app_read_text_from_clipboard\n",
                "web_app_invoke_custom_method\n","web_app_request_location\n","web_app_request_file_download\n"}){
            assertNull(bad,MiniBridge.parse(bad));
        }
        assertNotNull(MiniBridge.parse("web_app_data_send\n"+"я".repeat(2048)));
        for(String name:new String[]{"web_app_ready","web_app_close","web_app_request_theme",
                "web_app_request_viewport","web_app_expand","web_app_request_safe_area",
                "web_app_request_content_safe_area"})assertNotNull(name,MiniBridge.parse(name+"\n"));
    }

    @Test public void disallowOverlappingSessionsUntilThePreviousProfileWasCleared(){
        java.util.ArrayDeque<Runnable> cleared=new java.util.ArrayDeque<>();
        MiniStorage first=new MiniStorage(cleared::add),next=new MiniStorage(cleared::add);
        int[] loads={0};
        Runnable load=()->loads[0]++;
        assertTrue(first.begin(load));
        assertEquals(0,loads[0]);
        assertFalse(next.begin(load));
        cleared.remove().run();
        assertEquals(1,loads[0]);
        first.end();
        first.end();
        assertEquals(1,cleared.size());
        assertFalse(next.begin(load));
        cleared.remove().run();
        assertTrue(next.begin(load));
        next.end();
        cleared.remove().run();
        assertEquals(1,loads[0]);
        assertTrue(cleared.isEmpty());
    }

    @Test public void aFailedClearNeverLoadsTheNextPageWithOldData(){
        MiniStorage broken=new MiniStorage(done->{throw new IllegalStateException();});
        assertFalse(broken.begin(()->fail("loaded without clearing")));
        MiniStorage good=new MiniStorage(Runnable::run);
        int[] loads={0};
        assertTrue(good.begin(()->loads[0]++));
        assertEquals(1,loads[0]);
        good.end();
    }

    @SuppressWarnings("deprecation")
    @Test public void browserDoesNotGrantAccessToLocalResourcesOrOtherWindows(){
        WebView view=new WebView(RuntimeEnvironment.getApplication());
        MiniPage.harden(view);
        WebSettings settings=view.getSettings();
        assertTrue(settings.getJavaScriptEnabled());
        assertFalse(settings.getJavaScriptCanOpenWindowsAutomatically());
        assertFalse(settings.getAllowFileAccess());
        assertFalse(settings.getAllowContentAccess());
        assertFalse(settings.getAllowFileAccessFromFileURLs());
        assertFalse(settings.getAllowUniversalAccessFromFileURLs());
        assertTrue(settings.getMediaPlaybackRequiresUserGesture());
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW,settings.getMixedContentMode());
        assertEquals(WebSettings.LOAD_NO_CACHE,settings.getCacheMode());
        assertFalse(view.isSaveEnabled());
        assertFalse(view.isSaveFromParentEnabled());
        if(android.os.Build.VERSION.SDK_INT>=30)
            assertEquals(android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS,
                    view.getImportantForContentCapture());
        view.destroy();
    }
}
