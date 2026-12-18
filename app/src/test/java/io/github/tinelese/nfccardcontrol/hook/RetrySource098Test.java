package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.MemoryPolicy;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.RfSession;
import io.github.tinelese.nfccardcontrol.core.SceneFingerprint;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.TapExplorer;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;

import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;

/** Real RF ingress and controller execution: proposal source must not erase a physical retry. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class RetrySource098Test {
    private static final String A = "0102030405", B = "060708090A";
    private Review060RegressionTest fixture;
    private SmartCoordinator smart;
    private ActivationController controller;
    private QueuedWorker worker;
    private String contact;
    private Runnable onConnect = () -> {}, beforeActivate = () -> {};
    private long heldEpoch;
    private long previousTap;
    private final List<String> activated = new ArrayList<>();

    public static class Broker extends Review060RegressionTest.Broker {
        static final List<Bundle> executions = new ArrayList<>(), corrections = new ArrayList<>();
        static int candidateReads;
        static Bundle held;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerHeldFallback")) { candidateReads++; return held == null ? new Bundle() : held.deepCopy(); }
            if (method.equals("readerCandidateState")) {
                assertNotNull("Automatic admission must declare its candidate contract", extras);
                assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, extras.getInt("candidateSchema", -1));
                candidateReads++;
                Bundle state = candidate == null ? new Bundle() : candidate.deepCopy();
                state.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
                return state;
            }
            if (method.equals("readerExecution")) executions.add(new Bundle(extras));
            if (method.equals("readerReject")) corrections.add(new Bundle(extras));
            return super.call(method, arg, extras);
        }
    }

    private static final class QueuedWorker extends AbstractExecutorService {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        private boolean stopped;
        @Override public void shutdown() { stopped = true; }
        @Override public List<Runnable> shutdownNow() {
            stopped = true; List<Runnable> pending = new ArrayList<>(tasks); tasks.clear(); return pending;
        }
        @Override public boolean isShutdown() { return stopped; }
        @Override public boolean isTerminated() { return stopped && tasks.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
        @Override public void execute(Runnable task) {
            if (stopped) throw new java.util.concurrent.RejectedExecutionException();
            tasks.addLast(task);
        }
        void runAll() { while (!tasks.isEmpty()) tasks.removeFirst().run(); }
    }

    @Before public void setup() throws Exception {
        fixture = new Review060RegressionTest(); fixture.setup(); smart = fixture.smart;
        Broker.executions.clear(); Broker.corrections.clear(); Broker.candidateReads = 0; Broker.held = null; activated.clear();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        worker = new QueuedWorker();
        var preferences = fixture.context.getSharedPreferences("retry098_controller", 0);
        assertTrue(preferences.edit().clear().commit());
        controller = new ActivationController(preferences, fixture.wallet.gate, aid -> {
            onConnect.run(); return new ActivationController.Session() {
            @Override public boolean activate() { activated.add(aid); return true; }
            @Override public boolean activate(java.util.function.BooleanSupplier permitted) throws Exception {
                beforeActivate.run(); return ActivationController.Session.super.activate(permitted);
            }
            @Override public Bundle verify() { throw new AssertionError("Automatic selection must not read the chip"); }
            @Override public void close() {}
        }; }, "retry098", worker);
        set(fixture.wallet, "activationController", controller);
        ((RfSession)get(smart, "rfSession")).finish(); set(smart, "rfActive", false);
        explorer().reset();
    }

    @After public void cleanup() {
        if (fixture != null) { smart.close(); worker.runAll(); fixture.cleanup(); fixture = null; }
    }

    private static long now() { return SystemClock.elapsedRealtime(); }
    private TapExplorer explorer() throws Exception { return (TapExplorer)get(smart, "explorer"); }
    private VisitTracker visits() throws Exception { return (VisitTracker)get(smart, "visits"); }
    private SmartEngine engine() throws Exception { return (SmartEngine)get(smart, "engine"); }
    private Bundle event(String type, String value) {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", value);
        event.putString("session", contact); event.putLong("at", now());
        if (type.equals("DISCOVERY")) event.putLong("discoveryEpoch", heldEpoch);
        return event;
    }
    private void ingress(String type, String value) {
        if (type.equals("HCI")) Broker.held = null;
        if (Broker.held != null && (type.equals("RF_ON") || type.equals("RF_OFF"))) {
            Broker.held.putBoolean("fieldOn",type.equals("RF_ON")); Broker.held.putLong("fieldAt",now());
        }
        smart.nativeEvent(event(type, value)); fixture.idle();
    }
    private void begin(String session) { contact = session; ingress("RF_ON", ""); }
    private void beginRetry() throws Exception {
        begin("first098"); assertFalse(explorer().retrying()); assertNoExecution();
        previousTap = (Long)get(smart, "tapSerial");
        fixture.waitMs(100); ingress("HCI", A);
        assertEquals(previousTap, ((Long)get(smart, "lastUnknownTap")).longValue());
        ingress("RF_OFF", ""); fixture.waitMs(400);
        begin("retry098"); assertTrue(explorer().retrying());
    }
    private void candidate(String aid, long revision) {
        candidate(aid,revision,95);
    }
    private void candidate(String aid,long revision,int strength) {
        boolean complete = !aid.isEmpty() && strength >= 95;
        Bundle event = event("CANDIDATE", complete ? aid : ""), scores = new Bundle();
        if (!aid.isEmpty()) scores.putInt(aid,strength);
        event.putBundle("matches", scores); event.putLong("revision", revision);
        event.putLong("readerLearningGeneration", Broker.generation);
        event.putBoolean("evidenceReady", false); event.putBoolean("requestComplete", complete);
        event.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); event.putLong("requestConflictAt", -1);
        event.putStringArrayList("requestEligible", Review060RegressionTest.requestEligible(smart, complete));
        event.putLong("requestQualifiedAt", complete ? now() : -1);
        event.putLong("requestObservedAt", complete ? now() : -1);
        event.putLong("requestEpoch", complete ? revision : -1);
        event.putString("scene", ""); event.putString("measurement", "request098:" + revision);
        Broker.candidate = event; smart.nativeEvent(event); fixture.idle();
    }
    private void radioTrial(String aid) throws Exception {
        SmartEngine.Frame current = (SmartEngine.Frame)get(smart, "frame");
        Map<String,Integer> radios = SceneFingerprint.radios(current.signals());
        assertFalse("The trial must match a real observed radio frame", radios.isEmpty());
        Map<String,Long> observed = new HashMap<>(); Map<String,String> measured = new HashMap<>();
        for (String key : radios.keySet()) { observed.put(key, now()); measured.put(key, "scan098:" + key); }
        long wall = ((java.util.function.LongSupplier)get(smart, "wallClock")).getAsLong();
        SmartEngine.Frame sample = new SmartEngine.Frame(radios, Set.of(), now(), current.hour(), observed);
        var identity = new EvidenceIdentity("history098", "visit098", "scan098", "earlier-exploration",
            EvidenceIdentity.Origin.ASSOCIATION, measured);
        ((ObservationLedger)get(smart,"observations")).record("history098",aid,sample,wall,false,false,identity);
        engine().learn(aid,sample,wall,true,false,false,identity);
        Method evaluate = SmartCoordinator.class.getDeclaredMethod("evaluate", boolean.class);
        evaluate.setAccessible(true); evaluate.invoke(smart, false);
        SmartEngine.Decision choice = (SmartEngine.Decision)get(smart, "decision");
        assertEquals(aid, choice.aid()); assertEquals(SmartEngine.Readiness.TRIAL, choice.readiness());
        assertTrue(choice.change());
        set(smart, "lastChoiceKey", "");
        Method forward = SmartCoordinator.class.getDeclaredMethod("forwardChoice", Object.class);
        forward.setAccessible(true); forward.invoke(smart, new Object[]{null}); fixture.idle();
    }
    private void assertNoExecution() {
        assertTrue(activated.isEmpty()); assertTrue(Broker.executions.isEmpty());
    }
    private void execute(EvidenceIdentity.Origin expected) throws Exception {
        assertEquals("QUEUED", controller.snapshot().getBundle("last").getString("stage"));
        assertNoExecution(); worker.runAll(); fixture.idle();
        assertEquals(String.valueOf(controller.snapshot().getBundle("last")),List.of(B), activated);
        assertTrue("A supported prediction or trial must pass the current authoritative candidate read", Broker.candidateReads > 0);
        assertEquals("SERVICE_ACCEPTED", controller.snapshot().getBundle("last").getString("stage"));
        assertEquals(expected, visits().origin());
        assertEquals(expected == EvidenceIdentity.Origin.EXPLORATION, get(smart, "tapWasExplored"));
        Bundle execution = Broker.executions.stream().filter(e -> "started".equals(e.getString("stage")))
            .findFirst().orElseThrow();
        assertEquals(expected == EvidenceIdentity.Origin.EXPLORATION ? "exploration" : "prediction", execution.getString("source"));
        assertEquals(contact, execution.getString("session")); assertEquals(B, execution.getString("aid"));
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
        assertTrue(engine().samples.stream().noneMatch(MemoryPolicy::established));
    }
    private void assertPreviousObservationCorrected() throws Exception {
        assertEquals(previousTap, ((Long)get(smart, "correctedThrough")).longValue());
        assertTrue(Broker.corrections.stream().anyMatch(e -> A.equals(e.getString("aid"))
            && "first098".equals(e.getString("session")) && "retry".equals(e.getString("cause"))));
    }

    @Test public void wirelessSupportedRetapUsesExplorationSourceAndRetractsPreviousUnknown() throws Exception {
        beginRetry(); fixture.waitMs(50); radioTrial(B);
        assertTrue("The supported radio trial runs before the 350 ms round-robin fallback", now() < (Long)get(smart, "tapStarted") + 350);
        execute(EvidenceIdentity.Origin.EXPLORATION); assertPreviousObservationCorrected();
    }

    @Test public void protocolSupportedRetapUsesExplorationSourceAndRetractsPreviousUnknown() throws Exception {
        beginRetry(); fixture.waitMs(50); candidate(B, 1);
        execute(EvidenceIdentity.Origin.EXPLORATION); assertPreviousObservationCorrected();
    }

    @Test public void newContactWirelessPredictionRemainsModel() throws Exception {
        begin("new-radio098"); assertFalse(explorer().retrying()); radioTrial(B);
        execute(EvidenceIdentity.Origin.MODEL); assertTrue(Broker.corrections.isEmpty());
    }
    @Test public void firstContactPartialProtocolWithArchivedRadioExecutesAsPrediction() throws Exception {
        begin("partial0931");
        candidate(B,1,85); assertNoExecution(); radioTrial(B);
        assertTrue(smart.status().getString("effectiveChoice","").contains("部分协议")
            || ((String)get(smart,"effectiveChoice")).contains("部分协议"));
        execute(EvidenceIdentity.Origin.MODEL);
    }
    @Test public void withdrawnPartialProtocolCancelsQueuedRadioTrial() throws Exception {
        begin("withdrawn0931"); candidate(B,1,85); radioTrial(B);
        assertEquals("QUEUED",controller.snapshot().getBundle("last").getString("stage"));
        candidate("",2); worker.runAll(); fixture.idle(); assertNoExecution();
    }
    private void openDiscovery() {
        begin("held0932"); fixture.waitMs(1100); assertNoExecution();
        reportDiscovery();
    }
    private void reportDiscovery() { reportDiscovery("open"); }
    private void reportDiscovery(String kind) {
        if (Broker.held == null || Broker.held.getLong("discoveryAt",-1) < 0) heldEpoch++;
        Bundle state = new Bundle(); state.putInt("candidateSchema",EnvironmentProvider.CANDIDATE_SCHEMA);
        state.putLong("discoveryEpoch",heldEpoch); state.putBoolean("fieldOn",true); state.putLong("fieldAt",now());
        state.putString("session",contact); state.putLong("discoveryAt",now()); state.putBoolean("unmatched",true);
        Broker.held = state; ingress("DISCOVERY",kind);
    }
    @Test public void repeatedRequestTrialExecutesOnFirstContactAndKeepsExplorationSource() throws Exception {
        begin("mixed0933"); fixture.waitMs(1200); assertNoExecution(); reportDiscovery("repeat");
        assertFalse(explorer().retrying()); execute(EvidenceIdentity.Origin.EXPLORATION);
        assertTrue(((String)get(smart,"effectiveChoice")).contains("完整重试周期"));
        assertTrue(Broker.corrections.isEmpty());
    }
    private void confirmPreselection() throws Exception {
        smart.manualPending(A, "before-field");
        var confirmation = SmartCoordinator.class.getDeclaredMethod("confirmManual", String.class);
        confirmation.setAccessible(true); confirmation.invoke(smart, A);
        fixture.waitMs(20);
    }
    private void preselectBeforeEntry() throws Exception {
        confirmPreselection();
        begin("manual0934");
        fixture.waitMs(1200);
        assertTrue((long)get(smart, "manualUntil") > now());
        assertNoExecution();
    }
    private void assertManualTrialQueued() throws Exception {
        assertNotNull("last=" + get(smart,"lastAttempt") + ", choice=" + get(smart,"effectiveChoice")
            + ", hold=" + get(smart,"heldFallback") + ", manual=" + get(smart,"manualAt") + "/" + get(smart,"manualConfirmedAt")
            + ", field=" + get(smart,"tapStarted") + ", actual=" + get(smart,"actual") + ", entered=" + get(smart,"tapInitialAid"),
            controller.snapshot().getBundle("last"));
    }
    @Test public void preselectedCardCanYieldToRepeatedRequestsBeforeRemoval() throws Exception {
        preselectBeforeEntry();
        reportDiscovery("open"); worker.runAll(); fixture.idle(); assertNoExecution();
        reportDiscovery("repeat"); assertManualTrialQueued();
        execute(EvidenceIdentity.Origin.EXPLORATION);
        assertEquals(0L, get(smart, "manualUntil"));
    }
    @Test public void newManualSelectionDuringBindingCancelsTheHeldTrial() throws Exception {
        preselectBeforeEntry(); reportDiscovery("repeat"); assertManualTrialQueued();
        assertEquals("QUEUED", controller.snapshot().getBundle("last").getString("stage"));
        smart.manualPending(A, "on-field-correction");
        worker.runAll(); fixture.idle(); assertNoExecution();
        assertTrue((long)get(smart, "manualUntil") > now());
    }
    private int forwarded;
    private String stalledBridgeAid=""; private long stalledBridgeAt=-1;
    private void deliverReaderEvents() {
        fixture.idle();
        while (forwarded < Broker.events.size()) {
            Bundle event = Broker.events.get(forwarded++);
            String type = event.getString("type", "");
            contact = event.getString("session", "");
            if (type.equals("CANDIDATE")) Broker.candidate = event.deepCopy();
            if (type.equals("STALLED")) { stalledBridgeAid=event.getString("value"); stalledBridgeAt=event.getLong("at"); }
            if (type.equals("HCI")) { stalledBridgeAid=""; stalledBridgeAt=-1; Broker.held=null; }
            if (Broker.held != null && (type.equals("RF_ON") || type.equals("RF_OFF"))) {
                Broker.held.putBoolean("fieldOn",type.equals("RF_ON")); Broker.held.putLong("fieldAt",event.getLong("at"));
            }
            if (type.equals("DISCOVERY")) {
                if (Broker.held == null || Broker.held.getLong("discoveryAt",-1) < 0) heldEpoch++;
                event = event.deepCopy(); event.putLong("discoveryEpoch",heldEpoch);
                Bundle state = new Bundle(); state.putString("session", contact);
                state.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
                state.putString("stalledAid",stalledBridgeAid); state.putLong("stalledAt",stalledBridgeAt);
                state.putBoolean("unmatched", true); state.putLong("discoveryEpoch",heldEpoch);
                state.putBoolean("fieldOn",true); state.putLong("fieldAt",event.getLong("at"));
                state.putLong("discoveryAt", event.getString("value", "").equals("end") ? -1 : event.getLong("at"));
                Broker.held = state;
            }
            smart.nativeEvent(event); fixture.idle();
        }
    }
    private void receivePacket(int tech, byte[] bytes, long micros) {
        byte[] packet = io.github.tinelese.nfccardcontrol.core.Repair065Test.packet(25, tech, bytes, micros);
        fixture.reader.nativeVendor(packet.length,packet,now()); deliverReaderEvents();
    }
    @Test public void singleFieldWithPreselectedCardAndRecurringUnknownRxReachesActivation() throws Exception {
        confirmPreselection();
        fixture.reader.nativeField(true,now()); deliverReaderEvents();
        receivePacket(1,new byte[]{0x52},100);
        for (int i=0; i<3; i++) {
            receivePacket(3,new byte[]{0x60,0x27},1000+i*400000);
            receivePacket(4,new byte[]{0},2000+i*400000);
            fixture.waitMs(390);
            receivePacket(1,new byte[]{0x52},400100+i*400000);
        }
        receivePacket(3,new byte[]{0x60,0x27},1201000);
        receivePacket(4,new byte[]{0},1202000);
        assertManualTrialQueued(); execute(EvidenceIdentity.Origin.EXPLORATION);
        assertEquals(1L,Broker.events.stream().filter(e -> "RF_ON".equals(e.getString("type"))).count());
        assertFalse(Broker.events.stream().anyMatch(e -> "RF_OFF".equals(e.getString("type"))));
    }
    @Test public void holdingWithoutRemovingCanTryTheOnlyOtherCardExactlyOnce() throws Exception {
        openDiscovery(); assertFalse(explorer().retrying());
        execute(EvidenceIdentity.Origin.EXPLORATION); assertTrue(Broker.corrections.isEmpty());
        ingress("DISCOVERY","open"); worker.runAll(); assertEquals(List.of(B),activated);
    }
    @Test public void newNativeExchangeOrFieldDepartureWithdrawsAHeldTrialBeforeExecution() throws Exception {
        openDiscovery(); assertEquals("QUEUED",controller.snapshot().getBundle("last").getString("stage"));
        Broker.held = null; ingress("RF_OFF",""); worker.runAll(); fixture.idle(); assertNoExecution();
    }
    @Test public void heldTrialReadsAuthorityEvenWhenWithdrawalWasNotDelivered() throws Exception {
        openDiscovery(); assertEquals("QUEUED",controller.snapshot().getBundle("last").getString("stage"));
        Broker.held.putLong("discoveryAt",-1); worker.runAll(); fixture.idle(); assertNoExecution();
    }
    @Test public void threeUnresolvedCardsDoNotTriggerAnArbitraryHeldTrial() throws Exception {
        begin("three0932"); fixture.waitMs(1100);
        String third = "1122334455";
        set(smart,"accessAids",Set.of(A,B,third));
        set(smart,"cards",List.of(new SmartEngine.Card(A,"A",true,""),new SmartEngine.Card(B,"B",true,""),
            new SmartEngine.Card(third,"third",true,"")));
        assertEquals(3,((Set<?>)get(smart,"accessAids")).size());
        reportDiscovery(); worker.runAll(); fixture.idle(); assertNoExecution();
    }
    @Test public void parsedFailureWithCurrentNativeHciCanTryAlternativeOnSameTap() throws Exception {
        begin("failed0932"); fixture.waitMs(100); ingress("HCI",A);
        long failedAt = now();
        Broker.held = new Bundle(); Broker.held.putInt("candidateSchema",EnvironmentProvider.CANDIDATE_SCHEMA);
        Broker.held.putString("session",contact); Broker.held.putLong("hciAt",failedAt); Broker.held.putString("hciAid",A);
        Broker.held.putBoolean("unmatched",true); Broker.held.putBoolean("fieldOn",true); Broker.held.putLong("fieldAt",now());
        var evidence = SmartCoordinator.class.getDeclaredMethod("evidence",String.class,
            io.github.tinelese.nfccardcontrol.core.DailyLearning.Evidence.class,long.class);
        evidence.setAccessible(true);
        evidence.invoke(smart,A,io.github.tinelese.nfccardcontrol.core.DailyLearning.Evidence.PARSED_FAILURE,failedAt);
        fixture.idle(); fixture.waitMs(240); assertFalse(explorer().retrying()); execute(EvidenceIdentity.Origin.EXPLORATION);
    }

    @Test public void newContactProtocolPredictionRemainsModel() throws Exception {
        begin("new-protocol098"); assertFalse(explorer().retrying()); candidate(B, 1);
        execute(EvidenceIdentity.Origin.MODEL); assertTrue(Broker.corrections.isEmpty());
    }

    @Test public void supportedCurrentCardWithoutExecutionPreservesInheritedModelSource() throws Exception {
        beginRetry(); visits().selected(A, "original-model098", EvidenceIdentity.Origin.MODEL, now(), System.currentTimeMillis());
        candidate(A, 1); fixture.waitMs(700); worker.runAll(); fixture.idle();
        assertNoExecution(); assertEquals(EvidenceIdentity.Origin.MODEL, visits().origin());
        assertFalse((Boolean)get(smart, "tapWasExplored")); assertTrue(Broker.corrections.isEmpty());
        assertTrue(controller.snapshot().getParcelableArrayList("history").isEmpty());
    }

    @Test public void contactAfterRetryDeadlineCannotRelabelPredictionAsExploration() throws Exception {
        begin("expired-first098");
        visits().selected(A, "inherited-model098", EvidenceIdentity.Origin.MODEL, now(), System.currentTimeMillis());
        fixture.waitMs(100); ingress("RF_OFF", ""); fixture.waitMs(TapExplorer.RETAP_MS + 1);
        begin("expired-second098"); assertFalse(explorer().retrying());
        assertEquals("Elapsed time does not erase the prior execution source", EvidenceIdentity.Origin.MODEL, visits().origin());
        candidate(B, 1); execute(EvidenceIdentity.Origin.MODEL); assertTrue(Broker.corrections.isEmpty());
    }

    @Test public void withdrawnQueuedRetapCannotChangeSourceOrRetractPreviousObservation() throws Exception {
        beginRetry(); fixture.waitMs(50); candidate(B, 1);
        EvidenceIdentity.Origin previous = visits().origin();
        fixture.waitMs(10); candidate("", 2); worker.runAll(); fixture.idle();
        assertNoExecution(); assertEquals(previous, visits().origin()); assertTrue(Broker.corrections.isEmpty());
        assertEquals("CANCELLED", controller.snapshot().getBundle("last").getString("stage"));
        assertFalse(controller.snapshot().getBundle("last").getBoolean("activationStarted"));
    }

    @Test public void earlyUnknownHciThenHaltAndShortRfCyclesSwitchesOnFirstContact() throws Exception {
        fixture.reader.nativeField(true,now()); deliverReaderEvents();
        fixture.waitMs(220);
        fixture.reader.nativeTransaction(new byte[]{1,2,3,4,5},now()); deliverReaderEvents();
        receivePacket(1,new byte[]{0x26},100000);
        for (int i=0;i<3;i++) {
            receivePacket(3,new byte[]{0x60,0x2c},101000+i*250000);
            receivePacket(1,new byte[]{0x50,0},102000+i*250000);
            fixture.reader.nativeField(false,now()); deliverReaderEvents();
            fixture.waitMs(40); fixture.reader.nativeField(true,now()); deliverReaderEvents();
            fixture.waitMs(180); receivePacket(1,new byte[]{0x26},350000+i*250000);
        }
        assertTrue("No removal is needed", now()-(long)get(smart,"tapStarted")<1500);
        assertEquals(1L,get(fixture.reader,"physicalSession"));
        assertEquals("QUEUED",controller.snapshot().getBundle("last").getString("stage"));
        execute(EvidenceIdentity.Origin.EXPLORATION);
    }
    @Test public void unknownHciWithoutNewFullRetriesNeverAuthorizesAnotherCard() throws Exception {
        begin("hci-only0936"); fixture.waitMs(220); ingress("HCI",A);
        fixture.waitMs(1500); reportDiscovery("open"); worker.runAll(); fixture.idle(); assertNoExecution();
    }
    @Test public void newHciWithdrawsQueuedTrialUntilNewRetryEvidence() throws Exception {
        openDiscovery(); fixture.waitMs(1); ingress("HCI",A); Broker.held=null;
        worker.runAll(); fixture.idle(); assertNoExecution();
        fixture.waitMs(650); reportDiscovery("repeat"); execute(EvidenceIdentity.Origin.EXPLORATION);
    }
    @Test public void freshRepeatedEvidenceTriesThreeCardsOnceAndNeverCyclesBack() throws Exception {
        String third="1122334455";
        begin("three-repeat0936"); fixture.waitMs(700);
        set(smart,"accessAids",Set.of(A,B,third));
        set(smart,"cards",List.of(new SmartEngine.Card(A,"A",true,""),new SmartEngine.Card(B,"B",true,""),
            new SmartEngine.Card(third,"C",true,"")));
        set(smart,"cardObjects",Map.of(A,new Review060RegressionTest.Card(A),B,new Review060RegressionTest.Card(B),
            third,new Review060RegressionTest.Card(third)));
        reportDiscovery("repeat"); worker.runAll(); fixture.idle();
        assertEquals(List.of(B),activated); assertTrue(smart.controlReported(B)); fixture.idle();
        fixture.waitMs(650); reportDiscovery("repeat"); worker.runAll(); fixture.idle();
        assertEquals(List.of(B,third),activated); assertTrue(smart.controlReported(third)); fixture.idle();
        fixture.waitMs(650); reportDiscovery("repeat"); worker.runAll(); fixture.idle();
        assertEquals(List.of(B,third),activated);
        assertEquals(0L,get(smart,"parsedSuccesses"));
        assertEquals(contact,get(smart,"nativeSessionKey"));
    }
    @Test public void repeatedEvidenceDuringBindingCannotStartASecondActivation() throws Exception {
        begin("binding0936"); fixture.waitMs(650); reportDiscovery("repeat");
        fixture.waitMs(650); reportDiscovery("repeat");
        worker.runAll(); fixture.idle(); assertTrue(activated.size()<=1);
        fixture.waitMs(650); reportDiscovery("repeat"); worker.runAll(); fixture.idle();
        assertTrue("No observed new current card yet",activated.size()<=1);
    }
    @Test public void explicitlyCompletedContactCannotReopenForNewRetryEvidence() throws Exception {
        begin("success0936"); fixture.waitMs(650);
        ((RfSession)get(smart,"rfSession")).transaction(); explorer().success();
        reportDiscovery("repeat"); worker.runAll(); fixture.idle(); assertNoExecution();
    }

    private void queueStalledContact() throws Exception {
        fixture.reader.nativeField(true,now()); deliverReaderEvents();
        receivePacket(1,new byte[]{0x26},1000);
        receivePacket(3,new byte[]{0x60,0x2c},6000);
        receivePacket(1,new byte[]{0x50,0},7000);
        fixture.waitMs(190); fixture.reader.nativeTransaction(new byte[]{1,2,3,4,5},now()); deliverReaderEvents();
        for (int i=0;i<50 && worker.tasks.isEmpty();i++) {
            fixture.reader.nativeField(false,now()); deliverReaderEvents(); fixture.waitMs(2);
            fixture.reader.nativeField(true,now()); deliverReaderEvents(); fixture.waitMs(20);
            // The actual reported shape is RF_OFF/RF_ON/TX/REQA, with no
            // further authentication after the first HCI. Batch it as ST does.
            java.io.ByteArrayOutputStream merged=new java.io.ByteArrayOutputStream();
            merged.writeBytes(new byte[]{0,0,0,49,32,0});
            int[] kinds={17,16,24,25,17,16};
            for(int k=0;k<kinds.length;k++) {
                byte[] one=io.github.tinelese.nfccardcontrol.core.Repair065Test.packet(kinds[k],kinds[k]==25?1:0,
                    new byte[]{kinds[k]==25?(byte)0x26:0},200000+i*25000+k*100);
                merged.write(one,6,one.length-6);
            }
            byte[] batch=merged.toByteArray(); fixture.reader.nativeVendor(batch.length,batch,now()); deliverReaderEvents();
        }
        assertTrue("Continuous post-HCI polls must create a request: "+smart.status(), !worker.tasks.isEmpty());
        assertTrue(now()-(long)get(smart,"tapStarted")<1800);
        assertEquals(1L,get(fixture.reader,"physicalSession"));
    }
    @Test public void oneRequestThenHciAndOnlyRepollingSwitchesWithoutAnotherPresentation() throws Exception {
        queueStalledContact();
        assertTrue(Broker.events.stream().anyMatch(e -> "STALLED".equals(e.getString("type"))));
        assertNull("The old wrong-card exchange cannot remain pending learning",get(smart,"pendingLearning"));
        execute(EvidenceIdentity.Origin.EXPLORATION);
        assertTrue(engine().samples.isEmpty());
    }
    @Test public void sameAidSecondHciCanPublishFreshStallWithoutAnotherContact() throws Exception {
        queueStalledContact();
        long first=Broker.events.stream().filter(e -> "STALLED".equals(e.getString("type"))).count();
        assertEquals(1,first);
        receivePacket(3,new byte[]{0x60,0x2c},3_000_000);
        fixture.waitMs(20);
        fixture.reader.nativeTransaction(new byte[]{1,2,3,4,5},now()); deliverReaderEvents();
        for(int i=0;i<9;i++) {
            fixture.waitMs(120); receivePacket(1,new byte[]{0x26},3_100_000+i*120_000);
        }
        assertEquals(2,Broker.events.stream().filter(e -> "STALLED".equals(e.getString("type"))).count());
        assertEquals(1L,get(fixture.reader,"physicalSession"));
    }
    @Test public void passiveWrongCardHciDoesNotCreateSelectableAssociationAfterQuietDeparture() throws Exception {
        fixture.cleanup(); fixture=null;
        FrameCapture097Test.Rig rig=new FrameCapture097Test.Rig(); rig.setup();
        try {
            ((VisitTracker)get(rig.smart,"visits")).selected(A,"unknown-startup",EvidenceIdentity.Origin.UNATTRIBUTED,
                now(),System.currentTimeMillis());
            rig.begin("unknown-target0937",FrameCapture097Test.packet(FrameCapture097Test.RADIOS,now(),"measured-company"));
            rig.fixture.waitMs(200); rig.hci(A,now()); rig.fixture.waitMs(1); rig.finish();
            assertEquals(1,rig.ledger().visits.size());
            assertTrue("Measured wrong-card HCI must not enroll a selectable target",rig.engine().samples.isEmpty());
            assertTrue(rig.ledger().visits.stream().noneMatch(v -> v.learningIdentity().supportsTrialObservation()));
        } finally { rig.close(); }
    }
    @Test public void repeatedFieldOnlyOrHciWithoutRequestCannotOfferStalledFallback() throws Exception {
        fixture.reader.nativeField(true,now()); deliverReaderEvents();
        fixture.waitMs(100); fixture.reader.nativeTransaction(new byte[]{1,2,3,4,5},now()); deliverReaderEvents();
        for(int i=0;i<6;i++) { fixture.waitMs(210); receivePacket(1,new byte[]{0x26},100000+i*250000); }
        assertFalse(Broker.events.stream().anyMatch(e -> "STALLED".equals(e.getString("type")))) ;
        worker.runAll(); fixture.idle(); assertNoExecution();
    }


    @Test public void newerPollsDuringBindingKeepTheSameTrialCapability() throws Exception {
        begin("refresh0938"); fixture.waitMs(700); reportDiscovery("repeat");
        Object grant=get(smart,"heldFallback");
        onConnect=() -> { fixture.waitMs(210); reportDiscovery("repeat"); };
        execute(EvidenceIdentity.Origin.EXPLORATION);
        assertSame(grant,get(smart,"heldFallback")); assertEquals(1,activated.size());
    }
    @Test public void revokedAndReopenedDiscoveryCannotAuthorizeTheOldQueue() throws Exception {
        openDiscovery();
        // Lose the withdrawal callback: the Provider's epoch still fences the old queue.
        Broker.held.putLong("discoveryEpoch",++heldEpoch);
        worker.runAll(); fixture.idle(); assertNoExecution();
    }
    private void assertWorkerWaiting(Thread thread) throws Exception {
        long limit=System.nanoTime()+200_000_000L;
        while(thread.isAlive() && thread.getState()!=Thread.State.TIMED_WAITING && System.nanoTime()<limit) Thread.yield();
        assertTrue("The claimed request must wait across the short OFF instead of cancelling",thread.isAlive());
        assertEquals(Thread.State.TIMED_WAITING,thread.getState());
    }
    private void executeAcrossGap(int phase, boolean depart) throws Exception {
        if(phase==3) {beginRetry(); fixture.waitMs(400);}
        else queueStalledContact();
        java.util.concurrent.CountDownLatch connected=new java.util.concurrent.CountDownLatch(1);
        Runnable interruptField=() -> {
            smart.nativeEvent(event("RF_OFF",""));
            if(Broker.held!=null) {Broker.held.putBoolean("fieldOn",false); Broker.held.putLong("fieldAt",now());}
            connected.countDown();
        };
        if(phase==1 || phase==3) onConnect=interruptField;
        else if(phase==2) beforeActivate=interruptField;
        else { ingress("RF_OFF",""); connected.countDown(); }
        var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Runnable request=worker.tasks.removeFirst();
        Thread thread=new Thread(() -> {try {request.run();} catch(Throwable e) {failure.set(e);}},"held-delivery-test");
        thread.start();
        try {
            assertTrue(connected.await(1,TimeUnit.SECONDS)); assertWorkerWaiting(thread);
            fixture.waitMs(depart ? 351 : 20);
            if(!depart) ingress("RF_ON","");
            thread.join(2000); assertFalse("Activation must finish in its original bounded window",thread.isAlive());
            if(failure.get()!=null) throw new AssertionError(failure.get());
            fixture.idle();
            if(depart) assertNoExecution();
            else { assertEquals(List.of(B),activated); assertEquals("SERVICE_ACCEPTED",controller.snapshot().getBundle("last").getString("stage")); }
        } finally {thread.interrupt(); thread.join(2000);}
    }
    @Test public void queuedStalledTrialWaitsForShortRfRecoveryWithoutAnotherPresentation() throws Exception {
        executeAcrossGap(0,false);
    }
    @Test public void boundStalledTrialWaitsForShortRfRecoveryWithoutAnotherPresentation() throws Exception {
        executeAcrossGap(1,false);
    }
    @Test public void retapFallbackWaitsForShortRfRecoveryDuringBinding() throws Exception {
        executeAcrossGap(3,false);
    }
    @Test public void finalHardwareAdmissionWaitsForShortRfRecovery() throws Exception {
        executeAcrossGap(2,false);
    }
    @Test public void heldTrialWaitCannotOutliveRealDeparture() throws Exception {
        executeAcrossGap(1,true);
    }
    @Test public void ownExecutionNoticeDoesNotWithdrawFinalHardwareAdmission() throws Exception {
        queueStalledContact();
        beforeActivate=() -> {
            Bundle execution=Broker.executions.stream().filter(e -> "started".equals(e.getString("stage"))).reduce((a,b)->b).orElseThrow();
            Bundle config=new Bundle();
            for(String key:List.of("id","aid","session","stage","epoch","source"))
                config.putString("execution"+Character.toUpperCase(key.charAt(0))+key.substring(1),execution.getString(key));
            config.putLong("executionAt",execution.getLong("at")); config.putLong("executionSequence",execution.getLong("sequence"));
            try {
                Method boundary=ReaderRuntime.class.getDeclaredMethod("executionBoundary",Bundle.class,long.class);
                boundary.setAccessible(true); boundary.invoke(fixture.reader,config,now()); deliverReaderEvents();
            } catch(ReflectiveOperationException e) {throw new AssertionError(e);}
        };
        execute(EvidenceIdentity.Origin.EXPLORATION);
        assertEquals("exploration",get(fixture.reader,"executionSource"));
    }
    @Test public void sameContactRfMarkersAndPollRefreshDoNotWithdrawStalledQueue() throws Exception {
        queueStalledContact();
        fixture.reader.nativeField(false,now()); deliverReaderEvents(); fixture.waitMs(2);
        fixture.reader.nativeField(true,now()); deliverReaderEvents(); fixture.waitMs(210);
        receivePacket(1,new byte[]{0x26},2400000);
        execute(EvidenceIdentity.Origin.EXPLORATION); assertEquals(1L,get(fixture.reader,"physicalSession"));
    }
}
