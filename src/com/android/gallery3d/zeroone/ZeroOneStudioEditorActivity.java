/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.android.gallery3d.R;
import com.android.gallery3d.filtershow.FilterShowActivity;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ZeroOne Studio Editor:
 * - Real-time Leica / Film color presets (Original, Vivid, Authentic, B&W HC, Warm Cine, Teal Soft)
 * - Live Exposure, Contrast, and Saturation sliders
 * - 90-degree Rotate, 1-tap Auto Enhance, Pro handoff to Gallery2 FilterShow JNI editor
 * - Non-destructive full-res Save Copy into Pictures/ZeroOne Studio
 */
public class ZeroOneStudioEditorActivity extends AppCompatActivity {

    private final ExecutorService mExec = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private Uri mSourceUri;
    private Bitmap mPreviewBitmap;
    private ImageView mPreviewView;

    private String mPreset = "orig";
    private int mRotationDeg = 0;
    private float mExposure = 1.0f;   // 0.70 .. 1.40
    private float mContrast = 1.0f;   // 0.70 .. 1.50
    private float mSaturation = 1.0f; // 0.00 .. 1.80

    private SeekBar mExpBar;
    private SeekBar mConBar;
    private SeekBar mSatBar;
    private final List<TextView> mPresetViews = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.Theme_ZeroOneGallery);
        super.onCreate(savedInstanceState);
        ZeroOneGalleryStyleEngine.applyActivityChrome(this, true);

        mSourceUri = getIntent() != null ? getIntent().getData() : null;
        if (mSourceUri == null) {
            finish();
            return;
        }
        buildUi();
        loadPreview();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mExec.shutdownNow();
        if (mPreviewBitmap != null && !mPreviewBitmap.isRecycled()) {
            mPreviewBitmap.recycle();
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF08090D);

        // Top Bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(14), dp(12), dp(14), dp(8));

        ImageView cancel = GalleryUi.iconButton(this, R.drawable.ic_zo_close,
                getString(android.R.string.cancel), 0x33FFFFFF, Color.WHITE);
        cancel.setOnClickListener(v -> finish());
        top.addView(cancel);

        TextView title = new TextView(this);
        title.setText(R.string.zo_compare);
        title.setTextSize(13f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(Color.WHITE);
        title.setGravity(Gravity.CENTER);
        top.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView save = buildTopChip(getString(R.string.zo_studio_save), true);
        save.setOnClickListener(v -> saveCopy());
        top.addView(save);
        root.addView(top);

        // Preview Image
        mPreviewView = new ImageView(this);
        mPreviewView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mPreviewView.setPadding(dp(16), dp(8), dp(16), dp(12));
        mPreviewView.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mPreviewView.clearColorFilter();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                applyPreviewFilter();
            }
            return true;
        });
        root.addView(mPreviewView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom Controls Sheet
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(14), dp(16), dp(22));
        ZeroOneGalleryStyleEngine.applyCardSurface(panel, 28f);

        // Presets Strip
        HorizontalScrollView pScroll = new HorizontalScrollView(this);
        pScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout pRow = new LinearLayout(this);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        pRow.setPadding(0, dp(10), 0, dp(10));

        String[][] presets = {
                {"orig", "Original"},
                {"vivid", "Leica Vivid"},
                {"auth", "Authentic"},
                {"bw", "B&W HC"},
                {"cine", "Warm Cine"},
                {"soft", "Teal Soft"},
        };
        for (String[] p : presets) {
            TextView tv = new TextView(this);
            tv.setTag(p[0]);
            tv.setText(p[1]);
            tv.setTextSize(14f);
            tv.setTypeface(null, android.graphics.Typeface.BOLD);
            tv.setPadding(dp(16), dp(9), dp(16), dp(9));
            tv.setOnClickListener(v -> {
                mPreset = p[0];
                updatePresetStyles();
                applyPreviewFilter();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(7));
            pRow.addView(tv, lp);
            mPresetViews.add(tv);
        }
        pScroll.addView(pRow);
        panel.addView(pScroll);
        updatePresetStyles();

        // One slider at a time, right above the thumb
        LinearLayout sliders = new LinearLayout(this);
        sliders.setOrientation(LinearLayout.VERTICAL);
        mExpBar = addSlider(sliders, getString(R.string.zo_studio_exposure), 70, 30, progress -> {
            mExposure = 0.70f + (progress / 100f);
            applyPreviewFilter();
        });
        mConBar = addSlider(sliders, getString(R.string.zo_studio_contrast), 80, 30, progress -> {
            mContrast = 0.70f + (progress / 100f);
            applyPreviewFilter();
        });
        mSatBar = addSlider(sliders, getString(R.string.zo_studio_saturation), 180, 100, progress -> {
            mSaturation = progress / 100f;
            applyPreviewFilter();
        });

        panel.addView(sliders);
        LinearLayout names = new LinearLayout(this);
        int[] labels = {R.string.zo_studio_exposure, R.string.zo_studio_contrast,
                R.string.zo_studio_saturation};
        for (int k = 0; k < labels.length; k++) {
            int index = k;
            TextView name = GalleryUi.text(this, getString(labels[k]), 14f,
                    ZeroOneGalleryStyleEngine.textPrimary(this), true);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setPadding(dp(6), 0, dp(6), 0);
            name.setOnClickListener(v -> showSlider(sliders, names, index));
            LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, dp(42), 1f);
            at.setMargins(dp(3), dp(6), dp(3), dp(12));
            names.addView(name, at);
        }
        panel.addView(names);
        showSlider(sliders, names, 0);

        LinearLayout tools = new LinearLayout(this);
        tool(tools, R.drawable.ic_zo_auto, R.string.zo_studio_auto, v -> applyAuto());
        tool(tools, R.drawable.ic_zo_rotate, R.string.zo_rotate, v -> {
            mRotationDeg = (mRotationDeg + 90) % 360;
            mPreviewView.animate().rotation(mRotationDeg).setDuration(180).start();
        });
        tool(tools, R.drawable.ic_zo_reset, R.string.zo_studio_reset, v -> resetAll());
        tool(tools, R.drawable.ic_zo_more, R.string.zo_more, v -> openFilterShowPro());
        panel.addView(tools);

        root.addView(panel);
        setContentView(root);
    }

    private void tool(LinearLayout row, int icon, int label, View.OnClickListener listener) {
        row.addView(GalleryUi.tile(this, icon, getString(label),
                ZeroOneGalleryStyleEngine.surfaceMid(this),
                ZeroOneGalleryStyleEngine.textPrimary(this), listener), GalleryUi.share(this));
    }

    private void showSlider(LinearLayout sliders, LinearLayout names, int index) {
        for (int i = 0; i < sliders.getChildCount(); i++) {
            sliders.getChildAt(i).setVisibility(i == index ? View.VISIBLE : View.GONE);
            TextView name = (TextView) names.getChildAt(i);
            ZeroOneGalleryStyleEngine.applyPillSurface(name, i == index);
            name.setTextColor(i == index
                    ? ZeroOneGalleryStyleEngine.onPrimaryContainer(this)
                    : ZeroOneGalleryStyleEngine.textSecondary(this));
        }
    }

    private SeekBar addSlider(
            LinearLayout parent, String label, int max, int initial, IntCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));

        TextView tv = new TextView(this);
        tv.setTextSize(15f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setGravity(Gravity.END);
        tv.setTextColor(ZeroOneGalleryStyleEngine.textPrimary(this));
        SeekBar sb = new SeekBar(this);
        sb.setMinimumHeight(dp(48));
        sb.setContentDescription(label);
        sb.setMax(max);
        sb.setProgress(initial);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean u) {
                cb.onVal(p);
                tv.setText(String.valueOf(p - initial));
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        row.addView(sb, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        tv.setText("0");
        row.addView(tv, new LinearLayout.LayoutParams(
                dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row);
        return sb;
    }

    private void loadPreview() {
        mExec.execute(() -> {
            int rot = ZeroOnePrivacyShare.readOrientationDegrees(this, mSourceUri);
            Bitmap bmp = ZeroOneMediaStore.decodeSampledBitmap(this, mSourceUri, 1280);
            if (bmp != null && rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                Bitmap r = Bitmap.createBitmap(
                        bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (r != bmp) bmp.recycle();
                bmp = r;
            }
            mPreviewBitmap = bmp;
            mMain.post(() -> {
                if (mPreviewBitmap != null) {
                    mPreviewView.setImageBitmap(mPreviewBitmap);
                    applyPreviewFilter();
                }
            });
        });
    }

    private ColorMatrix buildColorMatrix() {
        ColorMatrix cm = new ColorMatrix();
        // Saturation
        ColorMatrix sat = new ColorMatrix();
        float effSat = mSaturation;
        float effCon = mContrast;
        float effExp = mExposure;

        if ("vivid".equals(mPreset)) {
            effSat *= 1.32f;
            effCon *= 1.12f;
        } else if ("auth".equals(mPreset)) {
            effCon *= 1.18f;
            effSat *= 0.92f;
        } else if ("bw".equals(mPreset)) {
            effSat = 0f;
            effCon *= 1.32f;
        } else if ("cine".equals(mPreset)) {
            effSat *= 1.14f;
            effExp *= 0.96f;
        } else if ("soft".equals(mPreset)) {
            effCon *= 0.93f;
            effExp *= 1.05f;
        }

        sat.setSaturation(effSat);
        cm.postConcat(sat);

        float scale = effCon * effExp;
        float translate = (-0.5f * effCon + 0.5f) * 255f;
        float rBoost = "cine".equals(mPreset) ? 1.06f : ("soft".equals(mPreset) ? 0.96f : 1f);
        float bBoost = "cine".equals(mPreset) ? 0.92f : ("soft".equals(mPreset) ? 1.06f : 1f);

        ColorMatrix tone = new ColorMatrix(new float[]{
                scale * rBoost, 0, 0, 0, translate,
                0, scale, 0, 0, translate,
                0, 0, scale * bBoost, 0, translate,
                0, 0, 0, 1, 0
        });
        cm.postConcat(tone);
        return cm;
    }

    private void applyPreviewFilter() {
        mPreviewView.setColorFilter(new ColorMatrixColorFilter(buildColorMatrix()));
    }

    private void applyAuto() {
        mExpBar.setProgress(38);
        mConBar.setProgress(44);
        mSatBar.setProgress(118);
        Toast.makeText(this, R.string.zo_studio_auto_done, Toast.LENGTH_SHORT).show();
    }

    private void resetAll() {
        mPreset = "orig";
        mRotationDeg = 0;
        mPreviewView.setRotation(0f);
        mExpBar.setProgress(30);
        mConBar.setProgress(30);
        mSatBar.setProgress(100);
        updatePresetStyles();
        applyPreviewFilter();
    }

    private void openFilterShowPro() {
        Intent pro = new Intent(this, FilterShowActivity.class);
        pro.setAction(Intent.ACTION_EDIT);
        pro.setDataAndType(mSourceUri, "image/*");
        pro.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(pro);
        } catch (Exception e) {
            Toast.makeText(this, R.string.zo_action_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void saveCopy() {
        final ColorMatrix cm = buildColorMatrix();
        final int extraRot = mRotationDeg;
        Toast.makeText(this, R.string.zo_studio_saving, Toast.LENGTH_SHORT).show();
        mExec.execute(() -> {
            boolean ok = renderAndSaveCopy(cm, extraRot);
            mMain.post(() -> {
                Toast.makeText(this,
                        ok ? R.string.zo_studio_saved : R.string.zo_action_failed,
                        Toast.LENGTH_SHORT).show();
                if (ok) finish();
            });
        });
    }

    private boolean renderAndSaveCopy(ColorMatrix cm, int extraRot) {
        try {
            int exifRot = ZeroOnePrivacyShare.readOrientationDegrees(this, mSourceUri);
            Bitmap src = ZeroOneMediaStore.decodeSampledBitmap(this, mSourceUri, 2400);
            if (src == null) return false;

            int totalRot = (exifRot + extraRot) % 360;
            if (totalRot != 0) {
                Matrix m = new Matrix();
                m.postRotate(totalRot);
                Bitmap rotated = Bitmap.createBitmap(
                        src, 0, 0, src.getWidth(), src.getHeight(), m, true);
                if (rotated != src) src.recycle();
                src = rotated;
            }

            Bitmap out = Bitmap.createBitmap(
                    src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            canvas.drawBitmap(src, 0, 0, p);
            src.recycle();

            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "ZO_EDIT_" + ts + ".jpg");
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/ZeroOne Studio");
            }
            ContentResolver cr = getContentResolver();
            Uri dest = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (dest == null) {
                out.recycle();
                return false;
            }
            try (OutputStream os = cr.openOutputStream(dest)) {
                if (os == null) return false;
                out.compress(Bitmap.CompressFormat.JPEG, 95, os);
            } finally {
                out.recycle();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void updatePresetStyles() {
        for (TextView tv : mPresetViews) {
            boolean active = mPreset.equals(tv.getTag());
            ZeroOneGalleryStyleEngine.applyPillSurface(tv, active);
            tv.setTextColor(active
                    ? ZeroOneGalleryStyleEngine.onPrimaryContainer(this)
                    : ZeroOneGalleryStyleEngine.textSecondary(this));
        }
    }

    private TextView buildTopChip(String text, boolean primary) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setPadding(dp(20), dp(12), dp(20), dp(12));
        if (primary) {
            ZeroOneGalleryStyleEngine.applyAccentTile(
                    tv, ZeroOneGalleryStyleEngine.primary(this), 999f);
            tv.setTextColor(ZeroOneGalleryStyleEngine.onPrimary(this));
        } else {
            ZeroOneGalleryStyleEngine.applyDarkOverlayPill(tv, 999f);
            tv.setTextColor(Color.WHITE);
        }
        return tv;
    }

    private int dp(float v) {
        return ZeroOneGalleryStyleEngine.dpInt(this, v);
    }

    private interface IntCallback {
        void onVal(int value);
    }
}
