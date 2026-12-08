/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;

import androidx.annotation.ColorInt;
import org.zeroone.support.appstyle.ZeroOnePalette;

/**
 * Dual-variant visual engine for ZeroOne Gallery 2.0:
 * Material 3 Expressive <-> Soft Depth ceramic + AMOLED Pure Black.
 */
public final class ZeroOneGalleryStyleEngine {

    private ZeroOneGalleryStyleEngine() {}

    public static boolean isNight(Context context) {
        return ZeroOnePalette.isNight(context);
    }

    public static boolean isSoftDepth(Context context) {
        return ZeroOneGalleryPrefs.isSoftDepth(context);
    }

    /** Settings > Dark theme > Pure black (see ZeroOnePalette#isPureBlack). */
    public static boolean isAmoled(Context context) {
        return ZeroOnePalette.isPureBlack(context);
    }

    /** Opens Settings > Dark theme, where Pure black is switched. */
    public static void openPureBlackSettings(Context context) {
        ZeroOnePalette.openPureBlackSettings(context);
    }

    public static float dp(Context context, float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
    }

    public static int dpInt(Context context, float value) {
        return Math.round(dp(context, value));
    }

    @ColorInt
    public static int windowBg(Context context) {
        return ZeroOnePalette.canvas(context);
    }

    @ColorInt
    public static int surfaceLow(Context context) {
        return ZeroOnePalette.surfaceLow(context);
    }

    @ColorInt
    public static int surfaceMid(Context context) {
        return ZeroOnePalette.surfaceMid(context);
    }

    @ColorInt
    public static int primary(Context context) {
        return ZeroOnePalette.primary(context);
    }

    @ColorInt
    public static int onPrimary(Context context) {
        return ZeroOnePalette.onPrimary(context);
    }

    @ColorInt
    public static int primaryContainer(Context context) {
        return ZeroOnePalette.primaryContainer(context);
    }

    @ColorInt
    public static int onPrimaryContainer(Context context) {
        return ZeroOnePalette.onPrimaryContainer(context);
    }

    @ColorInt
    public static int textPrimary(Context context) {
        return ZeroOnePalette.textPrimary(context);
    }

    @ColorInt
    public static int textSecondary(Context context) {
        return ZeroOnePalette.textSecondary(context);
    }

    @ColorInt
    public static int outlineColor(Context context) {
        return ZeroOnePalette.outline(context);
    }

    @ColorInt
    public static int successText(Context context) {
        return ZeroOnePalette.success(context);
    }

    @ColorInt
    public static int dangerText(Context context) {
        return ZeroOnePalette.danger(context);
    }

