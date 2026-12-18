package io.github.tinelese.nfccardcontrol;

import android.app.Activity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.window.SplashScreenView;

/** A short, interruptible content arrival; the platform still owns the starting window. */
final class LaunchMotion implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private final View content;
    private boolean finished;

    static void prepareWindow(Activity activity) {
        activity.setTheme(Ui.dark(activity) ? R.style.MainLaunchThemeDark : R.style.MainLaunchThemeLight);
        // The launcher/system owns window expansion. Do not add the app's page-slide animation.
        activity.getWindow().setWindowAnimations(android.R.style.Animation_Activity);
        // Release the system cover immediately. No extra page or minimum splash duration.
        activity.getSplashScreen().setOnExitAnimationListener(SplashScreenView::remove);
        int theme = switch (Ui.theme(activity)) {
            case "light" -> R.style.MainLaunchThemeLight;
            case "dark" -> R.style.MainLaunchThemeDark;
            default -> R.style.MainLaunchTheme;
        };
        // Persist a stable theme name for subsequent cold starts, including forced day/night.
        activity.getSplashScreen().setSplashScreenTheme(theme);
    }

    LaunchMotion(View content, boolean firstLaunch) {
        this.content = content;
        if (!firstLaunch || !Ui.animations()) {
            finished = true;
            return;
        }
        // Keep the real controls visible and usable from their very first frame.
        content.setAlpha(.90f);
        content.setTranslationY(Ui.dp(content.getContext(), 8));
        content.addOnAttachStateChangeListener(this);
        content.getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override public boolean onPreDraw() {
        removePreDraw();
        if (!finished && Ui.animations()) {
            content.animate()
                    .alpha(1)
                    .translationY(0)
                    .setDuration(240)
                    .setInterpolator(Ui.EASE)
                    .withEndAction(this::finish)
                    .start();
        } else finish();
        // Never hold the first draw, even when data or platform splash callbacks are late.
        return true;
    }

    void finish() {
        if (finished) return;
        finished = true;
        removePreDraw();
        content.removeOnAttachStateChangeListener(this);
        content.animate().cancel();
        content.setAlpha(1);
        content.setTranslationY(0);
    }

    private void removePreDraw() {
        ViewTreeObserver observer = content.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
    }

    @Override public void onViewAttachedToWindow(View view) {}

    @Override public void onViewDetachedFromWindow(View view) {
        finish();
    }
}
