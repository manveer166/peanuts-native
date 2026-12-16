package dev.peanuts.watch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.util.Log;

import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.WearableListenerService;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * A game with a companion started on the phone while the watch app is closed: "Companion ready", which opens the app (Android does not let a service open
 * an activity itself). Taken away when the game ends, or when the app opens.
 */
public final class WatchListener extends WearableListenerService {
    private static final String TAG = "peanuts-watch";
    static final int READY_ID = 1;
    private static final String CHANNEL = "companion";

    @Override public void onMessageReceived(MessageEvent e) {
        if (!WatchProto.STATE.equals(e.getPath()) || e.getData() == null) return;
        ByteBuffer b = ByteBuffer.wrap(e.getData());
        byte state;
        String name;
        try {
            if (b.getInt() != WatchProto.VERSION) return;
            state = b.get();
            b.get();   // answer
            byte[] n = new byte[b.remaining()];
            b.get(n);
            name = new String(n, StandardCharsets.UTF_8);
        } catch (BufferUnderflowException x) { return; }
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (state == WatchProto.STATE_ENDED) { nm.cancel(READY_ID); return; }
        if (state != WatchProto.STATE_PLAYING || WatchActivity.visible) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, WatchActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.ready_title))
                .setContentText(getString(R.string.ready_text, name.isEmpty() ? getString(R.string.app_name) : name))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .build();
        try { nm.notify(READY_ID, n); } catch (SecurityException x) { Log.i(TAG, "no permission to notify: " + x); }
    }
}
