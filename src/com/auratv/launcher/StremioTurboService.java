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
 * Integrated anti-reset Stremio Turbo watchdog + Smart Disk Pre-Buffer inside ALLAN UI.
 *
 * 1) Keeps Stremio's BitTorrent profile & 5-10 GB disk cache locked against resets.
 * 2) Runs a gentle, non-competing disk pre-fetcher (+100/+150/+300 MB ahead) using a
 *    reused 32 KB buffer (0 MB extra RAM) so stremio-server caches big-file pieces on
 *    internal storage ahead of ExoPlayer.
 */
public class StremioTurboService extends Service {

    public static final String PREFS = "allan_turbo_prefs";
    public static final String ACTION_START = "com.auratv.launcher.TURBO_START";
    public static final String ACTION_STOP = "com.auratv.launcher.TURBO_STOP";

    private static final String CHANNEL_ID = "allan_stremio_turbo";
    private static final int NOTIF_ID = 11471;
    private static final long CHECK_INTERVAL_MS = 8000L;
    private static final long MAX_OFFLINE_MS = 20L * 60L * 1000L;
    private static final long PREFETCH_CHUNK_BYTES = 2L * 1024L * 1024L; // 2 MB gentle slices

    public static volatile boolean isRunning = false;
    public static volatile int reapplyCount = 0;
    public static volatile long prefetchedMB = 0;
    public static volatile String prefetchStatus = "En espera";

    private final AtomicBoolean workerActive = new AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Thread guardThread;
    private Thread prefetchThread;

