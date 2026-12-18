package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Native target HCI, quiet settlement, provenance and a one-way reader reference. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ReaderFast082FlowTest {
    private static final String A = "0102030405", B = "060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        static Bundle status;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            if ("readerStatus".equals(method)) status = new Bundle(extras);
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    private Context context;
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.config.putBoolean("enabled", true);
        Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B))); Broker.events = new ArrayList<>(); Broker.status = new Bundle();
        var provider = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context);
        set(reader, "initState", "初始化完成"); set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
    }
    @After public void cleanup() { assertTrue(reader.retire()); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private long now() { return SystemClock.elapsedRealtime(); }
    private String contact() throws Exception { return get(reader, "ingressId") + ":" + get(reader, "physicalSession"); }
    private void field(boolean on) { reader.nativeField(on, now()); idle(); }
    private void packet(int kind, byte[] data, long micros) {
        byte[] packet = Repair065Test.packet(kind, kind == 16 ? 0 : 3, data, micros);
        reader.nativeVendor(packet.length, packet, now()); idle();
    }
    private void commands(long start) { packet(9, new byte[]{0x52}, start); packet(9, new byte[]{0x60, 7}, start + 20000); }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, now()); idle();
    }
    private Bundle lastHci() { return Broker.events.stream().filter(b -> "HCI".equals(b.getString("type"))).reduce((a,b) -> b).orElseThrow(); }
    private List<ReaderLearningHistory.Row> history() throws Exception {
        return ((ReaderLearningHistory)get(reader, "learningHistory")).rows();
    }
    private void readConfig() throws Exception { set(reader, "checked", -1L); assertTrue(reader.enabled()); }
    private void source(String aid, String origin, long sequence) throws Exception {
        Bundle row = new Bundle(); row.putString("contact", contact()); row.putString("aid", aid); row.putString("origin", origin);
        row.putString("episode", "explicit-request"); row.putString("epoch", "wallet:fast"); row.putLong("sequence", sequence); row.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(row))); readConfig();
    }
    private void quiet() { field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100)); }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> profiles() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
    }
    private Object call(String name) throws Exception {
        Method method = ReaderRuntime.class.getDeclaredMethod(name); method.setAccessible(true); return method.invoke(reader);
    }
    private String learnExplicit(String origin) throws Exception {
        field(true); source(A, origin, 1); commands(1000); hci(A);
        assertTrue(profiles().isEmpty()); assertFalse(lastHci().containsKey("readerReference"));
        String contact = contact(); quiet(); assertEquals(1, profiles().size()); return contact;
    }
    private ReaderProfileMatcher.Profile requestProfile(String aid,int operand,boolean settled) {
        var events=List.of(new ReaderProfileMatcher.Event(103,9,1000,0x52),
            new ReaderProfileMatcher.Event(103,9,21000,0x16000+operand));
        return new ReaderProfileMatcher.Profile(aid,events,settled,System.currentTimeMillis(),"stored:"+aid,
            settled?EvidenceIdentity.Origin.PASSIVE:EvidenceIdentity.Origin.UNATTRIBUTED,!settled);
    }
    @Test public void nativeRequestCompletenessIsPublishedSeparatelyFromTargetConfidence() throws Exception {
        profiles().add(requestProfile(A,7,true));profiles().add(requestProfile(B,8,true));
        field(true);commands(1000);
        assertEquals(A,get(reader,"predictedAid"));assertFalse((Boolean)get(reader,"candidateEvidenceReady"));
        Bundle event=Broker.events.stream().filter(b -> "CANDIDATE".equals(b.getString("type")))
            .reduce((a,b)->b).orElseThrow();
        assertTrue(event.getBoolean("requestComplete"));assertFalse(event.getBoolean("evidenceReady"));
    }
    @Test public void removedCardsOldTrialCannotVetoAnEligibleProtocolMatch() throws Exception {
        profiles().add(requestProfile(A,7,true));
        @SuppressWarnings("unchecked") var observed=(List<ReaderProfileMatcher.Profile>)get(reader,"observedProfiles");
        observed.add(requestProfile(B,7,false));
        Broker.config.putStringArrayList("accessAids",new ArrayList<>(List.of(A)));readConfig();
        field(true);commands(1000);assertEquals(A,get(reader,"predictedAid"));
    }
    @Test public void manualTargetHciBecomesOneTemplateOnlyAfterQuietAndWorksNextContact() throws Exception {
        String learned = learnExplicit("MANUAL");
        assertEquals(EvidenceIdentity.Origin.MANUAL, profiles().get(0).origin());
        assertEquals(learned, profiles().get(0).contact());
        field(true); commands(1000);
        assertTrue((Boolean)get(reader, "candidateEvidenceReady")); assertEquals(A, get(reader, "predictedAid"));
        assertEquals(1, profiles().size());
    }
    @Test public void activationSourceWithoutAnyTargetHciCreatesNoFastAssociation() throws Exception {
        field(true); source(A, "MANUAL", 1); commands(1000); quiet(); assertTrue(profiles().isEmpty());
        field(true); commands(1000); assertFalse((Boolean)get(reader, "candidateEvidenceReady"));
    }
    @Test public void commandFeaturesCannotSubstituteForTargetHci() throws Exception {
        field(true); source(A, "MANUAL", 1); commands(1000); quiet();
        assertTrue(profiles().isEmpty()); assertTrue(observed().isEmpty());
    }
    @Test public void targetMismatchAndPassiveRequestHistoryDoNotAcquireFastProvenance() throws Exception {
        field(true); source(A, "MANUAL", 1); commands(1000); hci(B); quiet(); assertTrue(profiles().isEmpty());
        field(true); source(A, "PASSIVE", 2); commands(1000); hci(A); quiet();
        assertTrue(profiles().isEmpty());
        assertTrue(observed().stream().anyMatch(p -> p.origin() == EvidenceIdentity.Origin.PASSIVE && !p.trialEligible()));
        field(true); commands(1000); assertFalse((Boolean)get(reader, "candidateEvidenceReady"));
    }
    @Test public void explicitOriginSurvivesStorageAndUnknownOriginRowsAreDiscarded() throws Exception {
        learnExplicit("NATIVE_RESULT"); call("save"); profiles().clear(); call("load");
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, profiles().get(0).origin());
        var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        JSONArray rows = new JSONArray(prefs.getString("profiles", "[]"));
        JSONObject future = new JSONObject(rows.getJSONObject(0).toString()).put("id", "future-id").put("contact", "future").put("origin", "FUTURE_SOURCE");
        rows.put(future); prefs.edit().putString("profiles", rows.toString()).commit(); call("load"); call("save");
        assertEquals(1, profiles().size());
        assertFalse(prefs.getString("profiles", "").contains("FUTURE_SOURCE"));
        JSONObject old = new JSONObject(rows.getJSONObject(0).toString()); old.remove("origin");
        prefs.edit().putString("profiles", new JSONArray().put(old).toString()).commit(); call("load");
        assertTrue(profiles().isEmpty()); assertEquals("[]", prefs.getString("profiles", ""));
    }
    @Test public void lateSourceWithdrawalRevokesOnlyItsExactSavedContact() throws Exception {
        learnExplicit("MANUAL"); var learned = profiles().get(0);
        profiles().add(new ReaderProfileMatcher.Profile(A, learned.events(), true, learned.wall(), "other-contact", EvidenceIdentity.Origin.MANUAL));
        source(A, "UNATTRIBUTED", 2);
        assertEquals(1, profiles().size()); assertTrue(profiles().get(0).settled());
        assertEquals("other-contact", profiles().get(0).contact());
        assertEquals(EvidenceIdentity.Origin.MANUAL, profiles().get(0).origin());
        var withdrawn = history().stream().filter(row -> row.profile().contact().equals(learned.contact())).findFirst().orElseThrow();
        assertEquals("withdrawn", withdrawn.status()); assertEquals(learned, withdrawn.profile());
    }
    @Test public void withdrawalAlsoRevokesAnAlreadyPublishedCandidateWithoutRefreshingOldEvidence() throws Exception {
        learnExplicit("MANUAL");
        ArrayList<Bundle> original = Broker.config.getParcelableArrayList("visitSources"); Bundle withdrawal = new Bundle(original.get(0));
        field(true); commands(1000); assertTrue((Boolean)get(reader, "candidateEvidenceReady"));
        withdrawal.putString("origin", "UNATTRIBUTED"); withdrawal.putLong("sequence", 2); withdrawal.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(withdrawal))); readConfig();
        assertFalse((Boolean)get(reader, "candidateEvidenceReady")); assertEquals("", get(reader, "predictedAid"));
        hci(A); assertFalse(lastHci().containsKey("readerReference"));
    }
    @Test public void nextTargetHciCarriesOnlyFreshExplicitReaderReferenceAndDoesNotRetrainProtocol() throws Exception {
        String teacher = learnExplicit("MANUAL"); field(true); source(A, "READER_REFERENCE", 2); commands(1000);
        long commandAt = now(); String measurement = (String)get(reader, "associationMeasurementId"); hci(A);
        Bundle event = lastHci(); assertEquals(teacher, event.getString("readerReference"));
        assertEquals(commandAt, event.getLong("readerReferenceAt")); assertEquals(measurement, event.getString("readerMeasurement"));
        assertTrue(event.getLong("readerReferenceAt") <= event.getLong("at"));
        assertFalse(event.keySet().stream().anyMatch(key -> event.get(key) instanceof byte[]));
        quiet(); assertEquals(1, profiles().size());
        assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
    }
    @Test public void wrongTargetStaleCommandsAndCompetingTemplateCannotPublishReaderReference() throws Exception {
        learnExplicit("MANUAL"); field(true); commands(1000); hci(B); assertFalse(lastHci().containsKey("readerReference"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)); field(true); commands(1000);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(3001)); hci(A);
        assertFalse(lastHci().containsKey("readerReference"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)); field(true); commands(1000);
        var old = profiles().get(0); profiles().add(new ReaderProfileMatcher.Profile(B, old.events(), true, old.wall(), "conflicting-contact", EvidenceIdentity.Origin.PASSIVE));
        hci(A); assertFalse(lastHci().containsKey("readerReference"));
    }
    @Test public void executionIsolationRequiresNewEpochCommandsBeforeReaderReference() throws Exception {
        String teacher = learnExplicit("MANUAL"); field(true); commands(1000);
        Broker.config.putString("executionId", "model-request"); Broker.config.putString("executionAid", A);
        Broker.config.putString("executionSource", "prediction"); Broker.config.putString("executionStage", "started");
        Broker.config.putString("executionSession", contact()); Broker.config.putString("executionEpoch", "wallet:fast");
        Broker.config.putLong("executionSequence", 2); Broker.config.putLong("executionAt", now()); readConfig();
        hci(A); assertFalse(lastHci().containsKey("readerReference"));
        commands(31000); hci(A); assertFalse(lastHci().containsKey("readerReference"));
        packet(16, new byte[0], 0); commands(1001); hci(A);
        assertEquals(teacher, lastHci().getString("readerReference"));
    }
    @Test public void aCapacityUpdateReplacesTheExactContactWithoutDroppingAnotherTemplate() throws Exception {
        learnExplicit("MANUAL"); var learned = profiles().get(0);
        for (int i = 0; i < 14; i++) profiles().add(new ReaderProfileMatcher.Profile(A, learned.events(), true,
            learned.wall(), "prior-" + i, EvidenceIdentity.Origin.PASSIVE));
        Method update = ReaderRuntime.class.getDeclaredMethod("addProfile", String.class, List.class, EvidenceIdentity.Origin.class);
        update.setAccessible(true); update.invoke(reader, A, learned.events(), EvidenceIdentity.Origin.NATIVE_RESULT);
        assertEquals(15, profiles().size()); assertEquals(14, profiles().stream().filter(p -> p.contact().startsWith("prior-")).count());
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, profiles().get(0).origin());
    }
    private void referenceRejection(String aid, Object reference, String cause) throws Exception {
        Bundle rejection = new Bundle(); rejection.putString("id", UUID.randomUUID().toString()); rejection.putString("aid", aid); rejection.putLong("at", now());
        rejection.putString("cause", cause);
        if (reference instanceof String text) rejection.putString("referenceId", text);
        else if (reference instanceof Integer value) rejection.putInt("referenceId", value);
        Broker.config.putParcelableArrayList("rejections", new ArrayList<>(List.of(rejection))); readConfig();
    }
    @Test public void distinctCorrectionsInSameMillisecondAreAllAppliedAndReplayIsIdempotent() throws Exception {
        String first=learnExplicit("MANUAL");var sample=profiles().get(0);
        profiles().add(new ReaderProfileMatcher.Profile(A,sample.events(),true,sample.wall(),"second",EvidenceIdentity.Origin.MANUAL));
        ArrayList<Bundle> corrections=new ArrayList<>();
        for(String ref:List.of(first,"second")) {
            Bundle b=new Bundle();b.putString("id",UUID.randomUUID().toString());b.putString("aid",A);
            b.putString("referenceId",ref);b.putString("cause","correction");b.putLong("at",now());corrections.add(b);
        }
        assertEquals(corrections.get(0).getLong("at"),corrections.get(1).getLong("at"));
        Broker.config.putParcelableArrayList("rejections",corrections);readConfig();
        assertTrue(profiles().isEmpty()); assertEquals(2, history().size());
        assertTrue(history().stream().allMatch(row -> row.status().equals("withdrawn") && row.profile().settled()));
        String stored=context.getSharedPreferences("nfc_probe_reader_v1",0).getString("profiles","");
        long encodings=(long)get(reader,"protocolEncodingBuilds");
        readConfig();assertEquals(encodings,get(reader,"protocolEncodingBuilds"));
        assertEquals(stored,context.getSharedPreferences("nfc_probe_reader_v1",0).getString("profiles",""));
        call("load"); assertTrue(profiles().isEmpty()); assertEquals(2, history().size());
        assertTrue(history().stream().allMatch(row -> row.status().equals("withdrawn") && row.profile().settled()));
    }
    @Test public void encodingReuseRetainsExactRecordAndInvalidatesForPresenceAndClear() throws Exception {
        learnExplicit("MANUAL");call("save");
        var prefs=context.getSharedPreferences("nfc_probe_reader_v1",0);
        String stored=prefs.getString("profiles","");long count=(long)get(reader,"protocolEncodingBuilds");
        for(int i=0;i<12;i++)call("save");
        assertEquals(count,get(reader,"protocolEncodingBuilds"));assertEquals(stored,prefs.getString("profiles",""));
        var p=profiles().get(0);shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5));
        profiles().set(0,new ReaderProfileMatcher.Profile(p.aid(),p.events(),p.settled(),p.wall(),p.contact(),p.origin(),p.trialEligible(),p.lastSeen()+5));
        call("save");assertEquals(count+1,get(reader,"protocolEncodingBuilds"));
        call("load");assertEquals(p.lastSeen()+5,profiles().get(0).lastSeen());
        assertEquals(p.events(),profiles().get(0).events());assertEquals(p.origin(),profiles().get(0).origin());
        Broker.config.putLong("generation",1);readConfig();call("save");call("load");
        assertTrue(profiles().isEmpty());assertEquals("[]",prefs.getString("profiles",""));
    }
    @SuppressWarnings("unchecked")
    @Test public void referenceCorrectionRevokesOnlyNamedTeacherEvenWithoutRecentUseAndPersists() throws Exception {
        String teacher = learnExplicit("MANUAL"); var learned = profiles().get(0);
        var otherTeacher=new ReaderProfileMatcher.Profile(A, learned.events(), true, learned.wall(), "other-teacher", EvidenceIdentity.Origin.MANUAL);
        profiles().add(otherTeacher);
        field(true); commands(1000); assertTrue((Boolean)get(reader, "candidateEvidenceReady"));
        ((ArrayDeque<?>)get(reader, "recentUses")).clear();
        referenceRejection(A, teacher, "correction");
        assertEquals(List.of(otherTeacher), profiles());
        var withdrawn = history().stream().filter(row -> row.profile().contact().equals(teacher)).findFirst().orElseThrow();
        assertEquals("withdrawn", withdrawn.status()); assertEquals(learned, withdrawn.profile());
        assertFalse((Boolean)get(reader, "candidateEvidenceReady")); assertEquals("", get(reader, "predictedAid"));
        call("load"); assertEquals(List.of(otherTeacher), profiles());
        assertEquals(withdrawn, history().stream().filter(row -> row.profile().contact().equals(teacher)).findFirst().orElseThrow());
        hci(A); assertNotEquals(teacher, lastHci().getString("readerReference"));
    }
    @Test public void malformedMismatchedAndRetryReferencesCannotFallBackToBroadCorrection() throws Exception {
        String teacher = learnExplicit("MANUAL"); field(true); commands(1000); hci(A);
        for (Object[] invalid : List.of(new Object[]{B, teacher, "correction"}, new Object[]{A, "x".repeat(121), "correction"},
                new Object[]{A, 17, "correction"}, new Object[]{A, teacher, "retry"}, new Object[]{A, teacher, "unknown"})) {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1));
            referenceRejection((String)invalid[0], invalid[1], (String)invalid[2]); assertTrue(profiles().get(0).settled());
        }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        referenceRejection(A, "", "retry"); assertTrue(profiles().get(0).settled());
        assertEquals("", get(reader, "pendingAid"));
    }
    @Test public void revokedTeacherCannotRemainAReferenceOnTheNextContact() throws Exception {
        String teacher = learnExplicit("MANUAL"); referenceRejection(A, teacher, "correction");
        field(true); commands(1000); hci(A);
        assertFalse(lastHci().containsKey("readerReference")); assertFalse((Boolean)get(reader, "candidateEvidenceReady"));
    }
    @Test public void currentContactIsNeverReturnedAsItsOwnReaderTeacher() throws Exception {
        field(true); source(A, "MANUAL", 1); commands(1000);
        var events = List.of(new ReaderProfileMatcher.Event(101, 9, 1000, 0x52), new ReaderProfileMatcher.Event(101, 9, 21000, 0x16007));
        profiles().add(new ReaderProfileMatcher.Profile(A, events, true, System.currentTimeMillis(), contact(), EvidenceIdentity.Origin.MANUAL));
        hci(A); assertFalse(lastHci().containsKey("readerReference"));
    }
    private long controlSequence = 10;
    private void commands(long start, int operand) {
        packet(9, new byte[]{0x52}, start); packet(9, new byte[]{0x60, (byte)operand}, start + 20000);
    }
    private void execute(String aid, String mode) throws Exception {
        long sequence = ++controlSequence;
        source(aid, mode.equals("exploration") ? "EXPLORATION" : "MODEL", sequence);
        Broker.config.putString("executionId", "trial-execution-" + sequence); Broker.config.putString("executionAid", aid);
        Broker.config.putString("executionSource", mode); Broker.config.putString("executionStage", "started");
        Broker.config.putString("executionSession", contact()); Broker.config.putString("executionEpoch", "wallet:fast");
        Broker.config.putLong("executionSequence", sequence); Broker.config.putLong("executionAt", now()); readConfig();
    }
    private void freshControlledExchange(String aid, int operand, boolean withHci) {
        commands(31000, operand); packet(16, new byte[0], 0); commands(1001, operand);
        if (withHci) hci(aid);
    }
    @Test public void firstPostExecutionBatchCanContainTheOnlyNewPhaseMarker() throws Exception {
        field(true); execute(B, "exploration");
        packet(16, new byte[0], 0); commands(1001, 0x27); hci(B); quiet();
        assertEquals(1, trials().size()); assertTrue(profiles().isEmpty());
    }
    @Test public void continuousClockTargetExchangeCanCreateOnlyAnUnconfirmedTrial() throws Exception {
        field(true); commands(1000, 7); execute(B, "exploration");
        commands(51000, 0x27); hci(B); quiet();
        assertEquals(1, trials().size()); assertTrue(profiles().isEmpty());
        assertEquals("", ReaderProfileMatcher.explicitReference(trials().get(0).events(), observed(), B));
    }
    @Test public void delayedFirstPhaseAfterTargetHciCanStillPairTheSameExecution() throws Exception {
        field(true); execute(B, "exploration"); hci(B);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20));
        packet(16, new byte[0], 0); commands(1001, 0x27); quiet();
        assertEquals(1, trials().size()); assertTrue(profiles().isEmpty());
    }
    @Test public void firstBatchWithMarkerAndBothCommandsIsNotDiscardedAsAWhole() throws Exception {
        field(true); execute(B,"exploration");
        byte[][] parts={Repair065Test.packet(16,0,new byte[0],0),Repair065Test.packet(9,3,new byte[]{0x52},1001),
            Repair065Test.packet(9,3,new byte[]{0x60,0x27},21001)};
        byte[] joined=new byte[6+java.util.Arrays.stream(parts).mapToInt(p -> p.length-6).sum()];
        System.arraycopy(parts[0],0,joined,0,6); int offset=6;
        for (byte[] part:parts) { System.arraycopy(part,6,joined,offset,part.length-6); offset+=part.length-6; }
        reader.nativeVendor(joined.length,joined,now()); idle(); hci(B); quiet();
        assertEquals(1,trials().size()); assertTrue(profiles().isEmpty());
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observed() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    private List<ReaderProfileMatcher.Profile> trials() throws Exception {
        return observed().stream().filter(ReaderProfileMatcher.Profile::trialEligible).toList();
    }
    /** First wrong-card contact is retried, then a real exploration execution obtains a new target epoch. */
    private ReaderProfileMatcher.Profile learnTrial(String target, int operand) throws Exception {
        String initial = target.equals(A) ? B : A;
        field(true); source(initial, "PASSIVE", ++controlSequence); commands(1000, operand); hci(initial);
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)); field(true);
        execute(target, "exploration"); freshControlledExchange(target, operand, true);
        assertEquals(target, get(reader, "pendingAid"));
        String attemptedContact = contact(); assertFalse(observed().stream().anyMatch(p -> p.contact().equals(attemptedContact)));
        quiet();
        return trials().stream().filter(p -> p.aid().equals(target)
            && p.events().stream().anyMatch(e -> e.command() == (0x16000 | operand))).findFirst().orElseThrow();
    }
    private void learnManual(String aid, int operand) throws Exception {
        field(true); source(aid, "MANUAL", ++controlSequence); commands(1000, operand); hci(aid); quiet();
    }
    private Bundle lastCandidate() {
        return Broker.events.stream().filter(b -> "CANDIDATE".equals(b.getString("type"))).reduce((a,b) -> b).orElseThrow();
    }
    @Test public void actualExplorationQuietCommitEnablesOnlyA95PointNextContactTrial() throws Exception {
        var trial = learnTrial(B, 7);
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, trial.origin()); assertFalse(trial.settled());
        assertTrue(profiles().isEmpty()); assertEquals(1, trials().size());
        assertEquals("", ReaderProfileMatcher.trialCandidate(trial.events(), observed(), profiles(), trial.contact(), System.currentTimeMillis()));
        field(true); commands(1000, 7);
        Bundle candidate = lastCandidate(); assertEquals(B, candidate.getString("value"));
        assertEquals(95, candidate.getBundle("matches").getInt(B)); assertFalse((Boolean)get(reader, "candidateEvidenceReady"));
        assertTrue(candidate.getString("detail").contains("初次协议关联，仅优先试用，未确认"));
        ReaderCandidates delivery = new ReaderCandidates();
        delivery.replace(Map.of(B, 95), candidate.getString("session"), candidate.getLong("revision"), candidate.getLong("at"), false);
        assertEquals(650, delivery.activationDelay(B, Set.of(A, B), candidate.getLong("at")));
        long matches = Broker.status.getLong("readerTrialMatches"); assertTrue(matches > 0); assertEquals(1, Broker.status.getInt("readerTrialProfiles"));
        commands(1000, 7); hci(B); assertFalse(lastHci().containsKey("readerReference"));
        assertEquals(matches, ((Long)get(reader, "trialMatches")).longValue());
        assertEquals("", ReaderProfileMatcher.explicitReference(trial.events(), observed(), B));
    }
    @Test public void modelUseAndRepeatedHciNeverCreateOrRenewATrial() throws Exception {
        var trial = learnTrial(B, 7); long originalWall = trial.wall(); String originalContact = trial.contact();
        for (int i = 0; i < 2; i++) {
            field(true); commands(1000, 7); assertEquals(B, get(reader, "predictedAid"));
            execute(B, "prediction"); freshControlledExchange(B, 7, true); hci(B); quiet();
            assertEquals(1, trials().size()); assertEquals(originalWall, trials().get(0).wall());
            assertEquals(originalContact, trials().get(0).contact()); assertTrue(profiles().isEmpty());
        }
        assertEquals(2, observed().stream().filter(p -> p.origin() == EvidenceIdentity.Origin.MODEL).count());
    }
    @Test public void completedExplorationSurvivesTrailingMarkersWithoutBorrowingNextPhase() throws Exception {
        field(true); execute(B, "exploration"); freshControlledExchange(B, 7, true);
        assertFalse(((String)get(reader, "pendingTrialExecutionId")).isEmpty());
        var frozen = List.copyOf((List<?>)get(reader, "pendingData"));
        packet(17, new byte[0], 33000); packet(16, new byte[0], 0);
        commands(1002, 8); // New phase without a target HCI cannot replace the completed phase.
        assertEquals(frozen, get(reader, "pendingData")); quiet();
        assertEquals(1, trials().size()); assertEquals(frozen, trials().get(0).events());
        assertTrue(profiles().isEmpty()); assertEquals(1L, ((Long)get(reader, "hciEvents")).longValue());
        field(true); commands(1000, 7); assertEquals(B, get(reader, "predictedAid"));
        assertFalse((Boolean)get(reader, "candidateEvidenceReady"));
    }
    @Test public void laterCompletedPhaseCanReplacePendingExplorationWithoutDoublingContacts() throws Exception {
        field(true); execute(B, "exploration"); freshControlledExchange(B, 7, true);
        packet(17, new byte[0], 33000); packet(16, new byte[0], 0);
        commands(1002, 8); hci(B); var latest = List.copyOf((List<?>)get(reader, "pendingData")); quiet();
        assertEquals(1, trials().size()); assertEquals(latest, trials().get(0).events());
        assertTrue(trials().get(0).events().stream().anyMatch(e -> e.command() == 0x16008));
        assertFalse(trials().get(0).events().stream().anyMatch(e -> e.command() == 0x16007));
    }
    @Test public void revokedExecutionStillDropsFrozenCompletedPhaseAfterTrailingMarker() throws Exception {
        field(true); execute(B, "exploration"); freshControlledExchange(B, 7, true);
        packet(17, new byte[0], 33000);
        Broker.config.putString("executionStage", "revoked"); readConfig(); quiet();
        assertTrue(trials().isEmpty()); assertTrue(observed().isEmpty());
    }
    @Test public void repeatedActualExplorationOfTheSameCapabilityIsDeduplicatedWithoutRenewal() throws Exception {
        var original = learnTrial(B, 7); long wall = original.wall(); String contact = original.contact();
        learnTrial(B, 7);
        assertEquals(1, trials().size()); assertEquals(wall, trials().get(0).wall()); assertEquals(contact, trials().get(0).contact());
    }
    @Test public void passiveFirstUseAndExecutedExplorationCanEnrolButInheritedSourceCannotCreateATrial() throws Exception {
        field(true); source(B, "PASSIVE", 1); commands(1000, 7); hci(B); quiet();
        assertTrue(trials().isEmpty()); assertTrue(profiles().isEmpty());
        field(true); source(B, "EXPLORATION", 2); commands(1000, 8); hci(B); String inherited = contact(); quiet();
        assertTrue("An inherited exploration source has no current execution proof", trials().isEmpty());
        var weak = observed().stream().filter(p -> p.contact().equals(inherited)).findFirst().orElseThrow();
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, weak.origin()); assertFalse(weak.settled()); assertFalse(weak.trialEligible());
        field(true); execute(B, "exploration"); freshControlledExchange(B, 8, true); quiet(); assertEquals(1, trials().size());
        assertFalse(trials().get(0).settled()); assertTrue(profiles().isEmpty());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, trials().get(0).origin());
        assertNotEquals(inherited, trials().get(0).contact());
        assertEquals("", ReaderProfileMatcher.explicitReference(trials().get(0).events(), observed(), B));
        field(true); execute(B, "prediction"); freshControlledExchange(B, 8, true); quiet(); assertEquals(1,trials().size());
        assertTrue(profiles().isEmpty());
    }
    @Test public void missingHciWrongTargetAndOnlyOldBufferedCommandsCannotCreateATrial() throws Exception {
        field(true); execute(B, "exploration"); freshControlledExchange(B, 7, false); quiet(); assertTrue(trials().isEmpty());
        field(true); commands(31000, 7); execute(B, "exploration"); commands(31000, 7); hci(B); quiet(); assertTrue(trials().isEmpty());
        field(true); execute(B, "exploration"); freshControlledExchange(A, 7, true); quiet(); assertTrue(trials().isEmpty());
    }
    @Test public void explorationCommandsWithoutTargetHciCannotCreateATrial() throws Exception {
        field(true); execute(B, "exploration"); freshControlledExchange(B, 7, false); quiet();
        assertTrue(trials().isEmpty()); assertTrue(profiles().isEmpty());
    }
    @Test public void revokingExplorationBeforeQuietCommitCancelsTrialAdmission() throws Exception {
        field(true); execute(B, "exploration"); freshControlledExchange(B, 7, true);
        assertEquals(B, get(reader, "pendingAid"));
        Broker.config.putString("executionStage", "revoked"); readConfig(); quiet();
        assertTrue(trials().isEmpty()); assertEquals("", get(reader, "pendingAid"));
    }
    @Test public void differentRequestShapeAndCompetingTrialCardHoldWithoutBorrowingTheTrial() throws Exception {
        learnTrial(B, 7); field(true); commands(1000, 8); assertEquals("", get(reader, "predictedAid"));
        quiet(); learnTrial(A, 7); field(true); commands(1000, 7);
        assertEquals("", get(reader, "predictedAid"));
        assertFalse((Boolean)get(reader, "candidateEvidenceReady"));
        assertEquals(2, trials().size());
    }
    @Test public void passiveOtherCardCannotDisplaceAnExactExplorationTrialOrGainSupport() throws Exception {
        learnTrial(B, 7); field(true); source(A, "PASSIVE", ++controlSequence); commands(1000, 7); hci(A); quiet();
        assertTrue(profiles().isEmpty());
        assertTrue(observed().stream().anyMatch(p -> p.aid().equals(A) && !p.trialEligible()));
        field(true); commands(1000, 7);
        assertEquals(B, get(reader, "predictedAid"));
        assertEquals(1, trials().size());
        assertTrue(lastCandidate().getBoolean("requestComplete"));
        assertFalse((Boolean)get(reader, "candidateEvidenceReady"));
    }
    @Test public void firstPassiveTrialHoldingCurrentCardCannotManufactureASecondIndependentLabel() throws Exception {
        field(true); source(A,"PASSIVE",++controlSequence); commands(1000,7); hci(A); quiet();
        assertTrue(profiles().isEmpty());
        field(true); source(A,"PASSIVE",++controlSequence); commands(1000,7);
        assertEquals("",get(reader,"candidateTrialAid")); hci(A); quiet();
        assertTrue(profiles().isEmpty()); assertTrue(trials().isEmpty());
        field(true); source(A,"MANUAL",++controlSequence); commands(1000,7); hci(A); quiet();
        assertTrue(profiles().stream().anyMatch(ReaderProfileMatcher.Profile::explicitContact));
    }
    @Test public void correctionRetractsMeasuredTimingCohortWithoutTouchingDifferentOperands() throws Exception {
        long wall=System.currentTimeMillis();
        for(int i=0;i<2;i++) observed().add(new ReaderProfileMatcher.Profile(B,List.of(
            new ReaderProfileMatcher.Event(103,9,1000,0x52),new ReaderProfileMatcher.Event(103,9,21000+i*2000,0x16007)),
            false,wall,"adapt-"+i,EvidenceIdentity.Origin.EXPLORATION,true));
        observed().add(new ReaderProfileMatcher.Profile(B,List.of(new ReaderProfileMatcher.Event(103,9,1000,0x52),
            new ReaderProfileMatcher.Event(103,9,22000,0x16008)),false,wall,"other",EvidenceIdentity.Origin.EXPLORATION,true));
        var current=List.of(new ReaderProfileMatcher.Event(103,9,1000,0x52),new ReaderProfileMatcher.Event(103,9,22000,0x16007));
        Method method=ReaderRuntime.class.getDeclaredMethod("revokeTrials",String.class,List.class);method.setAccessible(true);
        assertEquals(true,method.invoke(reader,B,current)); assertEquals(1,trials().size()); assertEquals("other",trials().get(0).contact());
    }
    @Test public void retryRetractsAnOlderSinglePassiveAssociationWithoutTouchingAnExplicitOtherReader() throws Exception {
        learnManual(A,8);
        field(true); source(A,"PASSIVE",++controlSequence); commands(1000,7); hci(A); quiet();
        field(true); commands(1000,7); assertEquals("",get(reader,"predictedAid")); hci(A);
        referenceRejection(A,"","retry");
        assertEquals(1,profiles().stream().filter(ReaderProfileMatcher.Profile::settled).count());
        assertTrue(profiles().stream().filter(ReaderProfileMatcher.Profile::settled).allMatch(ReaderProfileMatcher.Profile::explicitContact));
    }
    @Test public void retryWithdrawsMatchingTrialButKeepsAnotherReadersManualTemplate() throws Exception {
        learnManual(B, 8); learnTrial(B, 7); field(true); commands(1000, 7); hci(B);
        assertEquals(B, get(reader, "candidateTrialAid")); referenceRejection(B, "", "retry");
        assertTrue(trials().isEmpty()); assertEquals(1, profiles().size()); assertTrue(profiles().get(0).settled());
        quiet(); field(true); commands(1000, 7); assertEquals("", get(reader, "predictedAid"));
        quiet(); field(true); commands(1000, 8); assertEquals(B, get(reader, "predictedAid"));
        assertTrue((Boolean)get(reader, "candidateEvidenceReady"));
        call("load"); assertTrue(trials().isEmpty());
    }
    @Test public void explicitCorrectionWithdrawsOnlyTheMatchedTrialFingerprint() throws Exception {
        learnTrial(B, 7); learnTrial(B, 8); field(true); commands(1000, 7); hci(B);
        referenceRejection(B, "", "correction"); assertEquals(1, trials().size());
        assertTrue(trials().get(0).events().stream().anyMatch(e -> e.command() == 0x16008));
    }
    @Test public void trialRestoresExpiresAfterSevenDaysAndGenerationClearRemovesItFromDisk() throws Exception {
        var trial = learnTrial(B, 7); observed().clear(); call("load"); assertEquals(1, trials().size());
        assertEquals(trial.wall(), trials().get(0).wall());
        assertTrue(ReaderProfileMatcher.trialAvailable(trials().get(0), trial.wall() + ReaderProfileMatcher.TRIAL_MAX_AGE_MS));
        assertFalse(ReaderProfileMatcher.trialAvailable(trials().get(0), trial.wall() + ReaderProfileMatcher.TRIAL_MAX_AGE_MS + 1));
        field(true); commands(1000, 7); assertEquals(B, get(reader, "predictedAid")); quiet();
        assertEquals(trial.wall(), trials().get(0).wall());
        // advanceBy controls Android uptime/elapsed time, not this app's wall clock.
        // Age the real native-chain record on disk and exercise its normal restore path.
        var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        JSONArray rows = new JSONArray(prefs.getString("observedProfiles", "[]"));
        assertEquals(1, rows.length()); assertEquals(trial.contact(), rows.getJSONObject(0).getString("contact"));
        long expiredWall = System.currentTimeMillis() - ReaderProfileMatcher.TRIAL_MAX_AGE_MS - 1;
        rows.getJSONObject(0).put("wall", expiredWall).put("seen",expiredWall);
        prefs.edit().putString("observedProfiles", rows.toString()).commit(); call("load");
        assertEquals(expiredWall, trials().get(0).wall()); assertEquals(trial.events(), trials().get(0).events());
        field(true); commands(1000, 7); assertEquals("", get(reader, "predictedAid")); assertEquals(0, Broker.status.getInt("readerTrialProfiles"));
        assertEquals(1, trials().size()); // retained observation is no longer attempt permission
        Broker.config.putLong("generation", 1); readConfig(); assertTrue(observed().isEmpty());
        assertEquals("[]", context.getSharedPreferences("nfc_probe_reader_v1", 0).getString("observedProfiles", ""));
    }
    @Test public void persistedTrialFlagRequiresUnsettledRealContactAndDiscardsInvalidRows() throws Exception {
        learnTrial(B, 7); var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        JSONObject original = new JSONArray(prefs.getString("observedProfiles", "[]")).getJSONObject(0);
        for (JSONObject invalid : List.of(new JSONObject(original.toString()).put("trialEligible", "true"),
                new JSONObject(original.toString()).put("origin", "READER_REFERENCE"), new JSONObject(original.toString()).put("settled", true),
                new JSONObject(original.toString()).put("contact", ""), new JSONObject(original.toString()).put("wall", 0))) {
            prefs.edit().putString("observedProfiles", new JSONArray().put(invalid).toString()).commit(); call("load");
            assertTrue(observed().isEmpty()); call("save");
            assertEquals(0, new JSONArray(prefs.getString("observedProfiles", "[]")).length());
        }
        JSONObject legacy = new JSONObject(original.toString()); legacy.remove("trialEligible");
        prefs.edit().putString("observedProfiles", new JSONArray().put(legacy).toString()).commit(); call("load");
        assertTrue(observed().isEmpty());
    }    @Test public void dailyObservedProtocolRetainsAvailabilityWithoutChangingOriginalEvidence() throws Exception {
        var first=learnTrial(B,7); long observed=System.currentTimeMillis()-6L*86400000;
        observed().clear();observed().add(new ReaderProfileMatcher.Profile(B,first.events(),false,observed,
            first.contact(),first.origin(),true));
        field(true);commands(1000,7);hci(B);quiet();
        assertEquals(1,trials().size());assertEquals(observed,trials().get(0).wall());
        assertFalse(trials().get(0).settled());
        assertTrue("A fresh paired exchange keeps availability, not confidence",ReaderProfileMatcher.trialAvailable(trials().get(0),System.currentTimeMillis()+2L*86400000));
    }
    @Test public void protocolCandidateAloneDoesNotRefreshAndCorrectionCancelsPendingPresence() throws Exception {
        var first=learnTrial(B,7);long created=System.currentTimeMillis()-6L*86400000;
        observed().clear(); observed().add(new ReaderProfileMatcher.Profile(B,first.events(),false,created,first.contact(),first.origin(),true));
        field(true);commands(1000,7);quiet();assertEquals(created,trials().get(0).lastSeen());
        field(true);commands(1000,7);hci(B);referenceRejection(B,"","correction");quiet();
        assertTrue(trials().isEmpty());call("load");assertTrue(trials().isEmpty());
    }
    @Test public void removingCardBeforeQuietCommitCancelsPendingPresenceAndLearning() throws Exception {
        var first=learnTrial(B,7);long created=System.currentTimeMillis()-6L*86400000;
        observed().clear();observed().add(new ReaderProfileMatcher.Profile(B,first.events(),false,created,first.contact(),first.origin(),true));
        field(true);commands(1000,7);hci(B);
        Broker.config.putStringArrayList("accessAids",new ArrayList<>(List.of(A)));readConfig();quiet();
        assertEquals(1,observed().size());assertEquals(created,observed().get(0).lastSeen());
        assertNull(get(reader,"pendingTask"));assertNull(get(reader,"presenceTask"));
    }

}
