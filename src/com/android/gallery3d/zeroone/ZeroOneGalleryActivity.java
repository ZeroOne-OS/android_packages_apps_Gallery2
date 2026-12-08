/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.gallery3d.R;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.zeroone.support.appstyle.ZeroOneTabSwipe;

/**
 * ZeroOne Gallery 2.0 main launcher & picker activity:
 * - Tab 0: Photos Timeline (2/3/4-col dynamic grid, smart filter chips, Memories banner)
 * - Tab 1: Albums Bento Grid (2-col sculpted cards, long-press to pin/unpin)
 * - Tab 2: Utilities & Biometric Private Vault (Privacy Share, Duplicate/Screenshot cleaner, Trash)
 * - Floating pill bottom dock + detached squircle Camera FAB
 */
public class ZeroOneGalleryActivity extends AppCompatActivity {

    private static final int REQ_MEDIA_PERMS = 7001;
    private static final int REQ_MEDIASTORE_ACTION = 7002;

    private final ExecutorService mLoadExec = Executors.newSingleThreadExecutor();
    private final ExecutorService mThumbExec = Executors.newFixedThreadPool(4);
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private boolean mPickerMode;
    private int mActiveTab = 0; // 0=Photos, 1=Albums, 2=Utilities
    private String mActiveFilter = "all";
    private boolean mVaultUnlocked = false;

    private final List<ZeroOneMediaStore.MediaItem> mAllMedia = new ArrayList<>();
    private final List<ZeroOneMediaStore.MediaItem> mFilteredMedia = new ArrayList<>();
    private final List<ZeroOneMediaStore.AlbumSummary> mAlbums = new ArrayList<>();
    private ZeroOneMediaStore.CleanupReport mCleanup = new ZeroOneMediaStore.CleanupReport();
    private final List<File> mVaultFiles = new ArrayList<>();

    private FrameLayout mRoot;
    private LinearLayout mTopBar;
    private TextView mHeaderTitle;
    private TextView mDensityBtn;
    private TextView mVaultQuickBtn;

    private HorizontalScrollView mChipScroller;
    private LinearLayout mChipRow;
    private final List<TextView> mFilterChipViews = new ArrayList<>();

    private RecyclerView mPhotosRecycler;
    private GridLayoutManager mGridLayoutManager;
    private PhotoGridAdapter mPhotoAdapter;
    private TextView mEmptyText;

    private ScrollView mAlbumsScroll;
    private LinearLayout mAlbumsContainer;

    private ScrollView mUtilsScroll;
    private LinearLayout mUtilsContainer;

