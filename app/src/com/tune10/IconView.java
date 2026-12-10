package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** Icon button: plain, "active" (accent + dot) or "filled" (accent disc). Shows a ring when trackpad-focused. */
public final class IconView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int glyph = Glyphs.PLAY;
    private int color; // 0 follows the theme text colour
    private float iconScale = 0.5f;
    private boolean filled;
    private boolean active;
    private boolean showActiveState;

    public IconView(Context c, AttributeSet a) {
        super(c, a);
        setClickable(true);
        setFocusable(true);
    }

    IconView glyph(int g) {
        if (g != glyph) { glyph = g; invalidate(); }
        return this;
    }

    IconView color(int c) {
        color = c;
        invalidate();
        return this;
    }

    IconView scale(float s) {
        iconScale = s;
        invalidate();
        return this;
    }

    IconView filled(boolean f) {
        filled = f;
        invalidate();
        return this;
    }

    /** A toggle (shuffle, repeat): accent and a dot while on. */
    IconView toggle(boolean on) {
        showActiveState = true;
        active = on;
        invalidate();
        return this;
    }

    IconView describe(String label) {
        setContentDescription(label);
        return this;
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) / 2f;
        paint.setStyle(Paint.Style.FILL);
        int fg = color != 0 ? color : Ui.text;
        if (filled) {
            paint.setColor(isPressed() ? Ui.withAlpha(Ui.accent, 0xCC) : Ui.accent);
            c.drawCircle(cx, cy, r - Ui.dpf(2), paint);
            fg = Ui.onAccent;
        } else if (isPressed()) {
            paint.setColor(Ui.pressFill);
            c.drawCircle(cx, cy, r - Ui.dpf(2), paint);
        }
        if (showActiveState) fg = active ? Ui.accent : Ui.text2;
        if (!isEnabled()) fg = Ui.withAlpha(fg, 0x55);
        float size = Math.min(w, h) * (filled ? iconScale * 0.95f : iconScale);
        Glyphs.draw(c, glyph, cx, cy, size, fg);
        if (showActiveState && active) {
            paint.setColor(Ui.accent);
            c.drawCircle(cx, cy + size / 2f + Ui.dpf(5), Ui.dpf(2), paint);
        }
        if (isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dpf(2));
            paint.setColor(Ui.ring);
            c.drawCircle(cx, cy, r - Ui.dpf(2), paint);
        }
    }
}
