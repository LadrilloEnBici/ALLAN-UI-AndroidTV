package com.auratv.launcher;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

/**
 * Animated Apple-style Frosted Glass ("Glass Frost") ambient backdrop:
 * - 4 slow, softly blurred luminous mesh orbs drifting on organic Lissajous orbits
 * - Procedural 128x128 frosted acrylic grain shader (only 64 KB RAM) eliminating gradient banding
 * - Subtle backlit satin glass sheen
 * - Automatically pauses when launcher is in background (0% CPU during Stremio playback!)
 */
public class AmbientBackdropView extends View {

    public static final int THEME_OBSIDIAN_AURA = 0;
    public static final int THEME_PURE_CINEMA = 1;
    public static final int THEME_APPLE_MIDNIGHT = 2;
    public static final int THEME_WARM_STUDIO = 3;

    public static final String[] THEME_NAMES = new String[] {
            "Glass Frost",
            "Pure Cinema",
            "Apple Midnight",
            "Warm Studio"
    };

    private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orb1Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orb2Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orb3Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orb4Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frostVeilPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grainPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private final Matrix orb1Matrix = new Matrix();
    private final Matrix orb2Matrix = new Matrix();
    private final Matrix orb3Matrix = new Matrix();
    private final Matrix orb4Matrix = new Matrix();
    private final Matrix grainMatrix = new Matrix();

    private final ArgbEvaluator argbEvaluator = new ArgbEvaluator();

    private RadialGradient orb1Shader;
    private RadialGradient orb2Shader;
    private RadialGradient orb3Shader;
    private RadialGradient orb4Shader;
    private BitmapShader grainShader;
    private Bitmap grainBitmap;

    private int themeMode = THEME_OBSIDIAN_AURA;
    private int currentAccent = Color.parseColor("#6E56CF");
    private float phase = 0f;
    private long lastFrameMs = 0L;

    private ValueAnimator colorAnimator;
    private ValueAnimator driftAnimator;

    private int cachedW = 0;
    private int cachedH = 0;

    public AmbientBackdropView(Context context) {
        super(context);
        setWillNotDraw(false);
        buildFrostedGrainShader();
    }