    private LinearLayout mBottomDockCapsule;
    private TextView mNavPhotos;
    private TextView mNavAlbums;
    private TextView mNavUtilities;
    private TextView mCameraFab;
    private ZeroOneTabSwipe mTabSwipe;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.Theme_ZeroOneGallery);
        super.onCreate(savedInstanceState);
        mTabSwipe = new ZeroOneTabSwipe(this,
            new ZeroOneTabSwipe.Callback() {
                @Override
                public boolean isSwipeEnabled() {
                    return canSwipeTabs();
                }

                @Override
                public boolean onSwipe(int direction) {
                    return selectAdjacentTab(direction);
                }
            });

        Intent intent = getIntent();
        String action = intent != null ? intent.getAction() : null;
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            Intent viewer = new Intent(this, ZeroOneViewerActivity.class);
            viewer.setDataAndType(intent.getData(), intent.getType());
            viewer.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(viewer);
            finish();
            return;
        }
        mPickerMode = Intent.ACTION_GET_CONTENT.equals(action) || Intent.ACTION_PICK.equals(action);

        buildUi();
        applySurfaces();
        ensurePermissionsAndLoad();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (mTabSwipe != null && mTabSwipe.onDispatchTouchEvent(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    /** Tabs follow a swipe only with the dock shown (not when picking media for another app). */
    private boolean canSwipeTabs() {
        if (mPickerMode) {
            return false;
        } else if (mBottomDockCapsule == null
                || mBottomDockCapsule.getVisibility() != View.VISIBLE) {
            return false;
        } else {
            return !isFinishing() && !isDestroyed();
        }
    }

    /**
     * Moves to the Photos, Albums or Utilities tab next to the current one.
     *
     * @param direction +1 for the next tab, -1 for the previous one
     * @return whether the tab changed
     */
    private boolean selectAdjacentTab(int direction) {
        if (direction != 1 && direction != -1) {
            return false;
        }
        int target = mActiveTab + direction;
        if (target < 0 || target > 2) {
            return false;
        }
        switchTab(target);
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySurfaces();
        if (hasMediaPermission()) {
            reloadMedia();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Auto-lock biometric vault whenever leaving Gallery
        if (mVaultUnlocked) {
            mVaultUnlocked = false;
            if (mActiveTab == 2) renderUtilities();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mLoadExec.shutdownNow();
        mThumbExec.shutdownNow();
    }

    private void buildUi() {
        mRoot = new FrameLayout(this);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);

        // Editorial Header
        mTopBar = new LinearLayout(this);
        mTopBar.setOrientation(LinearLayout.HORIZONTAL);
        mTopBar.setGravity(Gravity.CENTER_VERTICAL);
        mTopBar.setPadding(dp(18), dp(12), dp(14), dp(8));

        mHeaderTitle = new TextView(this);
        mHeaderTitle.setText(mPickerMode ? R.string.zo_pick_media : R.string.zo_gallery_title);
        mHeaderTitle.setTextSize(25f);
        mHeaderTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        mTopBar.addView(mHeaderTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mDensityBtn = buildHeaderCircleBtn(ZeroOneGalleryPrefs.getGridColumns(this) + "×");
        mDensityBtn.setOnClickListener(v -> {
            int cols = ZeroOneGalleryPrefs.cycleGridColumns(this);
            mDensityBtn.setText(cols + "×");
            mGridLayoutManager.setSpanCount(cols);
            mPhotoAdapter.notifyDataSetChanged();
            Toast.makeText(this, getString(R.string.zo_grid_cols_toast, cols),
                    Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        iconLp.setMarginEnd(dp(6));
        mTopBar.addView(mDensityBtn, iconLp);

        mVaultQuickBtn = buildHeaderCircleBtn("🔒");
        mVaultQuickBtn.setOnClickListener(v -> switchTab(2));
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        vLp.setMarginEnd(dp(6));
        mTopBar.addView(mVaultQuickBtn, vLp);

        column.addView(mTopBar);

        // Smart Filter Chips
        mChipScroller = new HorizontalScrollView(this);
        mChipScroller.setHorizontalScrollBarEnabled(false);
        mChipRow = new LinearLayout(this);
        mChipRow.setOrientation(LinearLayout.HORIZONTAL);
        mChipRow.setPadding(dp(14), dp(2), dp(14), dp(8));

        String[][] chips = {
                {"all", getString(R.string.zo_filter_all)},
                {"fav", getString(R.string.zo_filter_fav)},
                {"video", getString(R.string.zo_filter_videos)},
                {"hdr", getString(R.string.zo_filter_hdr)},
                {"screenshot", getString(R.string.zo_filter_screenshots)},
        };
        for (String[] def : chips) {
            TextView tv = new TextView(this);
            tv.setTag(def[0]);
            tv.setText(def[1]);
            tv.setTextSize(12f);
            tv.setTypeface(null, android.graphics.Typeface.BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(13), dp(6), dp(13), dp(6));
            tv.setOnClickListener(v -> {
                mActiveFilter = def[0];
                applyFilterAndRefresh();
                updateChipStyles();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(33));
            lp.setMarginEnd(dp(7));
            mChipRow.addView(tv, lp);
            mFilterChipViews.add(tv);
        }
        mChipScroller.addView(mChipRow);
        column.addView(mChipScroller);

        // Content Stack
        FrameLayout contentStack = new FrameLayout(this);

        // Tab 0: Photos RecyclerView
        mPhotosRecycler = new RecyclerView(this);
        mGridLayoutManager = new GridLayoutManager(this, ZeroOneGalleryPrefs.getGridColumns(this));
        mPhotosRecycler.setLayoutManager(mGridLayoutManager);
        mPhotosRecycler.setClipToPadding(false);
        mPhotosRecycler.setPadding(dp(10), dp(4), dp(10), dp(16));
        mPhotoAdapter = new PhotoGridAdapter();
        mPhotosRecycler.setAdapter(mPhotoAdapter);
        contentStack.addView(mPhotosRecycler, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mEmptyText = new TextView(this);
        mEmptyText.setGravity(Gravity.CENTER);
        mEmptyText.setTextSize(14f);
        mEmptyText.setText(R.string.zo_empty_media);
        mEmptyText.setVisibility(View.GONE);
        contentStack.addView(mEmptyText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Tab 1: Albums Bento Scroll
        mAlbumsScroll = new ScrollView(this);
        mAlbumsScroll.setClipToPadding(false);
        mAlbumsScroll.setVisibility(View.GONE);
        mAlbumsContainer = new LinearLayout(this);
        mAlbumsContainer.setOrientation(LinearLayout.VERTICAL);
        mAlbumsContainer.setPadding(dp(14), dp(4), dp(14), dp(16));
        mAlbumsScroll.addView(mAlbumsContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        contentStack.addView(mAlbumsScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Tab 2: Utilities & Vault Scroll
        mUtilsScroll = new ScrollView(this);
        mUtilsScroll.setClipToPadding(false);
        mUtilsScroll.setVisibility(View.GONE);
        mUtilsContainer = new LinearLayout(this);
        mUtilsContainer.setOrientation(LinearLayout.VERTICAL);
        mUtilsContainer.setPadding(dp(14), dp(4), dp(14), dp(16));
        mUtilsScroll.addView(mUtilsContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        contentStack.addView(mUtilsScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        column.addView(contentStack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        mRoot.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating Bottom Dock + Detached Squircle Camera FAB
        if (!mPickerMode) {
            LinearLayout dockRow = new LinearLayout(this);
            dockRow.setOrientation(LinearLayout.HORIZONTAL);
            dockRow.setGravity(Gravity.CENTER_VERTICAL);

            mBottomDockCapsule = new LinearLayout(this);
            mBottomDockCapsule.setOrientation(LinearLayout.HORIZONTAL);
            mBottomDockCapsule.setPadding(dp(5), dp(5), dp(5), dp(5));

            mNavPhotos = buildDockNavItem(getString(R.string.zo_tab_photos), 0);
            mNavAlbums = buildDockNavItem(getString(R.string.zo_tab_albums), 1);
            mNavUtilities = buildDockNavItem(getString(R.string.zo_tab_utilities), 2);
            mBottomDockCapsule.addView(mNavPhotos, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            mBottomDockCapsule.addView(mNavAlbums, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            mBottomDockCapsule.addView(mNavUtilities, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(0, dp(58), 1f);
            capLp.setMarginEnd(dp(10));
            dockRow.addView(mBottomDockCapsule, capLp);

            mCameraFab = new TextView(this);
            mCameraFab.setText("📷");
            mCameraFab.setTextSize(20f);
            mCameraFab.setGravity(Gravity.CENTER);
            mCameraFab.setOnClickListener(v -> launchCamera());
            dockRow.addView(mCameraFab, new LinearLayout.LayoutParams(dp(58), dp(58)));

            FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM);
            dockLp.setMargins(dp(14), 0, dp(14), dp(16));
            mRoot.addView(dockRow, dockLp);

            // Clear the dock by its real height (incl. margin and nav bar), not a fixed 96dp.
            org.zeroone.support.appstyle.ZeroOneDockInsets.keepClearOfDock(
                    mPhotosRecycler, dockRow, dp(16), 12f);
            org.zeroone.support.appstyle.ZeroOneDockInsets.keepClearOfDock(
                    mAlbumsScroll, dockRow, 0, 12f);
            org.zeroone.support.appstyle.ZeroOneDockInsets.keepClearOfDock(
                    mUtilsScroll, dockRow, 0, 12f);
        }

        setContentView(mRoot);
    }

    private TextView buildHeaderCircleBtn(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        return tv;
    }

    private TextView buildDockNavItem(String label, int tabIdx) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(v -> switchTab(tabIdx));
        return tv;
    }

    private void switchTab(int tab) {
        mActiveTab = tab;
        mPhotosRecycler.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        mEmptyText.setVisibility((tab == 0 && mFilteredMedia.isEmpty()) ? View.VISIBLE : View.GONE);
        mChipScroller.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        mDensityBtn.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        mAlbumsScroll.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        mUtilsScroll.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);

        if (tab == 0) {
            mHeaderTitle.setText(mActiveFilter.startsWith("album:")
                    ? mActiveFilter.substring(6)
                    : getString(R.string.zo_gallery_title));
        } else if (tab == 1) {
            mHeaderTitle.setText(R.string.zo_tab_albums);
            renderAlbums();
        } else {
            mHeaderTitle.setText(R.string.zo_tab_utilities);
            renderUtilities();
        }
        updateDockStyles();
    }

    private void applySurfaces() {
        ZeroOneGalleryStyleEngine.applyActivityChrome(this, false);
        int bg = ZeroOneGalleryStyleEngine.windowBg(this);
        mRoot.setBackgroundColor(bg);
        mHeaderTitle.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        mEmptyText.setTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));

        ZeroOneGalleryStyleEngine.applyPillSurface(mDensityBtn, false);
        mDensityBtn.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        ZeroOneGalleryStyleEngine.applyPillSurface(mVaultQuickBtn, false);
        mVaultQuickBtn.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));


        updateChipStyles();
        updateDockStyles();
        if (mActiveTab == 1) renderAlbums();
        if (mActiveTab == 2) renderUtilities();
    }

    private void updateChipStyles() {
        for (TextView chip : mFilterChipViews) {
            boolean active = mActiveFilter.equals(chip.getTag());
            ZeroOneGalleryStyleEngine.applyPillSurface(chip, active);
            chip.setTextColor(active
                    ? ZeroOneGalleryStyleEngine.onPrimaryContainer(this)
                    : ZeroOneGalleryStyleEngine.textSecondary(this));
        }
    }

    private void updateDockStyles() {
        if (mBottomDockCapsule == null) return;
        ZeroOneGalleryStyleEngine.applyDockCapsule(mBottomDockCapsule);
        styleDockBtn(mNavPhotos, mActiveTab == 0);
        styleDockBtn(mNavAlbums, mActiveTab == 1);
        styleDockBtn(mNavUtilities, mActiveTab == 2);
        if (mCameraFab != null) {
            ZeroOneGalleryStyleEngine.applyFabSurface(mCameraFab);
            mCameraFab.setTextColor(ZeroOneGalleryStyleEngine.onPrimary(this));
        }
    }

    private void styleDockBtn(TextView tv, boolean active) {
        if (tv == null) return;
        if (active) {
            ZeroOneGalleryStyleEngine.applyPillSurface(tv, true);
            tv.setTextColor(ZeroOneGalleryStyleEngine.onPrimaryContainer(this));
        } else {
            tv.setBackground(null);
            tv.setElevation(0f);
            tv.setTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));
        }
    }

    private boolean useGranularMediaPermissions() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && getApplicationInfo().targetSdkVersion >= Build.VERSION_CODES.TIRAMISU;
    }

    private boolean hasMediaPermission() {
        if (useGranularMediaPermissions()) {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void ensurePermissionsAndLoad() {
        if (hasMediaPermission()) {
            reloadMedia();
            return;
        }
        String[] perms = useGranularMediaPermissions()
                ? new String[]{
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.ACCESS_MEDIA_LOCATION}
                : new String[]{
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.ACCESS_MEDIA_LOCATION};
        ActivityCompat.requestPermissions(this, perms, REQ_MEDIA_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MEDIA_PERMS && hasMediaPermission()) {
            reloadMedia();
        }
    }

    private void reloadMedia() {
        mLoadExec.execute(() -> {
            List<ZeroOneMediaStore.MediaItem> all = ZeroOneMediaStore.queryAllMedia(this);
            List<ZeroOneMediaStore.AlbumSummary> albums =
                    ZeroOneMediaStore.buildAlbums(this, all);
            ZeroOneMediaStore.CleanupReport report =
                    ZeroOneMediaStore.scanUtilities(this, all);
            List<File> vault = ZeroOneVaultManager.listVaultFiles(this);

            mMain.post(() -> {
                mAllMedia.clear();
                mAllMedia.addAll(all);
                mAlbums.clear();
                mAlbums.addAll(albums);
                mCleanup = report;
                mVaultFiles.clear();
                mVaultFiles.addAll(vault);
                applyFilterAndRefresh();
                if (mActiveTab == 1) renderAlbums();
                if (mActiveTab == 2) renderUtilities();
            });
        });
    }

    private void applyFilterAndRefresh() {
        mFilteredMedia.clear();
        for (ZeroOneMediaStore.MediaItem m : mAllMedia) {
            if ("all".equals(mActiveFilter)) {
                mFilteredMedia.add(m);
            } else if ("fav".equals(mActiveFilter) && m.isFavorite) {
                mFilteredMedia.add(m);
            } else if ("video".equals(mActiveFilter) && m.isVideo) {
                mFilteredMedia.add(m);
            } else if ("hdr".equals(mActiveFilter) && m.isRawOrHdr) {
                mFilteredMedia.add(m);
            } else if ("screenshot".equals(mActiveFilter) && m.isScreenshot) {
                mFilteredMedia.add(m);
            } else if (mActiveFilter.startsWith("album:")
                    && m.bucketName.equals(mActiveFilter.substring(6))) {
                mFilteredMedia.add(m);
            }
        }
        mPhotoAdapter.notifyDataSetChanged();
        if (mActiveTab == 0) {
            mEmptyText.setVisibility(mFilteredMedia.isEmpty() ? View.VISIBLE : View.GONE);
            mHeaderTitle.setText(mActiveFilter.startsWith("album:")
                    ? mActiveFilter.substring(6)
                    : (mPickerMode ? getString(R.string.zo_pick_media)
                            : getString(R.string.zo_gallery_title)));
        }
    }

    private void renderAlbums() {
        mAlbumsContainer.removeAllViews();
        if (mAlbums.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.zo_empty_media);
            empty.setTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(48), 0, 0);
            mAlbumsContainer.addView(empty);
            return;
        }

        int gap = dp(10);
        for (int i = 0; i < mAlbums.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = gap;

            View left = buildAlbumCard(mAlbums.get(i));
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lLp.setMarginEnd(gap / 2);
            row.addView(left, lLp);

            if (i + 1 < mAlbums.size()) {
                View right = buildAlbumCard(mAlbums.get(i + 1));
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                rLp.setMarginStart(gap / 2);
                row.addView(right, rLp);
            } else {
                View spacer = new View(this);
                row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            }
            mAlbumsContainer.addView(row, rowLp);
        }
    }

    private View buildAlbumCard(ZeroOneMediaStore.AlbumSummary album) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        ZeroOneGalleryStyleEngine.applyCardSurface(card, 22f);
        card.setClipToOutline(true);

        FrameLayout coverWrap = new FrameLayout(this);
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(ZeroOneGalleryStyleEngine.surfaceMid(this));
        coverWrap.addView(cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(116)));

        if (album.cover != null) {
            Uri uri = album.cover.uri;
            mThumbExec.execute(() -> {
                Bitmap bmp = ZeroOneMediaStore.loadThumbnailSync(this, uri, dp(160));
                if (bmp != null) mMain.post(() -> cover.setImageBitmap(bmp));
            });
        }

        if (album.pinned) {
            TextView pin = new TextView(this);
            pin.setText("📌");
            pin.setTextSize(11f);
            pin.setPadding(dp(7), dp(3), dp(7), dp(3));
            ZeroOneGalleryStyleEngine.applyDarkOverlayPill(pin, 999f);
            FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            pLp.setMargins(0, dp(8), dp(8), 0);
            coverWrap.addView(pin, pLp);
        }
        card.addView(coverWrap);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setPadding(dp(12), dp(10), dp(12), dp(12));

        TextView name = new TextView(this);
        name.setText(album.name);
        name.setTextSize(14f);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(name);

        TextView sub = new TextView(this);
        sub.setText(album.count + " · " + ZeroOneMediaStore.formatBytes(album.totalBytes));
        sub.setTextSize(11.5f);
        sub.setTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));
        meta.addView(sub);
        card.addView(meta);

        card.setOnClickListener(v -> {
            mActiveFilter = album.filterKey;
            applyFilterAndRefresh();
            updateChipStyles();
            switchTab(0);
        });
        card.setOnLongClickListener(v -> {
            boolean pinned = ZeroOneGalleryPrefs.togglePinnedAlbum(this, album.name);
            Toast.makeText(this,
                    pinned ? R.string.zo_album_pinned : R.string.zo_album_unpinned,
                    Toast.LENGTH_SHORT).show();
            reloadMedia();
            return true;
        });
        return card;
    }

    private void renderUtilities() {
        mUtilsContainer.removeAllViews();

        // 1. Biometric Private Vault Hero Card
        LinearLayout vaultCard = new LinearLayout(this);
        vaultCard.setOrientation(LinearLayout.VERTICAL);
        vaultCard.setPadding(dp(18), dp(18), dp(18), dp(18));
        ZeroOneGalleryStyleEngine.applyHeroSurface(vaultCard, 26f);

        LinearLayout vTop = new LinearLayout(this);
        vTop.setOrientation(LinearLayout.HORIZONTAL);
        vTop.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout vCol = new LinearLayout(this);
        vCol.setOrientation(LinearLayout.VERTICAL);
        TextView vTitle = new TextView(this);
        vTitle.setText(getString(R.string.zo_vault_title_count, mVaultFiles.size()));
        vTitle.setTextSize(16.5f);
        vTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        vTitle.setTextColor(ZeroOneGalleryStyleEngine.onPrimaryContainer(this));
        vCol.addView(vTitle);

        TextView vSub = new TextView(this);
        vSub.setText(mVaultUnlocked ? R.string.zo_vault_unlocked_sub : R.string.zo_vault_locked_sub);
        vSub.setTextSize(12f);
        vSub.setTextColor(ZeroOneGalleryStyleEngine.onPrimaryContainer(this));
        vSub.setPadding(0, dp(3), 0, 0);
        vCol.addView(vSub);
        vTop.addView(vCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView vBtn = new TextView(this);
        vBtn.setText(mVaultUnlocked ? R.string.zo_vault_lock : R.string.zo_vault_unlock);
        vBtn.setTextSize(12f);
        vBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        vBtn.setPadding(dp(14), dp(9), dp(14), dp(9));
        ZeroOneGalleryStyleEngine.applyAccentTile(
                vBtn, ZeroOneGalleryStyleEngine.primary(this), 999f);
        vBtn.setTextColor(ZeroOneGalleryStyleEngine.onPrimary(this));
        vBtn.setOnClickListener(v -> {
            if (mVaultUnlocked) {
                mVaultUnlocked = false;
                renderUtilities();
            } else {
                ZeroOneVaultManager.authenticate(this, () -> {
                    mVaultUnlocked = true;
                    renderUtilities();
                }, () -> Toast.makeText(this, R.string.zo_vault_auth_failed,
                        Toast.LENGTH_SHORT).show());
            }
        });
        vTop.addView(vBtn);
        vaultCard.addView(vTop);

        if (mVaultUnlocked) {
            if (mVaultFiles.isEmpty()) {
                TextView emptyV = new TextView(this);
                emptyV.setText(R.string.zo_vault_empty);
                emptyV.setTextSize(12f);
                emptyV.setTextColor(ZeroOneGalleryStyleEngine.onPrimaryContainer(this));
                emptyV.setPadding(0, dp(10), 0, 0);
                vaultCard.addView(emptyV);
            } else {
                for (File f : mVaultFiles) {
                    LinearLayout itemRow = new LinearLayout(this);
                    itemRow.setOrientation(LinearLayout.HORIZONTAL);
                    itemRow.setGravity(Gravity.CENTER_VERTICAL);
                    itemRow.setPadding(0, dp(10), 0, 0);

                    TextView fn = new TextView(this);
                    fn.setText("• " + f.getName());
                    fn.setTextSize(12.5f);
                    fn.setSingleLine(true);
                    fn.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    fn.setTextColor(ZeroOneGalleryStyleEngine.onPrimaryContainer(this));
                    fn.setOnClickListener(v -> openVaultFile(f));
                    itemRow.addView(fn, new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView rest = new TextView(this);
                    rest.setText(R.string.zo_restore);
                    rest.setTextSize(11.5f);
                    rest.setTypeface(null, android.graphics.Typeface.BOLD);
                    rest.setPadding(dp(11), dp(6), dp(11), dp(6));
                    ZeroOneGalleryStyleEngine.applyPillSurface(rest, false);
                    rest.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
                    rest.setOnClickListener(v -> mLoadExec.execute(() -> {
                        boolean ok = ZeroOneVaultManager.restoreFromVault(this, f);
                        mMain.post(() -> {
                            Toast.makeText(this,
                                    ok ? R.string.zo_restored_toast : R.string.zo_action_failed,
                                    Toast.LENGTH_SHORT).show();
                            reloadMedia();
                        });
                    }));
                    itemRow.addView(rest);
                    vaultCard.addView(itemRow);
                }
            }
        }
        mUtilsContainer.addView(vaultCard, utilCardLp());

        // 2. Privacy Share Toggle Card
        mUtilsContainer.addView(buildSwitchCard(
                getString(R.string.zo_privacy_share_title),
                getString(R.string.zo_privacy_share_desc),
                ZeroOneGalleryPrefs.isPrivacyStripEnabled(this),
                (btn, checked) -> ZeroOneGalleryPrefs.setPrivacyStripEnabled(this, checked)),
                utilCardLp());

        // 3. Duplicate & Burst Cleaner
        int dupCount = mCleanup.duplicateUris.size();
        mUtilsContainer.addView(buildActionToolCard(
                getString(R.string.zo_dup_media_title),
                dupCount == 0
                        ? getString(R.string.zo_dup_media_clean)
                        : getString(R.string.zo_dup_media_found, dupCount,
                                ZeroOneMediaStore.formatBytes(mCleanup.duplicateBytes)),
                dupCount == 0 ? getString(R.string.zo_clean_label)
                        : getString(R.string.zo_trash_btn, dupCount),
                dupCount > 0,
                () -> launchMediaStoreIntent(
                        ZeroOneMediaStore.createTrashIntent(this, mCleanup.duplicateUris, true))),
                utilCardLp());

        // 4. Old Screenshot Sweeper
        int ssCount = mCleanup.oldScreenshotUris.size();
        mUtilsContainer.addView(buildActionToolCard(
                getString(R.string.zo_ss_sweeper_title),
                ssCount == 0
                        ? getString(R.string.zo_ss_sweeper_clean)
                        : getString(R.string.zo_ss_sweeper_found, ssCount,
                                ZeroOneMediaStore.formatBytes(mCleanup.oldScreenshotBytes)),
                ssCount == 0 ? getString(R.string.zo_clean_label)
                        : getString(R.string.zo_trash_btn, ssCount),
                ssCount > 0,
                () -> launchMediaStoreIntent(
                        ZeroOneMediaStore.createTrashIntent(
                                this, mCleanup.oldScreenshotUris, true))),
                utilCardLp());

        // 5. Native 30-Day Recycle Bin
        int trashCount = mCleanup.trashedUris.size();
        mUtilsContainer.addView(buildActionToolCard(
                getString(R.string.zo_trash_title),
                trashCount == 0
                        ? getString(R.string.zo_trash_empty)
                        : getString(R.string.zo_trash_count, trashCount),
                trashCount == 0 ? getString(R.string.zo_empty_label)
                        : getString(R.string.zo_restore_all),
                trashCount > 0,
                () -> launchMediaStoreIntent(
                        ZeroOneMediaStore.createTrashIntent(this, mCleanup.trashedUris, false))),
                utilCardLp());

        // 6. UI style (moved here from the header pill).
        mUtilsContainer.addView(buildSwitchCard(
                getString(R.string.zo_soft_depth_title),
                getString(R.string.zo_soft_depth_summary),
                ZeroOneGalleryPrefs.isSoftDepth(this),
                (btn, checked) -> {
                    if (checked != ZeroOneGalleryPrefs.isSoftDepth(this)) {
                        ZeroOneGalleryPrefs.toggleUiStyle(this);
                    }
                    applySurfaces();
                    mUtilsContainer.post(this::renderUtilities);
                }),
                utilCardLp());

        // 7. AMOLED Pure Black: the system setting (Settings > Dark theme > Pure black). The
        // switch only shows its state; the card opens that screen.
        View pureBlackCard = buildSwitchCard(
                getString(R.string.zo_amoled_title),
                getString(R.string.zo_amoled_summary),
                ZeroOneGalleryStyleEngine.isAmoled(this),
                null);
        View pureBlackSwitch = ((ViewGroup) pureBlackCard).getChildAt(
                ((ViewGroup) pureBlackCard).getChildCount() - 1);
        pureBlackSwitch.setClickable(false);
        pureBlackSwitch.setFocusable(false);
        pureBlackCard.setOnClickListener(
                v -> ZeroOneGalleryStyleEngine.openPureBlackSettings(this));
        mUtilsContainer.addView(pureBlackCard, utilCardLp());
    }

    private View buildSwitchCard(
            String title, String desc, boolean checked,
            android.widget.CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(16), dp(15), dp(16), dp(15));
        ZeroOneGalleryStyleEngine.applyCardSurface(card, 24f);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14.5f);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        col.addView(t);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(12f);
        d.setTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));
        d.setPadding(0, dp(2), 0, 0);
        col.addView(d);
        card.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(listener);
        card.addView(sw);
        return card;
    }

    private View buildActionToolCard(
            String title, String desc, String ctaText, boolean actionable, Runnable onClick) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(16), dp(15), dp(16), dp(15));
        ZeroOneGalleryStyleEngine.applyCardSurface(card, 24f);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14.5f);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        col.addView(t);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(12f);
        d.setTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));
        d.setPadding(0, dp(2), 0, 0);
        col.addView(d);
        card.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btn = new TextView(this);
        btn.setText(ctaText);
        btn.setTextSize(12f);
        btn.setTypeface(null, android.graphics.Typeface.BOLD);
        btn.setPadding(dp(13), dp(8), dp(13), dp(8));
        if (actionable) {
            ZeroOneGalleryStyleEngine.applyAccentTile(
                    btn, ZeroOneGalleryStyleEngine.primary(this), 999f);
            btn.setTextColor(ZeroOneGalleryStyleEngine.onPrimary(this));
            btn.setOnClickListener(v -> onClick.run());
        } else {
            ZeroOneGalleryStyleEngine.applyPillSurface(btn, false);
            btn.setTextColor(ZeroOneGalleryStyleEngine.successText(this));
        }
        card.addView(btn);
        return card;
    }

    private void launchMediaStoreIntent(PendingIntent pi) {
        if (pi == null) return;
        try {
            startIntentSenderForResult(
                    pi.getIntentSender(), REQ_MEDIASTORE_ACTION, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException e) {
            Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIASTORE_ACTION && resultCode == Activity.RESULT_OK) {
            reloadMedia();
        }
    }

    private void openVaultFile(File file) {
        try {
            Uri uri = FileProvider.getUriForFile(this, "com.android.gallery3d.fileprovider", file);
            Intent viewer = new Intent(this, ZeroOneViewerActivity.class);
            viewer.setData(uri);
            viewer.putExtra(ZeroOneViewerActivity.EXTRA_DISPLAY_NAME, file.getName());
            viewer.putExtra(ZeroOneViewerActivity.EXTRA_FROM_VAULT, true);
            viewer.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(viewer);
        } catch (Exception e) {
            Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void launchCamera() {
        Intent cam = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
        try {
            startActivity(cam);
        } catch (Exception e) {
            Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void openViewerAt(int position) {
        if (position < 0 || position >= mFilteredMedia.size()) return;
        ZeroOneMediaStore.MediaItem item = mFilteredMedia.get(position);
        if (mPickerMode) {
            Intent res = new Intent();
            res.setData(item.uri);
            res.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            setResult(Activity.RESULT_OK, res);
            finish();
            return;
        }
        // Pass lightweight URI window (up to 80 surrounding items) for instant next/prev swiping
        int start = Math.max(0, position - 40);
        int end = Math.min(mFilteredMedia.size(), position + 40);
        ArrayList<String> uris = new ArrayList<>(end - start);
        ArrayList<String> names = new ArrayList<>(end - start);
        ArrayList<String> mimes = new ArrayList<>(end - start);
        boolean[] isVideos = new boolean[end - start];
        boolean[] isFavs = new boolean[end - start];
        long[] sizes = new long[end - start];
        int[] widths = new int[end - start];
        int[] heights = new int[end - start];

        for (int i = start; i < end; i++) {
            ZeroOneMediaStore.MediaItem m = mFilteredMedia.get(i);
            int idx = i - start;
            uris.add(m.uri.toString());
            names.add(m.displayName);
            mimes.add(m.mimeType);
            isVideos[idx] = m.isVideo;
            isFavs[idx] = m.isFavorite;
            sizes[idx] = m.sizeBytes;
            widths[idx] = m.width;
            heights[idx] = m.height;
        }

        Intent viewer = new Intent(this, ZeroOneViewerActivity.class);
        viewer.setData(item.uri);
        viewer.putStringArrayListExtra(ZeroOneViewerActivity.EXTRA_URIS, uris);
        viewer.putStringArrayListExtra(ZeroOneViewerActivity.EXTRA_NAMES, names);
        viewer.putStringArrayListExtra(ZeroOneViewerActivity.EXTRA_MIMES, mimes);
        viewer.putExtra(ZeroOneViewerActivity.EXTRA_IS_VIDEOS, isVideos);
        viewer.putExtra(ZeroOneViewerActivity.EXTRA_IS_FAVS, isFavs);
        viewer.putExtra(ZeroOneViewerActivity.EXTRA_SIZES, sizes);
        viewer.putExtra(ZeroOneViewerActivity.EXTRA_WIDTHS, widths);
        viewer.putExtra(ZeroOneViewerActivity.EXTRA_HEIGHTS, heights);
        viewer.putExtra(ZeroOneViewerActivity.EXTRA_INDEX, position - start);
        startActivity(viewer);
    }

    private LinearLayout.LayoutParams utilCardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(11);
        return lp;
    }

    private int dp(float v) {
        return ZeroOneGalleryStyleEngine.dpInt(this, v);
    }

    private final class PhotoGridAdapter extends RecyclerView.Adapter<PhotoGridAdapter.VH> {

        final class VH extends RecyclerView.ViewHolder {
            final FrameLayout box;
            final ImageView thumb;
            final TextView badge;
            final TextView fav;
            Uri boundUri;

            VH(FrameLayout root, ImageView img, TextView b, TextView f) {
                super(root);
                box = root;
                thumb = img;
                badge = b;
                fav = f;
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            int cols = ZeroOneGalleryPrefs.getGridColumns(ZeroOneGalleryActivity.this);
            int pad = dp(3);
            int screenW = getResources().getDisplayMetrics().widthPixels - dp(20);
            int tileW = Math.max(dp(72), screenW / cols - pad * 2);

            FrameLayout box = new FrameLayout(ZeroOneGalleryActivity.this);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, tileW);
            lp.setMargins(pad, pad, pad, pad);
            box.setLayoutParams(lp);
            box.setClipToOutline(true);
            final float radius = ZeroOneGalleryStyleEngine.dp(ZeroOneGalleryActivity.this, 16f);
            box.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                }
            });

            ImageView img = new ImageView(ZeroOneGalleryActivity.this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView badge = new TextView(ZeroOneGalleryActivity.this);
            badge.setTextSize(9.5f);
            badge.setTypeface(null, android.graphics.Typeface.BOLD);
            badge.setTextColor(Color.WHITE);
            badge.setPadding(dp(6), dp(2), dp(6), dp(2));
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setColor(0x9E000000);
            badgeBg.setCornerRadius(ZeroOneGalleryStyleEngine.dp(ZeroOneGalleryActivity.this, 99f));
            badge.setBackground(badgeBg);
            FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START);
            bLp.setMargins(dp(6), 0, 0, dp(6));
            box.addView(badge, bLp);

            TextView fav = new TextView(ZeroOneGalleryActivity.this);
            fav.setText("♥");
            fav.setTextSize(11f);
            fav.setTextColor(0xFFFF6B81);
            FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            fLp.setMargins(0, 0, dp(7), dp(5));
            box.addView(fav, fLp);

            return new VH(box, img, badge, fav);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            ZeroOneMediaStore.MediaItem item = mFilteredMedia.get(position);
            h.boundUri = item.uri;
            h.thumb.setImageBitmap(null);
            h.thumb.setBackgroundColor(
                    ZeroOneGalleryStyleEngine.surfaceMid(ZeroOneGalleryActivity.this));

            if (item.isVideo) {
                h.badge.setText(ZeroOneMediaStore.formatDuration(item.durationMs));
                h.badge.setVisibility(View.VISIBLE);
            } else if (item.isRawOrHdr) {
                h.badge.setText(item.displayName.toLowerCase().endsWith(".dng") ? "RAW" : "HDR");
                h.badge.setVisibility(View.VISIBLE);
            } else {
                h.badge.setVisibility(View.GONE);
            }
            h.fav.setVisibility(item.isFavorite ? View.VISIBLE : View.GONE);

            final Uri targetUri = item.uri;
            final int thumbPx = dp(140);
            mThumbExec.execute(() -> {
                Bitmap bmp = ZeroOneMediaStore.loadThumbnailSync(
                        ZeroOneGalleryActivity.this, targetUri, thumbPx);
                if (bmp != null) {
                    mMain.post(() -> {
                        if (targetUri.equals(h.boundUri)) {
                            h.thumb.setImageBitmap(bmp);
                        }
                    });
                }
            });

            h.box.setOnClickListener(v -> {
                int pos = h.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) openViewerAt(pos);
            });
        }

        @Override
        public int getItemCount() {
            return mFilteredMedia.size();
        }
    }
}
