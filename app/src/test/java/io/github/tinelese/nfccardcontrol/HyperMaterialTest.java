package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

import java.time.Duration;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class HyperMaterialTest {
    @Test
    public void attachesNativeMaterialAndClearsItWhenDisabled() throws Exception {
        int[] calls = {0, 0};
        HyperMaterial.testBackend(
                new HyperMaterial.Backend() {
                    public void enable(View view, int radius, boolean dark) {
                        assertTrue(radius > 0 && radius <= 400);
                        calls[0]++;
                    }

                    public void clear(View view) {
                        calls[1]++;
                    }
                });
        HyperMaterial.testSystemReader(
                Runnable::run,
                context -> new HyperMaterial.SystemState(true, 0));
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity a = life.get();
            Settings.Secure.putInt(a.getContentResolver(), "background_blur_enable", 1);
            FrameLayout frame = new FrameLayout(a);
            View surface = Ui.panel(a);
            frame.addView(surface);
            a.setContentView(frame);
            life.visible();
            HyperMaterial.refresh(surface);
            idle();
            assertTrue(calls[0] > 0);
            a.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("material", false).commit();
            HyperMaterial.refresh(surface);
            idle();
            assertTrue(calls[1] > 0);
            assertEquals(
                    1, Settings.Secure.getInt(a.getContentResolver(), "background_blur_enable", 0));
        } finally {
            HyperMaterial.testBackend(null);
        }
    }

    @Test
    public void unavailableOrRejectedNativeApiKeepsOpaqueReadableSurface() {
        HyperMaterial.testBackend(
                new HyperMaterial.Backend() {
                    public void enable(View v, int r, boolean d) throws Exception {
                        throw new IllegalStateException("rejected");
                    }

                    public void clear(View v) {}
                });
        HyperMaterial.testSystemReader(
                Runnable::run,
                context -> new HyperMaterial.SystemState(true, 0));
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity a = life.get();
            Settings.Secure.putInt(a.getContentResolver(), "background_blur_enable", 1);
            View panel = Ui.panel(a);
            var fallback = panel.getBackground();
            a.setContentView(panel);
            life.visible();
            HyperMaterial.refresh(panel);
            idle();
            assertSame(fallback, panel.getBackground());
            assertTrue(HyperMaterial.diagnostic(a).contains("调用失败"));
        } finally {
            HyperMaterial.testBackend(null);
        }
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(128));
    }

    @Test public void attachedMaterialUpdatesRadiusAfterDisplayDensityChanges() {
        java.util.List<Integer> radii = new java.util.ArrayList<>();
        HyperMaterial.testBackend(new HyperMaterial.Backend() {
            public void enable(View view, int radius, boolean dark) { radii.add(radius); }
            public void clear(View view) {}
        });
        HyperMaterial.testSystemReader(Runnable::run, context -> new HyperMaterial.SystemState(true, 0));
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            activity.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("material", true).commit();
            View panel = Ui.panel(activity); activity.setContentView(panel); life.visible(); idle();
            var metrics = activity.getResources().getDisplayMetrics();
            float density = metrics.density;
            try {
                int count = radii.size(); assertTrue(count > 0);
                metrics.density = density < 3 ? density + .5f : 1.5f;
                HyperMaterial.refresh(panel); idle();
                assertEquals(count + 1, radii.size());
                assertEquals(Math.min(400, Ui.dp(activity, 66)), (int) radii.get(radii.size() - 1));
                HyperMaterial.refresh(panel); idle(); assertEquals(count + 1, radii.size());
            } finally { metrics.density = density; }
        } finally { HyperMaterial.testBackend(null); }
    }
}
