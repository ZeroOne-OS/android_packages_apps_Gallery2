/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.zeroone.support.appstyle.ZeroOnePalette;

/** The pieces the Gallery screens are made of. */
final class GalleryUi {

    private GalleryUi() {}

    static int dp(Context context, float value) {
        return ZeroOnePalette.dpInt(context, value);
    }

    static TextView text(Context context, CharSequence text, float sp, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(Typeface.DEFAULT, bold ? 650 : 400, false));
        return view;
    }

    static GradientDrawable shape(int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        return shape;
    }

    static RippleDrawable pressable(Context context, int color, float radiusDp) {
        float radius = ZeroOnePalette.dp(context, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(ZeroOnePalette.ripple(context)),
                shape(color, radius), shape(0xFFFFFFFF, radius));
    }

    /** A round button with an icon. */
    static ImageView iconButton(Context context, int icon, CharSequence description, int background,
            int tint) {
        ImageView button = new ImageView(context);
        button.setImageResource(icon);
        button.setImageTintList(ColorStateList.valueOf(tint));
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setBackground(pressable(context, background, 23f));
        button.setContentDescription(description);
        button.setFocusable(true);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 46f), dp(context, 46f)));
        return button;
    }

    /** A wide button with a word on it. */
    static TextView button(Context context, CharSequence label, boolean primary) {
        TextView button = text(context, label, 15f,
                primary ? ZeroOnePalette.onPrimary(context) : ZeroOnePalette.textPrimary(context),
                true);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(context, 48f));
        button.setPadding(dp(context, 22f), dp(context, 8f), dp(context, 22f), dp(context, 8f));
        button.setBackground(pressable(context, primary
                ? ZeroOnePalette.primary(context) : ZeroOnePalette.surfaceHigh(context), 24f));
        button.setFocusable(true);
        return button;
    }

    /** An icon above a word, one of a few in a row. */
    static LinearLayout tile(Context context, int icon, CharSequence label, int background,
            int tint, View.OnClickListener listener) {
        LinearLayout tile = new LinearLayout(context);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(context, 4f), dp(context, 10f), dp(context, 4f), dp(context, 9f));
        tile.setMinimumHeight(dp(context, 68f));
        tile.setBackground(pressable(context, background, 22f));
        tile.setFocusable(true);
        tile.setContentDescription(label);
        ImageView image = new ImageView(context);
        image.setImageResource(icon);
        image.setImageTintList(ColorStateList.valueOf(tint));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.addView(image, new LinearLayout.LayoutParams(dp(context, 24f), dp(context, 24f)));
        TextView name = text(context, label, 12.5f, tint, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(context, 4f), 0, 0);
        name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.addView(name);
        tile.setOnClickListener(listener);
        return tile;
    }

    static LinearLayout.LayoutParams share(Context context) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        params.setMargins(dp(context, 3f), 0, dp(context, 3f), 0);
        return params;
    }

    /** A card with an icon, two lines, and something at its end. */
    static LinearLayout row(Context context, int icon, CharSequence title, CharSequence text,
            View end, View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(context, 14f), dp(context, 13f), dp(context, 14f), dp(context, 13f));
        row.setBackground(pressable(context, ZeroOnePalette.surfaceLow(context), 24f));
        ImageView image = new ImageView(context);
        image.setImageResource(icon);
        image.setScaleType(ImageView.ScaleType.CENTER);
        image.setImageTintList(ColorStateList.valueOf(ZeroOnePalette.textPrimary(context)));
        image.setBackground(shape(ZeroOnePalette.surfaceHigh(context),
                ZeroOnePalette.dp(context, 16f)));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(image, new LinearLayout.LayoutParams(dp(context, 46f), dp(context, 46f)));
        LinearLayout words = new LinearLayout(context);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(context, 13f), 0, dp(context, 10f), 0);
        words.addView(text(context, title, 16f, ZeroOnePalette.textPrimary(context), true));
        if (!TextUtils.isEmpty(text)) {
            words.addView(text(context, text, 13.5f, ZeroOnePalette.textSecondary(context), false));
        }
        row.addView(words, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (end != null) row.addView(end);
        if (listener != null) {
            row.setOnClickListener(listener);
            row.setFocusable(true);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 8f);
        row.setLayoutParams(params);
        return row;
    }

    static ImageView chevron(Context context) {
        ImageView view = new ImageView(context);
        view.setImageResource(com.android.gallery3d.R.drawable.ic_zo_chevron);
        view.setImageTintList(ColorStateList.valueOf(ZeroOnePalette.textSecondary(context)));
        return view;
    }

    /** What a page shows instead of pictures: why there are none, and what to do about it. */
    static LinearLayout empty(Context context, int icon, CharSequence title, CharSequence text,
            CharSequence action, View.OnClickListener listener) {
        LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        page.setPadding(dp(context, 36f), 0, dp(context, 36f), dp(context, 96f));
        ImageView image = new ImageView(context);
        image.setImageResource(icon);
        image.setImageTintList(ColorStateList.valueOf(
                ZeroOnePalette.withAlpha(ZeroOnePalette.textSecondary(context), 130)));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        page.addView(image, new LinearLayout.LayoutParams(dp(context, 68f), dp(context, 68f)));
        TextView name = text(context, title, 20f, ZeroOnePalette.textPrimary(context), true);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(context, 12f), 0, dp(context, 4f));
        page.addView(name);
        if (!TextUtils.isEmpty(text)) {
            TextView why = text(context, text, 15f, ZeroOnePalette.textSecondary(context), false);
            why.setGravity(Gravity.CENTER);
            page.addView(why);
        }
        if (!TextUtils.isEmpty(action)) {
            TextView button = button(context, action, true);
            button.setOnClickListener(listener);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(context, 18f);
            page.addView(button, params);
        }
        return page;
    }

    static void round(View view, float radiusDp) {
        float radius = ZeroOnePalette.dp(view.getContext(), radiusDp);
        view.setClipToOutline(true);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
    }
}
