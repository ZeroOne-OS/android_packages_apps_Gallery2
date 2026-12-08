/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.appcompat.app.AppCompatActivity;

import com.android.gallery3d.R;
import com.android.gallery3d.app.TrimVideo;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen immersive Photo & Video Viewer for ZeroOne Gallery 2.0:
 * - Pinch-to-zoom & double-tap zoom for photos; native playback + TrimVideo handoff for videos
 * - Interactive EXIF Inspector bottom sheet + Privacy Share (strip GPS & EXIF) toggle
 * - 1-tap Share, ZeroOne Studio Editor, Biometric Vault lock, Favorite, and 30-day Trash
 */
public class ZeroOneViewerActivity extends AppCompatActivity {

    public static final String EXTRA_URIS = "zo_uris";
    public static final String EXTRA_NAMES = "zo_names";
    public static final String EXTRA_MIMES = "zo_mimes";
    public static final String EXTRA_IS_VIDEOS = "zo_is_videos";
    public static final String EXTRA_IS_FAVS = "zo_is_favs";
    public static final String EXTRA_SIZES = "zo_sizes";
    public static final String EXTRA_WIDTHS = "zo_widths";
    public static final String EXTRA_HEIGHTS = "zo_heights";
    public static final String EXTRA_INDEX = "zo_index";
    public static final String EXTRA_DISPLAY_NAME = "zo_display_name";
    public static final String EXTRA_FROM_VAULT = "zo_from_vault";

    private static final int REQ_TRASH = 7101;
    private static final int REQ_FAV = 7102;
    private static final int REQ_VAULT_TRASH = 7103;

    private final ExecutorService mExec = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private ArrayList<String> mUris = new ArrayList<>();
    private ArrayList<String> mNames = new ArrayList<>();
    private ArrayList<String> mMimes = new ArrayList<>();
    private boolean[] mIsVideos;
    private boolean[] mIsFavs;
    private long[] mSizes;
    private int[] mWidths;
    private int[] mHeights;
    private int mIndex = 0;
    private boolean mFromVault = false;

    private ImageView mImageView;
    private VideoView mVideoView;
    private TextView mMetaPill;
    private TextView mFavBtn;
    private TextView mPrevBtn;
    private TextView mNextBtn;
    private TextView mEditBtn;
    private LinearLayout mExifSheet;
    private TextView mExifTitle;
    private TextView mExifSub;
    private TextView mExifBody;

