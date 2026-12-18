package io.github.tinelese.nfccardcontrol;

import android.animation.*;
import android.content.Context;
import android.widget.LinearLayout;

/** Retains the surrounding page while revealing only inline details. */
final class ExpansionLayout extends LinearLayout {
    boolean expanded;
    long storeEpoch;
    private float reveal;
    private ValueAnimator motion;
    private boolean revealOnly, releaseAfterCollapse;
    private int lastWidthSpec, lastHeightSpec, fullWidth, fullHeight = -1;

    ExpansionLayout(Context c, boolean expanded) {
        super(c);
        setOrientation(VERTICAL);
        this.expanded = expanded;
        reveal = expanded ? 1 : 0;
        setClipChildren(true);
        setImportantForAccessibility(
                expanded
                        ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    void expand(boolean next) {
        if (next == expanded) return;
        expanded = next;
        releaseAfterCollapse = false;
        if (motion != null) motion.cancel();
        setImportantForAccessibility(
                next
                        ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (!isAttachedToWindow() || !Ui.animations()) {
            reveal = next ? 1 : 0;
            requestLayout();
            return;
        }
        motion = ValueAnimator.ofFloat(reveal, next ? 1 : 0);
        motion.setDuration(220);
        motion.setInterpolator(Ui.EASE);
        motion.addUpdateListener(
                a -> {
                    reveal = (float) a.getAnimatedValue();
                    revealOnly = true;
                    super.requestLayout();
                });
        motion.start();
    }

    /** Keep the visible part of the outgoing content until the last collapse frame. */
    boolean deferEmptyContent() {
        if (expanded || motion == null || !motion.isStarted() || getChildCount() == 0) return false;
        if (!releaseAfterCollapse) {
            releaseAfterCollapse = true;
            motion.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    if (releaseAfterCollapse && !expanded && animation == motion) {
                        releaseAfterCollapse = false;
                        removeAllViews();
                    }
                }
            });
        }
        return true;
    }

    @Override public void requestLayout() {
        revealOnly = false;
        fullHeight = -1;
        super.requestLayout();
    }

    @Override
    protected void onMeasure(int w, int h) {
        boolean reuse = revealOnly && fullHeight >= 0 && w == lastWidthSpec && h == lastHeightSpec;
        // A child may have requested layout after the animator already dirtied this parent.
        for (int i = 0; reuse && i < getChildCount(); i++)
            reuse = !getChildAt(i).isLayoutRequested();
        revealOnly = false;
        if (!reuse) {
            super.onMeasure(w, h);
            fullWidth = getMeasuredWidth();
            fullHeight = getMeasuredHeight();
            lastWidthSpec = w;
            lastHeightSpec = h;
        }
        setMeasuredDimension(fullWidth, Math.round(fullHeight * reveal));
    }

    @Override
    protected void onDetachedFromWindow() {
        if (motion != null) motion.cancel();
        reveal = expanded ? 1 : 0;
        super.onDetachedFromWindow();
    }
}
