// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import androidx.core.widget.NestedScrollView;

/**
 * NestedScrollView with displacement overscroll bounce and the COUI scroll-edge haptic.
 *
 * <p>Short pages receive up to {@code collapseRange} of extra scroll range so the large title
 * can fully collapse. This is intentional: a little blank space at the bottom is preferred over
 * a half-collapsed title, and scrolling stops as soon as the title is fully collapsed.</p>
 *
 * <p>{@code contentDirty} only requests a redraw; callers must use {@link #markContentDirty()}
 * so the invalidation is scheduled as well.</p>
 */
public final class CouiNestedScrollView extends NestedScrollView {
    private static final int COUI_SCROLL_EDGE = 307;
    private static final float OVERSCROLL_RATIO = 0.55f;
    private static final float MAX_OVERSCROLL_DP = 96f;
    private static final long SETTLE_DURATION_MS = 260L;
    private static final long FAST_SWIPE_MAX_MS = 450L;
    private static final float FAST_SWIPE_MIN_DP_PER_SECOND = 800f;

    private boolean edgeFeedbackSent;
    private Runnable onContentMoved;
    private boolean contentSamplesRunning;
    private boolean contentDirty = true;
    private boolean animationSampling;
    private long lastSampleFrame = Long.MIN_VALUE;
    private float lastTouchY;
    private long gestureDownTime;
    private float gestureDownY;
    private boolean suppressOverscroll;
    private float fastEdgeSpeed;
    private int fastEdgeDirection;
    private VelocityTracker velocityTracker;
    private float pendingFlingVelocity;
    private float overscroll;
    private int overscrollDirection;
    private ValueAnimator settleAnimator;
    private ValueAnimator impactAnimator;
    private final float maxOverscroll;
    private final float density;
    private int minContentOverflow;

    public CouiNestedScrollView(Context context) {
        super(context);
        setOverScrollMode(View.OVER_SCROLL_NEVER);
        density = getResources().getDisplayMetrics().density;
        maxOverscroll = MAX_OVERSCROLL_DP * density;
    }

    /** Called after this frame's content is drawn so hosts can sample the settled frame. */
    public void setOnContentMovedListener(Runnable listener) {
        onContentMoved = listener;
    }

    /**
     * Keeps short pages scrollable far enough for the large title to collapse.
     * The extra range is blank space below the page, not a layout shift.
     */
    public void setMinimumContentOverflow(int px) {
        minContentOverflow = Math.max(0, px);
        updateChildMinimumHeight();
        contentDirty = true;
    }

    /** Drops a pending edge impulse before an external scroll reset. */
    public void clearFlingImpulse() {
        pendingFlingVelocity = 0f;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (contentDirty || animationSampling) sampleContent();
    }

    /**
     * Runs the sample callback at most once per frame. Re-entrant dispatchDraw calls made
     * while the callback records the page are suppressed, and repeated host calls in the
     * same frame are dropped by the frame guard.
     */
    public void sampleContent() {
        if (contentSamplesRunning || onContentMoved == null) return;
        long frameTime = getDrawingTime();
        if (frameTime == lastSampleFrame) return;
        lastSampleFrame = frameTime;
        contentDirty = false;
        contentSamplesRunning = true;
        try {
            onContentMoved.run();
        } finally {
            contentSamplesRunning = false;
        }
    }

    /** Marks the page as changed so the next draw refreshes the blur samples. */
    public void markContentDirty() {
        contentDirty = true;
        postInvalidateOnAnimation();
    }

