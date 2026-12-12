/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.gallery3d.zeroone;

import android.text.format.DateFormat;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Maps timeline rows, including date headers, to the media-only viewer and selection indices. */
final class GalleryTimeline {
    private final List<Integer> mMediaAtRow = new ArrayList<>();
    private final List<Integer> mRowOfMedia = new ArrayList<>();
    private final List<String> mHeadings = new ArrayList<>();
    private final List<Integer> mMonthRows = new ArrayList<>();
    private final List<String> mMonths = new ArrayList<>();

    void rebuild(List<ZeroOneMediaStore.MediaItem> media, String unknownDate) {
        mMediaAtRow.clear();
        mRowOfMedia.clear();
        mHeadings.clear();
        mMonthRows.clear();
        mMonths.clear();
        Locale locale = Locale.getDefault();
        SimpleDateFormat dayFormat = format(locale, "EEEEyMMMd");
        SimpleDateFormat monthFormat = format(locale, "yMMMM");
        TimeZone timeZone = dayFormat.getTimeZone();
        Long previousDay = null;
        String previousMonth = null;
        for (int index = 0; index < media.size(); index++) {
            long timestamp = media.get(index).dateTakenMs;
            long dayKey = timestamp > 0
                    ? (long) Math.floor((timestamp + timeZone.getOffset(timestamp)) / 86400000d)
                    : Long.MIN_VALUE;
            if (previousDay == null || dayKey != previousDay) {
                Date date = new Date(timestamp);
                String month = timestamp > 0 ? monthFormat.format(date) : unknownDate;
                if (!month.equals(previousMonth)) {
                    mMonthRows.add(mMediaAtRow.size());
                    mMonths.add(month);
                    previousMonth = month;
                }
                mMediaAtRow.add(-1);
                mHeadings.add(timestamp > 0 ? dayFormat.format(date) : unknownDate);
                previousDay = dayKey;
            }
            mRowOfMedia.add(mMediaAtRow.size());
            mMediaAtRow.add(index);
            mHeadings.add(null);
        }
    }

    static SimpleDateFormat format(Locale locale, String skeleton) {
        return new SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale);
    }

    int rowCount() {
        return mMediaAtRow.size();
    }

    int mediaAtRow(int row) {
        return row >= 0 && row < rowCount() ? mMediaAtRow.get(row) : -1;
    }

    int rowOfMedia(int media) {
        return mRowOfMedia.get(media);
    }

    String heading(int row) {
        return mHeadings.get(row);
    }

    int monthCount() {
        return mMonths.size();
    }

    String month(int index) {
        return mMonths.get(index);
    }

    int monthRow(int index) {
        return mMonthRows.get(index);
    }

    int monthAtRow(int row) {
        int index = java.util.Collections.binarySearch(mMonthRows, row);
        return index >= 0 ? index : Math.max(0, -index - 2);
    }
}
