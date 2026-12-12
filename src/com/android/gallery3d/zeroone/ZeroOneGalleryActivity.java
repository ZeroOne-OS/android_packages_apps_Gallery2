/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.OneShotPreDrawListener;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.gallery3d.R;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
    private static final int INITIAL_MEDIA_LIMIT = 48;

    private final ExecutorService mLoadExec = Executors.newSingleThreadExecutor();
    private final ExecutorService mThumbExec = Executors.newFixedThreadPool(4);
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private boolean mPickerMode;
    private int mActiveTab = 0; // 0=Photos, 1=Albums, 2=Utilities
    private String mActiveFilter = "all";
    private boolean mVaultUnlocked = false;
    private boolean mMediaLoaded;
    private boolean mGridReadyReported;
    private volatile int mMediaLoadGeneration;
    private Future<?> mMediaLoad;

    private final List<ZeroOneMediaStore.MediaItem> mAllMedia = new ArrayList<>();
    private final List<ZeroOneMediaStore.MediaItem> mFilteredMedia = new ArrayList<>();
    private final GalleryTimeline mTimeline = new GalleryTimeline();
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
    private EditText mSearch;
    private GalleryDateScroll mDateScroll;
    private TextView mDateLabel;
    private final Runnable mApplySearch = () -> {
        applyFilterAndRefresh();
        mPhotosRecycler.scrollToPosition(0);
    };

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

    // Multi-select on the Photos grid: long-press a tile to start, tap to add or remove.
    private boolean mPickMultiple;
    private boolean mSelectionMode;
    private final Set<Uri> mSelected = new LinkedHashSet<>();
    private LinearLayout mDockRow;
    private LinearLayout mSelectionDock;
    private TextView mSelCancelBtn;
    private TextView mSelAllBtn;
    private TextView mSelShareBtn;
    private TextView mSelTrashBtn;
    private TextView mSelDoneBtn;
    private final OnBackPressedCallback mSelectionBack = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            exitSelectionMode();
        }
    };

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
        mPickMultiple = mPickerMode && intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
        getOnBackPressedDispatcher().addCallback(this, mSelectionBack);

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

    /**
     * A swipe on the Photos grid moves between the category chips at the top (All, Favorites,
     * Videos, ...). Off on Albums and Utilities, and while selecting photos.
     */
    private boolean canSwipeTabs() {
        if (mSelectionMode || mActiveTab != 0 || (mSearch != null && mSearch.hasFocus())) {
            return false;
        } else if (mChipScroller == null || mChipScroller.getVisibility() != View.VISIBLE
                || mFilterChipViews.isEmpty()) {
            return false;
        } else {
            return !isFinishing() && !isDestroyed();
        }
    }

    /**
     * Moves to the category chip next to the current one. From an album (which has no chip),
     * a swipe to the next category goes to All.
     *
     * @param direction +1 for the next category, -1 for the previous one
     * @return whether the category changed
     */
    private boolean selectAdjacentTab(int direction) {
        if (direction != 1 && direction != -1) {
            return false;
        }
        int current = -1;
        for (int i = 0; i < mFilterChipViews.size(); i++) {
            if (mActiveFilter.equals(mFilterChipViews.get(i).getTag())) {
                current = i;
                break;
            }
        }
        int target = current < 0 ? (direction == 1 ? 0 : -1) : current + direction;
        if (target < 0 || target >= mFilterChipViews.size()) {
            return false;
        }
        TextView chip = mFilterChipViews.get(target);
        Object tag = chip.getTag();
        if (!(tag instanceof String)) {
            return false;
        }
        mActiveFilter = (String) tag;
        applyFilterAndRefresh();
        updateChipStyles();
        mPhotosRecycler.scrollToPosition(0);
        // Keep the new chip in view when the row is wider than the screen.
        mChipScroller.post(() -> mChipScroller.smoothScrollTo(
                Math.max(0, chip.getLeft() - dp(14)), 0));
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mRoot == null) return;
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
        mMain.removeCallbacks(mApplySearch);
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

        mSearch = new EditText(this);
        mSearch.setSingleLine(true);
        mSearch.setTextSize(14);
        mSearch.setHint(R.string.zo_search_media);
        mSearch.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        mSearch.setPadding(dp(14), 0, dp(14), 0);
        mSearch.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            mMain.removeCallbacks(mApplySearch);
            mApplySearch.run();
            InputMethodManager keyboard = getSystemService(InputMethodManager.class);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(view.getWindowToken(), 0);
            mRoot.requestFocus();
            return true;
        });
        mSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                mMain.removeCallbacks(mApplySearch);
                mMain.postDelayed(mApplySearch, 150);
            }

            @Override
            public void afterTextChanged(Editable text) {}
        });
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        searchParams.setMargins(dp(18), 0, dp(14), dp(6));
        column.addView(mSearch, searchParams);

        // Smart Filter Chips
        mChipScroller = new HorizontalScrollView(this);
        mChipScroller.setHorizontalScrollBarEnabled(false);
        mChipRow = new LinearLayout(this);
        mChipRow.setOrientation(LinearLayout.HORIZONTAL);
        mChipRow.setPadding(dp(14), dp(2), dp(14), dp(8));

        String[][] chips = {
                {"all", getString(R.string.zo_filter_all)},
                {"camera", getString(R.string.zo_filter_camera)},
                {"screenshot", getString(R.string.zo_filter_screenshots)},
                {"download", getString(R.string.zo_filter_downloads)},
                {"fav", getString(R.string.zo_filter_fav)},
                {"video", getString(R.string.zo_filter_videos)},
                {"hdr", getString(R.string.zo_filter_hdr)},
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
                exitSelectionMode();
                mActiveFilter = def[0];
                applyFilterAndRefresh();
                mPhotosRecycler.scrollToPosition(0);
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
        mGridLayoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return mTimeline.mediaAtRow(position) < 0 ? mGridLayoutManager.getSpanCount() : 1;
            }
        });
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

        buildDateScroll(contentStack);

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
            mDockRow = dockRow;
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

        buildSelectionDock();
        mRoot.setFocusableInTouchMode(true);
        setContentView(mRoot);
        mRoot.requestFocus();
    }

    private void buildDateScroll(FrameLayout stack) {
        mDateLabel = new TextView(this);
        mDateLabel.setPadding(dp(12), dp(7), dp(12), dp(7));
        mDateLabel.setVisibility(View.GONE);
        ZeroOneGalleryStyleEngine.applyDarkOverlayPill(mDateLabel, 20f);
        mDateLabel.setTextColor(Color.WHITE);
        FrameLayout.LayoutParams labelParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        labelParams.setMarginEnd(dp(32));
        stack.addView(mDateLabel, labelParams);

        mDateScroll = new GalleryDateScroll(this, new GalleryDateScroll.Listener() {
            @Override
            public void onMonthSelected(int month) {
                mPhotosRecycler.stopScroll();
                mGridLayoutManager.scrollToPositionWithOffset(mTimeline.monthRow(month), 0);
                mDateLabel.setText(mTimeline.month(month));
                mDateScroll.setContentDescription(getString(R.string.zo_jump_to_date)
                        + ", " + mTimeline.month(month));
            }

            @Override
            public void onScrubbingChanged(boolean scrubbing) {
                mDateLabel.setVisibility(scrubbing ? View.VISIBLE : View.GONE);
            }
        });
        FrameLayout.LayoutParams trackParams = new FrameLayout.LayoutParams(
                dp(24), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        trackParams.topMargin = dp(10);
        trackParams.bottomMargin = dp(80);
        stack.addView(mDateScroll, trackParams);
        mDateScroll.setVisibility(View.GONE);
        mPhotosRecycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView view, int dx, int dy) {
                updateDateScroll();
            }
        });
    }

    private void updateDateScroll() {
        int firstRow = mGridLayoutManager.findFirstVisibleItemPosition();
        int month = mTimeline.monthAtRow(firstRow);
        mDateScroll.update(month, mTimeline.monthCount());
        boolean visible = mActiveTab == 0 && !mSelectionMode && mTimeline.monthCount() > 1;
        mDateScroll.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) mDateLabel.setVisibility(View.GONE);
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
        if (tab != 0) exitSelectionMode();
        mActiveTab = tab;
        mPhotosRecycler.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        mEmptyText.setVisibility(tab == 0 && mMediaLoaded && mFilteredMedia.isEmpty()
                ? View.VISIBLE : View.GONE);
        mChipScroller.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        mSearch.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        updateDateScroll();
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
        mSearch.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        mSearch.setHintTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));
        ZeroOneGalleryStyleEngine.applyCardSurface(mSearch, 18f);

        ZeroOneGalleryStyleEngine.applyPillSurface(mDensityBtn, false);
        mDensityBtn.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        ZeroOneGalleryStyleEngine.applyPillSurface(mVaultQuickBtn, false);
        mVaultQuickBtn.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));


        updateChipStyles();
        updateDockStyles();
        if (mSelectionMode) styleSelectionDock();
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
        if (hasMediaPermission()) return;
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
        if (mMediaLoad != null) mMediaLoad.cancel(false);
        int generation = ++mMediaLoadGeneration;
        boolean loadPreview = !mMediaLoaded && mAllMedia.isEmpty();
        mMediaLoad = mLoadExec.submit(() -> {
            List<ZeroOneMediaStore.MediaItem> recent = loadPreview
                    ? ZeroOneMediaStore.queryRecentMedia(this, INITIAL_MEDIA_LIMIT) : null;
            if (generation != mMediaLoadGeneration) return;
            if (recent != null && recent.size() >= INITIAL_MEDIA_LIMIT) {
                mMain.post(() -> {
                    if (isCurrentMediaLoad(generation)) publishMedia(recent, false);
                });
            }
            List<ZeroOneMediaStore.MediaItem> all = recent != null && !recent.isEmpty()
                    && recent.size() < INITIAL_MEDIA_LIMIT
                    ? recent : ZeroOneMediaStore.queryAllMedia(this);
            if (generation != mMediaLoadGeneration) return;
            mMain.post(() -> {
                if (isCurrentMediaLoad(generation)) publishMedia(all, true);
            });

            List<ZeroOneMediaStore.AlbumSummary> albums =
                    ZeroOneMediaStore.buildAlbums(this, all);
            ZeroOneMediaStore.CleanupReport report =
                    ZeroOneMediaStore.scanUtilities(this, all);
            List<File> vault = ZeroOneVaultManager.listVaultFiles(this);

            mMain.post(() -> {
                if (!isCurrentMediaLoad(generation)) return;
                mAlbums.clear();
                mAlbums.addAll(albums);
                mCleanup = report;
                mVaultFiles.clear();
                mVaultFiles.addAll(vault);
                if (mActiveTab == 1) renderAlbums();
                if (mActiveTab == 2) renderUtilities();
            });
        });
    }

    private boolean isCurrentMediaLoad(int generation) {
        return generation == mMediaLoadGeneration && !isFinishing() && !isDestroyed();
    }

    private void publishMedia(List<ZeroOneMediaStore.MediaItem> media, boolean complete) {
        int position = mGridLayoutManager.findFirstVisibleItemPosition();
        View anchor = position >= 0 && mPhotosRecycler.canScrollVertically(-1)
                ? mGridLayoutManager.findViewByPosition(position) : null;
        boolean anchorIsHeading = mTimeline.mediaAtRow(position) < 0;
        int anchorIndex = mTimeline.mediaAtRow(anchorIsHeading ? position + 1 : position);
        Uri anchorUri = anchor != null && anchorIndex >= 0 ? mFilteredMedia.get(anchorIndex).uri
                : null;
        Rect anchorBounds = new Rect();
        if (anchor != null) mGridLayoutManager.getDecoratedBoundsWithMargins(anchor, anchorBounds);
        mMediaLoaded = complete;
        mAllMedia.clear();
        mAllMedia.addAll(media);
        applyFilterAndRefresh();
        if (anchorUri != null && !mFilteredMedia.isEmpty()) {
            int nextPosition = Math.min(anchorIndex, mFilteredMedia.size() - 1);
            for (int i = 0; i < mFilteredMedia.size(); i++) {
                if (anchorUri.equals(mFilteredMedia.get(i).uri)) {
                    nextPosition = i;
                    break;
                }
            }
            int row = mTimeline.rowOfMedia(nextPosition);
            if (anchorIsHeading && row > 0 && mTimeline.mediaAtRow(row - 1) < 0) row--;
            mGridLayoutManager.scrollToPositionWithOffset(row,
                    anchorBounds.top - mPhotosRecycler.getPaddingTop());
        }
    }

    private void applyFilterAndRefresh() {
        String query = mSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        String[] terms = query.isEmpty() ? new String[0] : query.split("[\\s,./_-]+");
        String isoDate = query.matches("\\d{4}[-/]\\d{2}([-/]\\d{2})?")
                ? query.replace('/', '-') : null;
        SimpleDateFormat dateFormat = GalleryTimeline.format(Locale.getDefault(), "yMMMMd");
        SimpleDateFormat englishDates = GalleryTimeline.format(Locale.ENGLISH, "yMMMMd");
        SimpleDateFormat numericDates = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        mFilteredMedia.clear();
        for (ZeroOneMediaStore.MediaItem item : mAllMedia) {
            if (matchesCategory(item)
                    && matchesSearch(item, terms, isoDate, dateFormat, englishDates, numericDates)) {
                mFilteredMedia.add(item);
            }
        }
        mTimeline.rebuild(mFilteredMedia, getString(R.string.zo_unknown_date));
        pruneSelection();
        mPhotoAdapter.notifyDataSetChanged();
        updateDateScroll();
        mEmptyText.setText(query.isEmpty() ? R.string.zo_empty_media : R.string.zo_search_no_results);
        if (mMediaLoaded && mFilteredMedia.isEmpty()) reportGridReady();
        if (mActiveTab == 0 && mSelectionMode) {
            mEmptyText.setVisibility(mMediaLoaded && mFilteredMedia.isEmpty()
                    ? View.VISIBLE : View.GONE);
            updateSelectionTitle();
        } else if (mActiveTab == 0) {
            mEmptyText.setVisibility(mMediaLoaded && mFilteredMedia.isEmpty()
                    ? View.VISIBLE : View.GONE);
            mHeaderTitle.setText(mActiveFilter.startsWith("album:")
                    ? mActiveFilter.substring(6)
                    : (mPickerMode ? getString(R.string.zo_pick_media)
                            : getString(R.string.zo_gallery_title)));
        }
    }

    private void reportGridReady() {
        if (mGridReadyReported || isFinishing() || isDestroyed() || mActiveTab != 0) return;
        mGridReadyReported = true;
        OneShotPreDrawListener.add(mPhotosRecycler,
                () -> mPhotosRecycler.post(this::reportFullyDrawn));
    }

    private boolean matchesCategory(ZeroOneMediaStore.MediaItem item) {
        switch (mActiveFilter) {
            case "all":
                return true;
            case "fav":
                return item.isFavorite;
            case "video":
                return item.isVideo;
            case "hdr":
                return item.isRawOrHdr;
            case "screenshot":
                return item.isScreenshot;
            case "camera":
                return item.relativePath.toLowerCase(Locale.ROOT).startsWith("dcim/camera/")
                        || item.bucketName.equalsIgnoreCase("Camera");
            case "download":
                String path = item.relativePath.toLowerCase(Locale.ROOT);
                return path.startsWith("download/") || path.startsWith("downloads/")
                        || item.bucketName.equalsIgnoreCase("Download")
                        || item.bucketName.equalsIgnoreCase("Downloads");
            default:
                return mActiveFilter.startsWith("album:")
                        && item.bucketName.equals(mActiveFilter.substring(6));
        }
    }

    private static boolean matchesSearch(ZeroOneMediaStore.MediaItem item, String[] terms,
            String isoDate, SimpleDateFormat dateFormat, SimpleDateFormat englishDates,
            SimpleDateFormat numericDates) {
        if (isoDate != null) {
            return item.dateTakenMs > 0
                    && numericDates.format(new Date(item.dateTakenMs)).startsWith(isoDate);
        }
        if (terms.length == 0) return true;
        String text = (item.displayName + " " + item.bucketName).toLowerCase(Locale.ROOT);
        String dates = null;
        for (String term : terms) {
            if (text.contains(term)) continue;
            if (item.dateTakenMs <= 0) return false;
            if (dates == null) {
                Date date = new Date(item.dateTakenMs);
                dates = (dateFormat.format(date) + " " + englishDates.format(date)
                        + " " + numericDates.format(date)).toLowerCase(Locale.ROOT);
            }
            if (!dates.contains(term)) return false;
        }
        return true;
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
            exitSelectionMode();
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

    private void openViewerAt(int position, ImageView thumbnail) {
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
        Rect visibleBounds = new Rect();
        if (!item.isVideo && thumbnail.getDrawable() != null
                && thumbnail.getLocalVisibleRect(visibleBounds)) {
            viewer.putExtra(ZeroOneViewerActivity.EXTRA_GRID_THUMB_SIZE, dp(140));
            ActivityOptions transition = ActivityOptions.makeScaleUpAnimation(thumbnail,
                    visibleBounds.left, visibleBounds.top,
                    visibleBounds.width(), visibleBounds.height());
            startActivity(viewer, transition.toBundle());
        } else {
            startActivity(viewer);
        }
    }

    // ---- Multi-select -------------------------------------------------------------------------

    /** Rebinds only the check mark and dimming of a tile, so its thumbnail does not reload. */
    private static final Object PAYLOAD_SELECTION = new Object();

    private void refreshSelectionVisuals() {
        mPhotoAdapter.notifyItemRangeChanged(0, mPhotoAdapter.getItemCount(), PAYLOAD_SELECTION);
    }

    private void buildSelectionDock() {
        mSelectionDock = new LinearLayout(this);
        mSelectionDock.setOrientation(LinearLayout.HORIZONTAL);
        mSelectionDock.setGravity(Gravity.CENTER_VERTICAL);
        mSelectionDock.setPadding(dp(5), dp(5), dp(5), dp(5));
        mSelectionDock.setVisibility(View.GONE);

        mSelCancelBtn = buildSelectionAction("✕", v -> exitSelectionMode());
        mSelectionDock.addView(mSelCancelBtn, new LinearLayout.LayoutParams(
                dp(48), ViewGroup.LayoutParams.MATCH_PARENT));
        mSelAllBtn = buildSelectionAction(getString(R.string.zo_select_all), v -> selectAll());
        mSelectionDock.addView(mSelAllBtn, selectionItemLp());
        if (mPickerMode) {
            mSelDoneBtn = buildSelectionAction(getString(R.string.zo_action_done),
                    v -> returnPickedSelection());
            mSelectionDock.addView(mSelDoneBtn, selectionItemLp());
        } else {
            mSelShareBtn = buildSelectionAction(getString(R.string.zo_action_share),
                    v -> shareSelection());
            mSelectionDock.addView(mSelShareBtn, selectionItemLp());
            mSelTrashBtn = buildSelectionAction(getString(R.string.zo_action_trash),
                    v -> trashSelection());
            mSelectionDock.addView(mSelTrashBtn, selectionItemLp());
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58), Gravity.BOTTOM);
        lp.setMargins(dp(14), 0, dp(14), dp(16));
        // Swallow touches between the buttons so they never reach the tab dock underneath.
        mSelectionDock.setClickable(true);
        mRoot.addView(mSelectionDock, lp);
        if (mDockRow == null) {
            // Picker mode has no tab dock, so the grid has to clear this one itself. With the
            // tab dock present, that dock stays laid out (just transparent) and keeps the
            // grid clear, and both share the same size and margins.
            org.zeroone.support.appstyle.ZeroOneDockInsets.keepClearOfDock(
                    mPhotosRecycler, mSelectionDock, dp(16), 12f);
        }
    }

    private TextView buildSelectionAction(String label, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(listener);
        return tv;
    }

    private LinearLayout.LayoutParams selectionItemLp() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
    }

    private void styleSelectionDock() {
        if (mSelectionDock == null) return;
        ZeroOneGalleryStyleEngine.applyDockCapsule(mSelectionDock);
        int text = ZeroOneGalleryStyleEngine.textPrimary(this);
        if (mSelCancelBtn != null) mSelCancelBtn.setTextColor(text);
        if (mSelAllBtn != null) mSelAllBtn.setTextColor(text);
        if (mSelShareBtn != null) mSelShareBtn.setTextColor(text);
        if (mSelTrashBtn != null) mSelTrashBtn.setTextColor(0xFFFF5A67);
        if (mSelDoneBtn != null) {
            ZeroOneGalleryStyleEngine.applyPillSurface(mSelDoneBtn, true);
            mSelDoneBtn.setTextColor(ZeroOneGalleryStyleEngine.onPrimaryContainer(this));
        }
    }

    private void enterSelectionMode() {
        if (mSelectionMode) return;
        if (mActiveTab != 0) switchTab(0);
        mSelectionMode = true;
        mSelected.clear();
        mSelectionBack.setEnabled(true);
        if (mDockRow != null) {
            mDockRow.setAlpha(0f);
            mDockRow.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        styleSelectionDock();
        mSelectionDock.setVisibility(View.VISIBLE);
        mDensityBtn.setVisibility(View.GONE);
        mVaultQuickBtn.setVisibility(View.GONE);
        updateDateScroll();
        updateSelectionTitle();
    }

    private void exitSelectionMode() {
        if (!mSelectionMode) return;
        mSelectionMode = false;
        mSelected.clear();
        mSelectionBack.setEnabled(false);
        if (mSelectionDock != null) mSelectionDock.setVisibility(View.GONE);
        if (mDockRow != null) {
            mDockRow.setAlpha(1f);
            mDockRow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
        mVaultQuickBtn.setVisibility(View.VISIBLE);
        mDensityBtn.setVisibility(mActiveTab == 0 ? View.VISIBLE : View.GONE);
        updateDateScroll();
        if (mActiveTab == 0) {
            mHeaderTitle.setText(mActiveFilter.startsWith("album:")
                    ? mActiveFilter.substring(6)
                    : (mPickerMode ? getString(R.string.zo_pick_media)
                            : getString(R.string.zo_gallery_title)));
        }
        refreshSelectionVisuals();
    }

    private void toggleSelection(int position) {
        if (position < 0 || position >= mFilteredMedia.size()) return;
        Uri uri = mFilteredMedia.get(position).uri;
        if (!mSelected.remove(uri)) mSelected.add(uri);
        mPhotoAdapter.notifyItemChanged(mTimeline.rowOfMedia(position), PAYLOAD_SELECTION);
        if (mSelected.isEmpty()) {
            exitSelectionMode();
        } else {
            updateSelectionTitle();
        }
    }

    private void selectAll() {
        if (!mSelectionMode) return;
        boolean allSelected = mSelected.size() == mFilteredMedia.size();
        mSelected.clear();
        if (!allSelected) {
            for (ZeroOneMediaStore.MediaItem m : mFilteredMedia) mSelected.add(m.uri);
        }
        refreshSelectionVisuals();
        if (mSelected.isEmpty()) {
            exitSelectionMode();
        } else {
            updateSelectionTitle();
        }
    }

    /** Drops selected items that are gone after a reload or no longer match the filter. */
    private void pruneSelection() {
        if (!mSelectionMode) return;
        Set<Uri> visible = new HashSet<>();
        for (ZeroOneMediaStore.MediaItem m : mFilteredMedia) visible.add(m.uri);
        mSelected.retainAll(visible);
        if (mSelected.isEmpty()) {
            exitSelectionMode();
        } else {
            updateSelectionTitle();
        }
    }

    private void updateSelectionTitle() {
        mHeaderTitle.setText(getString(R.string.zo_selected_count, mSelected.size()));
        if (mSelAllBtn != null) {
            mSelAllBtn.setText(mSelected.size() == mFilteredMedia.size()
                    ? R.string.zo_select_none : R.string.zo_select_all);
        }
    }

    private void bindSelectionState(PhotoGridAdapter.VH h, Uri uri) {
        boolean selected = mSelectionMode && mSelected.contains(uri);
        if (!mSelectionMode) {
            h.check.setVisibility(View.GONE);
            h.thumb.setAlpha(1f);
            h.box.setScaleX(1f);
            h.box.setScaleY(1f);
            return;
        }
        h.check.setVisibility(View.VISIBLE);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (selected) {
            bg.setColor(ZeroOneGalleryStyleEngine.primary(this));
            h.check.setText("✓");
            h.check.setTextColor(ZeroOneGalleryStyleEngine.onPrimary(this));
        } else {
            bg.setColor(0x66000000);
            bg.setStroke(dp(2), Color.WHITE);
            h.check.setText("");
        }
        h.check.setBackground(bg);
        h.thumb.setAlpha(selected ? 0.72f : 1f);
        h.box.setScaleX(selected ? 0.92f : 1f);
        h.box.setScaleY(selected ? 0.92f : 1f);
    }

    private List<ZeroOneMediaStore.MediaItem> selectedItems() {
        List<ZeroOneMediaStore.MediaItem> out = new ArrayList<>(mSelected.size());
        for (ZeroOneMediaStore.MediaItem m : mFilteredMedia) {
            if (mSelected.contains(m.uri)) out.add(m);
        }
        return out;
    }

    private void shareSelection() {
        List<ZeroOneMediaStore.MediaItem> items = selectedItems();
        if (items.isEmpty()) return;
        mLoadExec.execute(() -> {
            // Same per-item path as the viewer, so Privacy Share still strips EXIF and GPS.
            ArrayList<Uri> streams = new ArrayList<>(items.size());
            boolean anyImage = false;
            boolean anyVideo = false;
            for (ZeroOneMediaStore.MediaItem m : items) {
                Intent one = ZeroOnePrivacyShare.buildShareIntent(
                        this, m.uri, m.mimeType, m.isVideo);
                Uri stream = one.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
                streams.add(stream != null ? stream : m.uri);
                if (m.isVideo) anyVideo = true; else anyImage = true;
            }
            final boolean hasImage = anyImage;
            String type = hasImage && anyVideo ? "*/*" : (anyVideo ? "video/*" : "image/*");
            mMain.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Intent send;
                if (streams.size() == 1) {
                    send = new Intent(Intent.ACTION_SEND);
                    send.putExtra(Intent.EXTRA_STREAM, streams.get(0));
                } else {
                    send = new Intent(Intent.ACTION_SEND_MULTIPLE);
                    send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, streams);
                }
                send.setType(type);
                send.setClipData(buildClipData(streams));
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (hasImage && ZeroOneGalleryPrefs.isPrivacyStripEnabled(this)) {
                    Toast.makeText(this, R.string.zo_privacy_share_toast,
                            Toast.LENGTH_SHORT).show();
                }
                try {
                    startActivity(Intent.createChooser(send, getString(R.string.zo_action_share)));
                } catch (Exception e) {
                    Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void trashSelection() {
        List<Uri> uris = new ArrayList<>(mSelected);
        if (uris.isEmpty()) return;
        PendingIntent pi = ZeroOneMediaStore.createTrashIntent(this, uris, true);
        if (pi == null) {
            Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        launchMediaStoreIntent(pi);
    }

    private void returnPickedSelection() {
        List<Uri> uris = new ArrayList<>(mSelected);
        if (uris.isEmpty()) return;
        Intent res = new Intent();
        res.setData(uris.get(0));
        res.setClipData(buildClipData(uris));
        res.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        setResult(Activity.RESULT_OK, res);
        finish();
    }

    private ClipData buildClipData(List<Uri> uris) {
        ClipData clip = ClipData.newRawUri(null, uris.get(0));
        for (int i = 1; i < uris.size(); i++) {
            clip.addItem(new ClipData.Item(uris.get(i)));
        }
        return clip;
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

    private final class PhotoGridAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int HEADING = 1;

        final class VH extends RecyclerView.ViewHolder {
            final FrameLayout box;
            final ImageView thumb;
            final TextView badge;
            final TextView fav;
            final TextView check;
            Uri boundUri;
            Future<?> thumbnailLoad;

            VH(FrameLayout root, ImageView img, TextView b, TextView f, TextView c) {
                super(root);
                box = root;
                thumb = img;
                badge = b;
                fav = f;
                check = c;
            }
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == HEADING) {
                TextView heading = new TextView(ZeroOneGalleryActivity.this);
                heading.setTextSize(13);
                heading.setTypeface(null, android.graphics.Typeface.BOLD);
                heading.setPadding(dp(6), dp(12), dp(6), dp(4));
                androidx.core.view.ViewCompat.setAccessibilityHeading(heading, true);
                return new RecyclerView.ViewHolder(heading) {};
            }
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

            TextView check = new TextView(ZeroOneGalleryActivity.this);
            check.setGravity(Gravity.CENTER);
            check.setTextSize(12f);
            check.setTypeface(null, android.graphics.Typeface.BOLD);
            check.setVisibility(View.GONE);
            FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                    dp(24), dp(24), Gravity.TOP | Gravity.END);
            cLp.setMargins(0, dp(6), dp(6), 0);

            TextView fav = new TextView(ZeroOneGalleryActivity.this);
            fav.setText("♥");
            fav.setTextSize(11f);
            fav.setTextColor(0xFFFF6B81);
            FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            fLp.setMargins(0, 0, dp(7), dp(5));
            box.addView(fav, fLp);
            box.addView(check, cLp);

            return new VH(box, img, badge, fav, check);
        }

        @Override
        public int getItemViewType(int position) {
            return mTimeline.mediaAtRow(position) < 0 ? HEADING : 0;
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position,
                @NonNull List<Object> payloads) {
            int media = mTimeline.mediaAtRow(position);
            if (media >= 0 && payloads.contains(PAYLOAD_SELECTION)) {
                bindSelectionState((VH) holder, mFilteredMedia.get(media).uri);
                return;
            }
            onBindViewHolder(holder, position);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            int media = mTimeline.mediaAtRow(position);
            if (media < 0) {
                TextView heading = (TextView) holder.itemView;
                heading.setText(mTimeline.heading(position));
                heading.setTextColor(ZeroOneGalleryStyleEngine.textSecondary(
                        ZeroOneGalleryActivity.this));
                return;
            }
            VH h = (VH) holder;
            ZeroOneMediaStore.MediaItem item = mFilteredMedia.get(media);
            if (h.thumbnailLoad != null) h.thumbnailLoad.cancel(false);
            h.boundUri = item.uri;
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
            Bitmap cached = ZeroOneMediaStore.getCachedThumbnail(targetUri, thumbPx);
            h.thumb.setImageBitmap(cached);
            if (cached != null) reportGridReady();
            if (cached == null) {
                h.thumbnailLoad = mThumbExec.submit(() -> {
                    Bitmap bmp = ZeroOneMediaStore.loadThumbnailSync(
                            ZeroOneGalleryActivity.this, targetUri, thumbPx);
                    if (bmp != null) {
                        mMain.post(() -> {
                            if (targetUri.equals(h.boundUri)) {
                                h.thumb.setImageBitmap(bmp);
                                reportGridReady();
                            }
                        });
                    }
                });
            }

            bindSelectionState(h, item.uri);
            h.box.setOnClickListener(v -> {
                int pos = mTimeline.mediaAtRow(h.getBindingAdapterPosition());
                if (pos < 0) return;
                if (mSelectionMode) {
                    toggleSelection(pos);
                } else {
                    openViewerAt(pos, h.thumb);
                }
            });
            h.box.setOnLongClickListener(v -> {
                int pos = mTimeline.mediaAtRow(h.getBindingAdapterPosition());
                if (pos < 0) return false;
                if (mPickerMode && !mPickMultiple) return false;
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                if (!mSelectionMode) {
                    enterSelectionMode();
                }
                toggleSelection(pos);
                return true;
            });
        }

        @Override
        public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
            if (holder instanceof VH) {
                VH photo = (VH) holder;
                if (photo.thumbnailLoad != null) photo.thumbnailLoad.cancel(false);
                photo.boundUri = null;
            }
            super.onViewRecycled(holder);
        }

        @Override
        public int getItemCount() {
            return mTimeline.rowCount();
        }
    }
}
