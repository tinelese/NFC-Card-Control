package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.view.*;

/** Two aligned columns, or one at large font/display scales; no clipped chips. */
final class SignalGrid extends ViewGroup {
    private int columns;

    SignalGrid(Context c) {
        super(c);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), gap = Ui.dp(getContext(), 8);
        columns = width >= Ui.dp(getContext(),280*Math.max(1,getResources().getConfiguration().fontScale)) ? 2 : 1;
        int cell = (width - gap * (columns - 1)) / columns, height = 0, row = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            child.measure(
                    MeasureSpec.makeMeasureSpec(Math.max(1, cell), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            row = Math.max(row, child.getMeasuredHeight());
            if (i % columns == columns - 1 || i == getChildCount() - 1) {
                height += row + (i >= columns ? gap : 0);
                row = 0;
            }
        }
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(height, heightSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int gap = Ui.dp(getContext(), 8), y = 0;
        for (int start = 0; start < getChildCount(); start += columns) {
            int row = 0;
            for (int i = start; i < Math.min(start + columns, getChildCount()); i++)
                row = Math.max(row, getChildAt(i).getMeasuredHeight());
            for (int i = start; i < Math.min(start + columns, getChildCount()); i++) {
                View child = getChildAt(i);
                int x = (i - start) * (child.getMeasuredWidth() + gap);
                child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
            }
            y += row + gap;
        }
    }

    @Override
    protected LayoutParams generateDefaultLayoutParams() {
        return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    }
}
