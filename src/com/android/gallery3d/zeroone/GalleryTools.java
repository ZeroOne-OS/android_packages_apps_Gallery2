/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import com.android.gallery3d.R;

import java.io.File;
import java.util.List;
import java.util.concurrent.Executor;

import org.zeroone.support.appstyle.ZeroOnePalette;

/** The Clean up page: what takes space, the trash, the vault and the settings. */
final class GalleryTools {

    enum Page { MAIN, VAULT, TRASH }

    /** What the page asks of the activity around it. */
    interface Host {
        /** Shows only these on the Photos page, to choose what goes. */
        void review(CharSequence title, List<Uri> uris);

        void trash(List<Uri> uris, boolean trash);

        void deleteForever(List<Uri> uris);

        void unlockVault();

        void openVaultFile(File file);

        void restoreVaultFile(File file);

        void open(Page page);

        void onStyleChanged();
    }

    private static final int COLUMNS = 3;

    private final Activity mActivity;
    private final Host mHost;
    private final Executor mThumbnails;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final LinearLayout mContainer;

    GalleryTools(Activity activity, Host host, Executor thumbnails, LinearLayout container) {
        mActivity = activity;
        mHost = host;
        mThumbnails = thumbnails;
        mContainer = container;
    }

    void render(Page page, ZeroOneMediaStore.CleanupReport report, List<File> vault,
            boolean unlocked) {
        mContainer.removeAllViews();
        switch (page) {
            case VAULT:
                renderVault(vault, unlocked);
                break;
            case TRASH:
                renderTrash(report);
                break;
            default:
                renderMain(report, vault.size());
                break;
        }
    }

    private void renderMain(ZeroOneMediaStore.CleanupReport report, int vaultSize) {
        long free = report.longVideoBytes + report.duplicateBytes + report.oldScreenshotBytes;
        LinearLayout sum = new LinearLayout(mActivity);
        sum.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        sum.setPadding(pad, pad, pad, pad);
        sum.setBackground(GalleryUi.shape(
                ZeroOnePalette.surfaceLow(mActivity), ZeroOnePalette.dp(mActivity, 28f)));
        sum.addView(GalleryUi.text(mActivity, free == 0
                        ? mActivity.getString(R.string.zo_clean_nothing)
                        : mActivity.getString(R.string.zo_clean_total,
                                ZeroOneMediaStore.formatBytes(free)),
                25f, ZeroOnePalette.textPrimary(mActivity), true));
        if (free > 0) {
            LinearLayout bar = new LinearLayout(mActivity);
            GalleryUi.round(bar, 6f);
            bar.setBackgroundColor(ZeroOnePalette.surfaceHigh(mActivity));
            part(bar, report.longVideoBytes, ZeroOnePalette.primary(mActivity));
            part(bar, report.duplicateBytes, ZeroOnePalette.warn(mActivity));
            part(bar, report.oldScreenshotBytes, ZeroOnePalette.danger(mActivity));
            part(bar, Math.max(0, report.totalBytes - free) / 4, Color.TRANSPARENT);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(12));
            params.topMargin = dp(12);
            params.bottomMargin = dp(10);
            sum.addView(bar, params);
        }
        sum.addView(GalleryUi.text(mActivity, mActivity.getString(R.string.zo_clean_used,
                ZeroOneMediaStore.formatBytes(report.totalBytes)), 14f,
                ZeroOnePalette.textSecondary(mActivity), false));
        LinearLayout.LayoutParams sumParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sumParams.bottomMargin = dp(8);
        mContainer.addView(sum, sumParams);

        cleanRow(R.drawable.ic_zo_movie, R.string.zo_long_videos,
                report.longVideoUris, report.longVideoBytes);
        cleanRow(R.drawable.ic_zo_copies, R.string.zo_copies,
                report.duplicateUris, report.duplicateBytes);
        cleanRow(R.drawable.ic_zo_screenshot, R.string.zo_old_screenshots,
                report.oldScreenshotUris, report.oldScreenshotBytes);

        mContainer.addView(GalleryUi.row(mActivity, R.drawable.ic_zo_delete,
                mActivity.getString(R.string.zo_trash_page),
                report.trashedUris.isEmpty() ? mActivity.getString(R.string.zo_trash_empty)
                        : String.valueOf(report.trashedUris.size()),
                GalleryUi.chevron(mActivity), v -> mHost.open(Page.TRASH)));
        mContainer.addView(GalleryUi.row(mActivity, R.drawable.ic_zo_lock,
                mActivity.getString(R.string.zo_vault_page),
                mActivity.getString(R.string.zo_vault_text),
                GalleryUi.chevron(mActivity), v -> mHost.open(Page.VAULT)));

