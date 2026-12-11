package com.tune10;

import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * Swipe left for the next song, right for the previous one. The moving views follow the finger, slide out when
 * the swipe counts and come back in from the other side; a short or mostly vertical drag springs back.
 * A tap that is not a swipe clicks the view (the mini player opens now playing). Touches that start on a
 * child which takes them itself (a button) never reach this listener.
 */
final class SwipeToSkip implements View.OnTouchListener {
    interface Listener {
        void onNext();

        void onPrevious();

        /** The swipe counted and the card is being thrown; next tells which way. Before onNext/onPrevious. */
        void onThrow(boolean next);
    }

    private final Listener listener;
    private final View[] moving;
    private final int slop, minFling;
    private float downX, downY;
    private boolean horizontal, vertical;
    private VelocityTracker velocity;

    /** moving: what slides with the finger; the touched view itself when none are given. */
    SwipeToSkip(View v, Listener listener, View... moving) {
        this.listener = listener;
        this.moving = moving.length > 0 ? moving : new View[] {v};
        ViewConfiguration vc = ViewConfiguration.get(v.getContext());
        slop = vc.getScaledTouchSlop();
        minFling = vc.getScaledMinimumFlingVelocity() * 4;
    }

    @Override
    public boolean onTouch(View v, MotionEvent e) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);
        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                horizontal = vertical = false;
                for (View m : moving) m.animate().cancel();
                if (v.isClickable()) v.setPressed(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!horizontal && !vertical && Math.hypot(dx, dy) > slop) {
                    v.setPressed(false);
                    if (Math.abs(dx) > Math.abs(dy) * 1.2f) {
                        horizontal = true;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    } else {
                        vertical = true;
                    }
                }
                if (horizontal) follow(v, dx);
                return true;
            case MotionEvent.ACTION_UP:
                v.setPressed(false);
                if (horizontal) {
                    velocity.computeCurrentVelocity(1000);
                    float vx = velocity.getXVelocity();
                    boolean far = Math.abs(dx) > v.getWidth() * 0.22f;
                    boolean flung = Math.abs(vx) > minFling && Math.signum(vx) == Math.signum(dx);
                    if (far || flung) {
                        skip(v, dx < 0);
                    } else {
                        settle();
                    }
                } else {
                    settle(); // a touch may have stopped a card mid-flight: put it back
                    if (!vertical && v.isClickable()) v.performClick();
                }
                recycle();
                return true;
            case MotionEvent.ACTION_CANCEL:
                v.setPressed(false);
                settle();
                recycle();
                return true;
        }
        return false;
    }

    // The moving views behave like a card: while dragged they tilt away (rotation about the vertical axis),
    // shrink and fade; a counted swipe throws the card off and the next song's card swings in from the other
    // side, settling with a slight overshoot.
    private static final float MAX_TILT = 22f, MIN_SCALE = 0.9f;

    private void follow(View v, float dx) {
        float f = Math.min(1f, Math.abs(dx) / Math.max(1, v.getWidth())); // 0..1 of the width dragged
        for (View m : moving) {
            perspective(m);
            m.setTranslationX(dx * 0.85f);
            m.setRotationY(-Math.signum(dx) * f * MAX_TILT);
            m.setScaleX(1f - f * (1f - MIN_SCALE));
            m.setScaleY(1f - f * (1f - MIN_SCALE));
            m.setAlpha(1f - f * 0.55f);
        }
    }

    private void skip(View v, final boolean next) {
        final float w = Math.max(1, v.getWidth());
        final float side = next ? -1f : 1f; // where the old card goes
        listener.onThrow(next);
        for (int i = 0; i < moving.length; i++) {
            final View m = moving[i];
            final boolean first = i == 0;
            perspective(m);
            m.animate().translationX(side * w * 0.9f).rotationY(-side * MAX_TILT * 1.4f)
                    .scaleX(MIN_SCALE).scaleY(MIN_SCALE).alpha(0f).setDuration(170)
                    .setInterpolator(new AccelerateInterpolator(1.4f)).withEndAction(() -> {
                        if (first) {
                            if (next) {
                                listener.onNext();
                            } else {
                                listener.onPrevious();
                            }
                        }
                        // The new card enters from the opposite side, tilted the other way.
                        m.setTranslationX(-side * w * 0.6f);
                        m.setRotationY(side * MAX_TILT * 1.4f);
                        m.animate().translationX(0f).rotationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                                .setDuration(360).setInterpolator(new OvershootInterpolator(0.9f))
                                .withEndAction(null).start();
                    }).start();
        }
    }

    private void settle() {
        for (View m : moving) {
            m.animate().translationX(0f).rotationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(260)
                    .setInterpolator(new OvershootInterpolator(1.4f)).withEndAction(null).start();
        }
    }

    /** A far camera, so the tilt reads as a card turning rather than a strong fisheye. */
    private static void perspective(View m) {
        m.setCameraDistance(12000 * m.getResources().getDisplayMetrics().density);
    }

    private void recycle() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }
}
