/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.android.gallery3d.R;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import org.zeroone.support.appstyle.ZeroOnePalette;
import org.zeroone.support.appstyle.ZeroOneSheet;

/**
 * Sends pictures and videos to another app, with the choice to leave out where and with what they
 * were taken right there.
 */
final class GalleryShareSheet {

    /** What is sent. */
    static final class Item {
        final Uri uri;
        final String mime;
        final boolean video;

        Item(Uri uri, String mime, boolean video) {
            this.uri = uri;
            this.mime = mime;
            this.video = video;
        }
    }

    private static final int APPS = 5;
    private static final int PER_ROW = 3;

    private final Activity mActivity;
    private final Executor mExecutor;
    private final List<Item> mItems;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private ZeroOneSheet mSheet;
    private boolean mSending;

    private GalleryShareSheet(Activity activity, Executor executor, List<Item> items) {
        mActivity = activity;
        mExecutor = executor;
        mItems = items;
    }

    static ZeroOneSheet show(Activity activity, ViewGroup root, Executor executor,
            List<Item> items, Runnable onClosed) {
        GalleryShareSheet share = new GalleryShareSheet(activity, executor, items);
        share.mSheet = new ZeroOneSheet(activity);
        share.fill();
        share.mSheet.show(root, onClosed);
        return share.mSheet;
    }

    private void fill() {
        mSheet.addTitle(mActivity.getString(R.string.zo_action_share)
                + (mItems.size() > 1 ? " · " + mItems.size() : ""));
        LinearLayout content = mSheet.content();
        if (hasPicture()) content.addView(privacyRow());

        List<ResolveInfo> apps = apps();
        LinearLayout row = null;
        int count = Math.min(APPS, apps.size());
        for (int i = 0; i <= count; i++) {
            if (i % PER_ROW == 0) {
                row = new LinearLayout(mActivity);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                params.topMargin = GalleryUi.dp(mActivity, 8f);
                content.addView(row, params);
            }
            if (i < count) {
                ResolveInfo app = apps.get(i);
                row.addView(appTile(app), GalleryUi.share(mActivity));
            } else {
                row.addView(GalleryUi.tile(mActivity, R.drawable.ic_zo_more,
                        mActivity.getString(R.string.zo_more),
                        ZeroOnePalette.surfaceHigh(mActivity),
                        ZeroOnePalette.textPrimary(mActivity), v -> send(null)),
                        GalleryUi.share(mActivity));
            }
        }
        while (row != null && row.getChildCount() < PER_ROW) {
            row.addView(new View(mActivity), GalleryUi.share(mActivity));
        }
    }

    private boolean hasPicture() {
        for (Item item : mItems) {
            if (!item.video) return true;
        }
        return false;
    }

    private String type() {
        boolean picture = hasPicture();
        boolean video = false;
        for (Item item : mItems) video |= item.video;
        return picture && video ? "*/*" : video ? "video/*" : "image/*";
    }

