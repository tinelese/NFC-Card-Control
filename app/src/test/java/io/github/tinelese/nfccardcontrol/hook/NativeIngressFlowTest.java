package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.FusionAndNativeTest;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class NativeIngressFlowTest {
    static final String AID = "0102030405";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static List<Bundle> events; static Bundle status;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerEvent")) events.add(new Bundle(extras));
            if (method.equals("readerStatus")) status = new Bundle(extras);
            return super.call(method, arg, extras);
        }
    }
    ReaderRuntime runtime; Handler worker;
    Object get(String name) throws Exception { Field f = ReaderRuntime.class.getDeclaredField(name); f.setAccessible(true); return f.get(runtime); }
    void set(String name, Object value) throws Exception { Field f = ReaderRuntime.class.getDeclaredField(name); f.setAccessible(true); f.set(runtime,value); }
    @Before public void setup() throws Exception {
        Broker.enabled = true; Broker.generation = 0; Broker.rejected = new ArrayList<>(); Broker.events = new ArrayList<>(); Broker.status = new Bundle(); Broker.resetSources();
        var provider = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        runtime = new ReaderRuntime(getClass().getClassLoader());
        set("context", RuntimeEnvironment.getApplication()); set("initState", "初始化完成"); set("featureState", "false");
        runtime.startNative("test native ingress"); worker = (Handler)get("nativeWorker"); idle();
    }
    void idle() { shadowOf(worker.getLooper()).idle(); }
    @After public void cleanup() { assertTrue(runtime.retire()); }
    void field(boolean on) { runtime.nativeField(on, SystemClock.elapsedRealtime()); idle(); }
    void vendor(long base) { byte[] data = Review060RegressionTest.maturePacket(base); runtime.nativeVendor(data.length, data, SystemClock.elapsedRealtime()); idle(); }
    void transaction() { runtime.nativeTransaction(new byte[]{1,2,3,4,5}, SystemClock.elapsedRealtime()); idle(); }
    void settle() throws Exception { Broker.source(runtime, AID, "NATIVE_RESULT"); field(false); shadowOf(worker.getLooper()).idleFor(Duration.ofSeconds(14)); }
    @Test public void optionalXiaomiBranchDisabledStillCollectsAssociatesAndSelects() throws Exception {
        field(true); vendor(1000); transaction(); settle();
        assertEquals(1, ((List<?>)get("profiles")).size());
        field(false); shadowOf(worker.getLooper()).idleFor(Duration.ofMillis(500));
        field(true); vendor(80000); transaction(); settle();
        assertEquals(2, ((List<?>)get("profiles")).size());
        field(false); shadowOf(worker.getLooper()).idleFor(Duration.ofMillis(500));
        field(true); vendor(150000);
        assertTrue(Broker.events.stream().anyMatch(e -> e.getString("type").equals("CANDIDATE") && AID.equals(e.getString("value"))));
        assertEquals(1, ((List<?>)get("scenes")).size());
        transaction(); settle();
        assertEquals("A recommendation without actual activation does not suppress independent learning", 3, ((List<?>)get("profiles")).size());
        assertTrue(((List<?>)get("observedProfiles")).isEmpty());
    }
    @Test public void hciWithoutVendorFeaturesRemainsObservableButCannotInventReaderIdentity() throws Exception {
        field(true); transaction(); settle();
        assertEquals(1L, get("hciEvents")); assertTrue(((List<?>)get("profiles")).isEmpty());
        assertFalse(Broker.events.stream().anyMatch(e -> e.getString("type").equals("CANDIDATE")));
        assertEquals("初始化完成", Broker.status.getString("readerInit"));
    }
    @Test public void malformedVendorDataCannotCreateProfilesAndRetirementCancelsDelayedLearning() throws Exception {
        field(true); runtime.nativeVendor(4, new byte[4], SystemClock.elapsedRealtime()); idle();
        assertEquals(1L, get("nativeMalformed")); vendor(1000); transaction();
        Runnable pending = (Runnable)get("pendingTask");
        assertTrue(runtime.retire()); pending.run(); assertTrue(((List<?>)get("profiles")).isEmpty());
    }
}
