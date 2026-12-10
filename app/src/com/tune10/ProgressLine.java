package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

public final class ProgressLine extends View {
    private final Paint paint = new Paint();
    private float fraction;

    public ProgressLine(Context c, AttributeSet a) {
        super(c, a);
    }

    void setFraction(float f) {
        f = Math.max(0f, Math.min(1f, f));
        if (f != fraction) {
            fraction = f;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        paint.setColor(Ui.progressTrack);
        c.drawRect(0, 0, getWidth(), getHeight(), paint);
        paint.setColor(Ui.accent);
        c.drawRect(0, 0, getWidth() * fraction, getHeight(), paint);
    }
}
