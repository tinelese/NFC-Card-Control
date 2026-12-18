package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;

/** A small jade progress mark; schedules frames only while it is actually visible. */
final class ProgressRing extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean paused;

    void setPaused(boolean value) {
        if (paused == value) return;
        paused = value;
        if (!paused && isShown()) invalidate();
    }

    ProgressRing(Context c) {
        super(c);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setColor(Ui.palette(getContext()).accent());
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 2));
        paint.setStrokeCap(Paint.Cap.ROUND);
        float pad = Ui.dp(getContext(), 3);
        boolean animate = Ui.animations();
        float angle = animate ? (SystemClock.uptimeMillis() % 1000) * .36f : -90;
        canvas.drawArc(pad, pad, getWidth() - pad, getHeight() - pad, angle, 265, false, paint);
        if (!paused && animate && isShown() && getWindowVisibility() == VISIBLE)
            postInvalidateOnAnimation();
    }
}
