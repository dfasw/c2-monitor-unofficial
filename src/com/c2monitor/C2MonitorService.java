package com.c2monitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import java.util.Locale;

/** 前台保活服务：通知栏常驻显示功率/电压/电流/协议档位，锁屏或切后台时减少被系统回收。 */
public final class C2MonitorService extends Service {
    private static final String CHANNEL_ID = "c2_monitor_keepalive_v2";
    private static final int NOTIF_ID = 20261;

    private static volatile boolean running = false;
    private static volatile String pviLine = "功率 -- · 电压 -- · 电流 --";
    private static volatile String gearLine = "协议档位：--";
    private static volatile long lastNotifyAt = 0;

    public static void start(Context ctx, float pwr, float volt, float amp, String protocol, String gear) {
        setValues(pwr, volt, amp, protocol, gear);
        try {
            Intent i = new Intent(ctx, C2MonitorService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) {}
    }

    public static void update(Context ctx, float pwr, float volt, float amp, String protocol, String gear) {
        setValues(pwr, volt, amp, protocol, gear);
        if (!running) return;
        long now = System.currentTimeMillis();
        if (now - lastNotifyAt < 500) return;
        lastNotifyAt = now;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification(ctx));
        } catch (Throwable ignored) {}
    }

    public static void stop(Context ctx) {
        running = false;
        try { ctx.stopService(new Intent(ctx, C2MonitorService.class)); } catch (Exception ignored) {}
    }

    private static void setValues(float pwr, float volt, float amp, String protocol, String gear) {
        pviLine = String.format(Locale.US, "功率 %.2fW · 电压 %.2fV · 电流 %.2fA", pwr, volt, amp);
        String p = protocol == null ? "" : protocol.trim();
        String g = gear == null ? "" : gear.trim();
        if (p.startsWith("---")) p = "";
        if (g.startsWith("---")) g = "";
        if (p.isEmpty() && g.isEmpty()) gearLine = "协议档位：--";
        else if (g.isEmpty()) gearLine = "协议档位：" + p;
        else gearLine = "协议档位：" + p + " · " + g;
    }

    @Override public void onCreate() {
        super.onCreate();
        running = true;
        ensureChannel(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = buildNotification(this);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable t) {
            try { startForeground(NOTIF_ID, n); } catch (Throwable ignored) {}
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "C2 监测保活", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("后台保持 C2 连接与记录，并显示实时功率、电压、电流和协议档位");
            ch.setShowBadge(false);
            ch.enableLights(false);
            ch.enableVibration(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
    }

    private static Notification buildNotification(Context ctx) {
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(ctx, 0, open, piFlags);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(ctx, CHANNEL_ID);
        else b = new Notification.Builder(ctx);
        b.setSmallIcon(R.drawable.ic_stat_c2)
                .setContentTitle("C2 监测中")
                .setContentText(pviLine)
                .setStyle(new Notification.BigTextStyle().bigText(pviLine + "\n" + gearLine))
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE);
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_DEFAULT);
        return b.build();
    }
}
