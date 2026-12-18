package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.libxposed.service.XposedService;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSettings;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w412dp-h932dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class UiBackground092Test {
    private static final String RECORD = "observation:background-092";

    @Before public void prepareWindows() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
    }

    private static void idle(long millis) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    private static void frames(int count) {
        for (int i = 0; i < count; i++) idle(16);
    }

    private static Object field(Object object, String name) throws Exception {
        return UiLifecycle091Test.field(object, name);
    }

    private static Bundle row(long revision, String status) {
        return UiLifecycle091Test.row(RECORD, revision, status);
    }

    private static final class Wallet extends ContentProvider {
        final AtomicInteger snapshotReads = new AtomicInteger(), actionCalls = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        volatile boolean blockAction, failAction;
        String cardName = "打开时的卡片";

        Bundle snapshot() {
            Bundle result = new Bundle();
            result.putInt("protocol", Contract.PROTOCOL);
            result.putString("code", "OK");
            result.putString("generation", "background-wallet");
            result.putBundle("smart", UiLifecycle091Test.smart(row(1, "active")));
            Bundle card = new Bundle();
            card.putString("aid", "A000000001");
            card.putString("name", cardName);
            card.putBoolean("canSwipe", true);
            card.putBoolean("independent", true);
            result.putParcelableArrayList("cards", new ArrayList<>(List.of(card)));
            return result;
        }

        @Override public Bundle call(String method, String operation, Bundle input) {
            assertNotSame("Provider calls must remain off the main thread",
                    Looper.getMainLooper(), Looper.myLooper());
            if ("snapshot".equals(operation)) {
                snapshotReads.incrementAndGet();
                return snapshot();
            }
            assertEquals("learningAction", operation);
            actionCalls.incrementAndGet();
            entered.countDown();
            if (blockAction) {
                try {
                    if (!release.await(10, TimeUnit.SECONDS))
                        throw new IllegalStateException("test did not release action");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
            if (failAction) throw new IllegalStateException("synthetic connection failure");
            Bundle result = new Bundle();
            result.putInt("protocol", Contract.PROTOCOL);
            result.putString("code", "OK");
            result.putLong("learningGeneration", 1);
            result.putBundle("row", row(input.getLong("revision") + 1, "revoked"));
            return result;
        }

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri u) { return null; }
        @Override public Uri insert(Uri u, ContentValues v) { return null; }
        @Override public int delete(Uri u, String s, String[] a) { return 0; }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }

    private static final class Fixture {
        final ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        final UiLifecycle091Test.Queue snapshots = new UiLifecycle091Test.Queue();
        final UiLifecycle091Test.Queue actions = new UiLifecycle091Test.Queue();
        final UiLifecycle091Test.Queue framework = new UiLifecycle091Test.Queue();
        final UiLifecycle091Test.Queue status = new UiLifecycle091Test.Queue();
        final Wallet wallet = new Wallet();
        final ProbeController controller;

        Fixture() throws Exception { this(null, null); }

        Fixture(Executor actionWorker) throws Exception { this(actionWorker, null); }

        Fixture(Executor actionWorker, Executor frameworkWorker) throws Exception {
            Executor parked = ignored -> {};
            app.framework = null;
            controller = new ProbeController(app, parked, snapshots, parked,
                    frameworkWorker == null ? framework : frameworkWorker, status,
                    parked, parked, parked, parked, parked, actionWorker == null ? actions : actionWorker);
            controller.snapshot = wallet.snapshot();
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, wallet);
            UiLifecycle091Test.set(app, "controller", controller);
        }

        int subscribers() throws Exception {
            return ((List<?>) field(controller, "listeners")).size();
        }

        Object actionJob(String id) throws Exception {
            return ((Map<?, ?>) field(controller, "learningActions")).get(id);
        }
    }

    private static final class Framework {
        final XposedService service;
        final AtomicInteger scopeReads = new AtomicInteger();
        final List<Object> callbacks = new ArrayList<>();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        List<String> scopes = Contract.requiredScopes();
        final int apiVersion;
        boolean failRead, failSubmit, blockRead, blockSubmit;

        Framework() throws Exception { this(102); }

        Framework(int apiVersion) throws Exception {
            this.apiVersion = apiVersion;
            Class<?> api = Class.forName("io.github.libxposed.service.IXposedService");
            Binder binder = new Binder();
            Object endpoint = Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] {api},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getApiVersion" -> apiVersion;
                        case "getFrameworkName" -> "background test framework";
                        case "getRunningTargets" -> List.of();
                        case "getScope" -> {
                            scopeReads.incrementAndGet();
                            if (blockRead) awaitRelease();
                            if (failRead) throw new IllegalStateException("synthetic scope read failure");
                            yield scopes;
                        }
                        case "requestScope" -> {
                            if (blockSubmit) awaitRelease();
                            if (failSubmit) throw new IllegalStateException("synthetic scope submission failure");
                            callbacks.add(args[1]);
                            yield null;
                        }
                        case "asBinder" -> binder;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "Background framework endpoint";
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            Constructor<XposedService> constructor = XposedService.class.getDeclaredConstructor(api);
            constructor.setAccessible(true);
            service = constructor.newInstance(endpoint);
        }

        private void awaitRelease() throws InterruptedException {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS))
                throw new IllegalStateException("test did not release framework call");
        }

        void approve(int index) throws Exception {
            Class.forName("io.github.libxposed.service.IXposedScopeCallback")
                    .getMethod("onScopeRequestApproved", List.class)
                    .invoke(callbacks.get(index), Contract.requiredScopes());
            idle(0);
        }

        void reject(int index) throws Exception {
            Class.forName("io.github.libxposed.service.IXposedScopeCallback")
                    .getMethod("onScopeRequestFailed", String.class)
                    .invoke(callbacks.get(index), "synthetic rejected request");
            idle(0);
        }
    }

    private static View root(OverlayService service) throws Exception {
        return (View) field(service, "root");
    }

    private static void click(OverlayService service, String description) throws Exception {
        View target = UiRedesignTest.findDescription(root(service), description);
        assertNotNull(description, target);
        target.performClick();
    }

    @Test public void collapsedIconStopsPollingAndExpansionReadsFreshCards() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService overlay = life.get();
            frames(20); f.snapshots.runOne();
            assertEquals(1, f.subscribers());
            assertEquals(1, f.wallet.snapshotReads.get());
            click(overlay, "收起悬浮窗"); frames(20);
            assertEquals(0, f.subscribers());
            idle(3000);
            assertTrue(f.snapshots.jobs.isEmpty());
            assertEquals(1, f.wallet.snapshotReads.get());

            f.wallet.cardName = "收起后更新的卡片";
            click(overlay, "展开 NFC 卡片悬浮窗，长按关闭"); frames(25);
            assertEquals(1, f.subscribers());
            assertEquals(1, f.snapshots.jobs.size());
            f.snapshots.runOne();
            assertEquals(2, f.wallet.snapshotReads.get());
            assertNotNull(UiRedesignTest.findText(root(overlay), f.wallet.cardName));
        } finally {
            life.destroy();
        }
        assertEquals(0, f.subscribers());
    }
    @Test public void overlayRefreshesCoverAndSecureLabelWithSameCardIdentity() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            frames(20); f.snapshots.runOne();
            Bundle card = f.controller.snapshot.getParcelableArrayList("cards", Bundle.class).get(0);
            card.putBoolean("independent", false); f.controller.changed(); frames(2);
            assertNotNull(UiRedesignTest.findText(root(life.get()), "由小米卡包管理"));
            card.putBoolean("secure", true); f.controller.changed(); frames(2);
            assertNotNull(UiRedesignTest.findText(root(life.get()), "需在小米页面验证"));
            Object old = field(life.get(), "renderedSignature");
            var prefs = f.app.getSharedPreferences("card_appearance", 0);
            prefs.edit().putLong("revision", prefs.getLong("revision", 0) + 1).commit();
            f.controller.changed(); frames(2);
            assertNotEquals(old, field(life.get(), "renderedSignature"));
        } finally { life.destroy(); }
    }
    @Test public void repeatedPlacementAtScreenEdgeSubmitsOnlyOneMove() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            frames(20); f.snapshots.runOne();
            var overlay = life.get();
            var original = (android.view.WindowManager)field(overlay, "wm");
            AtomicInteger updates = new AtomicInteger();
            var proxy = Proxy.newProxyInstance(original.getClass().getClassLoader(),
                    new Class<?>[]{android.view.WindowManager.class}, (object, method, args) -> {
                        if (method.getName().equals("updateViewLayout")) updates.incrementAndGet();
                        return method.invoke(original, args);
                    });
            UiLifecycle091Test.set(overlay, "wm", proxy);
            var place = OverlayService.class.getDeclaredMethod("place", int.class, int.class, boolean.class);
            place.setAccessible(true);
            for (int i = 0; i < 10; i++) place.invoke(overlay, -1000 - i, -1000 - i, false);
            assertEquals(1, updates.get());
            place.invoke(overlay, -1000, -1000, true);
            assertEquals(2, updates.get());
        } finally { life.destroy(); }
    }

    @Test public void duplicateBlurCallbacksDoNotSubmitAnotherWindowLayout() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            frames(20); f.snapshots.runOne(); frames(2);
            var overlay = life.get();
            var wm = (android.view.WindowManager) field(overlay, "wm");
            AtomicInteger updates = new AtomicInteger();
            var proxy = Proxy.newProxyInstance(wm.getClass().getClassLoader(),
                    new Class<?>[]{android.view.WindowManager.class}, (object, method, args) -> {
                        if (method.getName().equals("updateViewLayout")) updates.incrementAndGet();
                        return method.invoke(wm, args);
                    });
            UiLifecycle091Test.set(overlay, "wm", proxy);
            @SuppressWarnings("unchecked")
            var listener = (java.util.function.Consumer<Boolean>) field(overlay, "blurListener");
            boolean initial = (boolean) field(overlay, "crossWindowBlurEnabled");
            for (int i = 0; i < 5; i++) { listener.accept(initial); frames(2); }
            assertEquals(0, updates.get());
            listener.accept(!initial); frames(2);
            assertEquals(1, updates.get());
            listener.accept(!initial); frames(2);
            assertEquals(1, updates.get());
        } finally { life.destroy(); }
    }

    @Test public void overlayFeedbackChangesWithoutRebuildingCardContent() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            frames(20); f.snapshots.runOne();
            var overlay = life.get();
            View root = root(overlay), bar = root.findViewWithTag("overlay-feedback");
            Object signature = field(overlay, "renderedSignature");
            long id = f.controller.tasks.begin("test-action", "正在连接");
            idle(200);
            f.controller.tasks.progress("test-action", "正在切换"); frames(2);
            assertNotNull(UiRedesignTest.findText(bar, "正在切换"));
            f.controller.tasks.finish("test-action", id, "切换完成"); frames(2);
            assertNotNull(UiRedesignTest.findText(bar, "切换完成"));
            assertSame(signature, field(overlay, "renderedSignature"));
            assertSame(bar, root(overlay).findViewWithTag("overlay-feedback"));
        } finally { life.destroy(); }
    }

    @Test public void expandedOverlayStopsPollingWhileDisplayOffAndRefreshesOnWake() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        OverlayService overlay = life.get();
        var display = overlay.getSystemService(android.view.WindowManager.class).getDefaultDisplay();
        int previous = display.getState();
        try {
            frames(20); f.snapshots.runOne();
            assertEquals(1, f.subscribers());
            for (int sleeping : new int[]{android.view.Display.STATE_DOZE, android.view.Display.STATE_DOZE_SUSPEND,
                    android.view.Display.STATE_ON_SUSPEND, android.view.Display.STATE_OFF}) {
                Shadows.shadowOf(display).setState(sleeping);
                idle(32);
                assertEquals(0, f.subscribers());
                idle(3000);
                assertTrue(f.snapshots.jobs.isEmpty());
                assertEquals(1, f.wallet.snapshotReads.get());
            }
            f.wallet.cardName = "亮屏后更新";
            Shadows.shadowOf(display).setState(android.view.Display.STATE_ON);
            frames(4);
            assertEquals(1, f.subscribers());
            f.snapshots.runOne();
            assertNotNull(UiRedesignTest.findText(root(overlay), f.wallet.cardName));
        } finally {
            life.destroy();
            Shadows.shadowOf(display).setState(previous);
        }
        assertEquals(0, f.subscribers());
    }

    @Test public void collapsedOverlayLeavesMainActivityObservationRunning() throws Exception {
        Fixture f = new Fixture();
        var activity = Robolectric.buildActivity(MainActivity.class).create().start().resume();
        var service = Robolectric.buildService(OverlayService.class).create();
        try {
            frames(20); f.snapshots.runOne();
            assertEquals(2, f.subscribers());
            click(service.get(), "收起悬浮窗"); frames(20);
            assertEquals(1, f.subscribers());
            idle(750); f.snapshots.runOne();
            assertEquals(2, f.wallet.snapshotReads.get());
            click(service.get(), "展开 NFC 卡片悬浮窗，长按关闭"); frames(25);
            assertEquals("Expansion adds only its own observer", 2, f.subscribers());
        } finally {
            service.destroy();
            assertEquals(1, f.subscribers());
            activity.pause().stop().destroy();
        }
        assertEquals(0, f.subscribers());
    }

    @Test public void closeDuringExpansionCannotResubscribeOrRestartPolling() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        try {
            OverlayService overlay = life.get();
            frames(20); f.snapshots.runOne();
            click(overlay, "收起悬浮窗"); frames(20);
            click(overlay, "展开 NFC 卡片悬浮窗，长按关闭"); frames(3);
            Intent stop = new Intent().setAction("STOP");
            overlay.onStartCommand(stop, 0, 1);
            overlay.onStartCommand(stop, 0, 2);
            frames(20); idle(1500);
            assertTrue(Shadows.shadowOf(overlay).isStoppedBySelf());
            assertEquals(0, f.subscribers());
            assertTrue(f.snapshots.jobs.isEmpty());
            assertEquals(1, f.wallet.snapshotReads.get());
        } finally {
            life.destroy();
        }
        assertEquals(0, f.subscribers());
    }

    @Test public void successfulActionReleasesItsCompletion() throws Exception {
        assertActionCompletionReleased(false, "OK");
    }

    @Test public void failedActionReleasesItsCompletion() throws Exception {
        assertActionCompletionReleased(true, "CONNECTION");
    }

    private static void assertActionCompletionReleased(boolean failed, String code) throws Exception {
        Fixture f = new Fixture();
        f.wallet.failAction = failed;
        List<Bundle> results = new ArrayList<>();
        f.controller.learningAction(RECORD, "revoke", 1, results::add);
        Object job = f.actionJob(RECORD);
        assertNotNull(field(job, "completion"));
        f.actions.runOne();
        assertEquals(code, results.get(0).getString("code"));
        assertEquals(1, results.size());
        assertNull(field(job, "completion"));
        assertNull(f.actionJob(RECORD));
    }

    @Test public void actionTimeoutReleasesPageCallbackWhilePhysicalCallStillOwnsTheLane() throws Exception {
        var worker = Executors.newSingleThreadExecutor();
        Fixture f = new Fixture(worker);
        f.wallet.blockAction = true;
        List<Bundle> results = new ArrayList<>(), duplicate = new ArrayList<>();
        try {
            f.controller.learningAction(RECORD, "revoke", 1, results::add);
            assertTrue(f.wallet.entered.await(5, TimeUnit.SECONDS));
            Object job = f.actionJob(RECORD);
            idle(20001);
            assertEquals(1, results.size());
            assertEquals("TIMEOUT", results.get(0).getString("code"));
            assertNull("A stuck Binder call must not keep the completed page callback",
                    field(job, "completion"));
            assertSame(job, f.actionJob(RECORD));
            assertTrue(((AsyncLane) field(f.controller, "learningActionLane")).occupied());
            f.controller.learningAction(RECORD, "revoke", 1, duplicate::add);
            assertEquals("IN_FLIGHT", duplicate.get(0).getString("code"));
            assertEquals(1, f.wallet.actionCalls.get());

            f.wallet.release.countDown();
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS); idle(0);
            assertEquals("Late success cannot re-enter the page callback", 1, results.size());
            assertNull(f.actionJob(RECORD));
            assertFalse(((AsyncLane) field(f.controller, "learningActionLane")).occupied());
            assertEquals("revoked", f.controller.learningUpdatesAfter(0).get(0).metadata().getString("status"));
            assertEquals("revoked", UiState.rows(f.controller.snapshot.getBundle("smart"), "learningRows")
                    .get(0).getString("status"));
        } finally {
            f.wallet.release.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void queuedActionTimeoutAlsoReleasesItsUnsentCompletion() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> first = new ArrayList<>(), waiting = new ArrayList<>();
        String second = "observation:waiting-092";
        f.controller.learningAction(RECORD, "revoke", 1, first::add);
        f.controller.learningAction(second, "revoke", 1, waiting::add);
        Object job = f.actionJob(second);
        idle(20001);
        assertEquals("NOT_SENT", waiting.get(0).getString("code"));
        assertNull(field(job, "completion"));
        assertNull(f.actionJob(second));
        f.actions.runOne();
        assertEquals(1, f.wallet.actionCalls.get());
        assertEquals(1, waiting.size());
        assertEquals(1, first.size());
    }

    @Test public void authorizedScopesAreCheckedOnceAcrossRepeatedObserverChanges() throws Exception {
        Fixture f = new Fixture(); Framework framework = new Framework();
        f.app.framework = framework.service;
        f.controller.requestScope(false); f.framework.runOne();
        assertEquals(1, framework.scopeReads.get());
        assertEquals(true, field(f.controller, "scopeRequested"));
        assertNull(field(f.controller, "scopeTimeout"));
        Runnable observer = () -> f.controller.requestScope(false);
        f.controller.subscribe(observer);
        try {
            for (int i = 0; i < 20; i++) { f.controller.changed(); idle(0); }
            assertTrue("An ordinary UI update must not repeat the completed framework check",
                    f.framework.jobs.isEmpty());
            assertEquals(1, framework.scopeReads.get());
            f.controller.requestScope(true); f.framework.runOne();
            assertEquals("An explicit check still reads the current service", 2, framework.scopeReads.get());
            assertNull(field(f.controller, "scopeTimeout"));
        } finally {
            f.controller.unsubscribe(observer);
        }
    }

    @Test public void unsupportedApiFinishesAutomaticCheckUntilServiceChanges() throws Exception {
        Fixture f = new Fixture(); Framework old = new Framework(101);
        f.app.framework = old.service;
        f.controller.requestScope(false); f.framework.runOne();
        f.controller.requestScope(false);
        assertTrue(f.framework.jobs.isEmpty());
        assertNull(field(f.controller, "scopeTimeout"));
        Framework rebound = new Framework(); f.app.framework = rebound.service;
        f.controller.requestScope(false); f.framework.runOne();
        assertEquals(1, rebound.scopeReads.get());
        assertEquals(true, field(f.controller, "scopeRequested"));
    }

    @Test public void scopeReadAndSubmissionFailuresReleaseDeadlineAndCanRetry() throws Exception {
        Fixture f = new Fixture(); Framework framework = new Framework();
        f.app.framework = framework.service; framework.failRead = true;
        f.controller.requestScope(false);
        Runnable failedReadTimeout = (Runnable) field(f.controller, "scopeTimeout");
        f.framework.runOne();
        Handler main = (Handler) field(f.controller, "main");
        assertFalse(main.hasCallbacks(failedReadTimeout));
        assertEquals(false, field(f.controller, "scopeRequested"));
        framework.failRead = false; framework.scopes = List.of(); framework.failSubmit = true;
        f.controller.requestScope(true);
        Runnable failedSubmitTimeout = (Runnable) field(f.controller, "scopeTimeout");
        f.framework.runOne();
        assertFalse(main.hasCallbacks(failedSubmitTimeout));
        assertEquals(false, field(f.controller, "scopeRequested"));
        assertEquals(false, field(f.controller, "scopeInFlight"));
        framework.failSubmit = false;
        f.controller.requestScope(true); f.framework.runOne();
        assertEquals(1, framework.callbacks.size());
        Runnable waitingTimeout = (Runnable) field(f.controller, "scopeTimeout");
        assertTrue(main.hasCallbacks(waitingTimeout));
        framework.reject(0);
        assertFalse(main.hasCallbacks(waitingTimeout));
        assertEquals(false, field(f.controller, "scopeInFlight"));
        assertNull(field(f.controller, "scopeTimeout"));
    }

    @Test public void scopeWaitHasOneDeadlineAndOldServiceCannotClearTheNewRequest() throws Exception {
        Fixture f = new Fixture(); Framework old = new Framework(); old.scopes = List.of();
        f.app.framework = old.service;
        f.controller.requestScope(true); f.framework.runOne();
        Handler main = (Handler) field(f.controller, "main");
        Runnable oldTimeout = (Runnable) field(f.controller, "scopeTimeout");
        for (int i = 0; i < 10; i++) f.controller.requestScope(false);
        assertSame(oldTimeout, field(f.controller, "scopeTimeout"));
        assertEquals(1, old.callbacks.size());
        assertTrue(f.framework.jobs.isEmpty());

        Framework rebound = new Framework(); rebound.scopes = List.of();
        f.app.framework = rebound.service;
        f.controller.requestScope(true); f.framework.runOne();
        Runnable currentTimeout = (Runnable) field(f.controller, "scopeTimeout");
        assertNotSame(oldTimeout, currentTimeout);
        assertFalse(main.hasCallbacks(oldTimeout));
        old.approve(0);
        assertEquals(true, field(f.controller, "scopeInFlight"));
        assertSame(currentTimeout, field(f.controller, "scopeTimeout"));
        assertTrue(main.hasCallbacks(currentTimeout));
        rebound.approve(0);
        assertEquals(false, field(f.controller, "scopeInFlight"));
        assertNull(field(f.controller, "scopeTimeout"));
        assertFalse(main.hasCallbacks(currentTimeout));
    }

    @Test public void frameworkUnbindRemovesScopeDeadlineWithoutAnotherStatusRead() throws Exception {
        Fixture f = new Fixture(); Framework framework = new Framework(); framework.scopes = List.of();
        f.app.framework = framework.service;
        f.controller.requestScope(true); f.framework.runOne();
        Runnable timeout = (Runnable) field(f.controller, "scopeTimeout");
        f.app.framework = null;
        f.controller.refreshFrameworkStatus();
        assertNull(field(f.controller, "scopeTimeout"));
        assertFalse(((Handler) field(f.controller, "main")).hasCallbacks(timeout));
        assertTrue(f.status.jobs.isEmpty());
        framework.approve(0);
        assertEquals(false, field(f.controller, "scopeRequested"));
        assertEquals(false, field(f.controller, "scopeInFlight"));
    }

    @Test public void unbindDuringBlockedScopeReadFinishesOldTaskWhenTheCallReturns() throws Exception {
        assertBlockedScopeRebind(false);
    }

    @Test public void rebindDuringBlockedScopeSubmissionFinishesOldTaskWhenTheCallReturns() throws Exception {
        assertBlockedScopeRebind(true);
    }

    private static void assertBlockedScopeRebind(boolean submitting) throws Exception {
        for (boolean failed : List.of(false, true)) {
            var worker = Executors.newSingleThreadExecutor();
            Fixture f = new Fixture(null, worker);
            Framework old = new Framework(), rebound = new Framework();
            old.blockRead = !submitting; old.failRead = !submitting && failed;
            old.blockSubmit = submitting; old.failSubmit = submitting && failed;
            if (submitting) old.scopes = List.of();
            rebound.scopes = List.of();
            f.app.framework = old.service;
            try {
                f.controller.requestScope(true);
                assertTrue(old.entered.await(5, TimeUnit.SECONDS));
                Runnable timeout = (Runnable) field(f.controller, "scopeTimeout");
                f.app.framework = submitting ? rebound.service : null;
                f.controller.refreshFrameworkStatus();
                assertFalse(((Handler) field(f.controller, "main")).hasCallbacks(timeout));
                assertTrue(f.controller.tasks.active("scope"));
                assertTrue(((AsyncLane) field(f.controller, "frameworkLane")).occupied());
                assertEquals(true, field(f.controller, "scopeInFlight"));

                old.release.countDown();
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS); idle(0);
                assertFalse("A returned old call must finish its UI task before the 12-second alarm",
                        f.controller.tasks.active("scope"));
                assertEquals(false, field(f.controller, "scopeInFlight"));
                assertFalse(((AsyncLane) field(f.controller, "frameworkLane")).occupied());
                assertNull(field(f.controller, "scopeTimeout"));

                f.app.framework = rebound.service;
                f.controller.requestScope(true);
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS); idle(0);
                assertEquals(1, rebound.callbacks.size());
                assertTrue(f.controller.tasks.active("scope"));
                if (!old.callbacks.isEmpty()) old.approve(0);
                assertTrue("The old service cannot finish the new request", f.controller.tasks.active("scope"));
                assertEquals(true, field(f.controller, "scopeInFlight"));
                rebound.approve(0);
                assertFalse(f.controller.tasks.active("scope"));
                assertEquals(false, field(f.controller, "scopeInFlight"));
            } finally {
                old.release.countDown();
                worker.shutdownNow();
                assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }
    @Test public void wakeUsesLatestVisibleModelEvenWithAnotherSubscriber() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        var overlay = life.get();
        var display = overlay.getSystemService(android.view.WindowManager.class).getDefaultDisplay();
        int previous = display.getState();
        Runnable other = () -> {};
        try {
            frames(20); f.snapshots.runOne(); f.controller.subscribe(other);
            Shadows.shadowOf(display).setState(android.view.Display.STATE_OFF); idle(32);
            f.wallet.cardName = "熄屏期间由其他窗口更新";
            f.controller.snapshot = f.wallet.snapshot(); f.controller.changed(); idle(16);
            assertNull(UiRedesignTest.findText(root(overlay), f.wallet.cardName));
            Shadows.shadowOf(display).setState(android.view.Display.STATE_ON); frames(3);
            assertNotNull(UiRedesignTest.findText(root(overlay), f.wallet.cardName));
            assertTrue(f.snapshots.jobs.isEmpty());
        } finally {
            f.controller.unsubscribe(other); life.destroy(); Shadows.shadowOf(display).setState(previous);
        }
    }

    @Test public void lastObserverDropsPendingViewWorkButPreservesSeparateFeedback() throws Exception {
        Fixture f = new Fixture();
        Handler main = (Handler) field(f.controller,"main");
        Runnable dispatch = (Runnable) field(f.controller,"dispatchChanges");
        AtomicInteger calls = new AtomicInteger();
        Runnable observer = calls::incrementAndGet;
        f.controller.subscribe(observer); f.controller.changed(); assertTrue(main.hasCallbacks(dispatch));
        f.controller.unsubscribe(observer); assertFalse(main.hasCallbacks(dispatch));
        f.controller.subscribe(observer); f.controller.changed(); idle(0); assertTrue(calls.get() > 0);
        f.controller.observeFeedback(observer,true);
        int before = calls.get(); f.controller.notice("仍在观察反馈"); f.controller.unsubscribe(observer);
        idle(0); assertEquals(before+1, calls.get());
        f.controller.notice("最后一个窗口已关闭"); f.controller.observeFeedback(observer,false);
        assertFalse(main.hasCallbacks(dispatch));
    }
    @Test public void sleepingOverlayDropsDelayedProgressAndResumesCurrentFeedback() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        var service = life.get();
        var display = service.getSystemService(android.view.WindowManager.class).getDefaultDisplay();
        int previous = display.getState();
        try {
            frames(20); f.snapshots.runOne(); frames(4);
            var bar = (FeedbackBar)field(service,"feedback");
            long id = f.controller.tasks.begin("pending", "处理中"); frames(2);
            assertTrue("attached="+bar.isAttachedToWindow()+" pending="+f.controller.tasks.pending+" text="+f.controller.tasks.text, (long)field(bar,"revealId") >= 0);
            Shadows.shadowOf(display).setState(android.view.Display.STATE_OFF); idle(32);
            assertEquals(-1L, field(bar,"revealId"));
            idle(200); assertEquals(View.GONE, bar.getVisibility());
            f.controller.tasks.finish("pending",id,"已完成");
            Shadows.shadowOf(display).setState(android.view.Display.STATE_ON); frames(3);
            assertEquals(View.VISIBLE, bar.getVisibility()); assertEquals("已完成",bar.getContentDescription());
        } finally { life.destroy(); Shadows.shadowOf(display).setState(previous); }
    }
    @Test public void stoppedActivityDoesNotRevealFeedbackBehindAnotherWindow() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
        try {
            frames(22); var bar = (FeedbackBar)field(life.get(),"feedback");
            long id = f.controller.tasks.begin("pending", "正在保存"); idle(0);
            assertTrue((long)field(bar,"revealId") >= 0);
            life.pause().stop(); assertEquals(-1L,field(bar,"revealId"));
            idle(200); assertEquals(View.GONE,bar.getVisibility());
            life.restart().start().resume(); frames(3);
            assertEquals(View.VISIBLE,bar.getVisibility());
            f.controller.tasks.finish("pending",id,"完成"); idle(0); assertEquals("完成",bar.getContentDescription());
        } finally { life.pause().stop().destroy(); }
    }
    @Test public void sleepingOverlayAppliesLatestBlurOnlyAfterWake() throws Exception {
        Fixture f = new Fixture();
        var life = Robolectric.buildService(OverlayService.class).create();
        var service = life.get();
        var display = service.getSystemService(android.view.WindowManager.class).getDefaultDisplay();
        int previous = display.getState();
        try {
            frames(20); f.snapshots.runOne(); frames(4);
            var params = (android.view.WindowManager.LayoutParams)field(service,"params");
            @SuppressWarnings("unchecked")
            var listener = (java.util.function.Consumer<Boolean>)field(service,"blurListener");
            boolean initial = (boolean)field(service,"crossWindowBlurEnabled");
            int flag = android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            int before = params.flags & flag;
            Shadows.shadowOf(display).setState(android.view.Display.STATE_OFF); frames(2);
            listener.accept(!initial); frames(2); assertEquals(before,params.flags & flag);
            listener.accept(initial); frames(2); listener.accept(!initial); frames(2);
            assertEquals(before,params.flags & flag);
            Shadows.shadowOf(display).setState(android.view.Display.STATE_ON); frames(3);
            assertNotEquals(before,params.flags & flag);
        } finally { life.destroy(); Shadows.shadowOf(display).setState(previous); }
    }
    @Test public void expiredNoticeCannotHideLatestRunningTaskAfterSleepAndUnrelatedProgress() {
        var tasks=new UiTasks(new Handler(Looper.getMainLooper()),()->{});
        tasks.begin("older","旧任务");tasks.begin("latest","新任务");tasks.notice("已保存");
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(7));
        tasks.progress("older","旧任务的新进度");
        assertEquals("latest",tasks.selected); assertEquals("新任务",tasks.text);
    }
    @Test public void expiredNoticeResumesOutstandingWorkOnRebindWithoutWaitingForUptime() {
        var tasks=new UiTasks(new Handler(Looper.getMainLooper()),()->{});
        tasks.begin("running","待处理");tasks.notice("已保存");
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(7));
        var bar=new FeedbackBar(RuntimeEnvironment.getApplication());bar.bind(tasks);
        assertEquals(View.VISIBLE,bar.getVisibility());assertEquals("待处理",bar.getContentDescription());
    }
}
