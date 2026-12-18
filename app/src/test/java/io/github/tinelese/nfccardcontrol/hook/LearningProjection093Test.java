package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;

/** Ordinary coordinator learning and actual current-format reload, including capacity turnover. Cloud only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningProjection093Test {
    private static final Map<String,Integer> X = Map.of("w:rare-place", -50), Y = Map.of("w:frequent-place", -55);
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A", "A", true, ""),
        new SmartEngine.Card("B", "B", true, ""), new SmartEngine.Card("C", "C", true, ""));
    private Context context;
    private SharedPreferences prefs;
    private SmartCoordinator smart;
    private SmartEngine engine;
    private DailyLearning daily;
    private ObservationLedger ledger;
    private LongSupplier wallClock;
    private int sequence;

    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context = RuntimeEnvironment.getApplication(); prefs = context.getSharedPreferences("projection-093", 0);
        assertTrue(prefs.edit().clear().putString("salt", android.util.Base64.encodeToString(new byte[32], 2)).commit());
        long start = SystemClock.elapsedRealtime(); wallClock = () -> 2_000_000_000_000L + SystemClock.elapsedRealtime() - start;
        open(false);
    }
    private void open(boolean load) throws Exception {
        smart = new WalletRuntime(getClass().getClassLoader()).smart;
        set(smart, "context", context); set(smart, "prefs", prefs); set(smart, "salt", new byte[32]);
        set(smart, "worker", new Handler(Looper.getMainLooper())); set(smart, "enabled", true);
        set(smart, "cards", CARDS); set(smart, "wallClock", wallClock); set(smart, "visits", new VisitTracker("projection-boot"));
        // These scenarios compare three ordinary automatic cards. Card metadata alone
        // does not place a target in the coordinator's current automatic-card scope.
        set(smart, "accessAids", Set.of("A", "B", "C"));
        engine = (SmartEngine)get(smart, "engine"); daily = (DailyLearning)get(smart, "daily");
        ledger = (ObservationLedger)get(smart, "observations");
        if (load) call(smart, "load", new Class<?>[0]);
    }
    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
    private static Object call(Object target, String name, Class<?>[] types, Object... values) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(target, values);
    }
    private static SmartEngine.Frame frame(Map<String,Integer> signals, long now) {
        Map<String,Long> observed = new HashMap<>(); signals.keySet().forEach(key -> observed.put(key, now));
        return new SmartEngine.Frame(signals, Set.of(), now, 9, observed);
    }
    @SuppressWarnings("unchecked")
    private SmartEngine.Sample observe(String aid, Map<String,Integer> signals) throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30));
        long now = SystemClock.elapsedRealtime(), wall = wallClock.getAsLong(); int serial = ++sequence;
        String contact = "actual-contact-" + serial, measurement = "actual-measurement-" + serial;
        SmartEngine.Frame frozen = frame(signals, now);
        Map<String,String> measurements = new HashMap<>(); signals.keySet().forEach(key -> measurements.put(key, measurement + key));
        set(smart, "tapSerial", (long)serial); set(smart, "handledTap", (long)serial); set(smart, "tapStarted", now);
        set(smart, "tapEvidence", null); set(smart, "frame", frozen); set(smart, "tapFrame", frozen); set(smart, "tapFrameAt", now);
        set(smart, "tapMeasurement", measurement); set(smart, "tapFeatureMeasurements", measurements);
        Set<String> candidates = (Set<String>)get(smart, "tapCandidates"); candidates.clear(); candidates.add(aid);
        VisitTracker tracker = (VisitTracker)get(smart, "visits");
        tracker.off(now - 15000, now, wall);
        tracker.begin(contact, aid, frozen, measurements, now, now, wall, false);
        call(smart, "evidence", new Class<?>[]{String.class, DailyLearning.Evidence.class}, aid, DailyLearning.Evidence.PARSED_SUCCESS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        var result = engine.samples.stream().filter(sample -> sample.identity().contactId().equals(contact)).findFirst().orElseThrow();
        assertTrue(MemoryPolicy.established(result)); assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, result.identity().origin());
        return result;
    }
    private SmartEngine.Sample rareThenFrequent() throws Exception {
        SmartEngine.Sample rare = observe("A", X);
        for (int i = 0; i < 120; i++) observe("B", Y);
        assertTrue(engine.samples.contains(rare)); assertEquals(25, engine.samples.size());
        return rare;
    }
    private DailyLearning.Result report(DailyLearning target, String aid, String contact, Map<String,Integer> signals, long now, long wall) {
        Map<String,String> measurements = new HashMap<>(); signals.keySet().forEach(key -> measurements.put(key, contact + ":" + key));
        var identity = new EvidenceIdentity(contact, "visit-" + contact, "measurement-" + contact, "",
            EvidenceIdentity.Origin.PASSIVE, measurements);
        return target.accept(aid, frame(signals, now), DailyLearning.Evidence.REPORTED, wall, now, contact, identity);
    }
    private LearningBrowserModel.State state() { return new LearningBrowserModel.State(ledger, engine, daily, CARDS, wallClock.getAsLong()); }
    private static void weakConflict(DailyLearning.Result result) {
        assertEquals(1, result.samples().size()); assertFalse(result.samples().get(0).settled());
        assertTrue(result.reason(), result.reason().contains("冲突"));
    }

    @Test public void ordinaryOneAThen120BRetainsCrossCardConflictBeforeAndAfterCurrentFormatReload() throws Exception {
        SmartEngine.Sample rare = rareThenFrequent(); DailyLearning live = daily;
        String encoded = prefs.getString("model", ""); var saved = LearningPersistence.readDetailed(encoded);
        assertEquals(0, saved.rejectedRows()); assertEquals(0, saved.overflowRows()); assertTrue(saved.data().samples().contains(rare));
        open(true); assertTrue(engine.samples.contains(rare));
        for (int i = 1; i <= 2; i++) {
            long now = SystemClock.elapsedRealtime() + i * 30000L, wall = wallClock.getAsLong() + i * 30000L;
            var before = report(live, "C", "rival-" + i, X, now, wall);
            var after = report(daily, "C", "rival-" + i, X, now, wall);
            weakConflict(before); assertEquals(before, after);
        }
        assertEquals(encoded, prefs.getString("model", ""));
    }
    @Test public void ordinaryOneAThen120BRetainsSameCardSupportAndOriginalFactsAcrossReload() throws Exception {
        SmartEngine.Sample rare = rareThenFrequent(); DailyLearning live = daily; open(true);
        long now = SystemClock.elapsedRealtime() + 30000, wall = wallClock.getAsLong() + 30000;
        var before = report(live, "A", "next-independent", X, now, wall);
        var after = report(daily, "A", "next-independent", X, now, wall);
        assertEquals(2, before.samples().size()); assertTrue(before.samples().stream().allMatch(DailyLearning.Observation::settled));
        assertEquals(before, after);
        var original = before.samples().stream().filter(row -> row.identity().sameMeasurement(rare.identity())).findFirst().orElseThrow();
        assertEquals(rare.identity(), original.identity()); assertEquals(rare.time(), original.wall()); assertEquals(rare.signals(), original.frame().signals());
    }
    @Test public void capacityEvictionFromRawAndCapsulesRemovesOldConflictWithoutRestart() throws Exception {
        observe("A", X); observe("A", X);
        for (int scene = 0; scene < SceneMemory.PER_CARD; scene++) {
            var signals = Map.of("w:other-place-" + scene, -50); observe("A", signals); observe("A", signals);
        }
        assertTrue(LearningBrowserModel.allSamples(state()).stream().noneMatch(sample -> sample.signals().equals(X)));
        long now = SystemClock.elapsedRealtime(), wall = wallClock.getAsLong();
        assertFalse(report(daily, "B", "new-first", X, now + 30000, wall + 30000).samples().get(0).settled());
        var second = report(daily, "B", "new-second", X, now + 60000, wall + 60000);
        assertEquals(2, second.samples().size()); assertTrue(second.samples().stream().allMatch(DailyLearning.Observation::settled));
    }
    @Test public void capsuleOnlyEvidenceStillPreventsConflictingPromotion() throws Exception {
        observe("A", X); observe("A", X);
        for (int scene = 0; scene < 12; scene++) {
            var signals = Map.of("w:other-place-" + scene, -50); observe("A", signals); observe("A", signals);
        }
        assertTrue(engine.samples.stream().noneMatch(sample -> sample.signals().equals(X)));
        assertTrue(engine.sceneMemory.snapshot().entries().stream().anyMatch(entry -> entry.witnesses().get(0).signals().equals(X)));
        weakConflict(report(daily, "B", "capsule-rival", X, SystemClock.elapsedRealtime() + 30000, wallClock.getAsLong() + 30000));
    }
    @Test public void rawAndCapsuleCopiesAndRepeatedDeliveryDoNotAddIndependentVotes() throws Exception {
        SmartEngine.Sample first = observe("A", X); observe("A", X);
        assertEquals(4, LearningBrowserModel.allSamples(state()).size());
        assertTrue(daily.describe("A", frame(X, SystemClock.elapsedRealtime()), wallClock.getAsLong()).contains("待确认 2/2"));
        for (int i = 1; i <= 3; i++) {
            long now = SystemClock.elapsedRealtime() + i * 30000L, wall = wallClock.getAsLong() + i * 30000L;
            daily.accept("A", frame(X, now), DailyLearning.Evidence.REPORTED, wall, now,
                first.identity().contactId(), first.identity());
            assertTrue(daily.describe("A", frame(X, now), wall).contains("待确认 2/2"));
        }
    }
    @Test public void revokedObservationCannotReturnThroughNextProjection() throws Exception {
        SmartEngine.Sample original = observe("A", X);
        var visit = ledger.visits.stream().filter(row -> row.identity().sameContact(original.identity())).findFirst().orElseThrow();
        assertEquals("OK", LearningBrowserModel.action(state(), LearningBrowserModel.observationId(visit), "revoke", visit.revision()).getString("code"));
        observe("B", Y);
        long now = SystemClock.elapsedRealtime(), wall = wallClock.getAsLong();
        report(daily, "C", "after-revoke-one", X, now + 30000, wall + 30000);
        var second = report(daily, "C", "after-revoke-two", X, now + 60000, wall + 60000);
        assertEquals(2, second.samples().size()); assertTrue(second.samples().stream().allMatch(DailyLearning.Observation::settled));
        assertTrue(engine.samples.stream().noneMatch(sample -> sample.identity().sameContact(original.identity())));
    }
    @Test public void browsingDoesNotReprojectAnchorsOrWritePreferences() throws Exception {
        observe("A", X); String stored = prefs.getString("model", ""); long writes = (long)get(smart, "modelWrites");
        @SuppressWarnings("unchecked") var anchors = (List<DailyLearning.Observation>)get(daily, "anchors");
        DailyLearning.Observation original = anchors.get(0);
        for (int i = 0; i < 10; i++) {
            LearningBrowserModel.historyRows(state()); LearningBrowserModel.groupRows(state(), "radio");
        }
        assertSame(original, anchors.get(0)); assertEquals(stored, prefs.getString("model", "")); assertEquals(writes, get(smart, "modelWrites"));
    }
    @SuppressWarnings("unchecked")
    @Test public void explicitFeedbackWithoutFreshSceneProjectsEarlierFrozenObservationBeforeReturning() throws Exception {
        long collectedElapsed = SystemClock.elapsedRealtime(), collectedWall = wallClock.getAsLong();
        String contact = "quiet-old-contact"; SmartEngine.Frame frozen = frame(X, collectedElapsed);
        Map<String,String> measurements = Map.of("w:rare-place", "old-radio-acquisition");
        set(smart, "tapSerial", 1L); set(smart, "handledTap", 1L); set(smart, "tapStarted", collectedElapsed);
        set(smart, "frame", frozen); set(smart, "tapFrame", frozen); set(smart, "tapFrameAt", collectedElapsed);
        set(smart, "tapFeatureMeasurements", measurements); set(smart, "tapMeasurement", "old-frame");
        Set<String> candidates = (Set<String>)get(smart, "tapCandidates"); candidates.add("A");
        VisitTracker tracker = (VisitTracker)get(smart, "visits");
        tracker.begin(contact, "A", frozen, measurements, collectedElapsed, collectedElapsed, collectedWall, false);
        tracker.selected("A", "exploration-choice", EvidenceIdentity.Origin.EXPLORATION, collectedElapsed, collectedWall);
        call(smart, "evidence", new Class<?>[]{String.class, DailyLearning.Evidence.class}, "A", DailyLearning.Evidence.REPORTED);
        Shadows.shadowOf(Looper.getMainLooper()).idle(); assertNotNull(get(smart, "pendingLearning"));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 1));
        assertEquals(1, daily.tentative.size()); assertTrue(engine.samples.isEmpty());
        var original = ledger.visits.get(0);
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, original.evidenceIdentity().origin());
        assertEquals(collectedWall, original.wall()); assertEquals(frozen, original.frame());

        // The target feedback is current, but no radio scene accompanies this delivery.
        set(smart, "tapFrame", null); set(smart, "frame", frame(Map.of(), SystemClock.elapsedRealtime()));
        set(smart, "tapFeatureMeasurements", Map.of()); set(smart, "tapMeasurement", "");
        call(smart, "evidence", new Class<?>[]{String.class, DailyLearning.Evidence.class}, "A", DailyLearning.Evidence.PARSED_SUCCESS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(((String)get(smart, "dailyMessage")).contains("缺少新鲜现场"));
        assertEquals(1, engine.samples.size()); SmartEngine.Sample upgraded = engine.samples.get(0);
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, upgraded.identity().origin());
        assertEquals(original.evidenceIdentity().withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT), upgraded.identity());
        assertEquals(collectedWall, upgraded.time()); assertEquals(collectedWall, upgraded.lastSeen());
        assertEquals(frozen.signals(), upgraded.signals()); assertEquals(frozen.hour(), upgraded.hour());
        assertTrue(daily.tentative.isEmpty()); assertTrue(MemoryPolicy.established(upgraded));
        var retained = ledger.find(original.recordId());
        assertEquals(original.identity(), retained.identity()); assertEquals(original.frame(), retained.frame());
        assertEquals(original.wall(), retained.wall());
        weakConflict(report(daily, "B", "later-rival", X, SystemClock.elapsedRealtime() + 1000, wallClock.getAsLong() + 1000));
        var saved = LearningPersistence.readDetailed(prefs.getString("model", ""));
        assertEquals(0, saved.rejectedRows()); assertTrue(saved.data().pending().isEmpty()); assertEquals(List.of(upgraded), saved.data().samples());
    }
}
