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
 * Integrated anti-reset Stremio Turbo watchdog inside ALLAN UI (v2.5):
 * - Uses international-P2P-safe timeouts (handshake 20s / request 8s) so good European/US
 *   seeders are NEVER prematurely dropped!
 * - Keeps 140 connections, 12 minPeersForStable, 16 MB/s soft / 80 MB/s hard, 8 GB cache.
 * - Optional Disk Pre-Buffer (OFF by default to prevent selection leaks in enginefs; when
 *   enabled, strictly targets the verified priority>=1 episode and only runs when enginefs
 *   contiguous ahead buffer < 64 MB).
 */
public class StremioTurboService extends Service {

    public static final String PREFS = "allan_turbo_prefs";
    public static final String ACTION_START = "com.auratv.launcher.TURBO_START";
    public static final String ACTION_STOP = "com.auratv.launcher.TURBO_STOP";

    private static final String CHANNEL_ID = "allan_stremio_turbo";
    private static final int NOTIF_ID = 11471;
    private static final long CHECK_INTERVAL_MS = 10000L;
    private static final long MAX_OFFLINE_MS = 20L * 60L * 1000L;
    private static final long PREFETCH_CHUNK_BYTES = 4L * 1024L * 1024L; // 4 MB clean slice

    public static volatile boolean isRunning = false;
    public static volatile int reapplyCount = 0;
    public static volatile long prefetchedMB = 0;
    public static volatile String prefetchStatus = "Nativo (enginefs)";

    private final AtomicBoolean workerActive = new AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Thread guardThread;
    private Thread prefetchThread;

    public static void ensureDefaultsMigrated(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
        if (sp.getInt("turboSchemaVersion", 1) < 3) {
            sp.edit()
                    .putInt("turboSchemaVersion", 3)
                    .putString("label", "4K Estable (LATAM/Internacional)")
                    .putInt("conns", 140)
                    .putLong("softBytes", 16L * 1048576L)
                    .putLong("hardBytes", 80L * 1048576L)
                    .putInt("minPeers", 12)
                    .putInt("handshakeMs", 20000)
                    .putInt("requestMs", 8000)
                    .putLong("cacheBytes", 8L * 1073741824L)
                    .putInt("preBufferMB", 0) // Let enginefs manage priority=1 cleanly without selection leaks
                    .apply();
        }
    }

    public static boolean isAutoTurboEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("auto_turbo", true);
    }

    public static void setAutoTurboEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("auto_turbo", enabled).apply();
    }

    public static int getPreBufferMB(Context ctx) {
        ensureDefaultsMigrated(ctx);
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getInt("preBufferMB", 0);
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
                .putInt("turboSchemaVersion", 3)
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
        ensureDefaultsMigrated(this);
        long lastSeenOnlineMs = System.currentTimeMillis();
        boolean notifiedFirstApply = false;

        while (workerActive.get()) {
            try {
                SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                int conns = sp.getInt("conns", 140);
                long soft = sp.getLong("softBytes", 16L * 1048576L);
                long hard = sp.getLong("hardBytes", 80L * 1048576L);
                int minPeers = sp.getInt("minPeers", 12);
                int handshake = sp.getInt("handshakeMs", 20000);
                int reqTimeout = sp.getInt("requestMs", 8000);
                long cache = sp.getLong("cacheBytes", 8L * 1073741824L);
                String label = sp.getString("label", "4K Estable");

                try {
                    StremioTurboClient.Snapshot cur = StremioTurboClient.fetchSettings();
                    lastSeenOnlineMs = System.currentTimeMillis();

                    if (!cur.matches(conns, soft, hard, minPeers, handshake, reqTimeout, cache)) {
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

                Thread.sleep(notifiedFirstApply ? CHECK_INTERVAL_MS : 1500L);
            } catch (InterruptedException ie) {
                break;
            }
        }
    }

    private void prefetchLoop() {
        final byte[] scratchBuf = new byte[32 * 1024];
        String trackedKey = "";
        long prefetchCursor = 0L;
        long bytesWarmed = 0L;

        while (workerActive.get()) {
            try {
                SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                int preBufMB = sp.getInt("preBufferMB", 0);
                long cacheBytes = sp.getLong("cacheBytes", 8L * 1073741824L);

                if (preBufMB <= 0 || cacheBytes < 1073741824L) {
                    prefetchStatus = "Nativo (enginefs)";
                    Thread.sleep(6000L);
                    continue;
                }

                long maxAheadBytes = Math.min(preBufMB * 1048576L, cacheBytes / 4L);
                StremioTurboClient.LiveStats live = StremioTurboClient.fetchLiveStats();
                StremioTurboClient.ActiveStream stream = live.primaryStream;

                // STRICT: only prefetch if exact active episode fileIdx was verified via priority>=1!
                if (stream == null || stream.fileIdx < 0 || stream.streamLen < 80L * 1048576L) {
                    trackedKey = "";
                    prefetchCursor = 0L;
                    bytesWarmed = 0L;
                    prefetchedMB = 0L;
                    prefetchStatus = "En espera";
                    Thread.sleep(4000L);
                    continue;
                }

                // If enginefs already has >= 80 MB contiguous ahead of playback, DO NOT interfere!
                if (stream.bufferedAheadBytes >= 80L * 1048576L) {
                    prefetchStatus = "Colchon nativo OK (+" + (stream.bufferedAheadBytes / 1048576L) + " MB)";
                    Thread.sleep(4000L);
                    continue;
                }

                // Yield 100% bandwidth if swarm is struggling or starting up
                if (stream.unchoked < 3 || stream.downloadMBps < 2.2) {
                    prefetchStatus = "Priorizando reproductor";
                    Thread.sleep(3000L);
                    continue;
                }

                String key = stream.infoHash + ":" + stream.fileIdx;
                long baseByte = Math.max(0L, stream.activePlayByte + stream.bufferedAheadBytes);
                if (!key.equals(trackedKey) || baseByte > prefetchCursor) {
                    trackedKey = key;
                    bytesWarmed = 0L;
                    prefetchedMB = 0L;
                    prefetchCursor = Math.min(stream.streamLen - 1, baseByte);
                }

                long horizon = Math.min(stream.streamLen - 1, stream.activePlayByte + maxAheadBytes);
                if (prefetchCursor >= horizon) {
                    prefetchStatus = "Colchon listo (+" + (maxAheadBytes / 1048576L) + " MB)";
                    Thread.sleep(3500L);
                    continue;
                }

                long rangeEnd = Math.min(horizon, prefetchCursor + PREFETCH_CHUNK_BYTES - 1);
                prefetchStatus = "Pre-cargando ep." + (stream.fileIdx + 1) + " (+" + prefetchedMB + " MB)";
                long read = StremioTurboClient.warmDiskRange(
                        stream.infoHash, stream.fileIdx, prefetchCursor, rangeEnd, scratchBuf);
                if (read > 0) {
                    prefetchCursor += read;
                    bytesWarmed += read;
                    prefetchedMB = bytesWarmed / 1048576L;
                }
                Thread.sleep(1000L);
            } catch (InterruptedException ie) {
                break;
            } catch (Exception err) {
                prefetchStatus = "En espera";
                try {
                    Thread.sleep(3500L);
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
