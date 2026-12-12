package com.tune10;

import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The sleep timer as a Encore Music card instead of Android's list dialog: presets as tiles, a live countdown while
 * a timer runs, and buttons to add 15 minutes or turn it off. Sized for the Classic's 360dp square screen.
 */
final class SleepTimerDialog {
    interface Callback {
        /** The timer changed; message says how (for a toast). */
        void onChanged(String message);
    }

    private static final int[] PRESETS = {15, 30, 45, 60, 90};
    private static final int END_OF_TRACK = -1;

    private final Context c;
    private final PlayerService svc;
    private final Callback cb;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Dialog dialog;
    private TextView status, countdown, countdownNote;
    private View activeBlock;
    private TextView endTile;
    private LinearLayout endTileBox;

    private SleepTimerDialog(Context c, PlayerService svc, Callback cb) {
        this.c = c;
        this.svc = svc;
        this.cb = cb;
    }

    static void show(Context c, PlayerService svc, Callback cb) {
        new SleepTimerDialog(c, svc, cb).open();
    }

    private void open() {
        View card = buildCard();
        refresh();
        dialog = CardUi.show(c, card);
        dialog.setOnDismissListener(d -> handler.removeCallbacksAndMessages(null));
        tick();
    }

    // ---- building ----

    private View buildCard() {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(18), Ui.dp(18), Ui.dp(18), Ui.dp(16));
        card.setBackground(CardUi.cardBackground());

        // Header: timer glyph in an accent disc, title, live status.
        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        IconView icon = new IconView(c, null);
        icon.glyph(Glyphs.TIMER).filled(true).scale(0.5f);
        icon.setClickable(false);
        icon.setFocusable(false);
        header.addView(icon, new LinearLayout.LayoutParams(Ui.dp(42), Ui.dp(42)));
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dp(12);
        header.addView(titles, tl);
        titles.addView(text(L.t("Hẹn giờ tắt nhạc", "Sleep timer"), 17, Ui.text, true));
        status = text("", 13, Ui.text2, false);
        titles.addView(status);
        card.addView(header);

        // Countdown, only while a timer runs.
        LinearLayout active = new LinearLayout(c);
        active.setOrientation(LinearLayout.VERTICAL);
        active.setGravity(Gravity.CENTER_HORIZONTAL);
        countdown = text("", 38, Ui.accent, true);
        countdown.setGravity(Gravity.CENTER);
        active.addView(countdown);
        countdownNote = text(L.t("Nhạc nhỏ dần rồi dừng", "Music fades out, then stops"), 12, Ui.text3, false);
        countdownNote.setGravity(Gravity.CENTER);
        active.addView(countdownNote);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        al.topMargin = Ui.dp(10);
        card.addView(active, al);
        activeBlock = active;

