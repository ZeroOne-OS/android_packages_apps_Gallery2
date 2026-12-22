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
import android.content.res.ColorStateList;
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
import android.provider.Settings;
import android.text.TextUtils;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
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
import org.zeroone.support.appstyle.ZeroOneDock;
import org.zeroone.support.appstyle.ZeroOneSheet;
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
    private static final int REQ_VAULT_TRASH = 7003;
    private static final int INITIAL_MEDIA_LIMIT = 48;

    private final ExecutorService mLoadExec = Executors.newSingleThreadExecutor();
    private final ExecutorService mThumbExec = Executors.newFixedThreadPool(4);
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private boolean mPickerMode;
    private int mActiveTab = 0; // 0=Photos, 1=Albums, 2=Utilities
    private String mActiveFilter = "all";
    private boolean mVaultUnlocked = false;
    private GalleryTools mTools;
    private GalleryTools.Page mToolsPage = GalleryTools.Page.MAIN;
    /** What the Photos page is limited to when it was opened from Clean up. */
    private final Set<Uri> mReviewUris = new HashSet<>();
    private CharSequence mReviewTitle;
    private boolean mPermissionAsked;
    private ZeroOneSheet mShareSheet;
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
    private ImageView mHeaderBack;
    private ImageView mSearchBtn;

    private HorizontalScrollView mChipScroller;
    private LinearLayout mChipRow;
    private final List<TextView> mFilterChipViews = new ArrayList<>();

    private RecyclerView mPhotosRecycler;
    private GridLayoutManager mGridLayoutManager;
    private PhotoGridAdapter mPhotoAdapter;
    private FrameLayout mEmptyPage;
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

    private ZeroOneDock mDock;
    private ImageView mCameraFab;
    private ZeroOneTabSwipe mTabSwipe;

    // Multi-select on the Photos grid: long-press a tile to start, tap to add or remove.
    private boolean mPickMultiple;
    private boolean mSelectionMode;
    private final Set<Uri> mSelected = new LinkedHashSet<>();
    private LinearLayout mDockRow;
    private LinearLayout mSelectionDock;
    private TextView mSelDoneBtn;
    /** The row a press-and-slide selection began at, or -1. */
    private int mSlideFrom = -1;
    private boolean mSliding;
    /** Goes from an album, a review, a page of Clean up or the search to where it was opened. */
    private final OnBackPressedCallback mPageBack = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            goBack();
        }
    };
    private final OnBackPressedCallback mSelectionBack = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            if (mShareSheet != null && mShareSheet.isOpen()) {
                mShareSheet.close();
            } else {
                exitSelectionMode();
            }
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
        getOnBackPressedDispatcher().addCallback(this, mPageBack);
        getOnBackPressedDispatcher().addCallback(this, mSelectionBack);

        buildUi();
        applySurfaces();
        ensurePermissionsAndLoad();
        if (mPickMultiple) enterSelectionMode();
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
        if (mSelectionMode || mActiveTab != 0 || isLimited()
                || (mSearch != null && mSearch.hasFocus())) {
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
        mTopBar.setMinimumHeight(dp(62));
        mTopBar.setPadding(dp(18), dp(8), dp(14), dp(8));

        mHeaderBack = GalleryUi.iconButton(this, R.drawable.ic_zo_arrow_back,
                getString(R.string.zo_back), ZeroOneGalleryStyleEngine.surfaceLow(this),
                ZeroOneGalleryStyleEngine.textPrimary(this));
        ((LinearLayout.LayoutParams) mHeaderBack.getLayoutParams()).setMarginEnd(dp(12));
        mHeaderBack.setVisibility(View.GONE);
        mHeaderBack.setOnClickListener(v -> {
            if (mPickerMode) finish(); else goBack();
        });
        mTopBar.addView(mHeaderBack);

        mHeaderTitle = GalleryUi.text(this, "", 28f,
                ZeroOneGalleryStyleEngine.textPrimary(this), true);
        mHeaderTitle.setSingleLine(true);
        mHeaderTitle.setEllipsize(TextUtils.TruncateAt.END);
        mHeaderTitle.setLetterSpacing(-0.02f);
        mTopBar.addView(mHeaderTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mSearchBtn = GalleryUi.iconButton(this, R.drawable.ic_zo_search,
                getString(R.string.zo_search_media), ZeroOneGalleryStyleEngine.surfaceLow(this),
                ZeroOneGalleryStyleEngine.textPrimary(this));
        mSearchBtn.setOnClickListener(v -> showSearch(true));
        mTopBar.addView(mSearchBtn);
        column.addView(mTopBar);

        mSearch = new EditText(this);
        mSearch.setSingleLine(true);
        mSearch.setTextSize(16);
        mSearch.setVisibility(View.GONE);
        mSearch.setHint(R.string.zo_search_media);
        mSearch.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        mSearch.setPadding(dp(20), 0, dp(20), 0);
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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        searchParams.setMargins(dp(14), 0, dp(14), dp(8));
        column.addView(mSearch, searchParams);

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
                {"camera", getString(R.string.zo_filter_camera)},
                {"screenshot", getString(R.string.zo_filter_screenshots)},
                {"download", getString(R.string.zo_filter_downloads)},
                {"hdr", getString(R.string.zo_filter_hdr)},
        };
        for (String[] def : chips) {
            TextView tv = new TextView(this);
            tv.setTag(def[0]);
            tv.setText(def[1]);
            tv.setTextSize(14f);
            tv.setTypeface(null, android.graphics.Typeface.BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(16), 0, dp(16), 0);
            tv.setOnClickListener(v -> {
                if (!mPickMultiple) exitSelectionMode();
                mActiveFilter = def[0];
                applyFilterAndRefresh();
                mPhotosRecycler.scrollToPosition(0);
                updateChipStyles();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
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

        mEmptyPage = new FrameLayout(this);
        mEmptyPage.setVisibility(View.GONE);
        contentStack.addView(mEmptyPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setUpGridGestures();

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

            mDock = new ZeroOneDock(this);
            mDock.addPage(R.drawable.ic_zo_photo_library, getString(R.string.zo_tab_photos));
            mDock.addPage(R.drawable.ic_zo_photo_album, getString(R.string.zo_tab_albums));
            mDock.addPage(R.drawable.ic_zo_clean, getString(R.string.zo_tab_clean));
            mDock.setListener(this::openTab);
            LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(0, dp(64), 1f);
            capLp.setMarginEnd(dp(10));
            dockRow.addView(mDock, capLp);

            mCameraFab = new ImageView(this);
            mCameraFab.setImageResource(R.drawable.ic_zo_photo_camera);
            mCameraFab.setScaleType(ImageView.ScaleType.CENTER);
            mCameraFab.setContentDescription(getString(R.string.zo_open_camera));
            mCameraFab.setOnClickListener(v -> launchCamera());
            dockRow.addView(mCameraFab, new LinearLayout.LayoutParams(dp(64), dp(64)));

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

        mTools = new GalleryTools(this, mToolsHost, mThumbExec, mUtilsContainer);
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

    /** From the bottom bar: always the top of that page. */
    private void openTab(int tab) {
        if (isLimited()) {
            mActiveFilter = "all";
            applyFilterAndRefresh();
            updateChipStyles();
        }
        mToolsPage = GalleryTools.Page.MAIN;
        switchTab(tab);
    }

    private void switchTab(int tab) {
        if (tab != 0) {
            exitSelectionMode();
            showSearch(false);
        }
        mActiveTab = tab;
        mPhotosRecycler.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        updateEmptyPage();
        updateDateScroll();
        mAlbumsScroll.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        mUtilsScroll.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
        if (tab == 1) renderAlbums();
        if (tab == 2) renderUtilities();
        updateHeader();
        if (mDock != null) mDock.setSelected(tab);
    }

    /** Whether the Photos page shows an album, or what Clean up found, and not everything. */
    private boolean isLimited() {
        return mActiveFilter.startsWith("album:") || mActiveFilter.equals("review");
    }

    private boolean isSearching() {
        return mSearch != null && mSearch.getVisibility() == View.VISIBLE;
    }

    private void updateHeader() {
        boolean deeper = mActiveTab == 0 ? isLimited()
                : mActiveTab == 2 && mToolsPage != GalleryTools.Page.MAIN;
        mPageBack.setEnabled(deeper || isSearching());
        mHeaderBack.setVisibility(deeper || mPickerMode || isSearching()
                ? View.VISIBLE : View.GONE);
        mSearchBtn.setVisibility(mActiveTab == 0 && !isSearching() && !mSelectionMode
                ? View.VISIBLE : View.GONE);
        mChipScroller.setVisibility(mActiveTab == 0 && !isLimited() ? View.VISIBLE : View.GONE);
        if (mSelectionMode && !mSelected.isEmpty()) {
            updateSelectionTitle();
        } else if (mActiveTab == 1) {
            mHeaderTitle.setText(R.string.zo_tab_albums);
        } else if (mActiveTab == 2) {
            mHeaderTitle.setText(mToolsPage == GalleryTools.Page.VAULT ? R.string.zo_vault_page
                    : mToolsPage == GalleryTools.Page.TRASH ? R.string.zo_trash_page
                    : R.string.zo_tab_clean);
        } else if (mActiveFilter.equals("review")) {
            mHeaderTitle.setText(mReviewTitle);
        } else if (mActiveFilter.startsWith("album:")) {
            mHeaderTitle.setText(mActiveFilter.substring(6));
        } else {
            mHeaderTitle.setText(mPickerMode ? R.string.zo_pick_media : R.string.zo_tab_photos);
        }
    }

    private void goBack() {
        if (isSearching()) {
            showSearch(false);
        } else if (mActiveTab == 2) {
            mVaultUnlocked = false;
            mToolsPage = GalleryTools.Page.MAIN;
            switchTab(2);
        } else if (isLimited()) {
            int from = mActiveFilter.equals("review") ? 2 : 1;
            mActiveFilter = "all";
            applyFilterAndRefresh();
            updateChipStyles();
            switchTab(from);
        }
    }

    private void showSearch(boolean show) {
        if (show == isSearching()) return;
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        mSearch.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            mSearch.requestFocus();
            mSearch.post(() -> keyboard.showSoftInput(mSearch, 0));
        } else {
            keyboard.hideSoftInputFromWindow(mSearch.getWindowToken(), 0);
            mRoot.requestFocus();
            mMain.removeCallbacks(mApplySearch);
            if (mSearch.length() > 0) {
                mSearch.setText("");
                mMain.removeCallbacks(mApplySearch);
                mApplySearch.run();
            }
        }
        updateHeader();
    }

    /** Says why the Photos page has nothing on it, and offers what helps. */
    private void updateEmptyPage() {
        boolean allowed = hasMediaPermission();
        boolean show = mActiveTab == 0
                && (allowed ? mMediaLoaded && mFilteredMedia.isEmpty() : mPermissionAsked);
        mEmptyPage.setVisibility(show ? View.VISIBLE : View.GONE);
        mEmptyPage.removeAllViews();
        if (!show) return;
        View page;
        if (!allowed) {
            boolean refused = !ActivityCompat.shouldShowRequestPermissionRationale(
                    this, mediaPermission());
            page = GalleryUi.empty(this, R.drawable.ic_zo_no_photo,
                    getString(R.string.zo_no_access_title), getString(R.string.zo_no_access_text),
                    getString(refused ? R.string.zo_open_settings : R.string.zo_allow), v -> {
                        if (refused) openAppSettings(); else ensurePermissionsAndLoad();
                    });
        } else if (mSearch.length() > 0) {
            page = GalleryUi.empty(this, R.drawable.ic_zo_image_search,
                    getString(R.string.zo_search_no_results), null, null, null);
        } else if (mActiveFilter.equals("all") && !mPickerMode) {
            page = GalleryUi.empty(this, R.drawable.ic_zo_photo_library,
                    getString(R.string.zo_empty_title), getString(R.string.zo_empty_text),
                    getString(R.string.zo_open_camera), v -> launchCamera());
        } else {
            page = GalleryUi.empty(this, R.drawable.ic_zo_photo_library,
                    getString(R.string.zo_empty_title), null, null, null);
        }
        mEmptyPage.addView(page);
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } catch (RuntimeException e) {
            Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private String mediaPermission() {
        return useGranularMediaPermissions() ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    /** Pinching changes the number of columns; sliding after a long press selects. */
    private void setUpGridGestures() {
        ScaleGestureDetector pinch = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    private float mScale;

                    @Override
                    public boolean onScaleBegin(@NonNull ScaleGestureDetector detector) {
                        mScale = 1f;
                        return !mSliding;
                    }

                    @Override
                    public boolean onScale(@NonNull ScaleGestureDetector detector) {
                        mScale *= detector.getScaleFactor();
                        int columns = mGridLayoutManager.getSpanCount();
                        if (mScale > 1.35f && setColumns(columns - 1)
                                || mScale < 0.74f && setColumns(columns + 1)) {
                            mScale = 1f;
                        }
                        return true;
                    }
                });
        mPhotosRecycler.addOnItemTouchListener(new RecyclerView.OnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(
                    @NonNull RecyclerView view, @NonNull MotionEvent event) {
                pinch.onTouchEvent(event);
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    mSlideFrom = -1;
                    mSliding = false;
                } else if (action == MotionEvent.ACTION_MOVE && mSlideFrom >= 0
                        && event.getPointerCount() == 1) {
                    mSliding = true;
                    return true;
                }
                return event.getPointerCount() > 1;
            }

            @Override
            public void onTouchEvent(@NonNull RecyclerView view, @NonNull MotionEvent event) {
                pinch.onTouchEvent(event);
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_MOVE && mSliding) {
                    slideTo(event.getX(), event.getY());
                } else if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    mSlideFrom = -1;
                    mSliding = false;
                }
            }

            @Override
            public void onRequestDisallowInterceptTouchEvent(boolean disallow) {}
        });
    }

    private boolean setColumns(int columns) {
        if (!ZeroOneGalleryPrefs.setGridColumns(this, columns)) return false;
        int first = mGridLayoutManager.findFirstVisibleItemPosition();
        mGridLayoutManager.setSpanCount(columns);
        mPhotosRecycler.setAdapter(mPhotoAdapter);
        if (first > 0) mGridLayoutManager.scrollToPositionWithOffset(first, 0);
        mPhotosRecycler.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        return true;
    }

    private void slideTo(float x, float y) {
        int edge = dp(72);
        if (y < edge) {
            mPhotosRecycler.scrollBy(0, -dp(10));
        } else if (y > mPhotosRecycler.getHeight() - mPhotosRecycler.getPaddingBottom() - edge) {
            mPhotosRecycler.scrollBy(0, dp(10));
        }
        View child = mPhotosRecycler.findChildViewUnder(x, y);
        int row = child == null ? -1 : mPhotosRecycler.getChildAdapterPosition(child);
        if (row < 0 || !mSelectionMode) return;
        boolean changed = false;
        for (int i = Math.min(row, mSlideFrom); i <= Math.max(row, mSlideFrom); i++) {
            int media = mTimeline.mediaAtRow(i);
            if (media >= 0) changed |= mSelected.add(mFilteredMedia.get(media).uri);
        }
        if (changed) {
            mPhotosRecycler.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            refreshSelectionVisuals();
            updateSelectionTitle();
        }
    }

    private void applySurfaces() {
        ZeroOneGalleryStyleEngine.applyActivityChrome(this, false);
        int bg = ZeroOneGalleryStyleEngine.windowBg(this);
        mRoot.setBackgroundColor(bg);
        mHeaderTitle.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        mSearch.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        mSearch.setHintTextColor(ZeroOneGalleryStyleEngine.textSecondary(this));
        ZeroOneGalleryStyleEngine.applyCardSurface(mSearch, 26f);

        updateChipStyles();
        updateDockStyles();
        if (mSelectionMode) styleSelectionDock();
        if (mActiveTab == 1) renderAlbums();
        if (mActiveTab == 2) renderUtilities();
        updateHeader();
        updateEmptyPage();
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
        if (mDock == null) return;
        mDock.applyStyle();
        ZeroOneGalleryStyleEngine.applyFabSurface(mCameraFab);
        mCameraFab.setImageTintList(
                ColorStateList.valueOf(ZeroOneGalleryStyleEngine.onPrimary(this)));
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
        if (requestCode == REQ_MEDIA_PERMS) {
            mPermissionAsked = true;
            if (hasMediaPermission()) reloadMedia();
            updateEmptyPage();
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
        if (mMediaLoaded && mFilteredMedia.isEmpty()) reportGridReady();
        updateEmptyPage();
        updateHeader();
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
            case "review":
                return mReviewUris.contains(item.uri);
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
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(120);
            mAlbumsContainer.addView(GalleryUi.empty(this, R.drawable.ic_zo_photo_album,
                    getString(R.string.zo_empty_title), getString(R.string.zo_empty_text),
                    null, null), params);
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
        card.setFocusable(true);

        FrameLayout coverWrap = new FrameLayout(this) {
            @Override
            protected void onMeasure(int width, int height) {
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(
                        MeasureSpec.getSize(width), MeasureSpec.EXACTLY));
            }
        };
        GalleryUi.round(coverWrap, 28f);
        coverWrap.setBackgroundColor(ZeroOneGalleryStyleEngine.surfaceMid(this));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverWrap.addView(cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (album.cover != null) {
            Uri uri = album.cover.uri;
            mThumbExec.execute(() -> {
                Bitmap bmp = ZeroOneMediaStore.loadThumbnailSync(this, uri, dp(200));
                if (bmp != null) mMain.post(() -> cover.setImageBitmap(bmp));
            });
        }
        if (album.pinned) {
            ImageView pin = new ImageView(this);
            pin.setImageResource(R.drawable.ic_zo_pin);
            pin.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            pin.setPadding(dp(6), dp(6), dp(6), dp(6));
            pin.setBackground(GalleryUi.shape(0x80000000, dp(15)));
            FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(
                    dp(30), dp(30), Gravity.TOP | Gravity.END);
            at.setMargins(0, dp(10), dp(10), 0);
            coverWrap.addView(pin, at);
        }
        card.addView(coverWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView name = GalleryUi.text(this, album.name, 16f,
                ZeroOneGalleryStyleEngine.textPrimary(this), true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(8), dp(8), dp(8), 0);
        card.addView(name);
        TextView count = GalleryUi.text(this, String.valueOf(album.count), 13.5f,
                ZeroOneGalleryStyleEngine.textSecondary(this), false);
        count.setPadding(dp(8), 0, dp(8), dp(4));
        card.addView(count);

        card.setOnClickListener(v -> {
            mActiveFilter = album.filterKey;
            applyFilterAndRefresh();
            updateChipStyles();
            switchTab(0);
            mPhotosRecycler.scrollToPosition(0);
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
        mTools.render(mToolsPage, mCleanup, mVaultFiles, mVaultUnlocked);
    }

    private final GalleryTools.Host mToolsHost = new GalleryTools.Host() {
        @Override
        public void review(CharSequence title, List<Uri> uris) {
            mReviewTitle = title;
            mReviewUris.clear();
            mReviewUris.addAll(uris);
            mActiveFilter = "review";
            applyFilterAndRefresh();
            switchTab(0);
            mPhotosRecycler.scrollToPosition(0);
        }

        @Override
        public void trash(List<Uri> uris, boolean trash) {
            launchMediaStoreIntent(ZeroOneMediaStore.createTrashIntent(
                    ZeroOneGalleryActivity.this, uris, trash));
        }

        @Override
        public void deleteForever(List<Uri> uris) {
            launchMediaStoreIntent(MediaStore.createDeleteRequest(getContentResolver(), uris));
        }

        @Override
        public void unlockVault() {
            ZeroOneVaultManager.authenticate(ZeroOneGalleryActivity.this, () -> {
                mVaultUnlocked = true;
                renderUtilities();
            }, () -> Toast.makeText(ZeroOneGalleryActivity.this, R.string.zo_vault_auth_failed,
                    Toast.LENGTH_SHORT).show());
        }

        @Override
        public void openVaultFile(File file) {
            ZeroOneGalleryActivity.this.openVaultFile(file);
        }

        @Override
        public void restoreVaultFile(File file) {
            mLoadExec.execute(() -> {
                boolean ok = ZeroOneVaultManager.restoreFromVault(
                        ZeroOneGalleryActivity.this, file);
                mMain.post(() -> {
                    Toast.makeText(ZeroOneGalleryActivity.this,
                            ok ? R.string.zo_restored_toast : R.string.zo_action_failed,
                            Toast.LENGTH_SHORT).show();
                    reloadMedia();
                });
            });
        }

        @Override
        public void open(GalleryTools.Page page) {
            mToolsPage = page;
            switchTab(2);
            mUtilsScroll.scrollTo(0, 0);
        }

        @Override
        public void onStyleChanged() {
            applySurfaces();
        }
    };

    private void launchMediaStoreIntent(PendingIntent pi) {
        launchMediaStoreIntent(pi, REQ_MEDIASTORE_ACTION);
    }

    private void launchMediaStoreIntent(PendingIntent pi, int request) {
        if (pi == null) return;
        try {
            startIntentSenderForResult(pi.getIntentSender(), request, null, 0, 0, 0);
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
        } else if (requestCode == REQ_VAULT_TRASH) {
            // Kept in both places if the originals were not let go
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
        long[] dates = new long[end - start];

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
            dates[idx] = m.dateTakenMs;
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
        viewer.putExtra(ZeroOneViewerActivity.EXTRA_DATES, dates);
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
        styleSelectionDock();

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(68), Gravity.BOTTOM);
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

    /** The actions, in the colors of now. */
    private void styleSelectionDock() {
        if (mSelectionDock == null) return;
        mSelectionDock.removeAllViews();
        ZeroOneGalleryStyleEngine.applyDockCapsule(mSelectionDock);
        if (mPickerMode) {
            mSelDoneBtn = GalleryUi.button(this, "", true);
            mSelDoneBtn.setOnClickListener(v -> returnPickedSelection());
            mSelectionDock.addView(mSelDoneBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            updateSelectionTitle();
            return;
        }
        int text = ZeroOneGalleryStyleEngine.textPrimary(this);
        addSelectionAction(R.drawable.ic_zo_close, R.string.zo_close, text,
                v -> exitSelectionMode());
        addSelectionAction(R.drawable.ic_zo_select_all, R.string.zo_filter_all, text,
                v -> selectAll());
        addSelectionAction(R.drawable.ic_zo_share, R.string.zo_action_share, text,
                v -> shareSelection());
        addSelectionAction(R.drawable.ic_zo_lock, R.string.zo_action_vault, text,
                v -> moveSelectionToVault());
        addSelectionAction(R.drawable.ic_zo_delete, R.string.zo_action_trash,
                ZeroOneGalleryStyleEngine.dangerText(this), v -> trashSelection());
    }

    private void addSelectionAction(int icon, int label, int tint, View.OnClickListener listener) {
        mSelectionDock.addView(GalleryUi.tile(this, icon, getString(label), Color.TRANSPARENT,
                tint, listener), new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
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
        updateDateScroll();
        updateHeader();
        updateSelectionTitle();
    }

    private void exitSelectionMode() {
        if (!mSelectionMode) return;
        if (mPickMultiple) {
            // Choosing is all this screen is for
            finish();
            return;
        }
        mSelectionMode = false;
        mSelected.clear();
        mSelectionBack.setEnabled(false);
        if (mSelectionDock != null) mSelectionDock.setVisibility(View.GONE);
        if (mDockRow != null) {
            mDockRow.setAlpha(1f);
            mDockRow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
        updateDateScroll();
        updateHeader();
        refreshSelectionVisuals();
    }

    private void toggleSelection(int position) {
        if (position < 0 || position >= mFilteredMedia.size()) return;
        Uri uri = mFilteredMedia.get(position).uri;
        if (!mSelected.remove(uri)) mSelected.add(uri);
        mPhotoAdapter.notifyItemChanged(mTimeline.rowOfMedia(position), PAYLOAD_SELECTION);
        if (mSelected.isEmpty() && !mPickMultiple) {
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
        if (mSelected.isEmpty() && !mPickMultiple) {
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
        if (mSelected.isEmpty() && !mPickMultiple) {
            exitSelectionMode();
        } else {
            updateSelectionTitle();
        }
    }

    private void updateSelectionTitle() {
        if (mPickerMode) {
            if (mSelDoneBtn != null) {
                mSelDoneBtn.setText(mSelected.isEmpty() ? getString(R.string.zo_action_done)
                        : getString(R.string.zo_action_done) + " · " + mSelected.size());
                mSelDoneBtn.setEnabled(!mSelected.isEmpty());
                mSelDoneBtn.setAlpha(mSelected.isEmpty() ? 0.5f : 1f);
            }
            return;
        }
        long bytes = 0;
        for (ZeroOneMediaStore.MediaItem item : selectedItems()) bytes += item.sizeBytes;
        String size = " · " + ZeroOneMediaStore.formatBytes(bytes);
        SpannableStringBuilder title = new SpannableStringBuilder(
                getString(R.string.zo_selected_count, mSelected.size()));
        int from = title.length();
        title.append(size);
        title.setSpan(new RelativeSizeSpan(0.55f), from, title.length(), 0);
        title.setSpan(new ForegroundColorSpan(ZeroOneGalleryStyleEngine.textSecondary(this)),
                from, title.length(), 0);
        mHeaderTitle.setText(title);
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
            h.check.setImageResource(R.drawable.ic_zo_check);
            h.check.setImageTintList(
                    ColorStateList.valueOf(ZeroOneGalleryStyleEngine.onPrimary(this)));
        } else {
            bg.setColor(0x66000000);
            bg.setStroke(dp(2), Color.WHITE);
            h.check.setImageDrawable(null);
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
        List<GalleryShareSheet.Item> items = new ArrayList<>();
        for (ZeroOneMediaStore.MediaItem m : selectedItems()) {
            items.add(new GalleryShareSheet.Item(m.uri, m.mimeType, m.isVideo));
        }
        if (items.isEmpty()) return;
        mShareSheet = GalleryShareSheet.show(this, mRoot, mLoadExec, items, () -> {});
    }

    private void moveSelectionToVault() {
        List<ZeroOneMediaStore.MediaItem> items = selectedItems();
        if (items.isEmpty()) return;
        mLoadExec.execute(() -> {
            List<Uri> copied = new ArrayList<>();
            for (ZeroOneMediaStore.MediaItem m : items) {
                if (ZeroOneVaultManager.copyToVault(this, m.uri, m.displayName) != null) {
                    copied.add(m.uri);
                }
            }
            mMain.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(this, copied.size() == items.size()
                        ? R.string.zo_vault_moved_toast : R.string.zo_action_failed,
                        Toast.LENGTH_SHORT).show();
                if (!copied.isEmpty()) {
                    launchMediaStoreIntent(ZeroOneMediaStore.createTrashIntent(
                            this, copied, true), REQ_VAULT_TRASH);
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

    private int dp(float v) {
        return ZeroOneGalleryStyleEngine.dpInt(this, v);
    }

    private final class PhotoGridAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int HEADING = 1;

        final class VH extends RecyclerView.ViewHolder {
            final FrameLayout box;
            final ImageView thumb;
            final TextView badge;
            final ImageView fav;
            final ImageView check;
            Uri boundUri;
            Future<?> thumbnailLoad;

            VH(FrameLayout root, ImageView img, TextView b, ImageView f, ImageView c) {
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
                heading.setTextSize(14);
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
            badge.setTextSize(12f);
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

            ImageView check = new ImageView(ZeroOneGalleryActivity.this);
            check.setPadding(dp(3), dp(3), dp(3), dp(3));
            check.setVisibility(View.GONE);
            FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                    dp(24), dp(24), Gravity.TOP | Gravity.END);
            cLp.setMargins(0, dp(6), dp(6), 0);

            ImageView fav = new ImageView(ZeroOneGalleryActivity.this);
            fav.setImageResource(R.drawable.ic_zo_favorite);
            fav.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(
                    dp(18), dp(18), Gravity.BOTTOM | Gravity.END);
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
            h.box.setContentDescription(item.displayName);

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
                mSlideFrom = h.getBindingAdapterPosition();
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
