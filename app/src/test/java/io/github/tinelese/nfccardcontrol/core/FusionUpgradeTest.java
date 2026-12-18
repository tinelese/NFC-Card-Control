package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class FusionUpgradeTest {
    private static SmartEngine.Decision decision(String aid, SmartEngine.Readiness readiness) {
        return new SmartEngine.Decision(aid, true, "decision wording",
            List.of(new SmartEngine.Rank(aid, 72, "independently rendered rank")), readiness);
    }
    private static SmartEngine.Decision none(String current) {
        return new SmartEngine.Decision(current, false, "waiting", List.of(), SmartEngine.Readiness.NONE);
    }

    @Test public void readinessIsExplicitAndIndependentOfDisplayText() {
        assertTrue(SelectionFusion.confident(decision("B", SmartEngine.Readiness.SCENE)));
        for (SmartEngine.Readiness readiness : List.of(SmartEngine.Readiness.NONE, SmartEngine.Readiness.WEAK)) {
            var weak = new SmartEngine.Decision("B", true, "same",
                List.of(new SmartEngine.Rank("B", 100, "same")), readiness);
            assertFalse(SelectionFusion.confident(weak));
            var selected = SelectionFusion.choose("A", "", Map.of(), false, weak, weak);
            assertFalse(selected.decision().change());
            assertEquals(SmartEngine.Readiness.NONE, selected.decision().readiness());
        }
    }

    @Test public void protocolScoreOneHundredDoesNotReplaceReadiness() {
        var radio = decision("A", SmartEngine.Readiness.SCENE);
        var waiting = SelectionFusion.choose("A", "B", Map.of("B", 100), false, radio, radio);
        assertTrue(waiting.conflict());
        assertEquals("A", waiting.decision().aid());
        assertEquals(SmartEngine.Readiness.NONE, waiting.decision().readiness());
        for (int strength : List.of(98, 100)) {
            var ready = SelectionFusion.choose("A", "B", Map.of("B", strength), true, radio, radio);
            assertFalse(ready.conflict());
            assertEquals("B", ready.decision().aid());
            assertEquals(SmartEngine.Readiness.PROTOCOL, ready.decision().readiness());
            assertEquals("B", ready.readerAid());
        }
    }

    @Test public void productionCompatibilityOverloadDoesNotInferReadinessFromScore() {
        var radio = decision("A", SmartEngine.Readiness.SCENE);
        assertTrue(SelectionFusion.choose("A", "B", Map.of("B", 100), radio, radio).conflict());
    }

    @Test public void contradictoryProtocolSourcesCannotBeCalledIndependentRadio() {
        for (SmartEngine.Readiness readiness : List.of(SmartEngine.Readiness.PROTOCOL, SmartEngine.Readiness.FUSED)) {
            var derived = decision("A", readiness);
            assertTrue(SelectionFusion.choose("A", "B", Map.of("B", 100), true, derived, derived).conflict());
            var partial = SelectionFusion.choose("B", "", Map.of("A", 80, "B", 80), false, derived, derived);
            assertFalse(partial.decision().change());
            assertFalse(partial.fused());
        }
    }

    @Test public void partialPrefixDoesNotVetoAQualifiedIndependentScene() {
        var radio = decision("B", SmartEngine.Readiness.SCENE);
        var choice = SelectionFusion.choose("A", "", Map.of("A", 80), false, radio, radio);
        assertEquals("B", choice.decision().aid());
        assertEquals(SmartEngine.Readiness.SCENE, choice.decision().readiness());
        assertFalse(choice.conflict());
        assertEquals("", choice.readerAid());
    }

    @Test public void fusedChoicePreservesCandidateRanksAndTypedSource() {
        var ranks = List.of(new SmartEngine.Rank("B", 75, "scene"), new SmartEngine.Rank("A", 20, "other"));
        var radio = new SmartEngine.Decision("B", true, "qualified scene", ranks, SmartEngine.Readiness.SCENE);
        var first = new LinkedHashMap<String,Integer>(); first.put("A", 80); first.put("B", 80);
        var second = new LinkedHashMap<String,Integer>(); second.put("B", 80); second.put("A", 80); second.put("C", 80);
        for (var candidates : List.of(first, second)) {
            var choice = SelectionFusion.choose("A", "", candidates, false, radio, radio);
            assertEquals("B", choice.decision().aid());
            assertTrue(choice.fused());
            assertEquals(SmartEngine.Readiness.FUSED, choice.decision().readiness());
            assertEquals(ranks, choice.decision().ranks());
        }
    }

    @Test public void withdrawnOrAmbiguousUniqueCandidateCannotExecute() {
        var oldChoice = decision("B", SmartEngine.Readiness.PROTOCOL);
        for (Map<String,Integer> snapshot : List.of(Map.<String,Integer>of(), Map.of("B", 80), Map.of("A", 100, "B", 100))) {
            var choice = SelectionFusion.choose("A", "B", snapshot, true, none("A"), oldChoice);
            assertTrue(choice.conflict());
            assertFalse(choice.decision().change());
            assertEquals("A", choice.decision().aid());
        }
    }

    @Test public void conflictingStrongCandidateDoesNotBecomePartialOutsideEvidence() {
        var radio = decision("B", SmartEngine.Readiness.SCENE);
        var choice = SelectionFusion.choose("A", "", Map.of("A", 98), false, radio, radio);
        assertTrue(choice.conflict());
        assertFalse(choice.decision().change());
    }

    @Test public void rankOrderAndDuplicateRanksCannotCreateMissingQualification() {
        var winner = new SmartEngine.Rank("B", 80, "B");
        var far = new SmartEngine.Rank("A", 10, "A");
        for (List<SmartEngine.Rank> ranks : List.of(List.of(winner, far), List.of(far, winner), List.of(far, winner, winner))) {
            assertFalse(SelectionFusion.confident(new SmartEngine.Decision("B", true, "different", ranks)));
            assertTrue(SelectionFusion.confident(new SmartEngine.Decision("B",true,"qualified",ranks,SmartEngine.Readiness.SCENE)));
        }
        var hiddenRunner = List.of(winner, far, new SmartEngine.Rank("C", 70, "C"));
        assertFalse(SelectionFusion.confident(new SmartEngine.Decision("B", true, "B", hiddenRunner)));
    }

    @Test public void untypedRadioIsNotAnIndependentSceneThatCanVetoProtocol() {
        var legacy = new SmartEngine.Decision("A", false, "legacy", List.of(new SmartEngine.Rank("A", 72, "legacy")));
        var choice = SelectionFusion.choose("A", "B", Map.of("B", 100), legacy, legacy);
        assertEquals("B", choice.decision().aid());
        assertFalse(choice.conflict());
    }

    @Test public void sourceChangeRevalidatesButWordingChangeDoesNot() {
        var first = decision("B", SmartEngine.Readiness.SCENE);
        var reworded = new SmartEngine.Decision("B", true, "updated wording",
            List.of(new SmartEngine.Rank("B", 73, "unrelated display text")), SmartEngine.Readiness.SCENE);
        assertTrue(SelectionFusion.sameAction(first, reworded));
        assertFalse(SelectionFusion.sameAction(first, decision("B", SmartEngine.Readiness.PROTOCOL)));
        assertFalse(SelectionFusion.sameAction(first, decision("B", SmartEngine.Readiness.WEAK)));
    }

    @Test public void malformedRanksDoNotCarryTypedReadiness() {
        for (double score : List.of(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            var invalid = new SmartEngine.Decision("B", true, "ready",
                List.of(new SmartEngine.Rank("B", score, "ready")), SmartEngine.Readiness.SCENE);
            assertFalse(SelectionFusion.confident(invalid));
        }
        var missing = new SmartEngine.Decision("B", true, "ready",
            List.of(new SmartEngine.Rank("A", 90, "other")), SmartEngine.Readiness.SCENE);
        assertFalse(SelectionFusion.confident(missing));
    }
}
