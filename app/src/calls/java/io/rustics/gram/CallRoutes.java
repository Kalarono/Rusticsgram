package io.rustics.gram;

import android.annotation.TargetApi;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/** Communication routing for one call. Invoke methods on the main thread. */
final class CallRoutes {
    static final class Route {
        final int id;
        final int type;

        Route(int id, int type) {
            this.id = id;
            this.type = type;
        }
    }

    private static final int AUTO = 0;
    private static final int LEGACY_SPEAKER = 1;

    private final AudioManager audio;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean started;
    private boolean closed;
    private boolean deviceCallbackRegistered;
    private Modern modern;
    private int selected;
    private boolean ownsModern;
    private boolean ownsLegacy;
    private boolean previousSpeaker;
    private boolean appliedSpeaker;

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { update(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { update(); }
    };

    CallRoutes(AudioManager audio, Runnable changed) {
        this.audio = audio;
        this.changed = changed;
    }

    void start() {
        if (started || closed) return;
        started = true;
        if (audio == null) return;
        try {
            audio.registerAudioDeviceCallback(devices, main);
            deviceCallbackRegistered = true;
        } catch (RuntimeException ignored) {
            // Device notifications may be unavailable on some implementations.
        }
        if (Build.VERSION.SDK_INT >= 31) {
            modern = new Modern();
            modern.register();
        }
    }

    List<Route> options() {
        List<Route> routes = new ArrayList<>();
        routes.add(new Route(AUTO, AudioDeviceInfo.TYPE_UNKNOWN));
        if (audio == null || closed) return routes;
        if (Build.VERSION.SDK_INT >= 31) {
            List<AudioDeviceInfo> available = available();
            if (available != null) {
                for (AudioDeviceInfo device : available) {
                    if (device == null || !device.isSink() || device.getId() <= 0) continue;
                    boolean duplicate = false;
                    for (Route route : routes) {
                        if (route.id == device.getId()) { duplicate = true; break; }
                    }
                    if (!duplicate) routes.add(new Route(device.getId(), device.getType()));
                }
            }
        } else {
            routes.add(new Route(LEGACY_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER));
        }
        return routes;
    }

    int selectedId() {
        if (closed || selected == AUTO) return AUTO;
        if (Build.VERSION.SDK_INT >= 31) {
            List<AudioDeviceInfo> available = available();
            if (available == null || find(available, selected) == null) return AUTO;
            // A successful request can be overridden without unplugging the
            // device. Show the route Android is actually using for this call.
            try {
                AudioDeviceInfo actual = audio.getCommunicationDevice();
                if (actual == null || find(available, actual.getId()) == null) return AUTO;
                return actual.getId();
            } catch (RuntimeException ignored) {
                return AUTO;
            }
        } else {
            try {
                if (!audio.isSpeakerphoneOn()) return AUTO;
            } catch (RuntimeException ignored) {
                return AUTO;
            }
        }
        return selected;
    }

    boolean select(int id) {
        if (!started || closed || audio == null || id < 0) return false;
        if (Build.VERSION.SDK_INT >= 31) {
            if (id == AUTO) {
                if (ownsModern) {
                    try {
                        audio.clearCommunicationDevice();
                    } catch (RuntimeException ignored) {
                        return false;
                    }
                    ownsModern = false;
                }
            } else {
                List<AudioDeviceInfo> available = available();
                AudioDeviceInfo device = available == null ? null : find(available, id);
                if (device == null) return false;
                try {
                    if (!audio.setCommunicationDevice(device)) return false;
                } catch (RuntimeException ignored) {
                    return false;
                }
                ownsModern = true;
            }
        } else {
            if (id != AUTO && id != LEGACY_SPEAKER) return false;
            boolean desired = id == LEGACY_SPEAKER;
            try {
                boolean current = audio.isSpeakerphoneOn();
                if (current != desired) {
                    audio.setSpeakerphoneOn(desired);
                    if (!ownsLegacy) previousSpeaker = current;
                    ownsLegacy = true;
                    appliedSpeaker = desired;
                }
            } catch (RuntimeException ignored) {
                return false;
            }
        }
        if (selected != id) {
            selected = id;
            notifyChanged();
        }
        return true;
    }

    @androidx.annotation.RequiresApi(31)
    private List<AudioDeviceInfo> available() {
        try {
            return audio.getAvailableCommunicationDevices();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static AudioDeviceInfo find(List<AudioDeviceInfo> devices, int id) {
        for (AudioDeviceInfo device : devices) {
            if (device != null && device.isSink() && device.getId() == id) return device;
        }
        return null;
    }

    private void update() {
        if (!started || closed) return;
        if (Build.VERSION.SDK_INT >= 31 && selected != AUTO) {
            List<AudioDeviceInfo> available = available();
            if (available != null && find(available, selected) == null) {
                selected = AUTO;
                if (ownsModern) {
                    try {
                        audio.clearCommunicationDevice();
                        ownsModern = false;
                    } catch (RuntimeException ignored) {
                        // Retain ownership so close can retry.
                    }
                }
            }
        }
        notifyChanged();
    }

    private void notifyChanged() {
        if (started && !closed && changed != null) changed.run();
    }

    @SuppressWarnings("deprecation")
    void close() {
        if (closed) return;
        closed = true;
        if (audio == null) return;
        if (deviceCallbackRegistered) {
            try { audio.unregisterAudioDeviceCallback(devices); }
            catch (RuntimeException ignored) { }
            deviceCallbackRegistered = false;
        }
        if (Build.VERSION.SDK_INT >= 31) {
            if (modern != null) modern.unregister();
            if (ownsModern) {
                try { audio.clearCommunicationDevice(); }
                catch (RuntimeException ignored) { }
                ownsModern = false;
            }
        } else if (ownsLegacy) {
            try {
                if (audio.isSpeakerphoneOn() == appliedSpeaker && appliedSpeaker != previousSpeaker) {
                    audio.setSpeakerphoneOn(previousSpeaker);
                }
            } catch (RuntimeException ignored) { }
            ownsLegacy = false;
        }
        selected = AUTO;
    }

    @TargetApi(31)
    private final class Modern {
        private boolean registered;
        private final AudioManager.OnCommunicationDeviceChangedListener listener = device -> update();

        void register() {
            try {
                audio.addOnCommunicationDeviceChangedListener(command -> main.post(command), listener);
                registered = true;
            } catch (RuntimeException ignored) { }
        }

        void unregister() {
            if (!registered) return;
            try { audio.removeOnCommunicationDeviceChangedListener(listener); }
            catch (RuntimeException ignored) { }
            registered = false;
        }
    }
}
