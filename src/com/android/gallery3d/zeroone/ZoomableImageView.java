/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.OverScroller;

/** A viewport-sized image whose drawable can be zoomed and panned inside a ViewPager. */
final class ZoomableImageView extends ImageView {
    private static final float MAX_ZOOM = 4f;
    private static final float DOUBLE_TAP_ZOOM = 2.2f;
    private static final float EDGE_TOLERANCE = 1f;

    private final Matrix mMatrix = new Matrix();
    private final GestureDetector mGestureDetector;
    private final OverScroller mPanScroller;
    private final float mMinPinchSpan;
    private ValueAnimator mZoomAnimator;
    private float mFitScale;
    private float mZoom = 1f;
    private float mLeft;
    private float mTop;
    private float mFocusX;
    private float mFocusY;
    private float mPinchSpan;
    private boolean mHadMultiplePointers;

    ZoomableImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        mPanScroller = new OverScroller(context);
        mMinPinchSpan = Math.max(1, ViewConfiguration.get(context).getScaledTouchSlop());
        mGestureDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent event) {
                        return true;
                    }

                    @Override
                    public boolean onScroll(MotionEvent down, MotionEvent current,
                            float distanceX, float distanceY) {
                        if (mZoom > 1f && current.getPointerCount() == 1) {
                            mLeft -= distanceX;
                            mTop -= distanceY;
                            updateMatrix();
                        }
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(MotionEvent event) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                        animateZoom(event.getX(), event.getY());
                        return true;
                    }

                    @Override
                    public boolean onFling(MotionEvent down, MotionEvent up,
                            float velocityX, float velocityY) {
                        Drawable drawable = getDrawable();
                        if (mZoom <= 1f || mHadMultiplePointers || drawable == null) return false;
                        float scale = mFitScale * mZoom;
                        int minX = Math.min(0, Math.round(
                                getWidth() - drawable.getIntrinsicWidth() * scale));
                        int minY = Math.min(0, Math.round(
                                getHeight() - drawable.getIntrinsicHeight() * scale));
                        mPanScroller.fling(minX == 0 ? 0 : Math.round(mLeft),
                                minY == 0 ? 0 : Math.round(mTop),
                                minX == 0 ? 0 : Math.round(velocityX),
                                minY == 0 ? 0 : Math.round(velocityY),
                                minX, 0, minY, 0);
                        postInvalidateOnAnimation();
                        return true;
                    }
                });
        mGestureDetector.setIsLongpressEnabled(false);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        resetZoom();
    }

    void setPhotoBitmap(Bitmap bitmap) {
        Drawable previous = getDrawable();
        if (previous == null || mFitScale == 0f || mZoom == 1f) {
            setImageBitmap(bitmap);
            resetZoom();
            return;
        }
        float centerX = getWidth() / 2f;
        float centerY = getHeight() / 2f;
        float focusX = (centerX - mLeft) / (previous.getIntrinsicWidth() * mFitScale * mZoom);
        float focusY = (centerY - mTop) / (previous.getIntrinsicHeight() * mFitScale * mZoom);
        mPanScroller.forceFinished(true);
        setImageBitmap(bitmap);
        updateFitScale();
        Drawable photo = getDrawable();
        mLeft = centerX - focusX * photo.getIntrinsicWidth() * mFitScale * mZoom;
        mTop = centerY - focusY * photo.getIntrinsicHeight() * mFitScale * mZoom;
        updateMatrix();
    }

    void resetZoom() {
        cancelZoomAnimation();
        mPanScroller.forceFinished(true);
        mZoom = 1f;
        mLeft = 0f;
        mTop = 0f;
        updateFitScale();
        updateMatrix();
    }

    private void updateFitScale() {
        Drawable drawable = getDrawable();
        mFitScale = drawable == null || getWidth() == 0 || getHeight() == 0
                ? 0f : Math.min((float) getWidth() / drawable.getIntrinsicWidth(),
                        (float) getHeight() / drawable.getIntrinsicHeight());
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelZoomAnimation();
            mPanScroller.forceFinished(true);
            mHadMultiplePointers = false;
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelZoomAnimation();
            mHadMultiplePointers = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            trackPinch(event, -1, false);
        } else if (action == MotionEvent.ACTION_POINTER_UP && event.getPointerCount() > 2) {
            trackPinch(event, event.getActionIndex(), false);
        } else if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() > 1) {
            trackPinch(event, -1, true);
        }
        mGestureDetector.onTouchEvent(event);
        return true;
    }

    private void trackPinch(MotionEvent event, int liftedPointer, boolean apply) {
        int first = liftedPointer == 0 ? 1 : 0;
        int second = liftedPointer == 0 || liftedPointer == 1 ? 2 : 1;
        float x1 = event.getX(first);
        float y1 = event.getY(first);
        float x2 = event.getX(second);
        float y2 = event.getY(second);
        float focusX = (x1 + x2) / 2f;
        float focusY = (y1 + y2) / 2f;
        float span = Math.max(mMinPinchSpan, (float) Math.hypot(x2 - x1, y2 - y1));
        if (apply) {
            zoomTo(mZoom * (span / mPinchSpan), mFocusX, mFocusY, focusX, focusY);
        }
        mPinchSpan = span;
        mFocusX = focusX;
        mFocusY = focusY;
    }

    @Override
    public void computeScroll() {
        if (mPanScroller.computeScrollOffset()) {
            mLeft = mPanScroller.getCurrX();
            mTop = mPanScroller.getCurrY();
            updateMatrix();
            postInvalidateOnAnimation();
        }
    }

    @Override
    public boolean canScrollHorizontally(int direction) {
        Drawable drawable = getDrawable();
        if (drawable == null || mZoom <= 1f) return false;
        float spareWidth = drawable.getIntrinsicWidth() * mFitScale * mZoom - getWidth();
        if (spareWidth <= EDGE_TOLERANCE) return false;
        return direction < 0 ? mLeft < -EDGE_TOLERANCE
                : mLeft + spareWidth > EDGE_TOLERANCE;
    }

    private void animateZoom(float x, float y) {
        if (mFitScale == 0f) return;
        mZoomAnimator = ValueAnimator.ofFloat(mZoom, mZoom > 1f ? 1f : DOUBLE_TAP_ZOOM);
        mZoomAnimator.setDuration(220);
        mZoomAnimator.setInterpolator(new DecelerateInterpolator());
        mZoomAnimator.addUpdateListener(animator ->
                zoomTo((float) animator.getAnimatedValue(), x, y, x, y));
        mZoomAnimator.start();
    }

    private void cancelZoomAnimation() {
        if (mZoomAnimator != null) {
            mZoomAnimator.cancel();
            mZoomAnimator = null;
        }
    }

    private void zoomTo(float zoom, float fromX, float fromY, float toX, float toY) {
        float newZoom = Math.max(1f, Math.min(MAX_ZOOM, zoom));
        float ratio = newZoom / mZoom;
        mLeft = toX + (mLeft - fromX) * ratio;
        mTop = toY + (mTop - fromY) * ratio;
        mZoom = newZoom;
        updateMatrix();
    }

    private void updateMatrix() {
        Drawable drawable = getDrawable();
        if (drawable == null || mFitScale == 0f) return;
        float scale = mFitScale * mZoom;
        mLeft = constrainOffset(mLeft, getWidth() - drawable.getIntrinsicWidth() * scale);
        mTop = constrainOffset(mTop, getHeight() - drawable.getIntrinsicHeight() * scale);
        mMatrix.setScale(scale, scale);
        mMatrix.postTranslate(mLeft, mTop);
        setImageMatrix(mMatrix);
    }

    private static float constrainOffset(float offset, float space) {
        return space >= 0f ? space / 2f : Math.max(space, Math.min(0f, offset));
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelZoomAnimation();
        mPanScroller.forceFinished(true);
        super.onDetachedFromWindow();
    }
}
