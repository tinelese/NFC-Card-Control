package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowChoreographer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class MaterialResponsiveness081Test {
    private final Queue worker = new Queue();
    private final Recording backend = new Recording();
    private final AtomicInteger reads = new AtomicInteger();
    private final AtomicReference<HyperMaterial.SystemState> system =
            new AtomicReference<>(new HyperMaterial.SystemState(true, 0));

    @Before
    public void controlFrames() {
        // A paused Looper does not itself stop Robolectric's vsync from advancing the clock.
        // Click motion and native background changes both schedule frames in these tests.
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
    }

    private void install() {
        HyperMaterial.testBackend(backend);
        HyperMaterial.testSystemReader(
                worker,
                context -> {
                    assertNotSame(Looper.getMainLooper(), Looper.myLooper());
                    reads.incrementAndGet();
                    return system.get();
                });
    }

    @After
    public void reset() {
        HyperMaterial.testBackend(null);
    }

    @Test
    public void pendingSettingsReadLeavesControlsUsableAndAppliesSurfacesAcrossFrames()
            throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            LinearLayout content = Ui.column(activity);
            ArrayList<View> surfaces = new ArrayList<>();
            for (int i = 0; i < 18; i++) {
                View panel = Ui.panel(activity);
                surfaces.add(panel);
                content.addView(panel);
            }
            int[] taps = {0};
            Button button = Ui.button(activity, "独立操作", () -> taps[0]++);
            content.addView(button);
            var fallback = surfaces.get(0).getBackground();
            activity.setContentView(content);
            visible(life);
            idle(80);
            assertEquals(1, worker.jobs.size());
            assertEquals(0, reads.get());
            assertEquals(0, backend.enables());
            assertSame(fallback, surfaces.get(0).getBackground());
            button.performClick();
            assertEquals(1, taps[0]);
            assertTrue(HyperMaterial.diagnostic(activity).contains("待读取"));
            assertEquals(0, reads.get());

            worker.runNext();
            idle(0);
            assertEquals(0, backend.enables());
            int[] delivered = {0};
            new Handler(Looper.getMainLooper()).post(() -> delivered[0]++);
            // Vsync/traversal phase may defer the first batch; it must start within three
            // controlled frames and finish all surfaces within the 160 ms budget.
            for (int frame = 0; frame < 10; frame++) {
                int previous = backend.enables();
                idle(16);
                assertTrue("A material batch exceeded six views", backend.enables() - previous <= 6);
                if (frame == 0) assertEquals(1, delivered[0]);
                if (frame == 2)
                    assertTrue("Material did not start within three frames", backend.enables() > 0);
            }
            assertEquals(18, backend.enables());
            for (View surface : surfaces)
                assertEquals(1, backend.enabled.getOrDefault(surface, 0).intValue());
            assertEquals(1, reads.get());
        }
    }

    @Test
    public void dataRebindingKeepsNativeSurfaceAndDoesNotReadSettingsAgain() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            View panel = Ui.panel(activity);
            activity.setContentView(panel);
            visible(life);
            worker.runNext();
            idle(64);
            var material = panel.getBackground();
            int padding = panel.getPaddingLeft();
            for (int i = 0; i < 100; i++) {
                assertTrue(HyperMaterial.adopt(panel, Ui.panel(activity)));
                HyperMaterial.refresh(panel);
            }
            activity.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("details", true).commit();
            idle(64);
            assertEquals(1, backend.enables());
            assertEquals(0, backend.clears());
            assertSame(material, panel.getBackground());
            assertEquals(padding, panel.getPaddingLeft());
            assertEquals(1, reads.get());
            assertTrue(worker.jobs.isEmpty());

            HyperMaterial.bind(panel, 24);
            idle(64);
            assertEquals(1, backend.enables());
            assertNotSame(material, panel.getBackground());
            assertEquals(padding, panel.getPaddingLeft());

            var nativeAfterRadius = panel.getBackground();
            var latestFallback = Ui.surface(activity, 24);
            HyperMaterial.surface(panel, latestFallback);
            idle(64);
            assertSame(nativeAfterRadius, panel.getBackground());
            assertEquals(1, backend.enables());
            activity.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("material", false).commit();
            idle(64);
            assertSame(latestFallback, panel.getBackground());
            assertEquals(padding, panel.getPaddingLeft());
            assertEquals(1, backend.clears());
        }
    }

    @Test
    public void appearanceBurstsApplyOnlyTheFinalChoiceAndPreserveBannerArt() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            View banner = Ui.banner(activity, "layers", "高级材质", "", null);
            activity.setContentView(banner);
            visible(life);
            worker.runNext();
            idle(64);
            var preferences = activity.getSharedPreferences(Ui.PREFS, 0);
            for (boolean value : new boolean[] {false, true, false, true, false})
                preferences.edit().putBoolean("material", value).commit();
            idle(64);
            assertEquals(1, backend.enables());
            assertEquals(1, backend.clears());
            assertTrue(banner.getBackground() instanceof Ui.BannerSurface);
            assertFalse(((Ui.BannerSurface) banner.getBackground()).nativeLayer);

            preferences.edit().putBoolean("material", true).commit();
            preferences.edit().putBoolean("material", false).commit();
            idle(64);
            assertEquals(1, backend.enables());
            assertEquals(1, backend.clears());
            preferences.edit().putBoolean("material", true).commit();
            idle(64);
            assertEquals(2, backend.enables());
            assertTrue(((Ui.BannerSurface) banner.getBackground()).nativeLayer);
            assertEquals(1, reads.get());
        }
    }

    @Test
    public void liveSystemSwitchAndStyleNotificationsShareOneReadAndUpdateAttachedViews()
            throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            View panel = Ui.panel(activity);
            activity.setContentView(panel);
            visible(life);
            worker.runNext();
            idle(64);
            system.set(new HyperMaterial.SystemState(false, 2));
            notifySystem(activity, "background_blur_enable");
            notifySystem(activity, "material_style");
            idle(16);
            assertEquals(1, worker.jobs.size());
            assertEquals(1, reads.get());
            worker.runNext();
            idle(64);
            assertEquals(1, backend.clears());
            assertFalse(HyperMaterial.systemEnabled(activity));

            system.set(new HyperMaterial.SystemState(true, 2));
            notifySystem(activity, "background_blur_enable");
            idle(16);
            worker.runNext();
            idle(64);
            assertEquals(2, backend.enables());
            system.set(new HyperMaterial.SystemState(true, 3));
            notifySystem(activity, "material_style");
            idle(16);
            worker.runNext();
            idle(64);
            assertEquals(3, backend.enables());
            assertEquals(4, reads.get());
        }
    }

    @Test
    public void staleEnabledReadCannotOverrideANewerSystemSwitch() throws Exception {
        HyperMaterial.testBackend(backend);
        CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
        HyperMaterial.testSystemReader(
                worker,
                context -> {
                    assertNotSame(Looper.getMainLooper(), Looper.myLooper());
                    HyperMaterial.SystemState value = system.get();
                    if (reads.incrementAndGet() == 1) {
                        captured.countDown();
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    }
                    return value;
                });
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            View panel = Ui.panel(activity);
            activity.setContentView(panel);
            visible(life);
            Thread firstRead = worker.startNext();
            try {
                assertTrue(captured.await(5, TimeUnit.SECONDS));
                system.set(new HyperMaterial.SystemState(false, 0));
                notifySystem(activity, "background_blur_enable");
                idle(0);
            } finally {
                release.countDown();
            }
            worker.join(firstRead);
            idle(64);
            assertEquals(0, backend.enables());
            assertEquals(1, worker.jobs.size());
            worker.runNext();
            idle(64);
            assertEquals(2, reads.get());
            assertEquals(0, backend.enables());
            assertFalse(HyperMaterial.systemEnabled(activity));
        }
    }

    @Test
    public void invalidatedCacheCannotEnableNewViewsWhileTheNextReadIsPending() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            LinearLayout content = Ui.column(activity);
            View first = Ui.panel(activity);
            content.addView(first);
            activity.setContentView(content);
            visible(life);
            worker.runNext();
            idle(64);
            assertEquals(1, backend.enables());

            system.set(new HyperMaterial.SystemState(false, 0));
            notifySystem(activity, "background_blur_enable");
            idle(16);
            View second = Ui.panel(activity);
            content.addView(second);
            idle(64);
            assertEquals(1, backend.enables());
            assertFalse(backend.enabled.containsKey(second));
            assertEquals(1, worker.jobs.size());
            worker.runNext();
            idle(64);
            assertEquals(1, backend.enables());
            assertEquals(1, backend.clears());
            assertFalse(backend.enabled.containsKey(second));
        }
    }

    @Test
    public void partialNativeFailureIsCleanedOnceWithoutResettingOtherViews() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            LinearLayout content = Ui.column(activity);
            View rejected = Ui.panel(activity), healthy = Ui.panel(activity);
            backend.rejected = rejected;
            content.addView(rejected);
            content.addView(healthy);
            activity.setContentView(content);
            visible(life);
            worker.runNext();
            idle(64);
            assertEquals(1, backend.cleared.getOrDefault(rejected, 0).intValue());
            assertEquals(0, backend.cleared.getOrDefault(healthy, 0).intValue());
            for (int i = 0; i < 20; i++) {
                HyperMaterial.refresh(rejected);
                HyperMaterial.refresh(healthy);
            }
            activity.getSharedPreferences(Ui.PREFS, 0).edit().putString("unrelated", "x").commit();
            idle(64);
            assertEquals(2, backend.enables());
            assertEquals(1, backend.clears());
            activity.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("material", false).commit();
            idle(64);
            assertEquals(1, backend.cleared.getOrDefault(rejected, 0).intValue());
            assertEquals(1, backend.cleared.getOrDefault(healthy, 0).intValue());
        }
    }

    @Test
    public void detachedSettingsNotificationsWaitForOneReadOnReturn() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            View panel = Ui.panel(activity);
            activity.setContentView(panel);
            visible(life);
            worker.runNext(); idle(64);
            activity.setContentView(new View(activity)); idle(64);
            system.set(new HyperMaterial.SystemState(false, 0));
            for (int i = 0; i < 8; i++) {
                notifySystem(activity, "background_blur_enable"); idle(32);
            }
            assertTrue(worker.jobs.isEmpty());
            assertEquals(1, reads.get());
            activity.setContentView(panel); idle(64);
            assertEquals(1, worker.jobs.size());
            worker.runNext(); idle(64);
            assertEquals(2, reads.get());
            assertFalse(HyperMaterial.systemEnabled(activity));
            assertEquals(1, backend.enables());
        }
    }

    @Test
    public void detachedViewDoesNotReceiveThePendingSystemResult() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            View panel = Ui.panel(activity);
            activity.setContentView(panel);
            visible(life);
            activity.setContentView(new View(activity));
            worker.runNext();
            idle(64);
            assertEquals(0, backend.enables());
            assertEquals(0, backend.clears());
            activity.setContentView(panel);
            idle(64);
            assertEquals(1, backend.enables());
            assertEquals(1, reads.get());
        }
    }

    @Test
    public void explicitEnableRetriesTransientFailureOnceWithoutRetryingOnEveryRender()
            throws Exception {
        installFailingFirstRead();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            View panel = Ui.panel(activity);
            activity.setContentView(panel);
            visible(life);
            worker.runNext();
            idle(5000);
            assertEquals(1, reads.get());
            assertTrue(worker.jobs.isEmpty());
            assertEquals(0, backend.enables());
            for (int i = 0; i < 100; i++) {
                HyperMaterial.adopt(panel, Ui.panel(activity));
                HyperMaterial.refresh(panel);
            }
            idle(64);
            assertTrue(worker.jobs.isEmpty());
            var preferences = activity.getSharedPreferences(Ui.PREFS, 0);
            for (int i = 0; i < 20; i++) {
                preferences.edit().putBoolean("material", false).commit();
                preferences.edit().putBoolean("material", true).commit();
            }
            idle(0);
            assertEquals(1, worker.jobs.size());
            worker.runNext();
            idle(64);
            assertEquals(2, reads.get());
            assertEquals(1, backend.enables());
            assertFalse(HyperMaterial.diagnostic(activity).contains("状态不可读"));
        }
    }

    @Test
    public void newlyAttachedScreenRetriesFailureWithOneCooledDownRead() throws Exception {
        installFailingFirstRead();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            LinearLayout content = Ui.column(activity);
            ArrayList<View> surfaces = new ArrayList<>();
            View original = Ui.panel(activity);
            surfaces.add(original);
            content.addView(original);
            activity.setContentView(content);
            visible(life);
            worker.runNext();
            idle(64);
            for (int i = 0; i < 12; i++) {
                View panel = Ui.panel(activity);
                surfaces.add(panel);
                content.addView(panel);
            }
            assertEquals(13, content.getChildCount());
            for (View surface : surfaces) assertTrue(surface.isAttachedToWindow());
            idle(500);
            assertTrue(worker.jobs.isEmpty());
            assertEquals(1, reads.get());
            idle(500);
            assertEquals(1, worker.jobs.size());
            worker.runNext();
            idle(0);
            assertEquals(2, reads.get());
            assertEquals(0, backend.enables());
            idle(16);
            assertEquals(6, backend.enables());
            idle(16);
            assertEquals(12, backend.enables());
            idle(16);
            assertEquals(13, backend.enables());
            assertTrue(original.isAttachedToWindow());
            for (View surface : surfaces)
                assertEquals(1, backend.enabled.getOrDefault(surface, 0).intValue());
            assertTrue(worker.jobs.isEmpty());
        }
    }

    @Test
    public void rejectedSubmissionDoesNotLeaveSettingsPermanentlyInFlight() throws Exception {
        HyperMaterial.testBackend(backend);
        AtomicBoolean reject = new AtomicBoolean(true);
        HyperMaterial.testSystemReader(
                task -> {
                    if (reject.get()) throw new RejectedExecutionException("busy");
                    worker.execute(task);
                },
                context -> {
                    assertNotSame(Looper.getMainLooper(), Looper.myLooper());
                    reads.incrementAndGet();
                    return system.get();
                });
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            View panel = Ui.panel(activity);
            activity.setContentView(panel);
            visible(life);
            idle(64);
            assertEquals(0, reads.get());
            assertEquals(0, backend.enables());
            assertTrue(HyperMaterial.diagnostic(activity).contains("RejectedExecutionException"));
            reject.set(false);
            activity.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("material", false).commit();
            activity.getSharedPreferences(Ui.PREFS, 0).edit().putBoolean("material", true).commit();
            idle(1100);
            assertEquals(1, worker.jobs.size());
            worker.runNext();
            idle(64);
            assertEquals(1, reads.get());
            assertEquals(1, backend.enables());
        }
    }

    private void installFailingFirstRead() {
        HyperMaterial.testBackend(backend);
        HyperMaterial.testSystemReader(
                worker,
                context -> {
                    assertNotSame(Looper.getMainLooper(), Looper.myLooper());
                    if (reads.incrementAndGet() == 1)
                        throw new IllegalStateException("temporary settings provider failure");
                    return system.get();
                });
    }

    @Test public void lastSurfaceCancelsDeferredReadAndNextAttachmentUsesLatestSetting() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            LinearLayout content = Ui.column(activity);
            View first = Ui.panel(activity), last = Ui.panel(activity);
            content.addView(first);
            content.addView(last);
            activity.setContentView(content);
            visible(life);
            worker.runNext();
            idle(64);
            system.set(new HyperMaterial.SystemState(false, 2));
            notifySystem(activity, "material_style");
            idle(0);
            var owner = HyperMaterial.class.getDeclaredField("monitor");
            owner.setAccessible(true);
            Object monitor = owner.get(null);
            var queued = monitor.getClass().getDeclaredField("readQueued");
            queued.setAccessible(true);
            assertTrue(queued.getBoolean(monitor));
            content.removeView(first);
            assertTrue(queued.getBoolean(monitor));
            content.removeView(last);
            assertFalse(queued.getBoolean(monitor));
            assertTrue(worker.jobs.isEmpty());
            content.addView(last);
            assertEquals(1, worker.jobs.size());
            worker.runNext();
            idle(64);
            assertEquals(2, reads.get());
            assertFalse(HyperMaterial.systemEnabled(activity));
            assertTrue(worker.jobs.isEmpty());
        }
    }

    private static void notifySystem(Activity activity, String key) {
        activity.getContentResolver().notifyChange(Settings.Secure.getUriFor(key), null);
    }

    private static void visible(ActivityController<Activity> life) {
        life.visible();
        ViewGroup content = life.get().findViewById(android.R.id.content);
        assertEquals(1, content.getChildCount());
        View root = content.getChildAt(0);
        for (int frame = 0; frame < 8; frame++) {
            idle(16);
            if (frame >= 1 && root.isAttachedToWindow()) return;
        }
        fail("Activity content did not attach within eight controlled frames");
    }

    private static void idle(long milliseconds) {
        var looper = Shadows.shadowOf(Looper.getMainLooper());
        if (milliseconds == 0) {
            looper.idle();
            return;
        }
        // Traversals may install a sync barrier. Deliver each vsync before moving to the next
        // frame so an idleFor(64) cannot leave later material batches behind that barrier.
        for (long remaining = milliseconds; remaining > 0; remaining -= Math.min(16, remaining))
            looper.idleFor(Duration.ofMillis(Math.min(16, remaining)));
    }

    private static final class Recording implements HyperMaterial.Backend {
        final Map<View, Integer> enabled = new IdentityHashMap<>();
        final Map<View, Integer> cleared = new IdentityHashMap<>();
        View rejected;

        @Override
        public void enable(View view, int radius, boolean dark) {
            assertSame(Looper.getMainLooper(), Looper.myLooper());
            enabled.merge(view, 1, Integer::sum);
            if (view == rejected) throw new IllegalStateException("partial native failure");
        }

        @Override
        public void clear(View view) {
            assertSame(Looper.getMainLooper(), Looper.myLooper());
            cleared.merge(view, 1, Integer::sum);
        }

        int enables() {
            return enabled.values().stream().mapToInt(Integer::intValue).sum();
        }

        int clears() {
            return cleared.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    private static final class Queue implements Executor {
        final ConcurrentLinkedQueue<Runnable> jobs = new ConcurrentLinkedQueue<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        @Override
        public void execute(Runnable task) {
            jobs.add(task);
        }

        Thread startNext() {
            Runnable job = jobs.poll();
            assertNotNull("Expected one queued settings read", job);
            Thread thread = new Thread(() -> {
                try {
                    job.run();
                } catch (Throwable error) {
                    failure.set(error);
                }
            }, "test-material-settings");
            thread.setDaemon(true);
            thread.start();
            return thread;
        }

        void join(Thread thread) throws Exception {
            thread.join(5000);
            assertFalse("Settings worker did not finish", thread.isAlive());
            Throwable error = failure.getAndSet(null);
            if (error != null) throw new AssertionError(error);
        }

        void runNext() throws Exception {
            join(startNext());
        }
    }
    @Test public void disabledMaterialDefersSystemChangesUntilReenabled() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            var prefs = activity.getSharedPreferences(Ui.PREFS, 0);
            activity.setContentView(Ui.panel(activity)); visible(life); worker.runNext(); idle(64);
            prefs.edit().putBoolean("material",false).commit(); idle(64);
            system.set(new HyperMaterial.SystemState(false, 2));
            for(int i=0;i<10;i++) { notifySystem(activity,"material_style"); idle(32); }
            assertTrue(worker.jobs.isEmpty());
            assertFalse(HyperMaterial.systemEnabled(activity));
            prefs.edit().putBoolean("material",true).commit(); idle(32);
            assertEquals(1,worker.jobs.size()); worker.runNext(); idle(64);
            assertEquals(2,reads.get()); assertEquals(1,backend.enables());
            assertFalse(HyperMaterial.systemEnabled(activity));
        }
    }
    @Test public void disabledOnEntryDoesNotStartASettingsReadUntilRequested() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            var prefs = activity.getSharedPreferences(Ui.PREFS,0);
            prefs.edit().putBoolean("material",false).commit();
            activity.setContentView(Ui.panel(activity)); visible(life); idle(64);
            assertTrue(worker.jobs.isEmpty());
            prefs.edit().putBoolean("material",true).commit(); idle(32);
            assertEquals(1,worker.jobs.size()); worker.runNext(); idle(64);
            assertEquals(1,backend.enables());
        }
    }
    @Test public void settingsMayStillBeReadForExplicitDiagnosticsWithEffectsOff() throws Exception {
        install();
        try (var life = Robolectric.buildActivity(Activity.class).create()) {
            Activity activity = life.get();
            activity.getSharedPreferences(Ui.PREFS,0).edit().putBoolean("material",false).commit();
            activity.setContentView(Ui.panel(activity)); visible(life); idle(32);
            HyperMaterial.diagnostic(activity); HyperMaterial.diagnostic(activity);
            assertEquals(1,worker.jobs.size()); worker.runNext(); idle(64);
            assertTrue(HyperMaterial.systemEnabled(activity)); assertEquals(0,backend.enables());
        }
    }
    @Test public void openingDiagnosticsPreparesMaterialStatusBeforeFreezingText() throws Exception {
        install();
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        app.getSharedPreferences(Ui.PREFS,0).edit().putBoolean("material",false).commit();
        var intent = new android.content.Intent(app,MainActivity.class).putExtra("page","diagnostics");
        try (var life = Robolectric.buildActivity(MainActivity.class,intent).create().start().resume().visible()) {
            idle(64); assertEquals(1,worker.jobs.size()); worker.runNext(); idle(64);
            assertTrue(HyperMaterial.diagnostic(life.get()).contains("HyperOS 系统 开启"));
            assertTrue(worker.jobs.isEmpty()); assertEquals(0,backend.enables());
        }
    }
}
