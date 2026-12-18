package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual radio exclusion and model mutation leases; kept separate from the old-source overlay. */
public class RadioDisambiguation0913Test {
    private static final long WALL = 2_000_000_000_000L, ELAPSED = 1_000_000L;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "company", true, "shared"),
        new SmartEngine.Card("B", "parking", true, "shared"),
        new SmartEngine.Card("C", "current", true, ""));

    private static Map<String,Integer> floor(String beacon) {
        return Map.of("w:shared", -50, "b:" + beacon, -45);
    }
    private static SmartEngine.Frame frame(Map<String,Integer> values,long at) {
        Map<String,Long> times = new HashMap<>(); values.keySet().forEach(key -> times.put(key,at));
        return new SmartEngine.Frame(values,Set.of(),at,9,times,Map.of());
    }
    private static SmartEngine.Sample row(String aid,Map<String,Integer> values,int n) {
        return new SmartEngine.Sample(aid,values,9,WALL+n*1000L,false,false,true,
            EvidenceFixtures.source(aid+":"+n,values,EvidenceIdentity.Origin.PASSIVE));
    }
    private static void add(SmartEngine engine,String aid,Map<String,Integer> values,int n) {
        SmartEngine.Sample sample = row(aid,values,n);
        engine.learn(aid,frame(values,ELAPSED+n*100L),sample.time(),false,false,true,sample.identity());
    }

    private static SmartEngine.Decision sceneSelection(SmartEngine.Evaluation evaluated,String aid) {
        var candidate = evaluated.candidates().stream().filter(c -> c.aid().equals(aid)).findFirst().orElseThrow();
        return new SmartEngine.Decision(aid,true,"candidate for exclusion check",evaluated.decision().ranks(),candidate.readiness());
    }
    private static SmartEngine.RadioDisambiguation proof(SmartEngine engine,SmartEngine.Frame frame,Set<String> rivals) {
        var evaluated = engine.evaluate(CARDS,frame,"C","",0,Map.of(),WALL+100000,ELAPSED);
        return engine.disambiguateRadio(CARDS,frame,evaluated,sceneSelection(evaluated,"A"),rivals,WALL+100000,ELAPSED);
    }
    private static SmartEngine contrasted() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) {
            add(engine,"A",Map.of("w:shared",-45),i);
            add(engine,"B",Map.of("w:shared",-75),i+2);
        }
        return engine;
    }

    @Test public void actualWifiAndBleContrastCanProveEveryKnownProtocolRival() {
        SmartEngine engine = contrasted(); var query = frame(Map.of("w:shared",-45),ELAPSED);
        var proof = proof(engine,query,Set.of("A","B")); assertNotNull(proof);
        assertEquals("A",proof.winner()); assertEquals(Set.of("A","B"),proof.conflicts());
        assertTrue(engine.validDisambiguation(proof,CARDS,query,WALL+100001,ELAPSED+1));
        SmartEngine ble = new SmartEngine();
        for (int i=0;i<2;i++) {
            add(ble,"A",Map.of("w:shared",-50,"b:door",-45),i);
            add(ble,"B",Map.of("w:shared",-50,"b:door",-80),i+2);
        }
        assertNotNull(proof(ble,frame(Map.of("w:shared",-50,"b:door",-45),ELAPSED),Set.of("A","B")));
    }

    @Test public void unknownRivalAndOneUnexcludedLocalModeCannotBeProvedAway() {
        SmartEngine engine = contrasted(); var query = frame(Map.of("w:shared",-45),ELAPSED);
        assertNull(proof(engine,query,Set.of("A","B","C")));
        for (int i=4;i<6;i++) add(engine,"B",Map.of("w:shared",-45),i);
        assertNull(proof(engine,query,Set.of("A","B")));
        SmartEngine otherMode = contrasted();
        for (int i=4;i<6;i++) add(otherMode,"B",Map.of("w:unobserved",-50),i);
        assertNull(proof(otherMode,query,Set.of("A","B")));
    }

    @Test public void threeKnownCardsRequireSeparateWifiAndBleExclusionsForEveryMode() {
        Map<String,Integer> here = Map.of("w:shared",-45,"b:door",-45);
        Set<String> conflicts = Set.of("A","B","C");
        for (String extraMode : List.of("B","C")) {
            SmartEngine engine = new SmartEngine();
            for (int visit=0;visit<3;visit++) {
                add(engine,"A",here,visit);
                // B differs only in Wi-Fi; C differs only in BLE.
                add(engine,"B",Map.of("w:shared",-75,"b:door",-45),visit+3);
                add(engine,"C",Map.of("w:shared",-45,"b:door",-80),visit+6);
            }
            for (String aid : conflicts)
                assertFalse("every competing card has real retained history",engine.sceneMemory.entries(aid,WALL+100000).isEmpty());
            var both = frame(here,ELAPSED);
            var separated = proof(engine,both,conflicts);
            assertNotNull(separated); assertEquals("A",separated.winner()); assertEquals(conflicts,separated.conflicts());

            var wifiOnly = frame(Map.of("w:shared",-45),ELAPSED);
            assertNotNull("Wi-Fi alone really excludes B",proof(engine,wifiOnly,Set.of("A","B")));
            assertNull("C must not disappear when its distinguishing BLE is unmeasured",proof(engine,wifiOnly,conflicts));
            var bleOnly = frame(Map.of("b:door",-45),ELAPSED);
            assertNotNull("three independent acquisitions make BLE alone usable against C",proof(engine,bleOnly,Set.of("A","C")));
            assertNull("B must not disappear when its distinguishing Wi-Fi is unmeasured",proof(engine,bleOnly,conflicts));

            for (int visit=0;visit<3;visit++) add(engine,extraMode,here,visit+10);
            assertNull("one compatible mode of either known rival blocks exclusion of the whole card",
                proof(engine,both,conflicts));
        }
    }

    @Test public void rareCompatibleCapsuleStillBlocksAfterRealRawEvictionRestoreAndWarmCache() {
        SmartEngine engine = new SmartEngine();
        for (int visit=0;visit<2;visit++) {
            add(engine,"A",floor("rare"),visit);
            add(engine,"B",floor("rare"),visit);
        }
        String rareId = engine.sceneMemory.entries("B",WALL+100000).stream()
            .filter(entry -> entry.prototype().signals().containsKey("b:rare")).findFirst().orElseThrow().id();
        for (int visit=2;visit<80;visit++) add(engine,"B",floor("frequent"),visit);
        assertEquals(24,engine.samples.stream().filter(sample -> sample.aid().equals("B")).count());
        assertFalse("real learning must have reclaimed both rare raw observations",engine.samples.stream()
            .anyMatch(sample -> sample.aid().equals("B") && sample.signals().containsKey("b:rare")));
        assertTrue(engine.sceneMemory.entries("B",WALL+100000).stream().anyMatch(entry -> entry.id().equals(rareId)
            && entry.prototype().signals().containsKey("b:rare")));

        var query = frame(Map.of("w:shared",-50,"b:rare",-45,"b:frequent",-95),ELAPSED);
        var snapshot = engine.sceneMemory.snapshot();
        SmartEngine restored = new SmartEngine(); restored.samples.addAll(engine.samples);
        // Warm a real cache from the remaining raw model: its frequent B mode is
        // actually contradicted. Restoring the rare capsule must revoke this proof.
        var withoutCapsule = proof(restored,query,Set.of("A","B"));
        assertNotNull("the retained rare capsule, not a weak A fixture, supplies the hard negative",withoutCapsule);
        assertTrue(restored.sceneMemory.restore(snapshot)); restored.rebuildSceneMemory();
        assertFalse(restored.validDisambiguation(withoutCapsule,CARDS,query,WALL+100000,ELAPSED));
        assertTrue(restored.sceneMemory.entries("B",WALL+100000).stream().anyMatch(entry -> entry.id().equals(rareId)));

        for (SmartEngine state : List.of(engine,restored)) for (int repeat=0;repeat<2;repeat++) {
            var evaluated = state.evaluate(CARDS,query,"C","",0,Map.of(),WALL+100000,ELAPSED);
            var rival = evaluated.candidates().stream().filter(candidate -> candidate.aid().equals("B")).findFirst().orElseThrow();
            assertTrue("the compatible B scene remains retrievable after raw eviction",rival.evidenceQualified());
            assertEquals(rareId,rival.sceneId());
            assertNull("cold and warmed scene retrieval must both retain the rare compatible rival",
                state.disambiguateRadio(CARDS,query,evaluated,sceneSelection(evaluated,"A"),Set.of("A","B"),WALL+100000,ELAPSED));
        }
    }

    @Test public void sharedApOrPartialBleDoesNotReplaceCompleteAcquisition() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) { add(engine,"A",floor("first"),i); add(engine,"B",floor("second"),i+2); }
        var query = frame(floor("first"),ELAPSED);
        assertNull(proof(engine,query,Set.of("A","B")));
        assertNull(proof(engine,frame(Map.of("w:shared",-50),ELAPSED),Set.of("A","B")));
        var complete = new SmartEngine.Frame(query.signals(),Set.of(),ELAPSED,9,query.observed(),Map.of("b:",ELAPSED));
        assertNotNull(proof(engine,complete,Set.of("A","B")));
        var oldComplete = new SmartEngine.Frame(query.signals(),Set.of(),ELAPSED,9,query.observed(),Map.of("b:",ELAPSED-90001));
        assertNull(proof(engine,oldComplete,Set.of("A","B")));
    }

    @Test public void legalWeakLocalModesRemainUnknownUnlessFullyExplained() {
        var query = frame(Map.of("w:shared",-45),ELAPSED);
        for (boolean extraBeacon : List.of(false,true)) {
            SmartEngine engine = contrasted();
            var values = extraBeacon ? Map.of("w:shared",-75,"b:other",-55) : Map.of("w:shared",-75);
            engine.learn("B",frame(values,ELAPSED),WALL+1000,true,false,false,
                EvidenceFixtures.source("weak",values,EvidenceIdentity.Origin.ASSOCIATION));
            if (extraBeacon) assertNull(proof(engine,query,Set.of("A","B")));
            else assertNotNull(proof(engine,query,Set.of("A","B")));
        }
        SmartEngine diagnostic = contrasted();
        diagnostic.samples.add(new SmartEngine.Sample("B",query.signals(),9,WALL,true,false,false,
            EvidenceFixtures.source("model",query.signals(),EvidenceIdentity.Origin.MODEL)));
        assertNotNull(proof(diagnostic,query,Set.of("A","B")));
    }

    @Test public void aDiscardedWitnessModeIsUnknownEvenAfterRawEviction() {
        for (boolean capsuleOnly : List.of(false,true)) {
            SmartEngine engine = new SmartEngine();
            add(engine,"A",floor("second"),0); add(engine,"A",floor("second"),1);
            List<SmartEngine.Sample> rival = List.of(row("B",floor("first"),2),row("B",floor("first"),3),row("B",floor("second"),4));
            if (capsuleOnly) engine.sceneMemory.absorb(rival); else engine.samples.addAll(rival);
            var query = frame(Map.of("w:shared",-50,"b:first",-95,"b:second",-45),ELAPSED);
            assertNull("a real alternate mode discarded by prototype summarization remains unknown",
                proof(engine,query,Set.of("A","B")));
        }
    }

    @Test public void enumsScoresAndGeoCannotManufactureMeasuredRadioAuthority() {
        SmartEngine engine = new SmartEngine(); var query = frame(Map.of(),ELAPSED);
        var evaluated = engine.evaluate(CARDS,query,"C","",0,Map.of(),WALL+10000,ELAPSED);
        var invented = new SmartEngine.Decision("A",true,"invented",List.of(new SmartEngine.Rank("A",100,"score")),SmartEngine.Readiness.SCENE);
        assertNull(engine.disambiguateRadio(CARDS,query,evaluated,invented,Set.of("A","B"),WALL+10000,ELAPSED));
        SmartEngine supported = contrasted(); var observed = frame(Map.of("w:shared",-45),ELAPSED);
        var real = supported.evaluate(CARDS,observed,"C","",0,Map.of(),WALL+10000,ELAPSED);
        var geo = new SmartEngine.Decision("A",true,"geo",real.decision().ranks(),SmartEngine.Readiness.GEO);
        assertNull(supported.disambiguateRadio(CARDS,observed,real,geo,Set.of("A","B"),WALL+10000,ELAPSED));
        assertNull(proof(supported,new SmartEngine.Frame(observed.signals(),Set.of(),ELAPSED,9),Set.of("A","B")));
    }

    @Test public void proofIsRecheckedAfterHistoryMutationRestoreAliasAndFrameExpiry() {
        var query = frame(Map.of("w:shared",-45),ELAPSED); SmartEngine engine = contrasted();
        var initial = proof(engine,query,Set.of("A","B")); assertNotNull(initial);
        var snapshot = engine.sceneMemory.snapshot(); var rows = List.copyOf(engine.samples);
        for (int i=4;i<6;i++) add(engine,"B",Map.of("w:shared",-45),i);
        assertFalse(engine.validDisambiguation(initial,CARDS,query,WALL+100001,ELAPSED+1));
        engine.samples.clear(); engine.samples.addAll(rows); assertTrue(engine.sceneMemory.restore(snapshot));
        assertNotNull(proof(engine,query,Set.of("A","B")));
        assertFalse(initial.matches(query,"A",Set.of("A","B","C"),ELAPSED));
        assertFalse(initial.matches(query,"A",Set.of("A","B"),ELAPSED+1501));
        assertFalse(initial.matches(frame(Map.of("w:shared",-45),ELAPSED+1),"A",Set.of("A","B"),ELAPSED+1));
        engine.remapSignals(Map.of("w:shared","w:renamed"));
        assertFalse(engine.validDisambiguation(initial,CARDS,query,WALL+100001,ELAPSED+1));
        SmartEngine withdrawn = contrasted(); var before = proof(withdrawn,query,Set.of("A","B")); assertNotNull(before);
        assertTrue(withdrawn.revokeObservation("B",row("B",Map.of("w:shared",-75),2).identity()));
        assertFalse(withdrawn.validDisambiguation(before,CARDS,query,WALL+100001,ELAPSED+1));
    }

    @Test public void twoSingleLabelsAtOneApCannotProveAnRssiDistribution() {
        SmartEngine engine = new SmartEngine();
        for (String aid : List.of("A","B")) {
            var values = Map.of("w:shared",aid.equals("A") ? -45 : -80);
            engine.learn(aid,frame(values,ELAPSED),WALL,false,true,true,
                EvidenceFixtures.source(aid,values,EvidenceIdentity.Origin.MANUAL));
        }
        assertNull(proof(engine,frame(Map.of("w:shared",-45),ELAPSED),Set.of("A","B")));
    }

    @Test public void actualTargetLabelCanJoinAMeasuredMatureRivalContrast() {
        SmartEngine engine = new SmartEngine(); var values = Map.of("w:shared",-45);
        engine.learn("A",frame(values,ELAPSED),WALL,false,true,true,
            EvidenceFixtures.source("manual",values,EvidenceIdentity.Origin.MANUAL));
        for (int i=1;i<3;i++) add(engine,"B",Map.of("w:shared",-75),i);
        assertNotNull(proof(engine,frame(values,ELAPSED),Set.of("A","B")));
    }

    @Test public void repeatedHabitCannotSupplyTheMissingPureRadioPositiveScore() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) { add(engine,"A",Map.of("w:shared",-50),i); add(engine,"B",Map.of("w:shared",-85),i+2); }
        var query = frame(Map.of("w:shared",-60),ELAPSED);
        for (int i=0;i<3;i++) EvidenceFixtures.transition(engine,"X","A",query,WALL+i*20000,30000);
        var evaluated = engine.evaluate(CARDS,query,"C","X",30000,Map.of(),WALL+100000,ELAPSED);
        assertEquals("A",evaluated.decision().aid());
        assertNull(engine.disambiguateRadio(CARDS,query,evaluated,evaluated.decision(),Set.of("A","B"),WALL+100000,ELAPSED));
    }

    @Test public void everyPublicListMutationWithdrawsAnAlreadyIssuedProof() {
        List<java.util.function.Consumer<List<SmartEngine.Sample>>> changes = List.of(
            rows -> rows.add(row("B",Map.of("w:shared",-45),8)),
            rows -> rows.set(0,row("A",Map.of("w:changed",-45),0)),
            rows -> rows.remove(0), List::clear,
            rows -> { var it=rows.iterator(); it.next(); it.remove(); },
            rows -> { var it=rows.listIterator(); it.next(); it.set(row("A",Map.of("w:changed",-45),0)); },
            rows -> { var it=rows.listIterator(); it.add(row("B",Map.of("w:shared",-45),8)); },
            rows -> rows.removeIf(s -> s.aid().equals("B")),
            rows -> rows.replaceAll(s -> row(s.aid(),Map.of("w:changed",-45),9)),
            rows -> rows.sort(Comparator.comparingLong(SmartEngine.Sample::time).reversed()),
            rows -> rows.subList(0,1).clear(),
            rows -> rows.subList(0,1).replaceAll(s -> row(s.aid(),Map.of("w:changed",-45),9)));
        for (var change : changes) {
            SmartEngine engine = contrasted(); var query = frame(Map.of("w:shared",-45),ELAPSED);
            var prior = proof(engine,query,Set.of("A","B")); assertNotNull(prior);
            change.accept(engine.samples);
            assertFalse("public mutation cannot keep authority from the old model",
                engine.validDisambiguation(prior,CARDS,query,WALL+100001,ELAPSED+1));
        }
    }

    @Test public void futureModelEligibilityAndWallRollbackExpireProofWithoutMutation() {
        SmartEngine engine = contrasted(); var query = frame(Map.of("w:shared",-45),ELAPSED);
        // Future witnesses are not in today's filtered scene key, but must bound the proof.
        engine.samples.add(row("B",Map.of("w:shared",-45),101));
        var prior = proof(engine,query,Set.of("A","B")); assertNotNull(prior);
        assertTrue(engine.validDisambiguation(prior,CARDS,query,WALL+100500,ELAPSED+500));
        assertFalse(engine.validDisambiguation(prior,CARDS,query,WALL+101000,ELAPSED+1000));
        assertFalse(engine.validDisambiguation(prior,CARDS,query,WALL+99999,ELAPSED));
        var eval = engine.evaluate(CARDS,query,"C","",0,Map.of(),WALL+101000,ELAPSED);
        assertNull(engine.disambiguateRadio(CARDS,query,eval,sceneSelection(eval,"A"),Set.of("A","B"),WALL+101000,ELAPSED));
    }

    @Test public void futureWeakLastSeenAndExactExpiryBoundProofWithoutRestamping() {
        SmartEngine engine = contrasted(); var query = frame(Map.of("w:shared",-45),ELAPSED);
        var values = Map.of("w:shared",-75);
        var source = EvidenceFixtures.source("weak-clock",values,EvidenceIdentity.Origin.ASSOCIATION);
        long observed = WALL+100000-MemoryPolicy.OBSERVATION_MS+500;
        engine.samples.add(new SmartEngine.Sample("B",values,9,observed,true,false,false,source,observed));
        var prior = proof(engine,query,Set.of("A","B")); assertNotNull(prior);
        assertTrue(engine.validDisambiguation(prior,CARDS,query,WALL+100500,ELAPSED+500));
        assertFalse(engine.validDisambiguation(prior,CARDS,query,WALL+100501,ELAPSED+501));
        engine.samples.removeIf(s -> s.identity().contactId().equals("weak-clock"));
        var unknown = Map.of("w:shared",-45,"b:future",-55);
        engine.samples.add(new SmartEngine.Sample("B",unknown,9,WALL,true,false,false,
            EvidenceFixtures.source("future-weak",unknown,EvidenceIdentity.Origin.ASSOCIATION),WALL+101000));
        var beforeFuture = proof(engine,query,Set.of("A","B")); assertNotNull(beforeFuture);
        assertFalse(engine.validDisambiguation(beforeFuture,CARDS,query,WALL+101000,ELAPSED+1000));
    }

    @Test public void concurrentWriterCannotIssueOrRetainAProof() throws Exception {
        SmartEngine engine = contrasted(); var query = frame(Map.of("w:shared",-45),ELAPSED);
        var prior = proof(engine,query,Set.of("A","B")); assertNotNull(prior);
        var evaluated = engine.evaluate(CARDS,query,"C","",0,Map.of(),WALL+100000,ELAPSED);
        var entered = new java.util.concurrent.CountDownLatch(1); var release = new java.util.concurrent.CountDownLatch(1);
        var failed = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread writer = new Thread(() -> {
            try { engine.samples.removeIf(row -> {
                entered.countDown();
                try { if (!release.await(5,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("writer release"); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return row.aid().equals("B");
            }); } catch (Throwable failure) { failed.set(failure); }
        });
        writer.start();
        try {
            assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
            assertFalse(engine.validDisambiguation(prior,CARDS,query,WALL+100000,ELAPSED));
            assertNull(engine.disambiguateRadio(CARDS,query,evaluated,sceneSelection(evaluated,"A"),Set.of("A","B"),WALL+100000,ELAPSED));
        } finally { release.countDown(); writer.join(5000); }
        assertFalse(writer.isAlive()); assertNull(failed.get());
        assertFalse(engine.validDisambiguation(prior,CARDS,query,WALL+100001,ELAPSED+1));
    }
}
