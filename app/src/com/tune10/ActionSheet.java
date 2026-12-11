package com.tune10;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;

/**
 * A Encore Music card listing actions, for long-presses in the lists: a header with the item's art, title and
 * subtitle, then one row per action with its glyph. Destructive actions are red. Long lists scroll, since the
 * Classic's screen is only 360dp tall.
 */
final class ActionSheet {
    private static final class Item {
        final int glyph;
        final String label;
        final boolean danger;
        final float rotation;
        final Runnable run;

        Item(int glyph, String label, boolean danger, float rotation, Runnable run) {
            this.glyph = glyph;
            this.label = label;
            this.danger = danger;
            this.rotation = rotation;
            this.run = run;
        }
    }

    private final Context c;
    private final ArrayList<Item> items = new ArrayList<>();
    private String title, subtitle;
    private Track artTrack;
    private Drawable placeholder;

    ActionSheet(Context c) {
        this.c = c;
    }

    /** artTrack: whose art to show (null for none); placeholder: shown until it loads, or instead. */
    ActionSheet header(String title, String subtitle, Track artTrack, Drawable placeholder) {
        this.title = title;
        this.subtitle = subtitle;
        this.artTrack = artTrack;
        this.placeholder = placeholder;
        return this;
    }

    ActionSheet add(int glyph, String label, Runnable run) {
        items.add(new Item(glyph, label, false, 0, run));
        return this;
    }

    /** The glyph turned by rotation degrees (a chevron pointing up, say). */
    ActionSheet add(int glyph, float rotation, String label, Runnable run) {
        items.add(new Item(glyph, label, false, rotation, run));
        return this;
    }

    ActionSheet addDanger(int glyph, String label, Runnable run) {
        items.add(new Item(glyph, label, true, 0, run));
        return this;
    }

    void show() {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(10), Ui.dp(14), Ui.dp(10), Ui.dp(10));
        card.setBackground(CardUi.cardBackground());

        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(8), 0, Ui.dp(8), Ui.dp(10));
        int artSize = Ui.dp(48);
        ImageView art = new ImageView(c);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        header.addView(art, new LinearLayout.LayoutParams(artSize, artSize));
        if (artTrack != null) {
            ArtCache.get().loadTrack(art, artTrack, artSize, Ui.dpf(10), placeholder);
        } else {
            art.setImageDrawable(placeholder);
        }
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dp(12);
        header.addView(titles, tl);
        titles.addView(CardUi.text(c, title, 16, Ui.text, true));
        if (subtitle != null && !subtitle.isEmpty()) titles.addView(CardUi.text(c, subtitle, 13, Ui.text2, false));
        card.addView(header);

        View divider = new View(c);
        divider.setBackgroundColor(Ui.track);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        dl.leftMargin = dl.rightMargin = Ui.dp(8);
        dl.bottomMargin = Ui.dp(4);
        card.addView(divider, dl);

        LinearLayout list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        final Dialog[] dialog = new Dialog[1];
        for (final Item item : items) {
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(10), 0, Ui.dp(10), 0);
            row.setClickable(true);
            row.setFocusable(true);
            row.setBackground(CardUi.states(0, Ui.dpf(12)));
            row.setContentDescription(item.label);
            int color = item.danger ? CardUi.DANGER : Ui.text2;
            IconView icon = CardUi.glyph(c, item.glyph, 0.8f, color);
            icon.setRotation(item.rotation);
            row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(26), Ui.dp(26)));
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ll.leftMargin = Ui.dp(14);
            row.addView(CardUi.text(c, item.label, 15, item.danger ? CardUi.DANGER : Ui.text, false), ll);
            // Close first, so an action that opens another popup shows it on top.
            row.setOnClickListener(v -> {
                if (dialog[0] != null) dialog[0].dismiss();
                item.run.run();
            });
            list.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(46)));
        }
        // The rows scroll beneath the header (with the card's padding and the dialog's margins: 140dp).
        ScrollView scroll = new CardUi.CappedScrollView(c, 140);
        scroll.addView(list);
        card.addView(scroll);
        dialog[0] = CardUi.show(c, card);
    }
}
