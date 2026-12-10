package com.tune10;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Tile shown when a track has no cover: a gradient picked from the name plus a glyph. */
final class PlaceholderDrawable extends Drawable {
    static final int SHAPE_ROUNDED = 0, SHAPE_CIRCLE = 1;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final int glyph;
    private final int shape;
    private final float radius;
    private final int hue;
    private final boolean accentFill;

    private PlaceholderDrawable(String seed, int glyph, int shape, float radius, boolean accentFill) {
        this.glyph = glyph;
        this.shape = shape;
        this.radius = radius;
        this.hue = Ui.seedHue(seed);
        this.accentFill = accentFill;
    }

    static PlaceholderDrawable of(String seed, int glyph, int shape, float radius) {
        return new PlaceholderDrawable(seed, glyph, shape, radius, false);
    }

    /** Solid accent tile, for action rows such as "shuffle all". */
    static PlaceholderDrawable action(int glyph, float radius) {
        return new PlaceholderDrawable(null, glyph, SHAPE_ROUNDED, radius, true);
    }

    @Override
    protected void onBoundsChange(Rect b) {
        super.onBoundsChange(b);
        if (!accentFill) {
            paint.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    Ui.hsv(hue, 0.42f, 0.42f), Ui.hsv(hue + 35, 0.50f, 0.22f), Shader.TileMode.CLAMP));
        }
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        rect.set(b);
        if (accentFill) {
            paint.setShader(null);
            paint.setColor(Ui.accent);
        } else {
            paint.setColor(0xFFFFFFFF);
        }
        if (shape == SHAPE_CIRCLE) {
            c.drawOval(rect, paint);
        } else {
            c.drawRoundRect(rect, radius, radius, paint);
        }
        int fg = accentFill ? Ui.onAccent : 0x8CFFFFFF;
        Glyphs.draw(c, glyph, rect.centerX(), rect.centerY(), Math.min(b.width(), b.height()) * 0.5f, fg);
    }

    @Override
    public void setAlpha(int alpha) {}

    @Override
    public void setColorFilter(ColorFilter cf) {}

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