        // Preset tiles, two rows of three; the last is "end of this song".
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(c);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dp(62));
            ll.topMargin = Ui.dp(row == 0 ? 16 : 8);
            card.addView(line, ll);
            for (int col = 0; col < 3; col++) {
                int i = row * 3 + col;
                View tile = i < PRESETS.length ? presetTile(PRESETS[i]) : endTile();
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (col > 0) p.leftMargin = Ui.dp(8);
                line.addView(tile, p);
            }
        }

        // While running: add time, or turn it off.
        LinearLayout actions = new LinearLayout(c);
        actions.setTag("actions");
        LinearLayout.LayoutParams acl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(42));
        acl.topMargin = Ui.dp(12);
        card.addView(actions, acl);
        TextView more = button(L.t("+15 phút", "+15 min"), Ui.text, Ui.surface2);
        more.setOnClickListener(v -> {
            long left = svc.sleepRemaining();
            int minutes = (int) ((left + 59_999) / 60_000) + 15;
            set(minutes, L.t("Tắt nhạc sau ", "Stop music in") + minutes + L.t(" phút", " min"));
        });
        TextView off = button(L.t("Tắt hẹn giờ", "Timer off"), CardUi.DANGER, Ui.withAlpha(CardUi.DANGER, 0x22));
        off.setOnClickListener(v -> set(0, L.t("Đã tắt hẹn giờ", "Sleep timer off")));
        actions.addView(more, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        op.leftMargin = Ui.dp(8);
        actions.addView(off, op);
        return card;
    }

    private View presetTile(final int minutes) {
        LinearLayout tile = tileBox();
        tile.addView(text(String.valueOf(minutes), 21, Ui.text, true), centred());
        tile.addView(text(L.t("phút", "min"), 11, Ui.text2, false), centred());
        tile.setContentDescription(minutes + L.t(" phút", " min"));
        tile.setOnClickListener(v -> set(minutes, L.t("Tắt nhạc sau ", "Stop music in") + minutes + L.t(" phút", " min")));
        return tile;
    }

    private View endTile() {
        LinearLayout tile = tileBox();
        IconView note = CardUi.glyph(c, Glyphs.NOTE, 0.62f, 0);
        tile.addView(note, new LinearLayout.LayoutParams(Ui.dp(26), Ui.dp(26)));
        endTile = text(L.t("Hết bài", "Song end"), 11, Ui.text2, false);
        tile.addView(endTile, centred());
        tile.setContentDescription(L.t("Dừng khi hết bài đang phát", "Stop after the current song"));
        tile.setOnClickListener(v -> set(END_OF_TRACK, L.t("Dừng khi hết bài đang phát", "Stop after the current song")));
        endTileBox = tile;
        return tile;
    }

    private LinearLayout tileBox() {
        LinearLayout tile = new LinearLayout(c);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setBackground(CardUi.states(Ui.chipFill, Ui.dpf(16)));
        return tile;
    }

    /**
     * Layout for text in a tile: as wide as the text, so the tile's centring applies. Without it a vertical
     * LinearLayout stretches the text across the tile and it sits on the left (0.6.15).
     */
    private static LinearLayout.LayoutParams centred() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView button(String label, int color, int fill) {
        TextView b = text(label, 14, color, true);
        b.setGravity(Gravity.CENTER);
        b.setClickable(true);
        b.setFocusable(true);
        b.setBackground(CardUi.states(fill, Ui.dpf(21)));
        return b;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        return CardUi.text(c, s, sp, color, bold);
    }

    // ---- state ----

    private void set(int minutes, String message) {
        svc.setSleepTimer(minutes);
        cb.onChanged(message);
        dialog.dismiss();
    }

    /** Every 500 ms while the card shows. Checked here too: a destroyed activity drops its dialogs unannounced. */
    private void tick() {
        if (dialog == null || !dialog.isShowing()) return;
        refresh();
        handler.postDelayed(this::tick, 500);
    }

    /** Which of the three looks the card was last given: OFF, TIMED or AFTER_TRACK (-1 before the first). */
    private int shownMode = -1;
    private static final int OFF = 0, TIMED = 1, AFTER_TRACK = 2;

    private void refresh() {
        boolean afterTrack = svc.sleepsAfterTrack();
        long left = svc.sleepRemaining();
        int mode = afterTrack ? AFTER_TRACK : left > 0 ? TIMED : OFF;
        if (mode != shownMode) {
            // Layout and drawables change only with the mode; each tick below only updates text.
            shownMode = mode;
            boolean running = mode != OFF;
            activeBlock.setVisibility(running ? View.VISIBLE : View.GONE);
            View actions = ((View) activeBlock.getParent()).findViewWithTag("actions");
            if (actions != null) actions.setVisibility(running ? View.VISIBLE : View.GONE);
            if (mode == AFTER_TRACK) {
                status.setText(L.t("Dừng khi hết bài đang phát", "Stop after the current song"));
                countdown.setText(L.t("Hết bài này", "After this song"));
                countdown.setTextSize(26);
                countdownNote.setText(L.t("Nhạc dừng khi bài đang phát kết thúc", "Music stops when this song ends"));
            } else if (mode == TIMED) {
                countdown.setTextSize(38);
                countdownNote.setText(L.t("Nhạc nhỏ dần rồi dừng", "Music fades out, then stops"));
            } else {
                status.setText(L.t("Đang tắt · chọn thời gian", "Off · pick a time"));
            }
            // The end-of-song tile is lit while that mode is on.
            endTileBox.setBackground(afterTrack ? CardUi.rounded(Ui.accent, Ui.dpf(16), 0)
                    : CardUi.states(Ui.chipFill, Ui.dpf(16)));
            endTile.setTextColor(afterTrack ? Ui.onAccent : Ui.text2);
            ((IconView) endTileBox.getChildAt(0)).color(afterTrack ? Ui.onAccent : 0);
        }
        if (mode == TIMED) {
            setIfChanged(status, L.t("Tắt nhạc sau ", "Stop music in") + ((left + 59_999) / 60_000) + L.t(" phút", " min"));
            setIfChanged(countdown, Ui.time(left));
        }
    }

    private static void setIfChanged(TextView v, String s) {
        if (!s.contentEquals(v.getText())) v.setText(s);
    }
}
