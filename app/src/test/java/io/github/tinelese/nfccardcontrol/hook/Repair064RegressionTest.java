package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import android.content.Context;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Repair064RegressionTest {
    private final Review060RegressionTest f = new Review060RegressionTest();
    private ActivationController control;
    private final AtomicInteger activations = new AtomicInteger();
    public static class Charging { public static int a() { return 0; } }
    public static class Notice {
        static int calls;
        public static void e(Context context, SimpleSwipeFlowTest.Card card, Object result) { calls++; assertNull(result); }
    }
    @Before public void setup() throws Exception {
        f.setup();
        control = new ActivationController(f.context.getSharedPreferences("064_regression", 0), f.wallet.gate, aid -> new ActivationController.Session() {
            public boolean activate() { activations.incrementAndGet(); return true; }
            public Bundle verify() { return new Bundle(); }
            public void close() {}
        }, "test");
        set(f.wallet, "activationController", control);
        long now = SystemClock.elapsedRealtime();
        TapExplorer x = (TapExplorer)get(f.smart, "explorer");
        SmartEngine.Frame frame = (SmartEngine.Frame)get(f.smart, "frame");
        x.begin(now - 3000, A, frame, false); x.off(now - 1000); x.begin(now, A, frame, false);
        Notice.calls = 0;
        ClassLoader parent = (ClassLoader)get(f.smart, "loader");
        set(f.smart.notices, "loader", new ClassLoader(parent) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch(name) {
                    case "f5.m" -> Review060RegressionTest.SimpleMode.class;
                    case "com.miui.tsmclient.util.n" -> Charging.class;
                    case "com.miui.tsmclient.util.l3" -> Notice.class;
                    case "com.miui.tsmclient.entity.CardInfo" -> SimpleSwipeFlowTest.Card.class;
                    case "com.miui.tsmclient.hcievent.HciEventInfo" -> Object.class;
                    default -> super.loadClass(name);
                };
            }
        });
    }
    @After public void cleanup() { f.cleanup(); }
    private void choose() throws Exception {
        Method m = SmartCoordinator.class.getDeclaredMethod("forwardChoice", Object.class); m.setAccessible(true); m.invoke(f.smart, new Object[]{null});
        ((ExecutorService)get(control, "worker")).submit(() -> {}).get(5, TimeUnit.SECONDS); f.idle();
    }
    private void trackRetapSource() throws Exception {
        assertTrue(((TapExplorer)get(f.smart, "explorer")).retrying());
        long now = SystemClock.elapsedRealtime();
        ((VisitTracker)get(f.smart, "visits")).begin("064:retap", A, (SmartEngine.Frame)get(f.smart, "frame"),
            now, ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong(), false);
    }
    private void assertExecutedRetapIsNotIndependentLabel() throws Exception {
        assertEquals("SERVICE_ACCEPTED", control.snapshot().getBundle("last").getString("stage"));
        assertTrue((Boolean)get(f.smart, "tapWasPredicted"));
        assertTrue("A physical retry execution keeps its retry provenance regardless of the proposal source",
            (Boolean)get(f.smart, "tapWasExplored"));
        VisitTracker tracker = (VisitTracker)get(f.smart, "visits");
        assertEquals(B, tracker.snapshot().selectedAid());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, tracker.origin());
        // Even a subsequent observation with complete identity cannot turn the
        // automatic retry into an independent target or calibration label.
        EvidenceIdentity source = tracker.identity("064:source-contract-measurement", null);
        assertFalse(source.contactId().isEmpty()); assertTrue(source.hasIndependentIdentity());
        assertFalse(source.supportsMatureSupport()); assertFalse(source.supportsCalibrationLabel());
        assertFalse(source.hasExplicitTarget()); assertEquals(0L, get(f.smart, "parsedSuccesses"));
    }
    @Test public void emptyCandidateMustNotUndoCurrentProtocolProtectionInsideSamePhysicalContact() throws Exception {
        VisitTracker tracker = (VisitTracker)get(f.smart, "visits");
        tracker.selected(A, "064:existing-model", EvidenceIdentity.Origin.MODEL,
            SystemClock.elapsedRealtime(), ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong());
        VisitTracker.State sourceBefore = tracker.snapshot();
        set(f.smart, "nativeSessionKey", "064:current");
        Bundle current = f.event("CANDIDATE", A); current.putString("session", "064:current");
        current.putLong("revision", 1); current.putLong("readerLearningGeneration", 0);
        Bundle matches = new Bundle(); matches.putInt(A, 98); current.putBundle("matches", matches);
        current.putBoolean("evidenceReady", true);
        f.smart.nativeEvent(current); f.idle();
        choose(); assertEquals(0, activations.get());
        f.waitMs(10);
        Bundle empty = f.event("CANDIDATE", ""); empty.putString("session", "064:current");
        empty.putLong("revision", 2); empty.putLong("readerLearningGeneration", 0);
        f.smart.nativeEvent(empty); f.idle();
        assertEquals("", ((ReaderCandidates)get(f.smart, "readerCandidates")).choose(Set.of(A, B), SystemClock.elapsedRealtime()));
        f.waitMs(TapExplorer.RETRY_OBSERVE_MS); set(f.smart, "lastChoiceKey", ""); choose();
        assertEquals("The contact's protocol protection must survive empty candidate callbacks", 0, activations.get());
        assertEquals("Holding the current card must not rewrite its existing execution source", sourceBefore, tracker.snapshot());
        assertFalse((Boolean)get(f.smart, "tapWasExplored"));
        assertTrue(control.snapshot().getParcelableArrayList("history").isEmpty());
        assertTrue(((SmartEngine)get(f.smart, "engine")).samples.isEmpty());
    }
    @Test public void protocolProposalExecutedDuringRetapKeepsExplorationWithoutIndependentTraining() throws Exception {
        trackRetapSource();
        ((ReaderCandidates)get(f.smart, "readerCandidates")).offer(Map.of(B, 95), false, SystemClock.elapsedRealtime());
        choose(); assertEquals(1, activations.get());
        assertExecutedRetapIsNotIndependentLabel();
        assertTrue("An executed protocol proposal alone must not create a training sample",
            ((SmartEngine)get(f.smart, "engine")).samples.isEmpty());
    }
    @Test public void actualHciIngressSchedulesNotificationWithoutGeneratingSuccessOrActivation() throws Exception {
        f.smart.nativeEvent(f.event("HCI", A)); f.idle(); f.waitMs(800);
        assertEquals(f.smart.notices.status().getString("islandState"), 1, Notice.calls); assertEquals(0, activations.get());
        assertEquals(0L, get(f.smart, "parsedSuccesses"));
        assertEquals(1L, f.smart.status().getLong("islandFallback"));
        assertTrue(((SmartEngine)get(f.smart, "engine")).samples.isEmpty());
    }
    @Test public void wirelessProposalExecutedDuringRetapKeepsExplorationWithoutReinforcingItsHistory() throws Exception {
        trackRetapSource();
        SmartEngine engine=(SmartEngine)get(f.smart,"engine");
        SmartEngine.Frame current=(SmartEngine.Frame)get(f.smart,"frame");
        Map<String,Integer> radios=SceneFingerprint.radios(current.signals());assertFalse(radios.isEmpty());
        long now=SystemClock.elapsedRealtime(),wall=((java.util.function.LongSupplier)get(f.smart,"wallClock")).getAsLong();
        for(int visit=0;visit<2;visit++) {
            long age=20000-visit*10000L;String measurement="wireless-seed-scan:"+visit;
            Map<String,String> measured=new HashMap<>();radios.keySet().forEach(key->measured.put(key,measurement));
            engine.learn(B,new SmartEngine.Frame(radios,Set.of(),now-age,current.hour()),wall-age,false,false,true,
                new EvidenceIdentity("wireless-seed-contact:"+visit,"wireless-seed-visit:"+visit,measurement,"",
                    EvidenceIdentity.Origin.NATIVE_RESULT,measured));
        }
        // Exercise current-card revision validation with a real learned decision, not an injected stale result.
        Method evaluate=SmartCoordinator.class.getDeclaredMethod("evaluate",boolean.class);evaluate.setAccessible(true);evaluate.invoke(f.smart,false);
        SmartEngine.Decision learned=(SmartEngine.Decision)get(f.smart,"decision");
        assertEquals(B,learned.aid());assertTrue(learned.change());assertEquals(SmartEngine.Readiness.SCENE,learned.readiness());
        List<SmartEngine.Sample> independentBefore = List.copyOf(engine.samples);
        assertEquals(2, independentBefore.size()); assertTrue(independentBefore.stream().allMatch(MemoryPolicy::established));
        choose(); assertEquals(1, activations.get());
        assertExecutedRetapIsNotIndependentLabel();
        assertEquals(learned.reason(), control.snapshot().getBundle("last").getString("decisionSource"));
        assertEquals("Executing the wireless proposal must preserve the original independent samples without reinforcing them",
            independentBefore, engine.samples);
    }
    @Test public void currentProtocolProtectionDoesNotCarryIntoTheNextPhysicalContact() throws Exception {
        TapExplorer x = (TapExplorer)get(f.smart, "explorer");
        assertTrue(x.protectCurrent(SystemClock.elapsedRealtime(), A, A, true));
        x.off(SystemClock.elapsedRealtime()); f.waitMs(500);
        x.begin(SystemClock.elapsedRealtime(), A, (SmartEngine.Frame)get(f.smart, "frame"), false);
        assertFalse("Historical support is not a concrete request in the new contact", x.protectCurrent(SystemClock.elapsedRealtime(), A, A, false));
        f.waitMs(TapExplorer.RETRY_OBSERVE_MS);
        assertEquals(B, x.next(SystemClock.elapsedRealtime(), A, List.of(A,B), (SmartEngine.Frame)get(f.smart, "frame"), false, false));
    }
}