    private void buildFrostedGrainShader() {
        // 128x128 organic frosted acrylic micro-noise tile (64 KB total!)
        final int size = 128;
        int[] pixels = new int[size * size];
        int seed = 0x5A17C93B;
        for (int i = 0; i < pixels.length; i++) {
            // Fast xorshift32 for crisp photographic/frosted-glass Gaussian-like noise
            seed ^= (seed << 13);
            seed ^= (seed >>> 17);
            seed ^= (seed << 5);
            int n1 = seed & 0xFF;
            seed ^= (seed << 13);
            seed ^= (seed >>> 17);
            seed ^= (seed << 5);
            int n2 = seed & 0xFF;
            int val = (n1 + n2) >>> 1; // triangular distribution looks softer like real etched glass
            int alpha = val > 128 ? ((val - 128) / 5) : 0;
            pixels[i] = Color.argb(alpha, 240, 245, 255);
        }
        grainBitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
        grainShader = new BitmapShader(grainBitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        grainPaint.setShader(grainShader);
    }

    public void startAmbientMotion() {
        if (driftAnimator != null && driftAnimator.isRunning()) return;
        driftAnimator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
        driftAnimator.setDuration(26000L); // slow, hypnotic 26-second breathing cycle
        driftAnimator.setRepeatCount(ValueAnimator.INFINITE);
        driftAnimator.setRepeatMode(ValueAnimator.RESTART);
        driftAnimator.setInterpolator(new LinearInterpolator());
        driftAnimator.addUpdateListener(anim -> {
            long now = System.currentTimeMillis();
            // Smooth ~28-30fps cadence for ambient drift — silky on projector, whisper-light on CPU
            if (now - lastFrameMs < 33L) return;
            lastFrameMs = now;
            phase = (float) anim.getAnimatedValue();
            updateMotionMatrices();
            invalidate();
        });
        driftAnimator.start();
    }

    public void pauseAmbientMotion() {
        if (driftAnimator != null) {
            driftAnimator.cancel();
            driftAnimator = null;
        }
    }

    public void setThemeMode(int mode) {
        this.themeMode = mode % THEME_NAMES.length;
        rebuildShaders();
        invalidate();
    }

    public int getThemeMode() {
        return themeMode;
    }

    public void animateAccentColor(int targetColor) {
        int refined = refineAccent(targetColor);
        if (refined == currentAccent) return;

        if (colorAnimator != null) {
            colorAnimator.cancel();
        }
        final int startColor = currentAccent;
        colorAnimator = ValueAnimator.ofFloat(0f, 1f);
        colorAnimator.setDuration(520);
        colorAnimator.setInterpolator(new DecelerateInterpolator(1.6f));
        colorAnimator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            currentAccent = (int) argbEvaluator.evaluate(f, startColor, refined);
            rebuildOrbShaders();
            invalidate();
        });
        colorAnimator.start();
    }

    private int refineAccent(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.min(0.72f, Math.max(0.30f, hsv[1]));
        hsv[2] = Math.min(0.78f, Math.max(0.38f, hsv[2]));
        return Color.HSVToColor(hsv);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cachedW = w;
        cachedH = h;
        rebuildShaders();
        updateMotionMatrices();
    }

    private void rebuildShaders() {
        if (cachedW <= 0 || cachedH <= 0) return;

        int topBg;
        int bottomBg;
        int veilTop;
        int veilBottom;

        switch (themeMode) {
            case THEME_PURE_CINEMA:
                topBg = Color.parseColor("#030408");
                bottomBg = Color.parseColor("#000000");
                veilTop = Color.argb(14, 255, 255, 255);
                veilBottom = Color.argb(6, 180, 200, 255);
                break;
            case THEME_APPLE_MIDNIGHT:
                topBg = Color.parseColor("#0C1528");
                bottomBg = Color.parseColor("#050914");
                veilTop = Color.argb(26, 210, 228, 255);
                veilBottom = Color.argb(12, 120, 160, 255);
                break;
            case THEME_WARM_STUDIO:
                topBg = Color.parseColor("#161311");
                bottomBg = Color.parseColor("#080707");
                veilTop = Color.argb(22, 255, 236, 210);
                veilBottom = Color.argb(10, 220, 160, 110);
                break;
            case THEME_OBSIDIAN_AURA:
            default:
                topBg = Color.parseColor("#0C101B");
                bottomBg = Color.parseColor("#05070D");
                veilTop = Color.argb(24, 225, 235, 255);
                veilBottom = Color.argb(10, 140, 170, 255);
                break;
        }

        basePaint.setShader(new LinearGradient(
                0, 0, cachedW * 0.4f, cachedH,
                topBg, bottomBg,
                Shader.TileMode.CLAMP
        ));

        // Translucent frosted glass diffusion veil over the moving blobs
        frostVeilPaint.setShader(new LinearGradient(
                0, 0, cachedW, cachedH,
                new int[] { veilTop, Color.argb(8, 255, 255, 255), veilBottom },
                new float[] { 0f, 0.5f, 1f },
                Shader.TileMode.CLAMP
        ));

        rebuildOrbShaders();
    }

    private void rebuildOrbShaders() {
        if (cachedW <= 0 || cachedH <= 0) return;

        int c1 = currentAccent;
        int c2 = shiftHue(currentAccent, 38f);
        int c3 = shiftHue(currentAccent, -42f);
        int c4 = Color.parseColor("#38BDF8");

        int alphaScale;
        switch (themeMode) {
            case THEME_PURE_CINEMA:
                alphaScale = 48;
                break;
            case THEME_APPLE_MIDNIGHT:
                c1 = blend(c1, Color.parseColor("#3B82F6"), 0.45f);
                c2 = Color.parseColor("#6366F1");
                alphaScale = 94;
                break;
            case THEME_WARM_STUDIO:
                c1 = blend(c1, Color.parseColor("#D97706"), 0.55f);
                c2 = Color.parseColor("#9A3412");
                c3 = Color.parseColor("#F59E0B");
                alphaScale = 86;
                break;
            case THEME_OBSIDIAN_AURA:
            default:
                alphaScale = 96;
                break;
        }

        float maxDim = Math.max(cachedW, cachedH);
        orb1Shader = makeSoftOrb(c1, alphaScale, maxDim * 0.58f);
        orb2Shader = makeSoftOrb(c2, (int) (alphaScale * 0.78f), maxDim * 0.52f);
        orb3Shader = makeSoftOrb(c3, (int) (alphaScale * 0.65f), maxDim * 0.48f);
        orb4Shader = makeSoftOrb(c4, (int) (alphaScale * 0.42f), maxDim * 0.42f);

        orb1Paint.setShader(orb1Shader);
        orb2Paint.setShader(orb2Shader);
        orb3Paint.setShader(orb3Shader);
        orb4Paint.setShader(orb4Shader);

        updateMotionMatrices();
    }

    private RadialGradient makeSoftOrb(int color, int peakAlpha, float radius) {
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        return new RadialGradient(
                0f, 0f, Math.max(1f, radius),
                new int[] {
                        Color.argb(peakAlpha, r, g, b),
                        Color.argb((int) (peakAlpha * 0.52f), r, g, b),
                        Color.argb((int) (peakAlpha * 0.16f), r, g, b),
                        Color.TRANSPARENT
                },
                new float[] { 0f, 0.34f, 0.68f, 1f },
                Shader.TileMode.CLAMP
        );
    }

    private void updateMotionMatrices() {
        if (cachedW <= 0 || cachedH <= 0) return;

        // Smooth Lissajous organic drift orbits across the canvas
        float x1 = cachedW * (0.68f + 0.18f * (float) Math.cos(phase));
        float y1 = cachedH * (0.24f + 0.14f * (float) Math.sin(phase * 1.0));
        setOrbMatrix(orb1Matrix, orb1Shader, x1, y1, 1.0f + 0.08f * (float) Math.sin(phase));

        float x2 = cachedW * (0.24f + 0.20f * (float) Math.sin(phase + 1.4));
        float y2 = cachedH * (0.74f + 0.16f * (float) Math.cos(phase * 1.0 + 0.6));
        setOrbMatrix(orb2Matrix, orb2Shader, x2, y2, 1.0f + 0.09f * (float) Math.cos(phase * 1.0));

        float x3 = cachedW * (0.50f + 0.26f * (float) Math.cos(phase * 2.0 + 2.1));
        float y3 = cachedH * (0.52f + 0.18f * (float) Math.sin(phase + 2.8));
        setOrbMatrix(orb3Matrix, orb3Shader, x3, y3, 1.0f);

        float x4 = cachedW * (0.84f + 0.12f * (float) Math.sin(phase * 2.0 + 0.4));
        float y4 = cachedH * (0.80f + 0.14f * (float) Math.cos(phase + 1.9));
        setOrbMatrix(orb4Matrix, orb4Shader, x4, y4, 1.0f);

        // Slow frosted glass micro-grain drift (gives tactile living glass frost texture)
        if (grainShader != null) {
            grainMatrix.reset();
            grainMatrix.setScale(1.6f, 1.6f);
            grainMatrix.postTranslate(
                    (float) (Math.cos(phase) * 28.0),
                    (float) (Math.sin(phase * 1.0) * 20.0)
            );
            grainShader.setLocalMatrix(grainMatrix);
        }
    }

    private void setOrbMatrix(Matrix m, RadialGradient shader, float tx, float ty, float scale) {
        if (shader == null) return;
        m.reset();
        m.setScale(scale, scale);
        m.postTranslate(tx, ty);
        shader.setLocalMatrix(m);
    }

    private int shiftHue(int color, float deltaDeg) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[0] = (hsv[0] + deltaDeg + 360f) % 360f;
        return Color.HSVToColor(hsv);
    }

    private int blend(int c1, int c2, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(c1) * inv + Color.red(c2) * ratio);
        int g = Math.round(Color.green(c1) * inv + Color.green(c2) * ratio);
        int b = Math.round(Color.blue(c1) * inv + Color.blue(c2) * ratio);
        return Color.rgb(r, g, b);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRect(0, 0, cachedW, cachedH, basePaint);
        canvas.drawRect(0, 0, cachedW, cachedH, orb1Paint);
        canvas.drawRect(0, 0, cachedW, cachedH, orb2Paint);
        canvas.drawRect(0, 0, cachedW, cachedH, orb3Paint);
        canvas.drawRect(0, 0, cachedW, cachedH, orb4Paint);
        // Frosted glass diffusion layer + drifting satin micro-grain
        canvas.drawRect(0, 0, cachedW, cachedH, frostVeilPaint);
        canvas.drawRect(0, 0, cachedW, cachedH, grainPaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        pauseAmbientMotion();
        if (colorAnimator != null) colorAnimator.cancel();
        if (grainBitmap != null && !grainBitmap.isRecycled()) {
            grainBitmap.recycle();
            grainBitmap = null;
        }
        super.onDetachedFromWindow();
    }
}
