package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.ClipboardManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import io.github.tinelese.nfccardcontrol.core.Contract;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSettings;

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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class UiActionLanes081Test {
    private static void idle(long millis) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();

        @Override
        public void execute(Runnable job) {
            jobs.add(job);
        }
    }

    private static final class Worker implements Executor, AutoCloseable {
        final ExecutorService executor = Executors.newSingleThreadExecutor();

        @Override
        public void execute(Runnable job) {
            executor.execute(job);
        }

        void drain() throws Exception {
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            idle(0);
        }

        @Override
        public void close() throws Exception {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static final class Block {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicBoolean once = new AtomicBoolean();

        void run() {
            if (!once.compareAndSet(false, true)) return;
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS))
                    throw new IllegalStateException("test did not release blocked IPC");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }

        void awaitEntry() throws Exception {
            assertTrue("IPC did not start on its worker", entered.await(5, TimeUnit.SECONDS));
        }
    }

    private abstract static class Provider extends ContentProvider {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final AtomicBoolean calledOnMain = new AtomicBoolean();

        void record(String operation) {
            calls.add(operation);
            if (Looper.myLooper() == Looper.getMainLooper()) calledOnMain.set(true);
        }

        int count(String operation) {
            return (int) calls.stream().filter(operation::equals).count();
        }

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String s, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String s, String[] args) { return 0; }
    }

    private static final class Wallet extends Provider {
        final Block snapshotBlock = new Block(), mutationBlock = new Block(), environmentBlock = new Block();
        final AtomicInteger writes = new AtomicInteger(), concurrentWrites = new AtomicInteger();
        final AtomicInteger maxConcurrentWrites = new AtomicInteger();
        volatile boolean blockSnapshot, blockMutation, blockEnvironment, simpleSwipe;
        volatile String selected = "A000000001";
        volatile long learningGeneration = 1;

        private Bundle snapshot() {
            Bundle result = UiRedesignTest.demo();
            result.getBundle("smart").putLong("learningGeneration", learningGeneration);
            result.putInt("protocol", Contract.PROTOCOL);
            result.putString("code", "OK");
            result.putString("selectedAid", selected);
            result.putString("eventAid", selected);
            result.putBoolean("simpleSwipeKnown", true);
            result.putBoolean("simpleSwipeEnabled", simpleSwipe);
            return result;
        }

        @Override
        public Bundle call(String method, String operation, Bundle input) {
            record(operation);
            if ("snapshot".equals(operation)) {
                // Capture before blocking so a late read really contains older state.
                Bundle result = snapshot();
                if (blockSnapshot) snapshotBlock.run();
                return result;
            }
            if ("controlStatus".equals(operation)) {
                Bundle result = snapshot();
                result.putBoolean("terminal", true);
                result.putString("message", "已收到卡片激活结果");
                return result;
            }
            if ("smartRefresh".equals(operation)) {
                if (blockEnvironment) environmentBlock.run();
                Bundle result = snapshot();
                result.putString("message", "已请求环境数据");
                return result;
            }
            int current = concurrentWrites.incrementAndGet();
            maxConcurrentWrites.accumulateAndGet(current, Math::max);
            try {
                if (blockMutation) mutationBlock.run();
                writes.incrementAndGet();
                if ("simpleSwipe".equals(operation)) simpleSwipe = input.getBoolean("enabled");
                if ("select".equals(operation)) selected = input.getString("aid");
                Bundle result = snapshot();
                result.putBoolean("enabled", simpleSwipe);
                result.putString("message", "设置已保存");
                if ("select".equals(operation)) result.putString("code", "REQUESTED");
                return result;
            } finally {
                concurrentWrites.decrementAndGet();
            }
        }
    }

    private static final class ConfigProvider extends Provider {
        final ProbeApp app;
        final Block writeBlock = new Block();
        volatile boolean blockWrite;

        ConfigProvider(ProbeApp app) { this.app = app; }

        @Override
        public Bundle call(String method, String argument, Bundle input) {
            record(method);
            Bundle result = new Bundle();
            if ("shortcutWrite".equals(method)) {
                if (blockWrite) writeBlock.run();
                boolean enabled = input.getBoolean("enabled");
                app.getSharedPreferences("controller_ui", 0).edit()
                        .putBoolean("powerEntry", enabled).apply();
                result.putBoolean("enabled", enabled);
            }
            return result;
        }
    }

    private static final class Fixture implements AutoCloseable {
        final ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        final Worker walletWorker = new Worker(), readWorker = new Worker(), configWorker = new Worker();
        final Worker uiReadWorker = new Worker(), copyWorker = new Worker(), environmentWorker = new Worker();
        final Queue root = new Queue();
        final Wallet wallet = new Wallet();
        final ConfigProvider config = new ConfigProvider(app);
        final ProbeController controller;

        Fixture() {
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, wallet);
            ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, config);
            controller = new ProbeController(app, walletWorker, readWorker, root, new Queue(),
                    new Queue(), configWorker, uiReadWorker, copyWorker, environmentWorker);
            controller.snapshot = wallet.snapshot();
        }

        @Override
        public void close() throws Exception {
            wallet.snapshotBlock.release.countDown();
            wallet.mutationBlock.release.countDown();
            wallet.environmentBlock.release.countDown();
            config.writeBlock.release.countDown();
            walletWorker.close();
            readWorker.close();
            configWorker.close();
            uiReadWorker.close();
            copyWorker.close();
            environmentWorker.close();
        }
    }

    @Test public void reentrantSnapshotRequestGetsItsOwnReadAndCannotDeliverOldData() throws Exception {
        Queue snapshots = new Queue(), other = new Queue();
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        var c = new ProbeController(app, other, snapshots, other, other, other);
        var rpc = ProbeController.class.getDeclaredMethod("rpc", String.class, Bundle.class,
                java.util.function.Consumer.class);
        rpc.setAccessible(true);
        java.util.function.Consumer<java.util.function.Consumer<Bundle>> read = callback -> {
            try { rpc.invoke(c, "snapshot", new Bundle(), callback); }
            catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
        };
        var epoch = ProbeController.class.getDeclaredField("snapshotEpoch");
        epoch.setAccessible(true);
        List<String> replies = new ArrayList<>();
        read.accept(first -> {
            assertNotEquals("STALE", first.getString("code"));
            replies.add("first");
            try { epoch.setLong(c, epoch.getLong(c) + 1); }
            catch (IllegalAccessException ex) { throw new AssertionError(ex); }
            read.accept(fresh -> {
                assertNotEquals("STALE", fresh.getString("code"));
                replies.add("fresh");
            });
        });
        read.accept(second -> replies.add(second.getString("code")));
        assertEquals(1, snapshots.jobs.size());
        snapshots.jobs.remove().run(); idle(0);
        assertEquals(List.of("first", "STALE"), replies);
        assertEquals(1, snapshots.jobs.size());
        snapshots.jobs.remove().run(); idle(0);
        assertEquals(List.of("first", "STALE", "fresh"), replies);
        assertTrue(snapshots.jobs.isEmpty());
    }

    @Test public void blockedSnapshotWaitsForPhysicalReturnEvenAfterTimeout() throws Exception {
        Queue snapshots = new Queue(), other = new Queue();
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        var c = new ProbeController(app, other, snapshots, other, other, other);
        var main = (Handler) UiInteractions072Test.field(c, "main");
        var poll = (Runnable) UiInteractions072Test.field(c, "pollVisible");
        Runnable page = () -> {};
        c.refresh();
        c.subscribe(page); idle(0);
        assertEquals(1, snapshots.jobs.size());
        assertFalse("park until the worker returns", main.hasCallbacks(poll));
        idle(15001);
        assertFalse(c.tasks.active("refresh"));
        assertFalse(main.hasCallbacks(poll));
        snapshots.jobs.remove().run(); idle(0);
        assertEquals("resume immediately after late return", 1, snapshots.jobs.size());
        c.unsubscribe(page);
        snapshots.jobs.remove().run(); idle(2000);
        assertTrue(snapshots.jobs.isEmpty());
        assertFalse(main.hasCallbacks(poll));
    }

    @Test public void detachedBlockedSnapshotResumesOnlyAfterNextSubscription() {
        Queue snapshots = new Queue(), other = new Queue();
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        var c = new ProbeController(app, other, snapshots, other, other, other);
        Runnable page = () -> {};
        c.refresh(); c.subscribe(page); idle(0);
        c.unsubscribe(page);
        snapshots.jobs.remove().run(); idle(1001);
        assertTrue(snapshots.jobs.isEmpty());
        c.subscribe(page); idle(0);
        assertEquals(1, snapshots.jobs.size());
        c.unsubscribe(page);
    }

    @Test
    public void blockedRefreshStillAllowsCardMutationCopyRootAndMainInput() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.wallet.blockSnapshot = true;
            c.refresh();
            f.wallet.snapshotBlock.awaitEntry();
            c.setSimpleSwipe(true);
            f.walletWorker.drain();
            assertFalse(c.busy);
            assertTrue(c.snapshot.getBoolean("simpleSwipeEnabled"));
            assertTrue(c.tasks.active("refresh"));
            for (int i = 0; i < 40; i++) c.refresh();
            assertEquals(1, f.wallet.count("snapshot"));

            c.rootAction(false);
            c.copyDiagnostics();
            AtomicBoolean tapped = new AtomicBoolean();
            new Handler(Looper.getMainLooper()).post(() -> tapped.set(true));
            f.copyWorker.drain();
            assertTrue(tapped.get());
            assertEquals(1, f.root.jobs.size());
            assertTrue(c.tasks.active("root"));
            assertFalse(c.tasks.active("copy"));
            assertTrue(f.app.getSystemService(ClipboardManager.class).getPrimaryClip()
                    .getItemAt(0).getText().toString().contains("NFC 卡片控制"));

            f.wallet.snapshotBlock.release.countDown();
            f.readWorker.drain();
            assertTrue("late snapshot rolled back the saved switch",
                    c.snapshot.getBoolean("simpleSwipeEnabled"));
            assertFalse(c.tasks.active("refresh"));
            assertFalse(f.wallet.calledOnMain.get());
            assertFalse(f.config.calledOnMain.get());
        }
    }

    @Test
    public void blockedEnvironmentRefreshAllowsSelectionAndNeverRepeatsBeforePhysicalReturn() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.wallet.blockEnvironment = true;
            c.smartAction("smartRefresh");
            f.wallet.environmentBlock.awaitEntry();
            assertFalse(c.busy);
            c.select("A000000002");
            f.walletWorker.drain();
            f.walletWorker.drain();
            f.readWorker.drain();
            assertFalse(c.busy);
            assertEquals("A000000002", c.snapshot.getString("selectedAid"));
            assertEquals(1, f.wallet.count("select"));
            assertTrue(c.tasks.active("smartRefresh"));
            for (int i = 0; i < 40; i++) c.smartAction("smartRefresh");
            assertEquals(1, f.wallet.count("smartRefresh"));
            idle(15001);
            assertFalse(c.tasks.active("smartRefresh"));
            for (int i = 0; i < 40; i++) c.smartAction("smartRefresh");
            assertEquals(1, f.wallet.count("smartRefresh"));
            c.setSimpleSwipe(true);
            f.walletWorker.drain();
            assertTrue(c.snapshot.getBoolean("simpleSwipeEnabled"));
            c.notice("正在查看当前卡片");
            f.wallet.environmentBlock.release.countDown();
            f.environmentWorker.drain();
            assertEquals("正在查看当前卡片", c.tasks.text);
            c.smartAction("smartRefresh");
            f.environmentWorker.drain();
            assertEquals(2, f.wallet.count("smartRefresh"));
            assertFalse(c.busy);
            assertEquals("已请求环境数据", c.tasks.text);
            assertFalse(f.wallet.calledOnMain.get());
        }
    }

    @Test
    public void blockedSelectionStillAllowsEnvironmentRefreshWithoutCompletingTheCardCommand() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.wallet.blockMutation = true;
            c.select("A000000002");
            f.wallet.mutationBlock.awaitEntry();
            c.smartAction("smartRefresh");
            f.environmentWorker.drain();
            assertEquals(1, f.wallet.count("smartRefresh"));
            assertFalse(c.tasks.active("smartRefresh"));
            assertTrue(c.tasks.active("select"));
            assertTrue(c.busy);
            assertEquals("已请求环境数据", c.tasks.text);
            f.wallet.mutationBlock.release.countDown();
            f.walletWorker.drain();
            f.walletWorker.drain();
            f.readWorker.drain();
            assertFalse(c.busy);
            assertFalse(c.tasks.active("select"));
            assertEquals("A000000002", c.snapshot.getString("selectedAid"));
            assertEquals("已收到卡片激活结果", c.tasks.text);
            assertFalse(f.wallet.calledOnMain.get());
        }
    }

    @Test
    public void timedOutMutationCannotRepeatWhileRefreshAndConfigurationRemainUsable() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.wallet.blockMutation = true;
            c.setSimpleSwipe(true);
            f.wallet.mutationBlock.awaitEntry();
            c.refresh();
            f.readWorker.drain();
            assertTrue(c.connected);
            assertTrue(c.busy);
            c.setPowerEntry(false);
            f.configWorker.drain();
            assertFalse(f.app.getSharedPreferences("controller_ui", 0).getBoolean("powerEntry", true));
            idle(15001);
            assertFalse(c.busy);
            assertNull(c.pendingSimpleSwipe);
            for (int i = 0; i < 40; i++) c.setSimpleSwipe(false);
            assertEquals(1, f.wallet.count("simpleSwipe"));
            c.refresh();
            f.readWorker.drain();
            assertEquals(2, f.wallet.count("snapshot"));
            c.notice("正在查看其他诊断");
            f.wallet.mutationBlock.release.countDown();
            f.walletWorker.drain();
            assertEquals("正在查看其他诊断", c.tasks.text);
            assertEquals(1, f.wallet.writes.get());

            c.refresh();
            f.readWorker.drain();
            assertTrue(c.snapshot.getBoolean("simpleSwipeEnabled"));
            c.setSimpleSwipe(false);
            f.walletWorker.drain();
            assertEquals(2, f.wallet.writes.get());
            assertEquals(1, f.wallet.maxConcurrentWrites.get());
            assertFalse(c.snapshot.getBoolean("simpleSwipeEnabled"));
        }
    }

    @Test
    public void selectionAfterAnOldReadWaitsForAFreshSnapshot() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.wallet.blockSnapshot = true;
            c.refresh();
            f.wallet.snapshotBlock.awaitEntry();
            c.select("A000000002");
            f.walletWorker.drain();
            f.walletWorker.drain();
            assertEquals(1, f.wallet.count("select"));
            assertEquals(1, f.wallet.count("controlStatus"));
            assertEquals(1, f.wallet.count("snapshot"));
            assertTrue(c.busy);
            f.wallet.snapshotBlock.release.countDown();
            f.readWorker.drain();
            f.readWorker.drain();
            assertEquals(2, f.wallet.count("snapshot"));
            assertFalse(c.busy);
            assertEquals("A000000002", c.snapshot.getString("selectedAid"));
            assertEquals("已收到卡片激活结果", c.tasks.text);
        }
    }

    @Test
    public void selectionFinalSnapshotDoesNotReuseAReadStartedDuringActivation() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.wallet.blockMutation = true;
            f.wallet.blockSnapshot = true;
            c.select("A000000002");
            f.wallet.mutationBlock.awaitEntry();
            c.refresh();
            f.wallet.snapshotBlock.awaitEntry();
            f.wallet.mutationBlock.release.countDown();
            f.walletWorker.drain();
            f.walletWorker.drain();
            assertEquals(1, f.wallet.count("controlStatus"));
            assertTrue(c.busy);
            f.wallet.snapshotBlock.release.countDown();
            f.readWorker.drain();
            f.readWorker.drain();
            assertEquals(2, f.wallet.count("snapshot"));
            assertFalse(c.busy);
            assertEquals("A000000002", c.snapshot.getString("selectedAid"));
            assertEquals("已收到卡片激活结果", c.tasks.text);
        }
    }

    @Test
    public void readStartedDuringMutationCannotRollBackItsCompletedResult() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.wallet.blockMutation = true;
            f.wallet.blockSnapshot = true;
            c.setSimpleSwipe(true);
            f.wallet.mutationBlock.awaitEntry();
            c.refresh();
            f.wallet.snapshotBlock.awaitEntry();
            f.wallet.mutationBlock.release.countDown();
            f.walletWorker.drain();
            assertTrue(c.snapshot.getBoolean("simpleSwipeEnabled"));
            f.wallet.snapshotBlock.release.countDown();
            f.readWorker.drain();
            assertTrue(c.snapshot.getBoolean("simpleSwipeEnabled"));
            assertFalse(c.tasks.active("refresh"));
        }
    }

    @Test
    public void timedOutReadStaysBoundedWhileCardMutationCanFinish() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.wallet.blockSnapshot = true;
            c.refresh();
            f.wallet.snapshotBlock.awaitEntry();
            idle(15001);
            assertFalse(c.tasks.active("refresh"));
            for (int i = 0; i < 40; i++) c.refresh();
            assertEquals(1, f.wallet.count("snapshot"));
            assertFalse(c.tasks.active("refresh"));
            c.setSimpleSwipe(true);
            f.walletWorker.drain();
            assertTrue(c.snapshot.getBoolean("simpleSwipeEnabled"));
            f.wallet.snapshotBlock.release.countDown();
            f.readWorker.drain();
            assertTrue(c.snapshot.getBoolean("simpleSwipeEnabled"));
            c.refresh();
            f.readWorker.drain();
            assertEquals(2, f.wallet.count("snapshot"));
            assertTrue(c.connected);
        }
    }

    @Test
    public void physicalSettlementOccursAfterTimeoutWithoutDeliveringLateSuccess() throws Exception {
        Block block = new Block();
        try (Worker worker = new Worker()) {
            AsyncLane lane = new AsyncLane(worker, new Handler(Looper.getMainLooper()));
            List<String> events = new ArrayList<>();
            AtomicInteger calls = new AtomicInteger();
            try {
                assertTrue(lane.submit(1000, () -> {
                    calls.incrementAndGet();
                    block.run();
                    return "late";
                }, events::add, error -> events.add("error"), () -> events.add("timeout"),
                        () -> events.add("settled")));
                block.awaitEntry();
                idle(1001);
                assertEquals(List.of("timeout"), events);
                assertTrue(lane.occupied());
                for (int i = 0; i < 40; i++)
                    assertFalse(lane.submit(1000, () -> "duplicate", events::add,
                            error -> {}, () -> {}));
                block.release.countDown();
                worker.drain();
                assertFalse(lane.occupied());
                assertEquals(1, calls.get());
                assertEquals(List.of("timeout", "settled"), events);
            } finally {
                block.release.countDown();
            }
        }
    }

    @Test
    public void timedOutPowerWriteDoesNotRepeatOrBlockCopyAndCardRefresh() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            f.config.blockWrite = true;
            c.setPowerEntry(false);
            f.config.writeBlock.awaitEntry();
            c.copyDiagnostics();
            f.copyWorker.drain();
            c.refresh();
            f.readWorker.drain();
            assertTrue(c.connected);
            assertFalse(c.tasks.active("copy"));
            idle(10001);
            assertNull(c.pendingPowerEntry);
            for (int i = 0; i < 40; i++) c.setPowerEntry(true);
            assertEquals(1, f.config.count("shortcutWrite"));
            c.notice("正在查看卡片");
            f.config.writeBlock.release.countDown();
            f.configWorker.drain();
            assertEquals("正在查看卡片", c.tasks.text);
            assertFalse(f.app.getSharedPreferences("controller_ui", 0).getBoolean("powerEntry", true));
            assertFalse(f.config.calledOnMain.get());
        }
    }

    @Test
    public void overlayPermissionChecksCoalesceAndUserChecksReadFreshPermission() throws Exception {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        Queue reads = new Queue();
        ProbeController c = new ProbeController(app, new Queue(), new Queue(), new Queue(),
                new Queue(), new Queue(), new Queue(), reads, new Queue());
        List<Boolean> callbacks = new ArrayList<>();
        ShadowSettings.setCanDrawOverlays(true);
        c.refreshOverlayPermission();
        c.checkOverlayPermission(callbacks::add);
        c.checkOverlayPermission(callbacks::add);
        assertEquals(1, reads.jobs.size());
        assertNull(c.overlayAllowed);
        assertTrue(callbacks.isEmpty());
        try (Worker worker = new Worker()) {
            worker.execute(reads.jobs.remove());
            worker.drain();
            assertEquals(Boolean.TRUE, c.overlayAllowed);
            assertEquals(List.of(true, true), callbacks);
            ShadowSettings.setCanDrawOverlays(false);
            c.checkOverlayPermission(callbacks::add);
            assertEquals(1, reads.jobs.size());
            worker.execute(reads.jobs.remove());
            worker.drain();
            assertEquals(Boolean.FALSE, c.overlayAllowed);
            assertEquals(List.of(true, true, false), callbacks);
        }
    }

    @Test
    public void stateChangesNotifyViewsOnceAfterTheClickReturns() {
        ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        ProbeController c = new ProbeController(app, new Queue(), new Queue(), new Queue(), new Queue());
        AtomicInteger renders = new AtomicInteger();
        Runnable render = renders::incrementAndGet;
        c.subscribe(render);
        for (int i = 0; i < 40; i++) c.notice("诊断 " + i);
        assertEquals(0, renders.get());
        idle(0);
        assertEquals(1, renders.get());
        assertEquals("诊断 39", c.tasks.text);
        c.unsubscribe(render);
    }

    @Test public void discardedOldLearningGenerationDoesNotReportSuccessfulManualRefresh() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c=f.controller;
            c.snapshot.getBundle("smart").putLong("learningGeneration",2);
            Bundle current=c.snapshot;
            c.refresh(); f.readWorker.drain();
            assertSame(current,c.snapshot); assertFalse(c.tasks.active("refresh"));
            assertFalse(c.tasks.text.contains("已刷新"));
            assertTrue(c.tasks.text.contains("更新") || c.tasks.text.contains("过期"));
            c.snapshot.getBundle("smart").putLong("learningGeneration",1);
            c.refresh(); f.readWorker.drain();
            assertEquals("卡片与连接已刷新",c.tasks.text);
        }
    }


    @Test public void verificationDiscardsTheChipMessageOfAnOlderSnapshot() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            c.snapshot.getBundle("smart").putLong("learningGeneration", 2);
            Bundle current = c.snapshot;
            c.verifyCurrent();
            f.walletWorker.drain();
            assertSame(current, c.snapshot);
            assertFalse(c.busy);
            assertTrue(c.tasks.text.contains("不作成功判定"));
        }
    }

    @Test public void clearAcknowledgementWithOlderSnapshotRetiresOldDiagnosticsUntilFreshRead() throws Exception {
        try (Fixture f = new Fixture()) {
            ProbeController c = f.controller;
            c.snapshot.getBundle("smart").putLong("learningGeneration", 2);
            c.snapshot.putString("chipRaw", "已清空的测试历史");
            assertTrue(c.report().contains("已清空的测试历史"));
            c.clearDiagnostics();
            f.walletWorker.drain();
            assertEquals(2, c.snapshot.getBundle("smart").getLong("learningGeneration"));
            assertFalse(c.report().contains("已清空的测试历史"));
            assertTrue(c.report().contains("等待最新状态"));
            long revision = c.diagnosticClearRevision;
            c.refresh(); f.readWorker.drain();
            assertTrue(c.report().contains("等待最新状态"));
            f.wallet.learningGeneration = 2;
            c.refresh(); f.readWorker.drain();
            assertFalse(c.report().contains("等待最新状态"));
            assertFalse(c.report().contains("已清空的测试历史"));
            assertTrue(c.diagnosticClearRevision > revision);
        }
    }
}
