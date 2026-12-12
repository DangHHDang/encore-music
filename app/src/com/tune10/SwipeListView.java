package com.tune10;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ListView;

/**
 * A list whose song rows are swiped left to delete, as in mail apps (row.xml: rowContent slides over rowDelete).
 * The row follows the finger over the red, and the trash pops once the row is past a third of the width; let go
 * there, or flick left, and the row slides out and onDelete runs (the app then offers to undo). Let go before
 * that and it springs back. Touches are sorted out in dispatchTouchEvent because list rows do not take touches
 * themselves.
 */
public final class SwipeListView extends ListView {
    interface SwipeHandler {
        boolean canSwipe(int position);

        void onDelete(int position);
    }

    private final int slop, minFling;
    private SwipeHandler handler;
    private VelocityTracker velocity;

    private float downX, downY;
    private int downPos = INVALID_POSITION;
    private View dragRow;
    private boolean decided, swiping;
    private float dragStart;

    public SwipeListView(Context c, AttributeSet a) {
        super(c, a);
        ViewConfiguration vc = ViewConfiguration.get(c);
        slop = vc.getScaledTouchSlop();
        minFling = Math.max(vc.getScaledMinimumFlingVelocity(), Ui.dp(400));
    }

    void setSwipeHandler(SwipeHandler h) {
        handler = h;
    }

    /** Called by the adapter for every row it binds: a recycled row must come back whole. */
    void resetRow(View row) {
        View content = row.findViewById(R.id.rowContent);
        View delete = row.findViewById(R.id.rowDelete);
        View icon = row.findViewById(R.id.rowDeleteIcon);
        if (content == null || delete == null || icon == null) return;
        row.animate().cancel();
        row.setAlpha(1f);
        content.animate().cancel();
        content.setTranslationX(0);
        delete.animate().cancel();
        delete.setAlpha(0f);
        delete.setVisibility(INVISIBLE);
        icon.animate().cancel();
        icon.setScaleX(ICON_REST);
        icon.setScaleY(ICON_REST);
        if (row == dragRow) {
            // The list rebound this row mid-swipe (a library update, a track change): drop the gesture, or the
            // next move would reach for the row that is no longer being dragged.
            dragRow = null;
            swiping = false;
        }
    }

    /** How far a row must be dragged for letting go to delete it. */
    private float threshold() {
        return getWidth() / 3f;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downX = x;
                downY = y;
                decided = swiping = false;
                downPos = pointToPosition((int) x, (int) y);
                dragRow = downPos != INVALID_POSITION && handler != null && handler.canSwipe(downPos)
                        ? getChildAt(downPos - getFirstVisiblePosition()) : null;
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                float dx = x - downX, dy = y - downY;
                if (!decided && dragRow != null && Math.hypot(dx, dy) > slop) {
                    decided = true;
                    if (dx < 0 && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                        swiping = true;
                        armed = false;
                        dragStart = x;
                        View delete = dragRow.findViewById(R.id.rowDelete);
                        delete.animate().cancel();
                        delete.setVisibility(VISIBLE);
                        getParent().requestDisallowInterceptTouchEvent(true);
                        cancelListTouch(e); // no press highlight, click or long-press for this row
                    }
                }
                if (swiping && dragRow != null) {
                    float tx = Math.min(0f, x - dragStart);
                    dragRow.findViewById(R.id.rowContent).setTranslationX(tx);
                    follow(dragRow, -tx / threshold());
                    return true;
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                if (swiping && dragRow != null) {
                    velocity.computeCurrentVelocity(1000);
                    float tx = dragRow.findViewById(R.id.rowContent).getTranslationX();
                    boolean flick = tx < 0 && velocity.getXVelocity() < -minFling;
                    if (-tx >= threshold() || flick) throwOut(dragRow, downPos);
                    else settle(dragRow);
                    swiping = false;
                    endTouch();
                    return true;
                }
                endTouch();
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                if (swiping && dragRow != null) settle(dragRow);
                swiping = false;
                endTouch();
                break;
            }
        }
        return super.dispatchTouchEvent(e);
    }

    private void endTouch() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    private void cancelListTouch(MotionEvent e) {
        MotionEvent cancel = MotionEvent.obtain(e);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    // ---- animation ----

    /** The trash icon's scale when hidden, growing to 1 as the row nears the line. */
    private static final float ICON_REST = 0.4f;
    /** Whether the drag has passed the line where letting go deletes. */
    private boolean armed;

    /** While dragging: the red fades in and the trash grows with how far the row is toward the line (0..1+). */
    private void follow(View row, float toLine) {
        View delete = row.findViewById(R.id.rowDelete);
        View icon = row.findViewById(R.id.rowDeleteIcon);
        float p = Math.min(1f, toLine);
        delete.setAlpha(Math.min(1f, p * 2.5f));
        boolean nowArmed = toLine >= 1f;
        if (nowArmed != armed) {
            armed = nowArmed;
            icon.animate().cancel();
            if (armed) {
                // Crossing the line: the trash pops, and the phone ticks if it can.
                row.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                icon.setScaleX(1.25f);
                icon.setScaleY(1.25f);
                icon.animate().scaleX(1f).scaleY(1f).setDuration(220)
                        .setInterpolator(new OvershootInterpolator(3f)).start();
            }
        }
        if (!armed) {
            float s = ICON_REST + (1f - ICON_REST) * p;
            icon.setScaleX(s);
            icon.setScaleY(s);
        }
    }

    /** Let go short of the line: the row springs back over the red. */
    private void settle(final View row) {
        View content = row.findViewById(R.id.rowContent);
        final View delete = row.findViewById(R.id.rowDelete);
        View icon = row.findViewById(R.id.rowDeleteIcon);
        if (content == null || delete == null || icon == null) return;
        content.animate().translationX(0f).setDuration(200).setInterpolator(new DecelerateInterpolator())
                .withEndAction(null).start();
        icon.animate().scaleX(ICON_REST).scaleY(ICON_REST).setDuration(160).setInterpolator(new DecelerateInterpolator())
                .start();
        delete.animate().alpha(0f).setDuration(200).withEndAction(() -> delete.setVisibility(INVISIBLE)).start();
    }

    /** Past the line: the row slides out to the left, then the app takes it away (and offers to undo). */
    private void throwOut(View row, final int position) {
        View content = row.findViewById(R.id.rowContent);
        if (content == null) return;
        content.animate().translationX(-getWidth()).setDuration(180).setInterpolator(new AccelerateInterpolator(1.2f))
                .withEndAction(() -> {
                    if (handler != null) handler.onDelete(position);
                }).start();
    }
}
