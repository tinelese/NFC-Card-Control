package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class Repair063Test {
    private static final List<String> AIDS = List.of("A", "B");
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "公司", true, "shared"), new SmartEngine.Card("B", "小区", true, "shared"));
    private SmartEngine.Frame scene(long at) { return new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), at, 9); }
    private SmartEngine.Decision decide(SmartEngine e, SmartEngine.Frame f, long at) {
        return e.decide(CARDS, f, "A", "", 0, Map.of(), at, at);
    }
    @Test public void eightFurtherUnknownContactsHaveBoundedRecoveryWithoutSuccessOrTimers() {
        TapExplorer x = new TapExplorer(); String current = "A"; int choices = 0;
        for (int i = 0; i < 10; i++) {
            long now = 1000 + i * 3000;
            x.begin(now, current, scene(now), false);
            String next = x.next(now + 350, current, AIDS, scene(now), false, false);
            if (!next.isEmpty()) { current = next; choices++; x.attempted(next); }
            assertEquals("No cycling inside the contact", "", x.next(now + 360, current, AIDS, scene(now), false, false));
            x.transaction(); x.off(now + 1000);
        }
        assertEquals(9, choices); assertTrue(x.recoveryRounds() > 0);
        assertFalse(x.continuityReason().contains("成功"));
    }
    @Test public void currentCardSupportProtectsOnlyTheContactWithFreshConcreteEvidence() {
        TapExplorer x = new TapExplorer(); x.begin(1000, "A", scene(1000), false);
        assertFalse(x.protectCurrent(1100, "A", "A", true)); x.off(2000);
        x.begin(3000, "A", scene(3000), false);
        assertFalse("Prior support cannot qualify the new contact", x.protectCurrent(3000, "A", "", false));
        assertTrue(x.protectCurrent(3001, "A", "A", true));
        for (int i = 0; i < 20; i++) assertTrue(x.protectCurrent(3010 + i, "A", "A", true));
        x.off(4000); x.begin(5000, "A", scene(5000), false);
        assertFalse(x.protectCurrent(5000, "A", "A", false));
        assertEquals("B", x.next(5350, "A", AIDS, scene(5000), false, false));
    }
    @Test public void sameCellAtNormalDbmAndWifiRoamingKeepRetryContinuity() {
        TapExplorer x = new TapExplorer();
        var a = new SmartEngine.Frame(Map.of("t:region", -94, "w:old", -60), Set.of(), 1000, 9);
        var b = new SmartEngine.Frame(Map.of("t:region", -97, "w:new", -60), Set.of(), 3000, 9);
        x.begin(1000, "A", a, false); x.off(2000); x.begin(3000, "A", b, false);
        assertEquals("B", x.next(3350, "A", AIDS, b, false, false));
    }
    @Test public void freshConcreteCandidateCanProtectEachIndependentContact() {
        TapExplorer x = new TapExplorer(); x.begin(1000, "A", scene(1000), false); x.off(2000);
        x.begin(3000, "A", scene(3000), false); assertTrue(x.protectCurrent(3000, "A", "A", true)); x.off(4000);
        x.begin(5000, "A", scene(5000), false);
        // The old one-grace-contact limit is replaced by qualification from each new contact.
        assertFalse(x.protectCurrent(5000, "A", "A", false));
        assertTrue(x.protectCurrent(5001, "A", "A", true));
        assertEquals("", x.next(5350, "A", AIDS, scene(5000), false, false));
    }
    @Test public void explicitFailureReleasesProtectionButEmptyCandidateAndRssiNoiseDoNot() {
        TapExplorer x = new TapExplorer(); x.begin(1000, "A", scene(1000), false); x.off(2000);
        x.begin(3000, "A", scene(3000), false); assertTrue(x.protectCurrent(3000, "A", "A", true));
        assertTrue(x.protectCurrent(3010, "A", "", false));
        assertEquals("", x.next(3350, "A", AIDS, scene(3350), false, false));
        x.failure(); assertFalse(x.protectCurrent(3360, "A", "", false));
        assertEquals("B", x.next(3370, "A", AIDS, scene(3370), false, false));
    }
    @Test public void homeCorrectCardSupportThenUnresolvedAttemptsCanRecoverAfterWifiChanges() {
        TapExplorer x = new TapExplorer(); x.begin(1000, "B", scene(1000), false);
        x.protectCurrent(1100, "B", "B", true); x.transaction(); x.off(2000);
        x.begin(3000, "B", scene(3000), false); assertTrue(x.protectCurrent(3000, "B", "B", true));
        x.transaction(); x.off(4000); x.begin(5000, "B", scene(5000), false);
        // The later contact has historical B support but no new concrete request.
        assertFalse(x.protectCurrent(5000, "B", "B", false));
        assertEquals("A", x.next(5350, "B", AIDS, scene(5000), false, false)); x.attempted("A");
        x.transaction(); x.off(6000);
        var changed = new SmartEngine.Frame(Map.of("w:roaming", -60), Set.of(), 7000, 9);
        x.begin(7000, "A", changed, false);
        assertEquals("B", x.next(7350, "A", AIDS, changed, false, false));
    }
    @Test public void scanMissingnessAloneDoesNotDeclareMovement() {
        TapExplorer x = new TapExplorer(); x.begin(1000, "A", scene(1000), false); x.off(2000);
        var changed = new SmartEngine.Frame(Map.of("w:new", -50), Set.of(), 3000, 9);
        x.begin(3000, "A", changed, false);
        assertEquals("B", x.next(3350, "A", AIDS, changed, false, false));
    }
    @Test public void fiftySettledDailyObservationsCanChooseButRemainInferences() {
        DailyLearning d = new DailyLearning(); SmartEngine e = new SmartEngine(); long at = 0;
        for (int i = 0; i < 50; i++) {
            at = 1000000L + i * 20000;
            var learned = EvidenceFixtures.accept(d,"B", scene(at), DailyLearning.Evidence.REPORTED, at, at, "visit" + i);
            assertFalse(learned.trusted());
            for (var s : learned.samples()) e.learn(s.aid(), s.frame(), s.wall(), true, learned.directed(), s.settled(),s.identity());
        }
        assertTrue(decide(e, scene(at), at).change()); assertTrue(e.samples.stream().allMatch(SmartEngine.Sample::inferred));
        assertEquals(24, e.samples.size()); assertEquals(0, d.tentative.size());
    }
    @Test public void ordinaryTwoSettledVisitsHaveAUsablePathWithoutFiftyRepetitions() {
        DailyLearning d = new DailyLearning(); SmartEngine e = new SmartEngine();
        for (long at : new long[]{1000, 21000}) {
            var learned = EvidenceFixtures.accept(d,"B", scene(at), DailyLearning.Evidence.REPORTED, at, at);
            for (var s : learned.samples()) e.learn(s.aid(), s.frame(), s.wall(), true, false, s.settled(),s.identity());
        }
        assertTrue(decide(e, scene(21000), 21000).change());
    }
    @Test public void otherSiteDirectedEvidenceDoesNotAuthorizeCurrentWeakScene() {
        SmartEngine e = new SmartEngine(); long at = 1000000;
        for (int i = 0; i < 4; i++) io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B", scene(at), at, true, false);
        var other = new SmartEngine.Frame(Map.of("w:elsewhere", -50), Set.of(), at, 9);
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B", other, at, true, true, true); io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B", other, at, true, true, true);
        assertFalse(decide(e, scene(at), at).change());
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B", scene(at), at, true, true, true);
        assertFalse("One local settled observation is still one", decide(e, scene(at), at).change());
    }
    @Test public void missingReaderModalityDoesNotDiscardMatchingWirelessVisit() {
        DailyLearning d = new DailyLearning();
        var protocol = new SmartEngine.Frame(Map.of("r:scene", -40, "w:site", -50), Set.of(), 1000, 9);
        EvidenceFixtures.accept(d,"B", protocol, DailyLearning.Evidence.REPORTED, 1000, 1000);
        var result = EvidenceFixtures.accept(d,"B", scene(21000), DailyLearning.Evidence.REPORTED, 21000, 21000);
        assertEquals(2, result.samples().size());
        assertEquals(0, SmartEngine.similarity(Map.of("r:one", -40), Map.of("r:two", -40)), .001);
    }
    @Test public void legacyPendingDoesNotConfirmOrPermanentlyConflictWithNewVisits() {
        DailyLearning d = new DailyLearning();
        d.tentative.add(new DailyLearning.Observation("A", scene(1000), 1000));
        d.tentative.add(new DailyLearning.Observation("B", scene(1000), 1000));
        var first = EvidenceFixtures.accept(d,"B", new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), 21000, 9, Map.of("w:site", 21000L)), DailyLearning.Evidence.REPORTED, 21000, 21000);
        assertEquals(1, first.samples().size()); assertFalse(first.samples().get(0).settled());
        assertEquals(2, EvidenceFixtures.accept(d,"B", scene(41000), DailyLearning.Evidence.REPORTED, 41000, 41000).samples().size());
        assertEquals("Legacy rows retained for inspection", 2, d.tentative.size());
    }
    @Test public void distinctReaderWithinTenSecondsIsNotAnAidWideDuplicate() {
        DailyLearning d = new DailyLearning();
        var one = new SmartEngine.Frame(Map.of("r:one", -40), Set.of(), 1000, 9);
        var two = new SmartEngine.Frame(Map.of("r:two", -40), Set.of(), 6000, 9);
        EvidenceFixtures.accept(d,"A", one, DailyLearning.Evidence.REPORTED, 1000, 1000, "one");
        assertEquals(1, EvidenceFixtures.accept(d,"A", two, DailyLearning.Evidence.DIRECTED_OBSERVATION, 6000, 6000, "two").samples().size());
        assertTrue(EvidenceFixtures.accept(d,"A", two, DailyLearning.Evidence.DIRECTED_OBSERVATION, 26000, 26000, "two").samples().isEmpty());
    }
    @Test public void inferredSequenceIsAuxiliaryAndCannotChooseWithoutSceneEvidence() {
        SmartEngine e = new SmartEngine(); long at = 100000;
        for (int i = 0; i < 4; i++) EvidenceFixtures.transition(e,"A", "B", scene(at), at, 20000, true);
        assertFalse(e.decide(CARDS, scene(at), "A", "A", 20000, Map.of(), at, at).change());
        for (String aid : AIDS) for (int i = 0; i < 2; i++) io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,aid, scene(at), at - 20000 + i * 10000, true, false, true);
        assertTrue(e.decide(CARDS, scene(at), "A", "A", 20000, Map.of(), at, at).change());
        assertEquals("Inferred routes cannot start speculative scans", 0, e.nextObservationDelay("A", at));
    }
}
