package com.tune10;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ListView;

/**
 * A list whose song rows swipe left to show a delete button (row.xml: rowContent slides over rowDelete).
 * One row is open at a time; touching anywhere else, or scrolling, closes it, and that touch does nothing else.
 * Touches are sorted out in dispatchTouchEvent because list rows do not take touches themselves.
 */
public final class SwipeListView extends ListView {
    interface SwipeHandler {
        boolean canSwipe(int position);

        void onDelete(int position);
    }

    private final int slop;
    private final float revealWidth;
    private SwipeHandler handler;

    private float downX, downY;
    private int downPos = INVALID_POSITION;
    private View dragRow;
    private boolean decided, swiping, deleteTap, swallow;
    private float dragStart;

    private View openRow;
    private int openPos = INVALID_POSITION;

    public SwipeListView(Context c, AttributeSet a) {
        super(c, a);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        revealWidth = Ui.dpf(76);
    }

    void setSwipeHandler(SwipeHandler h) {
        handler = h;
    }

    /** Called by the adapter for every row it binds: a recycled row must come back closed. */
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
        icon.setRotation(0);
        if (row == openRow) {
            openRow = null;
            openPos = INVALID_POSITION;
        }
        if (row == dragRow) {
            // The list rebound this row mid-swipe (a library update, a track change): drop the gesture, or the
            // next move would reach for the row that is no longer being dragged.
            dragRow = null;
            if (swiping) {
                swiping = false;
                swallow = true;
            }
        }
    }

    /** Closes the open row, if any. */
    void closeSwipe() {
        if (openRow != null) settle(openRow, false);
        openRow = null;
        openPos = INVALID_POSITION;
    }

    /**
     * The open row's song was deleted: the row slides away to the left and fades, then then runs (which
     * refreshes the list, taking the row out).
     */
    void dismissOpenRow(final Runnable then) {
        final View row = openRow;
        openRow = null;
        openPos = INVALID_POSITION;
        if (row == null) {
            then.run();
            return;
        }
        row.findViewById(R.id.rowContent).animate().translationX(-getWidth()).setDuration(220)
                .setInterpolator(new AccelerateInterpolator(1.5f)).withEndAction(null).start();
        row.animate().alpha(0f).setDuration(260).setStartDelay(60).withEndAction(then).start();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downX = x;
                downY = y;
                decided = swiping = deleteTap = swallow = false;
                downPos = pointToPosition((int) x, (int) y);
                if (openRow != null) {
                    if (downPos == openPos && x >= getWidth() - revealWidth) {
                        deleteTap = true;
                    } else {
                        closeSwipe();
                        swallow = true; // the touch that closes a row does not also open or play another
                    }
                    return true;
                }
                dragRow = downPos != INVALID_POSITION && handler != null && handler.canSwipe(downPos)
                        ? getChildAt(downPos - getFirstVisiblePosition()) : null;
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (deleteTap || swallow) return true;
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
                    float tx = Math.max(-revealWidth * 1.15f, Math.min(0f, x - dragStart));
                    dragRow.findViewById(R.id.rowContent).setTranslationX(tx);
                    follow(dragRow, -tx / revealWidth);
                    return true;
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                if (swallow) return true;
                if (deleteTap) {
                    boolean tapped = Math.hypot(x - downX, y - downY) < slop;
                    if (tapped && handler != null && openPos != INVALID_POSITION) {
                        // The row stays open while the app asks; it closes on cancel or slides away on delete.
                        wiggle(openRow.findViewById(R.id.rowDeleteIcon));
                        handler.onDelete(openPos);
                    } else {
                        closeSwipe();
                    }
                    return true;
                }
                if (swiping && dragRow != null) {
                    float tx = dragRow.findViewById(R.id.rowContent).getTranslationX();
                    boolean open = tx < -revealWidth / 2f;
                    settle(dragRow, open);
                    if (open) {
                        openRow = dragRow;
                        openPos = downPos;
                    }
                    swiping = false;
                    return true;
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                if (swiping && dragRow != null) settle(dragRow, false);
                swiping = false;
                if (deleteTap || swallow) return true;
                break;
            }
        }
        return super.dispatchTouchEvent(e);
    }

    private void cancelListTouch(MotionEvent e) {
        MotionEvent cancel = MotionEvent.obtain(e);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    // ---- animation ----

    /** The trash icon's scale when hidden, growing to 1 as the row opens. */
    private static final float ICON_REST = 0.4f;
    /** Whether the drag has passed the point where letting go opens the row. */
    private boolean armed;

    /** While dragging: the red fades in and the trash grows with how far the row is open (0..1+). */
    private void follow(View row, float open) {
        View delete = row.findViewById(R.id.rowDelete);
        View icon = row.findViewById(R.id.rowDeleteIcon);
        float p = Math.min(1f, open);
        delete.setAlpha(Math.min(1f, p * 1.6f));
        boolean nowArmed = open > 0.5f;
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

    private void settle(final View row, boolean open) {
        View content = row.findViewById(R.id.rowContent);
        final View delete = row.findViewById(R.id.rowDelete);
        View icon = row.findViewById(R.id.rowDeleteIcon);
        if (content == null || delete == null || icon == null) return;
        content.animate().translationX(open ? -revealWidth : 0f).setDuration(open ? 260 : 200)
                .setInterpolator(open ? new OvershootInterpolator(1.2f) : new DecelerateInterpolator())
                .withEndAction(null).start();
        icon.animate().scaleX(open ? 1f : ICON_REST).scaleY(open ? 1f : ICON_REST).rotation(0)
                .setDuration(open ? 300 : 160)
                .setInterpolator(open ? new OvershootInterpolator(2.5f) : new DecelerateInterpolator()).start();
        delete.animate().alpha(open ? 1f : 0f).setDuration(open ? 120 : 200)
                .withEndAction(open ? null : () -> delete.setVisibility(INVISIBLE)).start();
    }

    /** A quick shake of the trash, acknowledging the tap before the app asks. */
    private static void wiggle(View icon) {
        android.animation.ObjectAnimator a = android.animation.ObjectAnimator.ofFloat(icon, "rotation",
                0f, -16f, 13f, -9f, 5f, 0f);
        a.setDuration(380);
        a.start();
    }
}
