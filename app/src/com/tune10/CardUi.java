package com.tune10;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Shared look of Encore Music's own popups (sleep timer, song menu): a rounded card that pops in over a dim. */
final class CardUi {
    static final int CARD_WIDTH_DP = 316; // fits the Classic's 360dp square screen with a margin
    static final float CARD_RADIUS_DP = 22;
    static final int DANGER = 0xFFFF5D5D;

    private CardUi() {}

    /** Shows the card in a dialog of its own and pops it in. */
    static Dialog show(Context c, View card) {
        Dialog d = new Dialog(c);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout frame = new FrameLayout(c);
        frame.setPadding(Ui.dp(12), Ui.dp(12), Ui.dp(12), Ui.dp(12));
        frame.addView(card, new FrameLayout.LayoutParams(Ui.dp(CARD_WIDTH_DP), ViewGroup.LayoutParams.WRAP_CONTENT));
        d.setContentView(frame);
        Window w = d.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(0));
        d.show();
        card.setAlpha(0f);
        card.setScaleX(0.9f);
        card.setScaleY(0.9f);
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
                .setInterpolator(new OvershootInterpolator(1.1f)).start();
        return d;
    }

    static Drawable cardBackground() {
        return rounded(Ui.surface, Ui.dpf(CARD_RADIUS_DP), 0);
    }

    static GradientDrawable rounded(int fill, float radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        if (stroke != 0) d.setStroke(Ui.dp(2), stroke);
        return d;
    }

    /** Fill at rest, darker when pressed, a ring when trackpad-focused. */
    static Drawable states(int fill, float radius) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_pressed}, rounded(Ui.pressFill, radius, 0));
        s.addState(new int[] {android.R.attr.state_focused}, rounded(fill == 0 ? Ui.focusFill : fill, radius,
                fill == 0 ? 0 : Ui.ring));
        s.addState(new int[0], rounded(fill, radius, 0));
        return s;
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** Wrapping text, for titles and messages that may run long. */
    static TextView wrapping(Context c, String s, float sp, int color, boolean bold, int maxLines) {
        TextView t = text(c, s, sp, color, bold);
        t.setSingleLine(false);
        t.setMaxLines(maxLines);
        return t;
    }

    /**
     * A text field in the card's style: a rounded well that rings in the accent colour while typing.
     * Single line; Enter is handled by whoever adds it (CardDialog moves on or confirms).
     */
    static EditText field(Context c, String value, String hint) {
        EditText e = new EditText(c);
        e.setSingleLine(true);
        e.setText(value == null ? "" : value);
        e.setHint(hint);
        e.setTextSize(15);
        e.setTextColor(Ui.text);
        e.setHintTextColor(Ui.text3);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, rounded(Ui.surface2, Ui.dpf(12), Ui.accent));
        s.addState(new int[0], rounded(Ui.surface2, Ui.dpf(12), 0));
        e.setBackground(s);
        e.setPadding(Ui.dp(12), Ui.dp(9), Ui.dp(12), Ui.dp(9));
        e.setSelection(e.length());
        return e;
    }

    /** A pill button: secondary (surface fill), primary (accent) or danger (red tint). */
    static TextView button(Context c, String label, int kind) {
        int color = kind == PRIMARY ? Ui.onAccent : kind == DANGER_BUTTON ? DANGER : Ui.text;
        int fill = kind == PRIMARY ? Ui.accent : kind == DANGER_BUTTON ? Ui.withAlpha(DANGER, 0x22) : Ui.surface2;
        TextView b = text(c, label, 14, color, true);
        b.setGravity(android.view.Gravity.CENTER);
        b.setClickable(true);
        b.setFocusable(true);
        b.setBackground(states(fill, Ui.dpf(21)));
        return b;
    }

    static final int SECONDARY = 0, PRIMARY = 1, DANGER_BUTTON = 2;

    /** Never taller than the screen leaves room for beside reserveDp of header and buttons: it scrolls instead. */
    static final class CappedScrollView extends ScrollView {
        private final int reserveDp;

        CappedScrollView(Context c, int reserveDp) {
            super(c);
            this.reserveDp = reserveDp;
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(View.OVER_SCROLL_NEVER);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int screen = getResources().getDisplayMetrics().heightPixels;
            int cap = screen - Ui.dp(reserveDp);
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(Math.max(Ui.dp(120), cap), MeasureSpec.AT_MOST));
        }
    }

    /** A glyph that only decorates: the row or tile around it takes the touch. */
    static IconView glyph(Context c, int glyph, float scale, int color) {
        IconView v = new IconView(c, null);
        v.glyph(glyph).scale(scale).color(color);
        v.setClickable(false);
        v.setFocusable(false);
        return v;
    }
}
