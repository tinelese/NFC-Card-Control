package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class TrialAliasArchiveTest {
    private static final long WALL = 2_000_000_000_000L, AT = 400_000L;
    private static final Map<String,Integer> SIGNALS = Map.of("w:site", -45, "b:old-one", -50, "b:old-two", -55);
    private static final Map<String,String> ALIASES = Map.of("b:old-one", "b:stable-one", "b:old-two", "b:stable-two");
    private record Fixture(ObservationLedger ledger, SmartEngine engine, ObservationLedger.Visit original) {
        SmartEngine.Sample sample() { return engine.samples.get(0); }
        void remap() { engine.remapSignals(ALIASES); ledger.remapSignals(ALIASES); }
    }
    private static Fixture fixture(long age) {
        return fixture(SIGNALS, age, false);
    }
    private static Fixture fixture(Map<String,Integer> signals, long age, boolean sharedMeasurement) {
        var identity = EvidenceFixtures.source("original", signals, EvidenceIdentity.Origin.ASSOCIATION);
        if (sharedMeasurement) {
            Map<String,String> ids = new HashMap<>(); signals.keySet().forEach(key -> ids.put(key, "shared-acquisition"));
            identity = identity.withMeasurements(ids);
        }
        Map<String,Long> clocks = new HashMap<>();
        if (age >= 0) signals.keySet().forEach(key -> clocks.put(key, AT - age));
        var captured = new SmartEngine.Frame(signals, Set.of(), AT, 10, clocks);
        var sample = new SmartEngine.Sample("A", signals, 10, WALL, true, false, false, identity);
        var ledger = new ObservationLedger();
        ledger.record("event", "A", captured, WALL, false, false, identity);
        ledger.captureSamples(List.of(sample));
        var engine = new SmartEngine(s -> TrialHistoryProjection.positive(s, ledger.visits));
        engine.samples.add(sample);
        return new Fixture(ledger, engine, ledger.visits.get(0));
    }
    private static SmartEngine.Sample project(Fixture f) { return TrialHistoryProjection.positive(f.sample(), f.ledger().visits); }
    private static SmartEngine.Frame current(Fixture f) {
        Map<String,Long> clocks = new HashMap<>(); f.sample().signals().keySet().forEach(key -> clocks.put(key, AT + 1000));
        return new SmartEngine.Frame(f.sample().signals(), Set.of(), AT + 1000, 10, clocks);
    }
    @Test public void archivedAliasKeepsTheOriginalFreshTrialUsable() {
        var f = fixture(20); f.remap();
        assertEquals(f.sample(), project(f));
        assertEquals(f.original().frame(), f.ledger().visits.get(0).frame());
        assertEquals(f.original().identity(), f.ledger().visits.get(0).identity());
        assertEquals(f.original().rawDetails(), f.ledger().visits.get(0).rawDetails());
    }
    @Test public void realDecisionCanRecallRenamedTrialWithoutInventingAnotherVisit() {
        var f = fixture(20); f.remap();
        var current = current(f);
        var result = f.engine().decide(List.of(new SmartEngine.Card("A", "A", true, ""), new SmartEngine.Card("B", "B", true, "")),
            current, "B", "", 0, Map.of(), WALL + 1000, AT + 1000);
        assertEquals(SmartEngine.Readiness.TRIAL, result.readiness()); assertEquals("A", result.aid()); assertTrue(result.change());
        assertEquals(1, f.engine().samples.size()); assertEquals(1, f.ledger().visits.size());
    }
    @Test public void renamedTrialStillWorksAfterPersistenceRoundTrip() throws Exception {
        var f = fixture(20); f.remap();
        var data = new LearningPersistence.Data(f.engine().samples, List.of(), List.of(), f.ledger().visits, 0, 1);
        var decoded = LearningPersistence.readDetailed(LearningPersistence.write(data));
        assertEquals(0, decoded.rejectedRows()); assertEquals(data, decoded.data());
        assertEquals(f.sample(), TrialHistoryProjection.positive(decoded.data().samples().get(0), decoded.data().visits()));
    }
    @Test public void staleOriginalClockCannotBeRenewedByAnAlias() {
        var f = fixture(10_001); f.remap(); assertNull(project(f));
    }
    @Test public void unknownOriginalClockCannotBeReplacedByTheArchiveTime() {
        var f = fixture(-1); f.remap(); assertNull(project(f));
    }
    @Test public void aliasWithoutAnArchivedRemappingProofIsRejected() {
        var f = fixture(20); f.engine().remapSignals(ALIASES); assertNull(project(f));
    }
    @Test public void sameMeasurementAndLevelOnTwoOriginalDevicesIsAmbiguous() {
        var f = fixture(Map.of("b:old-one", -50, "b:old-two", -50), 20, true);
        f.remap(); assertNull(project(f));
    }
    @Test public void changedLevelCannotBorrowAnOriginalAcquisitionClock() {
        var f = fixture(20); f.remap(); var s = f.sample();
        var changed = new SmartEngine.Sample(s.aid(), Map.of("b:stable-one", -51, "b:stable-two", -55), s.hour(),
            s.time(), s.inferred(), s.directed(), s.settled(), s.identity());
        assertNull(TrialHistoryProjection.positive(changed, f.ledger().visits));
    }
    @Test public void changedMeasurementCannotBorrowAnOriginalAcquisitionClock() {
        var f = fixture(20); f.remap(); var s = f.sample(); var ids = new HashMap<>(s.identity().featureMeasurements());
        ids.put("b:stable-one", "unrelated");
        var changed = new SmartEngine.Sample(s.aid(), s.signals(), s.hour(), s.time(), s.inferred(), s.directed(),
            s.settled(), s.identity().withMeasurements(ids));
        assertNull(TrialHistoryProjection.positive(changed, f.ledger().visits));
    }
    @Test public void revokedArchiveDoesNotGrantAliasSupport() {
        var f = fixture(20); f.remap(); var visit = f.ledger().visits.get(0);
        f.ledger().revoke(visit.recordId(), visit.revision(), "withdrawn", WALL + 1); assertNull(project(f));
    }
    @Test public void unknownRivalRemainsAHardNegativeAfterAliasRecovery() {
        var f = fixture(20); f.remap(); var s = f.sample();
        var rival = new SmartEngine.Sample("B", s.signals(), 10, WALL, true, false, false,
            EvidenceFixtures.source("rival", s.signals(), EvidenceIdentity.Origin.ASSOCIATION));
        f.engine().samples.add(rival);
        var current = current(f);
        var result = f.engine().decide(List.of(new SmartEngine.Card("A", "A", true, ""), new SmartEngine.Card("B", "B", true, "")),
            current, "B", "", 0, Map.of(), WALL + 1000, AT + 1000);
        assertFalse(result.change());
    }
    @Test public void unchangedOriginalNeedsNoAliasProof() {
        var f = fixture(20); assertEquals(f.sample(), project(f));
    }
    @Test public void renamedPresenceRefreshKeepsTheOriginalSampleClock() {
        var f = fixture(20); f.remap(); var original = f.sample();
        var receipt = EvidenceFixtures.source("later", original.signals(), EvidenceIdentity.Origin.ASSOCIATION);
        var cards = List.of(new SmartEngine.Card("A", "A", true, ""), new SmartEngine.Card("B", "B", true, ""));
        assertEquals(1, f.engine().observeAssociations("A", current(f), receipt, cards, WALL + 1000));
        assertEquals(WALL + 1000, f.sample().lastSeen()); assertEquals(WALL, f.sample().time());
        assertEquals(f.sample(), project(f)); assertEquals(original.identity(), f.sample().identity());
    }
    @Test public void renamedSubsetCanOnlyUseItsOwnOriginalClock() {
        var f = fixture(20); var visit = f.ledger().visits.get(0);
        var clocks = new HashMap<>(visit.frame().observed()); clocks.put("b:old-one", AT - 10001);
        f.ledger().visits.clear();
        f.ledger().record("event", "A", new SmartEngine.Frame(SIGNALS, Set.of(), AT, 10, clocks), WALL, false, false, visit.identity());
        f.ledger().captureSamples(List.of(f.sample())); f.remap();
        var projected = project(f); assertNotNull(projected);
        assertEquals(Map.of("w:site", -45, "b:stable-two", -55), projected.signals());
        assertEquals(3, f.sample().signals().size()); assertEquals(clocks, f.ledger().visits.get(0).frame().observed());
    }
    @Test public void duplicateArchiveOwnerCannotAuthorizeARename() {
        var f = fixture(20); f.remap(); f.ledger().visits.add(f.ledger().visits.get(0)); assertNull(project(f));
    }
    @Test public void aWifiRenameCannotBorrowTheBluetoothAliasPath() {
        var f = fixture(20); var alias = Map.of("w:site", "w:another-site");
        f.engine().remapSignals(alias); f.ledger().remapSignals(alias); assertNull(project(f));
    }
}
