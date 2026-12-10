package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** A colour dot to pick the accent; ringed when selected or trackpad-focused. */
final class SwatchView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int color;
    private boolean selected;

    SwatchView(Context c, int color, boolean selected) {
        super(c);
        this.color = color;
        this.selected = selected;
        setFocusable(true);
        setClickable(true);
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = Math.min(cx, cy) - Ui.dpf(5);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Ui.adaptAccent(color));
        c.drawCircle(cx, cy, r - (selected ? Ui.dpf(3) : 0), paint);
        if (selected || isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dpf(2));
            paint.setColor(isFocused() ? Ui.ring : Ui.text);
            c.drawCircle(cx, cy, r + Ui.dpf(1), paint);
        }
    }
}
