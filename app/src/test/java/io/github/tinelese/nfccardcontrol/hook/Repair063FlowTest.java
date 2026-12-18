package io.github.tinelese.nfccardcontrol.hook;

import android.content.Intent;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class Repair063FlowTest {
    private final Review060RegressionTest f = new Review060RegressionTest();
    @Before public void setup() throws Exception { f.setup(); }
    @After public void cleanup() { f.cleanup(); }
    private Object invoke(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(o, args);
    }
    private void off() { f.smart.nativeEvent(f.event("RF_OFF", "")); f.idle(); f.waitMs(500); }
    private void nativeUse(long base) throws Exception {
        nativeUse(base, "NATIVE_RESULT");
    }
    private void nativeUse(long base, String origin) throws Exception {
        f.reader.nativeField(true, SystemClock.elapsedRealtime()); f.idle();
        if (origin != null) Broker.source(f.reader, A, origin);
        f.vendor(maturePacket(base));
        f.reader.nativeTransaction(new byte[]{1,2,3,4,5}, SystemClock.elapsedRealtime()); f.idle();
    }
    private void nativeOff() { f.reader.nativeField(false, SystemClock.elapsedRealtime()); f.idle(); }
    @Test public void repeatedUnresolvedReaderContactsCommitOnlyLastAfterQuietPeriod() throws Exception {
        for (int i = 0; i < 6; i++) {
            nativeUse(1000 + i * 80000); f.waitMs(2000); nativeOff(); f.waitMs(500);
            assertTrue("No profile during ongoing retries", f.profiles().isEmpty());
        }
        f.waitMs(13000); assertEquals(1, f.profiles().size());
        nativeUse(600000); nativeOff(); f.waitMs(13000); assertEquals(2, f.profiles().size());
    }
    @Test public void longContinuousFieldDoesNotCreateAnIndependentReaderVisit() throws Exception {
        nativeUse(1000); f.waitMs(30000); assertTrue(f.profiles().isEmpty());
        nativeOff(); f.waitMs(13000); assertEquals(1, f.profiles().size());
    }
    @Test public void missingOrModelVisitSourceCannotTurnQuietHciIntoProtocolSupport() throws Exception {
        nativeUse(1000, null); nativeOff(); f.waitMs(13000);
        assertTrue(f.profiles().isEmpty());
        assertEquals(1, ((List<?>)get(f.reader, "observedProfiles")).size());
        nativeUse(80000, "MODEL"); nativeOff(); f.waitMs(13000);
        assertTrue("A new RF contact alone cannot make the selected model target independent", f.profiles().isEmpty());
        assertEquals(2, ((List<?>)get(f.reader, "observedProfiles")).size());
        nativeUse(160000); nativeOff(); f.waitMs(13000);
        assertEquals("A later explicit passive contact may contribute one inferred association", 1, f.profiles().size());
        assertEquals("Unconfirmed observations are retained separately", 2, ((List<?>)get(f.reader, "observedProfiles")).size());
    }
    @Test public void retapWithoutHciCancelsPreviousNativeAndDailyWeakLearning() throws Exception {
        nativeUse(1000); f.smart.swipe(A); f.idle(); nativeOff(); off();
        f.reader.nativeField(true, SystemClock.elapsedRealtime()); f.idle();
        set(f.smart, "manualUntil", SystemClock.elapsedRealtime() + 20000);
        f.smart.nativeEvent(f.event("RF_ON", "")); f.idle();
        nativeOff(); off(); f.waitMs(14000);
        assertTrue(f.profiles().isEmpty());
        assertTrue(((DailyLearning)get(f.smart, "daily")).tentative.isEmpty());
    }
    @Test public void eightOngoingSameCardReportsCannotInflateDailySamples() throws Exception {
        set(f.smart, "manualUntil", SystemClock.elapsedRealtime() + 120000);
        for (int i = 0; i < 8; i++) {
            f.smart.swipe(A); f.idle(); off();
            if (i < 7) { f.smart.nativeEvent(f.event("RF_ON", "")); f.idle(); }
            assertTrue(((DailyLearning)get(f.smart, "daily")).tentative.isEmpty());
        }
        f.waitMs(14000);
        assertEquals(1, ((DailyLearning)get(f.smart, "daily")).tentative.size());
        var samples = ((SmartEngine)get(f.smart, "engine")).samples;
        assertTrue(samples.isEmpty());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, ((DailyLearning)get(f.smart, "daily")).tentative.get(0).identity().origin());
    }
    @Test public void currentProtocolCandidateDoesNotCauseFirstRetapBlindRotation() throws Exception {
        long now = SystemClock.elapsedRealtime(); TapExplorer x = (TapExplorer)get(f.smart, "explorer");
        var frame = new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), now, 9);
        x.begin(now - 2000, A, frame, false); x.off(now - 1000); x.begin(now, A, frame, false);
        // Protection requires this contact's concrete protocol evidence, not an old/native AID hint.
        set(f.smart, "nativeSessionKey", "063:current");
        ((ReaderCandidates)get(f.smart, "readerCandidates")).replace(Map.of(A, 98), "063:current", 1, now, true);
        AtomicInteger submitted = new AtomicInteger();
        ActivationController controller = new ActivationController(f.context.getSharedPreferences("063_candidate", 0), f.wallet.gate,
            aid -> new ActivationController.Session() {
                public boolean activate() { submitted.incrementAndGet(); return true; }
                public Bundle verify() { return new Bundle(); }
                public void close() {}
            }, "test");
        set(f.wallet, "activationController", controller);
        invoke(f.smart, "forwardChoice", new Class<?>[]{Object.class}, (Object)null);
        ((ExecutorService)get(controller, "worker")).submit(() -> {}).get(5, TimeUnit.SECONDS); f.idle();
        assertEquals(0, submitted.get());
        f.waitMs(TapExplorer.RETRY_OBSERVE_MS); set(f.smart, "lastChoiceKey", "");
        invoke(f.smart, "forwardChoice", new Class<?>[]{Object.class}, (Object)null);
        ((ExecutorService)get(controller, "worker")).submit(() -> {}).get(5, TimeUnit.SECONDS); f.idle();
        assertEquals("Current protocol support still protects after the observation window", 0, submitted.get());
    }
    private void capturedVisit(int index, String aid, EvidenceIdentity.Origin origin) throws Exception {
        long now = SystemClock.elapsedRealtime();
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong();
        long serial = index + 1L;
        set(f.smart, "tapSerial", serial); set(f.smart, "handledTap", serial);
        set(f.smart, "explorerTap", serial); set(f.smart, "nativeSessionKey", "fixture-contact-" + index);
        set(f.smart, "tapStarted", now); set(f.smart, "tapEvidence", null); set(f.smart, "actual", aid);
        set(f.smart, "tapSelectedAid", aid); set(f.smart, "rfActive", true);
        ((RfSession)get(f.smart, "rfSession")).begin(now);
        var scene = new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), now, 9);
        set(f.smart, "tapFrame", scene); set(f.smart, "tapFrameAt", now);
        set(f.smart, "tapFeatureMeasurements", Map.of("w:site", "measured-visit-" + index));
        ((Set<String>)get(f.smart, "tapCandidates")).add(aid);
        VisitTracker visits = (VisitTracker)get(f.smart, "visits");
        visits.begin("fixture-contact-" + index, aid, scene, now, wall, false);
        visits.selected(aid, "fixture-selection-" + index, origin, now, wall);
        // This fixture represents a completed manual activation, not a request or a success result.
        if (origin == EvidenceIdentity.Origin.MANUAL) {
            set(f.smart, "manualAid", aid); set(f.smart, "manualAt", now);
            set(f.smart, "manualConfirmedAt", now); set(f.smart, "manualTap", serial);
        }
    }
    @Test public void independentlyDirectedVisitsLearnLowWeightGenericSequence() throws Exception {
        long wallBase = System.currentTimeMillis(), elapsedBase = SystemClock.elapsedRealtime();
        set(f.smart, "wallClock", (java.util.function.LongSupplier) () -> wallBase + SystemClock.elapsedRealtime() - elapsedBase);
        for (int i = 0; i < 4; i++) {
            String aid = i % 2 == 0 ? A : B;
            capturedVisit(i, aid, EvidenceIdentity.Origin.MANUAL);
            f.smart.swipe(aid); f.idle(); off(); f.waitMs(14000);
        }
        SmartEngine engine = (SmartEngine)get(f.smart, "engine");
        assertEquals(4, engine.samples.size()); assertEquals(3, engine.trips.size());
        assertTrue(engine.samples.stream().allMatch(s -> s.inferred() && s.directed()
            && s.identity().origin() == EvidenceIdentity.Origin.MANUAL));
        assertTrue(engine.trips.stream().allMatch(SmartEngine.Trip::inferred));
        assertEquals(0L, get(f.smart, "parsedSuccesses"));
    }
    @Test public void modelDirectedQuietVisitsDoNotTrainTheirOwnGenericSequence() throws Exception {
        for (int i = 0; i < 4; i++) {
            String aid = i % 2 == 0 ? A : B;
            capturedVisit(i, aid, EvidenceIdentity.Origin.MODEL);
            set(f.smart, "tapWasExplored", true); set(f.smart, "tapWasPredicted", true);
            f.smart.swipe(aid); f.idle(); off(); f.waitMs(14000);
        }
        SmartEngine engine = (SmartEngine)get(f.smart, "engine");
        assertTrue(engine.samples.isEmpty()); assertTrue(engine.trips.isEmpty());
        assertEquals(0L, get(f.smart, "parsedSuccesses"));
        assertTrue(f.smart.status().getString("learningTrace").contains("不增加训练置信度"));
    }
    @Test public void manualCorrectionRetractsSceneSpecificInferredRoutesToo() throws Exception {
        long now = SystemClock.elapsedRealtime(), wall = System.currentTimeMillis();
        var a = new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), now, 9);
        var b = new SmartEngine.Frame(Map.of("w:other", -50), Set.of(), now, 9);
        SmartEngine engine = (SmartEngine)get(f.smart, "engine");
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,A, a, wall, true, true, true); io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,A, b, wall, true, true, true);
        var target=engine.samples.get(0).identity();
        engine.transition(B, A, a, wall, 20000, true,
            EvidenceFixtures.source("source-site", a.signals(), EvidenceIdentity.Origin.PASSIVE), target);
        engine.transition(B, A, b, wall, 20000, true,
            EvidenceFixtures.source("source-other", b.signals(), EvidenceIdentity.Origin.PASSIVE), engine.samples.get(1).identity());
        set(f.smart,"lastUnknownAid",A);set(f.smart,"lastUnknownIdentity",target);set(f.smart,"lastUnknownFrame",a);
        f.smart.manualPending(B); f.idle();
        assertEquals("A request without card activation cannot retract history", 2, engine.samples.size());
        assertEquals(2, engine.trips.size());
        f.smart.activation(B, 0, "ENABLE_PAY");
        assertTrue(f.smart.controlActivated(B)); f.idle();
        assertEquals(1, engine.samples.size()); assertEquals(1, engine.trips.size());
        assertTrue(engine.trips.get(0).signals().containsKey("w:other"));
    }
    @Test public void oldProtocolProfilesAreDiscardedAndNewIndependentVisitsCanLearn() throws Exception {
        byte[] packet = maturePacket(1000);
        var events = NativeLx.parse(packet.length, packet).events();
        f.profiles().add(new ReaderProfileMatcher.Profile(A, events, false));
        f.profiles().add(new ReaderProfileMatcher.Profile(A, events, false));
        invoke(f.reader, "save", new Class<?>[]{}); f.profiles().clear(); invoke(f.reader, "load", new Class<?>[]{});
        assertTrue(f.profiles().isEmpty());
        nativeUse(1000); assertEquals("", get(f.reader, "predictedAid")); nativeOff(); f.waitMs(13000);
        assertEquals(1, f.profiles().size());
        nativeUse(80000); nativeOff(); f.waitMs(13000);
        assertEquals(2, f.profiles().size()); assertEquals(2, f.profiles().stream().filter(ReaderProfileMatcher.Profile::settled).count());
        f.reader.nativeField(true, SystemClock.elapsedRealtime()); f.idle(); f.vendor(maturePacket(150000));
        assertEquals(A, get(f.reader, "predictedAid"));
    }
}
