package com.auratv.launcher;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class HomeActivity extends Activity {

    private static final String PREFS = "aura_tv_prefs";
    private static final String KEY_THEME = "theme_mode";
    private static final long SLIDE_INTERVAL_MS = 7500L;

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("EEEE, d 'de' MMMM", new Locale("es", "ES"));

    private SharedPreferences prefs;
    private float density;

    // Core canvas & top controls
    private AmbientBackdropView backdropView;
    private Button btnInputPill;
    private Button btnTurboPill;
    private Button btnThemePill;
    private Button btnSettingsPill;

    // Left Bento Card: Clock + Live Weather
    private TextView tvClock;
    private TextView tvDate;
    private TextView tvWeatherGlyph;
    private TextView tvWeatherTemp;
    private TextView tvWeatherCond;
    private TextView tvWeatherCity;
    private TextView tvSysMeta;

    // Right Bento Card: Live Shows & Releases Carousel
    private FrameLayout slideCard;
    private View slideFocusRing;
    private ImageView slideBackdropImg;
    private TextView slideBadge;
    private TextView slideTitle;
    private TextView slideMeta;
    private TextView slideDesc;
    private TextView slideHint;
    private LinearLayout slideDotsRow;

    // App Rows
    private HorizontalScrollView favScroll;
    private LinearLayout favRow;
    private HorizontalScrollView allScroll;
    private LinearLayout allRow;
    private TextView tvAllHeader;

    private final List<TvAppCard> favCards = new ArrayList<>();
    private final List<TvAppCard> otherCards = new ArrayList<>();
    private List<LiveFeedService.ShowSlide> slides = new ArrayList<>();
    private int currentSlideIdx = 0;

    private AppCatalog.AppItem currentFocusedItem;
    private TvAppCard firstFavoriteCard;

    private final Runnable clockTicker = new Runnable() {
        @Override
        public void run() {
            updateClockAndTelemetry();
            mainHandler.postDelayed(this, 15000L);
        }
    };

    private final Runnable slideTicker = new Runnable() {
        @Override
        public void run() {
            if (!slides.isEmpty()) {
                showSlide((currentSlideIdx + 1) % slides.size(), true);
            }
            mainHandler.postDelayed(this, SLIDE_INTERVAL_MS);
        }
    };

    private final Runnable weatherTicker = new Runnable() {
        @Override
        public void run() {
            fetchWeatherAsync();
            mainHandler.postDelayed(this, 30L * 60L * 1000L);
        }
    };

    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            reloadAppsAsync(false);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        setContentView(buildScene());

        int savedTheme = prefs.getInt(KEY_THEME, AmbientBackdropView.THEME_OBSIDIAN_AURA);
        backdropView.setThemeMode(savedTheme);
        updateThemeButtonLabel();
        updateTurboButtonLabel();

        // Render cached weather immediately on cold start
        renderWeather(LiveFeedService.loadCachedWeather(this));

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addDataScheme("package");
        registerReceiver(pkgReceiver, filter);

        reloadAppsAsync(true);
        fetchSlidesAsync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        backdropView.startAmbientMotion();
        updateTurboButtonLabel();
        if (slides.isEmpty()) {
            fetchSlidesAsync();
        }

        mainHandler.removeCallbacks(clockTicker);
        mainHandler.post(clockTicker);

        mainHandler.removeCallbacks(weatherTicker);
        mainHandler.post(weatherTicker);

        mainHandler.removeCallbacks(slideTicker);
        mainHandler.postDelayed(slideTicker, SLIDE_INTERVAL_MS);
    }

    @Override
    protected void onPause() {
        super.onPause();
        backdropView.pauseAmbientMotion();
        mainHandler.removeCallbacks(clockTicker);
        mainHandler.removeCallbacks(slideTicker);
        mainHandler.removeCallbacks(weatherTicker);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN && !slides.isEmpty()) {
            // Free cached backdrop bitmaps while Stremio/apps are playing so 1.7 GB RAM stays free
            slideBackdropImg.setImageDrawable(null);
            for (LiveFeedService.ShowSlide s : slides) {
                if (s.backdropBitmap != null && !s.backdropBitmap.isRecycled()) {
                    s.backdropBitmap.recycle();
                    s.backdropBitmap = null;
                }
            }
            slides = new ArrayList<>();
        }
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(pkgReceiver);
        } catch (Exception ignored) {}
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (firstFavoriteCard != null) {
            firstFavoriteCard.requestFocus();
            smoothCenterCard(favScroll, firstFavoriteCard);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU && currentFocusedItem != null) {
            showAppOptionsDialog(currentFocusedItem);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private View buildScene() {
        FrameLayout rootFrame = new FrameLayout(this);
        rootFrame.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        backdropView = new AmbientBackdropView(this);
        backdropView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rootFrame.addView(backdropView);

        ScrollView pageScroll = new ScrollView(this);
        pageScroll.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageScroll.setFillViewport(true);
        pageScroll.setVerticalScrollBarEnabled(false);
        pageScroll.setClipChildren(false);
        pageScroll.setClipToPadding(false);

        LinearLayout canvas = new LinearLayout(this);
        canvas.setOrientation(LinearLayout.VERTICAL);
        canvas.setClipChildren(false);
        canvas.setClipToPadding(false);
        canvas.setPadding(dp(42), dp(20), dp(42), dp(26));
        pageScroll.addView(canvas);

        canvas.addView(buildTopBar());
        canvas.addView(buildTopBentoRow());

        // Row 1: FAVORITOS
        canvas.addView(makeRowHeader("FAVORITOS", dp(16)));
        favScroll = makeHorizontalRowScroll();
        favRow = makeHorizontalRowContainer();
        favScroll.addView(favRow);
        canvas.addView(favScroll);

        // Row 2: TODAS LAS APLICACIONES
        tvAllHeader = makeRowHeader("TODAS LAS APLICACIONES", dp(8));
        canvas.addView(tvAllHeader);
        allScroll = makeHorizontalRowScroll();
        allRow = makeHorizontalRowContainer();
        allScroll.addView(allRow);
        canvas.addView(allScroll);

        rootFrame.addView(pageScroll);
        return rootFrame;
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        bar.setLayoutParams(lp);

        TextView brand = new TextView(this);
        brand.setText("ALLAN UI");
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        brand.setLetterSpacing(0.28f);
        brand.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        brand.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(brand);

        btnInputPill = makeGlassPill("⎆ Input");
        btnInputPill.setId(View.generateViewId());
        btnInputPill.setOnClickListener(v -> openInputsSelector());
        bar.addView(btnInputPill);

        btnTurboPill = makeGlassPill("⚡ Turbo • ON");
        btnTurboPill.setId(View.generateViewId());
        btnTurboPill.setOnClickListener(v -> openTurboSettingsModal());
        bar.addView(btnTurboPill);

        btnThemePill = makeGlassPill("◐ Glass Frost");
        btnThemePill.setId(View.generateViewId());
        btnThemePill.setOnClickListener(v -> cycleTheme());
        bar.addView(btnThemePill);

        btnSettingsPill = makeGlassPill("⚙ Ajustes");
        btnSettingsPill.setId(View.generateViewId());
        btnSettingsPill.setOnClickListener(v -> openSystemSettings());
        bar.addView(btnSettingsPill);

        // Explicit horizontal wiring for top pills
        btnInputPill.setNextFocusLeftId(btnInputPill.getId());
        btnInputPill.setNextFocusRightId(btnTurboPill.getId());
        btnTurboPill.setNextFocusLeftId(btnInputPill.getId());
        btnTurboPill.setNextFocusRightId(btnThemePill.getId());
        btnThemePill.setNextFocusLeftId(btnTurboPill.getId());
        btnThemePill.setNextFocusRightId(btnSettingsPill.getId());
        btnSettingsPill.setNextFocusLeftId(btnThemePill.getId());
        btnSettingsPill.setNextFocusRightId(btnSettingsPill.getId());

        return bar;
    }

    private View buildTopBentoRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(192)));

        row.addView(buildWeatherClockCard());
        row.addView(buildShowsSlideCard());

        // Wire top bar down to slide card
        btnInputPill.setNextFocusDownId(slideCard.getId());
        btnTurboPill.setNextFocusDownId(slideCard.getId());
        btnThemePill.setNextFocusDownId(slideCard.getId());
        btnSettingsPill.setNextFocusDownId(slideCard.getId());
        slideCard.setNextFocusUpId(btnInputPill.getId());

        return row;
    }

    private View buildWeatherClockCard() {
        int rad = dp(18);
        FrameLayout card = new FrameLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.35f);
        lp.rightMargin = dp(14);
        card.setLayoutParams(lp);
        card.setElevation(dp(6));
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), rad);
            }
        });
        card.setClipToOutline(true);

        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] { Color.argb(150, 26, 32, 48), Color.argb(175, 11, 15, 24) }
        );
        bg.setCornerRadius(rad);
        card.setBackground(bg);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(20), dp(16), dp(20), dp(14));
        inner.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Big crisp Apple TV Clock
        tvClock = new TextView(this);
        tvClock.setText("00:00");
        tvClock.setTextColor(Color.WHITE);
        tvClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 42);
        tvClock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        tvClock.setIncludeFontPadding(false);
        inner.addView(tvClock);

        tvDate = new TextView(this);
        tvDate.setText("");
        tvDate.setTextColor(Color.parseColor("#98A4BC"));
        tvDate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvDate.setSingleLine(true);
        tvDate.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = dp(2);
        tvDate.setLayoutParams(dLp);
        inner.addView(tvDate);

        // Hairline separator
        View divider = new View(this);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        divLp.topMargin = dp(12);
        divLp.bottomMargin = dp(10);
        divider.setLayoutParams(divLp);
        divider.setBackgroundColor(Color.argb(26, 255, 255, 255));
        inner.addView(divider);

        // Weather block
        LinearLayout wRow = new LinearLayout(this);
        wRow.setOrientation(LinearLayout.HORIZONTAL);
        wRow.setGravity(Gravity.CENTER_VERTICAL);
        wRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        tvWeatherGlyph = new TextView(this);
        tvWeatherGlyph.setText("⛅");
        tvWeatherGlyph.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        tvWeatherGlyph.setPadding(0, 0, dp(8), 0);
        wRow.addView(tvWeatherGlyph);

        tvWeatherTemp = new TextView(this);
        tvWeatherTemp.setText("--°");
        tvWeatherTemp.setTextColor(Color.WHITE);
        tvWeatherTemp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        tvWeatherTemp.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        tvWeatherTemp.setPadding(0, 0, dp(12), 0);
        wRow.addView(tvWeatherTemp);

        LinearLayout wDetails = new LinearLayout(this);
        wDetails.setOrientation(LinearLayout.VERTICAL);
        wDetails.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvWeatherCond = new TextView(this);
        tvWeatherCond.setText("Cargando clima...");
        tvWeatherCond.setTextColor(Color.parseColor("#E2E8F0"));
        tvWeatherCond.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvWeatherCond.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvWeatherCond.setSingleLine(true);
        tvWeatherCond.setEllipsize(TextUtils.TruncateAt.END);
        wDetails.addView(tvWeatherCond);

        tvWeatherCity = new TextView(this);
        tvWeatherCity.setText("Ubicacion automatica");
        tvWeatherCity.setTextColor(Color.parseColor("#8896B0"));
        tvWeatherCity.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tvWeatherCity.setSingleLine(true);
        tvWeatherCity.setEllipsize(TextUtils.TruncateAt.END);
        wDetails.addView(tvWeatherCity);

        wRow.addView(wDetails);
        inner.addView(wRow);

        // Subtle bottom hardware telemetry
        tvSysMeta = new TextView(this);
        tvSysMeta.setText("Wi-Fi  •  RAM libre");
        tvSysMeta.setTextColor(Color.parseColor("#66738D"));
        tvSysMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        tvSysMeta.setSingleLine(true);
        inner.addView(tvSysMeta);

        card.addView(inner);

        // Hairline glass border
        View border = new View(this);
        border.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        border.setBackground(makeBorderDrawable(rad, false));
        card.addView(border);

        return card;
    }

    private View buildShowsSlideCard() {
        int rad = dp(18);
        slideCard = new FrameLayout(this);
        slideCard.setId(View.generateViewId());
        slideCard.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.65f));
        slideCard.setFocusable(true);
        slideCard.setClickable(true);
        slideCard.setElevation(dp(6));
        slideCard.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), rad);
            }
        });
        slideCard.setClipToOutline(true);

        GradientDrawable fallbackBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] { Color.parseColor("#1B2236"), Color.parseColor("#0C101B") }
        );
        slideCard.setBackground(fallbackBg);

        // Full-bleed cinema show backdrop
        slideBackdropImg = new ImageView(this);
        slideBackdropImg.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        slideBackdropImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        slideCard.addView(slideBackdropImg);

        // Apple TV+ feathered dark vignette (left + bottom) for effortless readability
        View leftScrim = new View(this);
        leftScrim.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        leftScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {
                        Color.argb(230, 8, 11, 18),
                        Color.argb(175, 8, 11, 18),
                        Color.argb(65, 8, 11, 18),
                        Color.argb(20, 8, 11, 18)
                }
        ));
        slideCard.addView(leftScrim);

        View bottomScrim = new View(this);
        bottomScrim.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        bottomScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { Color.TRANSPARENT, Color.argb(40, 0, 0, 0), Color.argb(205, 5, 7, 13) }
        ));
        slideCard.addView(bottomScrim);

        // Editorial text overlay (bottom-left)
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.BOTTOM);
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        cLp.leftMargin = dp(22);
        cLp.rightMargin = dp(120);
        cLp.bottomMargin = dp(18);
        cLp.topMargin = dp(16);
        content.setLayoutParams(cLp);

        slideBadge = new TextView(this);
        slideBadge.setText("NOVEDADES EN STREMIO");
        slideBadge.setTextColor(Color.WHITE);
        slideBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        slideBadge.setLetterSpacing(0.15f);
        slideBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        slideBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        slideBadge.setBackground(makePillDrawable(Color.argb(170, 10, 14, 24), Color.argb(85, 255, 255, 255), dp(10)));
        slideBadge.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(slideBadge);

        slideTitle = new TextView(this);
        slideTitle.setText("Cargando estrenos y tendencias...");
        slideTitle.setTextColor(Color.WHITE);
        slideTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        slideTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        slideTitle.setMaxLines(2);
        slideTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(6);
        slideTitle.setLayoutParams(tLp);
        content.addView(slideTitle);

        slideMeta = new TextView(this);
        slideMeta.setText("Peliculas y series destacadas");
        slideMeta.setTextColor(Color.parseColor("#CBD5E1"));
        slideMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        slideMeta.setSingleLine(true);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = dp(3);
        slideMeta.setLayoutParams(mLp);
        content.addView(slideMeta);

        slideDesc = new TextView(this);
        slideDesc.setText("Sincronizando catalogo en vivo...");
        slideDesc.setTextColor(Color.parseColor("#9AA6BD"));
        slideDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        slideDesc.setMaxLines(2);
        slideDesc.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(4);
        slideDesc.setLayoutParams(descLp);
        content.addView(slideDesc);

        slideCard.addView(content);

        // Bottom-right Apple TV indicator dots + interactive hint
        LinearLayout rightFooter = new LinearLayout(this);
        rightFooter.setOrientation(LinearLayout.VERTICAL);
        rightFooter.setGravity(Gravity.END);
        FrameLayout.LayoutParams rfLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rfLp.gravity = Gravity.END | Gravity.BOTTOM;
        rfLp.rightMargin = dp(18);
        rfLp.bottomMargin = dp(16);
        rightFooter.setLayoutParams(rfLp);

        slideHint = new TextView(this);
        slideHint.setText("◀ ▶ Cambiar  •  OK Ver");
        slideHint.setTextColor(Color.argb(215, 255, 255, 255));
        slideHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        slideHint.setAlpha(0f);
        rightFooter.addView(slideHint);

        slideDotsRow = new LinearLayout(this);
        slideDotsRow.setOrientation(LinearLayout.HORIZONTAL);
        slideDotsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dotsLp.topMargin = dp(6);
        slideDotsRow.setLayoutParams(dotsLp);
        rightFooter.addView(slideDotsRow);

        slideCard.addView(rightFooter);

        // Specular focus border
        slideFocusRing = new View(this);
        slideFocusRing.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        slideFocusRing.setBackground(makeBorderDrawable(rad, false));
        slideCard.addView(slideFocusRing);

        slideCard.setOnFocusChangeListener((v, hasFocus) -> {
            slideFocusRing.setBackground(makeBorderDrawable(rad, hasFocus));
            slideCard.setZ(hasFocus ? dp(10) : 0f);
            slideCard.animate()
                    .scaleX(hasFocus ? 1.02f : 1.0f)
                    .scaleY(hasFocus ? 1.02f : 1.0f)
                    .setDuration(200)
                    .setInterpolator(hasFocus ? new OvershootInterpolator(1.1f) : new DecelerateInterpolator())
                    .start();
            slideHint.animate().alpha(hasFocus ? 1f : 0f).setDuration(180).start();
            if (hasFocus && !slides.isEmpty()) {
                backdropView.animateAccentColor(slides.get(currentSlideIdx).accentColor);
            }
        });

        // Left / Right while focused on the carousel steps slides manually!
        slideCard.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (slides.isEmpty()) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                stepSlide(1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                stepSlide(-1);
                return true;
            }
            return false;
        });

        slideCard.setNextFocusLeftId(slideCard.getId());
        slideCard.setNextFocusRightId(slideCard.getId());
        slideCard.setOnClickListener(v -> openCurrentSlide());
        return slideCard;
    }

    private void stepSlide(int delta) {
        if (slides.isEmpty()) return;
        int next = (currentSlideIdx + delta + slides.size()) % slides.size();
        showSlide(next, true);
        mainHandler.removeCallbacks(slideTicker);
        mainHandler.postDelayed(slideTicker, SLIDE_INTERVAL_MS);
    }

    private void showSlide(int index, boolean animate) {
        if (slides.isEmpty() || index < 0 || index >= slides.size()) return;
        currentSlideIdx = index;
        LiveFeedService.ShowSlide s = slides.get(index);

        slideBadge.setText(s.badge);
        slideTitle.setText(s.title);
        slideMeta.setText(s.metaLine);
        slideDesc.setText(s.subtitle);

        if (s.backdropBitmap != null) {
            slideBackdropImg.setImageBitmap(s.backdropBitmap);
        }

        if (slideCard.hasFocus() || currentFocusedItem == null) {
            backdropView.animateAccentColor(s.accentColor);
        }

        if (animate) {
            slideBackdropImg.setAlpha(0.35f);
            slideBackdropImg.animate().alpha(1f).setDuration(380).start();
            slideTitle.setAlpha(0.4f);
            slideTitle.setTranslationX(dp(8));
            slideTitle.animate().alpha(1f).translationX(0f).setDuration(240).start();
        }

        rebuildSlideDots();
    }

    private void rebuildSlideDots() {
        slideDotsRow.removeAllViews();
        int count = slides.size();
        for (int i = 0; i < count; i++) {
            View dot = new View(this);
            boolean active = (i == currentSlideIdx);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    active ? dp(18) : dp(6), dp(5));
            lp.leftMargin = dp(4);
            dot.setLayoutParams(lp);
            dot.setBackground(makePillDrawable(
                    active ? Color.WHITE : Color.argb(95, 255, 255, 255),
                    0,
                    dp(3)
            ));
            slideDotsRow.addView(dot);
        }
    }

    private void openCurrentSlide() {
        maybeEngageStremioTurbo("com.stremio.one");
        if (slides.isEmpty()) {
            launchPackageOrToast("com.stremio.one", "Stremio no instalado");
            return;
        }
        LiveFeedService.ShowSlide s = slides.get(currentSlideIdx);
        // Deep-link directly to that movie/series inside Stremio!
        if (s.id != null && !s.id.isEmpty()) {
            try {
                Intent deep = new Intent(Intent.ACTION_VIEW, Uri.parse("stremio:///detail/" + s.type + "/" + s.id));
                deep.setPackage("com.stremio.one");
                deep.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(deep);
                return;
            } catch (Exception ignored) {}
        }
        launchPackageOrToast(s.targetPackage, "No se pudo abrir Stremio");
    }

    private void fetchWeatherAsync() {
        executor.execute(() -> {
            LiveFeedService.WeatherData w = LiveFeedService.fetchLiveWeather(getApplicationContext());
            if (w != null && w.valid) {
                mainHandler.post(() -> renderWeather(w));
            }
        });
    }

    private void renderWeather(LiveFeedService.WeatherData w) {
        if (w == null || !w.valid) return;
        tvWeatherGlyph.setText(w.glyph);
        tvWeatherTemp.setText(w.tempC + "°");
        tvWeatherCond.setText(w.condition);
        StringBuilder cityLine = new StringBuilder(w.city);
        if (w.minC != Integer.MIN_VALUE && w.maxC != Integer.MIN_VALUE) {
            cityLine.append("  •  ").append(w.minC).append("° / ").append(w.maxC).append("°");
        }
        tvWeatherCity.setText(cityLine.toString());
    }

    private void fetchSlidesAsync() {
        executor.execute(() -> {
            List<LiveFeedService.ShowSlide> fetched = LiveFeedService.fetchFeaturedSlides();
            mainHandler.post(() -> {
                if (fetched != null && !fetched.isEmpty()) {
                    slides = fetched;
                    showSlide(0, true);
                } else {
                    slideBadge.setText("ALLAN UI  •  CINE");
                    slideTitle.setText("Tu cine en casa listo");
                    slideMeta.setText("Stremio  •  Plex  •  Crunchyroll");
                    slideDesc.setText("Pulsa OK para abrir Stremio directamente.");
                }
            });
        });
    }

    private TextView makeRowHeader(String text, int topMarginPx) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#8D99B2"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setLetterSpacing(0.18f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMarginPx;
        lp.bottomMargin = dp(2);
        lp.leftMargin = dp(8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private HorizontalScrollView makeHorizontalRowScroll() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setSmoothScrollingEnabled(true);
        hsv.setFocusable(false);
        hsv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        hsv.setClipChildren(false);
        hsv.setClipToPadding(false);
        hsv.setPadding(0, dp(2), dp(24), dp(4));
        return hsv;
    }

    private LinearLayout makeHorizontalRowContainer() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setFocusable(false);
        row.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Button makeGlassPill(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor("#D8E0EF"));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setPadding(dp(13), dp(5), dp(13), dp(5));
        b.setMinHeight(dp(30));
        b.setMinimumHeight(dp(30));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setFocusable(true);

        int rad = dp(16);
        StateListDrawable sld = new StateListDrawable();
        GradientDrawable focused = makePillDrawable(Color.argb(240, 255, 255, 255), Color.WHITE, rad);
        GradientDrawable normal = makePillDrawable(Color.argb(28, 255, 255, 255), Color.argb(38, 255, 255, 255), rad);
        sld.addState(new int[] { android.R.attr.state_focused }, focused);
        sld.addState(new int[] { android.R.attr.state_pressed }, focused);
        sld.addState(new int[] {}, normal);
        b.setBackground(sld);

        b.setOnFocusChangeListener((v, hasFocus) -> {
            b.setTextColor(hasFocus ? Color.parseColor("#0B0E17") : Color.parseColor("#D8E0EF"));
            b.animate()
                    .scaleX(hasFocus ? 1.07f : 1.0f)
                    .scaleY(hasFocus ? 1.07f : 1.0f)
                    .setDuration(170)
                    .setInterpolator(hasFocus ? new OvershootInterpolator(1.2f) : new DecelerateInterpolator())
                    .start();
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private GradientDrawable makePillDrawable(int fillColor, int strokeColor, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        if (strokeColor != 0) {
            gd.setStroke(Math.max(1, dp(1)), strokeColor);
        }
        return gd;
    }

    private GradientDrawable makeBorderDrawable(int radiusPx, boolean focused) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.TRANSPARENT);
        gd.setCornerRadius(radiusPx);
        if (focused) {
            gd.setStroke(dp(2) + 1, Color.argb(245, 255, 255, 255));
        } else {
            gd.setStroke(Math.max(1, dp(1)), Color.argb(32, 255, 255, 255));
        }
        return gd;
    }

    private void reloadAppsAsync(boolean requestInitialFocus) {
        executor.execute(() -> {
            List<AppCatalog.AppItem> loaded = AppCatalog.loadAllApps(getApplicationContext());
            mainHandler.post(() -> populateRows(loaded, requestInitialFocus));
        });
    }

    private void populateRows(List<AppCatalog.AppItem> loaded, boolean requestInitialFocus) {
        favRow.removeAllViews();
        allRow.removeAllViews();
        favCards.clear();
        otherCards.clear();
        firstFavoriteCard = null;

        List<AppCatalog.AppItem> favs = new ArrayList<>();
        List<AppCatalog.AppItem> others = new ArrayList<>();

        for (AppCatalog.AppItem item : loaded) {
            if (item.isFavorite) favs.add(item);
            else others.add(item);
        }

        if (favs.isEmpty() && !others.isEmpty()) {
            int take = Math.min(6, others.size());
            favs.addAll(others.subList(0, take));
            others = new ArrayList<>(others.subList(take, others.size()));
        }

        for (AppCatalog.AppItem item : favs) {
            TvAppCard card = createWiredCard(item, 174, 98, favScroll);
            if (firstFavoriteCard == null) firstFavoriteCard = card;
            favCards.add(card);
            favRow.addView(card);
        }

        if (others.isEmpty()) {
            tvAllHeader.setVisibility(View.GONE);
            allScroll.setVisibility(View.GONE);
        } else {
            tvAllHeader.setVisibility(View.VISIBLE);
            allScroll.setVisibility(View.VISIBLE);
            for (AppCatalog.AppItem item : others) {
                TvAppCard card = createWiredCard(item, 152, 86, allScroll);
                otherCards.add(card);
                allRow.addView(card);
            }
        }

        // Explicit, deterministic D-pad focus graph across EVERY card in BOTH rows!
        int firstFavId = !favCards.isEmpty() ? favCards.get(0).getId() : View.NO_ID;
        if (firstFavId != View.NO_ID) {
            slideCard.setNextFocusDownId(firstFavId);
        }

        wireRowFocusGraph(favCards, slideCard.getId(), otherCards, true);
        wireRowFocusGraph(otherCards, firstFavId, favCards, false);

        if (firstFavoriteCard != null) {
            backdropView.animateAccentColor(firstFavoriteCard.getItem().accentColor);
            if (requestInitialFocus) {
                firstFavoriteCard.requestFocus();
            }
        }
    }

    private void wireRowFocusGraph(
            List<TvAppCard> cards,
            int fallbackVerticalId,
            List<TvAppCard> verticalRow,
            boolean isDown
    ) {
        int n = cards.size();
        for (int i = 0; i < n; i++) {
            TvAppCard cur = cards.get(i);
            cur.setNextFocusLeftId(i > 0 ? cards.get(i - 1).getId() : cur.getId());
            cur.setNextFocusRightId(i < n - 1 ? cards.get(i + 1).getId() : cur.getId());
            if (isDown) {
                cur.setNextFocusUpId(fallbackVerticalId);
                if (!verticalRow.isEmpty()) {
                    cur.setNextFocusDownId(verticalRow.get(Math.min(i, verticalRow.size() - 1)).getId());
                }
            } else {
                if (!verticalRow.isEmpty()) {
                    cur.setNextFocusUpId(verticalRow.get(Math.min(i, verticalRow.size() - 1)).getId());
                } else if (fallbackVerticalId != View.NO_ID) {
                    cur.setNextFocusUpId(fallbackVerticalId);
                }
            }
        }
    }

    private TvAppCard createWiredCard(
            AppCatalog.AppItem item,
            int wDp,
            int hDp,
            HorizontalScrollView parentScroll
    ) {
        TvAppCard card = new TvAppCard(this, item, wDp, hDp);
        card.bindFocusHandler((c, focusedItem) -> {
            currentFocusedItem = focusedItem;
            backdropView.animateAccentColor(focusedItem.accentColor);
            smoothCenterCard(parentScroll, c);
        });
        card.setOnClickListener(v -> launchApp(item));
        card.setOnLongClickListener(v -> {
            showAppOptionsDialog(item);
            return true;
        });
        return card;
    }

    private void smoothCenterCard(HorizontalScrollView hsv, View card) {
        if (hsv == null || card == null) return;
        hsv.post(() -> {
            int scrollX = card.getLeft() - (hsv.getWidth() - card.getWidth()) / 2;
            hsv.smoothScrollTo(Math.max(0, scrollX), 0);
        });
    }

    private void launchApp(AppCatalog.AppItem item) {
        maybeEngageStremioTurbo(item.packageName);
        Intent intent = AppCatalog.getLaunchIntent(this, item.packageName);
        if (intent == null) {
            Toast.makeText(this, "No se pudo abrir " + item.label, Toast.LENGTH_SHORT).show();
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Error abriendo " + item.label, Toast.LENGTH_SHORT).show();
        }
    }

    private void maybeEngageStremioTurbo(String packageName) {
        if (packageName == null) return;
        boolean isStremio = packageName.equals("com.stremio.one")
                || packageName.equals("com.stremio.tv")
                || packageName.equals("com.stremio.beta");
        if (isStremio && StremioTurboService.isAutoTurboEnabled(this)) {
            StremioTurboService.start(this);
        }
    }

    private void openTurboSettingsModal() {
        new TurboSettingsDialog(this, new TurboSettingsDialog.OnStateChangedListener() {
            @Override
            public void onTurboStateChanged() {
                updateTurboButtonLabel();
            }

            @Override
            public void onLaunchStremioRequested() {
                maybeEngageStremioTurbo("com.stremio.one");
                launchPackageOrToast("com.stremio.one", "Stremio no instalado");
            }
        }).show();
    }

    private void updateTurboButtonLabel() {
        if (btnTurboPill == null) return;
        boolean on = StremioTurboService.isAutoTurboEnabled(this);
        btnTurboPill.setText(on ? "⚡ Turbo • ON" : "⚡ Turbo • OFF");
    }

    private void launchPackageOrToast(String pkg, String fallbackMsg) {
        Intent intent = AppCatalog.getLaunchIntent(this, pkg);
        if (intent == null) {
            Toast.makeText(this, fallbackMsg, Toast.LENGTH_SHORT).show();
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    private void openInputsSelector() {
        // 1. Primary: Official Android TV & XGIMI native Inputs switcher (com.xgimi.misckey/.MainActivity)
        try {
            Intent viewInputs = new Intent("com.android.tv.action.VIEW_INPUTS");
            viewInputs.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(viewInputs);
            return;
        } catch (Exception ignored) {}

        // 2. Fallback: Enumerate hardware HDMI inputs via TvInputManager
        try {
            TvInputManager tim = (TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
            if (tim != null) {
                List<TvInputInfo> hwInputs = new ArrayList<>();
                List<String> labels = new ArrayList<>();
                for (TvInputInfo info : tim.getTvInputList()) {
                    if (info.isPassthroughInput()) {
                        hwInputs.add(info);
                        CharSequence lbl = info.loadLabel(this);
                        labels.add(lbl != null && lbl.length() > 0 ? lbl.toString() : info.getId());
                    }
                }
                if (!hwInputs.isEmpty()) {
                    new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                            .setTitle("Entradas HDMI / Input")
                            .setItems(labels.toArray(new String[0]), (d, which) -> {
                                TvInputInfo chosen = hwInputs.get(which);
                                try {
                                    Uri uri = TvContract.buildChannelUriForPassthroughInput(chosen.getId());
                                    Intent tv = new Intent(Intent.ACTION_VIEW, uri);
                                    tv.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                    startActivity(tv);
                                } catch (Exception e) {
                                    Toast.makeText(this, "No se pudo cambiar a " + labels.get(which), Toast.LENGTH_SHORT).show();
                                }
                            })
                            .show();
                    return;
                }
            }
        } catch (Exception ignored) {}

        Toast.makeText(this, "No se encontraron entradas HDMI disponibles", Toast.LENGTH_SHORT).show();
    }

    private void openSystemSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "No se pudieron abrir los ajustes", Toast.LENGTH_SHORT).show();
        }
    }

    private void cycleTheme() {
        int next = (backdropView.getThemeMode() + 1) % AmbientBackdropView.THEME_NAMES.length;
        backdropView.setThemeMode(next);
        prefs.edit().putInt(KEY_THEME, next).apply();
        updateThemeButtonLabel();
        Toast.makeText(this, "Tema: " + AmbientBackdropView.THEME_NAMES[next], Toast.LENGTH_SHORT).show();
    }

    private void updateThemeButtonLabel() {
        if (btnThemePill != null) {
            btnThemePill.setText("◐ " + AmbientBackdropView.THEME_NAMES[backdropView.getThemeMode()]);
        }
    }

    private void showAppOptionsDialog(AppCatalog.AppItem item) {
        String favAction = item.isFavorite ? "★ Quitar de Favoritos" : "★ Fijar en Favoritos";
        String[] choices = new String[] {
                favAction,
                "ⓘ Información de la app (caché / desinstalar)",
                "Cancelar"
        };

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(item.label)
                .setItems(choices, (dialog, which) -> {
                    if (which == 0) {
                        boolean nowFav = AppCatalog.toggleFavorite(this, item.packageName);
                        Toast.makeText(this,
                                nowFav ? item.label + " fijada en Favoritos" : item.label + " quitada de Favoritos",
                                Toast.LENGTH_SHORT).show();
                        reloadAppsAsync(true);
                    } else if (which == 1) {
                        try {
                            Intent info = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                            info.setData(Uri.parse("package:" + item.packageName));
                            info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(info);
                        } catch (Exception ignored) {}
                    }
                })
                .show();
    }

    private void updateClockAndTelemetry() {
        Date now = new Date();
        tvClock.setText(timeFmt.format(now));
        String formattedDate = dateFmt.format(now);
        if (!formattedDate.isEmpty()) {
            formattedDate = formattedDate.substring(0, 1).toUpperCase(Locale.getDefault()) + formattedDate.substring(1);
        }
        tvDate.setText(formattedDate);

        StringBuilder meta = new StringBuilder();
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null && wi.getLinkSpeed() > 0) {
                    meta.append("Wi-Fi ").append(wi.getLinkSpeed()).append(" Mbps");
                } else {
                    meta.append("Red local");
                }
            }
        } catch (Exception e) {
            meta.append("XGIMI Cinema");
        }

        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long freeMB = mi.availMem / 1048576L;
                meta.append("  •  ").append(freeMB).append(" MB RAM libre");
            }
        } catch (Exception ignored) {}

        tvSysMeta.setText(meta.toString());
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
