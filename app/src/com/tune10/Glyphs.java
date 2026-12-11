package com.tune10;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** Vector icons drawn in a 24x24 box, so no bitmap assets are needed. */
final class Glyphs {
    static final int PLAY = 0, PAUSE = 1, NEXT = 2, PREV = 3, SHUFFLE = 4, REPEAT = 5, REPEAT_ONE = 6,
            SEARCH = 7, BACK = 8, CLOSE = 9, CHEVRON_DOWN = 10, QUEUE = 11, FOLDER = 12, NOTE = 13,
            PERSON = 14, REFRESH = 15, ALBUM = 16, EQ = 17, LYRICS = 18, SETTINGS = 19, HOME = 20, TIMER = 21,
            DOWNLOAD = 22, PLUS = 23, PLAYLIST = 24, TRASH = 25, EDIT = 26, INFO = 27;
    private static final int COUNT = 28;

    private static final Path[] FILL = new Path[COUNT];
    private static final Path[] STROKE = new Path[COUNT];

    private static final Paint FILL_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint STROKE_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint TEXT_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);

    static {
        FILL_PAINT.setStyle(Paint.Style.FILL);
        STROKE_PAINT.setStyle(Paint.Style.STROKE);
        STROKE_PAINT.setStrokeCap(Paint.Cap.ROUND);
        STROKE_PAINT.setStrokeJoin(Paint.Join.ROUND);
        STROKE_PAINT.setStrokeWidth(2f);
        TEXT_PAINT.setTextAlign(Paint.Align.CENTER);
        TEXT_PAINT.setFakeBoldText(true);
        TEXT_PAINT.setTextSize(7.5f);

        Path p;

        p = new Path(); p.moveTo(8, 5); p.lineTo(19, 12); p.lineTo(8, 19); p.close();
        FILL[PLAY] = p;

        p = new Path();
        p.addRect(6, 5, 10, 19, Path.Direction.CW);
        p.addRect(14, 5, 18, 19, Path.Direction.CW);
        FILL[PAUSE] = p;

        p = new Path(); p.moveTo(6, 5.5f); p.lineTo(15, 12); p.lineTo(6, 18.5f); p.close();
        p.addRect(16, 5.5f, 18.5f, 18.5f, Path.Direction.CW);
        FILL[NEXT] = p;

        p = new Path(); p.moveTo(18, 5.5f); p.lineTo(9, 12); p.lineTo(18, 18.5f); p.close();
        p.addRect(5.5f, 5.5f, 8, 18.5f, Path.Direction.CW);
        FILL[PREV] = p;

        p = new Path();
        p.moveTo(4, 7); p.lineTo(7, 7); p.cubicTo(11, 7, 13, 17, 17, 17); p.lineTo(20, 17);
        p.moveTo(4, 17); p.lineTo(7, 17); p.cubicTo(11, 17, 13, 7, 17, 7); p.lineTo(20, 7);
        p.moveTo(17.5f, 4.5f); p.lineTo(20, 7); p.lineTo(17.5f, 9.5f);
        p.moveTo(17.5f, 14.5f); p.lineTo(20, 17); p.lineTo(17.5f, 19.5f);
        STROKE[SHUFFLE] = p;

        p = repeatPath();
        STROKE[REPEAT] = p;
        STROKE[REPEAT_ONE] = repeatPath();

        p = new Path();
        p.addCircle(10.5f, 10.5f, 6, Path.Direction.CW);
        p.moveTo(15, 15); p.lineTo(20, 20);
        STROKE[SEARCH] = p;

        p = new Path();
        p.moveTo(19, 12); p.lineTo(5, 12); p.moveTo(11, 6); p.lineTo(5, 12); p.lineTo(11, 18);
        STROKE[BACK] = p;

        p = new Path();
        p.moveTo(6, 6); p.lineTo(18, 18); p.moveTo(18, 6); p.lineTo(6, 18);
        STROKE[CLOSE] = p;

        p = new Path();
        p.moveTo(6, 9); p.lineTo(12, 15); p.lineTo(18, 9);
        STROKE[CHEVRON_DOWN] = p;

        p = new Path();
        p.moveTo(4, 6); p.lineTo(17, 6); p.moveTo(4, 11); p.lineTo(17, 11); p.moveTo(4, 16); p.lineTo(11, 16);
        STROKE[QUEUE] = p;
        p = new Path(); p.moveTo(14.5f, 13.5f); p.lineTo(20.5f, 17); p.lineTo(14.5f, 20.5f); p.close();
        FILL[QUEUE] = p;

        p = new Path();
        p.moveTo(3, 6.5f); p.quadTo(3, 5, 4.5f, 5); p.lineTo(9.5f, 5); p.lineTo(11.5f, 7);
        p.lineTo(19.5f, 7); p.quadTo(21, 7, 21, 8.5f); p.lineTo(21, 17.5f); p.quadTo(21, 19, 19.5f, 19);
        p.lineTo(4.5f, 19); p.quadTo(3, 19, 3, 17.5f); p.close();
        FILL[FOLDER] = p;

        p = new Path();
        p.addCircle(8.5f, 17, 3, Path.Direction.CW);
        p.addRect(10, 4, 11.8f, 17, Path.Direction.CW);
        p.moveTo(11.8f, 4); p.lineTo(18.5f, 6.5f); p.lineTo(18.5f, 9.5f); p.lineTo(11.8f, 7.5f); p.close();
        FILL[NOTE] = p;

        p = new Path();
        p.addCircle(12, 8, 4, Path.Direction.CW);
        p.moveTo(4, 20); p.quadTo(4, 13.5f, 12, 13.5f); p.quadTo(20, 13.5f, 20, 20); p.close();
        FILL[PERSON] = p;

        p = new Path();
        p.arcTo(new RectF(5, 5, 19, 19), 20, 290, true);
        STROKE[REFRESH] = p;
        p = new Path(); p.moveTo(18.4f, 8.25f); p.lineTo(14.5f, 8.2f); p.lineTo(17.7f, 4.4f); p.close();
        FILL[REFRESH] = p;

        p = new Path();
        p.addCircle(12, 12, 9, Path.Direction.CW);
        p.addCircle(12, 12, 2.5f, Path.Direction.CCW);
        p.setFillType(Path.FillType.EVEN_ODD);
        FILL[ALBUM] = p;

        // Three sliders, each knob a ring with a gap in its line.
        p = new Path();
        float[][] knobs = {{6, 14}, {12, 8}, {18, 16}};
        for (float[] k : knobs) {
            p.moveTo(k[0], 4); p.lineTo(k[0], k[1] - 2.2f);
            p.moveTo(k[0], k[1] + 2.2f); p.lineTo(k[0], 20);
            p.addCircle(k[0], k[1], 2.2f, Path.Direction.CW);
        }
        STROKE[EQ] = p;

        // Speech bubble with two lines of text.
        p = new Path();
        p.addRoundRect(new RectF(3.5f, 4.5f, 20.5f, 16), 3, 3, Path.Direction.CW);
        p.moveTo(8, 16); p.lineTo(7, 20.5f); p.lineTo(12.5f, 16);
        p.moveTo(7.5f, 8.8f); p.lineTo(16.5f, 8.8f);
        p.moveTo(7.5f, 12f); p.lineTo(13.5f, 12f);
        STROKE[LYRICS] = p;

        // Cog: eight teeth around a ring.
        p = new Path();
        for (int k = 0; k < 8; k++) {
            double a = Math.toRadians(k * 45);
            double[] angles = {a - Math.toRadians(19), a - Math.toRadians(9), a + Math.toRadians(9),
                    a + Math.toRadians(19)};
            float[] radii = {7f, 9.5f, 9.5f, 7f};
            for (int i = 0; i < 4; i++) {
                float x = (float) (12 + radii[i] * Math.cos(angles[i]));
                float y = (float) (12 + radii[i] * Math.sin(angles[i]));
                if (k == 0 && i == 0) p.moveTo(x, y);
                else p.lineTo(x, y);
            }
        }
        p.close();
        p.addCircle(12, 12, 3, Path.Direction.CW);
        STROKE[SETTINGS] = p;

        p = new Path();
        p.moveTo(3.5f, 11.5f); p.lineTo(12, 4); p.lineTo(20.5f, 11.5f);
        p.moveTo(6, 9.5f); p.lineTo(6, 20); p.lineTo(10, 20); p.lineTo(10, 14.5f); p.lineTo(14, 14.5f);
        p.lineTo(14, 20); p.lineTo(18, 20); p.lineTo(18, 9.5f);
        STROKE[HOME] = p;

        // Clock face with hands.
        p = new Path();
        p.addCircle(12, 13, 8, Path.Direction.CW);
        p.moveTo(12, 8.5f); p.lineTo(12, 13); p.lineTo(15.2f, 15);
        p.moveTo(10, 2.8f); p.lineTo(14, 2.8f);
        STROKE[TIMER] = p;

        p = new Path();
        p.moveTo(12, 3.5f); p.lineTo(12, 15);
        p.moveTo(7, 10); p.lineTo(12, 15); p.lineTo(17, 10);
        p.moveTo(4.5f, 16.5f); p.lineTo(4.5f, 20); p.lineTo(19.5f, 20); p.lineTo(19.5f, 16.5f);
        STROKE[DOWNLOAD] = p;

        p = new Path();
        p.moveTo(12, 5); p.lineTo(12, 19); p.moveTo(5, 12); p.lineTo(19, 12);
        STROKE[PLUS] = p;

        p = new Path();
        p.moveTo(4, 6); p.lineTo(15, 6); p.moveTo(4, 11); p.lineTo(15, 11); p.moveTo(4, 16); p.lineTo(10, 16);
        STROKE[PLAYLIST] = p;
        p = new Path();
        p.addCircle(15.5f, 18, 2.5f, Path.Direction.CW);
        p.addRect(17, 9, 18.6f, 18, Path.Direction.CW);
        p.moveTo(18.6f, 9); p.lineTo(21.5f, 10.2f); p.lineTo(21.5f, 12.4f); p.lineTo(18.6f, 11.4f); p.close();
        FILL[PLAYLIST] = p;

        p = new Path();
        p.moveTo(4, 6.5f); p.lineTo(20, 6.5f);
        p.moveTo(9, 6.5f); p.lineTo(9, 4); p.lineTo(15, 4); p.lineTo(15, 6.5f);
        p.moveTo(6, 6.5f); p.lineTo(7, 20); p.lineTo(17, 20); p.lineTo(18, 6.5f);
        p.moveTo(10, 10); p.lineTo(10, 16.5f); p.moveTo(14, 10); p.lineTo(14, 16.5f);
        STROKE[TRASH] = p;

        p = new Path();
        p.moveTo(4, 20); p.lineTo(4.8f, 16); p.lineTo(16, 4.8f); p.lineTo(19.2f, 8); p.lineTo(8, 19.2f); p.close();
        p.moveTo(13.5f, 7.3f); p.lineTo(16.7f, 10.5f);
        STROKE[EDIT] = p;

        // "i" in a ring.
        p = new Path();
        p.addCircle(12, 12, 9, Path.Direction.CW);
        p.moveTo(12, 11); p.lineTo(12, 16.5f);
        p.moveTo(12, 7.6f); p.lineTo(12, 7.7f);
        STROKE[INFO] = p;
    }

    private Glyphs() {}

    private static Path repeatPath() {
        Path p = new Path();
        p.moveTo(5, 12); p.lineTo(5, 9.5f); p.quadTo(5, 7, 7.5f, 7); p.lineTo(19, 7);
        p.moveTo(16, 4); p.lineTo(19, 7); p.lineTo(16, 10);
        p.moveTo(19, 12); p.lineTo(19, 14.5f); p.quadTo(19, 17, 16.5f, 17); p.lineTo(5, 17);
        p.moveTo(8, 14); p.lineTo(5, 17); p.lineTo(8, 20);
        return p;
    }

    /** Draws glyph centred at (cx, cy) with the given edge length in pixels. Main thread only. */
    static void draw(Canvas c, int glyph, float cx, float cy, float size, int color) {
        float s = size / 24f;
        c.save();
        c.translate(cx - size / 2f, cy - size / 2f);
        c.scale(s, s);
        if (FILL[glyph] != null) {
            FILL_PAINT.setColor(color);
            c.drawPath(FILL[glyph], FILL_PAINT);
        }
        if (STROKE[glyph] != null) {
            STROKE_PAINT.setColor(color);
            c.drawPath(STROKE[glyph], STROKE_PAINT);
        }
        if (glyph == REPEAT_ONE) {
            TEXT_PAINT.setColor(color);
            c.drawText("1", 12, 14.7f, TEXT_PAINT);
        }
        c.restore();
    }
}
