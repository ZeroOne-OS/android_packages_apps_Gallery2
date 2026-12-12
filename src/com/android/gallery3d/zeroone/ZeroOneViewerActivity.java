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
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseArray;
import android.view.Gravity;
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
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager.widget.PagerAdapter;
import androidx.viewpager.widget.ViewPager;

import com.android.gallery3d.R;
import com.android.gallery3d.app.TrimVideo;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
    static final String EXTRA_GRID_THUMB_SIZE = "zo_grid_thumb_size";

    private static final int REQ_TRASH = 7101;
    private static final int REQ_FAV = 7102;
    private static final int REQ_VAULT_TRASH = 7103;

    private final ExecutorService mExec = Executors.newSingleThreadExecutor();
    private final ExecutorService mPreviewExec = Executors.newFixedThreadPool(2);
    private final ExecutorService mDetailExec = Executors.newSingleThreadExecutor();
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
    private int mGridThumbSize;

    private final SparseArray<MediaPage> mPages = new SparseArray<>();
    private ViewPager mPager;
    private int mPagerState = ViewPager.SCROLL_STATE_IDLE;
    private boolean mResettingPager;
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

    private Future<?> mExifTask;
    private final Runnable mRequestDetail = this::loadVisibleDetail;
    private Future<?> mDetailTask;
    private int mDetailGeneration;
    private int mPageBinding;
    private Uri mVaultMoveUri;
    private LinearLayout mTopBar;
    private LinearLayout mDock;
    private TextView mFilmstripButton;
    private RecyclerView mFilmstrip;
    private FilmstripAdapter mFilmstripAdapter;
    private boolean mShowFilmstrip;
    private boolean mShowControls = true;
    private int mPageDragStartX;

    private final ZoomableImageView.GestureActions mGestureActions =
            new ZoomableImageView.GestureActions() {
                @Override
                public boolean dragPastPhotoEdge(float distance) {
                    if (!mPager.isFakeDragging()) {
                        int destination = mIndex + (distance < 0 ? 1 : -1);
                        if (destination < 0 || destination >= mUris.size()) return false;
                        mPageDragStartX = mPager.getScrollX();
                        if (!mPager.beginFakeDrag()) return false;
                    }
                    mPager.fakeDragBy(distance);
                    return true;
                }

                @Override
                public void finishPageDrag(boolean cancelled) {
                    if (!mPager.isFakeDragging()) return;
                    if (cancelled) mPager.fakeDragBy(mPager.getScrollX() - mPageDragStartX);
                    mPager.endFakeDrag();
                }

                @Override
                public void dismissPhoto() {
                    finish();
                }
            };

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
        resetPager();
    }

    @Override
    protected void onDestroy() {
        if (mPager != null) {
            mGestureActions.finishPageDrag(true);
            stopVideo();
            mPager.clearOnPageChangeListeners();
            mPager.setAdapter(null);
        }
        mPageBinding++;
        cancelDetailRequest();
        if (mFilmstrip != null) mFilmstrip.setAdapter(null);
        super.onDestroy();
        mExec.shutdownNow();
        mPreviewExec.shutdownNow();
        mDetailExec.shutdownNow();
    }

    private void parseIntent(Intent intent) {
        if (intent == null) return;
        mGridThumbSize = intent.getIntExtra(EXTRA_GRID_THUMB_SIZE, 0);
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

        mPager = new ViewPager(this);
        mPager.setPageMargin(dp(12));
        mPager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int position) {
                if (mResettingPager || position == mIndex) return;
                cancelDetailRequest();
                stopVideo();
                int previous = mIndex;
                mIndex = position;
                bindCurrent();
                updateFilmstripSelection(previous);
                if (mPagerState == ViewPager.SCROLL_STATE_IDLE) finishPageChange();
            }

            @Override
            public void onPageScrollStateChanged(int state) {
                mPagerState = state;
                if (!mResettingPager && state == ViewPager.SCROLL_STATE_IDLE) finishPageChange();
            }
        });
        root.addView(mPager, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top Floating Ceramic Bar
        LinearLayout topBar = new LinearLayout(this);
        mTopBar = topBar;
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
        if (mUris.size() > 1) {
            mFilmstripButton = buildTopPill("▦");
            mFilmstripButton.setContentDescription(getString(R.string.zo_viewer_filmstrip));
            mFilmstripButton.setOnClickListener(v -> {
                mShowFilmstrip = !mShowFilmstrip;
                updateControls();
                if (mShowFilmstrip) mFilmstrip.scrollToPosition(mIndex);
            });
            topBar.addView(mFilmstripButton);
        }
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
        mDock = dock;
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
        buildFilmstrip(root);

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
        mExifSheet.setVisibility(View.GONE);

        String name = (mNames != null && mIndex < mNames.size()) ? mNames.get(mIndex) : "Media";
        boolean isVideo = mIsVideos != null && mIndex < mIsVideos.length && mIsVideos[mIndex];
        boolean isFav = mIsFavs != null && mIndex < mIsFavs.length && mIsFavs[mIndex];
        long size = mSizes != null && mIndex < mSizes.length ? mSizes[mIndex] : 0L;
        mMetaPill.setText(name + " ⓘ");
        mFavBtn.setTextColor(isFav ? 0xFFFF6B81 : Color.WHITE);
        mFavBtn.setVisibility(mFromVault ? View.GONE : View.VISIBLE);
        mEditBtn.setText(isVideo ? getString(R.string.zo_action_trim)
                : getString(R.string.zo_action_edit));

        mExifTitle.setText(name);
        mExifSub.setText(size > 0 ? ZeroOneMediaStore.formatBytes(size) : "");
        mExifBody.setText(R.string.zo_loading_exif);
        if (mExifTask != null) mExifTask.cancel(false);
        mExifTask = null;
        mPageBinding++;
    }

    private void loadExif() {
        Uri uri = Uri.parse(mUris.get(mIndex));
        int width = mWidths != null && mIndex < mWidths.length ? mWidths[mIndex] : 0;
        int height = mHeights != null && mIndex < mHeights.length ? mHeights[mIndex] : 0;
        int binding = mPageBinding;
        mExifTask = mExec.submit(() -> {
            ZeroOnePrivacyShare.ExifSummary exif =
                    ZeroOnePrivacyShare.readExif(this, uri, width, height);
            mMain.post(() -> {
                if (binding == mPageBinding) {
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
        int position = mIndex + delta;
        boolean adjacent = position >= 0 && position < mUris.size();
        mPager.setCurrentItem((position + mUris.size()) % mUris.size(), adjacent);
    }

    private void resetPager() {
        cancelDetailRequest();
        stopVideo();
        mResettingPager = true;
        mPager.setAdapter(new MediaPagerAdapter());
        mPager.setCurrentItem(mIndex, false);
        mPagerState = ViewPager.SCROLL_STATE_IDLE;
        mResettingPager = false;
        mFilmstripAdapter.notifyDataSetChanged();
        updateControls();
        if (mShowFilmstrip && mUris.size() > 1) mFilmstrip.scrollToPosition(mIndex);
        bindCurrent();
        finishPageChange();
    }

    private void finishPageChange() {
        for (int i = 0; i < mPages.size(); i++) {
            MediaPage page = mPages.valueAt(i);
            if (mPages.keyAt(i) != mIndex && page.image != null) page.image.resetZoom();
        }
        MediaPage current = mPages.get(mIndex);
        if (current != null && current.video != null && mVideoView != current.video) {
            mVideoView = current.video;
            mVideoView.setVisibility(View.VISIBLE);
            mVideoView.setVideoURI(Uri.parse(mUris.get(mIndex)));
            mVideoView.start();
        }
        if (current != null && current.photoLoaded) scheduleVisibleDetail(current);
    }

    private void stopVideo() {
        if (mVideoView != null) {
            mVideoView.stopPlayback();
            mVideoView.setVisibility(View.INVISIBLE);
            MediaPage page = mPages.get(mIndex);
            if (page != null && page.poster != null) page.poster.setVisibility(View.VISIBLE);
            mVideoView = null;
        }
    }

    private void buildFilmstrip(FrameLayout root) {
        mFilmstrip = new RecyclerView(this);
        mFilmstrip.setLayoutManager(new LinearLayoutManager(this, RecyclerView.HORIZONTAL, false));
        mFilmstrip.setItemAnimator(null);
        mFilmstrip.setPadding(dp(10), 0, dp(10), 0);
        mFilmstrip.setClipToPadding(false);
        mFilmstripAdapter = new FilmstripAdapter();
        mFilmstrip.setAdapter(mFilmstripAdapter);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64), Gravity.BOTTOM);
        params.bottomMargin = dp(82);
        root.addView(mFilmstrip, params);
        mFilmstrip.setVisibility(View.GONE);
    }

    private void updateControls() {
        int visibility = mShowControls ? View.VISIBLE : View.INVISIBLE;
        mTopBar.setVisibility(visibility);
        mDock.setVisibility(visibility);
        int arrows = mUris.size() > 1 ? visibility : View.GONE;
        if (mPrevBtn != null) mPrevBtn.setVisibility(arrows);
        if (mNextBtn != null) mNextBtn.setVisibility(arrows);
        if (mFilmstripButton != null) {
            mFilmstripButton.setVisibility(mUris.size() > 1 ? View.VISIBLE : View.GONE);
            mFilmstripButton.setSelected(mShowFilmstrip);
        }
        mFilmstrip.setVisibility(mShowControls && mShowFilmstrip && mUris.size() > 1
                ? View.VISIBLE : View.GONE);
    }

    private void updateFilmstripSelection(int previous) {
        mFilmstripAdapter.notifyItemChanged(previous);
        mFilmstripAdapter.notifyItemChanged(mIndex);
        if (mFilmstrip.isShown()) mFilmstrip.smoothScrollToPosition(mIndex);
    }

    private static final class FilmstripItem extends RecyclerView.ViewHolder {
        final ImageView image;
        Uri uri;
        Future<?> load;

        FilmstripItem(FrameLayout root, ImageView image) {
            super(root);
            this.image = image;
        }
    }

    private final class FilmstripAdapter extends RecyclerView.Adapter<FilmstripItem> {
        @Override
        public int getItemCount() {
            return mUris.size();
        }

        @NonNull
        @Override
        public FilmstripItem onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            FrameLayout tile = new FrameLayout(ZeroOneViewerActivity.this);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(dp(62), dp(62));
            params.setMarginEnd(dp(4));
            tile.setLayoutParams(params);
            tile.setPadding(dp(2), dp(2), dp(2), dp(2));
            ImageView thumbnail = new ImageView(ZeroOneViewerActivity.this);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(thumbnail, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            FilmstripItem holder = new FilmstripItem(tile, thumbnail);
            tile.setOnClickListener(v -> {
                int position = holder.getBindingAdapterPosition();
                if (position != RecyclerView.NO_POSITION) {
                    mPager.setCurrentItem(position, Math.abs(mIndex - position) == 1);
                }
            });
            return holder;
        }

        @Override
        public void onBindViewHolder(@NonNull FilmstripItem holder, int position) {
            if (holder.load != null) holder.load.cancel(false);
            Uri uri = Uri.parse(mUris.get(position));
            holder.uri = uri;
            boolean selected = position == mIndex;
            holder.itemView.setSelected(selected);
            holder.itemView.setBackgroundColor(selected ? Color.WHITE : 0xFF26272B);
            holder.itemView.setContentDescription(mNames != null && position < mNames.size()
                    ? mNames.get(position) : uri.getLastPathSegment());
            int size = mGridThumbSize > 0 ? mGridThumbSize : dp(64);
            Bitmap cached = ZeroOneMediaStore.getCachedThumbnail(uri, size);
            holder.image.setImageBitmap(cached);
            if (cached != null) return;
            holder.load = mPreviewExec.submit(() -> {
                Bitmap thumbnail = ZeroOneMediaStore.loadThumbnailSync(
                        ZeroOneViewerActivity.this, uri, size);
                if (thumbnail != null) mMain.post(() -> {
                    if (uri.equals(holder.uri)) holder.image.setImageBitmap(thumbnail);
                });
            });
        }

        @Override
        public void onViewRecycled(@NonNull FilmstripItem holder) {
            if (holder.load != null) holder.load.cancel(false);
            holder.uri = null;
            super.onViewRecycled(holder);
        }
    }

    private static final class MediaPage {
        final FrameLayout container;
        ZoomableImageView image;
        VideoView video;
        ImageView poster;
        Future<?> decode;
        Uri uri;
        boolean photoLoaded;
        int rotation;

        MediaPage(FrameLayout container) {
            this.container = container;
        }
    }

    private final class MediaPagerAdapter extends PagerAdapter {
        @Override
        public int getCount() {
            return mUris.size();
        }

        @Override
        public boolean isViewFromObject(View view, Object object) {
            return view == ((MediaPage) object).container;
        }

        @Override
        public Object instantiateItem(ViewGroup parent, int position) {
            MediaPage page = new MediaPage(new FrameLayout(ZeroOneViewerActivity.this));
            mPages.put(position, page);
            Uri uri = Uri.parse(mUris.get(position));
            page.uri = uri;
            if (mIsVideos != null && position < mIsVideos.length && mIsVideos[position]) {
                VideoView video = new VideoView(ZeroOneViewerActivity.this);
                page.video = video;
                video.setVisibility(View.INVISIBLE);
                video.setOnClickListener(v -> {
                    if (video.isPlaying()) video.pause();
                    else video.start();
                });
                page.container.addView(video, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER));
                ImageView poster = new ImageView(ZeroOneViewerActivity.this);
                page.poster = poster;
                poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
                page.container.addView(poster, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                video.setOnInfoListener((player, what, extra) -> {
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START
                            && video == mVideoView) poster.setVisibility(View.INVISIBLE);
                    return false;
                });
                page.decode = mPreviewExec.submit(() -> {
                    Bitmap preview = ZeroOneMediaStore.loadThumbnailSync(
                            ZeroOneViewerActivity.this, uri, dp(320));
                    if (preview != null) mMain.post(() -> {
                        if (mPages.get(position) == page) poster.setImageBitmap(preview);
                    });
                });
            } else {
                page.image = new ZoomableImageView(ZeroOneViewerActivity.this);
                page.image.setGestureActions(mGestureActions);
                page.image.setViewportChangedListener(() -> scheduleVisibleDetail(page));
                page.image.setContentDescription(getString(R.string.zo_viewer_toggle_controls));
                page.image.setOnClickListener(v -> {
                    mShowControls = !mShowControls;
                    if (!mShowControls) mExifSheet.setVisibility(View.GONE);
                    updateControls();
                });
                page.container.addView(page.image, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                if (mGridThumbSize > 0) {
                    Bitmap preview = ZeroOneMediaStore.getCachedThumbnail(uri, mGridThumbSize);
                    if (preview != null) page.image.setPhotoBitmap(preview);
                }
                page.decode = mExec.submit(() -> loadPhoto(page, position, uri));
            }
            parent.addView(page.container);
            return page;
        }

        @Override
        public void finishUpdate(ViewGroup parent) {
            if (!mResettingPager && mPagerState == ViewPager.SCROLL_STATE_IDLE
                    && mPager.getCurrentItem() == mIndex) {
                finishPageChange();
            }
        }

        @Override
        public void destroyItem(ViewGroup parent, int position, Object object) {
            MediaPage page = (MediaPage) object;
            if (page.video != null && page.video == mVideoView) stopVideo();
            if (page.decode != null) page.decode.cancel(false);
            mPages.remove(position);
            parent.removeView(page.container);
        }
    }

    private void loadPhoto(MediaPage page, int position, Uri uri) {
        int rotation = ZeroOnePrivacyShare.readOrientationDegrees(this, uri);
        Bitmap bitmap = ZeroOneMediaStore.decodeSampledBitmap(this, uri, 1600);
        if (bitmap == null) return;
        Bitmap photo = bitmap;
        if (rotation != 0) {
            Matrix matrix = new Matrix();
            matrix.setRotate(rotation);
            photo = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(),
                    matrix, true);
            if (photo != bitmap) bitmap.recycle();
        }
        Bitmap result = photo;
        mMain.post(() -> {
            if (mPages.get(position) == page) {
                page.rotation = rotation;
                page.photoLoaded = true;
                page.image.setPhotoBitmap(result);
            } else {
                result.recycle();
            }
        });
    }

    private void scheduleVisibleDetail(MediaPage page) {
        if (!page.photoLoaded || page != mPages.get(mIndex)
                || mPagerState != ViewPager.SCROLL_STATE_IDLE) return;
        cancelDetailRequest();
        mMain.postDelayed(mRequestDetail, 120);
    }

    private void cancelDetailRequest() {
        mDetailGeneration++;
        mMain.removeCallbacks(mRequestDetail);
        if (mDetailTask != null) {
            mDetailTask.cancel(false);
            mDetailTask = null;
        }
    }

    private void loadVisibleDetail() {
        MediaPage page = mPages.get(mIndex);
        if (page == null || !page.photoLoaded) return;
        PhotoDetail.Request request = page.image.getDetailRequest();
        if (request == null) return;
        int generation = mDetailGeneration;
        mDetailTask = mDetailExec.submit(() -> {
            PhotoDetail detail = PhotoDetail.decode(this, page.uri, page.rotation, request);
            if (detail == null) return;
            mMain.post(() -> {
                if (generation == mDetailGeneration && page == mPages.get(mIndex)) {
                    page.image.setDetail(detail);
                } else {
                    detail.bitmap.recycle();
                }
            });
        });
    }

    private void toggleExifSheet() {
        boolean show = mExifSheet.getVisibility() != View.VISIBLE;
        mExifSheet.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && mExifTask == null) loadExif();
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
        if (mVaultMoveUri != null) return;
        Uri uri = Uri.parse(mUris.get(mIndex));
        mVaultMoveUri = uri;
        String name = (mNames != null && mIndex < mNames.size()) ? mNames.get(mIndex) : "photo.jpg";
        mExec.execute(() -> {
            File copied = ZeroOneVaultManager.copyToVault(this, uri, name);
            mMain.post(() -> {
                if (isDestroyed() || isFinishing()) return;
                if (copied == null) {
                    mVaultMoveUri = null;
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
                        return;
                    } catch (IntentSender.SendIntentException ignored) {}
                }
                mVaultMoveUri = null;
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
        if (requestCode == REQ_VAULT_TRASH) {
            Uri moved = mVaultMoveUri;
            mVaultMoveUri = null;
            if (resultCode == Activity.RESULT_OK && moved != null) {
                removeItem(mUris.indexOf(moved.toString()));
            }
            return;
        }
        if (resultCode != Activity.RESULT_OK) return;
        if (requestCode == REQ_FAV && mIsFavs != null && mIndex < mIsFavs.length) {
            mIsFavs[mIndex] = !mIsFavs[mIndex];
            mFavBtn.setTextColor(mIsFavs[mIndex] ? 0xFFFF6B81 : Color.WHITE);
        } else if (requestCode == REQ_TRASH) {
            removeItem(mIndex);
        }
    }

    /**
     * Keeps the selected media when another page is removed. If the selected page is
     * removed, selects its successor or the last remaining page.
     */
    private void removeItem(int removed) {
        if (removed < 0 || removed >= mUris.size()) return;
        if (mUris.size() == 1) {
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

        if (removed < mIndex) mIndex--;
        mIndex = Math.min(mIndex, mUris.size() - 1);
        if (mUris.size() <= 1) {
            if (mPrevBtn != null) mPrevBtn.setVisibility(View.GONE);
            if (mNextBtn != null) mNextBtn.setVisibility(View.GONE);
        }
        resetPager();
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