    /** Keeps sampling every frame while a host page animation moves the content. */
    public void setAnimationSampling(boolean enabled) {
        animationSampling = enabled;
        if (enabled) contentDirty = true;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                edgeFeedbackSent = false;
                lastTouchY = event.getY();
                gestureDownY = lastTouchY;
                gestureDownTime = event.getEventTime();
                suppressOverscroll = false;
                fastEdgeSpeed = 0f;
                fastEdgeDirection = 0;
                pendingFlingVelocity = 0f;
                overscrollDirection = 0;
                if (velocityTracker != null) velocityTracker.recycle();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(event);
                cancelSettle();
                break;
            case MotionEvent.ACTION_MOVE: {
                if (velocityTracker != null) velocityTracker.addMovement(event);
                float y = event.getY();
                float delta = y - lastTouchY;
                lastTouchY = y;
                updateOverscroll(delta, event.getEventTime());
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (velocityTracker != null) {
                    velocityTracker.addMovement(event);
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
                boolean impacted = suppressOverscroll && fastEdgeSpeed > 0f
                        && impactOverscroll(fastEdgeDirection
                        * impactForVelocity(fastEdgeSpeed * density));
                if (!impacted) settleOverscroll();
                suppressOverscroll = false;
                fastEdgeSpeed = 0f;
                fastEdgeDirection = 0;
                overscrollDirection = 0;
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(event);
    }

    /**
     * Moves the page with the finger once it is already at an edge, so the
     * platform stretch effect is never part of what the bars sample.
     */
    private void updateOverscroll(float delta, long now) {
        if (delta == 0f) return;
        int edge = delta > 0f && !canScrollVertically(-1) ? 1
                : delta < 0f && !canScrollVertically(1) ? -1 : 0;
        if (edge == 0) {
            suppressOverscroll = false;
            fastEdgeSpeed = 0f;
            fastEdgeDirection = 0;
            overscrollDirection = 0;
            // Dragging back toward the content consumes the displacement under the finger.
            // Never settle here: a pause at the edge must not animate the page away.
            if (overscroll != 0f && delta * overscroll < 0f) {
                setOverscroll(consumeOverscroll(overscroll, delta));
            }
            return;
        }
        sendEdgeFeedback();
        if (impactAnimator != null || settleAnimator != null) cancelSettle();
        if (fastEdgeDirection != 0 && fastEdgeDirection != edge) {
            // The finger reversed before release; the pending impulse no longer applies.
            suppressOverscroll = false;
            fastEdgeSpeed = 0f;
            fastEdgeDirection = 0;
            overscrollDirection = 0;
            settleOverscroll();
        }
        if (!suppressOverscroll) {
            float speed = signedEdgeSpeedPxPerSecond(now);
            if (isFastSwipe(now - gestureDownTime, Math.abs(speed), density)
                    && speed * edge > 0f) {
                suppressOverscroll = true;
                fastEdgeSpeed = Math.abs(speed) / density;
                fastEdgeDirection = edge;
                return;
            }
        }
        if (suppressOverscroll) return;
        overscrollDirection = edge;
        float resistance = 1f - Math.min(1f, Math.abs(overscroll) / maxOverscroll);
        float next = overscroll + delta * OVERSCROLL_RATIO * Math.max(0.08f, resistance);
        setOverscroll(Math.max(-maxOverscroll, Math.min(maxOverscroll, next)));
    }

    /**
     * VelocityTracker needs a few samples, so the first move falls back to the gesture
     * average after one frame instead of dropping the displacement entirely.
     */
    private float signedEdgeSpeedPxPerSecond(long now) {
        float velocity = 0f;
        if (velocityTracker != null) {
            velocityTracker.computeCurrentVelocity(1000);
            velocity = velocityTracker.getYVelocity();
        }
        long elapsed = now - gestureDownTime;
        if (elapsed >= 16L) {
            float average = (lastTouchY - gestureDownY) / elapsed * 1000f;
            if (Math.abs(average) > Math.abs(velocity)) velocity = average;
        }
        return velocity;
    }

    private void setOverscroll(float value) {
        overscroll = value;
        contentDirty = true;
        View content = getChildAt(0);
        if (content != null) content.setTranslationY(value);
    }

    @Override
    public void fling(int velocityY) {
        contentDirty = true;
        if (impactAnimator != null || overscroll != 0f) {
            pendingFlingVelocity = 0f;
        } else if (velocityY > 0 && !canScrollVertically(1)) {
            pendingFlingVelocity = 0f;
            impactOverscroll(-impactForVelocity(velocityY));
        } else if (velocityY < 0 && !canScrollVertically(-1)) {
            pendingFlingVelocity = 0f;
            impactOverscroll(impactForVelocity(velocityY));
        } else {
            pendingFlingVelocity = velocityY;
        }
        super.fling(velocityY);
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        contentDirty = true;
        float velocity = pendingFlingVelocity;
        if (velocity > 0f && !canScrollVertically(1)) {
            pendingFlingVelocity = 0f;
            impactOverscroll(-impactForVelocity(velocity));
        } else if (velocity < 0f && !canScrollVertically(-1)) {
            pendingFlingVelocity = 0f;
            impactOverscroll(impactForVelocity(velocity));
        }
    }

    /** The harder the fling, the deeper the rebound at the edge. */
    private float impactForVelocity(float velocityPx) {
        return impactForVelocity(velocityPx, density);
    }

    /** Pure counterpart: converts a fling velocity to a rebound distance in pixels. */
    static float impactForVelocity(float velocityPx, float density) {
        float speedDp = Math.abs(velocityPx) / density;
        float fraction = Math.min(1f, speedDp / 6000f);
        return (14f + 58f * (float) Math.sqrt(fraction)) * density;
    }

    /** True when the gesture is both short and fast enough to deserve an impact rebound. */
    static boolean isFastSwipe(long elapsedMs, float speedPxPerSecond, float density) {
        return elapsedMs <= FAST_SWIPE_MAX_MS
                && speedPxPerSecond / density >= FAST_SWIPE_MIN_DP_PER_SECOND;
    }

    /** Dragging back toward the content removes displacement instead of inverting it. */
    static float consumeOverscroll(float current, float delta) {
        float next = current + delta * OVERSCROLL_RATIO;
        return next * current <= 0f ? 0f : next;
    }

    /** Returns true when an impact animation was started and will settle by itself. */
    private boolean impactOverscroll(float target) {
        if (target == 0f) return false;
        cancelSettle();
        impactAnimator = ValueAnimator.ofFloat(overscroll, target);
        impactAnimator.setDuration(80L);
        impactAnimator.setInterpolator(new DecelerateInterpolator(1.4f));
        impactAnimator.addUpdateListener(animation ->
                setOverscroll((float) animation.getAnimatedValue()));
        impactAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean canceled;

            @Override public void onAnimationCancel(Animator animation) {
                canceled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                impactAnimator = null;
                if (canceled) return;
                settleOverscroll();
            }
        });
        impactAnimator.start();
        return true;
    }

