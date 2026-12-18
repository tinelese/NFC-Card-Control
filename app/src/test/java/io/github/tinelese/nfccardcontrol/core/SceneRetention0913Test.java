package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Positive observation modes retain real witnesses; missing BLE is never a negative scan. */
public class SceneRetention0913Test {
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
    private static SmartEngine.Evaluation evaluate(SmartEngine engine,Map<String,Integer> query) {
        return engine.evaluate(CARDS,frame(query,ELAPSED+100000),"C","",0,Map.of(),WALL+1000000,ELAPSED+100000);
    }
    private static SceneMemory.Entry entry(SmartEngine engine,String key) {
        return engine.sceneMemory.entries("A",WALL+1000000).stream()
            .filter(e -> e.prototype().signals().containsKey(key)).findFirst().orElseThrow();
    }
    private static Set<Set<String>> cores(List<SceneFingerprint.Prototype> prototypes) {
        Set<Set<String>> result = new HashSet<>();
        prototypes.forEach(p -> result.add(Set.copyOf(p.signals().keySet()))); return result;
    }

    @Test public void oneCardKeepsBothRepeatedLocalBeaconCoresAtSharedWifi() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",floor("first"),0); add(engine,"A",floor("first"),1);
        String firstId = entry(engine,"b:first").id();
        add(engine,"A",floor("second"),2); add(engine,"A",floor("second"),3);
        assertEquals("shared AP must retain both independently measured local BLE cores",
            Set.of(Set.of("w:shared","b:first"),Set.of("w:shared","b:second")),
            cores(SceneFingerprint.prototypes(engine.samples)));
        assertEquals(2,engine.sceneMemory.entries("A",WALL+10000).size());
        assertEquals(firstId,entry(engine,"b:first").id());
        for (String key : List.of("b:first","b:second")) {
            var local = entry(engine,key).prototype();
            assertEquals(2,local.visits()); assertEquals(Integer.valueOf(2),local.featureMeasurements().get(key));
        }
        // Real measured contrast selects the retained local mode; no completed-scan absence is supplied.
        var result = evaluate(engine,Map.of("w:shared",-50,"b:first",-45,"b:second",-95));
        assertEquals("A",result.decision().aid());
        assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
        assertEquals(firstId,result.candidates().stream().filter(c -> c.aid().equals("A")).findFirst().orElseThrow().sceneId());
    }

    @Test public void aCommonBeaconAndDifferentReaderIdsDoNotEraseLocalModes() {
        List<SmartEngine.Sample> rows = new ArrayList<>();
        for (int i=0;i<4;i++) {
            String local = i < 2 ? "first" : "second";
            rows.add(row("A",Map.of("w:shared",-50,"b:common",-60,"b:"+local,-45,"r:"+local,-40),i));
        }
        var prototypes = SceneFingerprint.prototypes(rows);
        assertEquals(Set.of(Set.of("w:shared","b:common","b:first"),
            Set.of("w:shared","b:common","b:second")),cores(prototypes));
        assertTrue(SceneFingerprint.sameContext(rows.get(0).signals(),rows.get(2).signals()));
        assertTrue(SceneFingerprint.distinctReaderTemplates(rows.get(0).signals(),rows.get(2).signals()));
        assertTrue(prototypes.stream().allMatch(p -> p.visits()==2));
    }

    @Test public void sharedWifiAndMissingRivalBeaconStillCannotChooseAcrossCards() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) {
            add(engine,"A",floor("first"),i); add(engine,"A",floor("second"),i+2);
            add(engine,"B",floor("parking"),i+4);
        }
        for (var query : List.of(Map.of("w:shared",-50),floor("first"))) {
            var result = evaluate(engine,query);
            assertEquals(SmartEngine.Readiness.NONE,result.decision().readiness());
            assertFalse(result.decision().change());
            assertTrue(result.radioCounterexamples().get("A").contains("B"));
        }
        SmartEngine unlabelled = new SmartEngine();
        assertFalse(evaluate(unlabelled,Map.of("w:shared",-50)).decision().change());
        assertTrue(unlabelled.sceneMemory.snapshot().entries().isEmpty());
    }

    @Test public void passersAndOneMissingObservationDoNotCreateNewModes() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<3;i++) add(engine,"A",Map.of("w:shared",-50,"b:stable",-45,"b:passer"+i,-60),i);
        String stableId = entry(engine,"b:stable").id();
        add(engine,"A",Map.of("w:shared",-50),3);
        assertEquals(1,SceneFingerprint.prototypes(engine.samples).size());
        assertEquals(Set.of("w:shared","b:stable"),SceneFingerprint.prototypes(engine.samples).get(0).signals().keySet());
        assertEquals(1,engine.sceneMemory.snapshot().entries().size());
        assertEquals(stableId,entry(engine,"b:stable").id());
    }

    @Test public void duplicateAcquisitionOrVisitCannotEstablishAnotherMode() {
        for (boolean reuseMeasurement : List.of(true,false)) {
            SmartEngine engine = new SmartEngine();
            add(engine,"A",floor("stable"),0); add(engine,"A",floor("stable"),1);
            for (int i=2;i<4;i++) {
                var values = floor("candidate");
                var identity = new EvidenceIdentity("candidate:"+i,reuseMeasurement ? "visit:"+i : "same-visit",
                    "packet:"+i,"",EvidenceIdentity.Origin.PASSIVE,
                    Map.of("w:shared","wifi:"+i,"b:candidate",reuseMeasurement ? "one-ble-acquisition" : "ble:"+i));
                engine.learn("A",frame(values,ELAPSED+i*100),WALL+i*1000,false,false,true,identity);
            }
            assertEquals(1,engine.sceneMemory.snapshot().entries().size());
            assertFalse(engine.sceneMemory.snapshot().entries().get(0).prototype().signals().containsKey("b:candidate"));
            assertTrue(entry(engine,"b:stable").prototype().featureMeasurements().get("b:stable") >= 2);
        }
    }

    @Test public void rawBudgetPressureAndRestartKeepTheRareLocalModeExecutable() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",floor("rare"),0); add(engine,"A",floor("rare"),1);
        String rareId = entry(engine,"b:rare").id();
        for (int i=2;i<80;i++) add(engine,"A",floor("frequent"),i);
        assertEquals(24,engine.samples.size());
        assertFalse(engine.samples.stream().anyMatch(s -> s.signals().containsKey("b:rare")));
        assertEquals(rareId,entry(engine,"b:rare").id());
        var snapshot = engine.sceneMemory.snapshot();
        SmartEngine restored = new SmartEngine(); assertTrue(restored.sceneMemory.restore(snapshot));
        restored.rebuildSceneMemory();
        for (SmartEngine state : List.of(engine,restored)) {
            var result = evaluate(state,Map.of("w:shared",-50,"b:rare",-45,"b:frequent",-95));
            assertEquals("A",result.decision().aid());
            assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
            assertEquals(rareId,result.candidates().stream().filter(c -> c.aid().equals("A")).findFirst().orElseThrow().sceneId());
        }
        assertEquals(snapshot,restored.sceneMemory.snapshot());
    }

    @Test public void wifiOnlyUpdatesCannotDiluteEstablishedBleCounterevidence() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",floor("stable"),0); add(engine,"A",floor("stable"),1);
        String originalId = entry(engine,"b:stable").id();
        for (int i=2;i<40;i++) add(engine,"A",Map.of("w:shared",-50),i);
        var actualContrary = evaluate(engine,Map.of("w:shared",-50,"b:stable",-95));
        assertFalse("AP-only arrivals must not erase measured BLE counterevidence",
            actualContrary.candidates().stream().filter(c -> c.aid().equals("A")).findFirst().orElseThrow().evidenceQualified());
        assertFalse(actualContrary.decision().change());
        assertEquals(1,engine.sceneMemory.snapshot().entries().size());
        assertEquals(originalId,entry(engine,"b:stable").id());
        // An unobserved beacon remains unknown, so the same mature scene can still qualify.
        assertEquals("A",evaluate(engine,Map.of("w:shared",-50)).decision().aid());
    }

    @Test public void recentCachedRowsCannotEvictTheSecondRealFeatureAcquisition() {
        SceneMemory memory = new SceneMemory(); List<SmartEngine.Sample> rows = new ArrayList<>();
        for (int i=0;i<6;i++) {
            var values = floor("stable");
            var identity = new EvidenceIdentity("c:"+i,"v:"+i,"packet:"+i,"",EvidenceIdentity.Origin.PASSIVE,
                Map.of("w:shared","wifi:"+i,"b:stable",i==1 ? "ble-independent" : "ble-reused"));
            rows.add(new SmartEngine.Sample("A",values,9,WALL+i*1000,false,false,true,identity));
        }
        memory.absorb(rows);
        assertEquals(1,memory.snapshot().entries().size());
        var retained = memory.snapshot().entries().get(0);
        assertTrue(retained.witnesses().size() <= SceneMemory.MAX_WITNESSES);
        assertEquals("retention must keep the second real BLE acquisition",Integer.valueOf(2),
            retained.prototype().featureMeasurements().get("b:stable"));
    }

    @Test public void equalTimestampInputOrderAndRepeatedAbsorbHaveStableContents() {
        List<SmartEngine.Sample> rows = new ArrayList<>();
        for (int i=0;i<6;i++) {
            var values = floor(i<3 ? "first" : "second");
            var source = EvidenceFixtures.source("same-time:"+i,values,EvidenceIdentity.Origin.PASSIVE);
            rows.add(new SmartEngine.Sample("A",values,9,WALL,false,false,true,source));
        }
        var expected = SceneFingerprint.prototypes(rows);
        assertEquals(2,expected.size());
        for (int seed=0;seed<8;seed++) {
            List<SmartEngine.Sample> shuffled = new ArrayList<>(rows); Collections.shuffle(shuffled,new Random(seed));
            assertEquals(expected,SceneFingerprint.prototypes(shuffled));
            SceneMemory memory = new SceneMemory(); memory.absorb(shuffled); var once = memory.snapshot();
            Collections.reverse(shuffled); memory.absorb(shuffled);
            assertEquals(once,memory.snapshot());
            assertEquals(cores(expected),cores(memory.entries("A",WALL+1).stream().map(SceneMemory.Entry::prototype).toList()));
        }
    }

    @Test public void overlappingModesDoNotMultiplyVisitOrCardVotes() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",floor("first"),0);
        add(engine,"A",Map.of("w:shared",-50,"b:first",-45,"b:second",-45),1);
        add(engine,"A",floor("second"),2); add(engine,"A",floor("passer"),3);
        var retained = engine.sceneMemory.entries("A",WALL+10000).stream().filter(e ->
            e.prototype().signals().keySet().equals(floor("first").keySet())
                || e.prototype().signals().keySet().equals(floor("second").keySet())).toList();
        assertEquals(2,retained.size());
        assertTrue(retained.stream().allMatch(e -> e.prototype().visits()==2));
        Set<String> visits = new HashSet<>();
        retained.forEach(e -> e.witnesses().forEach(s -> visits.add(s.identity().visitKey())));
        assertEquals(3,visits.size());
        var result = evaluate(engine,Map.of("w:shared",-50,"b:first",-45,"b:second",-95));
        assertEquals(1,result.candidates().stream().filter(c -> c.aid().equals("A")).count());
        assertEquals(80d,result.candidates().stream().filter(c -> c.aid().equals("A")).findFirst().orElseThrow().baseScore(),.0001);
    }

    @Test public void anOlderCommonBeaconCannotBypassNewLocalCounterevidence() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<6;i++) {
            Map<String,Integer> values = new HashMap<>(Map.of("w:shared",-50,"b:common",-60));
            if (i>=2) values.put(i<4 ? "b:first" : "b:second",-45);
            add(engine,"A",values,i);
        }
        assertTrue(entry(engine,"b:first").prototype().signals().containsKey("b:common"));
        assertTrue(entry(engine,"b:second").prototype().signals().containsKey("b:common"));
        var result = evaluate(engine,Map.of("w:shared",-50,"b:common",-60,"b:first",-95,"b:second",-95));
        assertFalse(result.candidates().stream().filter(c -> c.aid().equals("A")).findFirst().orElseThrow().evidenceQualified());
        assertFalse(result.decision().change());
    }

    @Test public void localModesRespectExistingCapsuleBudgets() {
        SmartEngine engine = new SmartEngine();
        for (int mode=0;mode<20;mode++) for (int visit=0;visit<2;visit++)
            add(engine,"A",floor("mode:"+mode),mode*2+visit);
        var snapshot = engine.sceneMemory.snapshot();
        assertEquals(SceneMemory.PER_CARD,snapshot.entries().size()); assertTrue(snapshot.evictions()>0);
        assertTrue(snapshot.entries().stream().allMatch(e -> e.witnesses().size() <= SceneMemory.MAX_WITNESSES));
        List<SmartEngine.Sample> large = new ArrayList<>();
        for (int mode=0;mode<70;mode++) for (int visit=0;visit<2;visit++) large.add(row("A",floor("large:"+mode),mode*2+visit));
        assertTrue(SceneFingerprint.groups(large).size() <= 64);
        SceneMemory restored = new SceneMemory(); assertTrue(restored.restore(snapshot)); assertEquals(snapshot,restored.snapshot());
    }

    @Test public void legacyCoarseCapsuleRebuildDoesNotLendItsCalibrationIdToLocalModes() {
        List<SmartEngine.Sample> rows = List.of(row("A",floor("first"),0),row("A",floor("first"),1),
            row("A",floor("second"),2),row("A",floor("second"),3));
        SmartEngine restored = new SmartEngine();
        assertTrue(restored.sceneMemory.restore(new SceneMemory.Snapshot(1,
            List.of(new SceneMemory.Entry("legacy-coarse-calibration","A",rows)),0)));
        restored.rebuildSceneMemory();
        var contrary = evaluate(restored,Map.of("w:shared",-50,"b:first",-95,"b:second",-95));
        assertFalse("restored local BLE counterevidence must prevent coarse AP fallback",contrary.decision().change());
        assertFalse(contrary.candidates().stream().filter(c -> c.aid().equals("A")).findFirst().orElseThrow().evidenceQualified());
        var first = entry(restored,"b:first"); var second = entry(restored,"b:second");
        assertNotEquals("legacy-coarse-calibration",first.id()); assertNotEquals(first.id(),second.id());
    }

    @Test public void withdrawingAFeatureWitnessChangesTheSurvivingCalibrationDomain() {
        for (String operation : List.of("observation","contact","reference")) {
            List<SmartEngine.Sample> rows = new ArrayList<>(List.of(row("A",floor("stable"),0),
                row("A",floor("stable"),1),row("A",Map.of("w:shared",-50),2)));
            if (operation.equals("reference")) {
                var original = rows.get(0);
                rows.set(0,new SmartEngine.Sample(original.aid(),original.signals(),original.hour(),original.time(),
                    original.inferred(),original.directed(),original.settled(),original.identity().withReaderReference("source")));
            }
            SceneMemory memory = new SceneMemory(); memory.absorb(rows);
            String before = memory.snapshot().entries().get(0).id();
            var removed = rows.get(0);
            switch (operation) {
                case "observation" -> memory.revokeObservation("A",removed.identity());
                case "contact" -> memory.correctRecent("A",frame(removed.signals(),ELAPSED),WALL+10000,removed.identity());
                case "reference" -> memory.revokeReference("A","source");
                default -> throw new AssertionError(operation);
            }
            var remaining = memory.snapshot().entries().get(0);
            assertEquals(Map.of("w:shared",-50),remaining.prototype().signals());
            assertEquals(2,remaining.prototype().visits());
            assertNotEquals("withdrawn BLE domain must not retain the old calibration identity",before,remaining.id());
        }
    }

    @Test public void temporaryFutureWitnessProjectionHasAStableSeparateCalibrationId() {
        SceneMemory memory = new SceneMemory();
        memory.absorb(List.of(row("A",floor("stable"),0),row("A",Map.of("w:shared",-50),1),row("A",floor("stable"),2)));
        var snapshot = memory.snapshot(); String full = snapshot.entries().get(0).id();
        var projected = memory.entries("A",WALL+1000).get(0);
        assertEquals(Map.of("w:shared",-50),projected.prototype().signals());
        assertNotEquals(full,projected.id());
        assertEquals(projected.id(),memory.entries("A",WALL+1000).get(0).id());
        assertEquals(full,memory.entries("A",WALL+2000).get(0).id());
        assertEquals(snapshot,memory.snapshot());
    }

    private static SmartEngine.Evaluation sameAsFresh(SmartEngine cached,SmartEngine.Frame query,long wall,long elapsed) {
        SmartEngine fresh = new SmartEngine(); fresh.samples.addAll(cached.samples); fresh.trips.addAll(cached.trips);
        assertTrue(fresh.sceneMemory.restore(cached.sceneMemory.snapshot()));
        var expected = fresh.evaluate(CARDS,query,"C","",0,Map.of(),wall,elapsed);
        var actual = cached.evaluate(CARDS,query,"C","",0,Map.of(),wall,elapsed);
        assertEquals(expected.decision(),actual.decision()); assertEquals(expected.radioCounterexamples(),actual.radioCounterexamples());
        assertEquals(expected.candidates().size(),actual.candidates().size());
        for (int i=0;i<expected.candidates().size();i++) {
            var left = expected.candidates().get(i); var right = actual.candidates().get(i);
            assertEquals(left.aid(),right.aid()); assertEquals(left.baseScore(),right.baseScore(),0);
            assertEquals(left.evidenceQualified(),right.evidenceQualified()); assertEquals(left.readiness(),right.readiness());
            assertEquals(left.sceneId(),right.sceneId()); assertEquals(left.features().knownMask(),right.features().knownMask());
            assertArrayEquals(left.features().values(),right.features().values(),0);
        }
        return actual;
    }

    @Test public void unchangedModelReusesSceneConstructionButNewMeasurementsRebuildIt() throws Exception {
        SmartEngine engine = new SmartEngine(); add(engine,"A",floor("stable"),0); add(engine,"A",floor("stable"),1);
        var method = SmartEngine.class.getDeclaredMethod("scenes",String.class,List.class,long.class); method.setAccessible(true);
        List<SmartEngine.Sample> rows = List.copyOf(engine.samples);
        Object first = method.invoke(engine,"A",rows,WALL+10000);
        assertSame("same immutable evidence should reuse scene construction",first,method.invoke(engine,"A",rows,WALL+20000));
        add(engine,"A",floor("stable"),2);
        assertNotSame(first,method.invoke(engine,"A",List.copyOf(engine.samples),WALL+20000));
        assertEquals("A",sameAsFresh(engine,frame(floor("stable"),ELAPSED),WALL+20000,ELAPSED).decision().aid());
    }

    @Test public void publicSameSizeRowReplacementAndMeasurementIdentityChangesCannotHitOldScenes() {
        SmartEngine engine = new SmartEngine();
        engine.samples.add(row("A",Map.of("w:old",-50),0)); engine.samples.add(row("A",Map.of("w:old",-50),1));
        var query = frame(Map.of("w:old",-50),ELAPSED);
        assertEquals("A",sameAsFresh(engine,query,WALL+10000,ELAPSED).decision().aid());
        engine.samples.set(0,row("A",Map.of("w:new",-50),0)); engine.samples.set(1,row("A",Map.of("w:new",-50),1));
        assertFalse(sameAsFresh(engine,query,WALL+10000,ELAPSED).decision().change());
        var newQuery = frame(Map.of("w:new",-50),ELAPSED);
        assertEquals("A",sameAsFresh(engine,newQuery,WALL+10000,ELAPSED).decision().aid());
        var second = engine.samples.get(1);
        engine.samples.set(1,new SmartEngine.Sample(second.aid(),second.signals(),second.hour(),second.time(),
            second.inferred(),second.directed(),second.settled(),second.identity().withMeasurements(engine.samples.get(0).identity().featureMeasurements())));
        assertFalse(sameAsFresh(engine,newQuery,WALL+10000,ELAPSED).decision().change());
    }

    @Test public void sameIdRestoreAndAliasChangesAreComparedByActualWitnessContent() {
        SmartEngine engine = new SmartEngine();
        var oldRows = List.of(row("A",Map.of("w:old",-50),0),row("A",Map.of("w:old",-50),1));
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(1,List.of(new SceneMemory.Entry("same-id","A",oldRows)),0)));
        var oldQuery = frame(Map.of("w:old",-50),ELAPSED);
        assertEquals("A",sameAsFresh(engine,oldQuery,WALL+10000,ELAPSED).decision().aid());
        var newRows = List.of(row("A",Map.of("w:new",-50),0),row("A",Map.of("w:new",-50),1));
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(1,List.of(new SceneMemory.Entry("same-id","A",newRows)),0)));
        assertFalse(sameAsFresh(engine,oldQuery,WALL+10000,ELAPSED).decision().change());
        assertEquals("A",sameAsFresh(engine,frame(Map.of("w:new",-50),ELAPSED),WALL+10000,ELAPSED).decision().aid());
        engine.remapSignals(Map.of("w:new","w:canonical"));
        assertFalse(sameAsFresh(engine,frame(Map.of("w:new",-50),ELAPSED),WALL+10000,ELAPSED).decision().change());
        assertEquals("A",sameAsFresh(engine,frame(Map.of("w:canonical",-50),ELAPSED),WALL+10000,ELAPSED).decision().aid());
    }

    @Test public void exactWithdrawalAndFutureProjectionRecomputeEligibility() {
        SmartEngine engine = new SmartEngine();
        engine.sceneMemory.absorb(List.of(row("A",floor("stable"),0),row("A",Map.of("w:shared",-50),1),row("A",floor("stable"),2)));
        var contrary = frame(Map.of("w:shared",-50,"b:stable",-95),ELAPSED);
        assertEquals("A",sameAsFresh(engine,contrary,WALL+1000,ELAPSED).decision().aid());
        assertFalse(sameAsFresh(engine,contrary,WALL+2000,ELAPSED).decision().change());
        assertEquals("A",sameAsFresh(engine,contrary,WALL+1000,ELAPSED).decision().aid());
        var positive = frame(floor("stable"),ELAPSED);
        assertEquals("A",sameAsFresh(engine,positive,WALL+10000,ELAPSED).decision().aid());
        assertTrue(engine.revokeObservation("A",row("A",floor("stable"),0).identity()));
        assertEquals("A",sameAsFresh(engine,contrary,WALL+10000,ELAPSED).decision().aid());
        assertTrue(engine.revokeObservation("A",row("A",Map.of("w:shared",-50),1).identity()));
        assertFalse(sameAsFresh(engine,positive,WALL+10000,ELAPSED).candidates().stream()
            .filter(c -> c.aid().equals("A")).findFirst().orElseThrow().evidenceQualified());
    }

    @Test public void frameExpiryRssiAndCompletedScansAreNeverCachedAsAChoice() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) { add(engine,"A",floor("first"),i); add(engine,"B",floor("second"),i+2); }
        var query = frame(floor("first"),ELAPSED);
        assertFalse(sameAsFresh(engine,query,WALL+10000,ELAPSED).decision().change());
        var complete = new SmartEngine.Frame(query.signals(),Set.of(),ELAPSED,9,query.observed(),Map.of("b:",ELAPSED));
        assertEquals("A",sameAsFresh(engine,complete,WALL+10000,ELAPSED).decision().aid());
        assertFalse(sameAsFresh(engine,query,WALL+10000,ELAPSED+90001).decision().change());
        var changed = frame(Map.of("w:shared",-50,"b:first",-95,"b:second",-45),ELAPSED);
        assertEquals("B",sameAsFresh(engine,changed,WALL+10000,ELAPSED).decision().aid());
    }

    @Test public void weakAssociationExpiryStillChangesDecisionWithUnchangedMatureScenes() {
        SmartEngine engine = new SmartEngine(); add(engine,"A",Map.of("w:other",-50),0); add(engine,"A",Map.of("w:other",-50),1);
        var values = Map.of("w:trial",-50);
        engine.learn("B",frame(values,ELAPSED),WALL,true,false,false,
            EvidenceFixtures.source("trial",values,EvidenceIdentity.Origin.ASSOCIATION));
        assertEquals("B",sameAsFresh(engine,frame(values,ELAPSED),WALL+10000,ELAPSED).decision().aid());
        assertFalse(sameAsFresh(engine,frame(values,ELAPSED),WALL+MemoryPolicy.OBSERVATION_MS+1,ELAPSED).decision().change());
    }

    @Test public void currentNearAndHintsAreRescoredWithTheSameModel() {
        SmartEngine engine = new SmartEngine();
        var geoCards = List.of(new SmartEngine.Card("A","one",true,"site-a"),new SmartEngine.Card("B","two",true,"site-b"));
        var empty = frame(Map.of(),ELAPSED);
        assertFalse(engine.evaluate(geoCards,empty,"C","",0,Map.of(),WALL,ELAPSED).decision().change());
        var near = new SmartEngine.Frame(Map.of(),Set.of("A"),ELAPSED,9);
        assertEquals("A",engine.evaluate(geoCards,near,"C","",0,Map.of(),WALL,ELAPSED).decision().aid());
        assertFalse(engine.evaluate(geoCards,empty,"C","",0,Map.of(),WALL,ELAPSED).decision().change());
        assertEquals("B",engine.evaluate(geoCards,empty,"C","",0,Map.of("B",100),WALL,ELAPSED).decision().aid());
    }

    @Test public void boundedCacheAdmissionNeverLimitsLargePublicInputResults() throws Exception {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<90;i++) engine.samples.add(row("A",Map.of("w:public",-50),i));
        var query = frame(Map.of("w:public",-50),ELAPSED);
        assertEquals("A",sameAsFresh(engine,query,WALL+100000,ELAPSED).decision().aid());
        var cacheField = SmartEngine.class.getDeclaredField("sceneCache"); cacheField.setAccessible(true);
        assertFalse(((Map<?,?>)cacheField.get(engine)).containsKey("A"));
        SmartEngine weighted = new SmartEngine(); List<SmartEngine.Card> cards = new ArrayList<>();
        Map<String,Integer> last = Map.of();
        for (int card=0;card<10;card++) {
            String aid = "card:"+card; cards.add(new SmartEngine.Card(aid,aid,true,""));
            Map<String,Integer> values = new HashMap<>();
            for (int key=0;key<128;key++) values.put("w:"+card+":"+key,-50);
            for (int visit=0;visit<8;visit++) weighted.samples.add(row(aid,values,visit));
            last = values;
        }
        var result = weighted.evaluate(cards,frame(last,ELAPSED),"C","",0,Map.of(),WALL+100000,ELAPSED);
        assertEquals(10,result.candidates().size()); assertEquals("card:9",result.decision().aid());
        assertTrue(((Map<?,?>)cacheField.get(weighted)).size()<10);
        var weightField = SmartEngine.class.getDeclaredField("sceneCacheWeight"); weightField.setAccessible(true);
        assertTrue(weightField.getInt(weighted)<=16384);
    }
}
