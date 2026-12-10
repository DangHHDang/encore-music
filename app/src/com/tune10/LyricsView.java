package com.tune10;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** Lyrics that follow the song: the current line is centred and highlighted. Tap a line to jump to it. */
public final class LyricsView extends View {
    interface Listener {
        void onSeekTo(long ms);
    }

    private static final long MANUAL_SCROLL_HOLD_MS = 3000;

    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final int touchSlop;
    private Lyrics lyrics;
    private String emptyTitle = "", emptyHint = "";
    private StaticLayout[] layouts;
    private float[] tops;
    private float contentHeight;
    private int layoutWidth = -1;
    private float layoutScale = -1;
    private int current = -1;
    private float scroll;
    private boolean scrollInitialized;
    private long manualUntil;
    private float downY, downScroll;
    private boolean dragging;
    private Listener listener;

    public LyricsView(Context c, AttributeSet a) {
        super(c, a);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setLyrics(Lyrics l) {
        lyrics = l;
        layouts = null;
        current = -1;
        scroll = 0;
        scrollInitialized = false;
        manualUntil = 0;
        invalidate();
    }

    void setEmpty(String title, String hint) {
        emptyTitle = title;
        emptyHint = hint;
        invalidate();
    }

    void setPosition(long ms) {
        if (lyrics == null || !lyrics.synced) return;
        int line = lyrics.lineAt(ms);
        if (line != current) {
            current = line;
            postInvalidateOnAnimation();
        }
    }

    private void ensureLayouts() {
        int w = getWidth() - Ui.dp(16);
        if (layouts != null && w == layoutWidth && layoutScale == Ui.textScale) return;
        layoutWidth = w;
        layoutScale = Ui.textScale;
        paint.setTextSize(Ui.dpf(18) * Ui.textScale);
        paint.setFakeBoldText(true);
        int n = lyrics.lines.length;
        layouts = new StaticLayout[n];
        tops = new float[n];
        float y = 0, gap = Ui.dpf(12);
        for (int i = 0; i < n; i++) {
            layouts[i] = new StaticLayout(lyrics.lines[i], paint, Math.max(1, w), Layout.Alignment.ALIGN_CENTER,
                    1.08f, 0, false);
            tops[i] = y;
            y += layouts[i].getHeight() + gap;
        }
        contentHeight = y;
    }

    /** Scroll that places the current line a little above the middle. */
    private float targetScroll() {
        if (!lyrics.synced || current < 0) return scrollInitialized ? scroll : -getHeight() * 0.3f;
        return tops[current] + layouts[current].getHeight() / 2f - getHeight() * 0.42f;
    }

    private float clampScroll(float s) {
        return Math.max(-getHeight() * 0.5f, Math.min(contentHeight - getHeight() * 0.5f, s));
    }

    @Override
    protected void onDraw(Canvas c) {
        if (lyrics == null) {
            drawEmpty(c);
            return;
        }
        ensureLayouts();
        float target = targetScroll();
        if (!scrollInitialized) {
            scroll = target;
            scrollInitialized = true;
        }
        boolean manual = SystemClock.uptimeMillis() < manualUntil;
        if (!manual && !dragging) {
            float diff = target - scroll;
            if (Math.abs(diff) > 0.5f) {
                scroll += diff * 0.16f;
                postInvalidateOnAnimation();
            } else {
                scroll = target;
            }
        } else if (!dragging) {
            postInvalidateDelayed(MANUAL_SCROLL_HOLD_MS / 3); // resume following once the hold ends
        }

        float left = Ui.dp(8);
        for (int i = 0; i < layouts.length; i++) {
            float y = tops[i] - scroll;
            if (y + layouts[i].getHeight() < 0) continue;
            if (y > getHeight()) break;
            boolean isCurrent = i == current;
            int color;
            if (!lyrics.synced) {
                color = Ui.text;
            } else if (isCurrent) {
                color = Ui.accent;
            } else {
                int distance = Math.abs(i - Math.max(current, 0));
                int alpha = Math.max(70, 210 - distance * 45);
                color = Ui.withAlpha(Ui.text2, alpha);
            }
            paint.setColor(color);
            c.save();
            c.translate(left, y);
            layouts[i].draw(c);
            c.restore();
        }
    }

    private void drawEmpty(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        Glyphs.draw(c, Glyphs.LYRICS, cx, cy - Ui.dpf(34), Ui.dpf(40), Ui.text3);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFakeBoldText(true);
        paint.setTextSize(Ui.dpf(15) * Ui.textScale);
        paint.setColor(Ui.text);
        c.drawText(emptyTitle, cx, cy + Ui.dpf(8), paint);
        paint.setTextAlign(Paint.Align.LEFT); // StaticLayout does its own centring
        paint.setFakeBoldText(false);
        paint.setTextSize(Ui.dpf(12) * Ui.textScale);
        paint.setColor(Ui.text2);
        StaticLayout hint = new StaticLayout(emptyHint, paint, Math.max(1, getWidth() - Ui.dp(32)),
                Layout.Alignment.ALIGN_CENTER, 1.1f, 0, false);
        c.save();
        c.translate(Ui.dp(16), cy + Ui.dpf(22));
        hint.draw(c);
        c.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (lyrics == null || layouts == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                downScroll = scroll;
                dragging = false;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && Math.abs(e.getY() - downY) > touchSlop) dragging = true;
                if (dragging) {
                    scroll = clampScroll(downScroll - (e.getY() - downY));
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (dragging) {
                    dragging = false;
                    manualUntil = SystemClock.uptimeMillis() + MANUAL_SCROLL_HOLD_MS;
                    invalidate();
                } else if (lyrics.synced && listener != null) {
                    int line = lineAtY(e.getY());
                    if (line >= 0) {
                        manualUntil = 0;
                        listener.onSeekTo(lyrics.times[line]);
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
        }
        return false;
    }

    private int lineAtY(float y) {
        float contentY = y + scroll;
        for (int i = 0; i < layouts.length; i++) {
            if (contentY >= tops[i] && contentY <= tops[i] + layouts[i].getHeight()) return i;
        }
        return -1;
    }
}
