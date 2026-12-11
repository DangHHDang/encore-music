package com.tune10;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;

/**
 * Encore Music's own replacement for Android's AlertDialog, in the sleep timer's style: a glyph in a disc, a title
 * (and a status line under it), a message, text fields or a progress bar, and pill buttons. Built up, then
 * shown; the message, status and progress can change while it is open.
 */
final class CardDialog {
    private static final class Button {
        final String label;
        final int kind;
        final Runnable run;

        Button(String label, int kind, Runnable run) {
            this.label = label;
            this.kind = kind;
            this.run = run;
        }
    }

    private final Context c;
    private int glyph = -1;
    private boolean dangerGlyph;
    private String title, subtitle, message;
    private final ArrayList<View> body = new ArrayList<>();
    private final ArrayList<EditText> fields = new ArrayList<>();
    private final ArrayList<Button> buttons = new ArrayList<>();
    private boolean cancelable = true;
    private Runnable onDismiss;

    private Dialog dialog;
    private TextView subtitleView, messageView;
    private TextView primaryView;

    CardDialog(Context c) {
        this.c = c;
    }

    CardDialog icon(int glyph) {
        this.glyph = glyph;
        return this;
    }

    /** The glyph in red, for something that cannot be undone. */
    CardDialog dangerIcon(int glyph) {
        this.glyph = glyph;
        dangerGlyph = true;
        return this;
    }

    CardDialog title(String s) {
        title = s;
        return this;
    }

    /** A line under the title: what is happening now. */
    CardDialog subtitle(String s) {
        subtitle = s;
        return this;
    }

    CardDialog message(String s) {
        message = s;
        return this;
    }

