package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Later source labels may improve authority, never relocate a frozen acquisition. */
public class AcquisitionVoteIntegrityTest {
    private static EvidenceIdentity id(String contact,String visit,String measurement,String episode,EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact,visit,measurement,episode,origin,Map.of("w:site","scan:"+measurement));
    }
    private static SmartEngine.Sample sample(EvidenceIdentity identity,long at,int level) {
        return new SmartEngine.Sample("A",Map.of("w:site",level),9,at,false,false,true,identity,at+100);
    }
    private static DailyLearning.Observation observation(SmartEngine.Sample sample) {
        return new DailyLearning.Observation(sample.aid(),new SmartEngine.Frame(sample.signals(),Set.of(),sample.time(),sample.hour()),
            sample.time(),sample.settled(),sample.identity());
    }
    private static List<SmartEngine.Sample> inputs() {
        return List.of(sample(id("c1","v1","m1","e1",EvidenceIdentity.Origin.PASSIVE),1000,-50),
            sample(id("c1","v2","m1","e2",EvidenceIdentity.Origin.NATIVE_RESULT),2000,-80),
            sample(id("c2","v1","m2","",EvidenceIdentity.Origin.MANUAL),3000,-51));
    }
    @Test public void measurementMergeKeepsOriginalVisitAndEpisode() {
        var merged=LearningMemory.independentMeasurements(inputs().subList(0,2)).get(0);
        assertEquals("v1",merged.identity().visitId()); assertEquals("e1",merged.identity().selectionEpisodeId());
        assertEquals(1000,merged.time()); assertEquals(Map.of("w:site",-50),merged.signals());
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT,merged.identity().origin());
        assertEquals(2100,merged.lastSeen());
    }
    @Test public void visitMergeCannotCountOneOriginalVisitTwiceAfterAnUpgrade() {
        var visits=LearningMemory.independent(inputs());
        assertEquals(1,visits.size()); assertEquals("v1",visits.get(0).identity().visitId());
        assertEquals(1000,visits.get(0).time()); assertEquals(Map.of("w:site",-50),visits.get(0).signals());
    }
    @Test public void dailyLearningCountsTheResolvedVisitRatherThanTheLaterLabelVisit() {
        var rows=DailyLearning.independent(inputs().stream().map(AcquisitionVoteIntegrityTest::observation).toList());
        assertEquals(1,rows.size()); assertEquals("v1",rows.get(0).identity().visitId());
        assertEquals(1000,rows.get(0).wall());
    }
    @Test public void reversedDeliveryPreservesTheSameOriginalAcquisition() {
        List<SmartEngine.Sample> reversed=new ArrayList<>(inputs());Collections.reverse(reversed);
        assertEquals(1,LearningMemory.independent(reversed).size());
        assertEquals(1000,LearningMemory.independent(reversed).get(0).time());
        assertEquals(1,DailyLearning.independent(reversed.stream().map(AcquisitionVoteIntegrityTest::observation).toList()).size());
        assertEquals("e1",LearningMemory.independentMeasurements(reversed).stream()
            .filter(s->s.identity().contactId().equals("c1")).findFirst().orElseThrow().identity().selectionEpisodeId());
    }
    @Test public void distinctOriginalVisitsStillHaveTwoVotes() {
        var first=inputs().get(0); var other=sample(id("c2","v3","m2","",EvidenceIdentity.Origin.MANUAL),3000,-51);
        assertEquals(2,LearningMemory.independent(List.of(first,other)).size());
        assertEquals(2,DailyLearning.independent(List.of(observation(first),observation(other))).size());
    }
    @Test public void differentMeasurementsKeepTheirOwnCutoffs() {
        var first=inputs().get(0); var other=sample(id("c1","v1","m2","e1",EvidenceIdentity.Origin.NATIVE_RESULT),2000,-80);
        var measured=LearningMemory.independentMeasurements(List.of(first,other));
        assertEquals(2,measured.size());assertEquals(-80,(int)measured.get(1).signals().get("w:site"));
    }
    @Test public void cachedMeasurementAcrossContactsDoesNotMergeTheirFlagsOrPresence() {
        var first=sample(id("c1","v1","m1","",EvidenceIdentity.Origin.NATIVE_RESULT),1000,-50);
        var later=new SmartEngine.Sample("A",Map.of("w:site",-50),9,2000,false,true,true,
            id("c2","v2","m1","",EvidenceIdentity.Origin.MANUAL),9000);
        var kept=LearningMemory.independentMeasurements(List.of(first,later)).get(0);
        assertEquals(first,kept);
    }
    @Test public void selfPredictionCannotBecomeAnIndependentLabel() {
        var first=inputs().get(0);
        var model=sample(id("c1","v2","m1","e2",EvidenceIdentity.Origin.MODEL),2000,-80);
        assertEquals(List.of(first),LearningMemory.independentMeasurements(List.of(first,model)));
        assertEquals(List.of(observation(first)),DailyLearning.independent(List.of(observation(first),observation(model))));
    }
}
