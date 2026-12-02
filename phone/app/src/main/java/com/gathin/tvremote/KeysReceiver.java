package com.gathin.tvremote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.view.KeyEvent;

/** The notification's buttons: play/pause and volume on the lock screen, without opening the app. */
public final class KeysReceiver extends BroadcastReceiver {
    private static final String CHANNEL = "controls";
    private static final int ID = 1;

    @Override
    public void onReceive(Context context, Intent intent) {
        int code = intent.getIntExtra("key", 0);
        if (code == 0) {
            context.getSystemService(NotificationManager.class).cancel(ID);
            return;
        }
        PendingResult pending = goAsync();
        AtvRemote remote = AtvRemote.get(context);
        remote.tap(code);
        remote.then(pending::finish);
    }

    static void show(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                context.getString(R.string.controls_channel), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_remote)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2))
                .addAction(action(context, "Vol −", KeyEvent.KEYCODE_VOLUME_DOWN))
                .addAction(action(context, "⏯", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                .addAction(action(context, "Vol +", KeyEvent.KEYCODE_VOLUME_UP))
                .addAction(action(context, "Mute", KeyEvent.KEYCODE_VOLUME_MUTE))
                .addAction(action(context, "Close", 0))
                .build();
        manager.notify(ID, n);
    }

    static void hide(Context context) {
        context.getSystemService(NotificationManager.class).cancel(ID);
    }

    private static Notification.Action action(Context context, String title, int code) {
        Intent intent = new Intent(context, KeysReceiver.class).putExtra("key", code);
        PendingIntent pi = PendingIntent.getBroadcast(context, code, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int icon = code == KeyEvent.KEYCODE_VOLUME_DOWN ? R.drawable.ic_vol_down
                : code == KeyEvent.KEYCODE_VOLUME_UP ? R.drawable.ic_vol_up
                : code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ? R.drawable.ic_play_pause
                : code == KeyEvent.KEYCODE_VOLUME_MUTE ? R.drawable.ic_mute : R.drawable.ic_close;
        return new Notification.Action.Builder(Icon.createWithResource(context, icon), title, pi).build();
    }
}
