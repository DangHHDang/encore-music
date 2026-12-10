package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/** One vertical equalizer band. Drag it, or focus it with the trackpad and move up/down. */
final class EqBandView extends View {
    interface Listener {
        void onLevel(EqBandView v, short level);
    }

    private static final short KEY_STEP = 100; // 1 dB

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final int band;
    private final short min, max;
    private final String label;
    private short level;
    private boolean dimmed;
    private boolean editing;
    private Listener listener;

    EqBandView(Context c, int band, short min, short max, int centerHz) {
        super(c);
        this.band = band;
        this.min = min;
        this.max = max;
        this.label = centerHz >= 1000
                ? (centerHz % 1000 == 0 ? (centerHz / 1000) + "k" : String.format("%.1fk", centerHz / 1000f))
                : centerHz + "";
        setFocusable(true);
        setClickable(true);
        paint.setTextAlign(Paint.Align.CENTER);
        setContentDescription(label + " Hz");
    }

    int band() {
        return band;
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setLevel(short l) {
        level = l;
        invalidate();
    }

    void setDimmed(boolean d) {
        dimmed = d;
        invalidate();
    }

    private float top() {
        return Ui.dpf(26);
    }

    private float bottom() {
        return getHeight() - Ui.dpf(24);
    }

    private float yFor(short l) {
        float f = (l - min) / (float) (max - min);
        return bottom() - f * (bottom() - top());
    }

    private void change(short l) {
        l = (short) Math.max(min, Math.min(max, l));
        if (l == level) return;
        level = l;
        invalidate();
        if (listener != null) listener.onLevel(this, l);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                setPressed(true);
                // fall through
            case MotionEvent.ACTION_MOVE: {
                float f = (bottom() - e.getY()) / (bottom() - top());
                short l = (short) (min + Math.max(0f, Math.min(1f, f)) * (max - min));
                change((short) (Math.round(l / 50f) * 50)); // snap to 0.5 dB
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                setPressed(false);
                return true;
        }
        return false;
    }

    /**
     * Trackpad: moving only moves focus; a click enters edit mode where up/down change the level,
     * so focus can still travel to the presets above and the bass slider below.
     */
    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            if (e.getRepeatCount() == 0) {
                editing = !editing;
                invalidate();
            }
            return true;
        }
        if (editing) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                change((short) (level + KEY_STEP));
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                change((short) (level - KEY_STEP));
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                editing = false;
                invalidate();
            }
        }
        return super.onKeyDown(code, e);
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, android.graphics.Rect previous) {
        super.onFocusChanged(focused, direction, previous);
        if (!focused) editing = false;
        invalidate();
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f;
        float t = top(), b = bottom();
        if (isFocused()) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Ui.focusFill);
            rect.set(Ui.dpf(3), 0, getWidth() - Ui.dpf(3), getHeight());
            c.drawRoundRect(rect, Ui.dpf(12), Ui.dpf(12), paint);
        }
        int accent = dimmed ? Ui.text3 : Ui.accent;

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Ui.dpf(4));
        paint.setColor(Ui.track);
        c.drawLine(cx, t, cx, b, paint);

        float zero = yFor((short) 0);
        float y = yFor(level);
        paint.setColor(accent);
        c.drawLine(cx, zero, cx, y, paint);

        paint.setStrokeWidth(Ui.dpf(1));
        paint.setColor(Ui.track);
        c.drawLine(cx - Ui.dpf(10), zero, cx + Ui.dpf(10), zero, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(dimmed ? Ui.text2 : Ui.text);
        c.drawCircle(cx, y, Ui.dpf(editing || isPressed() ? 10 : isFocused() ? 8.5f : 7), paint);
        if (editing) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dpf(2));
            paint.setColor(Ui.accent);
            c.drawCircle(cx, y, Ui.dpf(14), paint);
            paint.setStyle(Paint.Style.FILL);
        }

        float db = level / 100f;
        String value = db == 0 ? "0" : (db > 0 ? "+" : "−") + trim(Math.abs(db));
        paint.setTextSize(Ui.dpf(12));
        paint.setFakeBoldText(true);
        paint.setColor(dimmed ? Ui.text3 : Ui.text);
        c.drawText(value, cx, Ui.dpf(16), paint);

        paint.setFakeBoldText(false);
        paint.setTextSize(Ui.dpf(11));
        paint.setColor(Ui.text2);
        c.drawText(label, cx, getHeight() - Ui.dpf(6), paint);
    }

    private static String trim(float v) {
        return v == Math.round(v) ? String.valueOf(Math.round(v)) : String.format("%.1f", v);
    }
}
