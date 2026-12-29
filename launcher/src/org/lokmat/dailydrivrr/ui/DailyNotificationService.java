package org.lokmat.dailydrivrr.ui;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class DailyNotificationService extends NotificationListenerService {

    public static class NotifItem {
        public final String key;
        public final String pkg;
        public final String title;
        public final String text;
        public final long postTime;

        public NotifItem(String key, String pkg, String title, String text, long postTime) {
            this.key = key;
            this.pkg = pkg;
            this.title = title;
            this.text = text;
            this.postTime = postTime;
        }
    }

    public interface Listener {
        void onNotificationsChanged(List<NotifItem> items);
    }

    private static volatile DailyNotificationService instance;
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final List<NotifItem> cache = new ArrayList<>();

    public static void addListener(Listener l) {
        listeners.addIfAbsent(l);
        l.onNotificationsChanged(getSnapshot());
    }

    public static void removeListener(Listener l) {
        listeners.remove(l);
    }

    public static List<NotifItem> getSnapshot() {
        synchronized (cache) {
            return new ArrayList<>(cache);
        }
    }

    public static void dismiss(String key) {
        DailyNotificationService svc = instance;
        if (svc != null && key != null) {
            try { svc.cancelNotification(key); } catch (Exception ignored) {}
        }
    }

    public static boolean isConnected() {
        return instance != null;
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        refresh();
    }

    @Override
    public void onListenerDisconnected() {
        instance = null;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        refresh();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        refresh();
    }

    private void refresh() {
        List<NotifItem> next = new ArrayList<>();
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    Notification n = sbn.getNotification();
                    if (n == null) continue;
                    Bundle ex = n.extras;
                    String title = ex != null ? String.valueOf(ex.getCharSequence(Notification.EXTRA_TITLE, "")) : "";
                    String text = ex != null ? String.valueOf(ex.getCharSequence(Notification.EXTRA_TEXT, "")) : "";
                    if (title.isEmpty() && text.isEmpty()) continue;
                    next.add(new NotifItem(sbn.getKey(), sbn.getPackageName(), title, text, sbn.getPostTime()));
                }
            }
        } catch (Exception ignored) {}

        synchronized (cache) {
            cache.clear();
            cache.addAll(next);
        }
        List<NotifItem> snap = getSnapshot();
        for (Listener l : listeners) {
            l.onNotificationsChanged(snap);
        }
    }
}
