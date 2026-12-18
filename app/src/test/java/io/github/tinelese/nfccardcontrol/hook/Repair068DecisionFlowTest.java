package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;
import static org.junit.Assert.*;

/** Locked-device controller replay. Input features are synthetic, not recovered raw reader packets. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Repair068DecisionFlowTest {
    private final Repair066FlowTest fixture = new Repair066FlowTest();
    private Review060RegressionTest f;
    private List<String> activations;
    @Before public void setup()throws Exception {
        fixture.setup(); f=(Review060RegressionTest)get(fixture,"f");activations=(List<String>)get(fixture,"activations");
        set(f.smart,"actual",B);
        ((SmartEngine)get(f.smart,"engine")).samples.clear();
    }
    @After public void cleanup() { fixture.cleanup(); }
    private void firstNativeContact() throws Exception {
        // Review060 supplies an already active synthetic tap. Start this integration
        // case from no contact and forward the reader's real RF identity unchanged.
        ((RfSession)get(f.smart,"rfSession")).finish();
        ((TapExplorer)get(f.smart,"explorer")).reset();
        set(f.smart,"rfActive",false);set(f.smart,"tapSerial",0L);set(f.smart,"handledTap",0L);
        f.reader.nativeField(true,SystemClock.elapsedRealtime());f.idle();
        Bundle on=Broker.events.stream().filter(e->"RF_ON".equals(e.getString("type"))).reduce((a,b)->b).orElseThrow();
        assertFalse(on.getString("session","").isEmpty());
        f.smart.nativeEvent(new Bundle(on));f.idle();
        assertEquals(1L,get(f.smart,"tapSerial"));
        assertEquals(on.getString("session"),get(f.smart,"nativeSessionKey"));
    }
    @Test public void noEvidenceFirstContactDoesNotInventSuccessAndRealRetapStillSwitches()throws Exception {
        f.smart.nativeEvent(f.event("RF_OFF",""));f.idle();f.waitMs(1000);
        f.smart.nativeEvent(f.event("RF_ON",""));f.idle();f.waitMs(500);
        f.smart.nativeEvent(f.event("HCI",B));f.idle();f.waitMs(1000);
        assertTrue(activations.isEmpty()); assertEquals(B,get(f.smart,"actual"));
        f.smart.nativeEvent(f.event("RF_OFF",""));f.idle();f.waitMs(3000);
        f.smart.nativeEvent(f.event("RF_ON",""));f.idle();f.waitMs(1500);
        assertEquals(List.of(A),activations);assertEquals(A,get(f.smart,"actual"));
        assertEquals(0L,get(f.smart,"parsedSuccesses"));
    }
    @Test public void independentlyLearnedReaderCanExecuteOnFirstContactWhileLocked()throws Exception {
        byte[] packet=maturePacket(1000);
        f.seed(A,packet);
        firstNativeContact();f.vendor(packet);
        Bundle candidate=Broker.events.stream().filter(e->"CANDIDATE".equals(e.getString("type"))&&A.equals(e.getString("value"))).reduce((a,b)->b).orElseThrow();
        assertEquals(95,candidate.getBundle("matches").getInt(A));
        assertFalse("Opaque timing evidence uses the compatibility window",candidate.getBoolean("evidenceReady"));
        assertEquals(get(f.smart,"nativeSessionKey"),candidate.getString("session"));
        assertFalse(candidate.getString("measurement","").isEmpty());
        Broker.candidate=new Bundle(candidate); // The execution guard rereads the provider's current snapshot.
        f.smart.nativeEvent(new Bundle(candidate));f.idle();
        f.waitMs(649);assertTrue("Independent opaque evidence still needs its stabilization window",activations.isEmpty());
        f.waitMs(1);
        assertEquals(List.of(A),activations);assertEquals(A,get(f.smart,"actual"));
        assertEquals(1L,get(f.smart,"tapSerial"));
        assertEquals(0L,get(f.smart,"parsedSuccesses"));
    }
    @Test public void legacyShortRequestShapeCannotExecuteOnFirstContactByItself()throws Exception {
        var phase=List.of(new ReaderProfileMatcher.Event(103,9,1000,0x26),new ReaderProfileMatcher.Event(103,9,11000,0x50),new ReaderProfileMatcher.Event(103,9,21000,0x60));
        for(int i=0;i<2;i++)f.profiles().add(new ReaderProfileMatcher.Profile(A,phase,true,System.currentTimeMillis()-30000+i*20000,"visit"+i, io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        firstNativeContact();
        f.vendor(Repair065Test.packet(9,3,new byte[]{0x26},1000));
        f.vendor(Repair065Test.packet(9,3,new byte[]{0x50,0},11000));
        f.vendor(Repair065Test.packet(9,3,new byte[]{0x60,0},21000));
        Bundle candidate=Broker.events.stream().filter(e->"CANDIDATE".equals(e.getString("type"))).reduce((a,b)->b).orElseThrow();
        assertEquals("",candidate.getString("value"));
        assertEquals("Legacy opcode overlap remains visible but cannot become a unique target",80,candidate.getBundle("matches").getInt(A));
        assertFalse(candidate.getBoolean("evidenceReady"));
        Broker.candidate=new Bundle(candidate);
        f.smart.nativeEvent(new Bundle(candidate));f.idle();f.waitMs(1500);
        assertTrue(activations.isEmpty());assertEquals(B,get(f.smart,"actual"));
        assertEquals(0L,get(f.smart,"parsedSuccesses"));
    }
}
