package io.rustics.gram;

import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowLooper;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = CallRoutesTest.DeviceShadow.class)
public class CallRoutesTest {
    private final AudioManager audio = (AudioManager) RuntimeEnvironment.getApplication()
            .getSystemService("audio");
    private int changes;
    private CallRoutes routes;

    @Implements(AudioDeviceInfo.class)
    public static class DeviceShadow {
        int id;
        int type;
        @Implementation public int getId() { return id; }
        @Implementation public int getType() { return type; }
        @Implementation public boolean isSink() { return true; }
    }

    static AudioDeviceInfo device(int id, int type) throws Exception {
        AudioDeviceInfo device = Shadow.newInstance(AudioDeviceInfo.class,
                new Class<?>[] { Class.forName("android.media.AudioDevicePort") },
                new Object[] { null });
        DeviceShadow shadow = Shadow.extract(device);
        shadow.id = id;
        shadow.type = type;
        return device;
    }

    private ShadowAudioManager shadow() { return Shadow.extract(audio); }
    private void start() {
        routes = new CallRoutes(audio, () -> changes++);
        routes.start();
    }
    private static void drain() { ShadowLooper.idleMainLooper(); }

    @After public void cleanup() {
        if (routes != null) routes.close();
        drain();
    }

    @Test public void modernRoutesValidateSelectionAndFallBackOnDisconnect() throws Exception {
        AudioDeviceInfo speaker = device(7, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        AudioDeviceInfo headset = device(9, AudioDeviceInfo.TYPE_USB_HEADSET);
        shadow().setAvailableCommunicationDevices(Arrays.asList(speaker, headset));
        start();
        drain();
        List<CallRoutes.Route> options = routes.options();
        assertEquals(3, options.size());
        assertEquals(0, options.get(0).id);
        assertEquals(7, options.get(1).id);
        assertEquals(AudioDeviceInfo.TYPE_USB_HEADSET, options.get(2).type);
        assertTrue(routes.select(9));
        assertEquals(9, routes.selectedId());
        assertSame(headset, audio.getCommunicationDevice());
        int before = changes;
        shadow().setAvailableCommunicationDevices(Collections.singletonList(speaker));
        shadow().addOutputDevice(headset, true);
        drain();
        assertTrue(changes > before);
        assertEquals(0, routes.selectedId());
        assertFalse(routes.select(9));
        assertNull(audio.getCommunicationDevice());
    }

    @Test public void followsSystemRerouteWhileBothDevicesStayConnected() throws Exception {
        AudioDeviceInfo speaker = device(7, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        AudioDeviceInfo headset = device(9, AudioDeviceInfo.TYPE_USB_HEADSET);
        shadow().setAvailableCommunicationDevices(Arrays.asList(speaker, headset));
        start();
        assertTrue(routes.select(7));
        assertEquals(7, routes.selectedId());
        int before = changes;
        assertTrue(audio.setCommunicationDevice(headset));
        shadow().callOnCommunicationDeviceChangedListeners(headset);
        drain();
        assertTrue(changes > before);
        assertEquals(9, routes.selectedId());
        audio.clearCommunicationDevice();
        shadow().callOnCommunicationDeviceChangedListeners(null);
        drain();
        assertEquals(0, routes.selectedId());
    }

    @Test public void modernRefusalAndCloseDoNotKeepASelection() throws Exception {
        AudioDeviceInfo speaker = device(7, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        shadow().setAvailableCommunicationDevices(Collections.singletonList(speaker));
        start();
        shadow().lockCommunicationDevice(true);
        try {
            assertFalse(routes.select(7));
            assertEquals(0, routes.selectedId());
        } finally {
            shadow().lockCommunicationDevice(false);
        }
        assertTrue(routes.select(7));
        routes.close();
        drain();
        assertNull(audio.getCommunicationDevice());
        int before = changes;
        shadow().addOutputDevice(speaker, true);
        drain();
        assertEquals(before, changes);
        assertFalse(routes.select(7));
    }

    @Test @Config(sdk = 23)
    public void legacySpeakerRestoresPreviousState() {
        audio.setSpeakerphoneOn(false);
        start();
        assertEquals(2, routes.options().size());
        assertEquals(0, routes.selectedId());
        int speakerId = routes.options().get(1).id;
        assertTrue(routes.select(speakerId));
        assertTrue(audio.isSpeakerphoneOn());
        assertEquals(speakerId, routes.selectedId());
        assertFalse(routes.select(999));
        routes.close();
        assertFalse(audio.isSpeakerphoneOn());
    }

    @Test @Config(sdk = 23)
    public void legacyRestoresAnInitiallyEnabledSpeaker() {
        audio.setSpeakerphoneOn(true);
        start();
        assertTrue(routes.select(0));
        assertFalse(audio.isSpeakerphoneOn());
        routes.close();
        assertTrue(audio.isSpeakerphoneOn());
    }
}
