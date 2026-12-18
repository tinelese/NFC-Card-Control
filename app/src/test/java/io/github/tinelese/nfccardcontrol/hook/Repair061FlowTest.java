package io.github.tinelese.nfccardcontrol.hook;

import android.content.Intent;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Repair061FlowTest {
    private final Review060RegressionTest f = new Review060RegressionTest();
    @Before public void setup() throws Exception { f.setup(); }
    @After public void cleanup() { f.cleanup(); }
    private Object call(Object target, String method) throws Exception {
        Method m=target.getClass().getDeclaredMethod(method);m.setAccessible(true);return m.invoke(target);
    }
    private void reject(String aid,String session) throws Exception {
        Bundle b=new Bundle();b.putString("id",UUID.randomUUID().toString());b.putString("aid",aid);b.putString("session",session);b.putLong("at",SystemClock.elapsedRealtime());
        Broker.rejected.add(b);set(f.reader,"checked",-1L);f.reader.enabled();
    }
    @Test public void loadedWrongProfileCorrectionKeepsSameCardAtOtherReader() throws Exception {
        byte[] a=maturePacket(1000),different=maturePacket(90000);
        for(int i=0;i<4;i++)different[8+i*7]=1;
        f.seed(A,a);f.seed(A,different); var originals = List.copyOf(f.profiles());
        call(f.reader,"save");f.profiles().clear();call(f.reader,"load");
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();f.vendor(a);
        assertEquals(A,get(f.reader,"predictedAid"));
        reject(A, ""); assertEquals(originals.subList(2, 4), f.profiles());
        var history = ((ReaderLearningHistory)get(f.reader, "learningHistory")).rows();
        assertEquals(4, history.size());
        for (var original : originals.subList(0, 2)) {
            var withdrawn = history.stream().filter(row -> row.profile().contact().equals(original.contact())).findFirst().orElseThrow();
            assertEquals("withdrawn", withdrawn.status()); assertEquals(original, withdrawn.profile());
        }
        assertEquals(2, history.stream().filter(ReaderLearningHistory.Row::active).count());
        assertTrue(f.profiles().stream().allMatch(ReaderProfileMatcher.Profile::settled));
        assertEquals("",ReaderProfileMatcher.analyze(NativeLx.parse(a.length,a).events(),f.profiles()).aid());
        assertEquals(A,ReaderProfileMatcher.analyze(NativeLx.parse(different.length,different).events(),f.profiles()).aid());
    }
    @Test public void rejectionForDifferentContactDoesNotDeleteCurrentScene() throws Exception {
        byte[] a=maturePacket(1000);f.seed(A,a);f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();f.vendor(a);
        assertEquals(A,get(f.reader,"predictedAid"));
        reject(A,"different-contact");assertEquals(2,f.profiles().size());assertEquals(A,get(f.reader,"predictedAid"));
    }
    @Test public void oldHciInsideLongContactCannotLabelNewVendorData() throws Exception {
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();
        f.reader.nativeTransaction(new byte[]{1,2,3,4,5},SystemClock.elapsedRealtime());f.idle();f.waitMs(3100);
        f.vendor(FusionAndNativeTest.packet(1000));f.waitMs(11000);assertTrue(f.profiles().isEmpty());
    }
    @Test public void slightlyLateFeaturesWithinRfBounceStillPairWithHci() throws Exception {
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();
        Broker.source(f.reader,A,"NATIVE_RESULT");
        f.reader.nativeTransaction(new byte[]{1,2,3,4,5},SystemClock.elapsedRealtime());f.idle();
        f.reader.nativeField(false,SystemClock.elapsedRealtime());f.idle();f.waitMs(100);
        f.vendor(FusionAndNativeTest.packet(1000));f.waitMs(14000);assertEquals(1,f.profiles().size());
        assertEquals("",get(f.reader,"predictedAid"));
    }
    @Test public void changedCardDoesNotBorrowEarlierCardsProtocolSnapshot() throws Exception {
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();f.vendor(FusionAndNativeTest.packet(1000));
        f.reader.nativeTransaction(new byte[]{1,2,3,4,5},SystemClock.elapsedRealtime());f.idle();f.waitMs(100);
        f.reader.nativeTransaction(new byte[]{6,7,8,9,10},SystemClock.elapsedRealtime());f.idle();f.waitMs(11000);
        assertTrue(f.profiles().isEmpty());
    }
    private void nextContact() throws Exception {
        ((RfSession)get(f.smart,"rfSession")).finish();set(f.smart,"rfActive",false);
        f.smart.nfcIntent(f.context,new Intent("com.miui.nfc.action.RF_ON"));f.idle();
    }
    @Test public void backgroundPreparationKeepsModelOriginAcrossSameSceneContacts() throws Exception {
        VisitTracker tracker=(VisitTracker)get(f.smart,"visits");
        tracker.selected(A,"prepared-model",EvidenceIdentity.Origin.MODEL,SystemClock.elapsedRealtime(),System.currentTimeMillis());
        assertTrue(SelectionSourceStore.save(f.context.getSharedPreferences("audit060_model",0),tracker.snapshot()));
        set(f.smart,"preparedAid",A);set(f.smart,"preparedAt",SystemClock.elapsedRealtime());set(f.smart,"preparedAfterTap",1L);
        nextContact();assertTrue((Boolean)get(f.smart,"tapWasPredicted"));f.smart.swipe(A);f.idle();f.settleSmart();
        assertTrue(((DailyLearning)get(f.smart,"daily")).tentative.isEmpty());
        nextContact();assertFalse((Boolean)get(f.smart,"tapWasPredicted"));f.smart.swipe(A);f.idle();f.settleSmart();
        assertEquals(EvidenceIdentity.Origin.MODEL,tracker.origin());
        assertTrue(((DailyLearning)get(f.smart,"daily")).tentative.isEmpty());
        assertTrue(((SmartEngine)get(f.smart,"engine")).samples.isEmpty());
        ObservationLedger ledger=(ObservationLedger)get(f.smart,"observations");
        assertEquals(2,ledger.visits.size());assertTrue(ledger.visits.stream().allMatch(ObservationLedger.Visit::predicted));
    }
    @Test public void selfPredictionStillRecordsCorrectionContextWithoutTraining() throws Exception {
        set(f.smart,"tapWasPredicted",true);set(f.smart,"nativeSessionKey","previous-contact");f.smart.swipe(A);f.idle();
        assertEquals(A,get(f.smart,"lastUnknownAid"));assertEquals("previous-contact",get(f.smart,"lastUnknownReaderSession"));
        assertTrue(((DailyLearning)get(f.smart,"daily")).tentative.isEmpty());
    }
    @Test public void authoritativeWithdrawalDuringBindCancelsWithoutTouchingHardware() throws Exception {
        CountDownLatch binding=new CountDownLatch(1),release=new CountDownLatch(1),closed=new CountDownLatch(1);
        AtomicInteger activations=new AtomicInteger();
        ActivationController controller=new ActivationController(f.context.getSharedPreferences("admission061",0),f.wallet.gate,aid->{
            binding.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new TimeoutException();
            return new ActivationController.Session() {
                public boolean activate(){activations.incrementAndGet();return true;}
                public Bundle verify(){return new Bundle();}
                public void close(){closed.countDown();}
            };
        },"admission-test");
        set(f.wallet,"activationController",controller);set(f.smart,"nativeSessionKey","scene");
        Bundle candidate=f.event("CANDIDATE",B);candidate.putString("session","scene");candidate.putLong("revision",1);
        Broker.candidate=candidate;f.smart.nativeEvent(candidate);f.idle();f.waitMs(650);
        try {
            assertTrue(binding.await(5,TimeUnit.SECONDS));
            assertFalse("Queueing alone must not poison provenance",(Boolean)get(f.smart,"tapWasPredicted"));
            Bundle withdrawn=new Bundle(candidate);withdrawn.putString("value","");withdrawn.putLong("revision",2);Broker.candidate=withdrawn;
        } finally { release.countDown(); }
        assertTrue(closed.await(5,TimeUnit.SECONDS));
        ((ExecutorService)get(controller,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);
        Bundle last=controller.snapshot().getBundle("last");
        assertEquals("CANCELLED",last.getString("stage"));assertEquals(0,activations.get());
        assertTrue(last.getString("cancelReason").contains("候选"));assertEquals("读卡器协议候选",last.getString("decisionSource"));
        assertEquals(io.github.tinelese.nfccardcontrol.BuildConfig.VERSION_NAME,last.getString("version"));
        // Stop retrying before the completion queue is drained: this test owns only the cancelled request.
        set(f.smart,"enabled",false);f.idle();
    }
    @Test public void currentProtocolCandidateStillExecutesAndClearsRequestPredictionOnCompletion() throws Exception {
        AtomicInteger activations=new AtomicInteger();
        ActivationController controller=new ActivationController(f.context.getSharedPreferences("positive061",0),f.wallet.gate,aid->
            new ActivationController.Session() {
                public boolean activate(){activations.incrementAndGet();return true;}
                public Bundle verify(){Bundle b=new Bundle();b.putString("chipState","ACTIVATED");return b;}
                public void close(){}
            },"positive-test");
        set(f.wallet,"activationController",controller);set(f.smart,"nativeSessionKey","scene");
        Bundle candidate=f.event("CANDIDATE",B);candidate.putString("session","scene");candidate.putLong("revision",1);
        Broker.candidate=candidate;f.smart.nativeEvent(candidate);f.idle();f.waitMs(650);
        ((ExecutorService)get(controller,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);f.idle();
        assertEquals(1,activations.get());assertEquals("SERVICE_ACCEPTED",controller.snapshot().getBundle("last").getString("stage"));
        assertEquals("",get(f.smart,"expectedAuto"));assertTrue((Boolean)get(f.smart,"tapWasPredicted"));
        f.waitMs(120000);nextContact();assertFalse((Boolean)get(f.smart,"tapWasPredicted"));
    }
}
