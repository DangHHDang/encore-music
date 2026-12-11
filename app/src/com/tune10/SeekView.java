package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

public final class SeekView extends View {
    interface Listener {
        void onSeekPreview(long ms);
        void onSeek(long ms);
    }

    private static final long GROW_MS = 450;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long position, duration;
    private boolean dragging;
    private float dragFraction;
    private Listener listener;

    // Waveform mode (the song's seek bar): bars of the song's loudness instead of a plain line.
    private boolean waveMode;
    private float[] levels;
    private long levelsShownAt;

    public SeekView(Context c, AttributeSet a) {
        super(c, a);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setWaveMode(boolean on) {
        waveMode = on;
        invalidate();
    }

    /** Bars at rest (dots) while a song's levels are being read. */
    void clearLevels() {
        levels = null;
        invalidate();
    }

    /**
     * The song's levels (0..1), which grow into place. null means they could not be read: the bars then
     * follow a made-up shape seeded by the song, so the bar still looks the same.
     */
    void setLevels(float[] values, String seed) {
        levels = values != null ? values : madeUpLevels(seed);
        levelsShownAt = SystemClock.uptimeMillis();
        invalidate();
    }

    private static float[] madeUpLevels(String seed) {
        java.util.Random r = new java.util.Random(seed == null ? 0 : seed.hashCode());
        float[] out = new float[Waveform.BARS];
        float v = 0.5f;
        for (int i = 0; i < out.length; i++) {
            v = Math.max(0.15f, Math.min(1f, v + (r.nextFloat() - 0.5f) * 0.5f));
            out[i] = v;
        }
        return out;
    }

    void setProgress(long pos, long dur) {
        if (dragging) return;
        position = pos;
        duration = dur;
        invalidate();
    }

    /** A finger is on the bar: the time label shows where it is, not where the song is. */
    boolean isDragging() {
        return dragging;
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

    private void drawWave(Canvas c) {
        float pad = Ui.dpf(8);
        float left = pad, right = getWidth() - pad;
        float h = getHeight(), cy = h / 2f;
        if (isFocused()) {
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(h - Ui.dpf(4));
            paint.setColor(Ui.focusFill);
            c.drawLine(pad, cy, getWidth() - pad, cy, paint);
        }
        float barW = Ui.dpf(2f), gap = Ui.dpf(2f);
        int n = Math.max(1, (int) ((right - left + gap) / (barW + gap)));
        float x0 = left + (right - left - (n * (barW + gap) - gap)) / 2f + barW / 2f;
        float maxH = h - Ui.dpf(10);
        float head = left + (right - left) * fraction();

        float grow = 0f;
        if (levels != null) {
            grow = Math.min(1f, (SystemClock.uptimeMillis() - levelsShownAt) / (float) GROW_MS);
            grow = 1f - (1f - grow) * (1f - grow); // ease out
            if (grow < 1f) postInvalidateOnAnimation();
        }
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(barW);
        int played = Ui.accent, unplayed = Ui.withAlpha(Ui.text3, 0x99);
        for (int i = 0; i < n; i++) {
            float level = 0f;
            if (levels != null) {
                // The loudest of the levels this bar covers, so short peaks are not lost when bars are fewer.
                int from = i * levels.length / n, to = Math.max(from + 1, (i + 1) * levels.length / n);
                for (int k = from; k < to && k < levels.length; k++) level = Math.max(level, levels[k]);
            }
            float x = x0 + i * (barW + gap);
            float len = level * grow * maxH - barW; // the round caps add barW
            paint.setColor(x <= head ? played : unplayed);
            if (len < 0.5f) {
                c.drawCircle(x, cy, barW / 2f, paint);
            } else {
                c.drawLine(x, cy - len / 2f, x, cy + len / 2f, paint);
            }
        }
        paint.setColor(Ui.text);
        paint.setStrokeWidth(Ui.dpf(dragging ? 4 : 2.5f));
        c.drawLine(head, Ui.dpf(3), head, h - Ui.dpf(3), paint);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (waveMode) {
            drawWave(c);
            return;
        }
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