        heading(R.string.zo_settings);
        toggle(R.drawable.ic_zo_place, R.string.zo_share_private_title,
                R.string.zo_share_private_on, ZeroOneGalleryPrefs.isPrivacyStripEnabled(mActivity),
                on -> ZeroOneGalleryPrefs.setPrivacyStripEnabled(mActivity, on));
        toggle(R.drawable.ic_zo_copies, R.string.zo_soft_depth_title,
                R.string.zo_soft_depth_summary, ZeroOneGalleryPrefs.isSoftDepth(mActivity),
                on -> {
                    if (on != ZeroOneGalleryPrefs.isSoftDepth(mActivity)) {
                        ZeroOneGalleryPrefs.toggleUiStyle(mActivity);
                    }
                    mHost.onStyleChanged();
                });
        // Follows the system setting: this only shows its state and opens it
        mContainer.addView(GalleryUi.row(mActivity, R.drawable.ic_zo_settings,
                mActivity.getString(R.string.zo_amoled_title),
                mActivity.getString(R.string.zo_amoled_summary), GalleryUi.chevron(mActivity),
                v -> ZeroOneGalleryStyleEngine.openPureBlackSettings(mActivity)));
    }

    private void part(LinearLayout bar, long bytes, int color) {
        if (bytes <= 0) return;
        View part = new View(mActivity);
        part.setBackgroundColor(color);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, bytes / 1024f);
        params.setMarginEnd(dp(2));
        bar.addView(part, params);
    }

    private void cleanRow(int icon, int title, List<Uri> uris, long bytes) {
        boolean any = !uris.isEmpty();
        TextView look = null;
        CharSequence name = mActivity.getString(title);
        if (any) {
            look = GalleryUi.button(mActivity, mActivity.getString(R.string.zo_look), false);
            look.setOnClickListener(v -> mHost.review(name, uris));
        }
        View row = GalleryUi.row(mActivity, icon, name, any
                        ? uris.size() + " · " + ZeroOneMediaStore.formatBytes(bytes)
                        : mActivity.getString(R.string.zo_clean_none),
                look, any ? v -> mHost.review(name, uris) : null);
        if (!any) row.setAlpha(0.6f);
        mContainer.addView(row);
    }

    private interface OnToggle {
        void set(boolean on);
    }

    private void toggle(int icon, int title, int text, boolean checked, OnToggle listener) {
        Switch view = new Switch(mActivity);
        view.setClickable(false);
        view.setFocusable(false);
        view.setChecked(checked);
        mContainer.addView(GalleryUi.row(mActivity, icon, mActivity.getString(title),
                mActivity.getString(text), view, v -> {
                    view.toggle();
                    listener.set(view.isChecked());
                }));
    }

    private void heading(int text) {
        TextView view = GalleryUi.text(mActivity, mActivity.getString(text), 14f,
                ZeroOnePalette.textSecondary(mActivity), true);
        view.setPadding(dp(8), dp(14), dp(8), dp(8));
        view.setAccessibilityHeading(true);
        mContainer.addView(view);
    }

    // ---- Vault ------------------------------------------------------------------------------

    private void renderVault(List<File> files, boolean unlocked) {
        if (!unlocked) {
            // The same with and without anything inside
            page(GalleryUi.empty(mActivity, R.drawable.ic_zo_lock,
                    mActivity.getString(R.string.zo_vault_page),
                    mActivity.getString(R.string.zo_vault_text),
                    mActivity.getString(R.string.zo_vault_unlock), v -> mHost.unlockVault()));
            return;
        }
        if (files.isEmpty()) {
            page(GalleryUi.empty(mActivity, R.drawable.ic_zo_lock_open,
                    mActivity.getString(R.string.zo_vault_empty),
                    mActivity.getString(R.string.zo_vault_how), null, null));
            return;
        }
        LinearLayout row = null;
        for (int i = 0; i < files.size(); i++) {
            if (i % COLUMNS == 0) row = gridRow();
            File file = files.get(i);
            Uri uri = FileProvider.getUriForFile(
                    mActivity, "com.android.gallery3d.fileprovider", file);
            FrameLayout tile = tile(row, uri, null);
            tile.setContentDescription(file.getName());
            tile.setOnClickListener(v -> mHost.openVaultFile(file));
            ImageView back = GalleryUi.iconButton(mActivity, R.drawable.ic_zo_restore,
                    mActivity.getString(R.string.zo_restore), 0x99000000, Color.WHITE);
            back.setOnClickListener(v -> mHost.restoreVaultFile(file));
            tile.addView(back, new FrameLayout.LayoutParams(
                    dp(40), dp(40), Gravity.BOTTOM | Gravity.END));
        }
        fill(row);
        note(R.string.zo_vault_note);
    }

    // ---- Trash ------------------------------------------------------------------------------

    private void renderTrash(ZeroOneMediaStore.CleanupReport report) {
        if (report.trashedUris.isEmpty()) {
            page(GalleryUi.empty(mActivity, R.drawable.ic_zo_delete,
                    mActivity.getString(R.string.zo_trash_empty),
                    mActivity.getString(R.string.zo_trash_text), null, null));
            return;
        }
        LinearLayout actions = new LinearLayout(mActivity);
        TextView restore = GalleryUi.button(
                mActivity, mActivity.getString(R.string.zo_restore_all), true);
        restore.setOnClickListener(v -> mHost.trash(report.trashedUris, false));
        TextView delete = GalleryUi.button(
                mActivity, mActivity.getString(R.string.zo_trash_delete_all), false);
        delete.setTextColor(ZeroOnePalette.danger(mActivity));
        delete.setOnClickListener(v -> mHost.deleteForever(report.trashedUris));
        actions.addView(restore, GalleryUi.share(mActivity));
        actions.addView(delete, GalleryUi.share(mActivity));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(12);
        mContainer.addView(actions, params);

        long now = System.currentTimeMillis();
        LinearLayout row = null;
        for (int i = 0; i < report.trashedUris.size(); i++) {
            if (i % COLUMNS == 0) row = gridRow();
            Uri uri = report.trashedUris.get(i);
            long expires = report.trashedExpires.get(i);
            CharSequence left = expires > 0 ? DateUtils.getRelativeTimeSpanString(
                    expires, now, DateUtils.DAY_IN_MILLIS) : null;
            FrameLayout tile = tile(row, uri, left);
            tile.setContentDescription(mActivity.getString(R.string.zo_restore)
                    + (left != null ? ", " + left : ""));
            tile.setOnClickListener(v -> mHost.trash(List.of(uri), false));
        }
        fill(row);
        note(R.string.zo_trash_tap);
    }

    // ---- Pieces -----------------------------------------------------------------------------

    private void page(View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(120);
        mContainer.addView(view, params);
    }

    private void note(int text) {
        TextView view = GalleryUi.text(mActivity, mActivity.getString(text), 14f,
                ZeroOnePalette.textSecondary(mActivity), false);
        view.setPadding(dp(8), dp(14), dp(8), dp(8));
        mContainer.addView(view);
    }

    private LinearLayout gridRow() {
        LinearLayout row = new LinearLayout(mActivity);
        mContainer.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void fill(LinearLayout row) {
        while (row != null && row.getChildCount() < COLUMNS) {
            row.addView(new View(mActivity), new LinearLayout.LayoutParams(0, 1, 1f));
        }
    }

    private FrameLayout tile(LinearLayout row, Uri uri, CharSequence label) {
        FrameLayout tile = new FrameLayout(mActivity) {
            @Override
            protected void onMeasure(int width, int height) {
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(
                        MeasureSpec.getSize(width), MeasureSpec.EXACTLY));
            }
        };
        GalleryUi.round(tile, 16f);
        tile.setBackgroundColor(ZeroOnePalette.surfaceMid(mActivity));
        tile.setFocusable(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        params.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(tile, params);

        ImageView image = new ImageView(mActivity);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mThumbnails.execute(() -> {
            Bitmap bitmap = ZeroOneMediaStore.loadThumbnailSync(mActivity, uri, dp(140));
            mMain.post(() -> {
                if (bitmap != null) {
                    image.setImageBitmap(bitmap);
                } else {
                    image.setScaleType(ImageView.ScaleType.CENTER);
                    image.setImageResource(R.drawable.ic_zo_broken);
                    image.setImageTintList(ColorStateList.valueOf(
                            ZeroOnePalette.textSecondary(mActivity)));
                }
            });
        });
        if (label != null) {
            TextView text = GalleryUi.text(mActivity, label, 12f, Color.WHITE, true);
            text.setPadding(dp(8), dp(3), dp(8), dp(3));
            text.setBackground(GalleryUi.shape(0x99000000, dp(12)));
            text.setSingleLine(true);
            FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            at.setMargins(dp(4), 0, dp(6), dp(6));
            tile.addView(text, at);
        }
        return tile;
    }

    private int dp(float value) {
        return GalleryUi.dp(mActivity, value);
    }
}
