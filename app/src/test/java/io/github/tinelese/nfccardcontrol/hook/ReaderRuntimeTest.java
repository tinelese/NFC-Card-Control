package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Current NativeNfcManager ingress, including cases formerly exercised through the removed detector adapter. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ReaderRuntimeTest {
    NativeIngressFlowTest f;
    @Before public void setup() throws Exception { f=new NativeIngressFlowTest();f.setup(); }
    @After public void cleanup() { f.cleanup(); }
    private List<?> profiles() throws Exception { return (List<?>)f.get("profiles"); }
    private void opaque(long base) {
        byte[] data=Arrays.copyOf(Review060RegressionTest.maturePacket(base),6+4*7);
        f.runtime.nativeVendor(data.length,data,SystemClock.elapsedRealtime());f.idle();
    }
    @Test public void twoNativeAssociationsAllowUniqueMatchAndControlledContactCannotTrain() throws Exception {
        f.field(true);f.vendor(1000);f.transaction();f.settle();assertEquals(1,profiles().size());
        f.field(true);f.vendor(1000000);f.transaction();f.settle();assertEquals(2,profiles().size());
        f.field(true);f.vendor(2000000);assertEquals(NativeIngressFlowTest.AID,f.get("predictedAid"));
        ReaderAssociationFlowTest.Broker.source(f.runtime,NativeIngressFlowTest.AID,"MODEL");
        f.transaction();f.field(false);shadowOf(f.worker.getLooper()).idleFor(Duration.ofSeconds(14));
        assertEquals(2,profiles().size());
        Method load=ReaderRuntime.class.getDeclaredMethod("load");load.setAccessible(true);
        profiles().clear();load.invoke(f.runtime);assertEquals(2,profiles().size());
    }
    @Test public void twoShortOpaqueContactsAreRetainedWithoutDirectSelectionPermission() throws Exception {
        f.field(true);opaque(1000);f.transaction();f.settle();
        f.field(true);opaque(1000000);f.transaction();f.settle();assertEquals(2,profiles().size());
        f.field(true);opaque(2000000);assertEquals("",f.get("predictedAid"));
    }
    @Test public void disabledNativeObserverCannotCreateCandidateOrLearning() throws Exception {
        NativeIngressFlowTest.Broker.enabled=false;f.set("checked",-1L);
        f.field(true);f.vendor(1000);f.transaction();f.field(false);
        shadowOf(f.worker.getLooper()).idleFor(Duration.ofSeconds(14));assertTrue(profiles().isEmpty());
        assertEquals("",f.get("predictedAid"));assertTrue(NativeIngressFlowTest.Broker.events.isEmpty());
        NativeIngressFlowTest.Broker.enabled=true;
        shadowOf(f.worker.getLooper()).idleFor(Duration.ofSeconds(4));
        f.field(true);f.vendor(1000000);f.transaction();f.settle();assertEquals(1,profiles().size());
    }
}
