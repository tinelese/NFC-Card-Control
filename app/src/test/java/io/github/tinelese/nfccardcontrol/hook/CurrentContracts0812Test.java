package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import io.github.tinelese.nfccardcontrol.core.SelectionCalibration.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import java.util.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Boundary rejection plus current-format round trips, also runnable against the pre-pruning source. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class CurrentContracts0812Test {
    private Context context;
    @Before public void setup(){context=RuntimeEnvironment.getApplication();}
    private JSONObject model() throws Exception {
        var sample=EvidenceFixtures.sample("A",Map.of("w:site",-50),9,System.currentTimeMillis());
        return new JSONObject(LearningPersistence.write(new LearningPersistence.Data(List.of(sample),List.of(),List.of(),List.of(),0,0)));
    }
    @Test public void missingPerSampleFlagsAreRejectedRatherThanDefaulted() throws Exception {
        for(String key:List.of("weak","directed","settled")) {
            JSONObject root=model();root.getJSONArray("s").getJSONObject(0).remove(key);
            var read=LearningPersistence.readDetailed(root.toString());assertTrue(key,read.data().samples().isEmpty());assertEquals(1,read.rejectedRows());
        }
    }
    @Test public void missingIdentityReferenceFieldCannotEnterCurrentModel() throws Exception {
        JSONObject root=model();root.getJSONArray("s").getJSONObject(0).getJSONObject("identity").remove("referenceId");
        assertTrue(LearningPersistence.readDetailed(root.toString()).data().samples().isEmpty());
    }
    @Test public void missingRootTrackerIsRejectedAndExplicitNullRoundTrips() throws Exception {
        JSONObject root=model().put("tracker",JSONObject.NULL);
        assertEquals(1,LearningPersistence.read(root.toString()).samples().size());root.remove("tracker");
        assertThrows(JSONException.class,()->LearningPersistence.read(root.toString()));
    }
    @Test public void incompleteTrackerDoesNotRecoverHistoricalDefaults() throws Exception {
        var tracker=new VisitTracker("boot");long now=SystemClock.elapsedRealtime(),wall=System.currentTimeMillis();
        tracker.begin("contact","A",new SmartEngine.Frame(Map.of(),Set.of(),now,9),now,wall,false);
        var data=new LearningPersistence.Data(List.of(),List.of(),List.of(),List.of(),0,0,tracker.snapshot(),null);
        String encoded=LearningPersistence.write(data);assertNotNull(LearningPersistence.read(encoded).tracker());
        for(String key:List.of("clock","departure","sparse","selectionSinceOff")) {
            JSONObject root=new JSONObject(encoded);root.getJSONObject("tracker").remove(key);
            assertNull(key,LearningPersistence.readDetailed(root.toString()).data().tracker());
        }
    }
    @Test public void missingCalibrationPolicyIsRejectedWithoutRewritingTheAction() throws Exception {
        var calibration=new SelectionCalibration();var features=new Features(new double[]{.5,0,0,0,0,0},1);
        long wall=System.currentTimeMillis();
        assertTrue(calibration.offer(new FrozenExample("sample","scene","visit","measurement","A",Action.hold("A"),15,
            wall,wall-1,true,List.of(new Candidate("A",features,71,true),new Candidate("B",features,70,true)))));
        String encoded=CalibrationPersistence.encode(calibration.snapshot());
        assertEquals(encoded,CalibrationPersistence.encode(CalibrationPersistence.decode(encoded)));
        JSONObject root=new JSONObject(encoded);JSONObject pending=root.getJSONArray("pending").getJSONObject(0);
        pending.remove("shadowMinimumMargin");pending.getJSONObject("example").remove("actionConstraints");
        assertThrows(JSONException.class,()->CalibrationPersistence.decode(root.toString()));
    }
    private EnvironmentProvider broker(){
        PackageInfo pkg=new PackageInfo();pkg.packageName=Contract.WALLET;pkg.applicationInfo=new ApplicationInfo();
        pkg.applicationInfo.packageName=Contract.WALLET;pkg.applicationInfo.uid=1027;
        shadowOf(context.getPackageManager()).installPackage(pkg);
        PackageInfo nfc=new PackageInfo();nfc.packageName=Contract.NFC;nfc.applicationInfo=new ApplicationInfo(pkg.applicationInfo);
        nfc.applicationInfo.packageName=Contract.NFC;shadowOf(context.getPackageManager()).installPackage(nfc);
        ShadowBinder.setCallingUid(1027);
        return Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
    }
    private Bundle execution(){
        Bundle b=new Bundle();b.putString("aid","0102030405");b.putString("id","request_current");b.putString("session","contact");
        b.putString("source","prediction");b.putString("stage","started");b.putString("epoch","wallet");
        b.putLong("sequence",1);b.putLong("at",SystemClock.elapsedRealtime());return b;
    }
    @Test public void incompleteExecutionStampCannotSetOrRevokeTheCurrentBoundary(){
        var p=broker();Bundle incomplete=execution();incomplete.remove("epoch");incomplete.remove("sequence");
        p.call("readerExecution",null,incomplete);assertFalse(p.call("readerConfig",null,null).containsKey("executionId"));
        p.call("readerExecution",null,execution());assertEquals("request_current",p.call("readerConfig",null,null).getString("executionId"));
        incomplete.putString("stage","revoked");p.call("readerExecution",null,incomplete);
        assertEquals("started",p.call("readerConfig",null,null).getString("executionStage"));
    }
    @Test public void removedPredictionEndpointCannotWriteAnExecution(){
        var p=broker();assertThrows(IllegalArgumentException.class,()->p.call("readerPrediction",null,execution()));
        assertFalse(p.call("readerConfig",null,null).containsKey("executionId"));
    }
    @Test public void unversionedJournalIsDiscardedWithoutReplayingAnything(){
        var prefs=context.getSharedPreferences("old-journal-test",0);
        prefs.edit().putString("journal","[{\"id\":\"old_request\",\"aid\":\"0102030405\",\"stage\":\"VERIFIED\",\"terminal\":true}]").commit();
        var controller=new ActivationController(prefs,new ReloadGate(),aid->{throw new AssertionError("replay");},"current");
        try{assertTrue(controller.snapshot().getParcelableArrayList("history").isEmpty());assertFalse(prefs.contains("journal"));}
        finally{controller.close();}
    }
    @Test public void nativeEventRequiresCompleteCurrentEnvelopeAndTypedScores() throws Exception {
        var valid=EnvironmentProvider.class.getDeclaredMethod("validReaderEvent",Bundle.class);valid.setAccessible(true);
        Bundle candidate=new Bundle();candidate.putString("type","CANDIDATE");candidate.putString("value","0102030405");
        candidate.putString("session","native:1");candidate.putLong("at",SystemClock.elapsedRealtime());candidate.putLong("revision",1);
        candidate.putLong("readerLearningGeneration", 0);
        candidate.putString("scene", "scene");candidate.putString("measurement","scan");candidate.putString("detail", "match");
        candidate.putBoolean("evidenceReady",false);candidate.putBoolean("requestComplete",true);
        candidate.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); candidate.putLong("requestConflictAt", -1);
        candidate.putStringArrayList("requestEligible", new java.util.ArrayList<>(List.of("0102030405")));
        candidate.putLong("requestQualifiedAt",candidate.getLong("at"));candidate.putLong("requestObservedAt",candidate.getLong("at"));candidate.putLong("requestEpoch",0);
        Bundle matches=new Bundle();matches.putInt("0102030405",98);candidate.putBundle("matches",matches);
        assertEquals(true,valid.invoke(null,candidate));
        for(String key:List.of("session","value","revision","matches","requestComplete","requestQualifiedAt","requestObservedAt","requestEpoch","requestEligible","requestConflicts","requestConflictAt","measurement","readerLearningGeneration")) {
            Bundle incomplete=new Bundle(candidate);incomplete.remove(key);assertEquals(key,false,valid.invoke(null,incomplete));
        }
        Bundle wrongGenerationType = new Bundle(candidate); wrongGenerationType.putInt("readerLearningGeneration", 0);
        assertEquals(false, valid.invoke(null, wrongGenerationType));
        Bundle negativeGeneration = new Bundle(candidate); negativeGeneration.putLong("readerLearningGeneration", -1);
        assertEquals(false, valid.invoke(null, negativeGeneration));
        matches.putString("0102030405","98");candidate.putBundle("matches",matches);assertEquals(false,valid.invoke(null,candidate));
    }
}
