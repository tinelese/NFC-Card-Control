package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Protocol authority gates derived labels without clearing independent radio evidence. */
public class ReferenceAuthority0917Test {
    private static final long WALL = 2_000_000_000_000L, NOW = WALL+100_000, ELAPSED = 10_000;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A","one",true,""),new SmartEngine.Card("B","two",true,""),
        new SmartEngine.Card("C","current",true,""));

    private static SmartEngine.Frame frame(Map<String,Integer> values) {
        Map<String,Long> clocks = new HashMap<>(); values.keySet().forEach(key -> clocks.put(key,ELAPSED));
        return new SmartEngine.Frame(values,Set.of(),ELAPSED,9,clocks);
    }
    private static EvidenceIdentity add(SmartEngine engine,String aid,Map<String,Integer> values,String contact,String reference,int serial) {
        EvidenceIdentity identity = EvidenceFixtures.source(contact,values,EvidenceIdentity.Origin.PASSIVE);
        if (!reference.isEmpty()) identity = identity.withReaderReference(reference);
        engine.learn(aid,frame(values),WALL+serial*1000L,!reference.isEmpty(),false,true,identity);
        return identity;
    }
    private static SmartEngine.Evaluation evaluate(SmartEngine engine,Map<String,Integer> values) {
        return engine.evaluate(CARDS,frame(values),"C","",0,Map.of(),NOW,ELAPSED);
    }

    @Test public void restoredReferencesRequireExactAidAndReferenceAuthority() {
        var here = Map.of("w:site",-45); SmartEngine engine = new SmartEngine();
        add(engine,"A",here,"first","teacher",0); add(engine,"A",here,"second","teacher",1);
        var raw = List.copyOf(engine.samples); var saved = engine.sceneMemory.snapshot();
        assertFalse(evaluate(engine,here).decision().change());
        engine.setReaderReferenceAuthority(Map.of("B",Set.of("teacher")));
        assertFalse(evaluate(engine,here).decision().change());
        engine.setReaderReferenceAuthority(Map.of("A",Set.of("other-teacher")));
        assertFalse(evaluate(engine,here).decision().change());
        Set<String> ids = new HashSet<>(Set.of("teacher")); Map<String,Set<String>> authority = new HashMap<>(); authority.put("A",ids);
        engine.setReaderReferenceAuthority(authority); ids.clear(); authority.clear();
        var authorized = evaluate(engine,here);
        assertEquals("A",authorized.decision().aid()); assertEquals(SmartEngine.Readiness.SCENE,authorized.decision().readiness());
        engine.clearReaderReferenceAuthority();
        assertFalse("warm scene cache cannot outlive authority",evaluate(engine,here).decision().change());
        assertEquals(raw,engine.samples); assertEquals(saved,engine.sceneMemory.snapshot());
        engine.setReaderReferenceAuthority(Map.of("A",Set.of("teacher")));
        assertEquals(authorized.decision(),evaluate(engine,here).decision());
    }

    @Test public void capsuleProjectionKeepsIndependentWitnessesWithoutCountingUnauthorisedOnes() {
        var here = Map.of("w:site",-45); SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) add(engine,"A",here,"independent:"+i,"",i);
        for (int i=2;i<4;i++) add(engine,"A",here,"derived:"+i,"teacher",i);
        var memory = engine.sceneMemory.snapshot(); engine.samples.clear();
        var before = evaluate(engine,here);
        assertEquals("A",before.decision().aid());
        assertTrue(before.decision().reason().contains("独立到访 2，测量 2"));
        engine.setReaderReferenceAuthority(Map.of("A",Set.of("teacher")));
        assertTrue(evaluate(engine,here).decision().reason().contains("独立到访 4，测量 4"));
        engine.clearReaderReferenceAuthority();
        assertEquals(before.decision(),evaluate(engine,here).decision()); assertEquals(memory,engine.sceneMemory.snapshot());
    }

    @Test public void oneIndependentWitnessCannotBorrowMaturityFromUnverifiedCapsuleReferences() {
        var here = Map.of("w:site",-45); SmartEngine engine = new SmartEngine();
        add(engine,"A",here,"independent","",0); add(engine,"A",here,"derived","teacher",1);
        var memory = engine.sceneMemory.snapshot(); engine.samples.clear();
        assertFalse(evaluate(engine,here).decision().change());
        engine.setReaderReferenceAuthority(Map.of("A",Set.of("teacher")));
        assertEquals("A",evaluate(engine,here).decision().aid());
        assertEquals(memory,engine.sceneMemory.snapshot());
    }

    @Test public void authoritativeCapsuleRivalBlocksContinuationOnlyWhileThatDependencyIsCurrent() {
        var here = Map.of("w:shared",-50); SmartEngine engine = new SmartEngine();
        var trial = EvidenceFixtures.source("trial",here,EvidenceIdentity.Origin.ASSOCIATION);
        engine.learn("A",frame(here),WALL,true,false,false,trial);
        var rival = Map.of("w:shared",-50,"w:rival-1",-50,"w:rival-2",-50);
        add(engine,"B",rival,"rival-first","teacher",1); add(engine,"B",rival,"rival-second","teacher",2);
        engine.samples.removeIf(sample -> sample.aid().equals("B"));
        assertEquals(SmartEngine.Readiness.TRIAL,evaluate(engine,here).decision().readiness());
        engine.setReaderReferenceAuthority(Map.of("B",Set.of("teacher")));
        assertFalse(evaluate(engine,here).decision().change());
        engine.clearReaderReferenceAuthority();
        assertEquals(SmartEngine.Readiness.TRIAL,evaluate(engine,here).decision().readiness());
        assertFalse(MemoryPolicy.established(engine.samples.get(0)));
    }

    @Test public void capsuleOnlyExplicitTargetRemainsUsableWhenItsBorrowedWitnessIsWithheld() {
        var here = Map.of("w:site",-45); SmartEngine engine = new SmartEngine();
        var manual = EvidenceFixtures.source("explicit",here,EvidenceIdentity.Origin.MANUAL);
        engine.learn("A",frame(here),WALL,false,true,true,manual);
        add(engine,"A",here,"derived","teacher",1); engine.samples.clear();
        assertEquals(SmartEngine.Readiness.LABELLED,evaluate(engine,here).decision().readiness());
        engine.setReaderReferenceAuthority(Map.of("A",Set.of("teacher")));
        assertEquals(SmartEngine.Readiness.SCENE,evaluate(engine,here).decision().readiness());
        engine.clearReaderReferenceAuthority();
        assertEquals(SmartEngine.Readiness.LABELLED,evaluate(engine,here).decision().readiness());
        assertEquals(1,engine.sceneMemory.snapshot().entries().size());
    }

    @Test public void clearingAuthorityInvalidatesAnIssuedRadioProofBeforeItCanExecute() {
        var here = Map.of("w:site",-45); SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) {
            add(engine,"A",here,"target:"+i,"teacher",i);
            add(engine,"B",Map.of("w:site",-85),"rival:"+i,"",i+2);
        }
        engine.setReaderReferenceAuthority(Map.of("A",Set.of("teacher")));
        var evaluated = evaluate(engine,here); assertEquals("A",evaluated.decision().aid());
        var proof = engine.disambiguateRadio(CARDS,frame(here),evaluated,evaluated.decision(),Set.of("A","B"),NOW,ELAPSED);
        assertNotNull(proof); assertTrue(engine.validDisambiguation(proof,CARDS,frame(here),NOW,ELAPSED));
        engine.clearReaderReferenceAuthority();
        assertFalse(engine.validDisambiguation(proof,CARDS,frame(here),NOW,ELAPSED));
        assertFalse(evaluate(engine,here).decision().change());
    }

    @Test public void independentExplicitUpgradeStopsDependingOnTheOldTeacher() {
        var here = Map.of("w:site",-45); SmartEngine engine = new SmartEngine();
        var original = add(engine,"A",here,"first","teacher",0);
        assertFalse(evaluate(engine,here).decision().change());
        engine.learn("A",frame(here),WALL+5000,false,true,true,original.withOrigin(EvidenceIdentity.Origin.MANUAL));
        assertEquals("A",evaluate(engine,here).decision().aid());
        assertEquals(SmartEngine.Readiness.LABELLED,evaluate(engine,here).decision().readiness());
        assertEquals(WALL,engine.samples.get(0).time());
        assertEquals(original.featureMeasurements(),engine.samples.get(0).identity().featureMeasurements());
        assertTrue(engine.samples.get(0).identity().referenceId().isEmpty());
        engine.revokeReference("A","teacher");
        assertEquals(1,engine.samples.size()); assertEquals("A",evaluate(engine,here).decision().aid());
    }

    @Test public void referencePressureCannotReclaimIndependentVisitsOrTheirOnlySecondAcquisition() {
        var here = Map.of("w:site",-45);
        for (boolean initialCachedVisit : List.of(false,true)) {
            SmartEngine engine = new SmartEngine();
            for (int i=0;i<(initialCachedVisit ? 3 : 2);i++) {
                var identity = EvidenceFixtures.source("independent:"+i,here,EvidenceIdentity.Origin.PASSIVE)
                    .withMeasurements(Map.of("w:site",initialCachedVisit && i<2 ? "cached-acquisition" : "actual:"+i));
                engine.learn("A",frame(here),WALL+i*1000L,false,false,true,identity);
            }
            assertEquals(SmartEngine.Readiness.SCENE,evaluate(engine,here).decision().readiness());
            for (int i=3;i<40;i++) add(engine,"A",here,"derived:"+i,"unverified-teacher",i);
            assertEquals(24,engine.samples.size());
            assertTrue(engine.samples.stream().allMatch(s -> s.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE));
            assertEquals("independent maturity must survive in original capsule witnesses",SmartEngine.Readiness.SCENE,
                evaluate(engine,here).decision().readiness());
            SmartEngine restored = new SmartEngine(); assertTrue(restored.sceneMemory.restore(engine.sceneMemory.snapshot()));
            assertEquals(SmartEngine.Readiness.SCENE,evaluate(restored,here).decision().readiness());
        }
    }

    @Test public void unavailableAuthorityPausesPendingPromotionWithoutDeletingOriginalRows() {
        var here = Map.of("w:site",-45); DailyLearning daily = new DailyLearning();
        List<DailyLearning.Observation> pending = new ArrayList<>();
        for (int i=0;i<2;i++) pending.add(new DailyLearning.Observation("A",frame(here),WALL+i*1000L,true,
            EvidenceFixtures.source("pending:"+i,here,EvidenceIdentity.Origin.PASSIVE).withReaderReference("teacher")));
        daily.tentative.addAll(pending); daily.suspendReferencePermissions();
        assertTrue(daily.reconcile(NOW).isEmpty()); assertEquals(pending,daily.tentative);
        daily.clearReferencePermissions(); daily.allowReference("A","teacher");
        assertEquals(pending,daily.reconcile(NOW));
        daily.tentative.addAll(pending); daily.revokeReference("A","teacher");
        daily.suspendReferencePermissions(); daily.allowReference("A","teacher");
        assertTrue(daily.tentative.isEmpty()); assertTrue(daily.reconcile(NOW).isEmpty());
        assertTrue(daily.accept("A",frame(here),DailyLearning.Evidence.PROTOCOL_REFERENCE,NOW,ELAPSED,
            pending.get(0).identity().contactId(),pending.get(0).identity()).samples().isEmpty());
    }

    @Test public void unavailableAuthorityKeepsLedgerStateButBlocksNewReferenceUse() {
        var here = Map.of("w:site",-45); ObservationLedger ledger = new ObservationLedger();
        var identity = EvidenceFixtures.source("observed",here,EvidenceIdentity.Origin.PASSIVE).withReaderReference("teacher");
        assertTrue(ledger.referenceBlocked("A",identity));
        ledger.clearReferencePermissions(); ledger.allowReference("A","teacher");
        var saved = ledger.record("observed","A",frame(here),WALL,true,false,identity);
        assertNotNull(saved); ledger.suspendReferencePermissions();
        assertFalse(ledger.allows("A",identity)); assertEquals(saved,ledger.find(saved.recordId()));
        assertTrue(saved.isActive());
        assertNull(ledger.record("observed","A",frame(here),WALL+1000,true,false,identity));
        ledger.clearReferencePermissions(); ledger.allowReference("A","teacher");
        assertTrue(ledger.allows("A",identity)); assertEquals(saved,ledger.find(saved.recordId()));
        ledger.revokeReference("A","teacher",NOW); ledger.suspendReferencePermissions();
        ledger.allowReference("A","teacher");
        assertFalse("authorizing the parent cannot revive a withdrawn child",ledger.allows("A",identity));
        assertFalse(ledger.find(saved.recordId()).isActive());
    }
}
