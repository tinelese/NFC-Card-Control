package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.animation.ValueAnimator;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.concurrent.Executor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class StartupMotion0930Test {
    private ProbeApp app;
    private ProbeController original;
    private Field controllerField;

    @Before public void setup() throws Exception {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        durationScale(1);
        app = (ProbeApp) RuntimeEnvironment.getApplication();
        app.getSharedPreferences(Ui.PREFS, 0).edit()
                .putString("theme", "light").putBoolean("material", false).commit();
        original = app.controller();
        Executor parked = ignored -> {};
        controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        controllerField.set(app, new ProbeController(app, parked, parked, parked, parked,
                parked, parked, parked, parked));
    }

    @After public void cleanup() throws Exception {
        durationScale(1);
        controllerField.set(app, original);
    }

    private static void durationScale(float scale) throws Exception {
        // The Android framework test hook updates the same scale read by areAnimatorsEnabled().
        var method = ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class);
        method.setAccessible(true);
        method.invoke(null, scale);
    }

    private static ViewGroup backdrop(MainActivity activity) {
        return (ViewGroup) ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0);
    }

    private static View content(MainActivity activity) { return backdrop(activity).getChildAt(0); }

    private static void frames(int count) {
        for (int i = 0; i < count; i++)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }

    private static void settled(View view) {
        assertEquals(1f, view.getAlpha(), 0f);
        assertEquals(0f, view.getTranslationY(), 0f);
    }

    @Test public void firstFrameIsNeverHeldAndOnlyContentMoves() {
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            MainActivity activity = life.get();
            View body = content(activity);
            assertEquals(android.R.style.Animation_Activity,
                    activity.getWindow().getAttributes().windowAnimations);
            assertTrue("The initial controls are visible", body.getAlpha() > 0);
            assertTrue(body.getAlpha() < 1);
            assertTrue(body.getTranslationY() > 0);
            settled(backdrop(activity));
            assertFalse("Startup must not cancel the first draw", body.getViewTreeObserver().dispatchOnPreDraw());
            life.start().resume().visible();
            frames(20);
            settled(body);
            assertFalse(body.getViewTreeObserver().dispatchOnPreDraw());
            frames(2);
            settled(body);
        }
    }

    @Test public void navigationOrBackgroundingSettlesMotionAndResumeDoesNotReplay() {
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            MainActivity activity = life.get();
            frames(2);
            activity.navigate("settings", false);
            settled(content(activity));
            life.pause().stop();
            settled(content(activity));
            life.start().resume();
            frames(2);
            settled(content(activity));
        }
        try (var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible()) {
            frames(2);
            life.pause().stop();
            settled(content(life.get()));
            life.start().resume();
            frames(2);
            settled(content(life.get()));
        }
    }

    @Test public void restoredOrDisabledMotionShowsCompleteContentImmediately() throws Exception {
        try (var life = Robolectric.buildActivity(MainActivity.class).create(new Bundle())) {
            settled(content(life.get()));
            life.start().resume().visible();
            frames(2);
            settled(content(life.get()));
        }
        durationScale(0);
        assertFalse(Ui.animations());
        try (var life = Robolectric.buildActivity(MainActivity.class).create()) {
            settled(content(life.get()));
            life.start().resume().visible();
            frames(2);
            settled(content(life.get()));
        }
    }
}
