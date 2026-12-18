package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Complete current requests can resolve coarse place conflicts without manufacturing maturity. */
public class FusionRequest0913Test {
    private static final Set<String> CARDS = Set.of("A", "B");
    private static SmartEngine.Decision radio(SmartEngine.Readiness readiness) {
        return new SmartEngine.Decision("A", false, "shared company/parking environment",
            List.of(new SmartEngine.Rank("A", 99, "established place")), readiness);
    }
    private static ReaderCandidates candidates(int score, boolean complete) {
        ReaderCandidates result = new ReaderCandidates();
        assertTrue(result.replace(Map.of("B", score), "current:contact", 7, 1000, false, complete,
            complete ? 1000 : -1, complete ? 1000 : -1, complete ? 3 : -1, complete ? CARDS : Set.of(), Set.of(), -1));
        return result;
    }
    @Test public void completeWeakRequestOutranksEachCoarsePlaceSourceWithoutPromotingReadiness() {
        for (var readiness : List.of(SmartEngine.Readiness.SCENE, SmartEngine.Readiness.LABELLED, SmartEngine.Readiness.GEO)) {
            ReaderCandidates candidates = candidates(95, true);
            var lease = candidates.completeRequestLease("B", "current:contact", CARDS, 1000);
            assertNotNull(lease); assertFalse(candidates.ready("B", CARDS, 1000));
            var choice = SelectionFusion.choose("A", "B", candidates.snapshot(CARDS, 1000), false, lease,
                radio(readiness), radio(readiness));
            assertEquals("B", choice.decision().aid()); assertTrue(choice.decision().change());
            assertEquals(95, choice.decision().ranks().get(0).score(), 0);
            assertEquals(SmartEngine.Readiness.PROTOCOL, choice.decision().readiness());
            assertSame(lease, choice.completeRequest()); assertFalse(choice.fused()); assertFalse(choice.conflict());
            assertFalse(candidates.ready("B", CARDS, 1000));
        }
    }
    @Test public void numbersAloneAndOldOverloadCannotBypassTheConflict() {
        for (int strength : List.of(95, 98, 100)) {
            var candidates = candidates(strength, false);
            assertNull(candidates.completeRequestLease("B", "current:contact", CARDS, 1000));
            var choice = SelectionFusion.choose("A", "B", Map.of("B", strength), false,
                radio(SmartEngine.Readiness.SCENE), radio(SmartEngine.Readiness.SCENE));
            assertFalse(choice.decision().change()); assertTrue(choice.conflict()); assertNull(choice.completeRequest());
        }
    }
    @Test public void completeRequestDoesNotDefeatCompetingProtocolOrFusedAuthority() {
        var candidates = candidates(95, true);
        var lease = candidates.completeRequestLease("B", "current:contact", CARDS, 1000);
        for (var readiness : List.of(SmartEngine.Readiness.PROTOCOL, SmartEngine.Readiness.FUSED)) {
            var choice = SelectionFusion.choose("A", "B", Map.of("B", 95), false, lease,
                radio(readiness), radio(readiness));
            assertFalse(choice.decision().change()); assertTrue(choice.conflict()); assertNull(choice.completeRequest());
        }
    }
    @Test public void capabilityMustBelongToTheExactSingleCandidate() {
        var candidates = candidates(95, true);
        var lease = candidates.completeRequestLease("B", "current:contact", CARDS, 1000);
        var choice = SelectionFusion.choose("A", "B", Map.of("A", 80, "B", 95), false, lease,
            radio(SmartEngine.Readiness.SCENE), radio(SmartEngine.Readiness.SCENE));
        assertFalse(choice.decision().change()); assertTrue(choice.conflict()); assertNull(choice.completeRequest());
        var wrong = SelectionFusion.choose("B", "A", Map.of("A", 95), false, lease,
            new SmartEngine.Decision("B", false, "place", List.of(new SmartEngine.Rank("B", 99, "place")), SmartEngine.Readiness.SCENE),
            radio(SmartEngine.Readiness.SCENE));
        assertFalse(wrong.decision().change()); assertNull(wrong.completeRequest());
    }
    @Test public void withdrawalNewContactExpiryAndEligibleChangePreventCapabilityIssuance() {
        var candidates = candidates(95, true);
        assertNull(candidates.completeRequestLease("B", "other:contact", CARDS, 1000));
        assertNull(candidates.completeRequestLease("B", "current:contact", CARDS, 2501));
        var lease = candidates.completeRequestLease("B", "current:contact", CARDS, 1000);
        assertFalse(candidates.validCompleteRequest(lease, Set.of("B"), 1000));
        candidates.replace(Map.of(), "current:contact", 8, 1001, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertFalse(candidates.validCompleteRequest(lease, CARDS, 1001));
        assertNull(candidates.completeRequestLease("B", "current:contact", CARDS, 1001));
    }
    @Test public void aKnownConflictCannotFallBackToMatureRadioOrAnOldUniqueScore() {
        var selected = radio(SmartEngine.Readiness.SCENE);
        var conflict = SelectionFusion.choose("B", "A", Map.of("A", 98), true, null,
            CARDS, 1000, null, 1000, selected, selected);
        assertEquals("B", conflict.decision().aid()); assertFalse(conflict.decision().change());
        assertTrue(conflict.conflict()); assertFalse(conflict.fused());
    }
    @Test public void expiredConflictScoresRemainAConstraintEvenWhenTheSnapshotIsEmpty() {
        var selected = radio(SmartEngine.Readiness.SCENE);
        var conflict = SelectionFusion.choose("B", "", Map.of(), false, null,
            CARDS, 1000, null, 2501, selected, selected);
        assertEquals("B", conflict.decision().aid()); assertFalse(conflict.decision().change()); assertTrue(conflict.conflict());
    }
    private record RadioFixture(SmartEngine.Decision radio, SmartEngine.RadioDisambiguation proof) {}
    private static RadioFixture independentlySeparatedRadio() {
        SmartEngine engine = new SmartEngine(); long wall = 1_800_000_000_000L, now = 50000;
        Map<String,Integer> here = Map.of("w:site", -50, "b:beacon", -61);
        for (String aid : CARDS) for (int visit = 0; visit < 2; visit++) {
            Map<String,Integer> signals = aid.equals("A") ? here : Map.of("w:site", -50, "b:beacon", -88);
            String id = aid + ":visit:" + visit; Map<String,String> measurements = new HashMap<>();
            signals.keySet().forEach(key -> measurements.put(key, id + ":" + key));
            engine.learn(aid, new SmartEngine.Frame(signals, Set.of(), now - 20000 + visit * 10000L, 9),
                wall - 20000 + visit * 10000L, false, false, true,
                new EvidenceIdentity(id, id, id, "", EvidenceIdentity.Origin.NATIVE_RESULT, measurements));
        }
        var cards = List.of(new SmartEngine.Card("A", "A", true, "same"), new SmartEngine.Card("B", "B", true, "same"));
        // This proof requires the current acquisition time of each radio feature.
        // The aggregate frame clock alone only supports ordinary scene scoring.
        Map<String,Long> observed = new HashMap<>(); here.keySet().forEach(key -> observed.put(key, now));
        var frame = new SmartEngine.Frame(here, Set.of(), now, 9, observed);
        var evaluation = engine.evaluate(cards, frame, "B", "", 0, Map.of(), wall, now);
        assertEquals("A", evaluation.decision().aid());
        var proof = engine.disambiguateRadio(cards, frame, evaluation, evaluation.decision(), CARDS, wall, now);
        assertNotNull("Both known scenes must have an actually measured stable BLE distinction", proof);
        return new RadioFixture(evaluation.decision(), proof);
    }
    @Test public void aRealRadioProofNeedsActualCurrentProtocolSupportAndOriginalConflictFreshness() {
        var fixture = independentlySeparatedRadio();
        var fused = SelectionFusion.choose("B", "", Map.of("A", 98), false, null,
            CARDS, 50000, fixture.proof(), 50000, fixture.radio(), fixture.radio());
        assertEquals("A", fused.decision().aid()); assertTrue(fused.fused()); assertFalse(fused.conflict());
        assertEquals(SmartEngine.Readiness.FUSED, fused.decision().readiness());
        for (Map<String,Integer> unsupported : List.of(Map.<String,Integer>of(), Map.of("B", 80))) {
            var hold = SelectionFusion.choose("B", "", unsupported, false, null,
                CARDS, 50000, fixture.proof(), 50000, fixture.radio(), fixture.radio());
            assertFalse(hold.decision().change()); assertTrue(hold.conflict());
        }
        var expired = SelectionFusion.choose("B", "", Map.of("A", 98), false, null,
            CARDS, 48499, fixture.proof(), 50000, fixture.radio(), fixture.radio());
        assertFalse(expired.decision().change()); assertTrue(expired.conflict());
    }
}
