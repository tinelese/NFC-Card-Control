package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class EvidenceBoundary088Test {
    @Test public void missingSourceCannotBecomeAnEstablishedSample() {
        SmartEngine engine = new SmartEngine();
        var frame = new SmartEngine.Frame(Map.of("w:actual", -50), Set.of(), 1000, 9);
        engine.learn("A", frame, 10000, false, true, true, null);
        assertTrue(engine.samples.isEmpty());
    }
    @Test public void aggregateMeasurementCannotInventPerFeatureAcquisitions() {
        var identity = new EvidenceIdentity("contact", "visit", "packet", "", EvidenceIdentity.Origin.PASSIVE);
        assertEquals("", identity.measurementFor("w:unknown"));
    }
    @Test public void legacySourceAndUnscopedCorrectionCannotCreateOrEraseLabels() {
        var old = new SmartEngine.Sample("A",Map.of("w:actual",-50),9,10000,false,true,true,EvidenceIdentity.unknown());
        assertFalse(MemoryPolicy.established(old));assertTrue(LearningMemory.independent(List.of(old)).isEmpty());
        SmartEngine engine=new SmartEngine();
        var id=EvidenceFixtures.source("current",old.signals(),EvidenceIdentity.Origin.MANUAL);
        var frame=new SmartEngine.Frame(old.signals(),Set.of(),1000,9);
        engine.learn("A",frame,10000,true,true,true,id);
        engine.correctRecent("A",frame,11000,null);assertEquals(1,engine.samples.size());
        engine.correctRecent("A",frame,11000,id);assertTrue(engine.samples.isEmpty());
    }
    @Test public void correctionRetractsOnlyTripsFromTheActualTargetContact() {
        SmartEngine engine=new SmartEngine();var frame=new SmartEngine.Frame(Map.of("w:actual",-50),Set.of(),1000,9);
        engine.transition("B","A",frame,10000,8000,true,
            EvidenceFixtures.source("source-rejected",frame.signals(),EvidenceIdentity.Origin.PASSIVE),
            EvidenceFixtures.source("rejected",frame.signals(),EvidenceIdentity.Origin.PASSIVE));
        engine.transition("B","A",frame,10001,8000,true,
            EvidenceFixtures.source("source-independent",frame.signals(),EvidenceIdentity.Origin.PASSIVE),
            EvidenceFixtures.source("independent",frame.signals(),EvidenceIdentity.Origin.PASSIVE));
        engine.correctRecent("A",frame,11000,EvidenceFixtures.source("rejected",frame.signals(),EvidenceIdentity.Origin.PASSIVE));
        assertEquals(1,engine.trips.size());assertEquals("independent",engine.trips.get(0).targetContact());
        engine.remapSignals(Map.of("w:actual","w:renamed"));
        assertEquals("independent",engine.trips.get(0).targetContact());
    }
}
