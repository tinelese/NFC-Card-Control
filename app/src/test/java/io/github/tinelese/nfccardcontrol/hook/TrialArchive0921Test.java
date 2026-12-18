package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Restored trial samples must prove radio age from their own immutable acquisition. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class TrialArchive0921Test {
    private static final long WALL = 2_000_000_000_000L, AT = 400_000L;
    private static final Map<String,Integer> WIFI = Map.of("w:one",-50,"w:two",-55);
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A","first",true,""),new SmartEngine.Card("B","second",true,""));

    private static EvidenceIdentity source(String id,Map<String,Integer> values,EvidenceIdentity.Origin origin) {
        Map<String,String> measured = new TreeMap<>();
        values.keySet().forEach(key -> measured.put(key,"scan:"+id+":"+key));
        return new EvidenceIdentity("contact:"+id,"visit:"+id,"packet:"+id,"episode:"+id,origin,measured);
    }
    private static SmartEngine.Frame frame(Map<String,Integer> values,long at,long age) {
        Map<String,Long> times = new TreeMap<>();
        if (age >= 0) values.keySet().forEach(key -> times.put(key,at-age));
        return new SmartEngine.Frame(values,Set.of(),at,10,times);
    }
    private static SmartEngine.Sample weak(String aid,Map<String,Integer> values,EvidenceIdentity identity,long wall) {
        return new SmartEngine.Sample(aid,values,10,wall,true,false,false,identity);
    }
    private static ObservationLedger ledger(SmartEngine.Sample sample,SmartEngine.Frame captured) {
        ObservationLedger ledger = new ObservationLedger();
        ledger.record("event","A",captured,sample.time(),false,false,sample.identity());
        ledger.captureSamples(List.of(sample)); return ledger;
    }
    private static SmartEngine engine(ObservationLedger ledger) {
        return new SmartEngine(sample -> TrialHistoryProjection.positive(sample,ledger.visits));
    }
    private static SmartEngine.Decision decide(SmartEngine engine) {
        return engine.decide(CARDS,frame(WIFI,AT+1000,0),"B","",0,Map.of(),WALL+1000,AT+1000);
    }
    private static LearningPersistence.Data data(SmartEngine engine,ObservationLedger ledger) {
        return new LearningPersistence.Data(engine.samples,engine.trips,List.of(),ledger.visits,0,1,null,
            engine.sceneMemory.snapshot());
    }

    @Test public void oldAndUnknownRadioClocksNeverRecallButRawArchiveSurvivesCodec() throws Exception {
        for (var origin : List.of(EvidenceIdentity.Origin.ASSOCIATION,EvidenceIdentity.Origin.PASSIVE)) {
            var identity = source("archived",WIFI,origin);
            var original = weak("A",WIFI,identity,WALL);
            for (long age : new long[]{32600,-1,10001,10000}) {
                var captured = frame(WIFI,AT,age); var ledger = ledger(original,captured); var engine = engine(ledger);
                engine.samples.add(original);
                var before = data(engine,ledger);
                var decoded = LearningPersistence.readDetailed(LearningPersistence.write(before));
                assertEquals(0,decoded.rejectedRows()); assertEquals(before,decoded.data());
                ledger.visits.clear(); ledger.visits.addAll(decoded.data().visits());
                engine.samples.clear(); engine.samples.addAll(decoded.data().samples());
                var result = decide(engine);
                assertEquals("age="+age,age==10000,result.readiness()==SmartEngine.Readiness.TRIAL);
                assertEquals(before,data(engine,ledger));
            }
            // New subset decisions do not rewrite either the old full sample or Visit.
            var mixed = new SmartEngine.Frame(WIFI,Set.of(),AT,10,Map.of("w:one",AT-32600,"w:two",AT-20));
            var ledger = ledger(original,mixed);
            var projection = TrialHistoryProjection.positive(original,ledger.visits);
            assertNotNull(projection); assertEquals(Map.of("w:two",-55),projection.signals());
            assertEquals(Map.of("w:two",identity.measurementFor("w:two")),projection.identity().featureMeasurements());
            assertEquals(WIFI,original.signals()); assertEquals(mixed,ledger.visits.get(0).learningFrame());
            assertEquals(List.of(original),ledger.visits.get(0).samples());
        }
    }

    @Test public void missingArchiveAndOldOrUnknownRivalsStayHardNegatives() {
        var good = weak("A",WIFI,source("good",WIFI,EvidenceIdentity.Origin.ASSOCIATION),WALL);
        for (long age : new long[]{32600,-1,0}) {
            var ledger = ledger(good,frame(WIFI,AT,0)); var engine = engine(ledger); engine.samples.add(good);
            var rival = weak("B",WIFI,source("rival",WIFI,EvidenceIdentity.Origin.ASSOCIATION),WALL);
            engine.samples.add(rival);
            if (age != 0) ledger.record("rival","B",frame(WIFI,AT,age),WALL,false,false,rival.identity());
            assertNull(TrialHistoryProjection.positive(rival,ledger.visits));
            var matches = ContinuationLearning.assess(CARDS,engine.samples,frame(WIFI,AT+1000,0),WALL+1000,AT+1000,
                sample -> TrialHistoryProjection.positive(sample,ledger.visits));
            assertEquals(Set.of("B"),matches.get("A").rivals()); assertFalse(matches.containsKey("B"));
            assertFalse(decide(engine).change()); assertEquals(List.of(good,rival),engine.samples);
        }
    }

    @Test public void archiveBindingRejectsChangedAcquisitionSourceValuesAndAmbiguousOwnership() {
        var identity = source("original",WIFI,EvidenceIdentity.Origin.ASSOCIATION);
        var sample = weak("A",WIFI,identity,WALL); var ledger = ledger(sample,frame(WIFI,AT,0));
        assertEquals(sample,TrialHistoryProjection.positive(sample,ledger.visits));
        List<SmartEngine.Sample> mismatches = new ArrayList<>();
        mismatches.add(weak("B",WIFI,identity,WALL)); mismatches.add(weak("A",WIFI,identity,WALL+1));
        mismatches.add(weak("A",Map.of("w:one",-51,"w:two",-55),identity,WALL));
        mismatches.add(weak("A",WIFI,identity.withMeasurements(Map.of("w:one","other","w:two",identity.measurementFor("w:two"))),WALL));
        mismatches.add(weak("A",WIFI,identity.withOrigin(EvidenceIdentity.Origin.PASSIVE),WALL));
        mismatches.add(weak("A",WIFI,identity.withReaderReference("unrelated-parent"),WALL));
        for (int changed = 0; changed < 4; changed++) {
            var changedIdentity = new EvidenceIdentity(changed==0?"other":identity.contactId(),
                changed==1?"other":identity.visitId(),changed==2?"other":identity.measurementId(),
                changed==3?"other":identity.selectionEpisodeId(),identity.origin(),identity.featureMeasurements());
            mismatches.add(weak("A",WIFI,changedIdentity,WALL));
        }
        for (var changed : mismatches) assertNull(TrialHistoryProjection.positive(changed,ledger.visits));
        var original = ledger.visits.get(0); ledger.visits.add(original);
        assertNull(TrialHistoryProjection.positive(sample,ledger.visits)); ledger.visits.remove(1);
        ledger.revoke(original.recordId(),original.revision(),"withdrawn",WALL+1);
        assertNull(TrialHistoryProjection.positive(sample,ledger.visits));
        assertEquals(WIFI,sample.signals()); assertEquals(frame(WIFI,AT,0),original.learningFrame());
    }

    @Test public void postHciContactUsesItsOwnLearningFrameIdentityAndWall() {
        var hciIdentity = source("stage",WIFI,EvidenceIdentity.Origin.ASSOCIATION);
        var contactIdentity = new EvidenceIdentity(hciIdentity.contactId(),hciIdentity.visitId(),"contact-packet",
            hciIdentity.selectionEpisodeId(),hciIdentity.origin(),Map.of("w:one","contact-one","w:two","contact-two"));
        var hci = frame(WIFI,AT,32600); var contactFrame = frame(WIFI,AT+200,10);
        var contact = new ContactEvidence(AT-100,AT,WALL+200,"collector",AT+300,
            Map.of("w:one",AT+220,"w:two",AT+220),contactFrame,contactIdentity,Map.of(),true,0);
        var ledger = new ObservationLedger();
        ledger.record("stage","A",hci,WALL,false,false,hciIdentity,Map.of(),contact,0);
        var sample = weak("A",WIFI,contactIdentity,WALL+200);
        assertEquals(sample,TrialHistoryProjection.positive(sample,ledger.visits));
        assertNull(TrialHistoryProjection.positive(weak("A",WIFI,hciIdentity,WALL),ledger.visits));
        assertEquals(hci,ledger.visits.get(0).frame()); assertEquals(contact,ledger.visits.get(0).contactEvidence());
    }

    @Test public void presenceRefreshUsesTheSameOriginalAgeGateForEachSample() {
        var fresh = weak("A",WIFI,source("fresh",WIFI,EvidenceIdentity.Origin.ASSOCIATION),WALL);
        var stale = weak("A",WIFI,source("old",WIFI,EvidenceIdentity.Origin.ASSOCIATION),WALL);
        var ledger = ledger(fresh,frame(WIFI,AT,0));
        ledger.record("old","A",frame(WIFI,AT,32600),WALL,false,false,stale.identity());
        var engine = engine(ledger); engine.samples.addAll(List.of(fresh,stale));
        var receipt = source("new-contact",WIFI,EvidenceIdentity.Origin.ASSOCIATION);
        assertEquals(1,engine.observeAssociations("A",frame(WIFI,AT+1000,0),receipt,CARDS,WALL+1000));
        assertEquals(WALL+1000,engine.samples.get(0).lastSeen()); assertEquals(stale,engine.samples.get(1));
        assertEquals(fresh.time(),engine.samples.get(0).time());
        assertEquals(fresh.identity(),engine.samples.get(0).identity());
        assertEquals(0,engine.observeAssociations("A",frame(WIFI,AT+2000,32600),receipt,CARDS,WALL+2000));
        var incomplete = receipt.withMeasurements(Map.of("w:one",receipt.measurementFor("w:one")));
        assertEquals(0,engine.observeAssociations("A",frame(WIFI,AT+2000,0),incomplete,CARDS,WALL+2000));
    }

    @Test public void independentMatureClassificationDoesNotRequireTheTrialArchive() {
        var strict = engine(new ObservationLedger()); var baseline = new SmartEngine();
        for (int i=0;i<3;i++) {
            var identity = source("mature:"+i,WIFI,EvidenceIdentity.Origin.PASSIVE);
            var captured = frame(WIFI,AT+i,32600);
            strict.learn("A",captured,WALL+i,false,false,true,identity);
            baseline.learn("A",captured,WALL+i,false,false,true,identity);
        }
        var expected = decide(baseline); var actual = decide(strict);
        assertTrue(expected.reason(),expected.change()); assertEquals("A",expected.aid());
        assertEquals(SmartEngine.Readiness.SCENE,expected.readiness()); assertEquals(expected,actual);
        assertEquals(baseline.samples,strict.samples); assertEquals(3,strict.samples.size());
    }
}
