/*
 * SPDX-FileCopyrightText: 2026 ZeroOne OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.gallery3d.zeroone;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.OverScroller;

/** A viewport-sized image whose drawable can be zoomed and panned inside a ViewPager. */
final class ZoomableImageView extends ImageView {
    interface GestureActions {
        boolean dragPastPhotoEdge(float distance);
        void finishPageDrag(boolean cancelled);
        void dismissPhoto();
        /** The photo was swiped up. */
        void showDetails();
    }

    private static final float MAX_ZOOM = 4f;
    private static final float DOUBLE_TAP_ZOOM = 2.2f;
    private static final float DETAIL_ZOOM = 2f;
    private static final float EDGE_TOLERANCE = 1f;

    private final Matrix mMatrix = new Matrix();
    private final Paint mDetailPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF mDetailDestination = new RectF();
    private final GestureDetector mGestureDetector;
    private final OverScroller mPanScroller;
    private final float mMinPinchSpan;
    private ValueAnimator mZoomAnimator;
    private ValueAnimator mDismissAnimator;
    private GestureActions mGestureActions;
    private float mFitScale;
    private float mZoom = 1f;
    private float mLeft;
    private float mTop;
    private float mFocusX;
    private float mFocusY;
    private float mPinchSpan;
    private boolean mHadMultiplePointers;
    private boolean mPaging;
    private boolean mDismissDrag;
    private boolean mSwipedUp;
    private boolean mDoubleTap;
    private boolean mQuickScale;
    private float mDismissOffset;
    private float mLastPageX;
    private float mDoubleTapX;
    private float mDoubleTapY;
    private float mDoubleTapStartZoom;
    private final float mTouchSlop;
    private PhotoDetail mDetail;
    private Runnable mViewportChanged;
    private int mPhotoPixelWidth;
    private int mPhotoPixelHeight;

    ZoomableImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        mPanScroller = new OverScroller(context);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mMinPinchSpan = Math.max(1, mTouchSlop);
        mGestureDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent event) {
                        return true;
                    }

                    @Override
                    public boolean onScroll(MotionEvent down, MotionEvent current,
                            float distanceX, float distanceY) {
                        if (down != null && current.getPointerCount() == 1) {
                            dragPhoto(down, current, distanceX, distanceY);
                        }
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(MotionEvent event) {
                        return performClick();
                    }

                    @Override
                    public boolean onDoubleTap(MotionEvent event) {
                        mDoubleTap = true;
                        mQuickScale = false;
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }

                    @Override
                    public boolean onDoubleTapEvent(MotionEvent event) {
                        if (!mDoubleTap) return false;
                        switch (event.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                mDoubleTapX = event.getX();
                                mDoubleTapY = event.getY();
                                mDoubleTapStartZoom = mZoom;
                                break;
                            case MotionEvent.ACTION_MOVE:
                                float dy = event.getY() - mDoubleTapY;
                                if (Math.abs(dy) > mTouchSlop) mQuickScale = true;
                                if (mQuickScale) {
                                    float zoom = (float) (mDoubleTapStartZoom
                                            * Math.pow(2, dy / Math.max(1f, getHeight() * .25f)));
                                    zoomTo(zoom, mDoubleTapX, mDoubleTapY,
                                            mDoubleTapX, mDoubleTapY);
                                }
                                break;
                            case MotionEvent.ACTION_UP:
                                if (!mQuickScale) animateZoom(mDoubleTapX, mDoubleTapY);
                                mDoubleTap = false;
                                break;
                            case MotionEvent.ACTION_CANCEL:
                                mDoubleTap = false;
                                break;
                        }
                        return true;
                    }

                    @Override
                    public boolean onFling(MotionEvent down, MotionEvent up,
                            float velocityX, float velocityY) {
                        Drawable drawable = getDrawable();
                        if (mZoom <= 1f || mHadMultiplePointers || mPaging || drawable == null) {
                            return false;
                        }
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

    void setGestureActions(GestureActions actions) {
        mGestureActions = actions;
    }

    void setViewportChangedListener(Runnable listener) {
        mViewportChanged = listener;
    }

    PhotoDetail.Request getDetailRequest() {
        Drawable photo = getDrawable();
        if (mZoom < DETAIL_ZOOM || mFitScale == 0f || photo == null) return null;
        float scale = mFitScale * mZoom;
        float width = photo.getIntrinsicWidth() * scale;
        float height = photo.getIntrinsicHeight() * scale;
        RectF area = new RectF(Math.max(0f, -mLeft / width),
                Math.max(0f, -mTop / height),
                Math.min(1f, (getWidth() - mLeft) / width),
                Math.min(1f, (getHeight() - mTop) / height));
        if (area.isEmpty() || (mDetail != null && mDetail.area.contains(area)
                && mDetail.zoom >= mZoom * .8f)) return null;
        float marginX = area.width() * .12f;
        float marginY = area.height() * .12f;
        area.set(Math.max(0f, area.left - marginX), Math.max(0f, area.top - marginY),
                Math.min(1f, area.right + marginX), Math.min(1f, area.bottom + marginY));
        return new PhotoDetail.Request(area, mZoom,
                Math.max(1, Math.round(area.width() * width)),
                Math.max(1, Math.round(area.height() * height)),
                mPhotoPixelWidth, mPhotoPixelHeight);
    }

    void setDetail(PhotoDetail detail) {
        mDetail = detail;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        Drawable drawable = getDrawable();
        if (mDetail == null || drawable == null) return;
        float width = drawable.getIntrinsicWidth() * mFitScale * mZoom;
        float height = drawable.getIntrinsicHeight() * mFitScale * mZoom;
        RectF area = mDetail.area;
        mDetailDestination.set(mLeft + area.left * width, mTop + area.top * height,
                mLeft + area.right * width, mTop + area.bottom * height);
        canvas.drawBitmap(mDetail.bitmap, null, mDetailDestination, mDetailPaint);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (getDrawable() == null || mFitScale == 0f || mZoom == 1f) {
            resetZoom();
            return;
        }
        float fitZoom = mFitScale * mZoom;
        float centerX = (oldWidth / 2f - mLeft) / fitZoom;
        float centerY = (oldHeight / 2f - mTop) / fitZoom;
        mPanScroller.forceFinished(true);
        cancelZoomAnimation();
        updateFitScale();
        mLeft = width / 2f - centerX * mFitScale * mZoom;
        mTop = height / 2f - centerY * mFitScale * mZoom;
        updateMatrix();
    }

    void setPhotoBitmap(Bitmap bitmap) {
        mPhotoPixelWidth = bitmap.getWidth();
        mPhotoPixelHeight = bitmap.getHeight();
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
        if (mDismissAnimator != null) mDismissAnimator.cancel();
        mPanScroller.forceFinished(true);
        mDismissOffset = 0f;
        mDetail = null;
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
            if (mDismissAnimator != null) mDismissAnimator.cancel();
            mDismissOffset = 0f;
            mPanScroller.forceFinished(true);
            mHadMultiplePointers = false;
            mDismissDrag = false;
            mSwipedUp = false;
            mDoubleTap = false;
            updateMatrix();
        } else if (mPaging) {
            if (action == MotionEvent.ACTION_MOVE) {
                mGestureActions.dragPastPhotoEdge(event.getRawX() - mLastPageX);
                mLastPageX = event.getRawX();
                return true;
            }
            if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL
                    && action != MotionEvent.ACTION_POINTER_DOWN) return true;
            mPaging = false;
            mGestureActions.finishPageDrag(action != MotionEvent.ACTION_UP);
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            mGestureDetector.onTouchEvent(cancel);
            cancel.recycle();
            if (action != MotionEvent.ACTION_POINTER_DOWN) return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelZoomAnimation();
            mDoubleTap = false;
            mDismissDrag = false;
            mDismissOffset = 0f;
            mHadMultiplePointers = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            trackPinch(event, -1, false);
        } else if (action == MotionEvent.ACTION_POINTER_UP && event.getPointerCount() > 2) {
            trackPinch(event, event.getActionIndex(), false);
        } else if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() > 1) {
            trackPinch(event, -1, true);
        } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                && mDismissDrag) {
            mDismissDrag = false;
            if (action == MotionEvent.ACTION_UP && mDismissOffset > getHeight() * .18f) {
                mGestureActions.dismissPhoto();
            } else {
                mDismissAnimator = ValueAnimator.ofFloat(mDismissOffset, 0f);
                mDismissAnimator.setDuration(160);
                mDismissAnimator.addUpdateListener(animator -> {
                    mDismissOffset = (float) animator.getAnimatedValue();
                    updateMatrix();
                });
                mDismissAnimator.start();
            }
        }
        mGestureDetector.onTouchEvent(event);
        return true;
    }

    private void dragPhoto(MotionEvent down, MotionEvent current, float dx, float dy) {
        float dragY = current.getRawY() - down.getRawY();
        boolean horizontal = Math.abs(current.getRawX() - down.getRawX()) > Math.abs(dragY);
        if (mZoom > 1f) {
            float previousLeft = mLeft;
            mLeft -= dx;
            mTop -= dy;
            updateMatrix();
            float remainingX = -dx - (mLeft - previousLeft);
            if (mGestureActions != null && !mHadMultiplePointers && horizontal
                    && Math.abs(remainingX) > EDGE_TOLERANCE
                    && mGestureActions.dragPastPhotoEdge(remainingX)) {
                mPaging = true;
                mLastPageX = current.getRawX();
                getParent().requestDisallowInterceptTouchEvent(true);
            }
        } else if (mGestureActions != null && !mHadMultiplePointers
                && (mDismissDrag || (!horizontal && dragY > mTouchSlop))) {
            mDismissDrag = true;
            mDismissOffset = Math.max(0, dragY);
            updateMatrix();
        } else if (mGestureActions != null && !mHadMultiplePointers && !mSwipedUp
                && !horizontal && dragY < -mTouchSlop * 4f) {
            mSwipedUp = true;
            mGestureActions.showDetails();
        }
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
        if (apply && mPinchSpan > 0f) {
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
        mMatrix.postTranslate(mLeft, mTop + mDismissOffset);
        setImageMatrix(mMatrix);
        if (mZoom < DETAIL_ZOOM) mDetail = null;
        if (mViewportChanged != null) mViewportChanged.run();
    }

    private static float constrainOffset(float offset, float space) {
        return space >= 0f ? space / 2f : Math.max(space, Math.min(0f, offset));
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelZoomAnimation();
        if (mDismissAnimator != null) mDismissAnimator.cancel();
        mPanScroller.forceFinished(true);
        super.onDetachedFromWindow();
    }
}
