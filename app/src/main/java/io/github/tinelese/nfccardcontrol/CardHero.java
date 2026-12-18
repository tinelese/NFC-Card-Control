package io.github.tinelese.nfccardcontrol;

import android.animation.*;
import android.content.Context;
import android.graphics.*;
import android.widget.LinearLayout;

/** Crossfade only the card surface after its displayed AID changes; never animate the page. */
final class CardHero extends LinearLayout {
    String aid;
    String artwork;
    private Bitmap previous;
    private float progress = 1;
    private ValueAnimator motion;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    CardHero(Context c, String aid) {
        super(c);
        this.aid = aid;
        artwork = CardAppearanceStore.coverIdentity(c, aid);
        setOrientation(VERTICAL);
    }

    void prepareChange(String next) {
        prepareChange(next, CardAppearanceStore.coverIdentity(getContext(), next));
    }

    void prepareChange(String next, String nextArtwork) {
        if (java.util.Objects.equals(aid, next) && java.util.Objects.equals(artwork, nextArtwork)) return;
        boolean animate =
                aid != null
                        && !aid.isEmpty()
                        && next != null
                        && !next.isEmpty()
                        && isAttachedToWindow()
                        && getWidth() > 0
                        && getHeight() > 0
                        && Ui.animations();
        aid = next;
        artwork = nextArtwork;
        finishMotion();
        if (!animate) return;
        try {
            previous = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
            super.draw(new Canvas(previous));
        } catch (IllegalArgumentException e) {
            previous = null;
            return;
        }
        progress = 0;
        motion = ValueAnimator.ofFloat(0, 1);
        motion.setDuration(240);
        motion.setInterpolator(Ui.EASE);
        motion.addUpdateListener(
                a -> {
                    progress = (float) a.getAnimatedValue();
                    invalidate();
                });
        motion.addListener(
                new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator a) {
                        release();
                    }
                });
        motion.start();
    }

    @Override
    public void draw(Canvas canvas) {
        super.draw(canvas);
        if (previous == null) return;
        paint.setAlpha(Math.round(255 * (1 - progress)));
        canvas.drawBitmap(previous, -Ui.dp(getContext(), 10) * progress, 0, paint);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (previous == null || progress >= 1) {
            super.dispatchDraw(canvas);
            return;
        }
        int save = canvas.save();
        try {
            canvas.translate(Ui.dp(getContext(), 10) * (1 - progress), 0);
            super.dispatchDraw(canvas);
        } finally { canvas.restoreToCount(save); }
    }

    private void release() {
        if (previous != null) {
            previous.recycle();
            previous = null;
        }
        progress = 1;
        invalidate();
    }

    private void finishMotion() {
        if (motion != null) {
            motion.cancel();
            motion = null;
        }
        release();
    }

    @Override
    protected void onDetachedFromWindow() {
        finishMotion();
        super.onDetachedFromWindow();
    }

    boolean transitioning() {
        return previous != null;
    }
}
