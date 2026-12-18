package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.os.Binder;
import android.os.Looper;

import io.github.tinelese.nfccardcontrol.core.Contract;

import io.github.libxposed.service.XposedService;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class UiFrameworkRecovery081Test {
    private static void idle(long millis) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    private static boolean flag(ProbeController controller, String name) throws Exception {
        Field field = ProbeController.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getBoolean(controller);
    }

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.add(job); }
        void run() { jobs.remove().run(); idle(0); }
    }

    private static final class Worker implements Executor, AutoCloseable {
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        @Override public void execute(Runnable job) { executor.execute(job); }
        void drain() throws Exception {
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            idle(0);
        }
        @Override public void close() throws Exception {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** Real XposedService facade with an in-memory AIDL endpoint and controllable callbacks. */
    private static final class Framework {
        final XposedService service;
        final List<Object> reloadCallbacks = new CopyOnWriteArrayList<>();
        final List<Object> scopeCallbacks = new CopyOnWriteArrayList<>();
        final AtomicInteger targetReads = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        volatile int state = 1;
        volatile boolean failTargets, blockReload, blockScope, failScopeAfterBlock;
        volatile List<String> scopes = Contract.requiredScopes();

        Framework() throws Exception {
            Class<?> api = Class.forName("io.github.libxposed.service.IXposedService");
            Binder binder = new Binder();
            Object endpoint = Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] {api},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getApiVersion" -> 102;
                        case "getFrameworkName" -> "test framework";
                        case "getScope" -> scopes;
                        case "asBinder" -> binder;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "Framework endpoint";
                        case "getRunningTargets" -> {
                            targetReads.incrementAndGet();
                            if (failTargets) throw new IllegalStateException("service unavailable");
                            Class<?> process = Class.forName("io.github.libxposed.service.HookedProcess");
                            Object target = process.getDeclaredConstructor().newInstance();
                            process.getField("targetId").setLong(target, 17);
                            process.getField("uid").setInt(target, 10001);
                            process.getField("pid").setInt(target, 500);
                            process.getField("processName").set(target, Contract.WALLET);
                            process.getField("state").setInt(target, state);
                            process.getField("loadedVersionCode").setLong(target, BuildConfig.VERSION_CODE);
                            yield List.of(target);
                        }
                        case "hotReloadModule" -> {
                            reloadCallbacks.add(args[2]);
                            state = 2;
                            if (blockReload) awaitRelease();
                            yield null;
                        }
                        case "requestScope" -> {
                            scopeCallbacks.add(args[1]);
                            if (blockScope) awaitRelease();
                            if (failScopeAfterBlock) throw new IllegalStateException("submission failed");
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            Constructor<XposedService> constructor = XposedService.class.getDeclaredConstructor(api);
            constructor.setAccessible(true);
            service = constructor.newInstance(endpoint);
        }

        private void awaitRelease() throws Exception {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS))
                throw new IllegalStateException("test did not release framework call");
        }

        void awaitEntry() throws Exception {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
        }

        void reloadResult(int index, int status) throws Exception {
            Class.forName("io.github.libxposed.service.IHotReloadCallback")
                    .getMethod("onHotReloadResult", int.class, String.class)
                    .invoke(reloadCallbacks.get(index), status, null);
            idle(0);
        }

        void scopeApproved(int index) throws Exception {
            Class.forName("io.github.libxposed.service.IXposedScopeCallback")
                    .getMethod("onScopeRequestApproved", List.class)
                    .invoke(scopeCallbacks.get(index), Contract.requiredScopes());
            idle(0);
        }
    }

    private static ProbeController controller(ProbeApp app, Queue wallet, Executor framework, Queue status) {
        return new ProbeController(app, wallet, new Queue(), new Queue(), framework,
                status, new Queue(), new Queue(), new Queue());
    }

    @Test public void failedFrameworkSampleRetiresLoadedLabelsAndAllowsRecovery() throws Exception {
        checkLostFrameworkSample(false);
    }

    @Test public void timedOutFrameworkSampleStaysUnknownUntilFreshSuccessfulRead() throws Exception {
        checkLostFrameworkSample(true);
    }

    private void checkLostFrameworkSample(boolean timeout) throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        var previous = app.framework;
        Queue status = new Queue();
        ProbeController c = controller(app, new Queue(), new Queue(), status);
        Framework service = new Framework();
        try {
            app.framework = service.service;
            c.refreshFrameworkStatus(); status.run();
            assertTrue(c.snapshot.getBundle("injectionUi").containsKey(Contract.WALLET));
            service.failTargets = !timeout;
            c.refreshFrameworkStatus();
            if (timeout) idle(10001); else status.run();
            assertTrue(c.snapshot.getBundle("injectionUi").isEmpty());
            assertTrue(c.targetStatus(), c.targetStatus().contains(timeout ? "超时" : "失败"));
            if (timeout) {
                status.run();
                assertTrue(c.snapshot.getBundle("injectionUi").isEmpty());
            }
            service.failTargets = false;
            c.refreshFrameworkStatus(); status.run();
            assertTrue(c.snapshot.getBundle("injectionUi").containsKey(Contract.WALLET));
        } finally { app.framework = previous; }
    }

    @Test public void replacingBusyStatusServiceClearsOldDiagnosticsAndReadsNewOwner() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        var previous = app.framework;
        Queue wallet = new Queue(), framework = new Queue(), status = new Queue();
        ProbeController c = controller(app, wallet, framework, status);
        Framework first = new Framework(), second = new Framework();
        try {
            app.framework = first.service; c.refreshFrameworkStatus(); status.run();
            assertTrue(c.snapshot.getBundle("injectionUi").containsKey(Contract.WALLET));
            c.refreshFrameworkStatus();
            app.framework = second.service; c.frameworkConnectionChanged();
            assertTrue(c.snapshot.getBundle("injectionUi").isEmpty());
            assertFalse(c.frameworkText().contains("test framework"));
            status.run();
            assertEquals(1, status.jobs.size());
            status.run();
            assertEquals(1, second.targetReads.get());
            assertTrue(c.frameworkText().contains("test framework"));
            app.framework = null; c.frameworkConnectionChanged();
            assertTrue(c.snapshot.getBundle("injectionUi").isEmpty());
        } finally { app.framework = previous; }
    }

    @Test public void lateCardSnapshotCannotOverwriteNewerFrameworkDiagnostics() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        var previous = app.framework;
        Queue status = new Queue();
        ProbeController c = controller(app, new Queue(), new Queue(), status);
        Framework service = new Framework();
        try {
            android.os.Bundle oldSnapshot = new android.os.Bundle();
            oldSnapshot.putBundle("injectionUi", new android.os.Bundle());
            app.framework = service.service; c.refreshFrameworkStatus(); status.run();
            String latest = c.snapshot.getBundle("injectionUi").getString(Contract.WALLET);
            assertNotNull(latest);
            var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", android.os.Bundle.class);
            accept.setAccessible(true); accept.invoke(c, oldSnapshot);
            assertEquals(latest, c.snapshot.getBundle("injectionUi").getString(Contract.WALLET));
        } finally { app.framework = previous; }
    }

    @Test public void twoBlockedReadsResumeFromEachPhysicalCompletion() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        var priorService = app.framework;
        Queue other = new Queue(), snapshots = new Queue(), status = new Queue();
        ProbeController c = new ProbeController(app, other, snapshots, other, other, status);
        Runnable page = () -> {};
        try {
            app.framework = new Framework().service;
            c.refresh(); c.subscribe(page); idle(10501);
            var poll = (Runnable) UiInteractions072Test.field(c, "pollVisible");
            var main = (android.os.Handler) UiInteractions072Test.field(c, "main");
            assertFalse("both workers still own their lanes", main.hasCallbacks(poll));
            assertEquals(1, snapshots.jobs.size());
            assertEquals(1, status.jobs.size());
            status.run();
            assertEquals("overdue framework read resumes immediately", 1, status.jobs.size());
            status.run();
            assertTrue(main.hasCallbacks(poll));
            snapshots.run();
            assertEquals("visible snapshot resumes immediately", 1, snapshots.jobs.size());
        } finally {
            c.unsubscribe(page);
            app.framework = priorService;
        }
    }

    @Test public void parkedCardReadPreservesFrameworkChecksAcrossBindAndDeath() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        var controllerField = ProbeApp.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        Object previous = controllerField.get(app);
        var priorService = app.framework;
        Queue other = new Queue(), snapshots = new Queue(), status = new Queue();
        ProbeController c = new ProbeController(app, other, snapshots, other, other, status);
        Runnable page = () -> {};
        try {
            controllerField.set(app, c);
            app.framework = null;
            c.refresh(); c.subscribe(page); idle(0);
            Framework framework = new Framework();
            app.onServiceBind(framework.service); idle(0); status.run();
            assertEquals(1, framework.targetReads.get());
            idle(9999);
            assertTrue(status.jobs.isEmpty());
            idle(751); status.run();
            assertEquals(2, framework.targetReads.get());
            app.onServiceDied(framework.service); idle(0); idle(11000);
            assertTrue(status.jobs.isEmpty());
            assertEquals(1, snapshots.jobs.size());
        } finally {
            c.unsubscribe(page);
            controllerField.set(app, previous);
            app.framework = priorService;
        }
    }

    @Test public void completedReloadDropsOnlyItsOwnFeedbackDeadline() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue framework = new Queue();
        ProbeController c = controller(app, new Queue(), framework, new Queue());
        Framework current = new Framework();
        app.framework = current.service;
        ArrayList<Runnable> deadlines = new ArrayList<>();
        android.os.Handler main = new android.os.Handler(Looper.getMainLooper()) {
            @Override public boolean sendMessageAtTime(android.os.Message message, long time) {
                if (time - android.os.SystemClock.uptimeMillis() == 45000)
                    deadlines.add(message.getCallback());
                return super.sendMessageAtTime(message, time);
            }
        };
        Field handler = ProbeController.class.getDeclaredField("main");
        handler.setAccessible(true);
        handler.set(c, main);
        c.hotReload();
        framework.run();
        framework.run();
        assertEquals(1, deadlines.size());
        assertTrue(main.hasCallbacks(deadlines.get(0)));
        current.reloadResult(0, 0);
        assertFalse(c.tasks.active("reload"));
        assertFalse(main.hasCallbacks(deadlines.get(0)));

        current.state = 1;
        c.hotReload();
        framework.run();
        framework.run();
        assertEquals(2, deadlines.size());
        deadlines.get(0).run();
        assertTrue(main.hasCallbacks(deadlines.get(1)));
        idle(45001);
        assertFalse(c.tasks.active("reload"));
        assertTrue(flag(c, "reloadInFlight"));
    }

    @Test
    public void freshReboundServiceReleasesCompletedReloadAndOldCallbackCannotFinishNewRequest() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue wallet = new Queue(), framework = new Queue(), status = new Queue();
        ProbeController c = controller(app, wallet, framework, status);
        Framework old = new Framework();
        app.framework = old.service;
        c.hotReload(); framework.run(); framework.run();
        idle(45001); status.run();
        assertFalse(c.tasks.active("reload"));
        assertTrue(flag(c, "reloadInFlight"));

        app.framework = null;
        Framework rebound = new Framework();
        rebound.state = 0;
        app.framework = rebound.service;
        c.refreshFrameworkStatus(); status.run();
        assertEquals("status refresh must use one target list", 1, rebound.targetReads.get());
        assertFalse(flag(c, "reloadInFlight"));

        rebound.state = 1;
        c.hotReload(); framework.run(); framework.run();
        assertTrue(flag(c, "reloadInFlight"));
        old.reloadResult(0, 0);
        assertTrue(flag(c, "reloadInFlight"));
        c.setSimpleSwipe(true);
        assertTrue(wallet.jobs.isEmpty());
        rebound.reloadResult(0, 0);
        c.setSimpleSwipe(true);
        assertEquals(1, wallet.jobs.size());
    }

    @Test
    public void reboundReloadingOrUnreadableStateKeepsGateUntilFreshRetryableState() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue wallet = new Queue(), framework = new Queue(), status = new Queue();
        ProbeController c = controller(app, wallet, framework, status);
        Framework old = new Framework();
        app.framework = old.service;
        c.hotReload(); framework.run(); framework.run();

        Framework rebound = new Framework();
        app.framework = rebound.service;
        rebound.state = 2;
        c.refreshFrameworkStatus(); status.run();
        assertTrue(flag(c, "reloadInFlight"));
        rebound.failTargets = true;
        c.refreshFrameworkStatus(); status.run();
        assertTrue(flag(c, "reloadInFlight"));
        rebound.failTargets = false;
        rebound.state = 3;
        c.refreshFrameworkStatus(); status.run();
        assertFalse(flag(c, "reloadInFlight"));
        c.hotReload(); framework.run(); framework.run();
        assertEquals(1, rebound.reloadCallbacks.size());
    }

    @Test
    public void alreadyReloadingCallbackKeepsGateUntilTargetStateConfirmsCompletion() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue wallet = new Queue(), framework = new Queue(), status = new Queue();
        ProbeController c = controller(app, wallet, framework, status);
        Framework current = new Framework();
        app.framework = current.service;
        c.hotReload(); framework.run(); framework.run();
        current.reloadResult(0, 3);
        assertTrue(flag(c, "reloadInFlight"));
        c.setSimpleSwipe(true);
        assertTrue(wallet.jobs.isEmpty());
        c.refreshFrameworkStatus(); status.run();
        assertTrue(flag(c, "reloadInFlight"));
        current.state = 3;
        c.refreshFrameworkStatus(); status.run();
        assertFalse(flag(c, "reloadInFlight"));
        c.setSimpleSwipe(true);
        assertEquals(1, wallet.jobs.size());
    }

    @Test
    public void freshReboundStatusNeverReleasesAPhysicallyBlockedReloadCall() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue wallet = new Queue(), status = new Queue();
        Framework old = new Framework();
        old.blockReload = true;
        try (Worker framework = new Worker()) {
            try {
                ProbeController c = controller(app, wallet, framework, status);
                app.framework = old.service;
                c.hotReload(); framework.drain(); old.awaitEntry();
                idle(12001);
                Framework rebound = new Framework();
                rebound.state = 0;
                app.framework = rebound.service;
                c.refreshFrameworkStatus(); status.run();
                assertTrue(flag(c, "reloadInFlight"));
                c.setSimpleSwipe(true);
                assertTrue(wallet.jobs.isEmpty());
                old.release.countDown(); framework.drain();
                c.refreshFrameworkStatus(); status.run();
                assertFalse(flag(c, "reloadInFlight"));
                c.setSimpleSwipe(true);
                assertEquals(1, wallet.jobs.size());
            } finally {
                old.release.countDown();
            }
        }
    }

    @Test
    public void reboundServiceWithMissingScopesAllowsANewRequestAndIgnoresOldApproval() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue framework = new Queue(), status = new Queue();
        ProbeController c = controller(app, new Queue(), framework, status);
        Framework old = new Framework();
        old.scopes = List.of();
        app.framework = old.service;
        c.requestScope(true); framework.run(); idle(45001);
        assertTrue(flag(c, "scopeInFlight"));
        Framework rebound = new Framework();
        rebound.scopes = List.of();
        app.framework = rebound.service;
        c.refreshFrameworkStatus(); status.run();
        assertFalse(flag(c, "scopeInFlight"));
        c.requestScope(true); framework.run();
        assertEquals(1, rebound.scopeCallbacks.size());
        old.scopeApproved(0);
        assertTrue(flag(c, "scopeInFlight"));
        rebound.scopeApproved(0);
        assertFalse(flag(c, "scopeInFlight"));
    }

    @Test
    public void scopeFailureAfterUiTimeoutReleasesOnlyAfterPhysicalReturn() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue status = new Queue();
        Framework old = new Framework();
        old.scopes = List.of(); old.blockScope = true; old.failScopeAfterBlock = true;
        try (Worker framework = new Worker()) {
            try {
                ProbeController c = controller(app, new Queue(), framework, status);
                app.framework = old.service;
                c.requestScope(true); old.awaitEntry(); idle(12001);
                assertTrue(flag(c, "scopeInFlight"));
                c.requestScope(true);
                assertEquals(1, old.scopeCallbacks.size());
                Framework rebound = new Framework();
                rebound.scopes = List.of();
                app.framework = rebound.service;
                c.refreshFrameworkStatus(); status.run();
                assertTrue(flag(c, "scopeInFlight"));
                old.release.countDown(); framework.drain();
                assertFalse(flag(c, "scopeInFlight"));
                c.requestScope(true); framework.drain();
                assertEquals(1, rebound.scopeCallbacks.size());
                old.scopeApproved(0);
                assertTrue(flag(c, "scopeInFlight"));
                rebound.scopeApproved(0);
                assertFalse(flag(c, "scopeInFlight"));
            } finally {
                old.release.countDown();
            }
        }
    }
}
