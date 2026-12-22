/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Log;
import android.util.LruCache;
import android.util.Size;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * High-speed MediaStore query, thumbnail LRU cache, Album Bento aggregator,
 * Duplicate/Burst scanner, Old Screenshot sweeper, and Android 11+ native Trash/Favorite bridge.
 */
public final class ZeroOneMediaStore {

    private static final String TAG = "ZeroOneMediaStore";
    private static final long LONG_VIDEO_MS = 60_000L;

    private static final LruCache<String, Bitmap> sThumbCache = new LruCache<String, Bitmap>(
            (int) Math.min(32 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 6)) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount() / 1024;
        }
    };

    private ZeroOneMediaStore() {}

    public static final class MediaItem {
        public long id;
        public Uri uri;
        public String displayName;
        public String mimeType;
        public String bucketName;
        public String relativePath;
        public long dateTakenMs;
        public long sizeBytes;
        public int width;
        public int height;
        public long durationMs;
        public boolean isVideo;
        public boolean isFavorite;
        public boolean isRawOrHdr;
        public boolean isScreenshot;
    }

    public static final class AlbumSummary {
        public String name;
        public String filterKey;
        public int count;
        public long totalBytes;
        public MediaItem cover;
        public boolean pinned;
    }

    public static final class CleanupReport {
        public final List<Uri> duplicateUris = new ArrayList<>();
        public long duplicateBytes;
        public final List<Uri> oldScreenshotUris = new ArrayList<>();
        public long oldScreenshotBytes;
        public final List<Uri> trashedUris = new ArrayList<>();
        /** When each of trashedUris is deleted for good, in milliseconds. */
        public final List<Long> trashedExpires = new ArrayList<>();
        public final List<Uri> longVideoUris = new ArrayList<>();
        public long longVideoBytes;
        public long totalBytes;
    }

    public static List<MediaItem> queryAllMedia(Context context) {
        return queryMedia(context, 0);
    }

    static List<MediaItem> queryRecentMedia(Context context, int limit) {
        return queryMedia(context, limit);
    }

    private static List<MediaItem> queryMedia(Context context, int limit) {
        List<MediaItem> items = new ArrayList<>();
        ContentResolver cr = context.getContentResolver();
        Uri collection = MediaStore.Files.getContentUri("external");

        List<String> cols = new ArrayList<>();
        cols.add(MediaStore.Files.FileColumns._ID);
        cols.add(MediaStore.Files.FileColumns.MEDIA_TYPE);
        cols.add(MediaStore.Files.FileColumns.DISPLAY_NAME);
        cols.add(MediaStore.Files.FileColumns.MIME_TYPE);
        cols.add(MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME);
        cols.add(MediaStore.Files.FileColumns.DATE_TAKEN);
        cols.add(MediaStore.Files.FileColumns.DATE_ADDED);
        cols.add(MediaStore.Files.FileColumns.SIZE);
        cols.add(MediaStore.Files.FileColumns.WIDTH);
        cols.add(MediaStore.Files.FileColumns.HEIGHT);
        cols.add(MediaStore.Video.VideoColumns.DURATION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cols.add(MediaStore.Files.FileColumns.RELATIVE_PATH);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            cols.add(MediaStore.Files.FileColumns.IS_FAVORITE);
        }

        String selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN ("
                + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE + ","
                + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")";
        String sortOrder = "COALESCE(NULLIF(" + MediaStore.Files.FileColumns.DATE_TAKEN
                + ", 0), " + MediaStore.Files.FileColumns.DATE_ADDED + " * 1000) DESC, "
                + MediaStore.Files.FileColumns._ID + " DESC";
        Bundle query = new Bundle();
        query.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection);
        query.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder);
        if (limit > 0) query.putString(ContentResolver.QUERY_ARG_SQL_LIMIT, String.valueOf(limit));

        String[] projection = cols.toArray(new String[0]);
        try (Cursor c = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? cr.query(collection, projection, query, null)
                : cr.query(collection, projection, selection, null, sortOrder)) {
            if (c == null) return items;
            int idxId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID);
            int idxType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE);
            int idxName = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME);
            int idxMime = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE);
            int idxBucket = c.getColumnIndexOrThrow(
                    MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME);
            int idxTaken = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_TAKEN);
            int idxAdded = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_ADDED);
            int idxSize = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE);
            int idxW = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.WIDTH);
            int idxH = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.HEIGHT);
            int idxDur = c.getColumnIndex(MediaStore.Video.VideoColumns.DURATION);
            int idxRel = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? c.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH) : -1;
            int idxFav = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? c.getColumnIndex(MediaStore.Files.FileColumns.IS_FAVORITE) : -1;

            while ((limit <= 0 || items.size() < limit) && c.moveToNext()) {
                MediaItem m = new MediaItem();
                m.id = c.getLong(idxId);
                int mediaType = c.getInt(idxType);
                m.isVideo = mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
                m.uri = ContentUris.withAppendedId(
                        m.isVideo ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        m.id);
                m.displayName = safe(c.getString(idxName));
                m.mimeType = safe(c.getString(idxMime));
                m.bucketName = safe(c.getString(idxBucket));
                if (m.bucketName.isEmpty()) m.bucketName = "Other";
                m.relativePath = idxRel >= 0 ? safe(c.getString(idxRel)) : "";
                long taken = c.getLong(idxTaken);
                long added = c.getLong(idxAdded) * 1000L;
                m.dateTakenMs = taken > 0 ? taken : added;
                m.sizeBytes = c.getLong(idxSize);
                m.width = c.getInt(idxW);
                m.height = c.getInt(idxH);
                m.durationMs = (idxDur >= 0 && m.isVideo) ? c.getLong(idxDur) : 0L;
                m.isFavorite = idxFav >= 0 && c.getInt(idxFav) == 1;

                String lowerName = m.displayName.toLowerCase(Locale.US);
                String lowerBucket = m.bucketName.toLowerCase(Locale.US);
                String lowerMime = m.mimeType.toLowerCase(Locale.US);
                m.isRawOrHdr = lowerName.endsWith(".dng") || lowerMime.contains("x-adobe-dng")
                        || lowerName.contains("hdr") || lowerName.contains("raw");
                m.isScreenshot = lowerBucket.contains("screenshot")
                        || lowerName.startsWith("screenshot");
                items.add(m);
            }
        } catch (Exception e) {
            Log.w(TAG, "queryAllMedia failed", e);
        }
        return items;
    }

    public static List<AlbumSummary> buildAlbums(Context context, List<MediaItem> all) {
        Map<String, AlbumSummary> byBucket = new LinkedHashMap<>();
        Set<String> pinned = ZeroOneGalleryPrefs.getPinnedAlbums(context);

        AlbumSummary favs = new AlbumSummary();
        favs.name = "Favorites";
        favs.filterKey = "fav";
        favs.pinned = pinned.contains("Favorites");

        AlbumSummary videos = new AlbumSummary();
        videos.name = "Videos";
        videos.filterKey = "video";
        videos.pinned = pinned.contains("Videos");

        for (MediaItem m : all) {
            if (m.isFavorite) {
                favs.count++;
                favs.totalBytes += m.sizeBytes;
                if (favs.cover == null) favs.cover = m;
            }
            if (m.isVideo) {
                videos.count++;
                videos.totalBytes += m.sizeBytes;
                if (videos.cover == null) videos.cover = m;
            }
            AlbumSummary a = byBucket.get(m.bucketName);
            if (a == null) {
                a = new AlbumSummary();
                a.name = m.bucketName;
                a.filterKey = "album:" + m.bucketName;
                a.pinned = pinned.contains(m.bucketName);
                byBucket.put(m.bucketName, a);
            }
            a.count++;
            a.totalBytes += m.sizeBytes;
            if (a.cover == null) a.cover = m;
        }

        List<AlbumSummary> out = new ArrayList<>();
        if (favs.count > 0) out.add(favs);
        if (videos.count > 0) out.add(videos);
        out.addAll(byBucket.values());

        Collections.sort(out, (a, b) -> {
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            return Integer.compare(b.count, a.count);
        });
        return out;
    }

    public static CleanupReport scanUtilities(Context context, List<MediaItem> all) {
        CleanupReport r = new CleanupReport();
        long thirtyDaysAgo = System.currentTimeMillis() - 30L * 24L * 3600L * 1000L;

        // Exact size + dimension duplicate heuristic (keeps newest, flags older copies)
        Map<String, MediaItem> seen = new HashMap<>();
        for (MediaItem m : all) {
            r.totalBytes += m.sizeBytes;
            if (m.isVideo && m.durationMs >= LONG_VIDEO_MS) {
                r.longVideoUris.add(m.uri);
                r.longVideoBytes += m.sizeBytes;
            }
            if (m.isScreenshot && m.dateTakenMs > 0 && m.dateTakenMs < thirtyDaysAgo) {
                r.oldScreenshotUris.add(m.uri);
                r.oldScreenshotBytes += m.sizeBytes;
            }
            if (m.sizeBytes > 25_000 && m.width > 0 && m.height > 0) {
                String sig = m.sizeBytes + "|" + m.width + "x" + m.height + "|" + m.isVideo;
                if (seen.containsKey(sig)) {
                    r.duplicateUris.add(m.uri);
                    r.duplicateBytes += m.sizeBytes;
                } else {
                    seen.put(sig, m);
                }
            }
        }

        // Query Android 11+ MediaStore Trash count
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bundle queryArgs = new Bundle();
            queryArgs.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY);
            queryArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                    MediaStore.Files.FileColumns.MEDIA_TYPE + " IN ("
                            + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE + ","
                            + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")");
            try (Cursor c = context.getContentResolver().query(
                    MediaStore.Files.getContentUri("external"),
                    new String[]{MediaStore.Files.FileColumns._ID,
                            MediaStore.Files.FileColumns.MEDIA_TYPE,
                            MediaStore.MediaColumns.DATE_EXPIRES},
                    queryArgs, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        boolean isVid = c.getInt(1)
                                == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
                        r.trashedUris.add(ContentUris.withAppendedId(
                                isVid ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                                        : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id));
                        r.trashedExpires.add(c.getLong(2) * 1000L);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Trash scan failed", e);
            }
        }
        return r;
    }

    static Bitmap getCachedThumbnail(Uri uri, int targetPx) {
        if (uri == null) return null;
        Bitmap cached = sThumbCache.get(uri + "@" + targetPx);
        return cached != null && !cached.isRecycled() ? cached : null;
    }

    public static Bitmap loadThumbnailSync(Context context, Uri uri, int targetPx) {
        if (uri == null) return null;
        Bitmap cached = getCachedThumbnail(uri, targetPx);
        if (cached != null) return cached;

        Bitmap bmp = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                bmp = context.getContentResolver().loadThumbnail(
                        uri, new Size(targetPx, targetPx), null);
            }
        } catch (Exception ignored) {
            // Fall through to stream decode
        }
        if (bmp == null) {
            bmp = decodeSampledBitmap(context, uri, targetPx);
        }
        if (bmp != null) {
            sThumbCache.put(uri + "@" + targetPx, bmp);
        }
        return bmp;
    }

    public static Bitmap decodeSampledBitmap(Context context, Uri uri, int maxSide) {
        ContentResolver cr = context.getContentResolver();
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (InputStream is = cr.openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, opts);
            }
            int sample = 1;
            int w = opts.outWidth;
            int h = opts.outHeight;
            while (w / sample > maxSide * 2 || h / sample > maxSide * 2) {
                sample *= 2;
            }
            BitmapFactory.Options dec = new BitmapFactory.Options();
            dec.inSampleSize = sample;
            try (InputStream is = cr.openInputStream(uri)) {
                if (is == null) return null;
                return BitmapFactory.decodeStream(is, null, dec);
            }
        } catch (Exception e) {
            return null;
        }
    }

    public static PendingIntent createTrashIntent(
            Context context, List<Uri> uris, boolean trash) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris == null || uris.isEmpty()) {
            return null;
        }
        return MediaStore.createTrashRequest(context.getContentResolver(), uris, trash);
    }

    public static PendingIntent createFavoriteIntent(
            Context context, Uri uri, boolean favorite) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uri == null) return null;
        return MediaStore.createFavoriteRequest(
                context.getContentResolver(), Collections.singletonList(uri), favorite);
    }

    public static String formatDuration(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long min = totalSec / 60L;
        long sec = totalSec % 60L;
        return String.format(Locale.US, "%d:%02d", min, sec);
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private static String safe(String s) {
        return TextUtils.isEmpty(s) ? "" : s;
    }
}
