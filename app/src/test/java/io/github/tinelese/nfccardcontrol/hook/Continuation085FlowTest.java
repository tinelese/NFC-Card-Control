package io.github.tinelese.nfccardcontrol.hook;

import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Continuation085FlowTest {
    private final Review060RegressionTest f=new Review060RegressionTest();
    private long wallOffset;
    private long wall() { return wallOffset+SystemClock.elapsedRealtime(); }
    @Before public void setup() throws Exception { f.setup(); wallOffset=System.currentTimeMillis()-SystemClock.elapsedRealtime();
        set(f.smart,"wallClock",(java.util.function.LongSupplier)this::wall); }
    @After public void cleanup() { f.cleanup(); }
    private SmartEngine engine() throws Exception { return (SmartEngine)get(f.smart,"engine"); }
    private void inheritedContact(EvidenceIdentity.Origin origin) throws Exception {
        f.waitMs(25000);
        long now=SystemClock.elapsedRealtime();
        var frame=new SmartEngine.Frame(Map.of("w:one",-48,"w:two",-54),Set.of(),now,9,Map.of("w:one",now,"w:two",now));
        VisitTracker visits=new VisitTracker("boot:085"); visits.begin("previous-contact",Review060RegressionTest.A,frame,now-20000,wall()-20000,false);
        visits.selected(Review060RegressionTest.A,"earlier-selection",origin,now-20000,wall()-20000);
        visits.off(now-19000,wall()-19000);
        visits.begin("current-contact",Review060RegressionTest.A,frame,now,wall(),false);
        assertTrue(visits.allowsContinuation());
        set(f.smart,"visits",visits); set(f.smart,"tapInitialAid",Review060RegressionTest.A);
        set(f.smart,"tapStarted",now); set(f.smart,"explorerTap",get(f.smart,"tapSerial"));
        set(f.smart,"frame",frame); set(f.smart,"tapFrame",frame); set(f.smart,"tapFrameAt",now);
        set(f.smart,"tapFeatureMeasurements",Map.of("w:one","scan:1","w:two","scan:2"));
        set(f.smart,"tapMeasurement","scan");
    }
    @Test public void laterUnassistedContactPersistsItsSourceWithoutCreatingAnotherTrial() throws Exception {
        inheritedContact(EvidenceIdentity.Origin.EXPLORATION); f.smart.swipe(Review060RegressionTest.A); f.idle(); f.settleSmart();
        assertTrue(engine().samples.isEmpty());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION,((VisitTracker)get(f.smart,"visits")).origin());
        Method save=SmartCoordinator.class.getDeclaredMethod("save"); save.setAccessible(true); save.invoke(f.smart);
        var data=LearningPersistence.readDetailed(f.context.getSharedPreferences("audit060_model",0).getString("model",""));
        assertEquals(0,data.rejectedRows()); assertTrue(data.data().samples().isEmpty());
        assertTrue(data.data().visits().stream().anyMatch(v -> v.identity().origin() == EvidenceIdentity.Origin.EXPLORATION));
    }
    @Test public void inheritedModelContactIsArchivedWithoutCreatingANewAssociation() throws Exception {
        inheritedContact(EvidenceIdentity.Origin.MODEL); f.smart.swipe(Review060RegressionTest.A); f.idle(); f.settleSmart();
        assertTrue(engine().samples.isEmpty());
        var ledger = (ObservationLedger)get(f.smart,"observations");
        assertTrue(ledger.visits.stream().anyMatch(v -> v.identity().origin() == EvidenceIdentity.Origin.MODEL));
    }
    @Test public void currentModelExecutionCannotCreateIndependentTraining() throws Exception {
        inheritedContact(EvidenceIdentity.Origin.EXPLORATION);
        ((VisitTracker)get(f.smart,"visits")).selected(Review060RegressionTest.A,"current-model-execution",
            EvidenceIdentity.Origin.MODEL,SystemClock.elapsedRealtime(),wall());
        set(f.smart,"tapWasPredicted",true); set(f.smart,"tapSubmittedAid",Review060RegressionTest.A);
        f.smart.swipe(Review060RegressionTest.A); f.idle(); f.settleSmart(); assertTrue(engine().samples.isEmpty());
    }
    @Test public void currentExplorationIsNotRelabelledAsAnUnassistedContact() throws Exception {
        inheritedContact(EvidenceIdentity.Origin.EXPLORATION); set(f.smart,"tapWasExplored",true); set(f.smart,"tapWasPredicted",true);
        f.smart.swipe(Review060RegressionTest.A); f.idle(); f.settleSmart(); assertTrue(engine().samples.isEmpty());
    }
    @Test public void actualExplorationWithTargetHciCreatesFirstAssociationWithoutMatureSupport() throws Exception {
        inheritedContact(EvidenceIdentity.Origin.EXPLORATION);
        set(f.smart,"tapWasExplored",true); set(f.smart,"tapWasPredicted",true);
        set(f.smart,"tapSubmittedAid",Review060RegressionTest.A);
        f.smart.swipe(Review060RegressionTest.A); f.idle(); f.settleSmart();
        assertEquals(1,engine().samples.size()); assertEquals(EvidenceIdentity.Origin.ASSOCIATION,engine().samples.get(0).identity().origin());
        assertFalse(engine().samples.get(0).settled()); assertEquals(EvidenceIdentity.Origin.EXPLORATION,((VisitTracker)get(f.smart,"visits")).origin());
    }
    @Test public void aNewPreparationInvalidatesUnassistedEligibilityBeforeItsFirstContact() throws Exception {
        inheritedContact(EvidenceIdentity.Origin.MODEL);
        ((VisitTracker)get(f.smart,"visits")).selected(Review060RegressionTest.A,"just-prepared",EvidenceIdentity.Origin.MODEL,
            SystemClock.elapsedRealtime(),wall());
        f.smart.swipe(Review060RegressionTest.A); f.idle(); f.settleSmart(); assertTrue(engine().samples.isEmpty());
    }
    @Test public void completedContactEligibilitySurvivesSourceCheckpointAndModelRecovery() throws Exception {
        inheritedContact(EvidenceIdentity.Origin.EXPLORATION);
        f.smart.swipe(Review060RegressionTest.A); f.idle(); f.settleSmart();
        var prefs=f.context.getSharedPreferences("audit060_model",0);
        VisitTracker.State saved=SelectionSourceStore.load(prefs).state(); assertNotNull(saved); assertFalse(saved.selectionSinceOff());
        var model=LearningPersistence.read(prefs.getString("model","")); assertFalse(model.tracker().selectionSinceOff());
        long now=SystemClock.elapsedRealtime(), wall=wall();
        VisitTracker restored=new VisitTracker("boot:085"); assertTrue(restored.restore(saved,now,wall));
        f.waitMs(20000); now=SystemClock.elapsedRealtime();
        restored.begin("next-after-recovery",Review060RegressionTest.A,new SmartEngine.Frame(Map.of("w:one",-48),Set.of(),now,9),now,wall(),false);
        assertTrue(restored.allowsContinuation());
        restored.selected(Review060RegressionTest.A,"next-preparation",EvidenceIdentity.Origin.MODEL,now,wall());
        assertTrue(SelectionSourceStore.save(prefs,restored.snapshot())); assertTrue(SelectionSourceStore.load(prefs).state().selectionSinceOff());
    }
}