    /** Adds a labelled text field and returns it. Enter moves to the next field, or confirms from the last. */
    EditText field(String label, String value, String hint) {
        final EditText e = CardUi.field(c, value, hint);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        if (label != null) {
            TextView l = CardUi.text(c, label, 12, Ui.text3, true);
            LinearLayout.LayoutParams lp = wrap();
            lp.leftMargin = Ui.dp(4);
            lp.bottomMargin = Ui.dp(4);
            box.addView(l, lp);
        }
        box.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(44)));
        final int index = fields.size();
        e.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
            if (enter && event.getAction() != KeyEvent.ACTION_DOWN) return true; // the key-up of the same press
            if (!enter && actionId != EditorInfo.IME_ACTION_DONE && actionId != EditorInfo.IME_ACTION_NEXT) {
                return false;
            }
            if (index + 1 < fields.size()) fields.get(index + 1).requestFocus();
            else if (primaryView != null) primaryView.performClick();
            return true;
        });
        fields.add(e);
        body.add(box);
        return e;
    }

    /** Any other content, under the message. */
    CardDialog view(View v) {
        body.add(v);
        return this;
    }

    /** Adds a progress bar under the message and returns it. */
    Progress progress() {
        Progress p = new Progress(c);
        body.add(p);
        return p;
    }

    /** A button that only closes. */
    CardDialog cancel(String label) {
        return button(label, null);
    }

    CardDialog button(String label, Runnable run) {
        buttons.add(new Button(label, CardUi.SECONDARY, run));
        return this;
    }

    /** The main choice, in the accent colour; Enter in the last text field presses it. */
    CardDialog primary(String label, Runnable run) {
        buttons.add(new Button(label, CardUi.PRIMARY, run));
        return this;
    }

    /** The main choice when it destroys something: red. */
    CardDialog danger(String label, Runnable run) {
        buttons.add(new Button(label, CardUi.DANGER_BUTTON, run));
        return this;
    }

    /** Whether Back or a tap outside closes it (default yes). */
    CardDialog cancelable(boolean on) {
        cancelable = on;
        return this;
    }

    CardDialog onDismiss(Runnable r) {
        onDismiss = r;
        return this;
    }

    CardDialog show() {
        View card = build();
        dialog = CardUi.show(c, card);
        dialog.setCancelable(cancelable);
        dialog.setCanceledOnTouchOutside(cancelable);
        if (onDismiss != null) dialog.setOnDismissListener(d -> onDismiss.run());
        if (!fields.isEmpty()) {
            EditText first = fields.get(0);
            first.requestFocus(); // cursor at the end: "169.254." is completed, a name is edited
            if (dialog.getWindow() != null) {
                dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
        } else if (primaryView != null) {
            primaryView.requestFocus(); // trackpad and Enter land on the main choice
        }
        return this;
    }

    void setSubtitle(String s) {
        subtitle = s;
        if (subtitleView != null) {
            subtitleView.setText(s);
            subtitleView.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    void setMessage(String s) {
        message = s;
        if (messageView != null) {
            messageView.setText(s);
            messageView.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    void dismiss() {
        if (isShowing()) dialog.dismiss();
    }

    // ---- building ----

    private View build() {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(18), Ui.dp(18), Ui.dp(18), Ui.dp(16));
        card.setBackground(CardUi.cardBackground());

        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (glyph >= 0) {
            int tint = dangerGlyph ? CardUi.DANGER : Ui.accent;
            IconView icon = CardUi.glyph(c, glyph, 0.5f, dangerGlyph ? CardUi.DANGER : Ui.onAccent);
            icon.setBackground(CardUi.rounded(dangerGlyph ? Ui.withAlpha(tint, 0x26) : tint, Ui.dpf(21), 0));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.dp(42), Ui.dp(42));
            ip.rightMargin = Ui.dp(12);
            header.addView(icon, ip);
        }
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titles.addView(CardUi.wrapping(c, title == null ? "" : title, 17, Ui.text, true, 3));
        subtitleView = CardUi.text(c, "", 13, Ui.text2, false);
        titles.addView(subtitleView);
        setSubtitle(subtitle);
        card.addView(header);

        // Message, fields and the rest scroll if the screen is too short for them (the Classic's is 360dp).
        LinearLayout content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        messageView = CardUi.wrapping(c, "", 14, Ui.text2, false, 8);
        messageView.setLineSpacing(Ui.dpf(2), 1f);
        content.addView(messageView, match());
        setMessage(message);
        for (int i = 0; i < body.size(); i++) {
            LinearLayout.LayoutParams p = match();
            p.topMargin = Ui.dp(i == 0 && (message == null || message.isEmpty()) ? 2 : 12);
            content.addView(body.get(i), p);
        }
        boolean hasContent = (message != null && !message.isEmpty()) || !body.isEmpty();
        if (hasContent) {
            CardUi.CappedScrollView scroll = new CardUi.CappedScrollView(c, 170);
            scroll.addView(content);
            LinearLayout.LayoutParams sp = match();
            sp.topMargin = Ui.dp(14);
            card.addView(scroll, sp);
        }

        if (!buttons.isEmpty()) {
            LinearLayout row = new LinearLayout(c);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(42));
            rp.topMargin = Ui.dp(18);
            card.addView(row, rp);
            for (int i = 0; i < buttons.size(); i++) {
                final Button b = buttons.get(i);
                TextView v = CardUi.button(c, b.label, b.kind);
                // The action first, then close: a caller's onDismiss can see what was chosen.
                v.setOnClickListener(x -> {
                    if (b.run != null) b.run.run();
                    dismiss();
                });
                if (b.kind != CardUi.SECONDARY) primaryView = v;
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (i > 0) p.leftMargin = Ui.dp(8);
                row.addView(v, p);
            }
        }
        return card;
    }

    private static LinearLayout.LayoutParams match() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /**
     * A thin rounded bar in the accent colour. Indeterminate (a segment sweeping across) until the first
     * fraction is set; after that the fill eases to each new value.
     */
    static final class Progress extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float target = -1f, shown;
        private final long born = SystemClock.uptimeMillis();

        Progress(Context c) {
            super(c);
        }

        /** 0..1; a negative value goes back to sweeping. */
        void setFraction(float f) {
            target = f < 0 ? -1f : Math.max(0f, Math.min(1f, f));
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), Ui.dp(6));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), rad = h / 2f;
            paint.setColor(Ui.progressTrack);
            r.set(0, 0, w, h);
            canvas.drawRoundRect(r, rad, rad, paint);
            paint.setColor(Ui.accent);
            if (target < 0) {
                // A third of the bar, sweeping back and forth every 1.6 s.
                float t = ((SystemClock.uptimeMillis() - born) % 1600) / 1600f;
                float x = (float) (0.5 - 0.5 * Math.cos(t * 2 * Math.PI));
                float seg = w * 0.33f;
                r.set(x * (w - seg), 0, x * (w - seg) + seg, h);
                canvas.drawRoundRect(r, rad, rad, paint);
                postInvalidateOnAnimation();
                return;
            }
            shown += (target - shown) * 0.2f;
            if (Math.abs(target - shown) < 0.002f) shown = target;
            r.set(0, 0, Math.max(h, w * shown), h);
            canvas.drawRoundRect(r, rad, rad, paint);
            if (shown != target) postInvalidateOnAnimation();
        }
    }
}
