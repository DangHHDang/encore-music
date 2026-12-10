package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

public final class SwitchView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private boolean on;

    public SwitchView(Context c, AttributeSet a) {
        super(c, a);
        setFocusable(true);
        setClickable(true);
    }

    boolean isOn() {
        return on;
    }

    void setOn(boolean v) {
        on = v;
        invalidate();
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float h = Ui.dpf(26), w = Ui.dpf(46);
        float left = (getWidth() - w) / 2f, top = (getHeight() - h) / 2f;
        rect.set(left, top, left + w, top + h);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(on ? Ui.accent : Ui.surface2);
        c.drawRoundRect(rect, h / 2f, h / 2f, paint);
        float r = h / 2f - Ui.dpf(3);
        float cx = on ? rect.right - h / 2f : rect.left + h / 2f;
        paint.setColor(on ? Ui.onAccent : Ui.text2);
        c.drawCircle(cx, rect.centerY(), r, paint);
        if (isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dpf(2));
            paint.setColor(Ui.ring);
            rect.inset(-Ui.dpf(3), -Ui.dpf(3));
            c.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, paint);
        }
    }
}
