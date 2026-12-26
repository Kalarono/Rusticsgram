package io.rustics.gram;

import android.app.Application;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Base64;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class WebPushTest {
    private static final String URL="https://fcm.distributor.unifiedpush.org/wpfcm?t=0123456789ab:ABC-_";
    @Test public void restrictProbeDestinationAndCreateDistinctWebPushKeys() throws Exception {
        assertTrue(WebPush.gateway(URL));
        assertFalse(WebPush.gateway(URL.replace(".org/",".org.attacker.net/")));
        assertFalse(WebPush.gateway(URL+"&param=123"));
        assertFalse(WebPush.gateway(URL.replace("https:","http:")));
        WebPush payload=new WebPush();
        assertEquals(65,Base64.decode(payload.publicKey,Base64.URL_SAFE).length);
        assertEquals(16,Base64.decode(payload.authKey,Base64.URL_SAFE).length);
        assertEquals(65,payload.probe[20]);
        assertEquals(4,payload.probe[21]);
        assertNotEquals(payload.publicKey,new WebPush().publicKey);
    }
    @Test public void embeddedRegistrationTargetsOurPrivateReceiver(){
        Application app=RuntimeEnvironment.getApplication();
        Intent registration=Push.distributorIntent(app,Push.EMBEDDED,"REGISTER","private-token");
        assertEquals(EmbeddedDistributor.class.getName(),registration.getComponent().getClassName());
        assertEquals(app.getPackageName(),registration.getComponent().getPackageName());
        assertEquals("private-token",registration.getStringExtra("token"));
        assertEquals(Push.DISTRIBUTOR+"REGISTER",registration.getAction());
        Intent external=Push.distributorIntent(app,"org.example.distributor","UNREGISTER","old-token");
        assertNull(external.getComponent());
        assertEquals("org.example.distributor",external.getPackage());
    }
    @Test public void directStaysUntilRoundTripAndMatchingTelegramReply() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        // Robolectric recreates the Application between tests but keeps static fields.
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
        Native client=Native.get(app);
        ReflectionHelpers.setField(client,"started",true);
        SharedPreferences prefs=Push.prefs(app);
        assertSame(client.prefs,prefs);
        byte[] expected=new byte[]{1,2,3,4};
        prefs.edit().putString("push.token","selected").putString("push.app",Push.EMBEDDED)
            .putString("push.endpoint",URL).putString("push.revision","r")
            .putString("push.check",WebPush.digest(expected)).putBoolean("direct",true).apply();
        Intent signal=new Intent(Push.CONNECTOR+"MESSAGE").putExtra("token","selected");
        Push receiver=new Push();
        receiver.onReceive(app,signal.putExtra("bytesMessage",new byte[]{9}));
        assertFalse(prefs.getBoolean("push.verified",false));
        receiver.onReceive(app,signal.putExtra("bytesMessage",expected));
        assertTrue(prefs.getBoolean("push.verified",false));
        assertTrue(Delivery.direct(app));
        assertFalse(Push.active(app));
        reply(client,"stale",true);
        reply(client,"r",false);
        assertTrue(Delivery.direct(app));
        reply(client,"r",true);
        assertTrue(Push.active(app));
        assertFalse(Delivery.direct(app));
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"TEMP_UNAVAILABLE").putExtra("token","selected"));
        assertFalse(Push.active(app));
        reply(client,"r",true);
        assertFalse(Push.active(app));
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","selected").putExtra("endpoint",URL));
        reply(client,prefs.getString("push.revision",""),true);
        assertTrue(Push.active(app));
        client.delivery(null);
        assertFalse(Push.active(app));
        assertFalse(prefs.contains("push.auth"));
    }
    private void reply(Native client,String rev,boolean ok){
        ReflectionHelpers.callInstanceMethod(client,"deliver",from(JSONObject.class,
            obj("event","push","ok",ok,"retryable",!ok,"revision",rev,"token","selected")),from(int.class,client.epoch()));
    }
}
