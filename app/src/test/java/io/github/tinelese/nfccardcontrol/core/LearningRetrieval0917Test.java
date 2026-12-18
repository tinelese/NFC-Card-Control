package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual BSSID modes, saved rivals, and immutable observation anchors. No device-rate claims. */
public class LearningRetrieval0917Test {
    private static final long WALL = 2_000_000_000_000L, NOW = WALL + 1_000_000, ELAPSED = 100_000;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A","company",true,"shared"),
        new SmartEngine.Card("B","parking",true,"shared"),
        new SmartEngine.Card("C","current",true,""));

    private static Map<String,Integer> floor(String local) {
        return Map.of("w:shared-1",-50,"w:shared-2",-50,"w:shared-3",-50,"w:"+local,-45);
    }
    private static SmartEngine.Frame frame(Map<String,Integer> values,boolean complete) {
        Map<String,Long> clocks = new HashMap<>(); values.keySet().forEach(key -> clocks.put(key,ELAPSED));
        return new SmartEngine.Frame(values,Set.of(),ELAPSED,9,clocks,complete ? Map.of("w:",ELAPSED) : Map.of());
    }
    private static SmartEngine.Sample row(String aid,Map<String,Integer> values,int serial) {
        return new SmartEngine.Sample(aid,values,9,WALL+serial*1000L,false,false,true,
            EvidenceFixtures.source(aid+":"+serial,values,EvidenceIdentity.Origin.PASSIVE));
    }
    private static void add(SmartEngine engine,String aid,Map<String,Integer> values,int serial) {
        var sample = row(aid,values,serial);
        engine.learn(aid,frame(values,false),sample.time(),false,false,true,sample.identity());
    }
    private static SmartEngine.Evaluation evaluate(SmartEngine engine,Map<String,Integer> values,boolean complete) {
        return engine.evaluate(CARDS,frame(values,complete),"C","",0,Map.of(),NOW,ELAPSED);
    }
    private static SceneMemory.Entry entry(SmartEngine engine,String aid,String local) {
        return engine.sceneMemory.entries(aid,NOW).stream().filter(e -> e.prototype().signals().containsKey("w:"+local))
            .findFirst().orElseThrow();
    }
    private static Set<Set<String>> cores(List<SceneFingerprint.Prototype> prototypes) {
        Set<Set<String>> out = new HashSet<>(); prototypes.forEach(p -> out.add(p.signals().keySet())); return out;
    }

    @Test public void sharedAccessPointsRetainIndependentWifiFloorModesWithoutBle() {
        List<SmartEngine.Sample> rows = new ArrayList<>();
        for (int i=0;i<4;i++) {
            Map<String,Integer> values = new HashMap<>(floor(i<2 ? "floor-1" : "floor-2"));
            values.put("s:company-network",1); values.put("t:shared-cell",-70);
            rows.add(row("A",values,i));
        }
        assertTrue(SceneFingerprint.sameContext(rows.get(0).signals(),rows.get(2).signals()));
        var expected = Set.of(floor("floor-1").keySet(),floor("floor-2").keySet());
        assertEquals(expected,cores(SceneFingerprint.prototypes(rows)));
        SceneMemory memory = new SceneMemory(); memory.absorb(rows);
        assertEquals(2,memory.entries("A",NOW).size());
        for (var saved : memory.entries("A",NOW)) {
            assertEquals(2,saved.prototype().visits()); assertEquals(2,saved.prototype().measurements());
            assertTrue(saved.prototype().signals().keySet().stream().allMatch(key -> key.startsWith("w:")));
        }
        var snapshot = memory.snapshot(); Collections.reverse(rows); memory.absorb(rows);
        assertEquals("reordering cannot change retained domains or create observations",snapshot,memory.snapshot());
    }

    @Test public void rareWifiModeSurvivesRawPressureRestoreAndWarmRetrieval() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",floor("rare"),0); add(engine,"A",floor("rare"),1);
        String id = entry(engine,"A","rare").id();
        for (int i=2;i<40;i++) add(engine,"A",floor("frequent"),i);
        assertEquals(24,engine.samples.size());
        assertFalse(engine.samples.stream().anyMatch(s -> s.signals().containsKey("w:rare")));
        assertEquals(id,entry(engine,"A","rare").id());
        SmartEngine restored = new SmartEngine(); assertTrue(restored.sceneMemory.restore(engine.sceneMemory.snapshot()));
        restored.rebuildSceneMemory();
        Map<String,Integer> current = new HashMap<>(floor("rare")); current.put("w:frequent",-95);
        for (var state : List.of(engine,restored)) for (int repeat=0;repeat<2;repeat++) {
            var result = evaluate(state,current,false);
            assertEquals("A",result.decision().aid()); assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
            assertEquals(id,result.candidates().stream().filter(c -> c.aid().equals("A")).findFirst().orElseThrow().sceneId());
        }
        assertEquals(engine.sceneMemory.snapshot(),restored.sceneMemory.snapshot());
    }

    @Test public void incompleteWifiScanCannotDiscardTheOtherCardsLocalBssid() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) { add(engine,"A",floor("office"),i); add(engine,"B",floor("parking"),i+2); }
        var incomplete = evaluate(engine,floor("office"),false);
        assertFalse(incomplete.decision().change()); assertEquals("C",incomplete.decision().aid());
        assertTrue(incomplete.radioCounterexamples().get("A").contains("B"));
        var complete = evaluate(engine,floor("office"),true);
        assertEquals("A",complete.decision().aid()); assertEquals(SmartEngine.Readiness.SCENE,complete.decision().readiness());
    }

    @Test public void capsuleOnlyRivalPreventsWeakTrialAndPresenceRefreshAfterPartialScan() {
        SmartEngine engine = new SmartEngine(); Map<String,Integer> here = Map.of("w:shared",-50);
        var trial = EvidenceFixtures.source("trial",here,EvidenceIdentity.Origin.ASSOCIATION);
        engine.learn("A",frame(here,false),WALL,true,false,false,trial);
        Map<String,Integer> rival = Map.of("w:shared",-50,"w:rival-1",-50,"w:rival-2",-50);
        SceneMemory memory = new SceneMemory(); memory.absorb(List.of(row("B",rival,1),row("B",rival,2)));
        assertTrue(engine.sceneMemory.restore(memory.snapshot()));
        assertTrue(engine.samples.stream().noneMatch(s -> s.aid().equals("B")));
        var incomplete = evaluate(engine,here,false);
        assertTrue(incomplete.candidates().stream().noneMatch(SmartEngine.CandidateEvidence::evidenceQualified));
        assertFalse(incomplete.decision().change());
        assertEquals(0,engine.observeAssociations("A",frame(here,false),
            EvidenceFixtures.source("later",here,EvidenceIdentity.Origin.ASSOCIATION),CARDS,NOW));
        assertEquals(WALL,engine.samples.get(0).lastSeen());
        var complete = evaluate(engine,here,true);
        assertEquals("A",complete.decision().aid()); assertEquals(SmartEngine.Readiness.TRIAL,complete.decision().readiness());
        assertFalse(MemoryPolicy.established(engine.samples.get(0)));
        assertEquals(memory.snapshot(),engine.sceneMemory.snapshot());
    }

    @Test public void freshBlePacketsCannotReplaceTheSecondRealWifiAcquisition() {
        List<SmartEngine.Sample> rows = new ArrayList<>();
        for (int i=0;i<6;i++) {
            Map<String,Integer> values = Map.of("w:floor",-45,"b:shared",-55);
            var identity = new EvidenceIdentity("contact:"+i,"visit:"+i,"packet:"+i,"",EvidenceIdentity.Origin.PASSIVE,
                Map.of("w:floor",i==1 ? "wifi-independent" : "wifi-cache","b:shared","ble:"+i));
            rows.add(new SmartEngine.Sample("A",values,9,WALL+i*1000L,false,false,true,identity));
        }
        SceneMemory memory = new SceneMemory(); memory.absorb(rows);
        var saved = memory.entries("A",NOW).get(0);
        assertEquals(Integer.valueOf(2),saved.prototype().featureMeasurements().get("w:floor"));
        assertTrue(saved.witnesses().stream().anyMatch(s -> s.identity().measurementFor("w:floor").equals("wifi-independent")));
        assertTrue(saved.witnesses().size() <= SceneMemory.MAX_WITNESSES);
    }

    @Test public void cachedBssidOrOneVisitDoesNotCreateAnotherMatureFloor() {
        for (boolean sameMeasurement : List.of(true,false)) {
            List<SmartEngine.Sample> rows = new ArrayList<>(List.of(row("A",floor("known"),0),row("A",floor("known"),1)));
            for (int i=2;i<4;i++) {
                var values = floor("candidate"); var original = row("A",values,i);
                Map<String,String> measured = new HashMap<>(original.identity().featureMeasurements());
                if (sameMeasurement) measured.put("w:candidate","same-cached-bssid");
                var identity = new EvidenceIdentity("candidate:"+i,sameMeasurement ? "visit:"+i : "one-visit",
                    "packet:"+i,"",EvidenceIdentity.Origin.PASSIVE,measured);
                rows.add(new SmartEngine.Sample("A",values,9,WALL+i*1000L,false,false,true,identity));
            }
            SceneMemory memory = new SceneMemory(); memory.absorb(rows);
            assertTrue(memory.snapshot().entries().stream().noneMatch(e -> e.prototype().signals().containsKey("w:candidate")));
        }
    }

    @Test public void withdrawingOneWifiWitnessChangesOnlyItsSurvivingDomainIdentity() {
        Map<String,Integer> shared = new HashMap<>(floor("local")); shared.remove("w:local");
        var removed = row("A",floor("local"),0);
        var other = row("A",floor("local"),1); var missing = row("A",shared,2);
        SceneMemory memory = new SceneMemory(); memory.absorb(List.of(removed,other,missing));
        String previous = memory.entries("A",NOW).get(0).id();
        memory.revokeObservation("A",removed.identity());
        var retained = memory.entries("A",NOW).get(0);
        assertEquals(shared,retained.prototype().signals()); assertNotEquals(previous,retained.id());
        assertEquals(List.of(other,missing),retained.witnesses()); assertEquals(2,retained.prototype().visits());
    }

    @Test public void adjacentRssiGroupsCannotMoveAnExistingCapsuleAwayFromItsOriginalAnchor() {
        SmartEngine engine = new SmartEngine(); Map<String,Integer> original = Map.of("w:fixed",-40);
        add(engine,"A",original,0); add(engine,"A",Map.of("w:fixed",-46),1);
        var before = engine.sceneMemory.entries("A",NOW).get(0);
        for (int i=2;i<7;i++) add(engine,"A",Map.of("w:fixed",-40-6*i),i);
        var retained = engine.sceneMemory.entries("A",NOW).stream().filter(e -> e.id().equals(before.id())).findFirst().orElseThrow();
        assertEquals(before.witnesses().get(0),retained.witnesses().get(0));
        assertTrue(retained.witnesses().stream().allMatch(s -> SceneFingerprint.sameContext(original,s.signals())));
        assertEquals(Integer.valueOf(-43),retained.prototype().signals().get("w:fixed"));
    }

    @Test public void lateOlderRowsCannotReplaceTheFixedAnchorAndThenWalkTheScene() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",Map.of("w:fixed",-40),10); add(engine,"A",Map.of("w:fixed",-46),11);
        var original = engine.sceneMemory.entries("A",NOW).get(0);
        add(engine,"A",Map.of("w:fixed",-46),9);
        add(engine,"A",Map.of("w:fixed",-52),8);
        add(engine,"A",Map.of("w:fixed",-58),7);
        var saved = engine.sceneMemory.entries("A",NOW).stream().filter(e -> e.id().equals(original.id())).findFirst().orElseThrow();
        assertEquals(original.witnesses().get(0),saved.witnesses().get(0));
        assertTrue(saved.witnesses().stream().allMatch(s -> SceneFingerprint.sameContext(original.witnesses().get(0).signals(),s.signals())));
    }

    @Test public void ssidAndCellChangesCannotCreateLocalRadioModesOrLabels() {
        List<SmartEngine.Sample> rows = new ArrayList<>();
        for (int i=0;i<4;i++) rows.add(row("A",Map.of("w:shared",-50,"s:network-"+i,1,"t:cell-"+i,-70),i));
        var prototypes = SceneFingerprint.prototypes(rows);
        assertEquals(1,prototypes.size()); assertEquals(Map.of("w:shared",-50),prototypes.get(0).signals());
        SmartEngine engine = new SmartEngine();
        for (var sample : rows) engine.learn("A",frame(sample.signals(),false),sample.time(),false,true,true,
            sample.identity().withOrigin(EvidenceIdentity.Origin.MODEL));
        assertTrue(engine.samples.isEmpty()); assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
    }
}
