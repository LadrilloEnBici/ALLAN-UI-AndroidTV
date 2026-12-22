package com.auratv.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Integrated anti-reset Stremio Turbo watchdog inside ALLAN UI.
 * Launches automatically when opening Stremio from ALLAN UI and stops cleanly
 * after 20 min of inactivity so RAM stays free.
 */
public class StremioTurboService extends Service {

    public static final String PREFS = "allan_turbo_prefs";
    public static final String ACTION_START = "com.auratv.launcher.TURBO_START";
    public static final String ACTION_STOP = "com.auratv.launcher.TURBO_STOP";

    private static final String CHANNEL_ID = "allan_stremio_turbo";
    private static final int NOTIF_ID = 11471;
    private static final long CHECK_INTERVAL_MS = 8000L;
    private static final long MAX_OFFLINE_MS = 20L * 60L * 1000L;

    public static volatile boolean isRunning = false;
    public static volatile int reapplyCount = 0;

    private final AtomicBoolean workerActive = new AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Thread workerThread;

    public static boolean isAutoTurboEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("auto_turbo", true);
    }

    public static void setAutoTurboEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("auto_turbo", enabled).apply();
    }

    public static void saveProfile(
            Context ctx,
            String label,
            int conns,
            long softBytes,
            long hardBytes,
            int minPeers,
            int handshakeMs,
            int requestMs,
            long cacheBytes
    ) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("label", label)
                .putInt("conns", conns)
                .putLong("softBytes", softBytes)
                .putLong("hardBytes", hardBytes)
                .putInt("minPeers", minPeers)
                .putInt("handshakeMs", handshakeMs)
                .putInt("requestMs", requestMs)
                .putLong("cacheBytes", cacheBytes)
                .apply();
    }

    public static void start(Context ctx) {
        Intent svc = new Intent(ctx, StremioTurboService.class);
        svc.setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(svc);
        } else {
            ctx.startService(svc);
        }
    }

    public static void stop(Context ctx) {
        Intent svc = new Intent(ctx, StremioTurboService.class);
        svc.setAction(ACTION_STOP);
        ctx.startService(svc);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopGuard();
            return START_NOT_STICKY;
        }

        startAsForeground();
        isRunning = true;

        if (workerActive.compareAndSet(false, true)) {
            workerThread = new Thread(this::guardLoop, "AllanTurboGuard");
            workerThread.setDaemon(true);
            workerThread.start();
        }
        return START_STICKY;
    }

    private void startAsForeground() {
        try {
            Notification.Builder builder;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) {
                    NotificationChannel ch = new NotificationChannel(
                            CHANNEL_ID,
                            "ALLAN UI — Stremio Turbo",
                            NotificationManager.IMPORTANCE_MIN
                    );
                    ch.setShowBadge(false);
                    nm.createNotificationChannel(ch);
                }
                builder = new Notification.Builder(this, CHANNEL_ID);
            } else {
                builder = new Notification.Builder(this);
            }

            Notification notif = builder
                    .setContentTitle("ALLAN UI • Stremio Turbo")
                    .setContentText("Optimizacion P2P activa")
                    .setSmallIcon(R.drawable.ic_launcher)
                    .setOngoing(true)
                    .build();

            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Throwable ignored) {}
    }

    private void guardLoop() {
        long lastSeenOnlineMs = System.currentTimeMillis();
        boolean notifiedFirstApply = false;

        while (workerActive.get()) {
            try {
                SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                int conns = sp.getInt("conns", 90);
                long soft = sp.getLong("softBytes", 12L * 1048576L);
                long hard = sp.getLong("hardBytes", 60L * 1048576L);
                int minPeers = sp.getInt("minPeers", 8);
                int handshake = sp.getInt("handshakeMs", 12000);
                int reqTimeout = sp.getInt("requestMs", 3000);
                long cache = sp.getLong("cacheBytes", 2L * 1073741824L);
                String label = sp.getString("label", "XGIMI Optimo");

                try {
                    StremioTurboClient.Snapshot cur = StremioTurboClient.fetchSettings();
                    lastSeenOnlineMs = System.currentTimeMillis();

                    if (!cur.matches(conns, soft, hard)) {
                        StremioTurboClient.Snapshot verified = StremioTurboClient.applySettings(
                                conns, soft, hard, minPeers, handshake, reqTimeout, cache);
                        reapplyCount++;
                        if (!notifiedFirstApply) {
                            notifiedFirstApply = true;
                            final String msg = "⚡ ALLAN Turbo (" + label + "): "
                                    + verified.btMaxConnections + " hilos • " + verified.hardStr();
                            mainHandler.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
                        }
                    } else if (!notifiedFirstApply) {
                        notifiedFirstApply = true;
                    }
                } catch (Exception offline) {
                    if (System.currentTimeMillis() - lastSeenOnlineMs > MAX_OFFLINE_MS) {
                        stopGuard();
                        return;
                    }
                }

                Thread.sleep(notifiedFirstApply ? CHECK_INTERVAL_MS : 1400L);
            } catch (InterruptedException ie) {
                break;
            }
        }
    }

    private void stopGuard() {
        workerActive.set(false);
        isRunning = false;
        if (workerThread != null) workerThread.interrupt();
        try {
            stopForeground(true);
        } catch (Throwable ignored) {}
        stopSelf();
    }

    @Override
    public void onDestroy() {
        workerActive.set(false);
        isRunning = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