    private void settleOverscroll() {
        if (overscroll == 0f) return;
        cancelSettle();
        settleAnimator = ValueAnimator.ofFloat(overscroll, 0f);
        settleAnimator.setDuration(SETTLE_DURATION_MS);
        settleAnimator.setInterpolator(new DecelerateInterpolator(1.7f));
        settleAnimator.addUpdateListener(animation ->
                setOverscroll((float) animation.getAnimatedValue()));
        settleAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean canceled;

            @Override public void onAnimationCancel(Animator animation) {
                canceled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                settleAnimator = null;
                if (canceled) return;
                setOverscroll(0f);
                sampleContent();
            }
        });
        settleAnimator.start();
    }

    private void cancelSettle() {
        if (impactAnimator != null) {
            impactAnimator.cancel();
            impactAnimator = null;
        }
        if (settleAnimator == null) return;
        settleAnimator.cancel();
        settleAnimator = null;
    }

    private void sendEdgeFeedback() {
        if (edgeFeedbackSent) return;
        edgeFeedbackSent = true;
        if (!performHapticFeedback(COUI_SCROLL_EDGE)) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelSettle();
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
        setOverscroll(0f);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateChildMinimumHeight();
        contentDirty = true;
    }

    @Override
    protected void onOverScrolled(int scrollX, int scrollY, boolean clampedX, boolean clampedY) {
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY);
        if (!clampedY) return;
        sendEdgeFeedback();
    }

    private void updateChildMinimumHeight() {
        View content = getChildAt(0);
        if (content == null) return;
        int target = getHeight() + minContentOverflow;
        if (content.getMinimumHeight() != target) content.setMinimumHeight(target);
    }
}