    public static boolean isAutoTurboEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("auto_turbo", true);
    }

    public static void setAutoTurboEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("auto_turbo", enabled).apply();
    }

    public static void ensureDefaultsMigrated(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
        if (sp.getInt("turboSchemaVersion", 1) < 2) {
            sp.edit()
                    .putInt("turboSchemaVersion", 2)
                    .putString("label", "4K Archivos Grandes")
                    .putInt("conns", 120)
                    .putLong("softBytes", 18L * 1048576L)
                    .putLong("hardBytes", 80L * 1048576L)
                    .putInt("minPeers", 10)
                    .putInt("handshakeMs", 12000)
                    .putInt("requestMs", 3000)
                    .putLong("cacheBytes", 8L * 1073741824L)
                    .putInt("preBufferMB", 300)
                    .apply();
        }
    }

    public static int getPreBufferMB(Context ctx) {
        ensureDefaultsMigrated(ctx);
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getInt("preBufferMB", 300);
    }

    public static void setPreBufferMB(Context ctx, int mb) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("preBufferMB", mb).apply();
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
            long cacheBytes,
            int preBufferMB
    ) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt("turboSchemaVersion", 2)
                .putString("label", label)
                .putInt("conns", conns)
                .putLong("softBytes", softBytes)
                .putLong("hardBytes", hardBytes)
                .putInt("minPeers", minPeers)
                .putInt("handshakeMs", handshakeMs)
                .putInt("requestMs", requestMs)
                .putLong("cacheBytes", cacheBytes)
                .putInt("preBufferMB", preBufferMB)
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
            guardThread = new Thread(this::guardLoop, "AllanTurboGuard");
            guardThread.setDaemon(true);
            guardThread.start();

            prefetchThread = new Thread(this::prefetchLoop, "AllanDiskPreBuffer");
            prefetchThread.setDaemon(true);
            prefetchThread.start();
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
                    .setContentText("Optimizacion P2P y Pre-Buffer en disco activos")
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
        ensureDefaultsMigrated(this);
        long lastSeenOnlineMs = System.currentTimeMillis();
        boolean notifiedFirstApply = false;

        while (workerActive.get()) {
            try {
                SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                int conns = sp.getInt("conns", 120);
                long soft = sp.getLong("softBytes", 18L * 1048576L);
                long hard = sp.getLong("hardBytes", 80L * 1048576L);
                int minPeers = sp.getInt("minPeers", 10);
                int handshake = sp.getInt("handshakeMs", 12000);
                int reqTimeout = sp.getInt("requestMs", 3000);
                long cache = sp.getLong("cacheBytes", 8L * 1073741824L);
                String label = sp.getString("label", "4K Archivos Grandes");

                try {
                    StremioTurboClient.Snapshot cur = StremioTurboClient.fetchSettings();
                    lastSeenOnlineMs = System.currentTimeMillis();

                    if (!cur.matches(conns, soft, hard, cache)) {
                        StremioTurboClient.Snapshot verified = StremioTurboClient.applySettings(
                                conns, soft, hard, minPeers, handshake, reqTimeout, cache);
                        reapplyCount++;
                        if (!notifiedFirstApply) {
                            notifiedFirstApply = true;
                            final String msg = "⚡ ALLAN Turbo (" + label + "): "
                                    + verified.btMaxConnections + " hilos • Cache " + verified.cacheStr();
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

    private void prefetchLoop() {
        // Single reusable 32 KB buffer -> zero heap pressure on 1.7 GB RAM devices
        final byte[] scratchBuf = new byte[32 * 1024];
        String trackedKey = "";
        long prefetchCursor = 0L;
        long bytesWarmedThisStream = 0L;

        while (workerActive.get()) {
            try {
                SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                int preBufMB = sp.getInt("preBufferMB", 300);
                long cacheBytes = sp.getLong("cacheBytes", 8L * 1073741824L);

                if (preBufMB <= 0 || cacheBytes < 1073741824L) {
                    prefetchStatus = "Desactivado";
                    Thread.sleep(5000L);
                    continue;
                }

                // Never prefetch more than 1/3 of disk cache so active pieces are never evicted
                long maxAheadBytes = Math.min(preBufMB * 1048576L, cacheBytes / 3L);

                StremioTurboClient.LiveStats live = StremioTurboClient.fetchLiveStats();
                StremioTurboClient.ActiveStream stream = live.primaryStream;

                if (stream == null || stream.infoHash.isEmpty() || stream.streamLen < 60L * 1048576L) {
                    trackedKey = "";
                    prefetchCursor = 0L;
                    bytesWarmedThisStream = 0L;
                    prefetchedMB = 0L;
                    prefetchStatus = "En espera de reproduccion";
                    Thread.sleep(3500L);
                    continue;
                }

                // Wait until ExoPlayer has initial startup buffer & healthy peers so we never compete on startup!
                if (stream.peers < 3 || stream.downloaded < 16L * 1048576L) {
                    prefetchStatus = "Cediendo prioridad inicial a Stremio";
                    Thread.sleep(2500L);
                    continue;
                }

                // If swarm speed is currently struggling (<1.8 MB/s), yield 100% bandwidth to ExoPlayer
                if (stream.downloadMBps > 0.05 && stream.downloadMBps < 1.8) {
                    prefetchStatus = "Pausado (priorizando reproductor)";
                    Thread.sleep(2200L);
                    continue;
                }

                String key = stream.infoHash + ":" + stream.fileIdx;
                long estBase = Math.max(stream.downloaded, Math.round(stream.streamProgress * stream.streamLen));
                if (estBase > stream.streamLen) estBase = stream.streamLen;

                if (!key.equals(trackedKey)) {
                    trackedKey = key;
                    bytesWarmedThisStream = 0L;
                    prefetchedMB = 0L;
                    // Start 24 MB ahead of initial playback position
                    prefetchCursor = Math.min(stream.streamLen - 1, Math.max(24L * 1048576L, estBase));
                }

                // If playback jumped forward past our cursor, catch up cleanly
                if (estBase > prefetchCursor) {
                    prefetchCursor = estBase;
                }

                long horizon = Math.min(stream.streamLen - 1, estBase + maxAheadBytes);
                if (prefetchCursor >= horizon || prefetchCursor >= stream.streamLen - 1) {
                    prefetchStatus = "Colchon listo (+" + (maxAheadBytes / 1048576L) + " MB en disco)";
                    Thread.sleep(2500L);
                    continue;
                }

                long rangeEnd = Math.min(horizon, prefetchCursor + PREFETCH_CHUNK_BYTES - 1);
                if (rangeEnd >= prefetchCursor) {
                    prefetchStatus = "Pre-cargando disco (+" + prefetchedMB + " MB)";
                    long read = StremioTurboClient.warmDiskRange(
                            stream.infoHash, stream.fileIdx, prefetchCursor, rangeEnd, scratchBuf);
                    if (read > 0) {
                        prefetchCursor += read;
                        bytesWarmedThisStream += read;
                        prefetchedMB = bytesWarmedThisStream / 1048576L;
                    }
                    // Gentle pacing between 2 MB slices so ExoPlayer stays silky smooth
                    Thread.sleep(380L);
                } else {
                    Thread.sleep(2000L);
                }
            } catch (InterruptedException ie) {
                break;
            } catch (Exception err) {
                prefetchStatus = "En espera";
                try {
                    Thread.sleep(3000L);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }
    }

    private void stopGuard() {
        workerActive.set(false);
        isRunning = false;
        if (guardThread != null) guardThread.interrupt();
        if (prefetchThread != null) prefetchThread.interrupt();
        try {
            stopForeground(true);
        } catch (Throwable ignored) {}
        stopSelf();
    }

    @Override
    public void onDestroy() {
        workerActive.set(false);
        isRunning = false;
        if (guardThread != null) guardThread.interrupt();
        if (prefetchThread != null) prefetchThread.interrupt();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
