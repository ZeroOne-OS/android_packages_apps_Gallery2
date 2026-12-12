/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.gallery3d.zeroone;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;

import java.io.InputStream;

/** Decodes the visible part of the original photo at a higher resolution than its preview. */
final class PhotoDetail {
    static final class Request {
        final RectF area;
        final float zoom;
        final int width;
        final int height;
        final int previewWidth;
        final int previewHeight;

        Request(RectF area, float zoom, int width, int height, int previewWidth, int previewHeight) {
            this.area = area;
            this.zoom = zoom;
            this.width = width;
            this.height = height;
            this.previewWidth = previewWidth;
            this.previewHeight = previewHeight;
        }
    }

    final Bitmap bitmap;
    final RectF area;
    final float zoom;

    private PhotoDetail(Bitmap bitmap, RectF area, float zoom) {
        this.bitmap = bitmap;
        this.area = area;
        this.zoom = zoom;
    }

    static PhotoDetail decode(Context context, Uri uri, int rotation, Request request) {
        try (InputStream source = context.getContentResolver().openInputStream(uri)) {
            if (source == null) return null;
            BitmapRegionDecoder decoder = BitmapRegionDecoder.newInstance(source, false);
            if (decoder == null) return null;
            try {
                return decodeRegion(decoder, rotation, request);
            } finally {
                decoder.recycle();
            }
        } catch (Exception ignored) {
            // The fitted preview remains usable for formats without region decoding.
            return null;
        }
    }

    private static PhotoDetail decodeRegion(
            BitmapRegionDecoder decoder, int rotation, Request request) {
        int rawWidth = decoder.getWidth();
        int rawHeight = decoder.getHeight();
        boolean swapsAxes = rotation == 90 || rotation == 270;
        int orientedWidth = swapsAxes ? rawHeight : rawWidth;
        int orientedHeight = swapsAxes ? rawWidth : rawHeight;
        if (orientedWidth <= request.previewWidth && orientedHeight <= request.previewHeight) {
            return null;
        }
        RectF rawArea = rotateBounds(request.area, (360 - rotation) % 360);
        Rect pixels = new Rect((int) Math.floor(rawArea.left * rawWidth),
                (int) Math.floor(rawArea.top * rawHeight),
                Math.min(rawWidth, (int) Math.ceil(rawArea.right * rawWidth)),
                Math.min(rawHeight, (int) Math.ceil(rawArea.bottom * rawHeight)));
        if (pixels.isEmpty()) return null;

        int width = swapsAxes ? pixels.height() : pixels.width();
        int height = swapsAxes ? pixels.width() : pixels.height();
        int sample = 1;
        while (width / (sample * 2) >= request.width
                && height / (sample * 2) >= request.height) {
            sample *= 2;
        }
        while (Math.max(width, height) / sample > 2304) sample *= 2;
        if (orientedWidth / sample <= request.previewWidth
                && orientedHeight / sample <= request.previewHeight) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        Bitmap bitmap = decoder.decodeRegion(pixels, options);
        if (bitmap == null) return null;
        if (rotation != 0) {
            Matrix matrix = new Matrix();
            matrix.setRotate(rotation);
            Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(),
                    bitmap.getHeight(), matrix, true);
            if (rotated != bitmap) bitmap.recycle();
            bitmap = rotated;
        }
        RectF roundedArea = new RectF((float) pixels.left / rawWidth,
                (float) pixels.top / rawHeight, (float) pixels.right / rawWidth,
                (float) pixels.bottom / rawHeight);
        return new PhotoDetail(bitmap, rotateBounds(roundedArea, rotation), request.zoom);
    }

    static RectF rotateBounds(RectF area, int clockwiseDegrees) {
        switch (clockwiseDegrees) {
            case 90:
                return new RectF(1f - area.bottom, area.left, 1f - area.top, area.right);
            case 180:
                return new RectF(1f - area.right, 1f - area.bottom,
                        1f - area.left, 1f - area.top);
            case 270:
                return new RectF(area.top, 1f - area.right, area.bottom, 1f - area.left);
            default:
                return new RectF(area);
        }
    }
}
