package com.auratv.launcher;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Apple TV 16:9 cinema app card.
 * IMPORTANT: Uses GPU Z-elevation (setZ) instead of bringToFront() so LinearLayout
 * child order is NEVER mutated and D-pad navigation works cleanly across all items.
 */
public class TvAppCard extends LinearLayout {

    public interface OnCardFocusListener {
        void onCardFocused(TvAppCard card, AppCatalog.AppItem item);
    }

    private final AppCatalog.AppItem item;
    private final FrameLayout artFrame;
    private final View focusRing;
    private final View sheenOverlay;
    private final TextView captionView;
    private final float density;

    public TvAppCard(Context ctx, AppCatalog.AppItem item, int cardWidthDp, int cardHeightDp) {
        super(ctx);
        this.item = item;
        this.density = ctx.getResources().getDisplayMetrics().density;

        setId(View.generateViewId());
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setFocusable(true);
        setFocusableInTouchMode(false);
        setClickable(true);
        setClipChildren(false);
        setClipToPadding(false);

        int wPx = dp(cardWidthDp);
        int hPx = dp(cardHeightDp);
        int radiusPx = dp(14);

        LinearLayout.LayoutParams rootLp = new LinearLayout.LayoutParams(
                wPx + dp(16),
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        setLayoutParams(rootLp);
        setPadding(dp(8), dp(10), dp(8), dp(8));

        artFrame = new FrameLayout(ctx);
        artFrame.setLayoutParams(new LinearLayout.LayoutParams(wPx, hPx));
        artFrame.setElevation(dp(2));
        artFrame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        artFrame.setClipToOutline(true);

        if (item.banner != null) {
            ImageView iv = new ImageView(ctx);
            iv.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageDrawable(item.banner);
            artFrame.addView(iv);

            View scrim = new View(ctx);
            scrim.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            GradientDrawable scrimGd = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] { Color.argb(12, 255, 255, 255), Color.TRANSPARENT, Color.argb(55, 0, 0, 0) }
            );
            scrim.setBackground(scrimGd);
            artFrame.addView(scrim);
        } else {
            int baseAccent = item.accentColor;
            int darkTint = Color.argb(255,
                    16 + Color.red(baseAccent) / 7,
                    19 + Color.green(baseAccent) / 7,
                    28 + Color.blue(baseAccent) / 6);
            int deepTint = Color.argb(255,
                    10 + Color.red(baseAccent) / 14,
                    12 + Color.green(baseAccent) / 14,
                    18 + Color.blue(baseAccent) / 12);

            artFrame.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[] { darkTint, deepTint }
            ));

            LinearLayout iconStack = new LinearLayout(ctx);
            iconStack.setOrientation(VERTICAL);
            iconStack.setGravity(Gravity.CENTER);
            iconStack.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView iconView = new ImageView(ctx);
            int iconSize = dp(44);
            iconView.setLayoutParams(new LinearLayout.LayoutParams(iconSize, iconSize));
            iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if (item.icon != null) iconView.setImageDrawable(item.icon);
            iconStack.addView(iconView);

            TextView innerLabel = new TextView(ctx);
            innerLabel.setText(item.label);
            innerLabel.setTextColor(Color.argb(225, 245, 247, 250));
            innerLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            innerLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            innerLabel.setSingleLine(true);
            innerLabel.setEllipsize(TextUtils.TruncateAt.END);
            innerLabel.setPadding(dp(10), dp(5), dp(10), 0);
            iconStack.addView(innerLabel);

            artFrame.addView(iconStack);
        }

        sheenOverlay = new View(ctx);
        sheenOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sheenOverlay.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] {
                        Color.argb(56, 255, 255, 255),
                        Color.argb(12, 255, 255, 255),
                        Color.TRANSPARENT
                }
        ));
        sheenOverlay.setAlpha(0f);
        artFrame.addView(sheenOverlay);

        focusRing = new View(ctx);
        focusRing.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        focusRing.setBackground(makeRingDrawable(false, radiusPx));
        artFrame.addView(focusRing);

        addView(artFrame);

        captionView = new TextView(ctx);
        captionView.setText(item.label);
        captionView.setTextColor(Color.parseColor("#8894AA"));
        captionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        captionView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        captionView.setSingleLine(true);
        captionView.setEllipsize(TextUtils.TruncateAt.END);
        captionView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(wPx, ViewGroup.LayoutParams.WRAP_CONTENT);
        capLp.topMargin = dp(7);
        captionView.setLayoutParams(capLp);
        addView(captionView);

        setAlpha(0.86f);
    }

    public AppCatalog.AppItem getItem() {
        return item;
    }

    public void bindFocusHandler(OnCardFocusListener listener) {
        setOnFocusChangeListener((v, hasFocus) -> {
            animateFocus(hasFocus);
            if (hasFocus && listener != null) {
                listener.onCardFocused(this, item);
            }
        });
    }

    private void animateFocus(boolean focused) {
        int radiusPx = dp(14);
        focusRing.setBackground(makeRingDrawable(focused, radiusPx));

        if (focused) {
            // Use GPU Z-elevation ONLY (never bringToFront() inside a LinearLayout!)
            setZ(dp(12));
            artFrame.setElevation(dp(16));
            animate()
                    .scaleX(1.09f)
                    .scaleY(1.09f)
                    .alpha(1.0f)
                    .setDuration(210)
                    .setInterpolator(new OvershootInterpolator(1.3f))
                    .start();
            sheenOverlay.animate().alpha(1f).setDuration(210).start();
            captionView.setTextColor(Color.WHITE);
            captionView.animate().translationY(dp(2)).setDuration(190).start();
        } else {
            setZ(0f);
            artFrame.setElevation(dp(2));
            animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .alpha(0.86f)
                    .setDuration(160)
                    .setInterpolator(new DecelerateInterpolator(1.4f))
                    .start();
            sheenOverlay.animate().alpha(0f).setDuration(160).start();
            captionView.setTextColor(Color.parseColor("#8894AA"));
            captionView.animate().translationY(0f).setDuration(160).start();
        }
    }

    private GradientDrawable makeRingDrawable(boolean focused, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.TRANSPARENT);
        gd.setCornerRadius(radiusPx);
        if (focused) {
            gd.setStroke(dp(2) + 1, Color.argb(245, 255, 255, 255));
        } else {
            gd.setStroke(Math.max(1, dp(1)), Color.argb(26, 255, 255, 255));
        }
        return gd;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
