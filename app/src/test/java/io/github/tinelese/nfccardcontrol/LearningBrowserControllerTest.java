package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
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
import java.util.function.Consumer;

/** Browser IPC must stay independent of visible UI work, including after its UI deadline. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningBrowserControllerTest {
    private static final String FIRST = "observation:11111111-1111-1111-1111-111111111111";
    private static final String SECOND = "protocol:22222222222222222222222222222222";

    private static void idle(long millis) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();

        @Override public void execute(Runnable command) { jobs.addLast(command); }

        void runOne() throws Exception {
            assertFalse("The call must first be queued away from the main thread", jobs.isEmpty());
            ExecutorService worker = Executors.newSingleThreadExecutor();
            try {
                worker.submit(jobs.removeFirst()).get(5, TimeUnit.SECONDS);
            } finally {
                worker.shutdownNow();
                assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            }
            idle(0);
        }
    }

    private record Call(String operation, Bundle input, boolean mainThread) {}

    private static Bundle row(String id, long revision, String status) {
        Bundle row = new Bundle();
        row.putString("id", id);
        row.putString("name", "测试卡片");
        row.putString("status", status);
        row.putLong("revision", revision);
        row.putLong("wall", 1000);
        return row;
    }

    private static Bundle reply(String code) {
        Bundle response = new Bundle();
        response.putInt("protocol", Contract.PROTOCOL);
        response.putString("code", code);
        return response;
    }

    private static final class Wallet extends ContentProvider {
        final List<Call> calls = new CopyOnWriteArrayList<>();
        final CountDownLatch actionEntered = new CountDownLatch(1);
        final CountDownLatch actionRelease = new CountDownLatch(1);
        volatile boolean blockAction, wrongProtocol, throwConnection, detailedAction;
        String damagedList;
        volatile String actionCode = "OK";
        volatile String smartCode = "OK", smartMessage = "学习操作已完成";
        volatile long generation, actionGeneration = Long.MIN_VALUE;

        Bundle snapshot() {
            Bundle result = reply("OK");
            Bundle smart = new Bundle();
            result.putString("generation", "test-wallet-process");
            smart.putLong("learningGeneration", generation);
            smart.putBoolean("learningClearPending",false);
            smart.putParcelableArrayList("learningRows", new ArrayList<>(List.of(
                    row(FIRST, 1, "active"), row(SECOND, 1, "active"))));
            result.putBundle("smart", smart);
            result.putParcelableArrayList("cards", new ArrayList<Bundle>());
            if (damagedList != null) {
                var mixed = new ArrayList<android.os.Parcelable>();
                mixed.add(row(FIRST, 1, "active")); mixed.add(android.net.Uri.parse("content://invalid-row"));
                if (damagedList.equals("cards")) result.putParcelableArrayList("cards", mixed);
                else if (damagedList.equals("learningRows")) smart.putParcelableArrayList("learningRows", mixed);
                else {
                    Bundle control = new Bundle(); control.putParcelableArrayList("history", mixed);
                    result.putBundle("control", control);
                }
            }
            return result;
        }

        @Override public Bundle call(String method, String operation, Bundle input) {
            assertEquals(Contract.RPC, method);
            calls.add(new Call(operation, new Bundle(input),
                    Looper.myLooper() == Looper.getMainLooper()));
            assertEquals(Contract.PROTOCOL, input.getInt("protocol"));
            if (throwConnection) throw new IllegalStateException("synthetic disconnected provider");
            Bundle result = reply("OK");
            result.putLong("learningGeneration", generation);
            if ("learningAction".equals(operation)) {
                if (actionGeneration != Long.MIN_VALUE)
                    result.putLong("learningGeneration", actionGeneration);
                actionEntered.countDown();
                if (blockAction) {
                    try {
                        if (!actionRelease.await(10, TimeUnit.SECONDS))
                            throw new IllegalStateException("test did not release learning action");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                result.putString("code", actionCode);
                result.putString("message", "CONFLICT".equals(actionCode) ? "两张卡片需要复核" : "学习操作已完成");
                result.putBundle("row", row(input.getString("id"), input.getLong("revision") + 1,
                        "CONFLICT".equals(actionCode) ? "conflict"
                                : "revoke".equals(input.getString("action")) ? "revoked" : "active"));
                if (detailedAction) {
                    Bundle detail = result.getBundle("row");
                    detail.putString("aid", "A000000001");
                    detail.putString("source", "保存的原始观察");
                    detail.putString("summary", "Wi-Fi 1 项");
                    detail.putString("detail", "已撤销原记录");
                    detail.putString("protocolRefId", SECOND);
                    detail.putLong("protocolRefRevision", 7);
                    detail.putBoolean("canRevoke", false);
                    detail.putBoolean("canRestore", true);
                    Bundle clue = new Bundle();
                    clue.putString("ssid", "synthetic-private-ssid");
                    detail.putParcelableArrayList("clues", new ArrayList<>(List.of(clue)));
                    detail.putParcelableArrayList("conflicts", new ArrayList<>(List.of(clue)));
                    detail.putString("raw", "synthetic-raw-frame");
                    detail.putByteArray("events", new byte[] {1, 2, 3});
                    detail.putBoolean("detailComplete", true);
                }
                if ("CONFLICT".equals(actionCode))
                    result.putParcelableArrayList("conflicts", new ArrayList<>(List.of(
                            row(SECOND, 2, "conflict"))));
            } else if ("learningRead".equals(operation)) {
                if ("record".equals(input.getString("kind")))
                    result.putBundle("row", row(input.getString("id"), 1, "active"));
                else result.putParcelableArrayList("rows", new ArrayList<>(List.of(row(FIRST, 1, "active"))));
            } else if ("snapshot".equals(operation)) result = snapshot();
            else if ("simpleSwipe".equals(operation)) result.putBoolean("enabled", input.getBoolean("enabled"));
            else if ("clearLearning".equals(operation) || "learnExplicit".equals(operation)) {
                result.putString("code", smartCode);
                result.putString("message", smartMessage);
            }
            if (wrongProtocol) result.putInt("protocol", -1);
            return result;
        }

        long count(String operation) {
            return calls.stream().filter(call -> operation.equals(call.operation())).count();
        }

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String s, String[] a) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String s, String[] a) { return 0; }
    }

    private static final class Fixture {
        final ProbeApp app = (ProbeApp) RuntimeEnvironment.getApplication();
        final Queue wallet = new Queue(), snapshots = new Queue(), root = new Queue(),
                framework = new Queue(), status = new Queue(), config = new Queue(),
                uiRead = new Queue(), copy = new Queue(), environment = new Queue(),
                reads = new Queue(), actions = new Queue();
        final Wallet provider = new Wallet();
        final ProbeController controller;

        Fixture() { this(null); }

        Fixture(Executor actionWorker) {
            ShadowContentResolver.registerProviderInternal(Contract.AUTHORITY, provider);
            controller = new ProbeController(app, wallet, snapshots, root, framework, status,
                    config, uiRead, copy, environment, reads,
                    actionWorker == null ? actions : actionWorker);
            controller.snapshot = provider.snapshot();
        }

        Bundle firstRow() {
            return UiState.rows(controller.snapshot.getBundle("smart"), "learningRows").get(0);
        }
    }

    private static Consumer<Bundle> collect(List<Bundle> output) {
        return value -> {
            assertSame("All browser completions belong to the UI thread",
                    Looper.getMainLooper(), Looper.myLooper());
            output.add(value);
        };
    }

    @Test public void passiveReadsAreOffMainAndDoNotUseFeedbackOrMutationLanes() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> results = new ArrayList<>();
        f.controller.learningRead("record", FIRST, collect(results));
        assertEquals(1, f.reads.jobs.size());
        assertTrue(results.isEmpty());
        assertTrue(f.controller.tasks.running.isEmpty());
        assertEquals("", f.controller.tasks.text);
        assertFalse(f.controller.busy);
        assertTrue(f.wallet.jobs.isEmpty());
        assertTrue(f.snapshots.jobs.isEmpty());
        assertTrue(f.environment.jobs.isEmpty());
        f.reads.runOne();
        assertEquals("OK", results.get(0).getString("code"));
        assertEquals(FIRST, results.get(0).getBundle("row").getString("id"));
        assertEquals(1, f.provider.calls.size());
        assertEquals("learningRead", f.provider.calls.get(0).operation());
        assertFalse(f.provider.calls.get(0).mainThread());
        assertEquals("record", f.provider.calls.get(0).input().getString("kind"));
    }

    @Test public void rapidNavigationKeepsOnlyLatestWaitingReadAndCompletesSupersededOnes() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> first = new ArrayList<>(), replaced = new ArrayList<>(), latest = new ArrayList<>();
        f.controller.learningRead("record", FIRST, collect(first));
        f.controller.learningRead("group", "radio", collect(replaced));
        f.controller.learningRead("group", "pending", collect(latest));
        assertEquals("SUPERSEDED", replaced.get(0).getString("code"));
        assertEquals(1, f.reads.jobs.size());
        f.reads.runOne();
        assertEquals("OK", first.get(0).getString("code"));
        assertEquals(1, f.reads.jobs.size());
        f.reads.runOne();
        assertEquals(1, latest.size());
        assertTrue(latest.get(0).containsKey("rows"));
        assertEquals(List.of(FIRST, "pending"), f.provider.calls.stream()
                .map(call -> call.input().getString("id")).toList());
        assertEquals(1, replaced.size());
        assertEquals("", f.controller.tasks.text);
    }

    @Test public void pendingAndSampleArchivesAreReadableButCannotBecomeMutationCommands() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> reads = new ArrayList<>(), rejected = new ArrayList<>();
        for (String id : List.of("pending:stable-contact", "sample:stable-sample")) {
            f.controller.learningRead("record", id, collect(reads));
            f.reads.runOne();
            f.controller.learningAction(id, "revoke", 1, collect(rejected));
        }
        assertEquals(2, reads.size());
        assertTrue(reads.stream().allMatch(reply -> "OK".equals(reply.getString("code"))));
        assertEquals(2, rejected.size());
        assertTrue(rejected.stream().noneMatch(reply -> "OK".equals(reply.getString("code"))));
        assertTrue(f.actions.jobs.isEmpty());
        assertEquals(0, f.provider.count("learningAction"));
    }

    @Test public void offMainRequestsMarshalAllStateAndCompletionsToMain() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> reads = new ArrayList<>();
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            caller.submit(() -> f.controller.learningRead("record", FIRST, collect(reads)))
                    .get(5, TimeUnit.SECONDS);
            assertTrue(f.reads.jobs.isEmpty());
            idle(0);
            assertEquals(1, f.reads.jobs.size());
            f.reads.runOne();
            assertEquals("OK", reads.get(0).getString("code"));
        } finally {
            caller.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void duplicateActionDoesNotQueueOrReplaceItsFeedback() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> done = new ArrayList<>(), duplicates = new ArrayList<>();
        f.controller.learningAction(FIRST, "revoke", 1, collect(done));
        long feedback = f.controller.tasks.feedbackId;
        for (int i = 0; i < 20; i++)
            f.controller.learningAction(FIRST, "restore", 1, collect(duplicates));
        assertEquals(1, f.actions.jobs.size());
        assertEquals(1, f.controller.tasks.running.size());
        assertEquals(feedback, f.controller.tasks.feedbackId);
        assertTrue(f.controller.tasks.selected.startsWith("learning:"));
        assertTrue(f.controller.tasks.selected.length() < 64);
        assertFalse(f.controller.busy);
        assertEquals(20, duplicates.size());
        assertTrue(duplicates.stream().allMatch(reply -> "IN_FLIGHT".equals(reply.getString("code"))));
        f.actions.runOne();
        assertEquals(1, f.provider.count("learningAction"));
        assertEquals("revoke", f.provider.calls.get(0).input().getString("action"));
        assertEquals(1, f.provider.calls.get(0).input().getLong("revision"));
        assertEquals("OK", done.get(0).getString("code"));
        assertEquals("revoked", f.firstRow().getString("status"));
        assertTrue(f.controller.tasks.running.isEmpty());
    }

    @Test public void differentRecordsQueueSeriallyAndQueueSizeIsBounded() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> done = new ArrayList<>(), overflow = new ArrayList<>();
        for (int i = 0; i < 8; i++)
            f.controller.learningAction("protocol:" + i, "revoke", 1, collect(done));
        f.controller.learningAction("protocol:overflow", "revoke", 1, collect(overflow));
        assertEquals("QUEUE_FULL", overflow.get(0).getString("code"));
        assertEquals(1, f.actions.jobs.size());
        assertEquals(8, f.controller.tasks.running.size());
        for (int i = 0; i < 8; i++) {
            f.actions.runOne();
            assertEquals(i + 1, done.size());
            assertEquals(i == 7 ? 0 : 1, f.actions.jobs.size());
        }
        assertEquals(8, f.provider.count("learningAction"));
        assertTrue(f.controller.tasks.running.isEmpty());
    }

    @Test public void normalProtocolConfirmationHasTimeToFinishBeforeUiDeadline() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> result = new ArrayList<>();
        f.controller.learningAction(SECOND, "restore", 1, collect(result));
        idle(15001);
        assertTrue("The normal native acknowledgement window must not look like an unknown result",
                result.isEmpty());
        assertEquals(1, f.controller.tasks.running.size());
        f.actions.runOne();
        assertEquals("OK", result.get(0).getString("code"));
        assertTrue(f.controller.tasks.running.isEmpty());
    }

    @Test public void timedOutActionHoldsPhysicalLaneWhileOtherFeaturesContinue() throws Exception {
        ExecutorService blockedWorker = Executors.newSingleThreadExecutor();
        Fixture f = new Fixture(blockedWorker);
        f.provider.blockAction = true;
        List<Bundle> result = new ArrayList<>(), duplicates = new ArrayList<>(), read = new ArrayList<>();
        try {
            f.controller.learningAction(FIRST, "revoke", 1, collect(result));
            assertTrue(f.provider.actionEntered.await(5, TimeUnit.SECONDS));
            idle(20001);
            assertEquals("TIMEOUT", result.get(0).getString("code"));
            assertTrue(result.get(0).getString("message").contains("结果未知"));
            assertFalse(f.controller.busy);
            f.controller.learningAction(FIRST, "revoke", 1, collect(duplicates));
            assertEquals("IN_FLIGHT", duplicates.get(0).getString("code"));
            assertEquals(1, f.provider.count("learningAction"));

            f.controller.learningRead("group", "radio", collect(read));
            f.controller.refresh();
            f.controller.smartAction("smartRefresh");
            f.controller.copyDiagnostics();
            f.controller.refreshOverlayPermission();
            f.controller.setSimpleSwipe(true);
            assertEquals(1, f.reads.jobs.size());
            assertEquals(1, f.snapshots.jobs.size());
            assertEquals(1, f.environment.jobs.size());
            assertEquals(1, f.copy.jobs.size());
            assertEquals(1, f.uiRead.jobs.size());
            assertEquals(1, f.wallet.jobs.size());
            f.reads.runOne();
            f.snapshots.runOne();
            f.environment.runOne();
            f.copy.runOne();
            f.uiRead.runOne();
            f.wallet.runOne();
            assertEquals("OK", read.get(0).getString("code"));
            assertTrue(f.controller.snapshot.getBoolean("simpleSwipeEnabled"));
            assertFalse(f.controller.busy);
            assertTrue(f.provider.calls.stream().noneMatch(Call::mainThread));

            f.provider.actionRelease.countDown();
            blockedWorker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            idle(0);
            assertEquals("Timeout completion must not be delivered a second time", 1, result.size());
            assertEquals("Late physical success still refreshes the visible record", "revoked",
                    f.firstRow().getString("status"));
            assertEquals(2, f.firstRow().getLong("revision"));
        } finally {
            f.provider.actionRelease.countDown();
            blockedWorker.shutdownNow();
            assertTrue(blockedWorker.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void waitingActionsExpireWithoutBeingSentAndDoNotReleaseRunningRecord() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> first = new ArrayList<>(), second = new ArrayList<>();
        f.controller.learningAction(FIRST, "revoke", 1, collect(first));
        f.controller.learningAction(SECOND, "restore", 1, collect(second));
        idle(20001);
        assertEquals("TIMEOUT", first.get(0).getString("code"));
        assertEquals("NOT_SENT", second.get(0).getString("code"));
        assertEquals(1, f.actions.jobs.size());
        f.actions.runOne();
        assertEquals(1, f.provider.count("learningAction"));
        assertEquals(1, first.size());
        assertEquals(1, second.size());
        assertTrue(f.actions.jobs.isEmpty());
    }

    @Test public void actionInvalidatesOlderBrowserAndSnapshotReads() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> oldRead = new ArrayList<>();
        f.controller.learningRead("record", FIRST, collect(oldRead));
        f.controller.refresh();
        f.controller.learningAction(FIRST, "revoke", 1, ignored -> {});
        f.actions.runOne();
        f.reads.runOne();
        f.snapshots.runOne();
        assertEquals("STALE", oldRead.get(0).getString("code"));
        assertFalse(oldRead.get(0).containsKey("row"));
        assertEquals(2, f.firstRow().getLong("revision"));
        assertEquals("revoked", f.firstRow().getString("status"));

        // Even a later unrelated snapshot with an older per-record revision cannot roll it back.
        f.controller.refresh();
        f.snapshots.runOne();
        assertEquals(2, f.firstRow().getLong("revision"));
        assertEquals("revoked", f.firstRow().getString("status"));
    }

    @Test public void conflictsReturnBothCardsAndUpdateTheirSnapshotRevisions() throws Exception {
        Fixture f = new Fixture();
        f.provider.actionCode = "CONFLICT";
        List<Bundle> result = new ArrayList<>();
        f.controller.learningAction(FIRST, "restore", 1, collect(result));
        f.actions.runOne();
        assertEquals("CONFLICT", result.get(0).getString("code"));
        assertEquals(SECOND, UiState.rows(result.get(0), "conflicts").get(0).getString("id"));
        for (Bundle row : UiState.rows(f.controller.snapshot.getBundle("smart"), "learningRows")) {
            assertEquals(2, row.getLong("revision"));
            assertEquals("conflict", row.getString("status"));
        }
        assertEquals("两张卡片需要复核", f.controller.tasks.text);
    }

    @Test public void actionDetailStaysInCallbackWhileSnapshotKeepsOnlyMetadata() throws Exception {
        Fixture f = new Fixture();
        f.provider.detailedAction = true;
        List<Bundle> result = new ArrayList<>();
        f.controller.learningAction(FIRST, "revoke", 1, collect(result));
        f.actions.runOne();
        Bundle full = result.get(0).getBundle("row");
        assertTrue(full.containsKey("clues"));
        assertTrue(full.containsKey("conflicts"));
        assertTrue(full.containsKey("raw"));
        assertEquals("synthetic-private-ssid", UiState.rows(full, "clues").get(0).getString("ssid"));
        for (String key : List.of("clues", "conflicts", "raw", "events", "detailComplete"))
            assertFalse("A frequent snapshot must never inherit full details: " + key,
                    f.firstRow().containsKey(key));
        assertEquals("A000000001", f.firstRow().getString("aid"));
        assertEquals("保存的原始观察", f.firstRow().getString("source"));
        assertEquals("Wi-Fi 1 项", f.firstRow().getString("summary"));
        assertEquals("已撤销原记录", f.firstRow().getString("detail"));
        assertEquals(SECOND, f.firstRow().getString("protocolRefId"));
        assertEquals(7, f.firstRow().getLong("protocolRefRevision"));
        assertTrue(f.firstRow().getBoolean("canRestore"));
        assertFalse(f.firstRow().getBoolean("canRevoke"));
        assertEquals(0, f.firstRow().getLong("learningGeneration"));
        f.controller.refresh();
        f.snapshots.runOne();
        assertEquals(2, f.firstRow().getLong("revision"));
        assertFalse(f.firstRow().containsKey("clues"));
        assertTrue("Snapshot filtering must not mutate the browser result", full.containsKey("clues"));
    }

    @Test public void newLearningGenerationDropsOlderReadsActionsAndQueuedMutations() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> oldRead = new ArrayList<>(), active = new ArrayList<>(), queued = new ArrayList<>();
        f.controller.learningRead("record", FIRST, collect(oldRead));
        f.controller.learningAction(FIRST, "revoke", 1, collect(active));
        f.controller.learningAction(SECOND, "restore", 1, collect(queued));
        f.provider.generation = 1;
        f.controller.refresh();
        f.snapshots.runOne();
        f.actions.runOne();
        f.reads.runOne();
        assertEquals("STALE", active.get(0).getString("code"));
        assertFalse(active.get(0).containsKey("row"));
        assertEquals("STALE", queued.get(0).getString("code"));
        assertEquals("STALE", oldRead.get(0).getString("code"));
        assertEquals("No queued mutation may cross a learning reset", 1,
                f.provider.count("learningAction"));
        assertEquals("active", f.firstRow().getString("status"));
        assertEquals(1, f.firstRow().getLong("revision"));
        assertEquals(1, f.controller.snapshot.getBundle("smart").getLong("learningGeneration"));
    }

    @Test public void reorderedSnapshotKeepsNewerRevisionsAndTheIncomingMembershipAndOrder() throws Exception {
        Fixture f = new Fixture();
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true);
        Bundle old = f.provider.snapshot();
        old.getBundle("smart").putParcelableArrayList("learningRows",
            new ArrayList<>(List.of(row("a",5,"active"),row("b",2,"revoked"),row("gone",9,"revoked"))));
        accept.invoke(f.controller, old);
        Bundle next = f.provider.snapshot();
        next.getBundle("smart").putParcelableArrayList("learningRows",
            new ArrayList<>(List.of(row("b",1,"active"),row("new",1,"active"),row("a",4,"pending"))));
        accept.invoke(f.controller,next);
        var actual = UiState.rows(f.controller.snapshot.getBundle("smart"),"learningRows");
        assertEquals(List.of("b","new","a"),actual.stream().map(r -> r.getString("id")).toList());
        assertEquals(List.of(2L,1L,5L),actual.stream().map(r -> r.getLong("revision")).toList());
    }
    @Test public void revisionMergeNeverCrossesGenerationAndOldGenerationCannotRollBackSnapshot() throws Exception {
        Fixture f = new Fixture();
        f.controller.learningAction(FIRST, "revoke", 1, ignored -> {});
        f.actions.runOne();
        assertEquals(2, f.firstRow().getLong("revision"));
        f.provider.generation = 1;
        f.controller.refresh();
        f.snapshots.runOne();
        assertEquals("active", f.firstRow().getString("status"));
        assertEquals("A new generation is not compared against old row revisions", 1,
                f.firstRow().getLong("revision"));
        f.provider.generation = 0;
        f.controller.refresh();
        f.snapshots.runOne();
        assertEquals(1, f.controller.snapshot.getBundle("smart").getLong("learningGeneration"));
        assertEquals("active", f.firstRow().getString("status"));
    }

    @Test public void projectionRemovalAndRelinkingAreIndependentOfRadioRevision() throws Exception {
        Fixture f = new Fixture();
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true);
        Bundle local = row(FIRST, 8, "revoked");
        local.putString("summary", "Wi-Fi 4 · 已保存协议关联"); local.putString("radioSummary", "Wi-Fi 4");
        local.putString("protocolSummary", "已保存协议关联");
        local.putLong("protocolHistoryGeneration", 1); local.putLong("protocolHistoryRevision", 1);
        local.putString("protocolRefId", "r1"); local.putLong("protocolRefRevision", 2);
        Bundle remote = row(FIRST, 7, "active");
        remote.putString("radioSummary", "Wi-Fi 2"); remote.putString("summary", "Wi-Fi 2");
        remote.putLong("protocolHistoryGeneration", 1); remote.putLong("protocolHistoryRevision", 2);
        for (Bundle version : List.of(local, remote, local)) {
            Bundle snapshot = f.provider.snapshot();
            snapshot.getBundle("smart").putParcelableArrayList("learningRows", new ArrayList<>(List.of(new Bundle(version))));
            accept.invoke(f.controller, snapshot);
        }
        Bundle result = f.firstRow();
        assertEquals(8, result.getLong("revision")); assertEquals("revoked", result.getString("status"));
        assertEquals(2, result.getLong("protocolHistoryRevision")); assertFalse(result.containsKey("protocolRefId"));
        assertEquals("Wi-Fi 4", result.getString("summary"));
        remote.putLong("protocolHistoryRevision", 3); remote.putString("protocolRefId", "r2");
        remote.putLong("protocolRefRevision", 1); remote.putString("protocolSummary", "已保存协议关联");
        Bundle snapshot = f.provider.snapshot();
        snapshot.getBundle("smart").putParcelableArrayList("learningRows", new ArrayList<>(List.of(remote)));
        accept.invoke(f.controller, snapshot);
        assertEquals("r2", f.firstRow().getString("protocolRefId"));
        assertEquals("Wi-Fi 4 · 已保存协议关联", f.firstRow().getString("summary"));
    }

    @Test public void clearAndResponseGenerationProtectBeforeNewSnapshotHasArrived() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> beforeClear = new ArrayList<>(), mismatched = new ArrayList<>(), read = new ArrayList<>();
        f.controller.learningAction(FIRST, "revoke", 1, collect(beforeClear));
        f.controller.smartAction("clearLearning");
        f.wallet.runOne();
        f.actions.runOne();
        assertEquals("STALE", beforeClear.get(0).getString("code"));
        assertFalse(beforeClear.get(0).containsKey("row"));
        assertEquals(1, f.firstRow().getLong("revision"));

        f.provider.actionGeneration = 1;
        f.controller.learningAction(FIRST, "revoke", 1, collect(mismatched));
        f.actions.runOne();
        assertEquals("STALE", mismatched.get(0).getString("code"));
        assertFalse(mismatched.get(0).containsKey("row"));
        f.provider.generation = 1;
        f.controller.learningRead("record", FIRST, collect(read));
        f.reads.runOne();
        assertEquals("STALE", read.get(0).getString("code"));
        assertFalse(read.get(0).containsKey("row"));
    }

    @Test public void pendingClearKeepsPreciseMessageAndSchedulesOneVisibleRefresh() throws Exception {
        Fixture f = new Fixture();
        Runnable visible = () -> {};
        f.controller.subscribe(visible);
        try {
            idle(0);
            f.snapshots.runOne();
            f.provider.smartCode = "PENDING";
            f.provider.smartMessage = "本地学习已持久清空，协议记录仍在等待清空回执";
            f.controller.smartAction("clearLearning");
            f.wallet.runOne();
            assertFalse(f.controller.busy);
            assertEquals(f.provider.smartMessage, f.controller.message);
            assertEquals(f.provider.smartMessage, f.controller.tasks.text);
            idle(599);
            assertTrue(f.snapshots.jobs.isEmpty());
            idle(1);
            assertEquals(1, f.snapshots.jobs.size());
            f.snapshots.runOne();
            assertEquals("已清空本模块学习，保留小米位置配置",f.controller.message);
            assertEquals(2, f.provider.count("snapshot"));
            assertEquals(1, f.provider.count("clearLearning"));
        } finally {
            f.controller.unsubscribe(visible);
        }
    }

    @Test public void pendingForOtherSmartOperationsDoesNotScheduleClearRefresh() throws Exception {
        Fixture f = new Fixture();
        Runnable visible = () -> {};
        f.controller.subscribe(visible);
        try {
            idle(0);
            f.snapshots.runOne();
            f.provider.smartCode = "PENDING";
            f.provider.smartMessage = "现场学习尚未确认";
            f.controller.learnCard("A000000001");
            f.wallet.runOne();
            assertFalse(f.controller.busy);
            assertEquals(f.provider.smartMessage, f.controller.message);
            idle(600);
            assertTrue("Only clearLearning PENDING gets the immediate refresh",
                    f.snapshots.jobs.isEmpty());
            assertEquals(1, f.provider.count("snapshot"));
        } finally {
            f.controller.unsubscribe(visible);
        }
    }

    @Test public void badRequestsAndProtocolFailuresFinishWithoutUnexpectedWork() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> invalid = new ArrayList<>(), read = new ArrayList<>(), action = new ArrayList<>();
        f.controller.learningRead("group", "all", collect(invalid));
        f.controller.learningAction(FIRST, "erase", 1, collect(invalid));
        f.controller.learningAction("sample:" + "x".repeat(1024), "revoke", 1, collect(invalid));
        assertEquals(3, invalid.size());
        assertTrue(invalid.stream().allMatch(reply -> "INVALID_REQUEST".equals(reply.getString("code"))));
        assertTrue(f.reads.jobs.isEmpty());
        assertTrue(f.actions.jobs.isEmpty());
        f.provider.wrongProtocol = true;
        f.controller.learningRead("record", FIRST, collect(read));
        f.reads.runOne();
        f.controller.learningAction(FIRST, "revoke", 1, collect(action));
        f.actions.runOne();
        assertEquals("MODULE_OFF", read.get(0).getString("code"));
        assertEquals("MODULE_OFF", action.get(0).getString("code"));
        assertTrue(f.controller.tasks.running.isEmpty());
        assertEquals(1, f.firstRow().getLong("revision"));
    }

    @Test public void connectionFailureCompletesOnceAndReleasesOnlyTheSettledRecord() throws Exception {
        Fixture f = new Fixture();
        f.provider.throwConnection = true;
        List<Bundle> results = new ArrayList<>();
        f.controller.learningAction(FIRST, "revoke", 1, collect(results));
        f.actions.runOne();
        assertEquals("CONNECTION", results.get(0).getString("code"));
        assertTrue(results.get(0).getString("message").contains("结果未知"));
        assertTrue(f.controller.tasks.running.isEmpty());
        f.provider.throwConnection = false;
        f.controller.learningAction(FIRST, "revoke", 1, collect(results));
        f.actions.runOne();
        assertEquals(2, results.size());
        assertEquals("OK", results.get(1).getString("code"));
        assertEquals(2, f.provider.count("learningAction"));
    }

    @Test public void readTimeoutDoesNotDropWaitingCallbackOrQueueOverPhysicalCall() throws Exception {
        Fixture f = new Fixture();
        List<Bundle> active = new ArrayList<>(), waiting = new ArrayList<>(), later = new ArrayList<>();
        f.controller.learningRead("record", FIRST, collect(active));
        f.controller.learningRead("group", "radio", collect(waiting));
        idle(15001);
        assertEquals("TIMEOUT", active.get(0).getString("code"));
        assertEquals("TIMEOUT", waiting.get(0).getString("code"));
        f.controller.learningRead("group", "pending", collect(later));
        assertEquals(1, f.reads.jobs.size());
        f.reads.runOne();
        assertEquals(1, active.size());
        assertEquals(1, waiting.size());
        assertEquals(1, f.reads.jobs.size());
        f.reads.runOne();
        assertEquals("OK", later.get(0).getString("code"));
        assertEquals(2, f.provider.count("learningRead"));
    }

    @Test public void anotherWalletCannotCompleteThePreviousPendingClear() throws Exception {
        Fixture f = new Fixture();
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true);
        accept.invoke(f.controller, f.provider.snapshot());
        f.provider.smartCode = "PENDING";
        f.provider.smartMessage = "等待原档案完成清空";
        f.controller.smartAction("clearLearning"); f.wallet.runOne();
        Bundle replacement = f.provider.snapshot(); replacement.putString("generation","other-wallet");
        accept.invoke(f.controller, replacement);
        assertNotEquals("已清空本模块学习，保留小米位置配置", f.controller.message);
        assertNotEquals(f.provider.smartMessage, f.controller.message);
        assertEquals(f.controller.message, f.controller.tasks.text);
    }

    @Test public void aLateClearReplyCannotStartTrackingTheNewWallet() throws Exception {
        Fixture f = new Fixture();
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true); accept.invoke(f.controller, f.provider.snapshot());
        f.provider.smartCode = "PENDING"; f.provider.smartMessage = "等待原档案完成清空";
        f.controller.smartAction("clearLearning");
        Bundle other = f.provider.snapshot(); other.putString("generation", "replacement");
        accept.invoke(f.controller, other); f.wallet.runOne(); accept.invoke(f.controller, other);
        assertFalse(f.controller.busy);
        assertNotEquals("已清空本模块学习，保留小米位置配置", f.controller.message);
        assertNotEquals(f.provider.smartMessage, f.controller.message);
        assertEquals(f.controller.message, f.controller.tasks.text);
    }

    @Test public void updatedClearReceiptAlsoFinishesTheVisiblePendingMessage() throws Exception {
        Fixture f = new Fixture();
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true); accept.invoke(f.controller, f.provider.snapshot());
        f.provider.smartCode = "PENDING"; f.provider.smartMessage = "等待原档案完成清空";
        f.controller.smartAction("clearLearning"); f.wallet.runOne();
        accept.invoke(f.controller, f.provider.snapshot());
        assertEquals("已清空本模块学习，保留小米位置配置", f.controller.tasks.text);
        assertEquals(f.controller.message, f.controller.tasks.text);
    }


    @Test public void archiveCommandsCarryTheOwnershipShownWhenTheRequestBegan() throws Exception {
        Fixture f = new Fixture();
        f.controller.learningRead("record", FIRST, ignored -> {}); f.reads.runOne();
        f.controller.learningAction(FIRST, "revoke", 1, ignored -> {}); f.actions.runOne();
        f.controller.learnCard("A000000001"); f.wallet.runOne();
        f.controller.smartAction("clearLearning"); f.wallet.runOne();
        assertEquals(4, f.provider.calls.size());
        for (Call call : f.provider.calls) {
            assertEquals(call.operation(), "test-wallet-process", call.input().getString("expectedWalletGeneration"));
            assertEquals(call.operation(), Long.valueOf(0), call.input().get("expectedLearningGeneration"));
        }
    }


    @Test public void malformedCardSnapshotKeepsTheLastUsableCardList() throws Exception {
        checkDamagedSnapshot("cards");
    }

    @Test public void malformedLearningSnapshotCannotPartiallyReplaceHistory() throws Exception {
        checkDamagedSnapshot("learningRows");
    }

    @Test public void malformedTimelineSnapshotKeepsTheLastUsableDiagnostics() throws Exception {
        checkDamagedSnapshot("history");
    }

    private void checkDamagedSnapshot(String field) throws Exception {
        Fixture f = new Fixture();
        Bundle previous = f.controller.snapshot;
        f.provider.damagedList = field;
        f.controller.refresh(); f.snapshots.runOne();
        assertSame(previous, f.controller.snapshot);
        assertTrue(f.controller.message, f.controller.message.contains("重新刷新"));
        f.provider.damagedList = null;
        f.controller.refresh(); f.snapshots.runOne();
        assertNotSame(previous, f.controller.snapshot);
        assertEquals("卡片与连接已刷新", f.controller.message);
    }

    private Bundle savedBrowserSelection(Fixture f) {
        var selected = new Bundle(); selected.putString(FIRST, "bluetooth");
        var saved = new Bundle(); saved.putBundle("learningSelectedClues", selected);
        saved.putString("learningBrowserWallet", "test-wallet-process");
        saved.putLong("learningBrowserGeneration", f.provider.generation);
        return saved;
    }

    @Test public void failedClearKeepsTheUsersSelectionInTheSameArchive() throws Exception {
        Fixture f = new Fixture();
        var browser = new LearningBrowserUi(f.app, f.controller, ignored -> {}, () -> {});
        browser.restore(savedBrowserSelection(f));
        browser.observeSnapshot(f.controller.snapshot.getBundle("smart"), "learning");
        f.provider.smartCode = "SAVE_FAILED"; f.controller.smartAction("clearLearning"); f.wallet.runOne();
        browser.observeSnapshot(f.controller.snapshot.getBundle("smart"), "learning");
        Bundle state = new Bundle(); browser.save(state);
        assertEquals("bluetooth", state.getBundle("learningSelectedClues").getString(FIRST));
    }

    @Test public void firstSnapshotOfRestoredWalletPreservesSavedSelection() throws Exception {
        Fixture f = new Fixture();
        f.controller.snapshot = new Bundle();
        var browser = new LearningBrowserUi(f.app, f.controller, ignored -> {}, () -> {});
        browser.restore(savedBrowserSelection(f));
        var accept = ProbeController.class.getDeclaredMethod("acceptSnapshot", Bundle.class);
        accept.setAccessible(true); accept.invoke(f.controller, f.provider.snapshot());
        browser.observeSnapshot(f.controller.snapshot.getBundle("smart"), "learning");
        Bundle state = new Bundle(); browser.save(state);
        assertEquals("bluetooth", state.getBundle("learningSelectedClues").getString(FIRST));
    }
}
