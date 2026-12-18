package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Real callback ordering: the broker changes without tests forcing the consumer's cache. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Association086FlowTest {
    private static final String A="0102030405", B="060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        static final List<Bundle> events=new ArrayList<>();
        static boolean failEvent;
        @Override public Bundle call(String method,String arg,Bundle extras) {
            if (method.equals("readerEvent")) {
                if (failEvent) throw new IllegalStateException("temporary bridge failure");
                events.add(new Bundle(extras));
            }
            return "readerConfig".equals(method) ? new Bundle(config) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    private Context context;
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context=RuntimeEnvironment.getApplication(); context.getSharedPreferences("nfc_probe_reader_v1",0).edit().clear().commit();
        Broker.config=new Bundle(); Broker.config.putBoolean("enabled",true);
        Broker.config.putLong("generation", 0);
        Broker.config.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        Broker.config.putBoolean("readerLearningAccepted", true);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.events.clear();Broker.failEvent=false;
        Broker.config.putStringArrayList("accessAids",new ArrayList<>(List.of(A,B)));
        var provider=Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,provider);
        reader=new ReaderRuntime(getClass().getClassLoader()); set(reader,"context",context);
        set(reader,"initState","初始化完成"); set(reader,"nativeWorker",new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
    }
    @After public void cleanup() { assertTrue(reader.retire()); }
    private long now() { return SystemClock.elapsedRealtime(); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void waitMs(long ms) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); }
    private void field(boolean on) { reader.nativeField(on,now()); idle(); }
    private String contact() throws Exception { return get(reader,"ingressId")+":"+get(reader,"physicalSession"); }
    private void source(String aid,String origin,long sequence) throws Exception {
        Bundle b=new Bundle(); b.putString("aid",aid); b.putString("contact",contact()); b.putString("origin",origin);
        b.putString("episode","request"); b.putString("epoch","wallet:086"); b.putLong("sequence",sequence); b.putLong("at",now());
        Broker.config.putParcelableArrayList("visitSources",new ArrayList<>(List.of(b)));
    }
    private void execution(String aid) throws Exception {
        source(aid,"EXPLORATION",1);
        Broker.config.putString("executionId","request"); Broker.config.putString("executionAid",aid);
        Broker.config.putString("executionSource","exploration"); Broker.config.putString("executionStage","started");
        Broker.config.putString("executionEpoch","wallet:086"); Broker.config.putLong("executionSequence",2);
        Broker.config.putString("executionSession",contact()); Broker.config.putLong("executionAt",now());
    }
    private void packet(int kind,byte[] data,long micros) {
        byte[] p=Repair065Test.packet(kind,kind==16||kind==17?0:3,data,micros);
        reader.nativeVendor(p.length,p,now()); idle();
    }
    private void commands(long micros,int operand) {
        packet(9,new byte[]{0x52},micros); packet(9,new byte[]{0x60,(byte)operand},micros+20000);
    }
    private void hci(String aid) {
        byte[] a=new byte[aid.length()/2]; for(int i=0;i<a.length;i++)a[i]=(byte)Integer.parseInt(aid.substring(i*2,i*2+2),16);
        reader.nativeTransaction(a,now()); idle();
    }
    private void quiet() { field(false); waitMs(DailyLearning.QUIET_MS+100); }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> trials() throws Exception {
        return ((List<ReaderProfileMatcher.Profile>)get(reader,"observedProfiles")).stream()
            .filter(ReaderProfileMatcher.Profile::trialEligible).toList();
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observations() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader,"observedProfiles");
    }
    @Test public void executionPublishedDuringConfigCacheDoesNotEraseItsObservedTarget() throws Exception {
        field(true); execution(B); waitMs(450); commands(1000,0x27); hci(B);
        waitMs(700); packet(9,new byte[]{0x52},70000); quiet();
        assertEquals(1,trials().size()); assertEquals(B,trials().get(0).aid());
        field(true); commands(1000,0x27); assertEquals(B,get(reader,"predictedAid"));
    }
    @Test public void inheritedExplorationWithoutThisContactsExecutionRemainsAWeakObservation() throws Exception {
        field(true); source(B,"EXPLORATION",1); commands(1000,0x27); hci(B); quiet();
        assertTrue(trials().isEmpty()); assertEquals(1,observations().size());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION,observations().get(0).origin());
        field(true); commands(1000,0x27); assertEquals("",get(reader,"predictedAid"));
    }
    @Test public void shortLatePhaseCannotReplaceAnAlreadyPairedUsefulExchange() throws Exception {
        field(true); execution(B); set(reader,"checked",-1L); assertTrue(reader.enabled());
        packet(16,new byte[0],0); commands(1000,0x27); hci(B);
        packet(17,new byte[0],30000); packet(16,new byte[0],0);
        packet(9,new byte[]{0x60,0x27},1000); packet(10,new byte[]{0x00},1100); hci(B); quiet();
        assertEquals(1,trials().size());
        assertTrue(trials().get(0).events().stream().anyMatch(e -> e.command()==0x52));
    }
    @Test public void initialObservedCardCanBeAssociatedWithoutClaimingGateSuccess() throws Exception {
        field(true); commands(1000,0x2c); hci(A); quiet();
        assertTrue(trials().isEmpty()); assertEquals(1,observations().size());
        assertFalse(observations().get(0).settled());
        assertEquals("",ReaderProfileMatcher.explicitReference(observations().get(0).events(),observations(),A));
    }
    @Test public void inheritedModelSourceKeepsNewReaderSamplesWeakAcrossContacts() throws Exception {
        field(true); source(A,"MODEL",1); commands(1000,0x2c); hci(A); quiet();
        assertTrue(trials().isEmpty()); assertEquals(EvidenceIdentity.Origin.MODEL,observations().get(0).origin());
        field(true); source(A,"MODEL",2); commands(1000,0x2c); assertEquals("",get(reader,"predictedAid"));
        hci(A); quiet(); assertTrue(trials().isEmpty()); assertEquals(2,observations().size());
    }
    @Test public void repeatedOffCannotPostponeFirstAssociationOrRenewItsWakeWindow() throws Exception {
        field(true); commands(1000,0x2c); hci(A); field(false);
        long departure = (long)get(reader,"rawOffAt");
        Object task = get(reader,"pendingTask"), wake = get(reader,"learningWakeLock");
        assertNotNull(task);
        for (int i=0;i<12;i++) { waitMs(1000); field(false); }
        assertEquals(departure,get(reader,"rawOffAt"));
        assertSame(task,get(reader,"pendingTask")); assertSame(wake,get(reader,"learningWakeLock"));
        waitMs(600);
        assertTrue(trials().isEmpty()); assertEquals(1,observations().size()); assertNull(get(reader,"pendingTask"));
        assertFalse(((PowerManager.WakeLock)wake).isHeld());
        assertEquals(12L,get(reader,"mergedFieldEvents"));
    }
    @Test public void staleNativeEdgeCannotSplitTheCurrentContact() throws Exception {
        field(true); long first = now(); String session = contact(); waitMs(500);
        reader.nativeField(false,first-1); idle();
        assertTrue((boolean)get(reader,"rawFieldOn")); assertEquals(-1L,get(reader,"rawOffAt"));
        assertEquals(session,contact()); assertEquals(1L,get(reader,"staleFieldEvents"));
    }
    @Test public void repeatedOnRecoversLostDeliveryWithoutInventingAnotherContact() throws Exception {
        Broker.failEvent=true;field(true);String session=contact();assertTrue(Broker.events.isEmpty());
        Broker.failEvent=false;waitMs(100);field(true);
        assertEquals(session,contact());assertEquals(1,Broker.events.size());
        assertEquals("RF_ON",Broker.events.get(0).getString("type"));
        assertEquals(session,Broker.events.get(0).getString("session"));
        Broker.events.clear();waitMs(100);field(true);
        assertEquals(1,Broker.events.size());assertEquals(session,contact());
    }
    @Test public void irrelevantVendorEnvelopeNeverEntersTheWorkerAndMalformedStillDoes() throws Exception {
        field(true);
        byte[] other = {0,0,0,1,2,3};
        for(int i=0;i<500;i++) reader.nativeVendor(other.length,other,now());
        assertEquals(500,((java.util.concurrent.atomic.AtomicLong)get(reader,"unrelatedVendor")).get());
        assertEquals(0L,get(reader,"nativeVendor")); idle(); assertEquals(0L,get(reader,"nativeVendor"));
        reader.nativeVendor(7,other,now()); idle(); assertEquals(1L,get(reader,"nativeMalformed"));
        commands(1000,0x2c); hci(A); quiet(); assertEquals(1,observations().size()); assertTrue(trials().isEmpty());
    }
}
