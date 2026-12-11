package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.TextView;

final class TabView extends TextView {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private boolean current;
    /** Draws this glyph instead of the label when >= 0 (the label becomes the accessible name). */
    private final int glyph;

    TabView(Context c, String label, int glyph) {
        super(c);
        this.glyph = glyph;
        if (glyph >= 0) setContentDescription(label);
        else setText(label);
        setGravity(Gravity.CENTER);
        setTextSize(14);
        if (glyph < 0) setSingleLine(true); // an icon tab has no text to keep on one line
        setFocusable(true);
        setClickable(true);
        setCurrent(false);
    }

    void setCurrent(boolean on) {
        current = on;
        setTextColor(on ? Ui.text : Ui.text3);
        setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        invalidate();
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    // A single-line, centred TextView may scroll its canvas sideways, so what is drawn here undoes that scroll
    // and is placed in view coordinates. The home tab once drew its icon off to the side this way.

    @Override
    protected void onDraw(Canvas c) {
        if (isFocused() || isPressed()) {
            c.save();
            c.translate(getScrollX(), getScrollY());
            paint.setColor(isPressed() ? Ui.pressFill : Ui.focusFill);
            rect.set(Ui.dpf(2), Ui.dpf(8), getWidth() - Ui.dpf(2), getHeight() - Ui.dpf(8));
            c.drawRoundRect(rect, Ui.dpf(16), Ui.dpf(16), paint);
            c.restore();
        }
        super.onDraw(c);
        c.save();
        c.translate(getScrollX(), getScrollY());
        if (glyph >= 0) {
            Glyphs.draw(c, glyph, getWidth() / 2f, getHeight() / 2f, Ui.dpf(22), current ? Ui.text : Ui.text3);
        }
        if (current) {
            float w = Math.min(getWidth() * 0.4f, Ui.dpf(24));
            float cx = getWidth() / 2f;
            paint.setColor(Ui.accent);
            rect.set(cx - w / 2f, getHeight() - Ui.dpf(5), cx + w / 2f, getHeight() - Ui.dpf(2));
            c.drawRoundRect(rect, Ui.dpf(2), Ui.dpf(2), paint);
        }
        c.restore();
    }
}
