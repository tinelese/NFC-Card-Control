package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Strict protocol reset and the real coordinator -> broker -> reader source path. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class ProtocolMemory084FlowTest {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final String CONTACT = "native:completed-contact";
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    public static class Broker extends Review060RegressionTest.Broker {
        static LinkedHashMap<String,Bundle> sources;
        static Bundle execution;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerVisit")) sources.put(extras.getString("contact"), new Bundle(extras));
            if (method.equals("readerExecution")) {
                execution = new Bundle();
                execution.putString("executionAid", extras.getString("aid"));
                execution.putString("executionId", extras.getString("id"));
                execution.putLong("executionAt", extras.getLong("at"));
                execution.putString("executionSource", extras.getString("source"));
                execution.putString("executionStage", extras.getString("stage"));
                execution.putString("executionSession", extras.getString("session"));
                execution.putString("executionEpoch", extras.getString("epoch"));
                execution.putLong("executionSequence", extras.getLong("sequence"));
            }
            Bundle response = super.call(method, arg, extras);
            response.putAll(execution);
            response.putParcelableArrayList("visitSources", new ArrayList<>(sources.values()));
            response.putInt("readerTrialProfiles", 3); response.putLong("readerTrialMatches", 5);
            response.putInt("readerMemorySchema", 1); response.putLong("readerDiscardedRows", 2);
            response.putString("readerStorage", "current protocol memory");
            return response;
        }
    }
    @Before public void setup() throws Exception {
        fixture.setup(); Broker.sources = new LinkedHashMap<>(); Broker.execution = new Bundle();
        var broker = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, broker);
        fixture.context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
    }
    @After public void cleanup() { fixture.cleanup(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private Object invoke(Object target, String method) throws Exception {
        Method m = target.getClass().getDeclaredMethod(method); m.setAccessible(true); return m.invoke(target);
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> rows(String name) throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(fixture.reader, name);
    }
    private List<ReaderProfileMatcher.Event> phase() {
        return List.of(new ReaderProfileMatcher.Event(103,9,1000,0x52), new ReaderProfileMatcher.Event(103,9,21000,0x16027));
    }
    private JSONObject profile(String origin) throws Exception {
        JSONArray events = new JSONArray();
        for (var e : phase()) events.put(new JSONArray().put(e.technology()).put(e.kind()).put(e.micros()).put(e.command()));
        long wall=System.currentTimeMillis();
        return new JSONObject().put("aid", A).put("events", events).put("wall", wall).put("seen",wall)
            .put("contact", CONTACT).put("origin", origin).put("settled", true).put("trialEligible", false)
            .put("id", ReaderLearningHistory.id("profiles", new ReaderProfileMatcher.Profile(A, phase(), true, wall, CONTACT, EvidenceIdentity.Origin.PASSIVE)))
            .put("status", "active").put("reason", "").put("revision", 1).put("controlId", "").put("outcome", "");
    }
    @Test public void unversionedMemoriesAreDeletedEvenWhenRowsLookValidAndNotMigrated() throws Exception {
        var prefs = fixture.context.getSharedPreferences("nfc_probe_reader_v1",0);
        String old = new JSONArray().put(profile("MANUAL")).toString();
        prefs.edit().putString("profiles",old).putString("observedProfiles",old).putString("scenes",old).putString("unrelated","keep").commit();
        invoke(fixture.reader,"load");
        assertTrue(rows("profiles").isEmpty()); assertTrue(rows("observedProfiles").isEmpty()); assertTrue(rows("scenes").isEmpty());
        assertFalse(prefs.contains("profiles")); assertFalse(prefs.contains("observedProfiles")); assertFalse(prefs.contains("scenes"));
        assertEquals("keep",prefs.getString("unrelated","")); assertEquals(ReaderRuntime.MEMORY_SCHEMA,prefs.getInt("schema",-1));
        rows("profiles").add(new ReaderProfileMatcher.Profile(A,phase(),true,System.currentTimeMillis(),"new-contact",EvidenceIdentity.Origin.MANUAL));
        invoke(fixture.reader,"save"); rows("profiles").clear(); invoke(fixture.reader,"load");
        assertEquals(1,rows("profiles").size()); assertEquals("new-contact",rows("profiles").get(0).contact());
    }
    @Test public void previousVersionedProtocolRowsAreResetRatherThanRelabeled() throws Exception {
        var prefs=fixture.context.getSharedPreferences("nfc_probe_reader_v1",0);
        prefs.edit().putInt("schema",1).putString("profiles",new JSONArray().put(profile("MANUAL")).toString()).commit();
        invoke(fixture.reader,"load"); assertTrue(rows("profiles").isEmpty());
        assertEquals(ReaderRuntime.MEMORY_SCHEMA,prefs.getInt("schema",-1));
        invoke(fixture.reader,"save"); assertEquals("[]",prefs.getString("profiles",""));
    }
    @Test public void versionedRowsRequireEveryFieldAndNeverLoadLegacySourcesOrThreeColumnEvents() throws Exception {
        var prefs = fixture.context.getSharedPreferences("nfc_probe_reader_v1",0);
        JSONArray input = new JSONArray().put(profile("PASSIVE"));
        for (String field : List.of("origin","wall","contact","trialEligible","settled","id","status","reason","revision","controlId","outcome")) {
            JSONObject row = profile("MANUAL").put("id", "missing-" + field); row.remove(field); input.put(row);
        }
        input.put(profile("LEGACY").put("id","legacy")); input.put(profile("READER_REFERENCE").put("id","reference"));
        input.put(profile("MANUAL").put("id","old-events").put("events",new JSONArray().put(new JSONArray().put(103).put(9).put(1000))));
        prefs.edit().putInt("schema",ReaderRuntime.MEMORY_SCHEMA).putString("profiles",input.toString()).commit();
        invoke(fixture.reader,"load");
        assertEquals(1,rows("profiles").size()); assertEquals(EvidenceIdentity.Origin.PASSIVE,rows("profiles").get(0).origin());
        assertEquals(1,new JSONArray(prefs.getString("profiles","")).length()); assertEquals(14L,get(fixture.reader,"discardedProtocolRows"));
    }
    @Test public void legacySourceCannotEnterMatcherEvenIfInjectedWithoutStorage() {
        assertThrows(IllegalArgumentException.class, () -> EvidenceIdentity.Origin.valueOf("LEGACY"));
    }
    private void previousTrial() throws Exception {
        long elapsed = now(), wall = System.currentTimeMillis();
        VisitTracker tracker = new VisitTracker("boot:test");
        tracker.begin(CONTACT,A,new SmartEngine.Frame(Map.of("w:one",-50),Set.of(),elapsed,9),elapsed,wall,false);
        tracker.selected(A,"old-exploration",EvidenceIdentity.Origin.EXPLORATION,elapsed,wall);
        tracker.off(elapsed,wall); set(fixture.smart,"visits",tracker);
        set(fixture.smart,"rfActive",false); set(fixture.smart,"nativeSessionKey",CONTACT); ((RfSession)get(fixture.smart,"rfSession")).finish();
        Bundle row = new Bundle(); row.putString("contact",CONTACT); row.putString("aid",A); row.putString("origin","EXPLORATION");
        row.putString("episode","old-exploration"); row.putString("epoch",(String)get(fixture.smart,"observationEpoch"));
        row.putLong("at",elapsed); row.putLong("sequence",0); Broker.sources.put(CONTACT,row);
        rows("observedProfiles").add(new ReaderProfileMatcher.Profile(A,phase(),false,wall,CONTACT,EvidenceIdentity.Origin.EXPLORATION,true));
        set(fixture.reader,"checked",-1L); assertTrue(fixture.reader.enabled());
    }
    @Test public void outsideFieldManualPreparationDoesNotRelabelPreviousContactOrRevokeItsTrial() throws Exception {
        previousTrial(); fixture.waitMs(60000); String request = "next-manual";
        fixture.smart.manualPending(B,request); fixture.smart.manualAdmission(B,request).executing();
        assertEquals("",Broker.execution.getString("executionSession"));
        assertEquals(A,Broker.sources.get(CONTACT).getString("aid"));
        assertEquals("EXPLORATION",Broker.sources.get(CONTACT).getString("origin"));
        set(fixture.reader,"checked",-1L); assertTrue(fixture.reader.enabled());
        assertTrue(rows("observedProfiles").get(0).trialEligible());
        assertEquals(B,SelectionSourceStore.load(fixture.context.getSharedPreferences("audit060_model",0)).state().selectedAid());
        assertEquals(EvidenceIdentity.Origin.MANUAL,((VisitTracker)get(fixture.smart,"visits")).origin());
        fixture.smart.controlReported(B); fixture.idle();
        assertEquals(A,Broker.sources.get(CONTACT).getString("aid"));
        assertTrue(ReaderProfileMatcher.trialAvailable(rows("observedProfiles").get(0),System.currentTimeMillis()));
    }
    @Test public void inFieldManualExecutionStillPublishesCurrentContactAndRevocationRestoresIt() throws Exception {
        previousTrial(); set(fixture.smart,"rfActive",true);
        String request = "current-manual"; fixture.smart.manualPending(B,request);
        var admission = fixture.smart.manualAdmission(B,request); admission.executing();
        assertEquals(CONTACT,Broker.execution.getString("executionSession"));
        assertEquals(B,Broker.sources.get(CONTACT).getString("aid")); assertEquals("MANUAL",Broker.sources.get(CONTACT).getString("origin"));
        set(fixture.smart,"rfActive",false); admission.revoked();
        assertEquals(A,Broker.sources.get(CONTACT).getString("aid")); assertEquals("EXPLORATION",Broker.sources.get(CONTACT).getString("origin"));
    }
    @Test public void outsideFieldNativePageManualSelectionDoesNotReusePreviousExecutionContact() throws Exception {
        previousTrial(); fixture.waitMs(60000);
        fixture.smart.manual(B); fixture.idle();
        assertEquals("",Broker.execution.getString("executionSession"));
        assertEquals(A,Broker.sources.get(CONTACT).getString("aid"));
        set(fixture.reader,"checked",-1L); assertTrue(fixture.reader.enabled());
        assertTrue(rows("observedProfiles").get(0).trialEligible());
        assertEquals(B,SelectionSourceStore.load(fixture.context.getSharedPreferences("audit060_model",0)).state().selectedAid());
    }
    @Test public void trialCountersAndStorageStatusReachTheSameSmartSnapshotAsReaderResult() throws Exception {
        fixture.smart.refresh(false,""); fixture.idle(); fixture.waitMs(400);
        Bundle status = fixture.smart.status();
        assertTrue(status.containsKey("readerTrialProfiles")); assertEquals(3,status.getInt("readerTrialProfiles"));
        assertEquals(5L,status.getLong("readerTrialMatches")); assertEquals(1,status.getInt("readerMemorySchema"));
        assertEquals(2L,status.getLong("readerDiscardedRows")); assertEquals("current protocol memory",status.getString("readerStorage"));
    }
}
