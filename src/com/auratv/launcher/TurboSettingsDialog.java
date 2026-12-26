package com.auratv.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Apple TV frosted-glass modal settings sheet for Stremio Turbo,
 * natively embedded inside ALLAN UI.
 */
public class TurboSettingsDialog {

    public interface OnStateChangedListener {
        void onTurboStateChanged();
        void onLaunchStremioRequested();
    }

    private final Activity activity;
    private final float density;
    private final OnStateChangedListener listener;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Dialog dialog;
    private TextView tvStatusPill;
    private TextView tvLiveInfo;
    private TextView tvFeedback;
    private Button btnAutoToggle;
    private TextView tvValConns;
    private TextView tvValSoft;
    private TextView tvValHard;
    private TextView tvValCache;
    private TextView tvValPreBuf;

    private int customConns;
    private int customSoftMBps;
    private int customHardMBps;
    private int customCacheGB;
    private int customPreBufMB;

    public TurboSettingsDialog(Activity activity, OnStateChangedListener listener) {
        this.activity = activity;
        this.density = activity.getResources().getDisplayMetrics().density;
        this.listener = listener;
        loadCurrentPrefs();
    }

    private void loadCurrentPrefs() {
        StremioTurboService.ensureDefaultsMigrated(activity);
        SharedPreferences sp = activity.getSharedPreferences(StremioTurboService.PREFS, Activity.MODE_PRIVATE);
        customConns = sp.getInt("conns", 140);
        customSoftMBps = (int) Math.max(4, sp.getLong("softBytes", 16L * 1048576L) / 1048576L);
        customHardMBps = (int) Math.max(10, sp.getLong("hardBytes", 80L * 1048576L) / 1048576L);
        customCacheGB = (int) (sp.getLong("cacheBytes", 8L * 1073741824L) / 1073741824L);
        customPreBufMB = sp.getInt("preBufferMB", 0);
    }

