/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Persistent preferences for ZeroOne Gallery 2.0.
 */
public final class ZeroOneGalleryPrefs {

    private static final String PREFS_NAME = "zeroone_gallery_prefs";

    public static final int STYLE_EXPRESSIVE = 0;
    public static final int STYLE_SOFT_DEPTH = 1;

    private static final String KEY_UI_STYLE = "ui_style";
    private static final String KEY_AMOLED_DARK = "amoled_dark";
    private static final String KEY_GRID_COLS = "grid_cols";
    private static final String KEY_PRIVACY_STRIP = "privacy_strip_exif";
    private static final String KEY_PINNED_ALBUMS = "pinned_albums";

    private ZeroOneGalleryPrefs() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static int getUiStyle(Context context) {
        int v = prefs(context).getInt(KEY_UI_STYLE, STYLE_EXPRESSIVE);
        return v == STYLE_SOFT_DEPTH ? STYLE_SOFT_DEPTH : STYLE_EXPRESSIVE;
    }

    public static boolean isSoftDepth(Context context) {
        return getUiStyle(context) == STYLE_SOFT_DEPTH;
    }

    public static int toggleUiStyle(Context context) {
        int next = isSoftDepth(context) ? STYLE_EXPRESSIVE : STYLE_SOFT_DEPTH;
        prefs(context).edit().putInt(KEY_UI_STYLE, next).apply();
        return next;
    }

    public static boolean isAmoledDark(Context context) {
        return prefs(context).getBoolean(KEY_AMOLED_DARK, false);
    }

    public static void setAmoledDark(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_AMOLED_DARK, enabled).apply();
    }

    public static int getGridColumns(Context context) {
        int cols = prefs(context).getInt(KEY_GRID_COLS, 3);
        if (cols != 2 && cols != 3 && cols != 4) return 3;
        return cols;
    }

    public static int cycleGridColumns(Context context) {
        int cur = getGridColumns(context);
        int next = cur == 3 ? 4 : (cur == 4 ? 2 : 3);
        prefs(context).edit().putInt(KEY_GRID_COLS, next).apply();
        return next;
    }

    public static boolean isPrivacyStripEnabled(Context context) {
        return prefs(context).getBoolean(KEY_PRIVACY_STRIP, true);
    }

    public static void setPrivacyStripEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_PRIVACY_STRIP, enabled).apply();
    }

    public static Set<String> getPinnedAlbums(Context context) {
        Set<String> stored = prefs(context).getStringSet(KEY_PINNED_ALBUMS, null);
        if (stored == null) {
            Set<String> defaults = new HashSet<>();
            defaults.add("Camera");
            defaults.add("Favorites");
            return defaults;
        }
        return new HashSet<>(stored);
    }

    public static boolean togglePinnedAlbum(Context context, String albumName) {
        Set<String> set = getPinnedAlbums(context);
        boolean nowPinned;
        if (set.contains(albumName)) {
            set.remove(albumName);
            nowPinned = false;
        } else {
            set.add(albumName);
            nowPinned = true;
        }
        prefs(context).edit().putStringSet(KEY_PINNED_ALBUMS,
                Collections.unmodifiableSet(set)).apply();
        return nowPinned;
    }
}