    private List<ResolveInfo> apps() {
        Intent intent = new Intent(mItems.size() > 1
                ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND).setType(type());
        List<ResolveInfo> out = new ArrayList<>();
        for (ResolveInfo info : mActivity.getPackageManager().queryIntentActivities(
                intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY))) {
            if (!info.activityInfo.packageName.equals(mActivity.getPackageName())
                    && info.activityInfo.exported) {
                out.add(info);
            }
        }
        return out;
    }

    private View privacyRow() {
        LinearLayout row = new LinearLayout(mActivity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int side = GalleryUi.dp(mActivity, 16f);
        row.setPadding(side, GalleryUi.dp(mActivity, 12f), side, GalleryUi.dp(mActivity, 12f));
        row.setBackground(GalleryUi.pressable(
                mActivity, ZeroOnePalette.surfaceHigh(mActivity), 22f));
        LinearLayout words = new LinearLayout(mActivity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(GalleryUi.text(mActivity, mActivity.getString(
                R.string.zo_share_private_title), 15.5f,
                ZeroOnePalette.textPrimary(mActivity), true));
        TextView effect = GalleryUi.text(mActivity, "", 13.5f,
                ZeroOnePalette.textSecondary(mActivity), false);
        words.addView(effect);
        row.addView(words, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch toggle = new Switch(mActivity);
        toggle.setClickable(false);
        toggle.setFocusable(false);
        toggle.setChecked(ZeroOneGalleryPrefs.isPrivacyStripEnabled(mActivity));
        row.addView(toggle);
        Runnable explain = () -> effect.setText(toggle.isChecked()
                ? R.string.zo_share_private_on : R.string.zo_share_private_off);
        explain.run();
        row.setOnClickListener(v -> {
            toggle.toggle();
            ZeroOneGalleryPrefs.setPrivacyStripEnabled(mActivity, toggle.isChecked());
            explain.run();
        });
        return row;
    }

    private View appTile(ResolveInfo app) {
        PackageManager packages = mActivity.getPackageManager();
        CharSequence label = app.loadLabel(packages);
        LinearLayout tile = GalleryUi.tile(mActivity, R.drawable.ic_zo_image, label,
                ZeroOnePalette.surfaceHigh(mActivity), ZeroOnePalette.textPrimary(mActivity),
                v -> send(new ComponentName(app.activityInfo.packageName, app.activityInfo.name)));
        ImageView icon = (ImageView) tile.getChildAt(0);
        icon.setImageTintList(null);
        icon.setImageDrawable(null);
        ViewGroup.LayoutParams size = icon.getLayoutParams();
        size.width = GalleryUi.dp(mActivity, 34f);
        size.height = GalleryUi.dp(mActivity, 34f);
        mExecutor.execute(() -> {
            Drawable drawable = app.loadIcon(packages);
            mMain.post(() -> icon.setImageDrawable(drawable));
        });
        return tile;
    }

    /** @param target the app to send to, or null to choose from all of them */
    private void send(ComponentName target) {
        if (mSending) return;
        mSending = true;
        boolean strip = ZeroOneGalleryPrefs.isPrivacyStripEnabled(mActivity);
        mExecutor.execute(() -> {
            ArrayList<Uri> streams = new ArrayList<>(mItems.size());
            for (Item item : mItems) {
                Uri uri = item.uri;
                if (strip && !item.video) {
                    uri = ZeroOnePrivacyShare.createStrippedJpegUri(mActivity, item.uri);
                    if (uri == null) {
                        // Never send the original instead: its place would go with it
                        mMain.post(() -> {
                            mSending = false;
                            toast(R.string.zo_share_private_failed);
                        });
                        return;
                    }
                }
                streams.add(uri);
            }
            String mime = mItems.size() == 1 && !(strip && !mItems.get(0).video)
                    && !TextUtils.isEmpty(mItems.get(0).mime) ? mItems.get(0).mime : type();
            mMain.post(() -> start(streams, mime, target));
        });
    }

    private void start(ArrayList<Uri> streams, String mime, ComponentName target) {
        mSending = false;
        if (mActivity.isFinishing() || mActivity.isDestroyed()) return;
        Intent send;
        if (streams.size() == 1) {
            send = new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, streams.get(0));
        } else {
            send = new Intent(Intent.ACTION_SEND_MULTIPLE)
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, streams);
        }
        ClipData clip = ClipData.newRawUri(null, streams.get(0));
        for (int i = 1; i < streams.size(); i++) clip.addItem(new ClipData.Item(streams.get(i)));
        send.setClipData(clip);
        send.setType(mime);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            mActivity.startActivity(target != null
                    ? send.setComponent(target)
                    : Intent.createChooser(send, mActivity.getString(R.string.zo_action_share)));
            mSheet.close();
        } catch (RuntimeException e) {
            toast(R.string.zo_action_failed);
        }
    }

    private void toast(int text) {
        Toast.makeText(mActivity, text, Toast.LENGTH_SHORT).show();
    }
}
