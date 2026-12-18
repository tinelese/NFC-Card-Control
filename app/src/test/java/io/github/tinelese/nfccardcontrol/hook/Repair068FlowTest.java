package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Repair068FlowTest {
    private final Review060RegressionTest f = new Review060RegressionTest();
    @Before public void setup() throws Exception { f.setup(); Repair066FlowTest.learningFixture(f); }
    @After public void cleanup() { f.cleanup(); }
    private Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m=target.getClass().getDeclaredMethod(name,types);m.setAccessible(true);return m.invoke(target,args);
    }
    private void command(int command,long at) {
        byte[] data = command==0x26 || command==0x52 ? new byte[]{(byte)command} : new byte[]{(byte)command,0};
        f.vendor(Repair065Test.packet(9,3,data,at));
    }
    @Test public void requestTraceBoundsLongPollingWithoutDroppingOrReorderingRealAccessFrames() {
        ReaderRuntime.RequestTrace trace = new ReaderRuntime.RequestTrace();
        trace.add(new ReaderProfileMatcher.Event(103,9,1000,0x26));
        trace.add(new ReaderProfileMatcher.Event(103,9,11000,0x50));
        trace.add(new ReaderProfileMatcher.Event(103,9,21000,0x16060));
        for (int i=0;i<90;i++) trace.add(new ReaderProfileMatcher.Event(103,9,31000+i*10000L,0x26));
        List<ReaderProfileMatcher.Event> retained = trace.snapshot();
        assertTrue(retained.size()<=60);
        List<Integer> commands = retained.stream().map(ReaderProfileMatcher.Event::command).toList();
        assertTrue(commands.indexOf(0x26)<commands.indexOf(0x50));
        assertTrue(commands.indexOf(0x50)<commands.indexOf(0x16060));
        assertEquals(0x16060,commands.get(commands.indexOf(0x16060)).intValue());
        assertTrue(retained.get(commands.indexOf(0x16060)).micros() - retained.get(commands.indexOf(0x50)).micros() == 10000);
    }
    @Test public void overCapacityTraceRejectsAnExtraLeadingPollInsteadOfDeletingItToMatch() {
        List<ReaderProfileMatcher.Event> stored = new ArrayList<>();
        stored.add(new ReaderProfileMatcher.Event(103,9,0,0x52));
        for (int i=0;i<59;i++) stored.add(new ReaderProfileMatcher.Event(103,9,1000+i*1000L,0x16000+i));
        assertEquals(60,stored.size());
        assertTrue(ProtocolFeatures.completeRequestMatch(stored,stored));
        ReaderRuntime.RequestTrace trace = new ReaderRuntime.RequestTrace();
        trace.add(stored.get(0));
        trace.add(new ReaderProfileMatcher.Event(103,9,500,0x26)); // real extra poll before first request
        for (int i=1;i<stored.size();i++) trace.add(stored.get(i));
        assertTrue(trace.snapshot().isEmpty());
        assertFalse(ProtocolFeatures.completeRequestMatch(trace.snapshot(), stored));
    }
    @Test public void laterPollCannotFoldAwayAnEarlierClockRollbackBoundary() {
        ReaderRuntime.RequestTrace trace = new ReaderRuntime.RequestTrace();
        trace.add(new ReaderProfileMatcher.Event(103,9,1000,0x52));
        trace.add(new ReaderProfileMatcher.Event(103,9,500,0x52));
        trace.add(new ReaderProfileMatcher.Event(103,9,1000,0x52));
        trace.add(new ReaderProfileMatcher.Event(103,9,20000,0x16007));
        List<ReaderProfileMatcher.Event> retained = trace.snapshot();
        assertEquals(List.of(1000L,500L,1000L,20000L), retained.stream()
            .map(ReaderProfileMatcher.Event::micros).toList());
        assertFalse(ProtocolFeatures.completeRequestMatch(retained, List.of(
            new ReaderProfileMatcher.Event(103,9,1000,0x52),
            new ReaderProfileMatcher.Event(103,9,21000,0x16007))));
    }
    @Test public void nativeTraceLearnsDistinctivePhaseAfterPollingTailWithoutOpeningWalletUi() throws Exception {
        f.reader.nativeField(true,SystemClock.elapsedRealtime()); f.idle();
        Broker.source(f.reader,A,"NATIVE_RESULT");
        command(0x26,1000); command(0x50,11000); command(0x60,21000);
        for(int i=0;i<90;i++)command(0x26,31000+i*10000L);
        f.reader.nativeTransaction(new byte[]{1,2,3,4,5},SystemClock.elapsedRealtime()); f.idle();
        f.reader.nativeField(false,SystemClock.elapsedRealtime()); f.idle(); f.waitMs(14000);
        assertEquals(1,f.profiles().size());
        List<ReaderProfileMatcher.Event> learned = f.profiles().get(0).events();
        List<Integer> learnedCommands = learned.stream().map(ReaderProfileMatcher.Event::command).toList();
        assertTrue(learnedCommands.indexOf(0x26)<learnedCommands.indexOf(0x50));
        assertTrue(learnedCommands.indexOf(0x50)<learnedCommands.indexOf(0x16000));
        assertEquals(10000, learned.get(learnedCommands.indexOf(0x16000)).micros()
            - learned.get(learnedCommands.indexOf(0x50)).micros());
        assertFalse(f.profiles().get(0).contact().isEmpty()); assertTrue(f.profiles().get(0).wall()>0);
        assertTrue(Broker.status.getString("readerTrace").contains("未被轮询尾部覆盖"));
    }
    @Test public void pollingOnlyFirstContactCannotInventAcceptanceOrReaderProfile() throws Exception {
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();
        for(int i=0;i<65;i++)command(0x26,1000+i*10000L);
        f.reader.nativeTransaction(new byte[]{1,2,3,4,5},SystemClock.elapsedRealtime());f.idle();
        f.reader.nativeField(false,SystemClock.elapsedRealtime());f.idle();f.waitMs(14000);
        assertTrue(f.profiles().isEmpty()); assertEquals("",get(f.reader,"predictedAid"));
        assertTrue(Broker.status.getString("readerTrace").contains("仅重复轮询"));
    }
    @Test public void retryDoesNotErasePreviouslyLearnedProtocolHistory() throws Exception {
        byte[] p=maturePacket(1000);f.seed(A,p);
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();f.vendor(p);
        assertEquals(A,get(f.reader,"predictedAid"));
        f.waitMs(1);Bundle rejection=new Bundle();rejection.putString("id",UUID.randomUUID().toString());rejection.putString("aid",A);rejection.putString("cause","retry");
        rejection.putLong("at",SystemClock.elapsedRealtime());Broker.rejected.add(rejection);
        set(f.reader,"checked",-1L);f.reader.enabled();
        assertEquals(2,f.profiles().size());assertTrue(f.profiles().stream().allMatch(ReaderProfileMatcher.Profile::settled));
        assertEquals("",get(f.reader,"predictedAid"));
    }
    @Test public void correctionScopeAndProfileProvenanceSurviveReload() throws Exception {
        var p=new ReaderProfileMatcher.Profile(A,ReaderEvidenceTest.scene(1000,10000),true,System.currentTimeMillis(),"session-one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE);
        f.profiles().add(p);invoke(f.reader,"save",new Class<?>[]{});f.profiles().clear();invoke(f.reader,"load",new Class<?>[]{});
        assertEquals(p,f.profiles().get(0));
    }
    @Test public void loadingEstablishedVisitAllowsNextQuietObservationToPromote() throws Exception {
        long wall=((java.util.function.LongSupplier)get(f.smart,"wallClock")).getAsLong();SmartEngine engine=(SmartEngine)get(f.smart,"engine");DailyLearning daily=(DailyLearning)get(f.smart,"daily");
        engine.learn(A,new SmartEngine.Frame(Map.of("w:site",-50),Set.of(),0,9),wall-30000,true,true,true,new EvidenceIdentity("old","old","old-scan","",EvidenceIdentity.Origin.MANUAL,Map.of("w:site","old-scan")));
        invoke(f.smart,"save",new Class<?>[]{});engine.samples.clear();daily.clear();invoke(f.smart,"load",new Class<?>[]{});
        assertEquals(1,engine.samples.size()); assertTrue(LearningMemory.established(engine.samples.get(0)));
        var result=daily.accept(A,new SmartEngine.Frame(Map.of("w:site",-50),Set.of(),1000,9),DailyLearning.Evidence.REPORTED,wall,1000,"new",new EvidenceIdentity("new","new","new-scan","",EvidenceIdentity.Origin.PASSIVE,Map.of("w:site","new-scan")));
        assertEquals(2,result.samples().size());assertFalse(result.trusted());assertTrue(daily.tentative.isEmpty());
    }
    @Test public void cellOnlyVisitStillGetsAuditRecordButNoFalseLearningProgress() throws Exception {
        var scene=new SmartEngine.Frame(Map.of("t:region",-80),Set.of(),SystemClock.elapsedRealtime(),9);
        set(f.smart,"frame",scene);set(f.smart,"tapFrame",scene);
        f.smart.swipe(A);f.idle();f.settleSmart();
        assertTrue(((SmartEngine)get(f.smart,"engine")).samples.isEmpty());
        assertEquals(1,((ObservationLedger)get(f.smart,"observations")).visits.size());
        assertTrue(f.smart.status().getString("learning").contains("缺少可学习"));
    }
}
