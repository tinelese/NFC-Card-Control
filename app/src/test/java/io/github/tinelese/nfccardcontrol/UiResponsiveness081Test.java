package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.ScrollView;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowSettings;

/** Exercises real view callbacks while all unrelated physical workers remain queued. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class UiResponsiveness081Test {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();

        @Override public void execute(Runnable job) { jobs.add(job); }

        void runOne() throws Exception {
            assertFalse("An asynchronous read must have been scheduled", jobs.isEmpty());
            var worker = Executors.newSingleThreadExecutor();
            try {
                worker.submit(jobs.remove()).get(5, TimeUnit.SECONDS);
            } finally {
                worker.shutdownNow();
            }
            // Traversal can hold a synchronization barrier ahead of the normal Handler callback.
            // With vsync paused, idle() alone cannot dispatch that callback; render bounded frames.
            frames(2);
        }
    }

    private final Queue wallet = new Queue(), snapshots = new Queue(), root = new Queue(),
            framework = new Queue(), status = new Queue(), config = new Queue(),
            uiRead = new Queue(), copy = new Queue(), material = new Queue();
    private ProbeApp app;
    private ProbeController controller, original;
    private Field controllerField;
    private ActivityController<MainActivity> life;

    private static void idle() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }

    private static void frames(int count) {
        for (int i = 0; i < count; i++)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
    }

    private static Object field(Object owner, String name) throws Exception {
        return UiInteractions072Test.field(owner, name);
    }

    @Before public void setup() throws Exception {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        app = (ProbeApp) RuntimeEnvironment.getApplication();
        original = app.controller();
        controller = new ProbeController(app, wallet, snapshots, root, framework, status,
                config, uiRead, copy);
        controller.snapshot = UiRedesignTest.demo();
        controller.connected = true;
        controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        controllerField.set(app, controller);
        HyperMaterial.testBackend(new HyperMaterial.Backend() {
            @Override public void enable(View view, int radius, boolean dark) {}
            @Override public void clear(View view) {}
        });
        HyperMaterial.testSystemReader(material, context -> new HyperMaterial.SystemState(true, 0));
        ShadowSettings.setCanDrawOverlays(false);
    }

    @After public void cleanup() throws Exception {
        destroyActivity();
        HyperMaterial.testBackend(null);
        controllerField.set(app, original);
    }

    private MainActivity activity() throws Exception {
        long started = SystemClock.uptimeMillis();
        life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
        frames(2);
        assertTrue("Activity setup must not consume the 10 s permission deadline",
                SystemClock.uptimeMillis() - started < 1000);
        assertEquals("The initial permission read is queued once", 1, uiRead.jobs.size());
        assertEquals("The queued initial read has not timed out", true, field(controller, "overlayChecking"));
        return life.get();
    }

    private void permissionResult(boolean allowed) throws Exception {
        assertEquals("The permission source reflects the test's latest user setting",
                allowed, Settings.canDrawOverlays(app));
        assertEquals("A pending permission read is required before releasing its worker", true,
                field(controller, "overlayChecking"));
        long before = SystemClock.uptimeMillis();
        uiRead.runOne();
        assertTrue("Dispatching one permission result must not advance to its timeout",
                SystemClock.uptimeMillis() - before < 1000);
        assertEquals("The fresh read must be delivered; feedback=" + controller.tasks.text,
                Boolean.valueOf(allowed), controller.overlayAllowed);
        assertEquals("The permission completion left no pending read", false,
                field(controller, "overlayChecking"));
    }

    private void destroyActivity() {
        if (life != null) {
            life.pause().stop().destroy();
            life = null;
        }
    }

    private static void clickText(MainActivity activity, String label) {
        View view = UiRedesignTest.findText(activity.getWindow().getDecorView(), label);
        while (view != null && !view.isClickable())
            view = view.getParent() instanceof View parent ? parent : null;
        assertNotNull("Clickable control: " + label, view);
        assertTrue(view.performClick());
    }

    private static CompoundButton toggle(MainActivity activity, String description) {
        View view = UiRedesignTest.findDescription(activity.getWindow().getDecorView(), description);
        assertTrue("Toggle: " + description, view instanceof CompoundButton);
        return (CompoundButton) view;
    }

    private static AlertDialog dialog(MainActivity activity) throws Exception {
        return (AlertDialog) field(activity, "activeDialog");
    }

    @Test public void rejectedSecondPowerTapKeepsTheAcceptedValueInTheAttachedSwitch() throws Exception {
        MainActivity a = activity();
        a.navigate("settings", false);
        CompoundButton power = toggle(a, "双击电源打开刷卡页");
        boolean accepted = !power.isChecked();
        power.performClick();
        frames(2);
        assertEquals(Boolean.valueOf(accepted), controller.pendingPowerEntry);
        power.performClick();
        frames(2);
        assertEquals(1, config.jobs.size());
        assertSame(power, toggle(a, "双击电源打开刷卡页"));
        assertEquals(accepted, power.isChecked());
    }

    @Test public void rejectedSimpleSwipeTapPreservesTheActualSetting() throws Exception {
        MainActivity a = activity();
        a.navigate("settings", false);
        CompoundButton swipe = toggle(a, "简洁刷卡");
        boolean stored = swipe.isChecked();
        var outstanding = ProbeController.class.getDeclaredField("outstandingControl");
        outstanding.setAccessible(true);
        outstanding.set(controller, "earlier-card-request");
        swipe.performClick();
        frames(2);
        assertNull(controller.pendingSimpleSwipe);
        assertTrue(wallet.jobs.isEmpty());
        assertEquals(stored, swipe.isChecked());
    }

    @Test public void rapidMaterialChangesPreserveControlsAndUnrelatedActionsRemainUsable() throws Exception {
        MainActivity activity = activity();
        activity.navigate("settings", false);
        idle();
        View decor = activity.getWindow().getDecorView();
        View dock = (View) field(activity, "dock");
        ScrollView scroll = (ScrollView) field(activity, "scroll");
        CompoundButton appearance = toggle(activity, "高级材质");
        CompoundButton power = toggle(activity, "双击电源打开刷卡页");
        boolean powerValue = !power.isChecked();
        power.performClick();
        assertEquals(powerValue, power.isChecked());
        assertEquals(Boolean.valueOf(powerValue), controller.pendingPowerEntry);
        assertEquals(1, config.jobs.size());

        for (int i = 0; i < 20; i++) {
            boolean desired = !appearance.isChecked();
            appearance.performClick();
            assertEquals(desired, appearance.isChecked());
            frames(2);
            assertSame(activity, life.get());
            assertFalse(activity.isDestroyed());
            assertSame(decor, activity.getWindow().getDecorView());
            assertSame(dock, field(activity, "dock"));
            assertSame(scroll, field(activity, "scroll"));
            assertSame(appearance, toggle(activity, "高级材质"));
            assertSame(power, toggle(activity, "双击电源打开刷卡页"));
            assertEquals(desired, Ui.material(activity));
            assertEquals(desired ? Ui.dp(activity, 3) : 0, dock.getElevation(), .001f);
        }
        assertFalse("Material system reads remain pending throughout input", material.jobs.isEmpty());
        clickText(activity, "诊断与维护");
        assertEquals("diagnostics", field(activity, "page"));
        clickText(activity, "查看完整诊断");
        assertEquals("raw", field(activity, "page"));
        // A background card refresh still owns its lane while the sole copy action remains usable.
        controller.refresh();
        clickText(activity, "复制诊断结果");
        assertTrue(controller.tasks.active("refresh"));
        assertTrue(controller.tasks.active("copy"));
        assertEquals(1, snapshots.jobs.size());
        assertEquals(1, copy.jobs.size());
        assertEquals(1, config.jobs.size());
        View learning = UiRedesignTest.findDescription(dock, "学习");
        assertNotNull(learning);
        assertTrue(learning.performClick());
        assertEquals("learning", field(activity, "page"));
        frames(24);
        assertSame(dock, field(activity, "dock"));
        assertEquals(1, ((android.view.ViewGroup) field(activity, "host")).getChildCount());
        assertEquals(1, copy.jobs.size());
        assertEquals(1, config.jobs.size());
    }

    @Test public void cachedPermissionGrantCannotBypassFreshCheckAndPendingClicksShareOneDialog() throws Exception {
        ShadowSettings.setCanDrawOverlays(true);
        MainActivity activity = activity();
        permissionResult(true);
        assertEquals(Boolean.TRUE, controller.overlayAllowed);
        ShadowSettings.setCanDrawOverlays(false);
        for (int i = 0; i < 20; i++) clickText(activity, "开启悬浮窗");
        assertEquals(1, uiRead.jobs.size());
        assertNull(dialog(activity));
        assertNull(Shadows.shadowOf(app).getNextStartedService());
        permissionResult(false);
        AlertDialog explanation = dialog(activity);
        assertNotNull(explanation);
        assertTrue(explanation.isShowing());
        assertNull(Shadows.shadowOf(app).getNextStartedService());
        for (int i = 0; i < 20; i++) clickText(activity, "开启悬浮窗");
        assertEquals(1, uiRead.jobs.size());
        permissionResult(false);
        assertSame("An existing explanation is not replaced", explanation, dialog(activity));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }

    @Test public void cachedDenialDoesNotOpenPromptAfterPermissionWasGrantedAndBurstStartsOnce() throws Exception {
        MainActivity activity = activity();
        permissionResult(false);
        assertEquals(Boolean.FALSE, controller.overlayAllowed);
        ShadowSettings.setCanDrawOverlays(true);
        for (int i = 0; i < 20; i++) clickText(activity, "开启悬浮窗");
        assertEquals(1, uiRead.jobs.size());
        assertNull(dialog(activity));
        assertNull(Shadows.shadowOf(app).getNextStartedService());
        permissionResult(true);
        Intent started = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(started);
        assertEquals(OverlayService.class.getName(), started.getComponent().getClassName());
        assertNull("A burst shares one permission result and one launch", Shadows.shadowOf(app).getNextStartedService());
        assertNull(dialog(activity));
    }

    @Test public void returningFromPermissionScreenWaitsForFreshReadBeforeStartingOverlay() throws Exception {
        MainActivity activity = activity();
        clickText(activity, "开启悬浮窗");
        permissionResult(false);
        AlertDialog explanation = dialog(activity);
        assertNotNull(explanation);
        explanation.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        frames(2);
        Intent permission = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(permission);
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, permission.getAction());
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
        life.pause();
        ShadowSettings.setCanDrawOverlays(true);
        life.resume();
        assertEquals(1, uiRead.jobs.size());
        assertNull(Shadows.shadowOf(app).getNextStartedService());
        permissionResult(true);
        assertNotNull(Shadows.shadowOf(app).getNextStartedService());
        assertNull(Shadows.shadowOf(app).getNextStartedService());
    }

    @Test public void pausedGrantWaitsForResumeAndRechecksRevokedPermission() throws Exception {
        MainActivity activity = activity();
        clickText(activity, "开启悬浮窗");
        life.pause().stop();
        ShadowSettings.setCanDrawOverlays(true);
        permissionResult(true);
        assertNull(Shadows.shadowOf(app).getNextStartedService());
        ShadowSettings.setCanDrawOverlays(false);
        life.restart().start().resume();
        permissionResult(false);
        assertNotNull(dialog(activity));
        assertNull(Shadows.shadowOf(app).getNextStartedService());
    }

    @Test public void pausedDenialWaitsForResumeAndStartsOnceAfterNewGrant() throws Exception {
        MainActivity activity = activity();
        clickText(activity, "开启悬浮窗");
        life.pause();
        permissionResult(false);
        assertNull(dialog(activity));
        ShadowSettings.setCanDrawOverlays(true);
        life.resume();
        permissionResult(true);
        assertNotNull(Shadows.shadowOf(app).getNextStartedService());
        assertNull(Shadows.shadowOf(app).getNextStartedService());
    }

    @Test public void permissionSampleFromBeforePauseIsRecheckedAfterResume() throws Exception {
        MainActivity activity = activity();
        clickText(activity, "开启悬浮窗");
        ShadowSettings.setCanDrawOverlays(true);
        // Let the worker sample the grant but withhold dispatch to the Activity.
        var worker = Executors.newSingleThreadExecutor();
        try { worker.submit(uiRead.jobs.remove()).get(5, TimeUnit.SECONDS); }
        finally { worker.shutdownNow(); }
        life.pause();
        ShadowSettings.setCanDrawOverlays(false);
        life.resume();
        frames(2);
        assertNull(Shadows.shadowOf(app).getNextStartedService());
        permissionResult(false);
        assertNotNull(dialog(activity));
    }

    static ActivityController<MainActivity> recreateWithPausedFrames(ActivityController<MainActivity> previous) {
        Bundle saved = new Bundle();
        previous.pause().stop().saveInstanceState(saved);
        Object retained = previous.get().onRetainNonConfigurationInstance();
        previous.destroy();
        var next = Robolectric.buildActivity(MainActivity.class);
        Shadows.shadowOf(next.get()).setLastNonConfigurationInstance(retained);
        return next.create(saved).start().restoreInstanceState(saved).postCreate(saved).resume().visible();
    }

    @Test public void rotatingDuringPermissionCheckCompletesOnTheNewActivity() throws Exception {
        MainActivity activity = activity();
        clickText(activity, "开启悬浮窗");
        life = recreateWithPausedFrames(life);
        uiRead.runOne();
        assertNull(dialog(activity));
        assertNull(dialog(life.get()));
        ShadowSettings.setCanDrawOverlays(true);
        permissionResult(true);
        assertNotNull(Shadows.shadowOf(app).getNextStartedService());
        assertNull(Shadows.shadowOf(app).getNextStartedService());
    }

    private void destroyedPermissionCompletion(boolean allowed) throws Exception {
        MainActivity activity = activity();
        clickText(activity, "开启悬浮窗");
        assertEquals(1, uiRead.jobs.size());
        destroyActivity();
        assertTrue(activity.isDestroyed());
        ShadowSettings.setCanDrawOverlays(allowed);
        permissionResult(allowed);
        assertNull("A destroyed Activity cannot show a permission prompt", dialog(activity));
        assertNull("A destroyed Activity cannot start an overlay", Shadows.shadowOf(app).getNextStartedService());
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }

    @Test public void deniedReadAfterDestroyCannotDisplayAnObsoletePermissionPrompt() throws Exception {
        destroyedPermissionCompletion(false);
    }

    @Test public void grantedReadAfterDestroyCannotLaunchAnObsoleteOverlayRequest() throws Exception {
        destroyedPermissionCompletion(true);
    }
}
