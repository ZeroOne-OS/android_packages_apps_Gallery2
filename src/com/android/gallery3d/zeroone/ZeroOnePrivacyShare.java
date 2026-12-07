/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * EXIF Inspector & Privacy Share utility:
 * - Reads real camera, lens, ISO, resolution, and GPS EXIF tags via framework ExifInterface.
 * - When Privacy Share is enabled, strips all GPS & EXIF metadata into a clean JPEG copy
 *   served through Gallery2's FileProvider before sharing.
 */
public final class ZeroOnePrivacyShare {

    private static final String TAG = "ZeroOnePrivacyShare";
    private static final String FILE_PROVIDER_AUTH = "com.android.gallery3d.fileprovider";

    private ZeroOnePrivacyShare() {}

    public static final class ExifSummary {
        public String camera = "Unknown";
        public String optics = "—";
        public String resolution = "—";
        public String location = "No GPS tag";
        public boolean hasGps;
    }

    public static ExifSummary readExif(Context context, Uri uri, int fallbackW, int fallbackH) {
        ExifSummary s = new ExifSummary();
        if (fallbackW > 0 && fallbackH > 0) {
            s.resolution = fallbackW + " × " + fallbackH;
        }
        if (uri == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return s;

        try (InputStream is = context.getContentResolver().openInputStream(uri)) {
            if (is == null) return s;
            ExifInterface exif = new ExifInterface(is);

            String make = exif.getAttribute(ExifInterface.TAG_MAKE);
            String model = exif.getAttribute(ExifInterface.TAG_MODEL);
            if (!TextUtils.isEmpty(model)) {
                if (!TextUtils.isEmpty(make) && !model.toLowerCase(Locale.US)
                        .startsWith(make.toLowerCase(Locale.US))) {
                    s.camera = make.trim() + " " + model.trim();
                } else {
                    s.camera = model.trim();
                }
            }

            StringBuilder opt = new StringBuilder();
            String focal = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH);
            if (!TextUtils.isEmpty(focal)) {
                double mm = parseRational(focal);
                if (mm > 0) opt.append(String.format(Locale.US, "%.1fmm", mm));
            }
            String fnum = exif.getAttribute(ExifInterface.TAG_F_NUMBER);
            if (!TextUtils.isEmpty(fnum)) {
                if (opt.length() > 0) opt.append(" · ");
                opt.append("f/").append(fnum);
            }
            String iso = exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS);
            if (!TextUtils.isEmpty(iso)) {
                if (opt.length() > 0) opt.append(" · ");
                opt.append("ISO ").append(iso);
            }
            if (opt.length() > 0) s.optics = opt.toString();

            int w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0);
            int h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0);
            if (w > 0 && h > 0) s.resolution = w + " × " + h;

            float[] latLon = new float[2];
            if (exif.getLatLong(latLon)) {
                s.hasGps = true;
                s.location = String.format(Locale.US, "%.4f, %.4f", latLon[0], latLon[1]);
            }
        } catch (Exception e) {
            Log.w(TAG, "readExif failed", e);
        }
        return s;
    }

    /**
     * Prepares a share URI: if Privacy Share is enabled and item is an image, re-encodes
     * an orientation-corrected clean JPEG without any EXIF or GPS tags.
     */
    public static Intent buildShareIntent(
            Context context, Uri originalUri, String mimeType, boolean isVideo) {
        Uri shareUri = originalUri;
        String effectiveMime = TextUtils.isEmpty(mimeType)
                ? (isVideo ? "video/*" : "image/*") : mimeType;

        if (!isVideo && ZeroOneGalleryPrefs.isPrivacyStripEnabled(context)) {
            Uri stripped = createStrippedJpegUri(context, originalUri);
            if (stripped != null) {
                shareUri = stripped;
                effectiveMime = "image/jpeg";
            }
        }

        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(effectiveMime);
        send.putExtra(Intent.EXTRA_STREAM, shareUri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return send;
    }

    private static Uri createStrippedJpegUri(Context context, Uri srcUri) {
        try {
            int rotDeg = readOrientationDegrees(context, srcUri);
            Bitmap bmp = ZeroOneMediaStore.decodeSampledBitmap(context, srcUri, 2048);
            if (bmp == null) return null;
            if (rotDeg != 0) {
                Matrix m = new Matrix();
                m.postRotate(rotDeg);
                Bitmap rotated = Bitmap.createBitmap(
                        bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (rotated != bmp) bmp.recycle();
                bmp = rotated;
            }
            File dir = new File(context.getCacheDir(), "zeroone_share");
            if (!dir.exists() && !dir.mkdirs()) return null;
            // Clean up stale temporary copies older than 1 hour
            File[] old = dir.listFiles();
            if (old != null) {
                long cutoff = System.currentTimeMillis() - 3600_000L;
                for (File f : old) {
                    if (f.lastModified() < cutoff) f.delete();
                }
            }
            File out = new File(dir, "share_" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 94, fos);
            } finally {
                bmp.recycle();
            }
            return FileProvider.getUriForFile(context, FILE_PROVIDER_AUTH, out);
        } catch (Exception e) {
            Log.w(TAG, "createStrippedJpegUri failed", e);
            return null;
        }
    }

    public static int readOrientationDegrees(Context context, Uri uri) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return 0;
        try (InputStream is = context.getContentResolver().openInputStream(uri)) {
            if (is == null) return 0;
            ExifInterface exif = new ExifInterface(is);
            int o = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (o == ExifInterface.ORIENTATION_ROTATE_90) return 90;
            if (o == ExifInterface.ORIENTATION_ROTATE_180) return 180;
            if (o == ExifInterface.ORIENTATION_ROTATE_270) return 270;
        } catch (Exception ignored) {}
        return 0;
    }

    private static double parseRational(String val) {
        try {
            int slash = val.indexOf('/');
            if (slash > 0) {
                double n = Double.parseDouble(val.substring(0, slash));
                double d = Double.parseDouble(val.substring(slash + 1));
                return d != 0 ? n / d : 0;
            }
            return Double.parseDouble(val);
        } catch (Exception e) {
            return 0;
        }
    }
}
