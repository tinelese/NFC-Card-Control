package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Real native parser -> request qualification -> delivery lease, using synthetic packets. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class RequestQualification097FlowTest {
    private static final String A = "0102030405", B = "060708090A";
    private static final Set<String> CARDS = Set.of(A, B);
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    private long start;
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.events = new ArrayList<>();
        Broker.config.putBoolean("enabled", true); Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(CARDS));
        var provider = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context);
        set(reader, "initState", "初始化完成"); set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
        observed().add(trial(A, 7)); observed().add(trial(B, 8));
        field(true); start = now();
    }
    @After public void cleanup() { assertTrue(reader.retire()); }
    private long now() { return SystemClock.elapsedRealtime(); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void advance(long ms) { org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); }
    private void field(boolean on) { reader.nativeField(on, now()); idle(); }
    private void packet(int kind, int format, byte[] bytes, long micros) {
        byte[] raw = Repair065Test.packet(kind, format, bytes, micros);
        reader.nativeVendor(raw.length, raw, now()); idle();
    }
    private void poll(long micros) { packet(9, 3, new byte[]{0x52}, micros); }
    private void request(int operand, long micros) { packet(9, 3, new byte[]{0x60, (byte)operand}, micros); }
    private void commands(int operand, long micros) { poll(micros); request(operand, micros + 20000); }
    private void batch(byte[]... packets) {
        int size = 6; for (byte[] packet : packets) size += packet.length - 6;
        byte[] raw = new byte[size]; raw[3] = 49; raw[4] = 32; int at = 6;
        for (byte[] packet : packets) { System.arraycopy(packet, 6, raw, at, packet.length - 6); at += packet.length - 6; }
        reader.nativeVendor(raw.length, raw, now()); idle();
    }
    private String contact() throws Exception { return get(reader, "ingressId") + ":" + get(reader, "physicalSession"); }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observed() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> established() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
    }
    private ReaderProfileMatcher.Profile trial(String aid, int operand) {
        return new ReaderProfileMatcher.Profile(aid, List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16000 + operand)), false, System.currentTimeMillis(),
            "old:" + aid, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private Bundle candidate() {
        return Broker.events.stream().filter(b -> "CANDIDATE".equals(b.getString("type"))).reduce((a,b) -> b).orElseThrow();
    }
    private void deliver(ReaderCandidates delivery, Bundle event) {
        Map<String,Integer> scores = new HashMap<>(); Bundle raw = event.getBundle("matches");
        for (String aid : raw.keySet()) scores.put(aid, raw.getInt(aid));
        delivery.replace(scores, event.getString("session"), event.getLong("revision"), event.getLong("at"),
            event.getBoolean("evidenceReady"), event.getBoolean("requestComplete"), event.getLong("requestQualifiedAt"),
            event.getLong("requestObservedAt"), event.getLong("requestEpoch"), Set.copyOf(event.getStringArrayList("requestEligible")),
            Set.copyOf(event.getStringArrayList("requestConflicts")), event.getLong("requestConflictAt"));
    }
    private void readConfig() throws Exception { set(reader, "checked", -1L); assertTrue(reader.enabled()); }
    private void source(String aid, String origin) throws Exception {
        Bundle row = new Bundle(); row.putString("contact", contact()); row.putString("aid", aid);
        row.putString("origin", origin); row.putString("episode", "prior-source"); row.putString("epoch", "wallet:097");
        row.putLong("sequence", 1); row.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(row))); readConfig();
    }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, now()); idle();
    }
    private void quiet() { field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100)); }
    private void reload() throws Exception {
        var load = ReaderRuntime.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(reader);
    }
    private void exploration(String aid) throws Exception {
        source(aid, "EXPLORATION"); Bundle c = Broker.config;
        c.putString("executionId", "fresh-exploration"); c.putString("executionAid", aid);
        c.putString("executionSession", contact()); c.putString("executionSource", "exploration");
        c.putString("executionStage", "started"); c.putString("executionEpoch", "wallet:097");
        c.putLong("executionSequence", 2); c.putLong("executionAt", now()); readConfig();
    }

    @Test public void requestAt469IsReadyForActivationAt469WithoutAnAdded650ms() throws Exception {
        advance(469); commands(8, 1000);
        Bundle event = candidate(); assertEquals(B, event.getString("value"));
        assertTrue(event.getBoolean("requestComplete")); assertFalse(event.getBoolean("evidenceReady"));
        assertEquals(start + 469, event.getLong("requestQualifiedAt"));
        ReaderCandidates delivery = new ReaderCandidates(); deliver(delivery, event);
        assertEquals(0, delivery.activationDelay(B, CARDS, start + 469));
        assertFalse(delivery.ready(B, CARDS, start + 469));
        assertEquals(2, observed().size()); assertTrue(established().isEmpty());
    }
    @Test public void aWholeBatchOfRepeatedCompleteRequestUnitsQualifiesWithoutDroppingAccess() throws Exception {
        batch(Repair065Test.packet(9, 3, new byte[]{0x52}, 1000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 7}, 21000),
            Repair065Test.packet(9, 3, new byte[]{0x52}, 41000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 7}, 61000));
        assertTrue((Boolean)get(reader, "candidateRequestComplete"));
        assertEquals(A, get(reader, "qualifiedRequestAid"));
    }
    @Test public void sameOperandWithoutItsRepeatedAnchorCannotQualifyInsideOneBatch() throws Exception {
        batch(Repair065Test.packet(9, 3, new byte[]{0x52}, 1000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 7}, 21000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 7}, 41000));
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
        assertEquals("", get(reader, "qualifiedRequestAid"));
    }
    private void historyWithTwoDistinctRequestsForA() throws Exception {
        var second = trial(A, 8); observed().clear();
        observed().add(trial(A, 7)); observed().add(new ReaderProfileMatcher.Profile(A, second.events(), false,
            second.wall(), "old:another-A-request", second.origin(), true)); observed().add(trial(B, 9));
    }
    @Test public void mergedBatchCannotUseAnOldCompletePhaseToExplainAnUnanchoredNewOperand() throws Exception {
        historyWithTwoDistinctRequestsForA();
        batch(Repair065Test.packet(9, 3, new byte[]{0x52}, 1000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 7}, 21000),
            Repair065Test.packet(16, 0, new byte[0], 0),
            Repair065Test.packet(9, 3, new byte[]{0x60, 8}, 1000));
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
    }
    @Test public void splitBatchesAlsoWithdrawWhenTheNextKnownOperandLacksItsAnchor() throws Exception {
        historyWithTwoDistinctRequestsForA(); commands(7, 1000);
        assertTrue((Boolean)get(reader, "candidateRequestComplete"));
        batch(Repair065Test.packet(16, 0, new byte[0], 0), Repair065Test.packet(9, 3, new byte[]{0x60, 8}, 1000));
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
    }
    @Test public void aNewQualifiedUnitForTheSameCardPublishesItsEpochWithoutTheRefreshThrottle() throws Exception {
        historyWithTwoDistinctRequestsForA(); commands(7, 1000); Bundle first = candidate();
        ReaderCandidates delivery = new ReaderCandidates(); deliver(delivery, first); var lease = delivery.lease(CARDS, now());
        advance(50);
        batch(Repair065Test.packet(9, 3, new byte[]{0x52}, 41000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 8}, 61000));
        Bundle next = candidate(); assertEquals(A, next.getString("value")); assertTrue(next.getBoolean("requestComplete"));
        assertTrue(next.getLong("requestEpoch") > first.getLong("requestEpoch"));
        assertTrue(next.getLong("revision") > first.getLong("revision"));
        assertEquals(now(), next.getLong("requestQualifiedAt"));
        deliver(delivery, next); assertFalse(delivery.valid(lease, CARDS, now()));
    }
    @Test public void ordinaryLearningPersistsTruePhasesAndCannotRestoreAnArtificialCompletePrefix() throws Exception {
        source(A, "UNATTRIBUTED"); assertExactStoredPhaseAfterReload(false);
    }
    @Test public void executedExplorationAlsoPersistsTruePhasesWithoutAnArtificialCompletePrefix() throws Exception {
        exploration(A); packet(16, 0, new byte[0], 0); assertExactStoredPhaseAfterReload(true);
    }
    private void assertExactStoredPhaseAfterReload(boolean executed) throws Exception {
        batch(Repair065Test.packet(9, 3, new byte[]{0x52}, 1000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 9}, 21000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 9}, 41000));
        hci(A); String current = contact(); quiet(); reload();
        var saved = observed().stream().filter(p -> current.equals(p.contact())).findFirst().orElseThrow();
        assertEquals(executed, saved.trialEligible());
        assertEquals(2, saved.events().stream().filter(e -> e.command() == 0x16009).count());
        assertTrue(saved.events().stream().filter(e -> e.kind() == 16).count() <= 1);
        var shortRequest = List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16009));
        assertFalse(ProtocolFeatures.completeRequestMatch(shortRequest, saved.events()));
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(shortRequest, observed(), established(), "later",
            System.currentTimeMillis(), CARDS));
    }
    @Test public void pollingAndShortPhasesDoNotRestartThe199msRequestButExpireItsOriginalAge() throws Exception {
        advance(199); commands(7, 1000); Bundle first = candidate();
        long qualified = first.getLong("requestQualifiedAt"), epoch = first.getLong("requestEpoch");
        ReaderCandidates delivery = new ReaderCandidates(); deliver(delivery, first);
        var lease = delivery.lease(CARDS, now());
        for (long offset : new long[]{239, 271, 567, 860, 1300}) {
            advance(start + offset - now()); packet(16, 0, new byte[0], offset * 1000); poll(offset * 1000 + 1);
            Bundle event = candidate(); deliver(delivery, event);
            assertEquals(A, event.getString("value")); assertTrue(event.getBoolean("requestComplete"));
            assertEquals(qualified, event.getLong("requestQualifiedAt"));
            assertEquals(qualified, event.getLong("requestObservedAt")); assertEquals(epoch, event.getLong("requestEpoch"));
            assertEquals(0, delivery.activationDelay(A, CARDS, now())); assertTrue(delivery.valid(lease, CARDS, now()));
        }
        advance(start + 1700 - now()); poll(1700001);
        assertFalse(candidate().getBoolean("requestComplete")); assertEquals("", candidate().getString("value"));
        assertEquals(-1, delivery.activationDelay(A, CARDS, now()));
    }
    @Test public void freshSameRequestRefreshesOnlyObservedAtAndDuplicateBatchDoesNothing() throws Exception {
        commands(7, 1000); Bundle first = candidate();
        advance(600); commands(7, 51000); Bundle second = candidate();
        assertEquals(first.getLong("requestQualifiedAt"), second.getLong("requestQualifiedAt"));
        assertEquals(first.getLong("requestEpoch"), second.getLong("requestEpoch"));
        assertEquals(now(), second.getLong("requestObservedAt"));
        int count = Broker.events.size(); advance(100); commands(7, 51000);
        assertEquals(count, Broker.events.size());
        assertEquals(second.getLong("requestObservedAt"), candidate().getLong("requestObservedAt"));
        assertEquals(first.getLong("requestQualifiedAt"), candidate().getLong("requestQualifiedAt"));
        assertEquals(first.getLong("requestEpoch"), candidate().getLong("requestEpoch"));
    }
    @Test public void completeBatchReplayRemainsDeduplicatedAfterSeventeenOtherMeasurements() throws Exception {
        historyWithTwoDistinctRequestsForA();
        batch(Repair065Test.packet(9, 3, new byte[]{0x52}, 1000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 7}, 21000));
        Bundle first = candidate(); assertTrue(first.getBoolean("requestComplete"));
        int candidateEvents = (int)Broker.events.stream().filter(e -> "CANDIDATE".equals(e.getString("type"))).count();
        for (int i=0;i<17;i++) packet(9,3,new byte[]{0x26},41000+i*1000L);
        batch(Repair065Test.packet(9, 3, new byte[]{0x52}, 1000),
            Repair065Test.packet(9, 3, new byte[]{0x60, 7}, 21000));
        Bundle after = candidate();
        assertEquals(first.getLong("requestQualifiedAt"),after.getLong("requestQualifiedAt"));
        assertEquals(first.getLong("requestEpoch"),after.getLong("requestEpoch"));
        assertEquals(first.getLong("requestObservedAt"),after.getLong("requestObservedAt"));
        assertEquals(candidateEvents,(int)Broker.events.stream()
            .filter(e -> "CANDIDATE".equals(e.getString("type"))).count());
    }
    @Test public void fingerprintCapacityClosesTheContactAndPublishesAnEmptyCandidate() throws Exception {
        historyWithTwoDistinctRequestsForA(); commands(7,1000);
        Bundle qualified = candidate(); assertTrue(qualified.getBoolean("requestComplete"));
        List<ReaderProfileMatcher.Event> incoming = List.of(
            new ReaderProfileMatcher.Event(103,9,41000,0x52),
            new ReaderProfileMatcher.Event(103,9,61000,0x16007));
        var fingerprintMethod = ReaderRuntime.class.getDeclaredMethod("measurementFingerprint",List.class);
        fingerprintMethod.setAccessible(true);
        long incomingFingerprint = (long)fingerprintMethod.invoke(null,incoming);
        @SuppressWarnings("unchecked") Set<Long> fingerprints = (Set<Long>)get(reader,"measurementFingerprints");
        fingerprints.clear();
        for (long value=Long.MIN_VALUE; fingerprints.size()<4096; value++)
            if (value != incomingFingerprint) fingerprints.add(value);
        batch(Repair065Test.packet(9,3,new byte[]{0x52},41000),
            Repair065Test.packet(9,3,new byte[]{0x60,7},61000));
        Bundle withdrawn = candidate();
        assertEquals("",withdrawn.getString("value"));
        assertFalse(withdrawn.getBoolean("requestComplete"));
        assertEquals("",get(reader,"qualifiedRequestAid"));
        assertFalse((Boolean)get(reader,"candidateRequestComplete"));
        assertTrue(((Map<?,?>)get(reader,"candidateScores")).isEmpty());
        assertFalse((Boolean)get(reader,"candidateEvidenceReady"));
        assertTrue((Boolean)get(reader,"measurementAdmissionClosed"));
        field(false); advance(TapExplorer.MIN_OFF_MS); field(true);
        assertTrue(fingerprints.isEmpty());
        assertFalse((Boolean)get(reader,"measurementAdmissionClosed"));
    }
    @Test public void aNewConflictingOperandEvenWithoutAnAnchorWithdrawsTheQualifiedRequest() throws Exception {
        commands(7, 1000); assertTrue(candidate().getBoolean("requestComplete"));
        advance(50); request(8, 31000);
        assertFalse(candidate().getBoolean("requestComplete")); assertEquals("", candidate().getString("value"));
        assertEquals(-1, candidate().getLong("requestQualifiedAt"));
        assertEquals(-1, candidate().getLong("requestObservedAt")); assertEquals(-1, candidate().getLong("requestEpoch"));
    }
    @Test public void anIsolatedSameOperandCannotBorrowTheOldAnchorToRenewOrKeepQualification() throws Exception {
        commands(7, 1000);
        advance(600); request(7, 51000);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(-1, candidate().getLong("requestObservedAt"));
    }
    @Test public void changedTechnologyAndAnotherCardsNewMatchingRelationRevokeTheRequest() throws Exception {
        commands(7, 1000); advance(50); packet(9, 7, new byte[]{0x05, 0, 0}, 31000);
        assertFalse(candidate().getBoolean("requestComplete"));
        field(false); advance(TapExplorer.MIN_OFF_MS); field(true); commands(7, 1000);
        assertTrue(candidate().getBoolean("requestComplete"));
        observed().add(trial(B, 7)); advance(50); poll(61000);
        assertFalse(candidate().getBoolean("requestComplete")); assertEquals("", candidate().getString("value"));
    }
    @Test public void aNewExecutionCannotRequalifyFromRetainedOldRx() throws Exception {
        commands(7, 1000); long oldEpoch = candidate().getLong("requestEpoch"), oldObserved = candidate().getLong("requestObservedAt");
        Bundle c = Broker.config; c.putString("executionId", "new-selection"); c.putString("executionAid", A);
        c.putString("executionSession", contact()); c.putString("executionSource", "prediction");
        c.putString("executionStage", "started"); c.putString("executionEpoch", "wallet:097");
        c.putLong("executionSequence", 2); c.putLong("executionAt", now()); readConfig();
        // The first same-target prediction consumes the original request once.
        // A different execution must still revoke it and require a new real RX.
        assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals(oldEpoch, candidate().getLong("requestEpoch")); assertEquals(oldObserved, candidate().getLong("requestObservedAt"));
        advance(1); c.putString("executionId", "another-selection"); c.putLong("executionSequence", 3);
        c.putLong("executionAt", now()); readConfig();
        assertFalse(candidate().getBoolean("requestComplete"));
        advance(100); poll(31000); assertFalse(candidate().getBoolean("requestComplete"));
        packet(16, 0, new byte[0], 0); commands(7, 1001);
        assertTrue(candidate().getBoolean("requestComplete")); assertTrue(candidate().getLong("requestEpoch") > oldEpoch);
    }
    @Test public void trueNewContactStartsEmptyAndPollingCannotReuseThePreviousRequests() throws Exception {
        commands(7, 1000); String oldContact = contact();
        field(false); advance(TapExplorer.MIN_OFF_MS); field(true); assertNotEquals(oldContact, contact());
        poll(31000); assertEquals("", get(reader, "qualifiedRequestAid"));
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
    }
    @Test public void transmitAndIncompletePayloadCannotQualifyButAnUnknownOtherCardDoesNotBlockTrial() throws Exception {
        poll(1000); packet(8, 3, new byte[]{0x60, 7}, 21000);
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
        packet(9, 3, new byte[]{0x60, 7, 0}, 41000);
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
        observed().removeIf(p -> B.equals(p.aid()));
        commands(7, 61000); assertTrue((Boolean)get(reader, "candidateRequestComplete"));
        Bundle trial = candidate(); assertEquals(A, trial.getString("value"));
        assertEquals(95, trial.getBundle("matches").getInt(A)); assertFalse(trial.getBoolean("evidenceReady"));
        assertEquals(CARDS, Set.copyOf(trial.getStringArrayList("requestEligible")));
    }
    @Test public void passiveFollowupPersistsOneWeakSampleWithoutCreatingSupportOrTrial() throws Exception {
        source(A, "PASSIVE"); commands(7, 1000); hci(A); hci(A); String current = contact(); quiet();
        List<ReaderProfileMatcher.Profile> saved = observed().stream().filter(p -> current.equals(p.contact())).toList();
        assertEquals(1, saved.size()); assertEquals(EvidenceIdentity.Origin.PASSIVE, saved.get(0).origin());
        assertFalse(saved.get(0).settled()); assertFalse(saved.get(0).trialEligible());
        assertEquals(2, observed().stream().filter(ReaderProfileMatcher.Profile::trialEligible).count());
        assertTrue(established().isEmpty()); assertEquals("", ReaderProfileMatcher.explicitReference(saved.get(0).events(), observed(), A));
    }
    @Test public void inheritedModelSourceCannotBeWashedIntoPassiveByHavingNoNewExecution() throws Exception {
        source(A, "MODEL"); commands(7, 1000); hci(A); String current = contact(); quiet();
        var saved = observed().stream().filter(p -> current.equals(p.contact())).findFirst().orElseThrow();
        assertEquals(EvidenceIdentity.Origin.MODEL, saved.origin()); assertFalse(saved.settled()); assertFalse(saved.trialEligible());
        assertTrue(established().isEmpty());
    }
    @Test public void inheritedModelCannotCreateAnExecutableTrialForAnUnmatchedNewReader() throws Exception {
        source(A, "MODEL"); commands(9, 1000); hci(A); String current = contact(); quiet();
        var saved = observed().stream().filter(p -> current.equals(p.contact())).findFirst().orElseThrow();
        assertEquals(EvidenceIdentity.Origin.MODEL, saved.origin()); assertFalse(saved.settled()); assertFalse(saved.trialEligible());
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(saved.events(), observed(), established(), "later",
            System.currentTimeMillis(), CARDS));
    }
    @Test public void delayedModelProvenanceWithdrawsThePreviouslyPassiveWeakSample() throws Exception {
        source(A, "PASSIVE"); commands(7, 1000); hci(A); String current = contact(); quiet();
        assertTrue(observed().stream().anyMatch(p -> current.equals(p.contact()) && p.origin() == EvidenceIdentity.Origin.PASSIVE));
        ArrayList<Bundle> rows = Broker.config.getParcelableArrayList("visitSources");
        Bundle downgrade = new Bundle(rows.get(0)); downgrade.putString("origin", "MODEL");
        downgrade.putLong("sequence", 2); downgrade.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(downgrade))); readConfig();
        assertTrue(observed().stream().noneMatch(p -> current.equals(p.contact())));
        var history = (ReaderLearningHistory)get(reader, "learningHistory");
        assertTrue(history.rows().stream().anyMatch(row -> current.equals(row.profile().contact()) && row.status().equals("withdrawn")));
        assertTrue(established().isEmpty());
    }
}
