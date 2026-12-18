package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercises real coordinator queue ordering, frozen observations and cancellation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
public class SmartDailyFlowTest {
    private SmartCoordinator smart;
    private SmartEngine engine;
    @Before public void setup() throws Exception {
        WalletRuntime runtime = new WalletRuntime(getClass().getClassLoader());
        smart = runtime.smart;
        set("context", RuntimeEnvironment.getApplication());
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("flow_test", 0);
        byte[] salt = new byte[32];
        assertTrue(prefs.edit().putString("salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP)).commit());
        set("prefs", prefs); set("salt", salt);
        long elapsed = SystemClock.elapsedRealtime(), wall = System.currentTimeMillis();
        set("wallClock", (java.util.function.LongSupplier) () -> wall + SystemClock.elapsedRealtime() - elapsed);
        set("visits", new VisitTracker("daily-flow-boot"));
        set("worker", new Handler(Looper.getMainLooper()));
        set("enabled", true);
        set("quickMode", SmartCoordinator.QuickMode.SMART); set("modeDecisionReady", true);
        org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication()
            .getSystemService(android.location.LocationManager.class)).setLocationEnabled(true);
        set("cards", List.of(new SmartEngine.Card("A", "任意门禁", true, "site"), new SmartEngine.Card("B", "另一张", true, "site")));
        engine = (SmartEngine) get("engine");
        tap(1, "A");
    }
    private void tap(long id, String aid) throws Exception {
        long now = SystemClock.elapsedRealtime();
        set("tapSerial", id); set("handledTap", id); set("tapStarted", now); set("tapEvidence", null);
        SmartEngine.Frame frame = new SmartEngine.Frame(Map.of("w:original", -50), Set.of(), now, 9, Map.of("w:original", now));
        Map<String,String> measurements = Map.of("w:original", "native-wifi:" + id + ":" + now);
        set("frame", frame); set("tapFrame", frame); set("tapFeatureMeasurements", measurements); set("frameFeatureMeasurements", measurements);
        set("tapMeasurement", "tap:" + id); set("tapFrameAt", now); set("actual", aid); set("rfActive", true);
        VisitTracker visits = (VisitTracker) get("visits");
        visits.begin(get("observationEpoch") + ":" + id, aid, frame, measurements, now, now, wall(), false);
        ((RfSession)get("rfSession")).begin(now);
        @SuppressWarnings("unchecked") Set<String> candidates = (Set<String>) get("tapCandidates");
        candidates.clear(); candidates.add(aid);
    }
    private void evidence(String aid, DailyLearning.Evidence source) throws Exception {
        Method m = SmartCoordinator.class.getDeclaredMethod("evidence", String.class, DailyLearning.Evidence.class);
        m.setAccessible(true); m.invoke(smart, aid, source);
        shadowOf(Looper.getMainLooper()).idle();
    }
    private void set(String field, Object value) throws Exception {
        Field f = SmartCoordinator.class.getDeclaredField(field); f.setAccessible(true); f.set(smart, value);
    }
    private Object get(String field) throws Exception {
        Field f = SmartCoordinator.class.getDeclaredField(field); f.setAccessible(true); return f.get(smart);
    }
    private long wall() throws Exception { return ((java.util.function.LongSupplier)get("wallClock")).getAsLong(); }
    private void quietOff() {
        Bundle off = new Bundle(); off.putString("type", "RF_OFF"); off.putString("value", ""); off.putLong("at", SystemClock.elapsedRealtime());
        smart.nativeEvent(off); shadowOf(Looper.getMainLooper()).idle();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));
    }
    private void receiveEnvironment(io.github.tinelese.nfccardcontrol.EnvironmentProvider provider, Bundle data) {
        org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid());
        provider.call("request",null,new Bundle());
        var broadcasts=shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        broadcasts.get(broadcasts.size()-1).getParcelableExtra("reply",android.os.ResultReceiver.class).send(0,data);
        shadowOf(Looper.getMainLooper()).idle();
        Bundle received=provider.call("peek",null,null);assertNotNull(received.getBundle("signals"));
        assertEquals(data.getBundle("signals").keySet(),received.getBundle("signals").keySet());
    }
    @Test public void identifierEncodingAndTimelinePreserveExistingFormat() throws Exception {
        byte[] fixtureSalt = new byte[32];
        set("salt", fixtureSalt); set("identifierMac", null);
        Method hash = SmartCoordinator.class.getDeclaredMethod("hash", String.class); hash.setAccessible(true);
        var expected = javax.crypto.Mac.getInstance("HmacSHA256");
        expected.init(new javax.crypto.spec.SecretKeySpec(fixtureSalt, "HmacSHA256"));
        for (String value : List.of("公司", "ssid:Wi-Fi", "w:12:34:56:78:90:AB")) {
            byte[] digest = expected.doFinal(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(java.util.Base64.getEncoder().encodeToString(java.util.Arrays.copyOf(digest, 16)), hash.invoke(smart, value));
        }
        Method clock = SmartCoordinator.class.getDeclaredMethod("elapsedClock", long.class); clock.setAccessible(true);
        assertEquals("未观察到", clock.invoke(null, -1L));
        for (long at : new long[]{0, 1, 10, 123, 1001, 18000000010L})
            assertEquals(String.format(java.util.Locale.ROOT, "%.3fs", at / 1000d), clock.invoke(null, at));
    }
    @Test public void unchangedCalibrationSkipsSerializationAndNewFeedbackStatePersists() throws Exception {
        Method save=SmartCoordinator.class.getDeclaredMethod("save"); save.setAccessible(true);
        save.invoke(smart);long serializations=(long)get("calibrationSerializations");
        for(int i=0;i<25;i++)save.invoke(smart);
        assertEquals(serializations,get("calibrationSerializations"));
        assertEquals(25L,get("calibrationWriteSkips"));
        var calibration=(SelectionCalibration)get("calibration");
        var f=new SelectionCalibration.Features(new double[]{1,0,0,0,0,0},1);
        long time=wall();
        assertTrue(calibration.offer(new SelectionCalibration.FrozenExample("example","scene","visit","measure","A",
            SelectionCalibration.Action.hold("A"),15,time,time,true,List.of(
            new SelectionCalibration.Candidate("A",f,70,true),new SelectionCalibration.Candidate("B",f,69,true)))));
        save.invoke(smart);assertEquals(serializations+1,get("calibrationSerializations"));
        var prefs=(android.content.SharedPreferences)get("prefs");
        assertTrue(prefs.getString("calibration_v2","").contains("example"));
        save.invoke(smart);assertEquals(serializations+1,get("calibrationSerializations"));
        calibration.clear();save.invoke(smart);
        assertFalse(prefs.getString("calibration_v2","").contains("example"));
    }
    @Test public void closeCancelsPendingPhysicalOffTimer() throws Exception {
        Bundle off=new Bundle();off.putString("type","RF_OFF");off.putLong("at",SystemClock.elapsedRealtime());
        smart.nativeEvent(off);
        Runnable task=(Runnable)get("fieldOffTask");assertNotNull(task);
        Handler handler=(Handler)get("fieldHandler");assertTrue(handler.hasCallbacks(task));
        smart.close();assertFalse(handler.hasCallbacks(task));assertNull(get("fieldOffTask"));
    }
    @Test public void parsedSuccessAutomaticallyLearnsFrozenFrameWithoutManualLabel() throws Exception {
        set("frame", new SmartEngine.Frame(Map.of("w:later", -50), Set.of(), SystemClock.elapsedRealtime(), 10));
        evidence("A", DailyLearning.Evidence.PARSED_SUCCESS);
        assertEquals(1, engine.samples.size());
        assertTrue(engine.samples.get(0).signals().containsKey("w:original"));
        assertFalse(engine.samples.get(0).inferred());
    }
    @Test public void pendingWeakReportIsCancelledByUserCorrection() throws Exception {
        evidence("A", DailyLearning.Evidence.REPORTED);
        smart.manual("B"); shadowOf(Looper.getMainLooper()).idle(); quietOff();
        assertTrue(((DailyLearning) get("daily")).tentative.isEmpty()); assertTrue(engine.samples.isEmpty());
    }
    @Test public void clearingLearningCancelsAlreadyQueuedReports() throws Exception {
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(io.github.tinelese.nfccardcontrol.EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(SmartLearningBrowserFlowTest.ClearBroker.class).create().get());
        evidence("A", DailyLearning.Evidence.REPORTED);
        assertEquals("OK", smart.clearLearningResult().getString("code")); shadowOf(Looper.getMainLooper()).idle(); quietOff();
        assertTrue(((DailyLearning) get("daily")).tentative.isEmpty()); assertTrue(engine.samples.isEmpty());
    }
    @Test public void pauseRemovesQuietTimerButRetainsFrozenObservationAndClearReleasesIt() throws Exception {
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(io.github.tinelese.nfccardcontrol.EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(SmartLearningBrowserFlowTest.ClearBroker.class).create().get());
        evidence("A",DailyLearning.Evidence.REPORTED);assertNotNull(get("pendingLearning"));
        set("rfActive",false);
        Method schedule=SmartCoordinator.class.getDeclaredMethod("scheduleLearning");schedule.setAccessible(true);schedule.invoke(smart);
        Handler handler=(Handler)get("worker");Runnable task=(Runnable)get("learningTask");
        assertNotNull(task);assertTrue(handler.hasCallbacks(task));
        Method pause=SmartCoordinator.class.getDeclaredMethod("pauseLearning");pause.setAccessible(true);pause.invoke(smart);
        assertFalse(handler.hasCallbacks(task));assertNull(get("learningTask"));assertNotNull(get("pendingLearning"));
        schedule.invoke(smart);Runnable resumed=(Runnable)get("learningTask");assertTrue(handler.hasCallbacks(resumed));
        assertEquals("OK", smart.clearLearningResult().getString("code"));shadowOf(Looper.getMainLooper()).idle();
        assertFalse(handler.hasCallbacks(resumed));assertNull(get("pendingLearning"));
        assertFalse(((PowerManager.WakeLock)get("learningWake")).isHeld());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(14));assertTrue(engine.samples.isEmpty());
    }
    @Test public void updatedCandidateDeadlineRemovesOldTaskWithoutDelayingNewDecision() throws Exception {
        Method retry=SmartCoordinator.class.getDeclaredMethod("scheduleCandidateRetry",long.class);retry.setAccessible(true);
        set("contactReadySerial", get("tapSerial"));
        long now=SystemClock.elapsedRealtime();retry.invoke(smart,now+650);
        Runnable old=(Runnable)get("candidateRetryTask");Handler handler=(Handler)get("worker");assertTrue(handler.hasCallbacks(old));
        retry.invoke(smart,now+220);Runnable latest=(Runnable)get("candidateRetryTask");
        assertFalse(handler.hasCallbacks(old));assertTrue(handler.hasCallbacks(latest));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(219));assertEquals(0L,get("choiceAttempts"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));assertEquals(1L,get("choiceAttempts"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(430));assertEquals(1L,get("choiceAttempts"));
    }
    @Test public void parsedFailureSupersedesWeakReportAndSurvivesNextTap() throws Exception {
        evidence("A", DailyLearning.Evidence.REPORTED);
        evidence("A", DailyLearning.Evidence.PARSED_FAILURE);
        tap(2, "B"); quietOff();
        assertTrue(((DailyLearning) get("daily")).tentative.isEmpty()); assertTrue(engine.samples.isEmpty());
    }
    @Test public void automaticPredictionCannotUseItsOwnSyntheticReportAsEvidence() throws Exception {
        set("tapWasPredicted", true);
        ((VisitTracker)get("visits")).selected("A", "automatic-at-contact", EvidenceIdentity.Origin.MODEL, SystemClock.elapsedRealtime(), wall());
        evidence("A", DailyLearning.Evidence.REPORTED);
        quietOff();
        assertTrue(((DailyLearning) get("daily")).tentative.isEmpty());
        assertTrue(engine.samples.isEmpty());
        assertEquals(EvidenceIdentity.Origin.MODEL, ((ObservationLedger)get("observations")).visits.get(0).identity().origin());
        evidence("A", DailyLearning.Evidence.PARSED_SUCCESS);
        assertEquals(1, engine.samples.size());
    }
    @Test public void observationArrivingAfterEvidenceIsNeverRelabeledAsAtSwipeTime() throws Exception {
        set("tapFrameAt", SystemClock.elapsedRealtime() + 1);
        evidence("A", DailyLearning.Evidence.PARSED_SUCCESS);
        assertTrue(engine.samples.isEmpty());
    }
    @Test public void wrongCardOrDisabledEngineCannotLearn() throws Exception {
        evidence("B", DailyLearning.Evidence.PARSED_SUCCESS); assertTrue(engine.samples.isEmpty());
        set("enabled", false); evidence("A", DailyLearning.Evidence.PARSED_SUCCESS); assertTrue(engine.samples.isEmpty());
    }
    @Test public void disabledParserDoesNotCreateFingerprintsOrRetainOutcomeObjects()throws Exception {
        byte[] aid={1,2,3,4,5},payload={4,5,6};Object event=new Object();
        assertNotNull(smart.parseToken(aid,payload));smart.explicitResult(event,true);
        assertEquals(1,((Map<?,?>)get("explicitOutcomes")).size());
        set("enabled",false);assertNull(smart.parseToken(aid,payload));
        smart.explicitResult(new Object(),true);assertEquals(1,((Map<?,?>)get("explicitOutcomes")).size());
        smart.parsed(event,null);assertTrue(((Map<?,?>)get("explicitOutcomes")).isEmpty());
        set("enabled",true);assertNotNull(smart.parseToken(aid,payload));
    }
    @Test public void laterParsedObservationSupersedesSyntheticReportWithoutDoubleCounting() throws Exception {
        evidence("A", DailyLearning.Evidence.REPORTED);
        evidence("A", DailyLearning.Evidence.PARSED_OBSERVATION);
        quietOff();
        assertEquals(1, ((DailyLearning) get("daily")).tentative.size());
        assertTrue(engine.samples.isEmpty());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, ((DailyLearning)get("daily")).tentative.get(0).identity().origin());
        ObservationLedger ledger = (ObservationLedger)get("observations");
        assertEquals(1, ledger.visits.size()); assertFalse(ledger.visits.get(0).predicted()); assertFalse(ledger.visits.get(0).trusted());
    }
    @Test public void parsedObservationIsCancelledByLaterExplicitFailureEvenAcrossTaps() throws Exception {
        evidence("A", DailyLearning.Evidence.PARSED_OBSERVATION);
        evidence("A", DailyLearning.Evidence.PARSED_FAILURE);
        tap(2, "B"); quietOff();
        assertTrue(((DailyLearning) get("daily")).tentative.isEmpty());
    }
    public static class TestCard { public String getAid() { return "A"; } }
    @Test public void nativeCallbackQueuedBeforeTransactionCannotSwitchAfterIt() throws Exception {
        long now = SystemClock.elapsedRealtime();
        RfSession rf = (RfSession) get("rfSession"); rf.begin(now); assertTrue(rf.claim(now));
        set("deliveryAid", "A"); set("deliveryTap", 1L); set("expectedAuto", "A");
        rf.transaction();
        assertFalse(smart.deliverChoice(new TestCard()));
        assertEquals("", get("expectedAuto"));
    }
    @Test public void nativeCallbackFromEarlierTapIsDiscarded() throws Exception {
        long now = SystemClock.elapsedRealtime();
        RfSession rf = (RfSession) get("rfSession"); rf.begin(now); rf.claim(now);
        set("deliveryAid", "A"); set("deliveryTap", 0L);
        assertFalse(smart.deliverChoice(new TestCard()));
    }

    @Test public void priorFormatIsDeletedInsteadOfRestoringAnUnknownTrustedSource() throws Exception {
        android.content.SharedPreferences prefs = (android.content.SharedPreferences) get("prefs");
        org.json.JSONObject sample = new org.json.JSONObject().put("a", "A").put("r", new org.json.JSONObject().put("w:legacy", -50))
            .put("h", 9).put("at", wall());
        prefs.edit().putString("model", new org.json.JSONObject().put("version", LearningPersistence.VERSION - 1).put("s", new org.json.JSONArray().put(sample)).toString()).commit();
        Method load = SmartCoordinator.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(smart);
        assertTrue(engine.samples.isEmpty());
        assertEquals(LearningPersistence.VERSION,new org.json.JSONObject(prefs.getString("model", "")).getInt("version"));
        assertFalse(prefs.getString("model", "").contains("w:legacy"));
    }
    @Test public void sourceAndTentativeHistorySurviveModelPersistence() throws Exception {
        long wall = wall(), now = SystemClock.elapsedRealtime();
        SmartEngine.Frame scene = new SmartEngine.Frame(Map.of("w:saved", -50), Set.of(), now, 9, Map.of("w:saved",now));
        engine.learn("A", scene, wall, true,false,false,new EvidenceIdentity("stored","stored","scan-stored","",EvidenceIdentity.Origin.PASSIVE,Map.of("w:saved","scan-stored")));
        DailyLearning daily = (DailyLearning) get("daily");
        daily.tentative.add(new DailyLearning.Observation("B", scene, wall,false,new EvidenceIdentity("pending","pending","pending-scan","",EvidenceIdentity.Origin.EXPLORATION)));
        Method save = SmartCoordinator.class.getDeclaredMethod("save"); save.setAccessible(true); save.invoke(smart);
        engine.samples.clear(); daily.clear();
        Method load = SmartCoordinator.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(smart);
        assertEquals(1, engine.samples.size());
        assertTrue(engine.samples.get(0).inferred()); assertEquals(1, daily.tentative.size());
        assertEquals("B", daily.tentative.get(0).aid()); assertEquals(wall, daily.tentative.get(0).wall());
    }

    @Test public void unchangedModelDoesNotRewriteButEveryRealChangePersistsImmediately() throws Exception {
        Method save = SmartCoordinator.class.getDeclaredMethod("save"); save.setAccessible(true);
        save.invoke(smart);
        for (int i = 0; i < 100; i++) save.invoke(smart);
        assertEquals(1L, get("modelWrites")); assertEquals(100L, get("modelWriteSkips"));
        engine.learn("A", new SmartEngine.Frame(Map.of("w:new", -50), Set.of(), SystemClock.elapsedRealtime(), 9), System.currentTimeMillis(),false,true,true,
            new EvidenceIdentity("new","new","new-scan","",EvidenceIdentity.Origin.MANUAL,Map.of("w:new","new-scan")));
        save.invoke(smart);
        assertEquals(2L, get("modelWrites"));
        android.content.SharedPreferences prefs = (android.content.SharedPreferences) get("prefs");
        assertTrue(prefs.getString("model", "").contains("w:new"));
    }
    @Test public void alreadyCollectedBrokerSceneCanBeUsedBeforeThreeSecondRefresh() throws Exception {
        io.github.tinelese.nfccardcontrol.EnvironmentProvider provider = Robolectric.buildContentProvider(io.github.tinelese.nfccardcontrol.EnvironmentProvider.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(io.github.tinelese.nfccardcontrol.EnvironmentProvider.AUTHORITY, provider);
        org.robolectric.shadows.ShadowBinder.setCallingUid(1000);
        Bundle data = new Bundle(), signals = new Bundle(); signals.putInt("w:radio", -50);
        data.putBundle("signals", signals); data.putLong("at", SystemClock.elapsedRealtime());
        Bundle observed=new Bundle();for(String key:signals.keySet()) observed.putLong(key,SystemClock.elapsedRealtime());data.putBundle("signalTimes",observed);
        data.putLong("capturedAt", SystemClock.elapsedRealtime()); receiveEnvironment(provider,data);
        org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid());
        set("tapFrame", null); set("salt", new byte[32]);
        evidence("A", DailyLearning.Evidence.PARSED_SUCCESS);
        assertEquals(1, engine.samples.size()); assertEquals(1, engine.samples.get(0).signals().size());
    }
    @Test public void brokerSceneCollectedAfterEventStillCannotTrain() throws Exception {
        io.github.tinelese.nfccardcontrol.EnvironmentProvider provider = Robolectric.buildContentProvider(io.github.tinelese.nfccardcontrol.EnvironmentProvider.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(io.github.tinelese.nfccardcontrol.EnvironmentProvider.AUTHORITY, provider);
        set("tapFrame", null); set("salt", new byte[32]);
        Method m = SmartCoordinator.class.getDeclaredMethod("evidence", String.class, DailyLearning.Evidence.class); m.setAccessible(true);
        m.invoke(smart, "A", DailyLearning.Evidence.PARSED_SUCCESS);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(10));
        org.robolectric.shadows.ShadowBinder.setCallingUid(1000);
        Bundle data = new Bundle(), signals = new Bundle(); signals.putInt("w:later", -50);
        data.putBundle("signals", signals); data.putLong("at", SystemClock.elapsedRealtime());
        Bundle observed=new Bundle();for(String key:signals.keySet()) observed.putLong(key,SystemClock.elapsedRealtime());data.putBundle("signalTimes",observed); receiveEnvironment(provider,data);
        org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid());
        shadowOf(Looper.getMainLooper()).idle(); assertTrue(engine.samples.isEmpty());
    }
    @Test public void betaFormatResetPreservesLiveCurrentExecutionAndUserSettings() throws Exception {
        var prefs=(android.content.SharedPreferences)get("prefs");
        String current=LearningPersistence.write(new LearningPersistence.Data(List.of(),List.of(),List.of(),List.of(),0,0,
            ((VisitTracker)get("visits")).snapshot(),null));
        String previous=new org.json.JSONObject(current).put("version",2).toString();
        prefs.edit().putString("model",previous).putString("calibration_v2","old-model-calibration")
            .putString(SelectionSourceStore.KEY,current).putBoolean("user-setting",true).commit();
        Method reset=SmartCoordinator.class.getDeclaredMethod("resetPriorLearningFormat",org.json.JSONObject.class);reset.setAccessible(true);
        assertEquals(true,reset.invoke(smart,LearningPersistence.parseModelObject(previous)));
        assertEquals(LearningPersistence.VERSION,new org.json.JSONObject(prefs.getString("model","")).getInt("version"));
        assertTrue(LearningPersistence.read(prefs.getString("model","")).samples().isEmpty());
        assertEquals(current,prefs.getString(SelectionSourceStore.KEY,"")); assertFalse(prefs.contains("calibration_v2"));
        assertTrue(prefs.getBoolean("user-setting",false));
        prefs.edit().putString("model",previous).putString(SelectionSourceStore.KEY,previous).commit();
        assertEquals(true,reset.invoke(smart,LearningPersistence.parseModelObject(previous))); assertFalse(prefs.contains(SelectionSourceStore.KEY));
        assertEquals(false,reset.invoke(smart,LearningPersistence.parseModelObject(prefs.getString("model",""))));
    }
    @Test public void protocolOnlyAssociationAppearsWithoutWirelessTrainingOrAnOpenActivity() throws Exception {
        String aid = "0102030405";
        set("cards", List.of(new SmartEngine.Card(aid, "任意门禁", true, "site"),
            new SmartEngine.Card("060708090A", "另一张", true, "site")));
        tap(2, aid);
        set("tapFrame",new SmartEngine.Frame(Map.of(),Set.of(),SystemClock.elapsedRealtime(),9));
        evidence(aid,DailyLearning.Evidence.PARSED_OBSERVATION); quietOff();
        var ledger=((ObservationLedger)get("observations")).visits;
        assertEquals(1,ledger.size()); assertTrue(engine.samples.isEmpty());
        Bundle row=new Bundle(); row.putString("aid",aid);row.putString("contact",ledger.get(0).identity().contactId());row.putLong("wall",wall());
        row.putString("id", "protocol:fixture"); row.putString("status", "active"); row.putString("source", "MANUAL");
        row.putLong("revision", 1); row.putLong("lastSeen", row.getLong("wall"));
        row.putBoolean("settled", true); row.putBoolean("trialEligible", false); row.putInt("eventCount", 2); row.putBoolean("eventsTruncated", false);
        Bundle state=new Bundle();state.putParcelableArrayList("readerLearningRows",new ArrayList<>(List.of(row,row)));set("status",state);
        Method publish=SmartCoordinator.class.getDeclaredMethod("publish",String.class);publish.setAccessible(true);publish.invoke(smart,"test");
        assertEquals(1,smart.status().getInt("protocolAssociations"));assertEquals(0,smart.status().getInt("radioAssociations"));
        var rows=smart.status().<Bundle>getParcelableArrayList("learningRows");
        assertEquals("协议观察待佐证",rows.get(0).getString("summary"));
        assertFalse("Ordinary snapshots must not transport the full native history", smart.status().containsKey("readerLearningRows"));
    }
    @Test public void associationMissingItsArchiveDoesNotGainPresence() throws Exception {
        long created=wall()-6L*86400000;
        var id=new EvidenceIdentity("original","original","old-scan","old-choice",EvidenceIdentity.Origin.ASSOCIATION,
            Map.of("w:original","old-scan"));
        engine.samples.add(new SmartEngine.Sample("A",Map.of("w:original",-50),9,created,true,false,false,id));
        ((VisitTracker)get("visits")).selected("A","used-trial",EvidenceIdentity.Origin.MODEL,SystemClock.elapsedRealtime(),wall());
        set("tapWasPredicted",true);evidence("A",DailyLearning.Evidence.PARSED_OBSERVATION);quietOff();
        assertEquals(1,engine.samples.size());assertEquals(created,engine.samples.get(0).time());
        assertFalse(MemoryPolicy.established(engine.samples.get(0)));
        assertFalse("A missing acquisition archive cannot extend eligibility",MemoryPolicy.usable(engine.samples.get(0),wall()+2L*86400000));
    }
    @Test public void matchingArchivedAcquisitionCanRenewPresenceWithoutRelabelling() throws Exception {
        long created = wall() - 6L * 86400000, sampled = SystemClock.elapsedRealtime();
        var signals = Map.of("w:original", -50);
        var measured = new SmartEngine.Frame(signals, Set.of(), sampled, 9, Map.of("w:original", sampled));
        var origin = new EvidenceIdentity("original", "original", "old-scan", "old-choice",
            EvidenceIdentity.Origin.ASSOCIATION, Map.of("w:original", "old-scan"));
        var original = new SmartEngine.Sample("A", signals, 9, created, true, false, false, origin);
        var ledger = (ObservationLedger)get("observations");
        ledger.record("original", "A", measured, created, false, false, origin);
        ledger.captureSamples(List.of(original)); engine.samples.add(original);
        ((VisitTracker)get("visits")).selected("A", "used-trial", EvidenceIdentity.Origin.MODEL, sampled, wall());
        set("tapWasPredicted", true); evidence("A", DailyLearning.Evidence.PARSED_OBSERVATION); quietOff();
        assertEquals(1, engine.samples.size());
        var updated = engine.samples.get(0);
        assertEquals(created, updated.time()); assertEquals(origin, updated.identity());
        assertFalse(MemoryPolicy.established(updated));
        assertTrue(updated.lastSeen() > created);
        assertTrue(MemoryPolicy.usable(updated, wall() + 2L * 86400000));
    }
    @Test public void envelopeTimeCannotMakeUndatedSignalsFresh() throws Exception {
        Bundle data=new Bundle(), signals=new Bundle(), ids=new Bundle();
        data.putLong("at",1000);signals.putInt("w:undated",-50);ids.putString("w:undated","real-scan");
        data.putBundle("signals",signals);data.putBundle("signalMeasurements",ids);
        Method capture=SmartCoordinator.class.getDeclaredMethod("capturePacket",Bundle.class,Set.class,long.class);capture.setAccessible(true);
        Object result=capture.invoke(smart,data,Set.of("A"),1000L);
        Method accessor=result.getClass().getDeclaredMethod("frame");accessor.setAccessible(true);
        SmartEngine.Frame frame=(SmartEngine.Frame)accessor.invoke(result);
        assertTrue(frame.signals().isEmpty());assertEquals(Set.of("A"),frame.near());
    }
    @Test public void partialAndWrongTypeMeasurementTimesDropOnlyTheirOwnSignals() throws Exception {
        Bundle data=new Bundle(), signals=new Bundle(), times=new Bundle(), ids=new Bundle();
        for(String key:List.of("w:valid","w:missing","w:wrong")){signals.putInt(key,-50);ids.putString(key,"scan");}
        times.putLong("w:valid",900);times.putString("w:wrong","900");data.putLong("at",1000);
        data.putBundle("signals",signals);data.putBundle("signalTimes",times);data.putBundle("signalMeasurements",ids);
        Method capture=SmartCoordinator.class.getDeclaredMethod("capturePacket",Bundle.class,Set.class,long.class);capture.setAccessible(true);
        Object result=capture.invoke(smart,data,Set.of(),1000L);
        Method accessor=result.getClass().getDeclaredMethod("frame");accessor.setAccessible(true);
        SmartEngine.Frame frame=(SmartEngine.Frame)accessor.invoke(result);
        assertEquals(1,frame.signals().size());assertEquals(List.of(900L),new ArrayList<>(frame.observed().values()));
    }
    @Test public void sharedSsidValueTimeAndMeasurementComeFromTheSameActualAccessPoint() throws Exception {
        Bundle data=new Bundle(),signals=new Bundle(),times=new Bundle(),measurements=new Bundle(),names=new Bundle();
        String old="w:12:34:56:78:90:AA",fresh="w:12:34:56:78:90:BB";
        data.putLong("at",1000);signals.putInt(old,-40);signals.putInt(fresh,-65);times.putLong(old,500);times.putLong(fresh,900);
        measurements.putString(old,"old-scan");measurements.putString(fresh,"fresh-scan");names.putString(old,"Network");names.putString(fresh,"Network");
        data.putBundle("signals",signals);data.putBundle("signalTimes",times);data.putBundle("signalMeasurements",measurements);data.putBundle("wifiAliases",names);
        Method capture=SmartCoordinator.class.getDeclaredMethod("capturePacket",Bundle.class,Set.class,long.class);capture.setAccessible(true);
        Object result=capture.invoke(smart,data,Set.of(),1000L);
        Method frameMethod=result.getClass().getDeclaredMethod("frame");frameMethod.setAccessible(true);
        Method measurementsMethod=result.getClass().getDeclaredMethod("measurements");measurementsMethod.setAccessible(true);
        SmartEngine.Frame captured=(SmartEngine.Frame)frameMethod.invoke(result);
        @SuppressWarnings("unchecked") Map<String,String> ids=(Map<String,String>)measurementsMethod.invoke(result);
        Method key=SmartCoordinator.class.getDeclaredMethod("radioKey",String.class);key.setAccessible(true);
        String ssid=(String)key.invoke(smart,"s:Network"), ap=(String)key.invoke(smart,fresh);
        assertEquals(Integer.valueOf(-65),captured.signals().get(ssid));assertEquals(Long.valueOf(900),captured.observed().get(ssid));
        assertEquals(ids.get(ap),ids.get(ssid));
    }

}
