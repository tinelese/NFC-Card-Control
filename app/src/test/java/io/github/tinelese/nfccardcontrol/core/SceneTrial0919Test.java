package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Focused regression cases for provisional scene matching; all radio identities are synthetic. */
public class SceneTrial0919Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "first", true, ""), new SmartEngine.Card("B", "second", true, ""));
    private static final Map<String,Integer> WIFI = Map.of("w:one", -48, "w:two", -54);

    private static SmartEngine.Frame frame(Map<String,Integer> values,long at) {
        Map<String,Long> times = new HashMap<>();
        values.keySet().forEach(key -> times.put(key,at));
        return new SmartEngine.Frame(values,Set.of(),at,9,times);
    }
    private static void association(SmartEngine engine,String aid,String contact,Map<String,Integer> values,long at) {
        engine.learn(aid,frame(values,at),WALL+at,true,false,false,
            EvidenceFixtures.source(contact,values,EvidenceIdentity.Origin.ASSOCIATION));
    }
    private static SmartEngine.Decision decide(SmartEngine engine,SmartEngine.Frame current,long now) {
        return engine.decide(CARDS,current,"B","",0,Map.of(),WALL+now,now);
    }
    private static void assertTrial(SmartEngine.Decision decision) {
        assertEquals("A",decision.aid());
        assertTrue(decision.change());
        assertEquals(SmartEngine.Readiness.TRIAL,decision.readiness());
    }
    private static void assertHeld(SmartEngine.Decision decision) {
        assertFalse(decision.reason(),decision.change());
        assertNotEquals(SmartEngine.Readiness.TRIAL,decision.readiness());
    }

    @Test public void twoSavedApsRemainUsableWhenThirtyUnrelatedApsAppear() {
        SmartEngine engine = new SmartEngine();
        association(engine,"A","first",WIFI,1000);
        Map<String,Integer> observed = new HashMap<>(WIFI);
        for (int i=0;i<30;i++) observed.put("w:extra:"+i,-50);
        SmartEngine.Frame current = frame(observed,2000);
        assertTrial(decide(engine,current,2000));
        var match = ContinuationLearning.assess(CARDS,engine.samples,current,WALL+2000,2000).get("A");
        assertEquals(1,match.similarity(),1e-9);
        assertEquals(2,match.wifiExpected());
        assertEquals(2,match.wifiShared());
        assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::established));
    }

    @Test public void oneOffBluetoothChangesDoNotEraseAnUncontestedWifiCore() {
        Map<String,Integer> saved = new HashMap<>(WIFI); saved.put("b:passer",-45);
        SmartEngine engine = new SmartEngine(); association(engine,"A","first",saved,1000);
        assertTrial(decide(engine,frame(WIFI,2000),2000));
        Map<String,Integer> changed = new HashMap<>(WIFI);
        changed.put("b:passer",-95); changed.put("b:new-passer",-45);
        assertTrial(decide(engine,frame(changed,3000),3000));
    }

    @Test public void rivalWeakSharedApCannotDisappearWhenItsLocalApIsUnscanned() {
        SmartEngine engine = new SmartEngine();
        association(engine,"A","first",Map.of("w:shared",-50),1000);
        association(engine,"B","rival",Map.of("w:shared",-80,"w:localB",-50),2000);
        SmartEngine.Frame current = frame(Map.of("w:shared",-50),3000);
        assertHeld(decide(engine,current,3000));
        assertEquals(Set.of("B"),ContinuationLearning.assess(CARDS,engine.samples,current,WALL+3000,3000).get("A").rivals());
    }

    @Test public void historicalBluetoothBridgeRetainsAMatureBleOnlyRivalDuringMissingScan() {
        SmartEngine engine = new SmartEngine();
        association(engine,"A","wifi-site",Map.of("w:site",-50,"b:shared",-45),1000);
        Map<String,Integer> ble = Map.of("b:shared",-45);
        for (int i=0;i<3;i++) engine.learn("B",frame(ble,2000+i*1000),WALL+2000+i*1000,false,false,true,
            EvidenceFixtures.source("rival:"+i,ble,EvidenceIdentity.Origin.PASSIVE));
        SmartEngine.Frame current = frame(Map.of("w:site",-50),5000);
        assertHeld(decide(engine,current,5000));
        assertEquals(Set.of("B"),ContinuationLearning.assess(CARDS,engine.samples,current,WALL+5000,5000).get("A").rivals());
    }

    @Test public void sameSsidWithDifferentBssidDoesNotMatch() {
        SmartEngine engine = new SmartEngine();
        association(engine,"A","first",Map.of("w:old-bssid",-48,"s:common-name",-48),1000);
        assertHeld(decide(engine,frame(Map.of("w:new-bssid",-48,"s:common-name",-48),2000),2000));
    }

    @Test public void oneSharedBssidRssiDifferenceCannotExcludeAnotherCard() {
        SmartEngine engine = new SmartEngine();
        association(engine,"A","first",Map.of("w:shared",-50),1000);
        association(engine,"B","rival",Map.of("w:shared",-70),2000);
        assertHeld(decide(engine,frame(Map.of("w:shared",-50),3000),3000));
    }

    @Test public void independentlyRepeatedBluetoothStillVetoesMeasuredContradiction() {
        Map<String,Integer> saved = new HashMap<>(WIFI); saved.put("b:stable",-45);
        SmartEngine engine = new SmartEngine();
        association(engine,"A","first",saved,1000);
        association(engine,"A","independent",saved,2000);
        Map<String,Integer> observed = new HashMap<>(WIFI); observed.put("b:stable",-70);
        assertHeld(decide(engine,frame(observed,3000),3000));
    }

    @Test public void twentySecondOldWifiIsNotRenewedByNewBluetoothOrAnOldFrameClock() {
        SmartEngine engine = new SmartEngine(); association(engine,"A","first",WIFI,1000);
        Map<String,Integer> observed = new HashMap<>(WIFI); observed.put("b:new",-45);
        SmartEngine.Frame current = new SmartEngine.Frame(observed,Set.of(),1000,9,
            Map.of("w:one",1000L,"w:two",1000L,"b:new",21000L));
        assertHeld(decide(engine,current,21000));
    }

    @Test public void trialFreshnessIncludesTenSecondsAndRejectsTheNextMillisecond() {
        SmartEngine engine = new SmartEngine(); association(engine,"A","first",WIFI,1000);
        SmartEngine.Frame unchanged = frame(WIFI,1000);
        assertTrial(decide(engine,unchanged,11000));
        assertHeld(decide(engine,unchanged,11001));
    }

    @Test public void modelRowsCannotAcquireTrialAuthorityEvenWithMatchingRadios() {
        SmartEngine engine = new SmartEngine();
        var source = EvidenceFixtures.source("model",WIFI,EvidenceIdentity.Origin.MODEL);
        engine.learn("A",frame(WIFI,1000),WALL+1000,false,true,true,source);
        assertTrue(engine.samples.isEmpty());
        // Also cover a restored/raw row: public history cannot bypass source eligibility.
        engine.samples.add(new SmartEngine.Sample("A",WIFI,9,WALL+1000,true,false,false,source));
        assertHeld(decide(engine,frame(WIFI,2000),2000));
        assertTrue(ContinuationLearning.assess(CARDS,engine.samples,frame(WIFI,2000),WALL+2000,2000).isEmpty());
    }

    @Test public void capacityReclaimMustNotRemoveTheOnlyIndependentBluetoothWitness() {
        SmartEngine engine = new SmartEngine();
        Map<String,Integer> saved = new HashMap<>(WIFI); saved.put("b:stable",-45);
        association(engine,"A","first-independent",saved,1000);
        var second = EvidenceFixtures.source("second-independent",saved,EvidenceIdentity.Origin.ASSOCIATION);
        engine.learn("A",frame(saved,2000),WALL+2000,true,false,false,second);
        // A later contact reuses the second visit and acquisition, including each radio's identity.
        var repeated = new EvidenceIdentity("repeated-delivery",second.visitId(),second.measurementId(),
            second.selectionEpisodeId(),second.origin(),second.featureMeasurements());
        engine.learn("A",frame(saved,3000),WALL+3000,true,false,false,repeated);
        for (int i=0;i<21;i++) association(engine,"A","other-place:"+i,Map.of("w:other:"+i,-50),4000+i);
        assertEquals(24,engine.samples.size());
        assertHeld(decide(engine,frame(WIFI,5000),5000));
        association(engine,"A","capacity-trigger",Map.of("w:last-place",-50),6000);
        assertEquals(24,engine.samples.size());
        // Safety contract: reclamation must not turn missing stable BLE into permission.
        // The former oldest-weak FIFO removes first-independent here and violates this assertion.
        assertHeld(decide(engine,frame(WIFI,7000),7000));
    }

    @Test public void matchingValuesAndAggregateTokenDoNotMakeDifferentRadioMeasurementsRedundant() {
        var oldestValues = Map.of("w:other-place",-50);
        var oldest = new SmartEngine.Sample("A",oldestValues,9,WALL+1000,true,false,false,
            EvidenceFixtures.source("oldest",oldestValues,EvidenceIdentity.Origin.ASSOCIATION));
        var firstSource = EvidenceFixtures.source("first",WIFI,EvidenceIdentity.Origin.ASSOCIATION);
        var laterMeasurements = EvidenceFixtures.source("later",WIFI,EvidenceIdentity.Origin.ASSOCIATION);
        var sameEnvelope = new EvidenceIdentity("later",firstSource.visitId(),firstSource.measurementId(),
            firstSource.selectionEpisodeId(),firstSource.origin(),laterMeasurements.featureMeasurements());
        var first = new SmartEngine.Sample("A",WIFI,9,WALL+2000,true,false,false,firstSource);
        var later = new SmartEngine.Sample("A",WIFI,9,WALL+3000,true,false,false,sameEnvelope);
        assertEquals(oldest,LearningMemory.victim(List.of(oldest,first,later),WALL+4000));
    }

    @Test public void cachedAcquisitionInAnotherVisitCannotReplaceTheOnlyIndependentVisit() {
        SmartEngine engine = new SmartEngine();
        Map<String,Integer> saved = new HashMap<>(WIFI); saved.put("b:stable",-45);
        var first = EvidenceFixtures.source("first-visit",saved,EvidenceIdentity.Origin.ASSOCIATION);
        engine.learn("A",frame(saved,1000),WALL+1000,true,false,false,first);
        var fresh = EvidenceFixtures.source("new-scan",saved,EvidenceIdentity.Origin.ASSOCIATION);
        // A later visit first sees the cached old acquisition, then gets a new scan.
        var cached = new EvidenceIdentity("cached-contact",fresh.visitId(),first.measurementId(),
            first.selectionEpisodeId(),first.origin(),first.featureMeasurements());
        engine.learn("A",frame(saved,2000),WALL+2000,true,false,false,cached);
        engine.learn("A",frame(saved,3000),WALL+3000,true,false,false,fresh);
        for (int i=0;i<21;i++) association(engine,"A","other-visit:"+i,Map.of("w:elsewhere:"+i,-50),4000+i);
        assertEquals(24,engine.samples.size());
        assertHeld(decide(engine,frame(WIFI,5000),5000));
        association(engine,"A","reclaim-trigger",Map.of("w:last-location",-50),6000);
        assertEquals(24,engine.samples.size());
        // Keep first-visit/M1 with new-visit/M2, rather than two rows from new-visit.
        assertHeld(decide(engine,frame(WIFI,7000),7000));
    }
}
