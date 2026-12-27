package io.rustics.gram;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

/** Channel IDs survive language changes and switches between Lite and Calls. */
@android.annotation.TargetApi(26)
enum AlertChannel {
    MESSAGES("local_messages", R.string.ui_messages),
    QUIET("local_messages_quiet", R.string.ui_silent_messages),
    CONNECTION("connection", R.string.ui_connecting_to_telegram_2),
    PLAYBACK("playback", R.string.ui_music),
    CALLS("voice_calls", R.string.ui_voice_calls),
    INCOMING("incoming_voice_calls", R.string.ui_incoming_calls);

    final String id;
    private final int title;

    AlertChannel(String id, int title) {
        this.id = id;
        this.title = title;
    }

    NotificationChannel create(int importance) {
        return new NotificationChannel(id, Texts.get(title), importance);
    }

    static void renameExisting(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        try {
            // Reuse the system's copy, including the user's importance and sound.
            // Never enable an unused channel just to translate its name.
            AlertChannel[] kinds = values();
            for (NotificationChannel saved : manager.getNotificationChannels()) {
                for (AlertChannel kind : kinds) {
                    if (!kind.id.equals(saved.getId())) continue;
                    String name = Texts.get(kind.title);
                    if (!android.text.TextUtils.equals(name, saved.getName())) {
                        saved.setName(name);
                        manager.createNotificationChannel(saved);
                    }
                    break;
                }
            }
        } catch (RuntimeException unavailable) {
            // Notification service failure must not block startup or a language change.
        }
    }
}
