package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

public final class SeekView extends View {
    interface Listener {
        void onSeekPreview(long ms);
        void onSeek(long ms);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long position, duration;
    private boolean dragging;
    private float dragFraction;
    private Listener listener;

    public SeekView(Context c, AttributeSet a) {
        super(c, a);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setProgress(long pos, long dur) {
        if (dragging) return;
        position = pos;
        duration = dur;
        invalidate();
    }

    private float fraction() {
        if (dragging) return dragFraction;
        if (duration <= 0) return 0;
        return Math.max(0f, Math.min(1f, position / (float) duration));
    }

    private float fractionAt(float x) {
        float pad = Ui.dpf(8);
        return Math.max(0f, Math.min(1f, (x - pad) / (getWidth() - 2 * pad)));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (duration <= 0) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                // fall through
            case MotionEvent.ACTION_MOVE:
                dragFraction = fractionAt(e.getX());
                if (listener != null) listener.onSeekPreview((long) (dragFraction * duration));
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                dragFraction = fractionAt(e.getX());
                position = (long) (dragFraction * duration);
                dragging = false;
                if (listener != null) listener.onSeek(position);
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                invalidate();
                return true;
        }
        return false;
    }

    /** Only reached when made focusable (the bass slider): trackpad left/right moves 5%. */
    @Override
    public boolean onKeyDown(int code, android.view.KeyEvent e) {
        if (duration > 0 && (code == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                || code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)) {
            long step = Math.max(1, duration / 20);
            long next = position + (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ? step : -step);
            position = Math.max(0, Math.min(duration, next));
            if (listener != null) listener.onSeek(position);
            invalidate();
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float pad = Ui.dpf(8);
        float cy = getHeight() / 2f;
        if (isFocused()) {
            paint.setStrokeWidth(getHeight() - Ui.dpf(4));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(Ui.focusFill);
            c.drawLine(pad, cy, getWidth() - pad, cy, paint);
        }
        float left = pad, right = getWidth() - pad;
        float x = left + (right - left) * fraction();
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Ui.dpf(dragging ? 5 : 3.5f));
        paint.setColor(Ui.track);
        c.drawLine(left, cy, right, cy, paint);
        paint.setColor(Ui.accent);
        c.drawLine(left, cy, x, cy, paint);
        paint.setColor(Ui.text);
        c.drawCircle(x, cy, Ui.dpf(dragging ? 8 : 6), paint);
    }
}
