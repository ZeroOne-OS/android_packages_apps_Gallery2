/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.activity.OnBackPressedCallback;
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
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.zeroone.support.appstyle.ZeroOneSheet;

/**
 * Shows one picture or video at a time.
 *
 * <p>Swiping sideways goes to the next one, down goes back and up shows the details. A tap hides
 * everything but the picture. A video plays at double speed while it is held.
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
    public static final String EXTRA_DATES = "zo_dates";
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
    private long[] mDates;
    private int mIndex = 0;
    private boolean mFromVault = false;
    private int mGridThumbSize;

    private final SparseArray<MediaPage> mPages = new SparseArray<>();
    private ViewPager mPager;
    private int mPagerState = ViewPager.SCROLL_STATE_IDLE;
    private boolean mResettingPager;
    private VideoView mVideoView;
    private FrameLayout mRoot;
    private TextView mTitle;
    private TextView mSubtitle;
    private ImageView mFavBtn;
    private ZeroOneSheet mSheet;
    private TextView mPlace;
    private TextView mCamera;
    private TextView mSizeText;
    private View mPlaceRow;
    private View mCameraRow;
    private LinearLayout mTimeRow;
    private SeekBar mSeek;
    private TextView mTimeNow;
    private TextView mTimeAll;
    private ImageView mPlayBtn;
    private MediaPlayer mPlayer;
    private boolean mSeeking;
    private boolean mMuted;
    private Future<?> mExifTask;
    private final Runnable mRequestDetail = this::loadVisibleDetail;
    private Future<?> mDetailTask;
    private int mDetailGeneration;
    private int mPageBinding;
    private Uri mVaultMoveUri;
    private LinearLayout mTopBar;
    private LinearLayout mDock;
    private RecyclerView mFilmstrip;
    private FilmstripAdapter mFilmstripAdapter;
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

                @Override
                public void showDetails() {
                    toggleDetails();
                }
            };

    private final OnBackPressedCallback mCloseSheet = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            if (mSheet != null) mSheet.close();
        }
    };

    private final Runnable mTick = this::updateTime;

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
        getOnBackPressedDispatcher().addCallback(this, mCloseSheet);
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
            mDates = intent.getLongArrayExtra(EXTRA_DATES);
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
            mDates = new long[]{0L};
            mIndex = 0;
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        mRoot = root;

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

        ImageView back = roundButton(R.drawable.ic_zo_arrow_back, R.string.zo_back,
                v -> finish());
        topBar.addView(back);

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(10), 0, dp(10), 0);
        mTitle = GalleryUi.text(this, "", 16f, Color.WHITE, true);
        mSubtitle = GalleryUi.text(this, "", 13f, 0xCCFFFFFF, false);
        for (TextView line : new TextView[] {mTitle, mSubtitle}) {
            line.setGravity(Gravity.CENTER);
            line.setSingleLine(true);
            line.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            line.setShadowLayer(dp(3), 0, 0, 0xB3000000);
            words.addView(line, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        topBar.addView(words, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mFavBtn = roundButton(R.drawable.ic_zo_favorite_border, R.string.zo_filter_fav,
                v -> toggleFavorite());
        topBar.addView(mFavBtn);
        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        LinearLayout dock = new LinearLayout(this);
        mDock = dock;
        dock.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72), Gravity.BOTTOM);
        dockLp.setMargins(dp(12), 0, dp(12), dp(16));
        root.addView(dock, dockLp);
        buildFilmstrip(root);
        buildTimeRow(root);

        // The photo keeps its place when the bars of the system come and go
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            mTopBar.setPadding(dp(12) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8));
            setBottom(mDock, 16, bars);
            setBottom(mFilmstrip, 98, bars);
            setBottom(mTimeRow, 96, bars);
            return insets;
        });
        setContentView(root);
    }

    private void setBottom(View view, int distance, Insets bars) {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
        params.bottomMargin = dp(distance) + bars.bottom;
        view.setLayoutParams(params);
    }

    private boolean isVideo(int index) {
        return mIsVideos != null && index >= 0 && index < mIsVideos.length && mIsVideos[index];
    }

    private void fillDock() {
        mDock.removeAllViews();
        boolean video = isVideo(mIndex);
        action(R.drawable.ic_zo_share, R.string.zo_action_share, v -> shareCurrent());
        action(video ? R.drawable.ic_zo_trim : R.drawable.ic_zo_tune,
                video ? R.string.zo_action_trim : R.string.zo_action_edit,
                v -> editOrTrimCurrent());
        action(R.drawable.ic_zo_info, R.string.zo_action_details, v -> toggleDetails());
        if (!mFromVault) {
            action(R.drawable.ic_zo_delete, R.string.zo_action_trash, v -> trashCurrent());
        }
    }

    private void action(int icon, int label, View.OnClickListener listener) {
        mDock.addView(GalleryUi.tile(this, icon, getString(label), 0x9926272B, Color.WHITE,
                listener), GalleryUi.share(this));
    }

    private ImageView roundButton(int icon, int description, View.OnClickListener listener) {
        ImageView button = GalleryUi.iconButton(
                this, icon, getString(description), 0x80000000, Color.WHITE);
        button.setOnClickListener(listener);
        return button;
    }

    private String nameOf(int index) {
        return mNames != null && index < mNames.size() ? mNames.get(index) : "";
    }

    private void bindCurrent() {
        if (mIndex < 0 || mIndex >= mUris.size()) {
            finish();
            return;
        }
        if (mSheet != null) mSheet.close();
        long date = mDates != null && mIndex < mDates.length ? mDates[mIndex] : 0L;
        boolean fav = mIsFavs != null && mIndex < mIsFavs.length && mIsFavs[mIndex];
        mTitle.setText(date > 0 ? DateUtils.formatDateTime(this, date,
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME
                        | DateUtils.FORMAT_ABBREV_MONTH) : nameOf(mIndex));
        mSubtitle.setText(date > 0 ? nameOf(mIndex) : "");
        mSubtitle.setVisibility(date > 0 ? View.VISIBLE : View.GONE);
        showFavorite(fav);
        mFavBtn.setVisibility(mFromVault || mIsFavs == null ? View.INVISIBLE : View.VISIBLE);
        fillDock();
        if (mExifTask != null) mExifTask.cancel(false);
        mExifTask = null;
        mPageBinding++;
    }

    private void showFavorite(boolean fav) {
        mFavBtn.setImageResource(
                fav ? R.drawable.ic_zo_favorite : R.drawable.ic_zo_favorite_border);
        mFavBtn.setSelected(fav);
    }

    // ---- Details ----------------------------------------------------------------------------

    private void toggleDetails() {
        if (mSheet != null) {
            mSheet.close();
            return;
        }
        mSheet = new ZeroOneSheet(this);
        mSheet.addTitle(mTitle.getText());
        int width = mWidths != null && mIndex < mWidths.length ? mWidths[mIndex] : 0;
        int height = mHeights != null && mIndex < mHeights.length ? mHeights[mIndex] : 0;
        long size = mSizes != null && mIndex < mSizes.length ? mSizes[mIndex] : 0L;
        mPlaceRow = detail(R.drawable.ic_zo_place, getString(R.string.zo_loading_exif), " ");
        ViewGroup placeWords = (ViewGroup) ((ViewGroup) mPlaceRow).getChildAt(1);
        mPlace = (TextView) placeWords.getChildAt(0);
        placeWords.getChildAt(1).setVisibility(View.GONE);
        mCameraRow = detail(R.drawable.ic_zo_photo_camera, " ", " ");
        mCameraRow.setVisibility(View.GONE);
        ViewGroup camera = (ViewGroup) ((ViewGroup) mCameraRow).getChildAt(1);
        mCamera = (TextView) camera.getChildAt(0);
        String pixels = width > 0 && height > 0 ? width + " × " + height : "";
        String bytes = size > 0 ? ZeroOneMediaStore.formatBytes(size) : "";
        View sizeRow = detail(R.drawable.ic_zo_image, nameOf(mIndex),
                pixels + (!pixels.isEmpty() && !bytes.isEmpty() ? " · " : "") + bytes);
        ViewGroup sizeWords = (ViewGroup) ((ViewGroup) sizeRow).getChildAt(1);
        mSizeText = sizeWords.getChildCount() > 1 ? (TextView) sizeWords.getChildAt(1) : null;
        if (!mFromVault) {
            View vault = GalleryUi.row(this, R.drawable.ic_zo_lock,
                    getString(R.string.zo_move_to_vault), getString(R.string.zo_vault_text),
                    GalleryUi.chevron(this), v -> {
                        mSheet.close();
                        moveToVault();
                    });
            mSheet.content().addView(vault);
        }
        mSheet.show(mRoot, () -> {
            mSheet = null;
            mCloseSheet.setEnabled(false);
        });
        mCloseSheet.setEnabled(true);
        loadExif(width, height, bytes);
    }

    private View detail(int icon, CharSequence title, CharSequence text) {
        View row = GalleryUi.row(this, icon, title, text, null, null);
        row.setBackground(null);
        row.setPadding(0, dp(6), 0, dp(6));
        mSheet.content().addView(row);
        return row;
    }

    private void loadExif(int width, int height, String bytes) {
        Uri uri = Uri.parse(mUris.get(mIndex));
        int binding = mPageBinding;
        ZeroOneSheet sheet = mSheet;
        mExifTask = mExec.submit(() -> {
            ZeroOnePrivacyShare.ExifSummary exif =
                    ZeroOnePrivacyShare.readExif(this, uri, width, height);
            mMain.post(() -> {
                if (binding != mPageBinding || sheet != mSheet) return;
                if (exif.hasGps) {
                    // Not looked up by name: that would send the place to a server
                    mPlace.setText(exif.location);
                    TextView open = (TextView) ((ViewGroup) mPlace.getParent()).getChildAt(1);
                    open.setText(R.string.zo_show_map);
                    open.setVisibility(View.VISIBLE);
                    mPlaceRow.setOnClickListener(v -> showOnMap(exif));
                } else {
                    mPlace.setText(R.string.zo_no_place);
                }
                if (!exif.camera.isEmpty() || !exif.optics.isEmpty()) {
                    mCameraRow.setVisibility(View.VISIBLE);
                    mCamera.setText(exif.camera.isEmpty() ? exif.optics : exif.camera);
                    ViewGroup words = (ViewGroup) mCamera.getParent();
                    TextView optics = (TextView) words.getChildAt(1);
                    optics.setText(exif.camera.isEmpty() ? "" : exif.optics);
                }
                if (mSizeText != null && !exif.resolution.isEmpty()) {
                    mSizeText.setText(exif.resolution + (bytes.isEmpty() ? "" : " · " + bytes));
                }
            });
        });
    }

    private void showOnMap(ZeroOnePrivacyShare.ExifSummary exif) {
        String at = String.format(Locale.US, "%f,%f", exif.latitude, exif.longitude);
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + at + "?q=" + at)));
        } catch (RuntimeException e) {
            Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
        }
    }

    // ---- Video ------------------------------------------------------------------------------

    private void buildTimeRow(FrameLayout root) {
        mTimeRow = new LinearLayout(this);
        mTimeRow.setGravity(Gravity.CENTER_VERTICAL);
        mPlayBtn = roundButton(R.drawable.ic_zo_pause, R.string.zo_play_pause, v -> playPause());
        mTimeRow.addView(mPlayBtn);
        mTimeNow = GalleryUi.text(this, "0:00", 14f, Color.WHITE, true);
        mTimeNow.setPadding(dp(10), 0, 0, 0);
        mTimeRow.addView(mTimeNow);
        mSeek = new SeekBar(this);
        mSeek.setMinimumHeight(dp(48));
        mSeek.setContentDescription(getString(R.string.zo_video_position));
        mSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) mTimeNow.setText(ZeroOneMediaStore.formatDuration(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                mSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                mSeeking = false;
                if (mVideoView != null) mVideoView.seekTo(bar.getProgress());
            }
        });
        mTimeRow.addView(mSeek, new LinearLayout.LayoutParams(0, dp(48), 1f));
        mTimeAll = GalleryUi.text(this, "0:00", 14f, Color.WHITE, true);
        mTimeRow.addView(mTimeAll);
        ImageView sound = roundButton(R.drawable.ic_zo_volume_up, R.string.zo_sound, v -> {
            mMuted = !mMuted;
            ((ImageView) v).setImageResource(
                    mMuted ? R.drawable.ic_zo_volume_off : R.drawable.ic_zo_volume_up);
            applySound();
        });
        ((LinearLayout.LayoutParams) sound.getLayoutParams()).setMarginStart(dp(10));
        mTimeRow.addView(sound);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52), Gravity.BOTTOM);
        params.setMargins(dp(14), 0, dp(14), dp(96));
        root.addView(mTimeRow, params);
        mTimeRow.setVisibility(View.GONE);
    }

    private void playPause() {
        if (mVideoView == null) return;
        if (mVideoView.isPlaying()) mVideoView.pause(); else mVideoView.start();
        updateTime();
    }

    private void applySound() {
        if (mPlayer == null) return;
        try {
            float volume = mMuted ? 0f : 1f;
            mPlayer.setVolume(volume, volume);
        } catch (IllegalStateException ignored) {
            // Already released with its page
        }
    }

    /** Plays at double speed while the picture is held. */
    private void setFast(boolean fast) {
        if (mPlayer == null || mVideoView == null || !mVideoView.isPlaying()) return;
        try {
            mPlayer.setPlaybackParams(mPlayer.getPlaybackParams().setSpeed(fast ? 2f : 1f));
        } catch (IllegalStateException | IllegalArgumentException ignored) {
            // Not every video can be played faster
        }
    }

    private void updateTime() {
        mMain.removeCallbacks(mTick);
        if (mVideoView == null) return;
        int duration = Math.max(0, mVideoView.getDuration());
        mSeek.setMax(Math.max(1, duration));
        mTimeAll.setText(ZeroOneMediaStore.formatDuration(duration));
        if (!mSeeking) {
            int now = Math.max(0, mVideoView.getCurrentPosition());
            mSeek.setProgress(now);
            mTimeNow.setText(ZeroOneMediaStore.formatDuration(now));
        }
        boolean playing = mVideoView.isPlaying();
        mPlayBtn.setImageResource(playing ? R.drawable.ic_zo_pause : R.drawable.ic_zo_play);
        if (playing) mMain.postDelayed(mTick, 200);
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
        if (mUris.size() > 1) mFilmstrip.scrollToPosition(mIndex);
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
            VideoView view = mVideoView;
            view.setOnPreparedListener(player -> {
                if (view != mVideoView) return;
                mPlayer = player;
                applySound();
                updateTime();
            });
            view.setOnCompletionListener(player -> updateTime());
            view.setOnErrorListener((player, what, extra) -> {
                if (view == mVideoView) showBroken(current);
                return true;
            });
            view.setVideoURI(Uri.parse(mUris.get(mIndex)));
            view.start();
        }
        updateControls();
        if (current != null && current.photoLoaded) scheduleVisibleDetail(current);
    }

    private void stopVideo() {
        if (mVideoView != null) {
            mMain.removeCallbacks(mTick);
            mPlayer = null;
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
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(54),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        params.bottomMargin = dp(98);
        root.addView(mFilmstrip, params);
        mFilmstrip.setVisibility(View.GONE);
    }

    private void updateControls() {
        int visibility = mShowControls ? View.VISIBLE : View.INVISIBLE;
        mTopBar.setVisibility(visibility);
        mDock.setVisibility(visibility);
        boolean video = mVideoView != null;
        mTimeRow.setVisibility(video && mShowControls ? View.VISIBLE : View.GONE);
        mFilmstrip.setVisibility(!video && mShowControls && mUris.size() > 1
                ? View.VISIBLE : View.GONE);
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) {
            bars.setSystemBarsBehavior(
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (mShowControls) {
                bars.show(WindowInsets.Type.systemBars());
            } else {
                bars.hide(WindowInsets.Type.systemBars());
            }
        }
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
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(dp(42), dp(54));
            params.setMarginEnd(dp(4));
            tile.setLayoutParams(params);
            GalleryUi.round(tile, 11f);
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
            holder.itemView.setBackgroundColor(0xFF26272B);
            holder.itemView.setAlpha(selected ? 1f : 0.55f);
            holder.itemView.setScaleY(selected ? 1f : 0.82f);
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
                page.container.setContentDescription(getString(R.string.zo_viewer_toggle_controls));
                page.container.setOnClickListener(v -> toggleControls());
                page.container.setOnLongClickListener(v -> {
                    setFast(true);
                    return true;
                });
                float[] down = new float[2];
                page.container.setOnTouchListener((v, event) -> {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        down[0] = event.getX();
                        down[1] = event.getY();
                    } else if (action == MotionEvent.ACTION_UP) {
                        float dy = event.getY() - down[1];
                        if (Math.abs(dy) > dp(72)
                                && Math.abs(dy) > Math.abs(event.getX() - down[0]) * 1.5f) {
                            // Not a tap: without this the controls would change too
                            v.setPressed(false);
                            event.setAction(MotionEvent.ACTION_CANCEL);
                            if (dy > 0) finish(); else toggleDetails();
                        }
                    }
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        setFast(false);
                    }
                    return false;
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
                page.image.setOnClickListener(v -> toggleControls());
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
        if (bitmap == null) {
            mMain.post(() -> {
                if (mPages.get(position) == page) showBroken(page);
            });
            return;
        }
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

    private void toggleControls() {
        mShowControls = !mShowControls;
        updateControls();
    }

    /** Says that a file can't be shown, in place of a black page. */
    private void showBroken(MediaPage page) {
        if (page.container.getTag() != null) return;
        page.container.setTag(Boolean.TRUE);
        page.container.removeAllViews();
        LinearLayout message = new LinearLayout(this);
        message.setOrientation(LinearLayout.VERTICAL);
        message.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_zo_broken);
        icon.setImageTintList(ColorStateList.valueOf(0x99FFFFFF));
        message.addView(icon, new LinearLayout.LayoutParams(dp(76), dp(76)));
        TextView title = GalleryUi.text(
                this, getString(R.string.zo_broken_title), 19f, Color.WHITE, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(dp(32), dp(12), dp(32), dp(4));
        message.addView(title);
        TextView text = GalleryUi.text(
                this, getString(R.string.zo_broken_text), 15f, 0xB3FFFFFF, false);
        text.setGravity(Gravity.CENTER);
        message.addView(text);
        page.container.addView(message, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        page.container.setOnClickListener(v -> toggleControls());
        if (page.video != null && page.video == mVideoView) {
            mMain.removeCallbacks(mTick);
            mPlayer = null;
            mVideoView = null;
            updateControls();
        }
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

    private void shareCurrent() {
        if (mSheet != null) return;
        String mime = mMimes != null && mIndex < mMimes.size() ? mMimes.get(mIndex) : "";
        mSheet = GalleryShareSheet.show(this, mRoot, mExec, Collections.singletonList(
                new GalleryShareSheet.Item(
                        Uri.parse(mUris.get(mIndex)), mime, isVideo(mIndex))), () -> {
                            mSheet = null;
                            mCloseSheet.setEnabled(false);
                        });
        mCloseSheet.setEnabled(true);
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
            showFavorite(mIsFavs[mIndex]);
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
        mDates = removeAt(mDates, removed);

        if (removed < mIndex) mIndex--;
        mIndex = Math.min(mIndex, mUris.size() - 1);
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

    private int dp(float v) {
        return ZeroOneGalleryStyleEngine.dpInt(this, v);
    }
}
