package com.tune10;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.SystemClock;
import android.util.AttributeSet;

/** A record that spins while music plays: a picture disc of the album art, or a black record without one. */
public final class VinylView extends SquareImageView {
    private static final float MS_PER_TURN = 2400f; // 25 rpm: a real record's 33 looked hurried on the small disc

    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap art;
    private String seed = "";
    private Bitmap disc;
    private int discSize;
    private float angle;
    private boolean spinning;
    private long lastFrame;

    public VinylView(Context c, AttributeSet a) {
        super(c, a);
    }

    void setArt(Bitmap art, String seed) {
        this.art = art;
        this.seed = seed;
        disc = null;
        invalidate();
    }

    void setSpinning(boolean on) {
        if (on == spinning) return;
        spinning = on;
        lastFrame = 0;
        if (on) postInvalidateOnAnimation();
    }

    /** Extra turn speed in degrees per ms from a kick, fading away; signed by direction. */
    private float boost;
    private static final float KICK = 1.4f; // about four turns a second at first
    private static final float BOOST_HALF_LIFE_MS = 180f;

    /** A swipe to the next (or previous) song flicks the record round that way; it slows back to normal. */
    void kick(boolean forward) {
        boost = forward ? KICK : -KICK;
        lastFrame = 0;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        int size = Math.min(w, h);
        if (size <= 0) return;
        if (disc == null || discSize != size) renderDisc(size);
        if (spinning || boost != 0f) {
            long now = SystemClock.uptimeMillis();
            if (lastFrame != 0) {
                long dt = now - lastFrame;
                float base = spinning ? 360f / MS_PER_TURN : 0f;
                angle = (angle + dt * (base + boost)) % 360f;
                boost *= (float) Math.pow(0.5, dt / BOOST_HALF_LIFE_MS);
                if (Math.abs(boost) < 0.005f) boost = 0f;
            }
            lastFrame = now;
            postInvalidateOnAnimation();
        }
        float cx = w / 2f, cy = h / 2f;
        c.save();
        c.rotate(angle, cx, cy);
        c.drawBitmap(disc, cx - size / 2f, cy - size / 2f, bitmapPaint);
        c.restore();
        // The light reflection stays still while the record turns.
        c.drawCircle(cx, cy, size / 2f - Ui.dpf(2), sheenPaint);
    }

    private void renderDisc(int size) {
        discSize = size;
        disc = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(disc);
        float cx = size / 2f, r = size / 2f - Ui.dpf(2);
        if (art != null) {
            renderPictureDisc(c, cx, r);
        } else {
            renderBlackDisc(c, cx, r);
        }
        sheenPaint.setShader(new SweepGradient(getWidth() / 2f, getHeight() / 2f,
                new int[] {0x00FFFFFF, 0x1CFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1CFFFFFF, 0x00FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.12f, 0.24f, 0.5f, 0.62f, 0.74f, 1f}));
    }

    /** A picture disc: the cover fills the whole record, with faint grooves, a darker rim and the spindle hole. */
    private void renderPictureDisc(Canvas c, float cx, float r) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        BitmapShader shader = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        float scale = 2 * r / Math.min(art.getWidth(), art.getHeight());
        m.setScale(scale, scale);
        m.postTranslate(cx - art.getWidth() * scale / 2f, cx - art.getHeight() * scale / 2f);
        shader.setLocalMatrix(m);
        p.setShader(shader);
        c.drawCircle(cx, cx, r, p);

        // Edge shading so the record reads as round, not as a cut-out photo.
        p.setShader(new RadialGradient(cx, cx, r, new int[] {0x00000000, 0x00000000, 0x66000000},
                new float[] {0f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cx, r, p);
        p.setShader(null);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, Ui.dpf(0.6f)));
        for (float gr = r * 0.24f; gr < r * 0.97f; gr += Ui.dpf(2.2f)) {
            p.setColor(((int) (gr / Ui.dpf(2.2f)) % 5 == 0) ? 0x26000000 : 0x10FFFFFF);
            c.drawCircle(cx, cx, gr, p);
        }
        p.setStrokeWidth(Ui.dpf(2f));
        p.setColor(0xCC111214);
        c.drawCircle(cx, cx, r - Ui.dpf(1f), p);
        p.setStrokeWidth(Ui.dpf(1f));
        p.setColor(0x55FFFFFF);
        c.drawCircle(cx, cx, r * 0.2f, p);

        p.setStyle(Paint.Style.FILL);
        p.setColor(0x66000000);
        c.drawCircle(cx, cx, Ui.dpf(7), p);
        p.setColor(0xFF0A0A0B);
        c.drawCircle(cx, cx, Ui.dpf(4), p);
    }

    /** A black record with the placeholder as its label, for songs without a cover. */
    private void renderBlackDisc(Canvas c, float cx, float r) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF111214);
        c.drawCircle(cx, cx, r, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, Ui.dpf(0.6f)));
        for (float gr = r * 0.44f; gr < r * 0.97f; gr += Ui.dpf(2.2f)) {
            p.setColor(((int) (gr / Ui.dpf(2.2f)) % 5 == 0) ? 0x22FFFFFF : 0x0FFFFFFF);
            c.drawCircle(cx, cx, gr, p);
        }

        float labelR = r * 0.38f;
        p.setStyle(Paint.Style.FILL);
        PlaceholderDrawable label = PlaceholderDrawable.of(seed, Glyphs.NOTE, PlaceholderDrawable.SHAPE_CIRCLE, 0);
        label.setBounds((int) (cx - labelR), (int) (cx - labelR), (int) (cx + labelR), (int) (cx + labelR));
        label.draw(c);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Ui.dpf(1.5f));
        p.setColor(0x40000000);
        c.drawCircle(cx, cx, labelR, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF0A0A0B);
        c.drawCircle(cx, cx, Ui.dpf(4), p);
    }
}