    public static void applyActivityChrome(Activity activity, boolean forceDark) {
        if (activity == null) return;
        final int bg = forceDark ? 0xFF050608 : windowBg(activity);
        Window window = activity.getWindow();
        if (window != null) {
            window.setStatusBarColor(bg);
            window.setNavigationBarColor(bg);
            View decor = window.getDecorView();
            if (decor != null) {
                decor.setBackgroundColor(bg);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowInsetsController ctrl = decor.getWindowInsetsController();
                    if (ctrl != null) {
                        boolean lightBars = !forceDark && !isNight(activity);
                        int flags = lightBars
                                ? (WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
                                : 0;
                        ctrl.setSystemBarsAppearance(
                                flags,
                                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                    }
                }
            }
        }
    }

    public static void applyCardSurface(View view, float radiusDp) {
        Context ctx = view.getContext();
        float r = dp(ctx, radiusDp);
        boolean dark = isNight(ctx);
        boolean soft = isSoftDepth(ctx);
        int base = surfaceLow(ctx);

        if (soft) {
            int top = dark ? blend(base, Color.WHITE, 0.08f) : Color.WHITE;
            int bottom = dark ? base : blend(base, 0xFF141C38, 0.045f);
            GradientDrawable fill = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
            fill.setCornerRadius(r);
            fill.setStroke((int) Math.max(1f, dp(ctx, 1f)),
                    dark ? 0x1EFFFFFF : 0x12141C38);
            view.setBackground(wrapRipple(ctx, fill, r));
            view.setElevation(dp(ctx, dark ? 4f : 3f));
        } else {
            GradientDrawable fill = new GradientDrawable();
            fill.setColor(base);
            fill.setCornerRadius(r);
            fill.setStroke((int) Math.max(1f, dp(ctx, 0.75f)), outlineColor(ctx));
            view.setBackground(wrapRipple(ctx, fill, r));
            view.setElevation(0f);
        }
    }

    public static void applyHeroSurface(View view, float radiusDp) {
        Context ctx = view.getContext();
        float r = dp(ctx, radiusDp);
        boolean dark = isNight(ctx);
        boolean soft = isSoftDepth(ctx);
        int container = primaryContainer(ctx);

        if (soft) {
            int top = blend(container, Color.WHITE, dark ? 0.14f : 0.25f);
            GradientDrawable fill = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, container});
            fill.setCornerRadius(r);
            fill.setStroke((int) Math.max(1f, dp(ctx, 1f)), 0x26FFFFFF);
            view.setBackground(wrapRipple(ctx, fill, r));
            view.setElevation(dp(ctx, 6f));
        } else {
            GradientDrawable fill = new GradientDrawable();
            fill.setColor(container);
            fill.setCornerRadius(r);
            view.setBackground(wrapRipple(ctx, fill, r));
            view.setElevation(0f);
        }
    }

    public static void applyPillSurface(View view, boolean active) {
        Context ctx = view.getContext();
        float r = dp(ctx, 999f);
        boolean dark = isNight(ctx);
        boolean soft = isSoftDepth(ctx);

        if (active) {
            int bg = primaryContainer(ctx);
            if (soft) {
                GradientDrawable fill = new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{blend(bg, Color.WHITE, dark ? 0.12f : 0.2f), bg});
                fill.setCornerRadius(r);
                fill.setStroke((int) Math.max(1f, dp(ctx, 1f)),
                        dark ? 0x22FFFFFF : 0x18141C38);
                view.setBackground(wrapRipple(ctx, fill, r));
                view.setElevation(dp(ctx, 3f));
            } else {
                GradientDrawable fill = new GradientDrawable();
                fill.setColor(bg);
                fill.setCornerRadius(r);
                view.setBackground(wrapRipple(ctx, fill, r));
                view.setElevation(0f);
            }
        } else {
            int bg = surfaceMid(ctx);
            if (soft) {
                int top = dark ? blend(bg, Color.WHITE, 0.08f) : Color.WHITE;
                int bottom = dark ? bg : blend(bg, 0xFF141C38, 0.05f);
                GradientDrawable fill = new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
                fill.setCornerRadius(r);
                fill.setStroke((int) Math.max(1f, dp(ctx, 1f)),
                        dark ? 0x18FFFFFF : 0x12141C38);
                view.setBackground(wrapRipple(ctx, fill, r));
                view.setElevation(dp(ctx, 2f));
            } else {
                GradientDrawable fill = new GradientDrawable();
                fill.setColor(bg);
                fill.setCornerRadius(r);
                fill.setStroke((int) Math.max(1f, dp(ctx, 0.75f)), outlineColor(ctx));
                view.setBackground(wrapRipple(ctx, fill, r));
                view.setElevation(0f);
            }
        }
    }

    public static void applyAccentTile(View view, @ColorInt int fillColor, float radiusDp) {
        Context ctx = view.getContext();
        float r = dp(ctx, radiusDp);
        boolean soft = isSoftDepth(ctx);
        GradientDrawable gd = soft
                ? new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{blend(fillColor, Color.WHITE, 0.14f), fillColor})
                : new GradientDrawable();
        if (!soft) {
            gd.setColor(fillColor);
        } else {
            gd.setStroke((int) Math.max(1f, dp(ctx, 1f)), 0x26FFFFFF);
        }
        gd.setCornerRadius(r);
        view.setBackground(wrapRipple(ctx, gd, r));
        view.setElevation(soft ? dp(ctx, 5f) : dp(ctx, 2f));
    }

    public static void applyDockCapsule(View view) {
        Context ctx = view.getContext();
        float r = dp(ctx, 30f);
        boolean dark = isNight(ctx);
        boolean soft = isSoftDepth(ctx);
        int bg = surfaceMid(ctx);

        GradientDrawable gd;
        if (soft) {
            int top = dark ? blend(bg, Color.WHITE, 0.10f) : Color.WHITE;
            int bottom = dark ? blend(bg, Color.BLACK, 0.12f) : blend(bg, 0xFF141C38, 0.04f);
            gd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{top, bottom});
            gd.setStroke((int) Math.max(1f, dp(ctx, 1f)),
                    dark ? 0x24FFFFFF : 0x18141C38);
        } else {
            gd = new GradientDrawable();
            gd.setColor(bg);
            gd.setStroke((int) Math.max(1f, dp(ctx, 1f)), outlineColor(ctx));
        }
        gd.setCornerRadius(r);
        view.setBackground(gd);
        view.setElevation(dp(ctx, 8f));
    }

    public static void applyDarkOverlayPill(View view, float radiusDp) {
        Context ctx = view.getContext();
        float r = dp(ctx, radiusDp);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0xC2141720);
        gd.setCornerRadius(r);
        gd.setStroke((int) Math.max(1f, dp(ctx, 0.9f)), 0x26FFFFFF);
        view.setBackground(wrapRipple(ctx, gd, r));
    }

    public static void applyFabSurface(View view) {
        applyAccentTile(view, primary(view.getContext()), 20f);
    }

    private static RippleDrawable wrapRipple(Context ctx, GradientDrawable content, float radius) {
        int rippleColor = isNight(ctx) ? 0x26FFFFFF : 0x1A000000;
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(radius);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                new LayerDrawable(new GradientDrawable[]{content}), mask);
    }

    @ColorInt
    public static int blend(@ColorInt int base, @ColorInt int overlay, float ratio) {
        float inv = 1f - ratio;
        int a = Math.round(Color.alpha(base) * inv + Color.alpha(overlay) * ratio);
        int r = Math.round(Color.red(base) * inv + Color.red(overlay) * ratio);
        int g = Math.round(Color.green(base) * inv + Color.green(overlay) * ratio);
        int b = Math.round(Color.blue(base) * inv + Color.blue(overlay) * ratio);
        return Color.argb(clamp(a), clamp(r), clamp(g), clamp(b));
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }
}
