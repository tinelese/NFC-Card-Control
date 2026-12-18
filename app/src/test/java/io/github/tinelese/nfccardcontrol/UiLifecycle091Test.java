package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class UiLifecycle091Test {
    static final String A = "observation:lifecycle-a", B = "protocol:lifecycle-b",
            C = "observation:lifecycle-c";

    static void idle(long millis) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.addLast(job); }
        void runOne() throws Exception {
            assertFalse("Expected a submitted physical call", jobs.isEmpty());
            var worker = Executors.newSingleThreadExecutor();
            try { worker.submit(jobs.removeFirst()).get(5, TimeUnit.SECONDS); }
            finally {
                worker.shutdownNow();
                assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            }
            idle(0);
        }
    }

    static Bundle row(String id, long revision, String status) {
        Bundle row = new Bundle();
        row.putString("id", id); row.putString("name", "原始卡片");
        row.putString("status", status); row.putLong("revision", revision);
        row.putLong("wall", 1000); row.putBoolean("detailComplete", true);
        row.putBoolean("canRevoke", status.equals("active"));
        row.putBoolean("canRestore", status.equals("revoked"));
        row.putParcelableArrayList("clues", new ArrayList<Bundle>());
        return row;
    }

    static Bundle smart(Bundle... rows) {
        Bundle smart = new Bundle(); smart.putLong("learningGeneration", 1);
        smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(rows)));
        return smart;
    }

    static class Wallet extends ContentProvider {
        final List<String> reads = new ArrayList<>(), actions = new ArrayList<>();
        final Map<String, Bundle> rows = new LinkedHashMap<>();
        final CountDownLatch readEntered = new CountDownLatch(1), readRelease = new CountDownLatch(1);
        volatile String blockedRead = "";
        @Override public Bundle call(String method, String operation, Bundle input) {
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            Bundle result = new Bundle(); result.putInt("protocol", Contract.PROTOCOL);
            result.putString("code", "OK"); result.putLong("learningGeneration", 1);
            String id = input.getString("id", "");
            if (operation.equals("learningAction")) {
                actions.add(id);
                Bundle updated = new Bundle(rows.getOrDefault(id, new Bundle()));
                updated.putAll(row(id, input.getLong("revision") + 1,
                        input.getString("action").equals("revoke") ? "revoked" : "active"));
                rows.put(id, updated);
            } else if (operation.equals("learningRead")) {
                reads.add(id);
                if (id.equals(blockedRead)) {
                    readEntered.countDown();
                    try { assertTrue(readRelease.await(10, TimeUnit.SECONDS)); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted);
                    }
                }
            }
            if (input.getString("kind", "record").equals("group")) {
                result.putParcelableArrayList("rows", new ArrayList<>(rows.values()));
                result.putInt("total", rows.size());
            } else result.putBundle("row", new Bundle(rows.getOrDefault(id, row(id, 1, "active"))));
            return result;
        }
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri u) { return null; }
        @Override public Uri insert(Uri u, ContentValues v) { return null; }
        @Override public int delete(Uri u, String s, String[] a) { return 0; }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }

    static final class Fixture {
        final ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        final Queue reads = new Queue(), actions = new Queue();
        final Wallet wallet = new Wallet();
        final ProbeController controller;
        Fixture() { this(null); }
        Fixture(Executor readWorker) {
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, wallet);
            Executor parked = ignored -> {};
            controller = new ProbeController(app, parked, parked, parked, parked, parked,
                    parked, parked, parked, parked, readWorker == null ? reads : readWorker, actions);
            controller.snapshot.putString("generation", "lifecycle-wallet");
            controller.snapshot.putBundle("smart", smart());
        }
        LearningBrowserUi browser(Runnable changed) {
            return new LearningBrowserUi(app, controller, ignored -> {}, changed);
        }
    }

    static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true); return field.get(object);
    }

    static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true); field.set(object, value);
    }

    @SuppressWarnings("unchecked")
    static Bundle cached(LearningBrowserUi browser, String id) throws Exception {
        return ((Map<String, Bundle>) field(browser, "records")).get(id);
    }

    static void action(LearningBrowserUi browser, String id, String action) throws Exception {
        Method method = LearningBrowserUi.class.getDeclaredMethod("action", String.class, String.class);
        method.setAccessible(true); method.invoke(browser, id, action);
    }

    @Test public void confirmedMissingActionRetiresDetailEvenWhenReplyContainsHistoricalRow() throws Exception {
        checkActionFailure("NOT_FOUND", true);
    }

    @Test public void connectionLossAfterLearningMutationRequiresFreshDetails() throws Exception {
        checkActionFailure("CONNECTION", false);
    }

    @Test public void responseForADifferentRecordCannotBeCachedAsAnActionResult() throws Exception {
        checkActionFailure("OTHER_RECORD", false);
    }

    private void checkActionFailure(String outcome, boolean missing) throws Exception {
        Fixture f = new Fixture();
        var endpoint = new Wallet() {
            @Override public Bundle call(String method, String operation, Bundle input) {
                if (!operation.equals("learningAction")) return super.call(method, operation, input);
                if (outcome.equals("CONNECTION")) throw new IllegalStateException("provider disconnected");
                Bundle reply = new Bundle();
                reply.putInt("protocol", Contract.PROTOCOL);
                reply.putString("code", missing ? "NOT_FOUND" : "OK");
                reply.putLong("learningGeneration", 1);
                reply.putBundle("row", row(missing ? A : B, 2, "active"));
                return reply;
            }
        };
        ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, endpoint);
        LearningBrowserUi browser = f.browser(() -> {});
        browser.activate(LearningBrowserUi.recordRoute(A));
        f.reads.runOne();
        action(browser, A, "revoke"); f.actions.runOne();
        Object state = ((Map<?,?>)field(browser, "reads")).get("record:" + A);
        assertEquals(false, field(state, "loaded"));
        if (missing) {
            assertNull(cached(browser, A));
            assertEquals(true, field(state, "notFound"));
        } else {
            assertEquals(A, cached(browser, A).getString("id"));
            assertFalse(((String)field(state, "message")).isBlank());
        }
        assertTrue(f.controller.learningUpdatesAfter(0).isEmpty());
        action(browser, A, "revoke");
        assertTrue(f.actions.jobs.isEmpty());
    }

    @Test public void queuedLearningReadCannotRebindToAReplacementStore() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> first = new ArrayList<>(), second = new ArrayList<>(), fresh = new ArrayList<>();
        f.controller.learningRead("record", A, first::add);
        f.controller.learningRead("record", B, second::add);
        Bundle replacement = new Bundle(f.controller.snapshot);
        replacement.putString("generation", "another-wallet");
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true); accept.invoke(f.controller, replacement);
        f.reads.runOne();
        assertEquals("STALE", first.get(0).getString("code"));
        assertTrue("queued old request never goes to the replacement store", f.reads.jobs.isEmpty());
        assertEquals("STALE", second.get(0).getString("code"));
        f.controller.learningRead("record", B, fresh::add); f.reads.runOne();
        assertEquals("OK", fresh.get(0).getString("code"));
        assertEquals(List.of(A, B), f.wallet.reads);
    }

    @Test public void olderActionReplyKeepsTheNewerDetailReadPending() throws Exception {
        Fixture f = new Fixture(); LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.recordRoute(A);
        browser.observeSnapshot(f.controller.snapshot.getBundle("smart"), route);
        browser.activate(route); f.reads.runOne();
        action(browser, A, "revoke");
        Bundle newer = row(A, 17, "active");
        f.controller.snapshot.putBundle("smart", smart(newer));
        browser.observeSnapshot(f.controller.snapshot.getBundle("smart"), route);
        Object record = ((Map<?,?>)field(browser, "reads")).get("record:" + A);
        assertEquals(true, field(record, "loading"));
        f.actions.runOne();
        assertEquals("old action callback cannot authorize stale details", false, field(record, "loaded"));
        assertEquals(true, field(record, "loading"));
        f.wallet.rows.put(A, newer);
        f.reads.runOne(); // Release the cancelled physical read.
        f.reads.runOne(); // Read again under the settled mutation epoch.
        assertEquals(true, field(record, "loaded"));
        assertEquals(17, cached(browser, A).getLong("revision"));
    }

    @Test public void cancellationSkipsUnstartedExecutorWorkAndDetachesPageCallbacks() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> a = new ArrayList<>(), b = new ArrayList<>(), c = new ArrayList<>();
        ProbeController.LearningRead first = f.controller.learningRead("record", A, a::add);
        ProbeController.LearningRead pending = f.controller.learningRead("record", B, b::add);
        f.controller.cancelLearningRead(first); f.controller.cancelLearningRead(pending);
        assertNull("The running ticket must release its page callback", field(first, "completion"));
        assertNull(field(pending, "completion"));
        f.controller.learningRead("record", C, c::add);
        assertEquals("Cancellation must not release the physical lane", 1, f.reads.jobs.size());
        f.reads.runOne();
        assertTrue("An executor task cancelled before entry must not start Binder", f.wallet.reads.isEmpty());
        assertEquals(1, f.reads.jobs.size());
        f.reads.runOne();
        assertEquals(List.of(C), f.wallet.reads);
        assertTrue(a.isEmpty()); assertTrue(b.isEmpty()); assertEquals(1, c.size());
    }

    @Test public void cancellationCannotReleaseAnEnteredBinderCallOrOverlapTheNextRead() throws Exception {
        var worker = Executors.newSingleThreadExecutor(); Fixture f = new Fixture(worker);
        f.wallet.blockedRead = A;
        List<Bundle> abandoned = new ArrayList<>(), latest = new ArrayList<>();
        try {
            ProbeController.LearningRead first = f.controller.learningRead("record", A, abandoned::add);
            assertTrue(f.wallet.readEntered.await(5, TimeUnit.SECONDS));
            ProbeController.LearningRead waiting = f.controller.learningRead("record", B, abandoned::add);
            f.controller.cancelLearningRead(first); f.controller.cancelLearningRead(waiting);
            f.controller.learningRead("record", C, latest::add);
            assertEquals(List.of(A), f.wallet.reads);
            assertTrue(((AsyncLane) field(f.controller, "learningReadLane")).occupied());
            f.wallet.readRelease.countDown(); worker.submit(() -> {}).get(5, TimeUnit.SECONDS); idle(0);
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS); idle(0);
            assertEquals(List.of(A, C), f.wallet.reads);
            assertTrue(abandoned.isEmpty()); assertEquals(1, latest.size());
        } finally {
            f.wallet.readRelease.countDown(); worker.shutdownNow();
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void leavingBrowserDropsQueuedWorkAndCannotRenderItsLateReply() throws Exception {
        Fixture f = new Fixture(); int[] changes = {0};
        LearningBrowserUi browser = f.browser(() -> changes[0]++);
        browser.activate(LearningBrowserUi.recordRoute(A));
        browser.activate(LearningBrowserUi.recordRoute(B));
        browser.activate("settings");
        int afterLeaving = changes[0];
        f.reads.runOne();
        assertTrue(f.wallet.reads.isEmpty());
        assertTrue(f.reads.jobs.isEmpty());
        assertEquals(afterLeaving, changes[0]);
        browser.resume(LearningBrowserUi.recordRoute(C)); f.reads.runOne();
        assertNotNull(cached(browser, C));
        assertEquals(List.of(C), f.wallet.reads);
    }

    @Test public void rapidBrowserNavigationKeepsOnlyTheLatestPage() throws Exception {
        Fixture f = new Fixture(); LearningBrowserUi browser = f.browser(() -> {});
        browser.activate(LearningBrowserUi.recordRoute(A));
        browser.activate(LearningBrowserUi.recordRoute(B));
        browser.activate(LearningBrowserUi.recordRoute(C));
        f.reads.runOne(); f.reads.runOne();
        assertEquals(List.of(C), f.wallet.reads);
        assertNull(cached(browser, A)); assertNull(cached(browser, B));
        assertNotNull(cached(browser, C));
    }

    @Test public void stoppedBrowserKeepsUserMutationAndDefersItsRenderingUntilResume() throws Exception {
        Fixture f = new Fixture(); int[] changes = {0};
        LearningBrowserUi browser = f.browser(() -> changes[0]++);
        browser.activate(LearningBrowserUi.recordRoute(A)); f.reads.runOne();
        action(browser, A, "revoke"); browser.suspend();
        int stopped = changes[0];
        f.actions.runOne();
        assertEquals(List.of(A), f.wallet.actions);
        assertEquals("revoked", cached(browser, A).getString("status"));
        assertEquals(stopped, changes[0]); assertTrue(f.reads.jobs.isEmpty());
        browser.resume(LearningBrowserUi.recordRoute(A));
        assertEquals(1, f.reads.jobs.size()); f.reads.runOne();
        assertEquals("revoked", cached(browser, A).getString("status"));
    }

    @Test public void activityStopAndDestroyCancelPendingPagesAndStartReloadsOnce() throws Exception {
        Fixture f = new Fixture(); set(f.app, "controller", f.controller);
        Bundle saved = new Bundle(); saved.putString("page", LearningBrowserUi.recordRoute(A));
        try (var life = Robolectric.buildActivity(MainActivity.class).create(saved).start().resume()) {
            MainActivity activity = life.get();
            LearningBrowserUi browser = (LearningBrowserUi) field(activity, "learningBrowser");
            assertEquals("Creation plus start should request the route once", 1, f.reads.jobs.size());
            activity.navigate(LearningBrowserUi.recordRoute(B), false);
            life.pause().stop(); long stopped = browser.revision();
            f.reads.runOne();
            assertEquals(stopped, browser.revision()); assertTrue(f.reads.jobs.isEmpty());
            life.start().resume();
            assertEquals(1, f.reads.jobs.size()); f.reads.runOne();
            assertEquals(List.of(B), f.wallet.reads);
            activity.navigate(LearningBrowserUi.recordRoute(A), false);
            activity.navigate(LearningBrowserUi.recordRoute(C), false);
            life.pause().stop().destroy();
            f.reads.runOne();
            assertEquals(List.of(B), f.wallet.reads);
            assertTrue(f.reads.jobs.isEmpty());
        }
    }

    @Test public void lateMutationOutsideRecentHistoryRefreshesTheVisibleRecordOnce() throws Exception {
        Fixture f = new Fixture(); LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.recordRoute(A);
        browser.activate(route); f.reads.runOne();
        action(browser, A, "revoke"); idle(20001);
        assertEquals("active", cached(browser, A).getString("status"));
        f.actions.runOne();
        assertTrue("An old target must not be inserted into the bounded recent snapshot",
                UiState.rows(f.controller.snapshot.getBundle("smart"), "learningRows").isEmpty());
        browser.observeSnapshot(f.controller.snapshot.getBundle("smart"), route);
        assertEquals("revoked", cached(browser, A).getString("status"));
        assertEquals(1, f.reads.jobs.size());
        browser.observeSnapshot(f.controller.snapshot.getBundle("smart"), route);
        assertEquals(1, f.reads.jobs.size());
        f.reads.runOne();
        assertEquals("revoked", cached(browser, A).getString("status"));
        assertTrue(f.reads.jobs.isEmpty());
    }

    @Test public void learningNotificationsAreBoundedAndOldStoreSettlementCannotReviveThem() throws Exception {
        Fixture f = new Fixture();
        for (int i = 0; i < 10; i++) {
            f.controller.learningAction("observation:notify-" + i, "revoke", 1, ignored -> {});
            f.actions.runOne();
        }
        assertEquals(8, f.controller.learningUpdatesAfter(0).size());
        for (ProbeController.LearningUpdate update : f.controller.learningUpdatesAfter(0))
            assertFalse(update.metadata().containsKey("clues"));
        f.controller.learningAction(A, "revoke", 1, ignored -> {}); idle(20001);
        f.controller.smartAction("clearLearning");
        assertTrue(f.controller.learningUpdatesAfter(0).isEmpty());
        f.actions.runOne();
        assertTrue("The pre-clear physical result belongs to the old store",
                f.controller.learningUpdatesAfter(0).isEmpty());
    }

    @Test public void malformedGroupUpdateKeepsPreviousRowsAndCanRetry() throws Exception {
        checkMalformedGroup(false);
    }

    @Test public void mixedGroupArrayCannotPartiallyPublishOrCrashTheBrowser() throws Exception {
        checkMalformedGroup(true);
    }

    private void checkMalformedGroup(boolean mixed) throws Exception {
        Fixture f = new Fixture();
        boolean[] broken = {false};
        var provider = new Wallet() {
            @Override public Bundle call(String method, String operation, Bundle input) {
                Bundle result = super.call(method, operation, input);
                if (broken[0]) {
                    if (mixed) {
                        var items = new ArrayList<android.os.Parcelable>();
                        items.add(row(C, 2, "active")); items.add(android.net.Uri.parse("content://test"));
                        result.putParcelableArrayList("rows", items);
                    } else result.putString("rows", "unavailable");
                }
                return result;
            }
        };
        provider.rows.put(A, row(A, 1, "active"));
        ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, provider);
        LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.groupRoute("radio");
        browser.activate(route); f.reads.runOne();
        Object state = ((Map<?,?>)field(browser, "reads")).get("group:radio");
        broken[0] = true; browser.activate(route); f.reads.runOne();
        assertEquals(false, field(state, "loaded"));
        assertEquals(1, field(state, "total"));
        assertNull(cached(browser, C));
        assertFalse(((String)field(state, "message")).isBlank());
        broken[0] = false; provider.rows.clear();
        browser.activate(route); f.reads.runOne();
        assertEquals(true, field(state, "loaded")); assertEquals(0, field(state, "total"));
    }

    @Test public void failedSaveReplyCannotPublishItsUncommittedLearningRow() throws Exception {
        Fixture f = new Fixture();
        var provider = new Wallet() {
            @Override public Bundle call(String method, String operation, Bundle input) {
                Bundle result = super.call(method, operation, input);
                if (operation.equals("learningAction")) result.putString("code", "SAVE_FAILED");
                return result;
            }
        };
        ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, provider);
        var browser = f.browser(() -> {});
        browser.activate(LearningBrowserUi.recordRoute(A)); f.reads.runOne();
        action(browser,A,"revoke"); f.actions.runOne();
        assertEquals("active", cached(browser,A).getString("status"));
        assertTrue(f.controller.learningUpdatesAfter(0).isEmpty());
    }


    @Test public void coalescedWalletChangesRetireCachedRecordBeforeItsNextRead() throws Exception {
        Fixture f = new Fixture();
        LearningBrowserUi browser = f.browser(() -> {});
        String route = LearningBrowserUi.recordRoute(A);
        browser.observeSnapshot(f.controller.snapshot.getBundle("smart"), route);
        browser.activate(route); f.reads.runOne(); assertNotNull(cached(browser, A));
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true);
        Bundle original = new Bundle(f.controller.snapshot), other = new Bundle(original);
        other.putString("generation","replacement");
        accept.invoke(f.controller, other); accept.invoke(f.controller, original);
        browser.observeSnapshot(original.getBundle("smart"), route);
        assertNull(cached(browser, A));
        assertEquals(1, f.reads.jobs.size()); f.reads.runOne();
        assertNotNull(cached(browser, A));
    }

}