    public void show() {
        dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(buildContent());
        dialog.setOnDismissListener(d -> {
            executor.shutdownNow();
            if (listener != null) listener.onTurboStateChanged();
        });

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.argb(195, 5, 7, 13)));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.65f);
        }

        dialog.show();
        refreshLiveStatus();
    }

    private View buildContent() {
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER);
        outer.setPadding(dp(44), dp(24), dp(44), dp(24));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(26), dp(22), dp(26), dp(22));
        sheet.setBackground(makeGlassSheetBg());

        // === HEADER ===
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleWrap = new LinearLayout(activity);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        titleWrap.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(activity);
        tvTitle.setText("⚡ Stremio Turbo  •  Configuracion de Velocidad");
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleWrap.addView(tvTitle);

        TextView tvSub = new TextView(activity);
        tvSub.setText("Integrado en ALLAN UI — aplica los limites automaticamente cada vez que abris Stremio");
        tvSub.setTextColor(Color.parseColor("#8E9CB5"));
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        titleWrap.addView(tvSub);

        header.addView(titleWrap);

        tvStatusPill = new TextView(activity);
        tvStatusPill.setText("Consultando...");
        tvStatusPill.setTextColor(Color.parseColor("#CBD5E1"));
        tvStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvStatusPill.setPadding(dp(12), dp(5), dp(12), dp(5));
        tvStatusPill.setBackground(makeRounded(Color.argb(60, 255, 255, 255), Color.argb(70, 255, 255, 255), dp(16)));
        header.addView(tvStatusPill);

        Button btnClose = makeButton("✕ Cerrar", Color.argb(45, 255, 255, 255), Color.argb(60, 255, 255, 255), false);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.leftMargin = dp(10);
        btnClose.setLayoutParams(closeLp);
        btnClose.setOnClickListener(v -> dialog.dismiss());
        header.addView(btnClose);

        sheet.addView(header);

        // Feedback banner
        tvFeedback = new TextView(activity);
        tvFeedback.setVisibility(View.GONE);
        tvFeedback.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvFeedback.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fbLp.topMargin = dp(10);
        tvFeedback.setLayoutParams(fbLp);
        sheet.addView(tvFeedback);

        // Auto-Turbo master switch bar
        btnAutoToggle = makeButton("", Color.parseColor("#132D22"), Color.parseColor("#2ECC71"), true);
        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        autoLp.topMargin = dp(12);
        btnAutoToggle.setLayoutParams(autoLp);
        btnAutoToggle.setOnClickListener(v -> toggleAutoTurbo());
        updateAutoToggleUI();
        sheet.addView(btnAutoToggle);

        // === TWO COLUMNS ===
        LinearLayout cols = new LinearLayout(activity);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        colLp.topMargin = dp(14);
        cols.setLayoutParams(colLp);

        // LEFT: Presets
        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.12f);
        leftLp.rightMargin = dp(14);
        left.setLayoutParams(leftLp);

        left.addView(makeSectionTitle("PERFILES CALIBRADOS"));

        Button bFast = makePresetBtn(
                "⚡ 4K Estable LATAM/Internacional (Predeterminado)",
                "140 hilos  •  80 MB/s  •  Cache 8 GB  •  Timeouts 20s/8s (sin soltar seeders)",
                Color.parseColor("#132B21"), Color.parseColor("#2ECC71")
        );
        bFast.setOnClickListener(v -> applyPreset("4K Estable", 140, 16, 80, 12, 20000, 8000, 8, 0));
        left.addView(bFast);

        Button bXgimi = makePresetBtn(
                "🛡 XGIMI / 2GB RAM Equilibrado",
                "100 hilos  •  60 MB/s  •  Cache 5 GB  •  Timeouts 20s/8s",
                Color.parseColor("#162336"), Color.parseColor("#00D2FF")
        );
        bXgimi.setOnClickListener(v -> applyPreset("XGIMI Equilibrado", 100, 12, 60, 10, 20000, 8000, 5, 0));
        left.addView(bXgimi);

        Button bGentle = makePresetBtn(
                "🌊 Suave / Anti-cortes (Router sensible)",
                "75 hilos  •  40 MB/s  •  Cache 5 GB  •  Ultra estable",
                Color.parseColor("#1C1F33"), Color.parseColor("#7B5BF2")
        );
        bGentle.setOnClickListener(v -> applyPreset("Suave", 75, 8, 40, 8, 20000, 8000, 5, 0));
        left.addView(bGentle);

        Button bDef = makePresetBtn(
                "↩ Restaurar Default Original de Stremio",
                "55 hilos  •  Soft 2.5 MB/s  •  Cache 2 GB  •  Pre-Buffer OFF",
                Color.parseColor("#161A26"), Color.parseColor("#334155")
        );
        bDef.setOnClickListener(v -> applyPresetRaw("Default Original", 55, 2621440L, 3670016L, 5, 20000, 4000, 2L * 1073741824L, 0));
        left.addView(bDef);

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = dp(4);
        actionRow.setLayoutParams(actLp);

        Button bOpen = makeButton("▶ Abrir Stremio", Color.parseColor("#168049"), Color.parseColor("#2ECC71"), true);
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        openLp.rightMargin = dp(8);
        bOpen.setLayoutParams(openLp);
        bOpen.setOnClickListener(v -> {
            dialog.dismiss();
            if (listener != null) listener.onLaunchStremioRequested();
        });
        actionRow.addView(bOpen);

        Button bClearCache = makeButton("🧹 Borrar cache", Color.parseColor("#1C2233"), Color.parseColor("#475569"), false);
        bClearCache.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bClearCache.setOnClickListener(v -> {
            try {
                Intent info = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                info.setData(Uri.parse("package:com.stremio.one"));
                info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(info);
            } catch (Exception ignored) {}
        });
        actionRow.addView(bClearCache);

        left.addView(actionRow);

        cols.addView(left);

        // RIGHT: Live Status + Fine Manual Tuning
        LinearLayout right = new LinearLayout(activity);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.88f));

        right.addView(makeSectionTitle("ESTADO ACTUAL EN STREMIO"));

        tvLiveInfo = new TextView(activity);
        tvLiveInfo.setText("Consultando servidor interno...");
        tvLiveInfo.setTextColor(Color.parseColor("#D8E2F2"));
        tvLiveInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvLiveInfo.setLineSpacing(dp(3), 1f);
        tvLiveInfo.setPadding(dp(12), dp(10), dp(12), dp(10));
        tvLiveInfo.setBackground(makeRounded(Color.argb(120, 10, 14, 24), Color.argb(38, 255, 255, 255), dp(12)));
        right.addView(tvLiveInfo);

        TextView tMan = makeSectionTitle("AJUSTE MANUAL FINO");
        LinearLayout.LayoutParams tmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tmLp.topMargin = dp(12);
        tMan.setLayoutParams(tmLp);
        right.addView(tMan);

        LinearLayout manBox = new LinearLayout(activity);
        manBox.setOrientation(LinearLayout.VERTICAL);
        manBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        manBox.setBackground(makeRounded(Color.argb(120, 10, 14, 24), Color.argb(38, 255, 255, 255), dp(12)));

        tvValConns = new TextView(activity);
        manBox.addView(makeStepper("Conexiones", tvValConns,
                () -> { customConns = Math.max(40, customConns - 15); updateStepperLabels(); },
                () -> { customConns = Math.min(200, customConns + 15); updateStepperLabels(); }));

        tvValSoft = new TextView(activity);
        manBox.addView(makeStepper("Soft Limit", tvValSoft,
                () -> { customSoftMBps = Math.max(4, customSoftMBps - 4); updateStepperLabels(); },
                () -> { customSoftMBps = Math.min(40, customSoftMBps + 4); updateStepperLabels(); }));

        tvValHard = new TextView(activity);
        manBox.addView(makeStepper("Tope Hard", tvValHard,
                () -> { customHardMBps = Math.max(10, customHardMBps - 10); updateStepperLabels(); },
                () -> { customHardMBps = Math.min(120, customHardMBps + 10); updateStepperLabels(); }));

        tvValCache = new TextView(activity);
        manBox.addView(makeStepper("Cache disco", tvValCache,
                () -> { customCacheGB = prevCache(customCacheGB); updateStepperLabels(); },
                () -> { customCacheGB = nextCache(customCacheGB); updateStepperLabels(); }));

        tvValPreBuf = new TextView(activity);
        manBox.addView(makeStepper("Pre-Buffer", tvValPreBuf,
                () -> { customPreBufMB = prevPreBuf(customPreBufMB); updateStepperLabels(); },
                () -> { customPreBufMB = nextPreBuf(customPreBufMB); updateStepperLabels(); }));

        updateStepperLabels();

        Button bApplyMan = makeButton("Guardar y Aplicar Manual", Color.parseColor("#4F46E5"), Color.parseColor("#818CF8"), false);
        LinearLayout.LayoutParams amLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        amLp.topMargin = dp(8);
        bApplyMan.setLayoutParams(amLp);
        bApplyMan.setOnClickListener(v -> applyPreset(
                "Manual (" + customConns + "h)",
                customConns, customSoftMBps, customHardMBps, 12, 20000, 8000, customCacheGB, customPreBufMB));
        manBox.addView(bApplyMan);

        right.addView(manBox);
        cols.addView(right);

        sheet.addView(cols);
        scroll.addView(sheet);
        outer.addView(scroll);

        bFast.requestFocus();
        return outer;
    }

    private void toggleAutoTurbo() {
        boolean next = !StremioTurboService.isAutoTurboEnabled(activity);
        StremioTurboService.setAutoTurboEnabled(activity, next);
        if (!next && StremioTurboService.isRunning) {
            StremioTurboService.stop(activity);
        }
        updateAutoToggleUI();
        showFeedback(next, next
                ? "Auto-Turbo ACTIVADO: cada vez que abras Stremio desde ALLAN UI se acelera solo."
                : "Auto-Turbo DESACTIVADO: Stremio se abrira con su configuracion normal.");
    }

    private void updateAutoToggleUI() {
        boolean on = StremioTurboService.isAutoTurboEnabled(activity);
        if (on) {
            btnAutoToggle.setText("●  Auto-Turbo al abrir Stremio: ACTIVADO   (Pulsa OK para desactivar)");
            btnAutoToggle.setBackground(makeFocusable(Color.parseColor("#132D22"), Color.parseColor("#2ECC71"), dp(10)));
        } else {
            btnAutoToggle.setText("○  Auto-Turbo al abrir Stremio: DESACTIVADO   (Pulsa OK para activar)");
            btnAutoToggle.setBackground(makeFocusable(Color.parseColor("#1C202E"), Color.parseColor("#475569"), dp(10)));
        }
    }

    private int nextCache(int cur) {
        if (cur < 2) return 2;
        if (cur < 5) return 5;
        if (cur < 8) return 8;
        return 10;
    }

    private int prevCache(int cur) {
        if (cur > 8) return 8;
        if (cur > 5) return 5;
        if (cur > 2) return 2;
        return 0;
    }

    private int nextPreBuf(int cur) {
        if (cur < 100) return 100;
        if (cur < 150) return 150;
        return 300;
    }

    private int prevPreBuf(int cur) {
        if (cur > 150) return 150;
        if (cur > 100) return 100;
        return 0;
    }

    private void updateStepperLabels() {
        tvValConns.setText(String.valueOf(customConns));
        tvValSoft.setText(customSoftMBps + " MB/s");
        tvValHard.setText(customHardMBps + " MB/s");
        tvValCache.setText(customCacheGB + " GB");
        tvValPreBuf.setText(customPreBufMB == 0 ? "OFF" : "+" + customPreBufMB + " MB");
    }

    private void applyPreset(String label, int conns, int softMBps, int hardMBps, int minPeers, int hsMs, int reqMs, int cacheGB, int preBufMB) {
        customConns = conns;
        customSoftMBps = softMBps;
        customHardMBps = hardMBps;
        customCacheGB = cacheGB;
        customPreBufMB = preBufMB;
        updateStepperLabels();
        applyPresetRaw(label, conns, softMBps * 1048576L, hardMBps * 1048576L, minPeers, hsMs, reqMs, cacheGB * 1073741824L, preBufMB);
    }

    private void applyPresetRaw(String label, int conns, long softBytes, long hardBytes, int minPeers, int hsMs, int reqMs, long cacheBytes, int preBufMB) {
        StremioTurboService.saveProfile(activity, label, conns, softBytes, hardBytes, minPeers, hsMs, reqMs, cacheBytes, preBufMB);
        showFeedback(true, "Guardando perfil '" + label + "'...");

        executor.execute(() -> {
            try {
                StremioTurboClient.Snapshot snap = StremioTurboClient.applySettings(
                        conns, softBytes, hardBytes, minPeers, hsMs, reqMs, cacheBytes);
                StremioTurboClient.LiveStats live = StremioTurboClient.fetchLiveStats();
                mainHandler.post(() -> {
                    renderLive(snap, live);
                    showFeedback(true, "✓ Perfil '" + label + "' aplicado (" + snap.btMaxConnections
                            + " hilos • Cache " + snap.cacheStr()
                            + " • Pre-Buffer " + (preBufMB == 0 ? "OFF" : "+" + preBufMB + " MB") + ").");
                    Toast.makeText(activity, "⚡ Stremio Turbo: " + label, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception offline) {
                mainHandler.post(() -> showFeedback(true,
                        "✓ Perfil '" + label + "' guardado (Cache " + (cacheBytes / 1073741824L)
                                + " GB • Pre-Buffer " + (preBufMB == 0 ? "OFF" : "+" + preBufMB + " MB")
                                + "). Se aplicara al abrir Stremio."));
            }
        });
    }

    private void refreshLiveStatus() {
        executor.execute(() -> {
            try {
                StremioTurboClient.Snapshot snap = StremioTurboClient.fetchSettings();
                StremioTurboClient.LiveStats live = StremioTurboClient.fetchLiveStats();
                mainHandler.post(() -> renderLive(snap, live));
            } catch (Exception e) {
                SharedPreferences sp = activity.getSharedPreferences(StremioTurboService.PREFS, Activity.MODE_PRIVATE);
                String savedLabel = sp.getString("label", "4K Archivos Grandes");
                int savedConns = sp.getInt("conns", 120);
                mainHandler.post(() -> {
                    tvStatusPill.setText("● Listo (Stremio en espera)");
                    tvStatusPill.setTextColor(Color.parseColor("#FFD166"));
                    tvLiveInfo.setText(
                            "• Perfil guardado: " + savedLabel + " (" + savedConns + " hilos)\n" +
                            "• Guardian: " + (StremioTurboService.isRunning ? "Activo" : "En espera") + "\n" +
                            "• Al abrir Stremio desde ALLAN UI se aplica automaticamente."
                    );
                });
            }
        });
    }

    private void renderLive(StremioTurboClient.Snapshot snap, StremioTurboClient.LiveStats live) {
        tvStatusPill.setText("● Stremio activo" + (snap.serverVersion.isEmpty() ? "" : " v" + snap.serverVersion));
        tvStatusPill.setTextColor(Color.parseColor("#8FF0B7"));

        StringBuilder sb = new StringBuilder();
        sb.append("• Conexiones max: ").append(snap.btMaxConnections).append("  (Timeouts ")
                .append(snap.btHandshakeTimeout / 1000).append("s/").append(snap.btRequestTimeout / 1000).append("s)\n");
        sb.append("• Soft / Hard: ").append(snap.softStr()).append(" / ").append(snap.hardStr()).append("\n");
        sb.append("• Cache disco: ").append(snap.cacheStr()).append("  •  ").append(StremioTurboService.prefetchStatus);
        if (live != null && live.activeTorrents > 0) {
            sb.append(String.format("\n• En vivo: %.2f MB/s (%d peers / %d activos)",
                    live.downloadMBps, live.connectedPeers, live.unchokedPeers));
            if (live.primaryStream != null && live.primaryStream.bufferedAheadBytes > 0) {
                sb.append(" • Colchon +").append(live.primaryStream.bufferedAheadBytes / 1048576L).append(" MB");
            }
        }
        tvLiveInfo.setText(sb.toString());
    }

    private void showFeedback(boolean ok, String text) {
        tvFeedback.setVisibility(View.VISIBLE);
        tvFeedback.setText(text);
        tvFeedback.setTextColor(Color.parseColor(ok ? "#8FF0B7" : "#FFD166"));
        tvFeedback.setBackground(makeRounded(
                Color.parseColor(ok ? "#122B20" : "#2B2212"),
                Color.parseColor(ok ? "#2ECC71" : "#F39C12"),
                dp(10)
        ));
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#8D99B2"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tv.setLetterSpacing(0.16f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout makeStepper(String label, TextView valView, Runnable onMinus, Runnable onPlus) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);

        TextView tvLbl = new TextView(activity);
        tvLbl.setText(label);
        tvLbl.setTextColor(Color.parseColor("#9BA7BE"));
        tvLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvLbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvLbl);

        Button bM = makeMiniBtn("−");
        bM.setOnClickListener(v -> onMinus.run());
        row.addView(bM);

        valView.setTextColor(Color.WHITE);
        valView.setTypeface(Typeface.DEFAULT_BOLD);
        valView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        valView.setGravity(Gravity.CENTER);
        valView.setMinWidth(dp(64));
        row.addView(valView);

        Button bP = makeMiniBtn("+");
        bP.setOnClickListener(v -> onPlus.run());
        row.addView(bP);

        return row;
    }

    private Button makeMiniBtn(String text) {
        Button b = new Button(activity);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        b.setMinimumWidth(dp(34));
        b.setMinimumHeight(dp(30));
        b.setBackground(makeFocusable(Color.parseColor("#1B2336"), Color.parseColor("#334155"), dp(8)));
        return b;
    }

    private Button makePresetBtn(String title, String sub, int bgColor, int borderColor) {
        Button b = new Button(activity);
        b.setText(title + "\n" + sub);
        b.setAllCaps(false);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setLineSpacing(dp(2), 1f);
        b.setPadding(dp(14), dp(9), dp(14), dp(9));
        b.setFocusable(true);
        b.setBackground(makeFocusable(bgColor, borderColor, dp(11)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private Button makeButton(String text, int bgColor, int borderColor, boolean bold) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setPadding(dp(14), dp(9), dp(14), dp(9));
        b.setFocusable(true);
        b.setBackground(makeFocusable(bgColor, borderColor, dp(10)));
        return b;
    }

    private StateListDrawable makeFocusable(int normalFill, int normalStroke, int rad) {
        StateListDrawable sld = new StateListDrawable();
        GradientDrawable focused = makeRounded(Color.parseColor("#2A3B5C"), Color.WHITE, rad, dp(2) + 1);
        GradientDrawable normal = makeRounded(normalFill, normalStroke, rad, Math.max(1, dp(1)));
        sld.addState(new int[] { android.R.attr.state_focused }, focused);
        sld.addState(new int[] { android.R.attr.state_pressed }, focused);
        sld.addState(new int[] {}, normal);
        return sld;
    }

    private GradientDrawable makeGlassSheetBg() {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] { Color.argb(242, 20, 26, 40), Color.argb(248, 10, 13, 22) }
        );
        gd.setCornerRadius(dp(22));
        gd.setStroke(Math.max(1, dp(1)), Color.argb(65, 255, 255, 255));
        return gd;
    }

    private GradientDrawable makeRounded(int fill, int stroke, int rad) {
        return makeRounded(fill, stroke, rad, Math.max(1, dp(1)));
    }

    private GradientDrawable makeRounded(int fill, int stroke, int rad, int strokeW) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(rad);
        gd.setStroke(strokeW, stroke);
        return gd;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