    private float mScale = 1f;
    private final Matrix mZoomMatrix = new Matrix();
    private ScaleGestureDetector mScaleDetector;
    private GestureDetector mGestureDetector;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.Theme_ZeroOneGallery);
        super.onCreate(savedInstanceState);
        ZeroOneGalleryStyleEngine.applyActivityChrome(this, true);

        parseIntent(getIntent());
        if (mUris.isEmpty()) {
            finish();
            return;
        }
        buildUi();
        bindCurrent();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mExec.shutdownNow();
    }

    private void parseIntent(Intent intent) {
        if (intent == null) return;
        mFromVault = intent.getBooleanExtra(EXTRA_FROM_VAULT, false);
        ArrayList<String> list = intent.getStringArrayListExtra(EXTRA_URIS);
        if (list != null && !list.isEmpty()) {
            mUris = list;
            mNames = intent.getStringArrayListExtra(EXTRA_NAMES);
            mMimes = intent.getStringArrayListExtra(EXTRA_MIMES);
            mIsVideos = intent.getBooleanArrayExtra(EXTRA_IS_VIDEOS);
            mIsFavs = intent.getBooleanArrayExtra(EXTRA_IS_FAVS);
            mSizes = intent.getLongArrayExtra(EXTRA_SIZES);
            mWidths = intent.getIntArrayExtra(EXTRA_WIDTHS);
            mHeights = intent.getIntArrayExtra(EXTRA_HEIGHTS);
            mIndex = Math.max(0, Math.min(mUris.size() - 1, intent.getIntExtra(EXTRA_INDEX, 0)));
        } else if (intent.getData() != null) {
            mUris.add(intent.getData().toString());
            String name = intent.getStringExtra(EXTRA_DISPLAY_NAME);
            mNames.add(name != null ? name : "Media");
            String mime = intent.getType();
            mMimes.add(mime != null ? mime : "");
            boolean isVid = mime != null && mime.startsWith("video/");
            mIsVideos = new boolean[]{isVid};
            mIsFavs = new boolean[]{false};
            mSizes = new long[]{0L};
            mWidths = new int[]{0};
            mHeights = new int[]{0};
            mIndex = 0;
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF050608);

        mImageView = new ImageView(this);
        mImageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(mImageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mScaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector d) {
                        mScale = Math.max(1f, Math.min(4f, mScale * d.getScaleFactor()));
                        mImageView.setScaleX(mScale);
                        mImageView.setScaleY(mScale);
                        return true;
                    }
                });
        mGestureDetector = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        mScale = mScale > 1.2f ? 1f : 2.2f;
                        mImageView.animate().scaleX(mScale).scaleY(mScale).setDuration(180).start();
                        return true;
                    }
                });
        mImageView.setOnTouchListener((v, ev) -> {
            mScaleDetector.onTouchEvent(ev);
            mGestureDetector.onTouchEvent(ev);
            return true;
        });

        mVideoView = new VideoView(this);
        mVideoView.setVisibility(View.GONE);
        mVideoView.setOnClickListener(v -> {
            if (mVideoView.isPlaying()) mVideoView.pause();
            else mVideoView.start();
        });
        root.addView(mVideoView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        // Top Floating Ceramic Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(14), dp(12), dp(8));

        TextView back = buildTopPill("←");
        back.setOnClickListener(v -> finish());
        topBar.addView(back);

        mMetaPill = buildTopPill("Media ⓘ");
        mMetaPill.setOnClickListener(v -> toggleExifSheet());
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                0, dp(38), 1f);
        metaLp.setMargins(dp(8), 0, dp(8), 0);
        mMetaPill.setSingleLine(true);
        topBar.addView(mMetaPill, metaLp);

        mFavBtn = buildTopPill("♥");
        mFavBtn.setOnClickListener(v -> toggleFavorite());
        topBar.addView(mFavBtn);
        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        // Prev / Next Floating Arrows (when browsing multiple items)
        if (mUris.size() > 1) {
            TextView prev = buildTopPill("‹");
            mPrevBtn = prev;
            prev.setOnClickListener(v -> step(-1));
            FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(
                    dp(38), dp(38), Gravity.START | Gravity.CENTER_VERTICAL);
            pLp.setMarginStart(dp(10));
            root.addView(prev, pLp);

            TextView next = buildTopPill("›");
            mNextBtn = next;
            next.setOnClickListener(v -> step(1));
            FrameLayout.LayoutParams nLp = new FrameLayout.LayoutParams(
                    dp(38), dp(38), Gravity.END | Gravity.CENTER_VERTICAL);
            nLp.setMarginEnd(dp(10));
            root.addView(next, nLp);
        }

        // Bottom Floating Action Dock
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setPadding(dp(8), dp(6), dp(8), dp(6));
        ZeroOneGalleryStyleEngine.applyDarkOverlayPill(dock, 30f);

        dock.addView(buildDockAction(getString(R.string.zo_action_share), v -> shareCurrent()),
                dockItemLp());

        mEditBtn = buildDockAction(getString(R.string.zo_action_edit), v -> editOrTrimCurrent());
        dock.addView(mEditBtn, dockItemLp());

        dock.addView(buildDockAction("EXIF", v -> toggleExifSheet()), dockItemLp());

        if (!mFromVault) {
            dock.addView(buildDockAction(getString(R.string.zo_action_vault),
                    v -> moveToVault()), dockItemLp());
            TextView trash = buildDockAction(getString(R.string.zo_action_trash),
                    v -> trashCurrent());
            trash.setTextColor(0xFFFF7A82);
            dock.addView(trash, dockItemLp());
        }

        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58), Gravity.BOTTOM);
        dockLp.setMargins(dp(14), 0, dp(14), dp(18));
        root.addView(dock, dockLp);

        // EXIF Metadata & Privacy Drawer
        mExifSheet = new LinearLayout(this);
        mExifSheet.setOrientation(LinearLayout.VERTICAL);
        mExifSheet.setPadding(dp(18), dp(16), dp(18), dp(18));
        mExifSheet.setVisibility(View.GONE);
        ZeroOneGalleryStyleEngine.applyCardSurface(mExifSheet, 26f);

        LinearLayout eTop = new LinearLayout(this);
        eTop.setOrientation(LinearLayout.HORIZONTAL);
        eTop.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout eCol = new LinearLayout(this);
        eCol.setOrientation(LinearLayout.VERTICAL);
        mExifTitle = new TextView(this);
        mExifTitle.setTextSize(15f);
        mExifTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        mExifTitle.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        eCol.addView(mExifTitle);
        mExifSub = new TextView(this);
        mExifSub.setTextSize(12f);
        mExifSub.setTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));
        eCol.addView(mExifSub);
        eTop.addView(eCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeExif = new TextView(this);
        closeExif.setText("✕");
        closeExif.setPadding(dp(10), dp(6), dp(10), dp(6));
        ZeroOneGalleryStyleEngine.applyPillSurface(closeExif, false);
        closeExif.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        closeExif.setOnClickListener(v -> mExifSheet.setVisibility(View.GONE));
        eTop.addView(closeExif);
        mExifSheet.addView(eTop);

        mExifBody = new TextView(this);
        mExifBody.setTextSize(12.5f);
        mExifBody.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        mExifBody.setPadding(0, dp(12), 0, dp(12));
        mExifBody.setLineSpacing(dp(3), 1f);
        mExifSheet.addView(mExifBody);

        LinearLayout privRow = new LinearLayout(this);
        privRow.setOrientation(LinearLayout.HORIZONTAL);
        privRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView privLabel = new TextView(this);
        privLabel.setText(R.string.zo_privacy_share_title);
        privLabel.setTextSize(13f);
        privLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        privLabel.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        privRow.addView(privLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch privSw = new Switch(this);
        privSw.setChecked(ZeroOneGalleryPrefs.isPrivacyStripEnabled(this));
        privSw.setOnCheckedChangeListener((b, c) ->
                ZeroOneGalleryPrefs.setPrivacyStripEnabled(this, c));
        privRow.addView(privSw);
        mExifSheet.addView(privRow);

        FrameLayout.LayoutParams exifLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        exifLp.setMargins(dp(12), 0, dp(12), dp(16));
        root.addView(mExifSheet, exifLp);

        setContentView(root);
    }

    private void bindCurrent() {
        if (mIndex < 0 || mIndex >= mUris.size()) {
            finish();
            return;
        }
        mScale = 1f;
        mImageView.setScaleX(1f);
        mImageView.setScaleY(1f);
        mZoomMatrix.reset();
        mExifSheet.setVisibility(View.GONE);

        Uri uri = Uri.parse(mUris.get(mIndex));
        String name = (mNames != null && mIndex < mNames.size()) ? mNames.get(mIndex) : "Media";
        boolean isVideo = mIsVideos != null && mIndex < mIsVideos.length && mIsVideos[mIndex];
        boolean isFav = mIsFavs != null && mIndex < mIsFavs.length && mIsFavs[mIndex];
        long size = mSizes != null && mIndex < mSizes.length ? mSizes[mIndex] : 0L;
        int w = mWidths != null && mIndex < mWidths.length ? mWidths[mIndex] : 0;
        int h = mHeights != null && mIndex < mHeights.length ? mHeights[mIndex] : 0;

        mMetaPill.setText(name + " ⓘ");
        mFavBtn.setTextColor(isFav ? 0xFFFF6B81 : Color.WHITE);
        mFavBtn.setVisibility(mFromVault ? View.GONE : View.VISIBLE);
        mEditBtn.setText(isVideo ? getString(R.string.zo_action_trim)
                : getString(R.string.zo_action_edit));

        if (isVideo) {
            mImageView.setVisibility(View.GONE);
            mVideoView.setVisibility(View.VISIBLE);
            mVideoView.setVideoURI(uri);
            mVideoView.start();
        } else {
            if (mVideoView.isPlaying()) mVideoView.stopPlayback();
            mVideoView.setVisibility(View.GONE);
            mImageView.setVisibility(View.VISIBLE);
            mImageView.setImageBitmap(null);
            final int boundIdx = mIndex;
            mExec.execute(() -> {
                int rot = ZeroOnePrivacyShare.readOrientationDegrees(this, uri);
                Bitmap bmp = ZeroOneMediaStore.decodeSampledBitmap(this, uri, 1600);
                if (bmp != null && rot != 0) {
                    Matrix m = new Matrix();
                    m.postRotate(rot);
                    Bitmap rotated = Bitmap.createBitmap(
                            bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                    if (rotated != bmp) bmp.recycle();
                    bmp = rotated;
                }
                final Bitmap finalBmp = bmp;
                mMain.post(() -> {
                    if (boundIdx == mIndex && finalBmp != null) {
                        mImageView.setImageBitmap(finalBmp);
                    }
                });
            });
        }

        mExifTitle.setText(name);
        mExifSub.setText(size > 0 ? ZeroOneMediaStore.formatBytes(size) : "");
        mExifBody.setText(R.string.zo_loading_exif);
        final int boundIdx = mIndex;
        mExec.execute(() -> {
            ZeroOnePrivacyShare.ExifSummary exif =
                    ZeroOnePrivacyShare.readExif(this, uri, w, h);
            mMain.post(() -> {
                if (boundIdx == mIndex) {
                    mExifBody.setText("Camera: " + exif.camera
                            + "\nOptics: " + exif.optics
                            + "\nResolution: " + exif.resolution
                            + "\nLocation: " + exif.location);
                }
            });
        });
    }

    private void step(int delta) {
        if (mUris.size() <= 1) return;
        mIndex = (mIndex + delta + mUris.size()) % mUris.size();
        bindCurrent();
    }

    private void toggleExifSheet() {
        mExifSheet.setVisibility(
                mExifSheet.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
    }

    private void shareCurrent() {
        Uri uri = Uri.parse(mUris.get(mIndex));
        String mime = mMimes != null && mIndex < mMimes.size() ? mMimes.get(mIndex) : "";
        boolean isVid = mIsVideos != null && mIndex < mIsVideos.length && mIsVideos[mIndex];
        mExec.execute(() -> {
            Intent send = ZeroOnePrivacyShare.buildShareIntent(this, uri, mime, isVid);
            mMain.post(() -> {
                if (!isVid && ZeroOneGalleryPrefs.isPrivacyStripEnabled(this)) {
                    Toast.makeText(this, R.string.zo_privacy_share_toast,
                            Toast.LENGTH_SHORT).show();
                }
                startActivity(Intent.createChooser(send, getString(R.string.zo_action_share)));
            });
        });
    }

    private void editOrTrimCurrent() {
        Uri uri = Uri.parse(mUris.get(mIndex));
        boolean isVid = mIsVideos != null && mIndex < mIsVideos.length && mIsVideos[mIndex];
        if (isVid) {
            Intent trim = new Intent(this, TrimVideo.class);
            trim.setAction("com.android.camera.action.TRIM");
            trim.setDataAndType(uri, "video/*");
            trim.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(trim);
            } catch (Exception e) {
                Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
            }
        } else {
            Intent edit = new Intent(this, ZeroOneStudioEditorActivity.class);
            edit.setData(uri);
            edit.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(edit);
        }
    }

    private void toggleFavorite() {
        if (mFromVault || mIsFavs == null || mIndex >= mIsFavs.length) return;
        boolean next = !mIsFavs[mIndex];
        PendingIntent pi = ZeroOneMediaStore.createFavoriteIntent(
                this, Uri.parse(mUris.get(mIndex)), next);
        if (pi == null) return;
        try {
            startIntentSenderForResult(pi.getIntentSender(), REQ_FAV, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException ignored) {}
    }

    private void moveToVault() {
        Uri uri = Uri.parse(mUris.get(mIndex));
        String name = (mNames != null && mIndex < mNames.size()) ? mNames.get(mIndex) : "photo.jpg";
        mExec.execute(() -> {
            File copied = ZeroOneVaultManager.copyToVault(this, uri, name);
            mMain.post(() -> {
                if (copied == null) {
                    Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(this, R.string.zo_vault_moved_toast, Toast.LENGTH_SHORT).show();
                PendingIntent pi = ZeroOneMediaStore.createTrashIntent(
                        this, Collections.singletonList(uri), true);
                if (pi != null) {
                    try {
                        startIntentSenderForResult(
                                pi.getIntentSender(), REQ_VAULT_TRASH, null, 0, 0, 0);
                    } catch (IntentSender.SendIntentException ignored) {}
                }
            });
        });
    }

    private void trashCurrent() {
        Uri uri = Uri.parse(mUris.get(mIndex));
        PendingIntent pi = ZeroOneMediaStore.createTrashIntent(
                this, Collections.singletonList(uri), true);
        if (pi == null) return;
        try {
            startIntentSenderForResult(pi.getIntentSender(), REQ_TRASH, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException ignored) {}
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK) return;
        if (requestCode == REQ_FAV && mIsFavs != null && mIndex < mIsFavs.length) {
            mIsFavs[mIndex] = !mIsFavs[mIndex];
            mFavBtn.setTextColor(mIsFavs[mIndex] ? 0xFFFF6B81 : Color.WHITE);
        } else if (requestCode == REQ_TRASH || requestCode == REQ_VAULT_TRASH) {
            removeCurrentAndShowNext();
        }
    }

    /**
     * Drops the item that was just trashed or moved to the vault and shows the one after it
     * (or the one before, when it was the last). Closes the viewer only when nothing is left.
     */
    private void removeCurrentAndShowNext() {
        int removed = mIndex;
        if (mUris == null || removed < 0 || removed >= mUris.size() || mUris.size() <= 1) {
            finish();
            return;
        }
        mUris.remove(removed);
        if (mNames != null && removed < mNames.size()) mNames.remove(removed);
        if (mMimes != null && removed < mMimes.size()) mMimes.remove(removed);
        mIsVideos = removeAt(mIsVideos, removed);
        mIsFavs = removeAt(mIsFavs, removed);
        mSizes = removeAt(mSizes, removed);
        mWidths = removeAt(mWidths, removed);
        mHeights = removeAt(mHeights, removed);

        if (mVideoView.isPlaying()) mVideoView.stopPlayback();
        mIndex = Math.min(removed, mUris.size() - 1);
        if (mUris.size() <= 1) {
            if (mPrevBtn != null) mPrevBtn.setVisibility(View.GONE);
            if (mNextBtn != null) mNextBtn.setVisibility(View.GONE);
        }
        bindCurrent();
    }

    private static boolean[] removeAt(boolean[] src, int index) {
        if (src == null || index < 0 || index >= src.length) return src;
        boolean[] out = new boolean[src.length - 1];
        System.arraycopy(src, 0, out, 0, index);
        System.arraycopy(src, index + 1, out, index, src.length - index - 1);
        return out;
    }

    private static long[] removeAt(long[] src, int index) {
        if (src == null || index < 0 || index >= src.length) return src;
        long[] out = new long[src.length - 1];
        System.arraycopy(src, 0, out, 0, index);
        System.arraycopy(src, index + 1, out, index, src.length - index - 1);
        return out;
    }

    private static int[] removeAt(int[] src, int index) {
        if (src == null || index < 0 || index >= src.length) return src;
        int[] out = new int[src.length - 1];
        System.arraycopy(src, 0, out, 0, index);
        System.arraycopy(src, index + 1, out, index, src.length - index - 1);
        return out;
    }

    private TextView buildTopPill(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(14), dp(8), dp(14), dp(8));
        ZeroOneGalleryStyleEngine.applyDarkOverlayPill(tv, 999f);
        return tv;
    }

    private TextView buildDockAction(String text, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11.5f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setTextColor(0xFFF2F3F8);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(listener);
        return tv;
    }

    private LinearLayout.LayoutParams dockItemLp() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
    }

    private int dp(float v) {
        return ZeroOneGalleryStyleEngine.dpInt(this, v);
    }
}
