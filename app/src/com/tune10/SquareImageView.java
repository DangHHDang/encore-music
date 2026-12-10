package com.tune10;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ImageView;

/** Width follows height, so the album art fills the row height on the square screen. */
public class SquareImageView extends ImageView {
    public SquareImageView(Context c, AttributeSet a) {
        super(c, a);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int h = MeasureSpec.getSize(heightSpec);
        int maxW = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                ? h : Math.min(h, MeasureSpec.getSize(widthSpec) * 11 / 20);
        int size = Math.min(h, maxW);
        setMeasuredDimension(size, size);
    }
}
