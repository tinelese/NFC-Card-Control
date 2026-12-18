package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.ReaderEvidenceTest;
import java.lang.reflect.Field;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ReaderAssociationFlowTest {
    static final String AID="0102030405";
    static final byte[] AID_BYTES={1,2,3,4,5};
    public static class Broker extends ContentProvider {
        static boolean enabled;
        static long generation;
        static ArrayList<Bundle> rejected;
        static ArrayList<Bundle> visitSources = new ArrayList<>();
        static long sourceSequence;
        static void resetSources() { visitSources = new ArrayList<>(); sourceSequence = 0; }
        static void source(ReaderRuntime runtime, String aid, String origin) throws Exception {
            Field ingress = ReaderRuntime.class.getDeclaredField("ingressId"), physical = ReaderRuntime.class.getDeclaredField("physicalSession");
            ingress.setAccessible(true); physical.setAccessible(true);
            Bundle source = new Bundle(); source.putString("contact", ingress.get(runtime) + ":" + physical.get(runtime));
            source.putString("aid", aid); source.putString("origin", origin); source.putString("episode", "fixture-explicit-source");
            source.putLong("at", SystemClock.elapsedRealtime()); source.putString("epoch", "fixture-wallet");
            source.putLong("sequence", ++sourceSequence); visitSources = new ArrayList<>(List.of(source));
        }
        private String learningOwnerEpoch = "";
        private long learningOwnerStarted = -1, learningKnownRevision = -1;
        protected Bundle readConfig(Bundle config, Bundle identity) {
            String epoch = identity == null ? "" : identity.getString("readerLearningEpoch", "");
            long started = identity == null ? -1 : identity.getLong("readerLearningStarted", -1);
            if (!epoch.isEmpty() && started >= 0
                    && (!epoch.equals(learningOwnerEpoch) || started != learningOwnerStarted)) {
                learningOwnerEpoch = epoch; learningOwnerStarted = started; learningKnownRevision = -1;
            }
            Bundle response = new Bundle(config);
            // This shared mock supplies the broker receipt, including for old-source
            // business regressions. Real mixed-version rejection is exercised against
            // EnvironmentProvider. A test may explicitly refuse/omit the receipt.
            if (!response.containsKey("candidateSchema")) response.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
            if (!response.containsKey("readerLearningAccepted")) response.putBoolean("readerLearningAccepted", true);
            response.putString("readerLearningEpoch", learningOwnerEpoch);
            response.putLong("readerLearningStarted", learningOwnerStarted);
            response.putLong("readerLearningKnownRevision", learningKnownRevision);
            return response;
        }
        protected Bundle statusReceipt(Bundle status) {
            Bundle response = new Bundle();
            if (status == null || !learningOwnerEpoch.equals(status.getString("readerLearningEpoch", ""))
                    || learningOwnerStarted != status.getLong("readerLearningStarted", -1)) return response;
            long revision = status.getLong("readerLearningRevision", -1);
            if (revision < 0 || revision < learningKnownRevision
                    || revision != learningKnownRevision && !status.containsKey("readerLearningRows")) return response;
            learningKnownRevision = revision; response.putString("code", "OK");
            response.putLong("readerLearningKnownRevision", revision); return response;
        }
        public boolean onCreate(){return true;}
        public Bundle call(String method,String arg,Bundle extras){
            if ("readerStatus".equals(method)) return statusReceipt(extras);
            Bundle b=new Bundle();b.putBoolean("enabled",enabled);b.putLong("generation",generation);
            b.putLong("pauseRevision",0);b.putLong("pausedAt",-1);
            b.putStringArrayList("accessAids",new ArrayList<>(List.of(AID)));
            b.putParcelableArrayList("rejections",rejected);b.putParcelableArrayList("visitSources",visitSources);
            return "readerConfig".equals(method) ? readConfig(b, extras) : b;
        }
        public android.database.Cursor query(android.net.Uri u,String[] p,String s,String[] a,String o){return null;}
        public String getType(android.net.Uri u){return null;}
        public android.net.Uri insert(android.net.Uri u,ContentValues v){return null;}
        public int delete(android.net.Uri u,String s,String[] a){return 0;}
        public int update(android.net.Uri u,ContentValues v,String s,String[] a){return 0;}
    }
    ReaderRuntime runtime;Handler worker; long packetBase=1000;
    private void set(String key,Object value)throws Exception{Field f=ReaderRuntime.class.getDeclaredField(key);f.setAccessible(true);f.set(runtime,value);}
    private List<?> profiles()throws Exception{Field f=ReaderRuntime.class.getDeclaredField("profiles");f.setAccessible(true);return (List<?>)f.get(runtime);}
    @Before public void setup()throws Exception{
        Broker.enabled=true;Broker.generation=0;Broker.rejected=new ArrayList<>();Broker.resetSources();
        var broker=Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,broker);
        runtime=new ReaderRuntime(getClass().getClassLoader());set("context",RuntimeEnvironment.getApplication());
        set("initState", "初始化完成"); runtime.startNative("native regression");
        Field field = ReaderRuntime.class.getDeclaredField("nativeWorker");field.setAccessible(true);worker=(Handler)field.get(runtime);idle();
    }
    private void idle(){shadowOf(worker.getLooper()).idle();}
    private void field(boolean on){runtime.nativeField(on,SystemClock.elapsedRealtime());idle();}
    private void transaction(){runtime.nativeTransaction(AID_BYTES,SystemClock.elapsedRealtime());idle();}
    private void vendor(){byte[] data=Review060RegressionTest.maturePacket(packetBase);packetBase+=1000000;
        runtime.nativeVendor(data.length,data,SystemClock.elapsedRealtime());idle();}
    private void hci()throws Exception{hci(true);}
    private void hci(boolean independent)throws Exception{field(true);if(independent)Broker.source(runtime,AID,"NATIVE_RESULT");vendor();transaction();field(false);}
    private void waitWindow(){shadowOf(worker.getLooper()).idleFor(java.time.Duration.ofSeconds(14));}
    private String prediction()throws Exception{Field f=ReaderRuntime.class.getDeclaredField("predictedAid");f.setAccessible(true);return (String)f.get(runtime);}
    @After public void cleanup(){assertTrue(runtime.retire());}
    @Test public void lockedBackgroundHciLearnsWithoutManualCallbackOrWalletPage()throws Exception{
        hci();assertEquals(0,profiles().size());waitWindow();assertEquals(1,profiles().size());
        field(false);shadowOf(worker.getLooper()).idleFor(java.time.Duration.ofMillis(500));
        hci();waitWindow();assertEquals(2,profiles().size());
        field(true);vendor();assertEquals(AID,prediction());
    }
    @Test public void repeatedHciWithinOnePhysicalAttemptCannotInflateLearning()throws Exception{
        hci();for(int n=0;n<15;n++)transaction();waitWindow();
        for(int n=0;n<15;n++)transaction();waitWindow();
        assertEquals(1,profiles().size());
    }
    @Test public void missingContactSourceRetainsObservationWithoutCreatingMatchingSupport()throws Exception{
        hci(false);waitWindow();assertTrue(profiles().isEmpty());
        Field f=ReaderRuntime.class.getDeclaredField("observedProfiles");f.setAccessible(true);
        assertEquals(1,((List<?>)f.get(runtime)).size());
        hci();waitWindow();assertEquals(1,profiles().size());
        field(true);vendor();assertEquals("One independent contact cannot borrow support from an unattributed exchange","",prediction());
    }
    @Test public void passiveSourceKeepsTheExchangeObservableWithoutGrantingTargetSupport() throws Exception {
        hci(false);
        Broker.source(runtime, AID, "PASSIVE");
        waitWindow();
        assertTrue(profiles().isEmpty());
        Field rows = ReaderRuntime.class.getDeclaredField("observedProfiles"); rows.setAccessible(true);
        List<?> observed = (List<?>) rows.get(runtime);
        assertEquals(1, observed.size());
        var row = (io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher.Profile) observed.get(0);
        assertEquals(io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE, row.origin());
        assertFalse(row.trialEligible());
    }
    @Test public void sourceArrivingAfterHciIsReadAtQuietCommitAndStillCountsOnce()throws Exception{
        hci(false);assertTrue(profiles().isEmpty());
        shadowOf(worker.getLooper()).idleFor(java.time.Duration.ofSeconds(1));
        Broker.source(runtime,AID,"NATIVE_RESULT");waitWindow();assertEquals(1,profiles().size());
        transaction();waitWindow();assertEquals(1,profiles().size());
    }
    @Test public void retryCorrectionCancelsPendingAssociation()throws Exception{
        hci();shadowOf(worker.getLooper()).idleFor(java.time.Duration.ofMillis(500));
        Bundle correction=new Bundle();correction.putString("id",UUID.randomUUID().toString());correction.putString("aid",AID);correction.putLong("at",SystemClock.elapsedRealtime());Broker.rejected.add(correction);
        waitWindow();assertTrue(profiles().isEmpty());
    }
    @Test public void generationClearAndSwitchOffCancelPendingCommit()throws Exception{
        hci();Broker.generation++;waitWindow();assertTrue(profiles().isEmpty());
        field(false);shadowOf(worker.getLooper()).idleFor(java.time.Duration.ofMillis(500));
        hci();Broker.enabled=false;waitWindow();assertTrue(profiles().isEmpty());
    }
    @Test public void repeatedNativeTransactionsForSameAttemptCountOnce()throws Exception {
        hci();transaction();waitWindow();assertEquals(1,profiles().size());
        transaction();assertEquals(1,profiles().size());
    }
    @Test public void lateNativeTransactionAfterCommitCannotCountSameAttemptAgain()throws Exception {
        hci();waitWindow();transaction();assertEquals(1,profiles().size());
    }
    private PowerManager.WakeLock wake()throws Exception {Field f=ReaderRuntime.class.getDeclaredField("learningWakeLock");f.setAccessible(true);return (PowerManager.WakeLock)f.get(runtime);}
    private void queueAfterFieldOff(Handler target) throws Exception {
        field(true); field(false);
        var defer = ReaderRuntime.class.getDeclaredMethod("deferAssociation", Handler.class, Object.class,
                String.class, List.class, boolean.class);
        defer.setAccessible(true);
        defer.invoke(runtime, target, new Object(), AID, ReaderEvidenceTest.scene(1000, 10000), true);
    }
    @Test public void afterFieldOffOneWakeAcquisitionCoversTheQuietWindow() throws Exception {
        queueAfterFieldOff(worker);
        assertTrue(wake().isHeld());
        assertEquals(1, shadowOf(wake()).getTimesHeld());
        waitWindow();
        assertFalse(wake().isHeld());
    }
    @Test public void rejectedQuietWindowDoesNotHoldCpuUntilTimeout() throws Exception {
        Handler stopped = new Handler(worker.getLooper()) {
            @Override public boolean sendMessageAtTime(Message message, long uptimeMillis) { return false; }
        };
        queueAfterFieldOff(stopped);
        assertNotNull(wake());
        assertFalse(wake().isHeld());
    }
    @Test public void learningWindowKeepsCpuAwakeAndReleasesOnCommitAndRetire()throws Exception {
        field(true); Broker.source(runtime, AID, "MANUAL"); vendor(); transaction(); field(false);
        PowerManager.WakeLock first=wake();assertNotNull(first);assertTrue(first.isHeld());waitWindow();assertFalse(first.isHeld());
        assertEquals("The explicit target is committed before the retirement check", 1, profiles().size());
        field(false);shadowOf(worker.getLooper()).idleFor(java.time.Duration.ofMillis(500));hci();
        PowerManager.WakeLock second=wake();assertTrue(second.isHeld());
        Field pending=ReaderRuntime.class.getDeclaredField("pendingTask");pending.setAccessible(true);
        Runnable queued=(Runnable)pending.get(runtime);assertNotNull(queued);
        assertTrue(runtime.retire());assertFalse(second.isHeld());assertNull(pending.get(runtime));
        // The native looper has quit. A callback already dequeued before retirement must also be harmless.
        queued.run();shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(14));
        assertEquals(1,profiles().size());
    }
    @Test public void retiredHookCannotCommitDelayedAssociation()throws Exception{
        hci();assertTrue(runtime.gate.retire());waitWindow();assertTrue(profiles().isEmpty());
    }
}
