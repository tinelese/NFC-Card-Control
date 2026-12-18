package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Control boundaries and final admission, without treating HCI as physical acceptance. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ProtocolUpgradeFlowTest {
    private static final String A = "0102030405", B = "060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private static class ImmediateExecutor extends AbstractExecutorService {
        boolean stopped;
        public void shutdown() { stopped = true; }
        public List<Runnable> shutdownNow() { stopped = true; return List.of(); }
        public boolean isShutdown() { return stopped; }
        public boolean isTerminated() { return stopped; }
        public boolean awaitTermination(long value, TimeUnit unit) { return stopped; }
        public void execute(Runnable task) { task.run(); }
    }
    private ReaderRuntime reader;
    private ActivationController controller;
    private Context context;
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.config.putBoolean("enabled", true);
        Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.events = new ArrayList<>();
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B)));
        var provider = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        reader = new ReaderRuntime(getClass().getClassLoader());
        set(reader, "context", context); set(reader, "initState", "初始化完成");
        set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
    }
    @After public void cleanup() { if (controller != null) controller.close(); assertTrue(reader.retire()); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void field(boolean on) { reader.nativeField(on, SystemClock.elapsedRealtime()); idle(); }
    private void command(int command, long micros) {
        byte[] data = command == 0x26 || command == 0x52 ? new byte[]{(byte)command} : new byte[]{(byte)command, 0};
        byte[] packet = Repair065Test.packet(9, 3, data, micros);
        reader.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime()); idle();
    }
    private void boundary(long micros) {
        byte[] packet = Repair065Test.packet(16, 0, new byte[0], micros);
        reader.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime()); idle();
    }
    private void readConfig() throws Exception { set(reader, "checked", -1L); assertTrue(reader.enabled()); }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, SystemClock.elapsedRealtime()); idle();
    }
    private long executionSerial;
    private void stampExecution() {
        Broker.config.putString("executionEpoch", "wallet:fixture");Broker.config.putLong("executionSequence", ++executionSerial);
    }
    private void execute(String aid, String source) throws Exception {
        stampExecution();
        Broker.config.putString("executionId", UUID.randomUUID().toString());
        Broker.config.putString("executionAid", aid); Broker.config.putString("executionSource", source);
        Broker.config.putString("executionStage", "started");
        Broker.config.putString("executionSession", get(reader, "ingressId") + ":" + get(reader, "physicalSession"));
        Broker.config.putLong("executionAt", SystemClock.elapsedRealtime());
        readConfig();
    }
    private Object call(String method) throws Exception {
        Method m = ReaderRuntime.class.getDeclaredMethod(method); m.setAccessible(true); return m.invoke(reader);
    }
    private void preparation(long at) throws Exception {
        stampExecution();
        Broker.config.putString("executionId", UUID.randomUUID().toString()); Broker.config.putString("executionAid", B);
        Broker.config.putString("executionSource", "prediction"); Broker.config.putString("executionStage", "started");
        Broker.config.putString("executionSession", ""); Broker.config.putLong("executionAt", at);
        readConfig();
    }
    private JSONObject profileRow(String aid, String contact) throws Exception {
        return profileRow(aid, contact, "profiles");
    }
    private JSONObject profileRow(String aid, String contact, String collection) throws Exception {
        var profile = new ReaderProfileMatcher.Profile(aid, List.of(
            new ReaderProfileMatcher.Event(101, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(101, 9, 21000, 0x60)), collection.equals("profiles"),
            System.currentTimeMillis(), contact, EvidenceIdentity.Origin.PASSIVE);
        JSONArray events = new JSONArray();
        for (var event : profile.events()) events.put(new JSONArray().put(event.technology()).put(event.kind()).put(event.micros()).put(event.command()));
        return new JSONObject().put("aid", aid).put("events", events).put("settled", profile.settled())
            .put("wall", profile.wall()).put("seen", profile.lastSeen()).put("contact", contact).put("origin", "PASSIVE").put("trialEligible", false)
            .put("id", ReaderLearningHistory.id(collection, profile)).put("status", "active").put("reason", "")
            .put("revision", 1).put("controlId", "").put("outcome", "");
    }
    private void visitSource(String aid, String origin, long sequence) throws Exception {
        visitSource(aid, origin, sequence, "wallet:visit-source", "controlled-episode");
    }
    private void visitSource(String aid, String origin, long sequence, String epoch, String episode) throws Exception {
        Bundle source = new Bundle(); source.putString("contact", get(reader, "ingressId") + ":" + get(reader, "physicalSession"));
        source.putString("aid", aid); source.putString("origin", origin); source.putString("episode", episode);
        source.putLong("at", SystemClock.elapsedRealtime()); source.putString("epoch", epoch); source.putLong("sequence", sequence);
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(source)));
    }
    private void executionStamp(String source, String id, String epoch, long sequence, long at) throws Exception {
        executionStamp(B, source, id, epoch, sequence, at);
    }
    private void executionStamp(String aid, String source, String id, String epoch, long sequence, long at) throws Exception {
        Broker.config.putString("executionId", id); Broker.config.putString("executionAid", aid);
        Broker.config.putString("executionSource", source); Broker.config.putString("executionStage", "started");
        Broker.config.putString("executionSession", get(reader, "ingressId") + ":" + get(reader, "physicalSession"));
        Broker.config.putString("executionEpoch", epoch); Broker.config.putLong("executionSequence", sequence);
        Broker.config.putLong("executionAt", at); readConfig();
    }
    private void freshExchangeAfterExecution() throws Exception {
        command(0x52, 30000); command(0x61, 51000); hci(B);
        assertEquals("Old buffered batch remains isolated even with a new manual source", "", get(reader, "pendingAid"));
        boundary(0); command(0x52, 1000); command(0x61, 21000); hci(B);
        assertEquals(B, get(reader, "pendingAid"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
    }
    private void staleStrongSourceWithNewModelExecution(String origin) throws Exception {
        field(true); long executingAt = SystemClock.elapsedRealtime();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        // A queued execution captured its time before source publication. Receipt
        // timestamps cannot prove this stale source is newer than that execution.
        visitSource(B, origin, 5, "wallet:shared", "previous-request"); readConfig();
        // Simulate readerExecution succeeding while readerVisit(MODEL) was lost.
        executionStamp("prediction", "new-model", "wallet:shared", 6, executingAt);
        freshExchangeAfterExecution();
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
    }
    @Test public void lostModelVisitPublicationCannotReuseOlderManualPermissionForTheSameAid() throws Exception {
        staleStrongSourceWithNewModelExecution("MANUAL");
    }
    @Test public void lostModelVisitPublicationCannotReuseOlderNativeResultForTheSameAid() throws Exception {
        staleStrongSourceWithNewModelExecution("NATIVE_RESULT");
    }
    @Test public void sameManualRequestMayPersistItsSourceBeforeItsExecutionStamp() throws Exception {
        field(true); visitSource(B, "MANUAL", 5, "wallet:shared", "manual-request"); readConfig();
        executionStamp("manual", "manual-request", "wallet:shared", 6, SystemClock.elapsedRealtime());
        freshExchangeAfterExecution();
        assertEquals(1, ((List<?>)get(reader, "profiles")).size());
        assertTrue(((List<?>)get(reader, "observedProfiles")).isEmpty());
    }
    @Test public void anotherManualRequestCannotBorrowOlderManualSourcePermission() throws Exception {
        field(true); visitSource(B, "MANUAL", 5, "wallet:shared", "old-manual"); readConfig();
        executionStamp("manual", "new-manual", "wallet:shared", 6, SystemClock.elapsedRealtime());
        freshExchangeAfterExecution();
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty()); assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
    }
    private void newerIndependentSource(String origin) throws Exception {
        field(true); executionStamp("prediction", "old-model", "wallet:shared", 6, SystemClock.elapsedRealtime());
        visitSource(B, origin, 7, "wallet:shared", "new-explicit-source"); readConfig();
        freshExchangeAfterExecution();
        assertEquals(1, ((List<?>)get(reader, "profiles")).size()); assertTrue(((List<?>)get(reader, "observedProfiles")).isEmpty());
    }
    @Test public void logicallyNewerManualSourceCanSupersedeModelButNotOldPacketIsolation() throws Exception {
        newerIndependentSource("MANUAL");
    }
    @Test public void logicallyNewerNativeResultCanSupersedeModelButNotOldPacketIsolation() throws Exception {
        newerIndependentSource("NATIVE_RESULT");
    }
    @Test public void crossEpochHigherSequenceAndLaterTimeDoNotProveNewManualSelection() throws Exception {
        field(true); executionStamp("prediction", "model", "wallet:old", 6, SystemClock.elapsedRealtime());
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        visitSource(B, "MANUAL", 100, "wallet:reloaded", "manual"); readConfig();
        freshExchangeAfterExecution();
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty()); assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
    }
    @Test public void executionBoundaryCancelsOldPendingAndCannotRelabelItsCommands() throws Exception {
        field(true); command(0x26, 1000); command(0x50, 11000); command(0x60, 21000); hci(A);
        assertEquals(A, get(reader, "pendingAid"));
        execute(B, "exploration"); hci(B);
        assertEquals("", get(reader, "pendingAid"));
        assertTrue(((ProtocolTrace)get(reader, "protocolTrace")).snapshot().stream().anyMatch(e -> e.command() == 0x16000));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
    @Test public void exploratoryTargetExchangeIsRetainedWithoutIncreasingIndependentSupport() throws Exception {
        field(true); execute(B, "exploration"); command(0x26, 30000); boundary(0);
        visitSource(B, "EXPLORATION", 1);
        command(0x52, 1000); command(0x61, 21000); hci(B);
        assertEquals(B, get(reader, "pendingAid")); hci(A);
        assertEquals(B, get(reader, "nativeHciAid"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        List<ReaderProfileMatcher.Profile> observed = (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
        assertEquals(1, observed.size()); assertEquals(B, observed.get(0).aid()); assertFalse(observed.get(0).settled());
    }
    @Test public void lateExecutionStampRetractsAlreadyBufferedWeakAssociation() throws Exception {
        field(true); command(0x52, 1000); command(0x61, 21000); hci(B);
        assertEquals(B, get(reader, "pendingAid"));
        execute(B, "prediction"); assertEquals("", get(reader, "pendingAid"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
    @Test public void olderForeignOrUnboundExecutionCannotOverwriteTheNewTarget() throws Exception {
        field(true); execute(B, "exploration"); String current = (String)get(reader, "executionId");
        long at = (Long)get(reader, "executionAt");
        for (String contact : List.of("older-contact", "")) {
            Broker.config.putString("executionId", UUID.randomUUID().toString()); Broker.config.putString("executionAid", A);
            Broker.config.putString("executionSession", contact); Broker.config.putLong("executionAt", at - 1);
            readConfig(); assertEquals(current, get(reader, "executionId")); assertEquals(B, get(reader, "executionAid"));
        }
    }
    @Test public void continuousCommandsAreTrialOnlyAndLaterPhaseStillNeedsItsOwnTargetHci() throws Exception {
        field(true); command(0x26, 1000); command(0x60, 21000); hci(A); execute(B, "exploration");
        command(0x50, 31000); command(0x60, 41000); hci(B);
        assertTrue(((ReaderRuntime.RequestTrace)get(reader, "associationTrace")).snapshot().isEmpty());
        assertEquals(B, get(reader, "pendingAid")); assertEquals(true,get(reader,"pendingTrialOnly"));
        assertTrue(((ProtocolTrace)get(reader, "protocolTrace")).snapshot().stream().anyMatch(e -> e.command() == 0x16000));
        boundary(0); command(0x52, 1000); command(0x61, 21000);
        assertEquals(B, get(reader, "pendingAid"));
        assertTrue(((List<ReaderProfileMatcher.Event>)get(reader,"pendingData")).stream().noneMatch(e -> e.command()==0x16100));
        hci(B); assertEquals(B, get(reader, "pendingAid"));
        List<ReaderProfileMatcher.Event> data = (List<ReaderProfileMatcher.Event>)get(reader, "pendingData");
        assertTrue(data.stream().anyMatch(e -> e.command() == 0x16100)); assertFalse(data.stream().anyMatch(e -> e.command() == 0x16000));
    }
    @Test public void firstPacketBoundaryAllowsObservationWithoutInventingIndependentTargetSupport() throws Exception {
        field(true); execute(B, "exploration"); boundary(0); command(0x52, 1000); command(0x61, 21000); hci(B);
        assertEquals(B, get(reader, "pendingAid"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        assertTrue(((List<?>)get(reader,"profiles")).isEmpty());
        assertEquals(1,((List<?>)get(reader,"observedProfiles")).size());
    }
    @Test public void revocationIsOneWayAndOnlyRetractsItsOwnRequest() throws Exception {
        field(true); execute(B, "exploration"); Bundle old = new Bundle(Broker.config);
        Broker.config.putString("executionStage", "revoked"); readConfig();
        assertEquals("revoked", get(reader, "executionStage")); hci(A); assertEquals(A, get(reader, "nativeHciAid"));
        Broker.config.putString("executionStage", "started"); readConfig(); assertEquals("revoked", get(reader, "executionStage"));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1)); execute(A, "manual");
        String current = (String)get(reader, "executionId");
        Broker.config = old; Broker.config.putString("executionStage", "revoked"); readConfig();
        assertEquals(current, get(reader, "executionId")); assertEquals("started", get(reader, "executionStage"));
    }
    @Test public void revokedRequestSeenBeforeStartedCannotBeResurrected() throws Exception {
        stampExecution();
        field(true); Broker.config.putString("executionId", UUID.randomUUID().toString());
        Broker.config.putString("executionAid", B); Broker.config.putString("executionSource", "prediction");
        Broker.config.putString("executionSession", ""); Broker.config.putLong("executionAt", SystemClock.elapsedRealtime());
        Broker.config.putString("executionStage", "revoked"); readConfig();
        Broker.config.putString("executionStage", "started"); readConfig();
        assertEquals("", get(reader, "executionId"));
    }
    @Test public void delayedRevocationOfAnUnboundPreparationCannotBeBlockedByAge() throws Exception {
        stampExecution();
        Broker.config.putString("executionId", UUID.randomUUID().toString()); Broker.config.putString("executionAid", B);
        Broker.config.putString("executionSource", "prediction"); Broker.config.putString("executionSession", "");
        Broker.config.putString("executionStage", "started"); Broker.config.putLong("executionAt", SystemClock.elapsedRealtime()); readConfig();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(60));
        Broker.config.putString("executionStage", "revoked"); readConfig(); assertEquals("revoked", get(reader, "executionStage"));
        field(true); assertEquals("", get(reader, "boundExecutionSession"));
    }
    @Test public void sameMillisecondCancelThenManualOwnsTheNewIsolationStamp() throws Exception {
        field(true); long at = SystemClock.elapsedRealtime(); String first = UUID.randomUUID().toString();
        Broker.config.putString("executionId", first); Broker.config.putString("executionAid", B);
        Broker.config.putString("executionSource", "exploration"); Broker.config.putString("executionStage", "started");
        Broker.config.putString("executionSession", get(reader, "ingressId") + ":" + get(reader, "physicalSession"));
        Broker.config.putLong("executionAt", at); Broker.config.putString("executionEpoch", "wallet:one");
        Broker.config.putLong("executionSequence", 1); readConfig();
        Broker.config.putString("executionStage", "revoked"); readConfig(); Bundle old = new Bundle(Broker.config);
        String second = UUID.randomUUID().toString();
        Broker.config.putString("executionId", second); Broker.config.putString("executionAid", A);
        Broker.config.putString("executionSource", "manual"); Broker.config.putString("executionStage", "started");
        Broker.config.putLong("executionSequence", 2); readConfig();
        assertEquals(second, get(reader, "executionId")); assertEquals(A, get(reader, "executionAid"));
        assertEquals(at, ((Long)get(reader, "executionAt")).longValue());
        assertEquals(2L, ((Long)get(reader, "executionSequence")).longValue());
        Bundle current = new Bundle(Broker.config); Broker.config = old; readConfig();
        assertEquals(second, get(reader, "executionId")); assertEquals("started", get(reader, "executionStage"));
        Broker.config = new Bundle(current); Broker.config.putString("executionId", UUID.randomUUID().toString());
        Broker.config.putString("executionEpoch", "wallet:other"); Broker.config.putLong("executionSequence", 100); readConfig();
        assertEquals(second, get(reader, "executionId"));
        hci(B); assertEquals("", get(reader, "nativeHciAid")); hci(A); assertEquals(A, get(reader, "nativeHciAid"));
    }
    @Test public void newerExecutionSequenceKeepsEarlierCapturedTimeAndRejectsLaterTimeReplay() throws Exception {
        field(true); long firstCaptured = SystemClock.elapsedRealtime();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(20));
        executionStamp(B, "prediction", "first", "wallet:ordered", 1, firstCaptured + 20);
        Bundle first = new Bundle(Broker.config);
        // The next operation sampled its boundary before a synchronous store wait.
        executionStamp(A, "manual", "second", "wallet:ordered", 2, firstCaptured + 10);
        assertEquals("second", get(reader, "executionId")); assertEquals(A, get(reader, "executionAid"));
        assertEquals(firstCaptured + 10, get(reader, "executionAt")); assertEquals(firstCaptured + 20, get(reader, "executionNoticeAt"));
        Broker.config = first; readConfig();
        assertEquals("second", get(reader, "executionId"));
        hci(B); assertEquals("", get(reader, "nativeHciAid")); hci(A); assertEquals(A, get(reader, "nativeHciAid"));
    }
    @Test public void epochChangeNeedsTheUnreducedExecutionTimeHighWatermark() throws Exception {
        field(true); long base = SystemClock.elapsedRealtime();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(21));
        executionStamp("prediction", "first", "wallet:one", 1, base + 20);
        executionStamp("manual", "second", "wallet:one", 2, base + 10);
        for (long at : new long[]{base + 15, base + 20}) {
            executionStamp("prediction", "foreign", "wallet:two", 100, at);
            assertEquals("second", get(reader, "executionId"));
        }
        executionStamp("manual", "third", "wallet:two", 1, base + 21);
        executionStamp("prediction", "old-epoch", "wallet:one", 1000, base + 20);
        assertEquals("third", get(reader, "executionId")); assertEquals("wallet:two", get(reader, "executionEpoch"));
    }
    @Test public void sequenceAuthorityCannotReviveACancelledRequestOrLetItRevokeANewerOne() throws Exception {
        field(true); long base = SystemClock.elapsedRealtime();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(20));
        executionStamp("prediction", "cancelled", "wallet:one", 1, base + 20);
        Broker.config.putString("executionStage", "revoked"); readConfig(); Bundle cancelled = new Bundle(Broker.config);
        executionStamp("manual", "newer", "wallet:one", 2, base + 10);
        Broker.config = cancelled; readConfig(); assertEquals("newer", get(reader, "executionId"));
        executionStamp("prediction", "cancelled", "wallet:one", 3, base + 20);
        assertEquals("newer", get(reader, "executionId")); assertEquals("started", get(reader, "executionStage"));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        executionStamp("prediction", "cancelled", "wallet:two", 100, base + 21);
        assertEquals("newer", get(reader, "executionId"));
    }
    private Object visitState() throws Exception {
        return ((Map<?,?>)get(reader, "visitSources")).get(get(reader, "ingressId") + ":" + get(reader, "physicalSession"));
    }
    private void sourceStamp(String origin, String epoch, long sequence, long at) throws Exception {
        visitSource(B, origin, sequence, epoch, "source-request");
        ArrayList<Bundle> sources = Broker.config.getParcelableArrayList("visitSources"); sources.get(0).putLong("at", at); readConfig();
    }
    @Test public void sourceSequenceWinsOverSampleTimeWithoutLoweringCrossEpochHighWatermark() throws Exception {
        field(true); long base = SystemClock.elapsedRealtime();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(21));
        sourceStamp("MANUAL", "wallet:one", 1, base + 20); Bundle first = new Bundle(Broker.config);
        sourceStamp("MODEL", "wallet:one", 2, base + 10);
        assertEquals("MODEL", get(visitState(), "origin")); assertEquals(base + 10, get(visitState(), "at"));
        assertEquals(base + 20, get(visitState(), "orderAt"));
        Broker.config = first; readConfig(); assertEquals("MODEL", get(visitState(), "origin"));
        sourceStamp("MANUAL", "wallet:two", 100, base + 15); assertEquals("wallet:one", get(visitState(), "epoch"));
        sourceStamp("MANUAL", "wallet:two", 1, base + 21); assertEquals("wallet:two", get(visitState(), "epoch"));
        sourceStamp("MANUAL", "wallet:one", 1000, base + 20); assertEquals("wallet:two", get(visitState(), "epoch"));
    }
    @Test public void exactSourcePermissionWithdrawalIsOneWayWithoutChangingItsStamp() throws Exception {
        field(true); long at = SystemClock.elapsedRealtime(); sourceStamp("MANUAL", "wallet:one", 1, at);
        Bundle trusted = new Bundle(Broker.config);
        sourceStamp("UNATTRIBUTED", "wallet:one", 1, at);
        assertEquals("UNATTRIBUTED", get(visitState(), "origin")); assertEquals("wallet:one", get(visitState(), "epoch"));
        Broker.config = trusted; readConfig(); assertEquals("UNATTRIBUTED", get(visitState(), "origin"));
        assertEquals(1L, get(visitState(), "sequence")); assertEquals(at, get(visitState(), "at"));
    }
    @Test public void higherExecutionSequenceStillCannotRewriteAFrozenRevocationStamp() throws Exception {
        field(true); executionStamp("manual", "manual", "wallet:one", 5, SystemClock.elapsedRealtime());
        Bundle exact = new Bundle(Broker.config);
        for (String field : List.of("executionAid", "executionSession", "executionSource", "executionEpoch")) {
            Broker.config = new Bundle(exact); Broker.config.putString("executionStage", "revoked");
            Broker.config.putString(field, field.equals("executionAid") ? A : field.equals("executionSource") ? "prediction" : "other");
            readConfig(); assertEquals("started", get(reader, "executionStage"));
        }
        Broker.config = new Bundle(exact); Broker.config.putString("executionStage", "revoked"); Broker.config.putLong("executionSequence", 6);
        readConfig(); assertEquals("started", get(reader, "executionStage"));
        Broker.config = exact; Broker.config.putString("executionStage", "revoked"); readConfig(); assertEquals("revoked", get(reader, "executionStage"));
    }
    @Test public void preparationFirstReadAfterTwoContactsCannotAttachToTheSecond() throws Exception {
        long executed = SystemClock.elapsedRealtime();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(10)); field(true);
        String first = get(reader, "ingressId") + ":" + get(reader, "physicalSession");
        field(false); org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(400)); field(true);
        String second = get(reader, "ingressId") + ":" + get(reader, "physicalSession"); assertNotEquals(first, second);
        preparation(executed);
        assertEquals(first, get(reader, "boundExecutionSession"));
        assertFalse((Boolean)get(reader, "associationControlled"));
        hci(A); assertEquals(A, get(reader, "nativeHciAid")); // Old preparation B cannot reject S2's A.
    }
    @Test public void preparationSeenBeforeFirstContactStaysBoundToThatContact() throws Exception {
        preparation(SystemClock.elapsedRealtime()); assertEquals("", get(reader, "boundExecutionSession"));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(10)); field(true);
        String first = get(reader, "ingressId") + ":" + get(reader, "physicalSession");
        assertEquals(first, get(reader, "boundExecutionSession"));
        field(false); org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(400)); field(true); readConfig();
        assertEquals(first, get(reader, "boundExecutionSession"));
    }
    @Test public void preparationBeforeThisIngressOrAcrossDisabledCoverageCannotGuessAContact() throws Exception {
        long unknownAt = SystemClock.elapsedRealtime() - 1;
        field(true); preparation(unknownAt); assertEquals("", get(reader, "boundExecutionSession"));
        Broker.config.putBoolean("enabled", false); set(reader, "checked", -1L); assertFalse(reader.enabled());
        long whileDisabled = SystemClock.elapsedRealtime();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(400));
        Broker.config.putBoolean("enabled", true); readConfig(); field(true); preparation(whileDisabled);
        assertEquals("", get(reader, "boundExecutionSession"));
    }
    private void controlledCardAcrossContacts(long gap) throws Exception {
        field(true); execute(B, "prediction"); field(false);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(gap)); field(true);
        command(0x52, 1000); command(0x60, 21000); hci(B); assertEquals(B, get(reader, "pendingAid"));
        // The source arrives after HCI; the quiet commit must reread it instead of
        // classifying this contact as independent because S1's execution no longer applies.
        visitSource(B, "MODEL", 1); field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty()); assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
        var first = ((List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles")).get(0);
        assertEquals(EvidenceIdentity.Origin.MODEL, first.origin()); assertFalse(first.settled()); assertFalse(first.trialEligible());
        field(true); command(0x52, 50000); command(0x60, 70000); hci(B);
        // No new selection or independent target intervened: the wallet's durable
        // source stays MODEL even when this contact does not execute a switch.
        visitSource(B, "MODEL", 2); field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        List<ReaderProfileMatcher.Profile> independent = (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
        assertTrue("An inherited model-selected card cannot teach itself on a later contact",independent.isEmpty());
        var observations = (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
        assertEquals(2, observations.size());
        assertTrue(observations.stream().allMatch(p -> p.origin() == EvidenceIdentity.Origin.MODEL && !p.settled() && !p.trialEligible()));
    }
    @Test public void modelSelectedCardThirteenSecondsLaterNeedsANewIndependentVisit() throws Exception { controlledCardAcrossContacts(13000); }
    @Test public void modelSelectedCardThirtyOneSecondsLaterIsStillControlledWithoutAnotherExecution() throws Exception { controlledCardAcrossContacts(31000); }
    @Test public void missingControlledOrMismatchedVisitSourcesNeverCreateSettledProfiles() throws Exception {
        String[] origins = {"", "MODEL", "EXPLORATION", "UNATTRIBUTED", "PASSIVE"};
        for (int i = 0; i < origins.length; i++) {
            Broker.config.remove("visitSources"); field(true); command(0x52, 1000); command(0x61, 21000); hci(B);
            if (!origins[i].isEmpty()) visitSource(i == origins.length - 1 ? A : B, origins[i], i + 1);
            field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        }
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty()); assertEquals(origins.length, ((List<?>)get(reader, "observedProfiles")).size());
    }
    @Test public void olderPassiveSourceCannotReplaceAContactAlreadyMarkedModel() throws Exception {
        field(true); command(0x52, 1000); command(0x60, 21000); hci(B);
        visitSource(B, "MODEL", 2); readConfig();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1)); visitSource(B, "PASSIVE", 1); readConfig();
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty()); assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
    }
    @Test public void equalTimeAcrossWalletEpochsCannotKeepAnOldPassivePermission() throws Exception {
        field(true); command(0x52, 1000); command(0x60, 21000); hci(B);
        visitSource(B, "PASSIVE", 1); readConfig(); Bundle old = new Bundle(Broker.config);
        ArrayList<Bundle> sources = Broker.config.getParcelableArrayList("visitSources");
        Bundle ambiguous = new Bundle(sources.get(0)); ambiguous.putString("epoch", "wallet:reloaded");
        ambiguous.putString("origin", "UNATTRIBUTED"); Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(ambiguous))); readConfig();
        Broker.config = old; readConfig(); // Replayed old PASSIVE also has no ordering proof.
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty()); assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
    }
    @Test public void measurementIdentityBelongsToNativeBatchNotHciOrRepublishing() throws Exception {
        field(true); command(0x52, 1000); command(0x60, 21000);
        String measurement = (String)get(reader, "nativeMeasurementId"); long count = (Long)get(reader, "nativeMeasurement");
        hci(A); call("publish");
        assertEquals(count, ((Long)get(reader, "nativeMeasurement")).longValue());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600)); command(0x60, 21000);
        assertEquals(measurement, get(reader, "nativeMeasurementId"));
        assertEquals(count, ((Long)get(reader, "nativeMeasurement")).longValue());
        Bundle candidate = Broker.events.stream().filter(e -> "CANDIDATE".equals(e.getString("type"))).reduce((a,b) -> b).orElseThrow();
        assertEquals(measurement, candidate.getString("measurement"));
        command(0x61, 31000); assertNotEquals(measurement, get(reader, "nativeMeasurementId"));
        assertEquals(count + 1, ((Long)get(reader, "nativeMeasurement")).longValue());
    }
    @Test public void rawHciFingerprintIsTransientAndLegacyIngressNeverInventsOne() throws Exception {
        field(true); command(0x52, 1000); command(0x60, 21000);
        byte[] aid = {1, 2, 3, 4, 5}, payload = {6, 7, 8, 9};
        String fingerprint = HciFingerprint.of(aid, payload);
        reader.nativeTransaction(aid, payload, SystemClock.elapsedRealtime());
        payload[0] = 99; aid[0] = 99; idle(); // Neither input array may be retained by the queued callback.
        Bundle first = Broker.events.stream().filter(event -> "HCI".equals(event.getString("type"))).reduce((a,b) -> b).orElseThrow();
        assertEquals(A, first.getString("value")); assertEquals(fingerprint, first.getString("fingerprint"));
        assertFalse(first.keySet().stream().anyMatch(key -> first.get(key) instanceof byte[]));
        hci(A); Bundle legacy = Broker.events.stream().filter(event -> "HCI".equals(event.getString("type"))).reduce((a,b) -> b).orElseThrow();
        assertEquals("", legacy.getString("fingerprint"));
        visitSource(A, "PASSIVE", 1); field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
        // A quiet unknown exchange is retained as an observation, never promoted
        // to an independently labelled teacher merely to test fingerprint lifetime.
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        var observations = (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
        assertEquals(1, observations.size()); assertFalse(observations.get(0).settled());
        assertTrue(context.getSharedPreferences("nfc_probe_reader_v1", 0).getAll().values().stream()
            .noneMatch(value -> String.valueOf(value).contains(fingerprint)));
    }
    @Test public void disablingDuringAnActiveFieldDoesNotLeaveReenabledIngressStuckInOldContact() throws Exception {
        field(true); long first = (Long)get(reader, "physicalSession");
        command(0x52, 1000); command(0x61, 21000); hci(A);
        Broker.config.putBoolean("enabled", false); set(reader, "checked", -1L); assertFalse(reader.enabled());
        assertFalse((Boolean)get(reader, "rawFieldOn")); assertEquals("", get(reader, "pendingAid"));
        Broker.config.putBoolean("enabled", true); set(reader, "checked", -1L); assertTrue(reader.enabled());
        field(true); assertEquals(first + 1, ((Long)get(reader, "physicalSession")).longValue());
        assertEquals("", get(reader, "nativeHciAid"));
    }
    @Test public void clearingGenerationCannotPairNewCommandsWithTheOldHci() throws Exception {
        field(true); command(0x52, 1000); command(0x61, 21000); hci(A);
        Broker.config.putLong("generation", 1); set(reader, "checked", -1L); assertTrue(reader.enabled());
        command(0x52, 31000); command(0x61, 51000);
        assertEquals("", get(reader, "nativeHciAid")); assertEquals("", get(reader, "pendingAid"));
    }
    @Test public void matureHistorySurvivesAgeButMissingProvenanceNeverGainsEligibility() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofDays(100));
        long wall = System.currentTimeMillis();
        var events = List.of(new ReaderProfileMatcher.Event(101, 9, 1000, 0x52), new ReaderProfileMatcher.Event(101, 9, 21000, 0x60));
        List<ReaderProfileMatcher.Profile> profiles = (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
        profiles.add(new ReaderProfileMatcher.Profile(A, events, true, wall - Duration.ofDays(90).toMillis(), "old-independent-contact", EvidenceIdentity.Origin.PASSIVE));
        profiles.add(new ReaderProfileMatcher.Profile(A, events, true, 0, ""));
        profiles.add(new ReaderProfileMatcher.Profile(A, events, true, wall - 20000, ""));
        profiles.add(new ReaderProfileMatcher.Profile(A, events, true, wall + 20000, "future-contact", EvidenceIdentity.Origin.PASSIVE));
        call("save"); profiles.clear(); call("load");
        assertEquals(2, profiles.size());
        List<ReaderProfileMatcher.Profile> eligible = (List<ReaderProfileMatcher.Profile>)call("settledProfiles");
        assertEquals(1, eligible.size()); assertEquals("old-independent-contact", eligible.get(0).contact());
    }
    @Test public void oneCorruptCurrentRowIsDiscardedWithoutLosingValidRows() throws Exception {
        var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        JSONObject first = profileRow(A, "one"), second = profileRow(B, "two");
        JSONObject bad = profileRow(A, "bad").put("events", new JSONArray().put("not-an-event"));
        prefs.edit().putInt("schema", ReaderRuntime.MEMORY_SCHEMA).putString("profiles", new JSONArray().put(first).put(bad).put(second).toString())
            .putString("observedProfiles", new JSONArray().put("bad-row").put(profileRow(A, "one", "observedProfiles")).toString())
            .putString("scenes", new JSONArray().put(false).put(new JSONObject().put("id", "scene-one").put("events", first.getJSONArray("events"))).toString()).commit();
        call("load");
        assertEquals(2, ((List<?>)get(reader, "profiles")).size()); assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
        assertEquals(1, ((List<?>)get(reader, "scenes")).size()); call("save"); call("saveScenes");
        JSONArray saved = new JSONArray(prefs.getString("profiles", "")); assertEquals(2, saved.length());
        assertFalse(saved.toString().contains("not-an-event"));
        assertEquals(1, new JSONArray(prefs.getString("observedProfiles", "")).length());
        assertEquals(1, new JSONArray(prefs.getString("scenes", "")).length());
        call("load"); assertEquals(2, ((List<?>)get(reader, "profiles")).size()); // Reload does not duplicate good rows.
    }
    @Test public void unknownOrTruncatedCurrentRowsAreResetAndClearKeepsSchema() throws Exception {
        var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        String unknown = "{\"format\":99,\"profiles\":[]}", truncated = "[{\"aid\":", futureScene = "[1] trailing";
        prefs.edit().putInt("schema", ReaderRuntime.MEMORY_SCHEMA).putString("profiles", unknown).putString("observedProfiles", truncated).putString("scenes", futureScene).commit();
        call("load"); call("save"); call("saveScenes");
        assertEquals("[]", prefs.getString("profiles", "")); assertEquals("[]", prefs.getString("observedProfiles", ""));
        assertEquals("[]", prefs.getString("scenes", "")); assertEquals(3L, get(reader, "discardedProtocolRows"));
        Broker.config.putLong("generation", 1); readConfig();
        assertEquals("[]", prefs.getString("profiles", "")); assertEquals("[]", prefs.getString("observedProfiles", ""));
        assertEquals("[]", prefs.getString("scenes", "")); assertEquals(ReaderRuntime.MEMORY_SCHEMA, prefs.getInt("schema", -1));
        call("save"); assertEquals("[]", prefs.getString("profiles", ""));
    }
    @Test public void malformedNumbersAndFutureRowsCannotBecomePartialStrongProfiles() throws Exception {
        var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        JSONObject future = profileRow(A, "future").put("format", 2);
        JSONObject coerced = profileRow(A, "string-clock").put("wall", "1234");
        JSONObject partial = profileRow(B, "too-many-events"); JSONArray tooMany = new JSONArray();
        for (int i = 0; i < 61; i++) tooMany.put(new JSONArray().put(101).put(9).put(i * 1000).put(0x60));
        partial.put("events", tooMany);
        prefs.edit().putInt("schema", ReaderRuntime.MEMORY_SCHEMA).putString("profiles", new JSONArray().put(future).put(coerced).put(partial).put(profileRow(B, "valid")).toString()).commit();
        call("load"); List<ReaderProfileMatcher.Profile> loaded = (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
        assertEquals(1, loaded.size()); assertEquals("valid", loaded.get(0).contact());
        call("save"); assertEquals(1, new JSONArray(prefs.getString("profiles", "")).length());
    }
    @Test public void existingCompositeTypeAAndTaggedTypeBCommandsSurviveProfileRoundTrip() throws Exception {
        JSONArray events = new JSONArray(); int[] commands = {0x9320, 0x9370, 0x10005, 0x1001d};
        for (int i = 0; i < commands.length; i++) events.put(new JSONArray().put(i < 2 ? 101 : 107).put(9).put(1000 + i * 20000).put(commands[i]));
        JSONObject row = profileRow(A, "composite-command-contact").put("events", events);
        var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        prefs.edit().putInt("schema", ReaderRuntime.MEMORY_SCHEMA).putString("profiles", new JSONArray().put(row).toString()).commit(); call("load"); call("save"); call("load");
        List<ReaderProfileMatcher.Profile> loaded = (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
        assertEquals(1, loaded.size());
        assertEquals(List.of(0x9320, 0x9370, 0x10005, 0x1001d), loaded.get(0).events().stream().map(ReaderProfileMatcher.Event::command).toList());
        assertEquals(0L, get(reader, "discardedProtocolRows"));
    }
    @Test public void requestShapeAndOpcodeOnlyRowsRoundTripWithoutFillingLegacyOperands() throws Exception {
        JSONObject legacy = profileRow(A, "legacy");
        JSONObject detailed = profileRow(A, "detail").put("events", new JSONArray()
            .put(new JSONArray().put(101).put(9).put(1000).put(0x52))
            .put(new JSONArray().put(101).put(9).put(21000).put(0x16000))
            .put(new JSONArray().put(101).put(9).put(41000).put(0x161ff)));
        var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        prefs.edit().putInt("schema", ReaderRuntime.MEMORY_SCHEMA).putString("profiles", new JSONArray().put(legacy).put(detailed).toString()).commit();
        call("load"); call("save"); call("load");
        List<ReaderProfileMatcher.Profile> loaded = (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
        assertEquals(2, loaded.size()); assertEquals(0x60, loaded.get(0).events().get(1).command());
        assertEquals(0x16000, loaded.get(1).events().get(1).command()); assertEquals(0x161ff, loaded.get(1).events().get(2).command());
        assertFalse(ReaderProfileMatcher.analyze(loaded.get(1).events(), loaded).evidenceReady());
    }
    @Test public void revocationDuringExecutingCallbackPreventsHardwareAndReleasesAsUnexecuted() {
        AtomicBoolean allowed = new AtomicBoolean(true); AtomicInteger calls = new AtomicInteger(), revoked = new AtomicInteger();
        var prefs = context.getSharedPreferences("protocol_guard", 0); prefs.edit().clear().commit();
        controller = new ActivationController(prefs, new ReloadGate(), aid -> new ActivationController.Session() {
            public boolean activate() { calls.incrementAndGet(); return true; }
            public Bundle verify() { throw new AssertionError("must not verify"); }
            public void close() {}
        }, "guard", new ImmediateExecutor());
        controller.submit("request_guard", A, "automatic", new ActivationController.Admission() {
            public boolean getAsBoolean() { return allowed.get(); }
            public String reason() { return "RF_OFF during final preparation"; }
            public void executing() { allowed.set(false); }
            public void revoked() { revoked.incrementAndGet(); }
        }, result -> {});
        Bundle result = controller.status("request_guard");
        assertEquals(0, calls.get()); assertEquals("CANCELLED", result.getString("stage"));
        assertFalse(result.getBoolean("activationStarted")); assertEquals("硬件调用前", result.getString("cancelPhase"));
        assertEquals("", controller.snapshot().getString("activeId"));
        assertEquals(1, revoked.get());
    }
    @Test public void durableSourceFailureBeforeHardwareUsesTheSameNotExecutedRevocationPath() {
        AtomicInteger calls = new AtomicInteger(), revoked = new AtomicInteger();
        var prefs = context.getSharedPreferences("protocol_source_failure", 0); prefs.edit().clear().commit();
        controller = new ActivationController(prefs, new ReloadGate(), aid -> new ActivationController.Session() {
            public boolean activate() { calls.incrementAndGet(); return true; }
            public Bundle verify() { throw new AssertionError("No hardware call occurred"); }
            public void close() {}
        }, "source-store", new ImmediateExecutor());
        controller.submit("source_write_failed", B, "automatic", new ActivationController.Admission() {
            public boolean getAsBoolean() { return true; }
            public String reason() { return "Selection source was not durably recorded"; }
            public void executing() throws Exception { throw new ActivationController.NotExecuted(); }
            public void revoked() { revoked.incrementAndGet(); }
        }, result -> {});
        Bundle result = controller.status("source_write_failed");
        assertEquals(0, calls.get()); assertEquals(1, revoked.get()); assertEquals("CANCELLED", result.getString("stage"));
        assertFalse(result.getBoolean("activationStarted")); assertEquals("", controller.snapshot().getString("activeId"));
    }
    @Test public void backendCanRecheckAfterItsOwnCardLookupAndProveNothingWasExecuted() {
        AtomicInteger calls = new AtomicInteger(); AtomicBoolean allowed = new AtomicBoolean(true);
        var prefs = context.getSharedPreferences("protocol_backend_guard", 0); prefs.edit().clear().commit();
        controller = new ActivationController(prefs, new ReloadGate(), aid -> new ActivationController.Session() {
            public boolean activate() { calls.incrementAndGet(); return true; }
            public boolean activate(java.util.function.BooleanSupplier admission) throws Exception {
                allowed.set(false); // A field/manual change while resolving the real card object.
                if (!admission.getAsBoolean()) throw new ActivationController.NotExecuted();
                return activate();
            }
            public Bundle verify() { throw new AssertionError("must not verify"); }
            public void close() {}
        }, "backend-guard", new ImmediateExecutor());
        controller.submit("request_backend", A, "automatic", allowed::get, result -> {});
        assertEquals(0, calls.get()); assertFalse(controller.status("request_backend").getBoolean("activationStarted"));
        assertEquals("CANCELLED", controller.status("request_backend").getString("stage"));
    }
}
