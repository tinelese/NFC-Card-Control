package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Repair065FlowTest {
    private final Review060RegressionTest f = new Review060RegressionTest();
    @Before public void setup() throws Exception { f.setup(); Repair066FlowTest.learningFixture(f); }
    @After public void cleanup() { f.cleanup(); }
    private Object invoke(Object o,String name,Class<?>[] types,Object... args) throws Exception {
        Method m=o.getClass().getDeclaredMethod(name,types);m.setAccessible(true);return m.invoke(o,args);
    }
    @Test public void predictedUsePersistsObservationWithoutIncreasingAnyTrainingSupport() throws Exception {
        set(f.smart,"tapWasPredicted",true); set(f.smart,"tapWasExplored",false);
        ((VisitTracker)get(f.smart,"visits")).selected(A,"automatic-contact",EvidenceIdentity.Origin.MODEL,
            SystemClock.elapsedRealtime(),((java.util.function.LongSupplier)get(f.smart,"wallClock")).getAsLong());
        f.smart.swipe(A); f.idle(); f.settleSmart();
        assertEquals(1,((ObservationLedger)get(f.smart,"observations")).visits.size());
        assertTrue(((DailyLearning)get(f.smart,"daily")).tentative.isEmpty());
        assertEquals(EvidenceIdentity.Origin.MODEL,((ObservationLedger)get(f.smart,"observations")).visits.get(0).identity().origin());
        SmartEngine engine=(SmartEngine)get(f.smart,"engine");assertTrue(engine.samples.isEmpty());assertTrue(engine.trips.isEmpty());
        assertEquals(0L,get(f.smart,"parsedSuccesses"));
        assertTrue(f.context.getSharedPreferences("audit060_model",0).getString("model","").contains("\"predicted\":true"));
    }
    @Test public void physicalRetryCancelsPredictedObservationBeforeQuietCommit() throws Exception {
        set(f.smart,"tapWasPredicted",true);
        ((VisitTracker)get(f.smart,"visits")).selected(A,"automatic-contact",EvidenceIdentity.Origin.MODEL,
            SystemClock.elapsedRealtime(),((java.util.function.LongSupplier)get(f.smart,"wallClock")).getAsLong());
        f.smart.swipe(A); f.idle();
        f.smart.nativeEvent(f.event("RF_OFF","")); f.idle(); f.waitMs(500);
        f.smart.nativeEvent(f.event("RF_ON","")); f.idle(); f.waitMs(14000);
        assertTrue(((ObservationLedger)get(f.smart,"observations")).visits.isEmpty());
    }
    @Test public void nativePredictedUseGoesToSeparatePersistentObservationCollection() throws Exception {
        byte[] p=FusionAndNativeTest.packet(1000); f.seed(A,p);
        f.reader.nativeField(true,SystemClock.elapsedRealtime()); f.idle(); f.vendor(p);
        Broker.source(f.reader,A,"MODEL");
        f.reader.nativeTransaction(new byte[]{1,2,3,4,5},SystemClock.elapsedRealtime()); f.idle();
        f.reader.nativeField(false,SystemClock.elapsedRealtime());f.idle();f.waitMs(14000);
        assertEquals(2,f.profiles().size());
        assertEquals(1,((List<?>)get(f.reader,"observedProfiles")).size());
        assertTrue(f.context.getSharedPreferences("nfc_probe_reader_v1",0).getString("observedProfiles","").contains(A));
    }
    @Test public void matchingAlreadyActiveCardDoesNotBlockIndependentLearning() throws Exception {
        byte[] p=FusionAndNativeTest.packet(1000); f.seed(A,p);
        f.reader.nativeField(true,SystemClock.elapsedRealtime()); f.idle(); f.vendor(p);
        Broker.source(f.reader,A,"NATIVE_RESULT");
        f.reader.nativeTransaction(new byte[]{1,2,3,4,5},SystemClock.elapsedRealtime()); f.idle();
        f.reader.nativeField(false,SystemClock.elapsedRealtime());f.idle();f.waitMs(14000);
        assertEquals(3,f.profiles().size());
        assertTrue(((List<?>)get(f.reader,"observedProfiles")).isEmpty());
    }
    @Test public void currentCommandMetadataRoundTripsAndLegacyRowsAreDiscarded() throws Exception {
        byte[] p=Repair065Test.packet(9,3,new byte[]{(byte)0xe0,0x50},1000);
        var command=NativeLx.parse(p.length,p).events().get(0);
        f.profiles().add(new ReaderProfileMatcher.Profile(A,List.of(command),true,System.currentTimeMillis(),"current-contact",EvidenceIdentity.Origin.PASSIVE));
        invoke(f.reader,"save",new Class<?>[]{});f.profiles().clear();invoke(f.reader,"load",new Class<?>[]{});
        assertEquals(0xe0,f.profiles().get(0).events().get(0).command());
        f.context.getSharedPreferences("nfc_probe_reader_v1",0).edit().putString("profiles","[{\"aid\":\"0102030405\",\"events\":[[103,9,1000]],\"settled\":true}]").commit();
        f.profiles().clear();invoke(f.reader,"load",new Class<?>[]{});
        assertTrue(f.profiles().isEmpty());
    }
    @Test public void ambiguitySnapshotCarriesBothCandidatesAndNoFalseUniqueValue() throws Exception {
        byte[] p=FusionAndNativeTest.packet(1000);f.seed(A,p);f.seed(B,p);
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();f.vendor(p);
        Bundle last=Broker.events.stream().filter(e->"CANDIDATE".equals(e.getString("type"))).reduce((a,b)->b).orElseThrow();
        assertEquals("",last.getString("value"));assertEquals(2,last.getBundle("matches").size());
        assertTrue(last.getBundle("matches").size() <= 16); assertTrue(last.containsKey("evidenceReady"));
        assertFalse(last.getBoolean("evidenceReady"));
    }
    @Test public void fusionLeaseAlsoChecksProviderSnapshotBeforeExecution() throws Exception {
        long now=SystemClock.elapsedRealtime(); ReaderCandidates c=(ReaderCandidates)get(f.smart,"readerCandidates");
        c.replace(Map.of(A,80,B,80),"contact",1,now);
        var lease=c.fusedLease(B,Set.of(A,B),now);
        Bundle snapshot=f.event("CANDIDATE", "");snapshot.putInt("candidateSchema", io.github.tinelese.nfccardcontrol.EnvironmentProvider.CANDIDATE_SCHEMA);snapshot.putString("session","contact");snapshot.putLong("revision",1);snapshot.putLong("at",now);
        Bundle matches=new Bundle();matches.putInt(A,80);matches.putInt(B,80);snapshot.putBundle("matches",matches);Broker.candidate=snapshot;
        assertTrue((Boolean)invoke(f.smart,"candidateCurrent",new Class<?>[]{ReaderCandidates.Lease.class},lease));
        matches.remove(B);snapshot.putBundle("matches",matches);
        assertFalse((Boolean)invoke(f.smart,"candidateCurrent",new Class<?>[]{ReaderCandidates.Lease.class},lease));
    }
    @Test public void templateRefinementCannotRevokeUnchangedProtocolLease() throws Exception {
        byte[] p=FusionAndNativeTest.packet(1000);f.seed(A,p);
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();f.vendor(p);
        long revision=(Long)get(f.reader,"candidateRevision");
        ((List<?>)get(f.reader,"scenes")).clear();f.vendor(FusionAndNativeTest.packet(80000));
        assertEquals(revision,((Long)get(f.reader,"candidateRevision")).longValue());
        assertEquals("",get(f.reader,"predictedAid"));
        assertEquals(Integer.valueOf(80),((Map<String,Integer>)get(f.reader,"candidateScores")).get(A));
    }
    @Test public void frozenTraceRemainsIndependentOfLaterUiFrameRefresh() throws Exception {
        set(f.smart,"decision",new SmartEngine.Decision(A,false,"insufficient",List.of()));
        invoke(f.smart,"forwardChoice",new Class<?>[]{Object.class},(Object)null);
        invoke(f.smart,"publish",new Class<?>[]{String.class},"test");
        String before=f.smart.status().getString("decisionTrace");assertTrue(before.contains("#1"));
        set(f.smart,"frame",new SmartEngine.Frame(Map.of("w:elsewhere",-30),Set.of(),SystemClock.elapsedRealtime(),9));
        invoke(f.smart,"publish",new Class<?>[]{String.class},"ui refresh");
        assertEquals(before,f.smart.status().getString("decisionTrace"));
    }
}
