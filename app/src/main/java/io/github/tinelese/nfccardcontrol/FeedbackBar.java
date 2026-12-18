package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** Anchored, non-modal feedback, independent of the scrolling page tree. */
final class FeedbackBar extends LinearLayout {
    private final ProgressRing progress;
    private final TextView label;
    private UiTasks state;
    private long revealId = -1;
    private boolean paused;
    private final Runnable reveal =
            () -> {
                revealId = -1;
                if (state != null) bind(state);
            };

    FeedbackBar(Context c) {
        super(c);
        setOrientation(HORIZONTAL);
        // A progress mark has no text baseline. Measure the weighted label only after its
        // available width is known, then center both complete child boxes vertically.
        setBaselineAligned(false);
        setGravity(Gravity.CENTER_VERTICAL);
        setBackground(Ui.surface(c, 20));
        HyperMaterial.bind(this, 20);
        setPadding(Ui.dp(c, 16), Ui.dp(c, 12), Ui.dp(c, 16), Ui.dp(c, 12));
        setElevation(Ui.dp(c, 6));
        progress = new ProgressRing(c);
        LayoutParams lp = new LayoutParams(Ui.dp(c, 20), Ui.dp(c, 20));
        lp.setMarginEnd(Ui.dp(c, 10));
        lp.gravity = Gravity.CENTER_VERTICAL;
        addView(progress, lp);
        label = Ui.text(c, "", 14);
        label.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        label.setPadding(0, 0, 0, 0);
        label.setMinimumHeight(0);
        label.setMinHeight(0);
        label.setMinLines(1);
        label.setMaxLines(Integer.MAX_VALUE);
        label.setEllipsize(null);
        label.setLineSpacing(Ui.dp(c, 2), 1);
        label.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        LayoutParams textLayout = new LayoutParams(0, -2, 1);
        textLayout.gravity = Gravity.CENTER_VERTICAL;
        addView(label, textLayout);
        setVisibility(GONE);
    }

    void setPaused(boolean pause) {
        if (paused == pause) return;
        paused = pause;
        if (pause) {
            cancelReveal();
            animate().cancel();
            setAlpha(1);
            setTranslationY(0);
            progress.setPaused(true);
        } else {
            progress.setPaused(false);
            if (state != null) bind(state);
        }
    }

    void bind(UiTasks state) {
        if (this.state != state) cancelReveal();
        this.state = state;
        if (paused) return;
        state.resumeExpired();
        if (!state.presentable()) {
            if (isAttachedToWindow() && state.visible() && state.pending) {
                if (revealId != state.feedbackId) {
                    cancelReveal();
                    revealId = state.feedbackId;
                    postDelayed(reveal, state.revealDelay());
                }
            } else cancelReveal();
            if (getVisibility() != GONE) {
                animate().cancel();
                setVisibility(GONE);
                setAlpha(1);
                setTranslationY(0);
            }
            return;
        }
        cancelReveal();
        boolean entering = getVisibility() != VISIBLE;
        setVisibility(VISIBLE);
        boolean textChanged = !TextUtils.equals(label.getText(), state.text);
        if (textChanged) {
            label.setText(state.text);
            setContentDescription(state.text);
        }
        int progressVisibility = state.pending ? VISIBLE : GONE;
        boolean progressChanged = progress.getVisibility() != progressVisibility;
        if (progressChanged)
            progress.setVisibility(progressVisibility);
        // TextView can replace same-height text without requesting layout. Its cached
        // measurements at the other width (with/without the ring) then describe the
        // previous message. Clear the label's cache before the parent measures again.
        if (textChanged || progressChanged || entering) label.requestLayout();
        if (entering && Ui.animations()) {
            animate().cancel();
            setAlpha(0);
            setTranslationY(Ui.dp(getContext(), 6));
            animate().alpha(1).translationY(0).setDuration(160).setInterpolator(Ui.EASE).start();
        }
    }

    private void cancelReveal() {
        if (revealId < 0) return;
        removeCallbacks(reveal);
        revealId = -1;
    }

    // This passive status surface must never capture a tap or scroll over page controls.
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        return false;
    }

    void adopt(FeedbackBar other) {
        HyperMaterial.adopt(this, other);
        label.setTextColor(other.label.getTextColors());
        progress.invalidate();
        if (other.state != null) bind(other.state);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (state != null) bind(state);
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelReveal();
        animate().cancel();
        setAlpha(1);
        setTranslationY(0);
        super.onDetachedFromWindow();
    }
}
