/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.gallery3d.zeroone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;

/** A narrow vertical seek bar for jumping between months in the photo timeline. */
final class GalleryDateScroll extends View {
    interface Listener {
        void onMonthSelected(int month);
        void onScrubbingChanged(boolean scrubbing);
    }

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Listener mListener;
    private final float mDensity;
    private int mMonthCount;
    private int mMonth;
    private boolean mScrubbing;

    GalleryDateScroll(Context context, Listener listener) {
        super(context);
        mListener = listener;
        mDensity = getResources().getDisplayMetrics().density;
        setFocusable(true);
        setContentDescription(context.getString(com.android.gallery3d.R.string.zo_jump_to_date));
    }

    void update(int month, int monthCount) {
        mMonthCount = monthCount;
        if (!mScrubbing) mMonth = Math.max(0, Math.min(monthCount - 1, month));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mMonthCount < 2) return;
        float x = getWidth() / 2f;
        float margin = 22f * mDensity;
        float y = margin + (getHeight() - 2 * margin) * mMonth / (mMonthCount - 1);
        mPaint.setColor(ZeroOneGalleryStyleEngine.textSecondary(getContext()));
        canvas.drawRoundRect(x - mDensity, margin, x + mDensity, getHeight() - margin,
                mDensity, mDensity, mPaint);
        mPaint.setColor(ZeroOneGalleryStyleEngine.primary(getContext()));
        float width = (mScrubbing ? 5f : 3f) * mDensity;
        canvas.drawRoundRect(x - width, y - margin, x + width, y + margin, width, width, mPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mMonthCount < 2) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mScrubbing = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            mListener.onScrubbingChanged(true);
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            float margin = 22f * mDensity;
            float fraction = (event.getY() - margin) / Math.max(1f, getHeight() - 2 * margin);
            select(Math.round(fraction * (mMonthCount - 1)));
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mScrubbing = false;
            mListener.onScrubbingChanged(false);
            invalidate();
        }
        return true;
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(SeekBar.class.getName());
        if (mMonthCount < 2) return;
        info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, mMonthCount - 1, mMonth));
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (mMonthCount > 1 && action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
            select(mMonth + 1);
            return true;
        }
        if (mMonthCount > 1 && action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            select(mMonth - 1);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    private void select(int month) {
        mMonth = Math.max(0, Math.min(mMonthCount - 1, month));
        mListener.onMonthSelected(mMonth);
        invalidate();
    }
}
