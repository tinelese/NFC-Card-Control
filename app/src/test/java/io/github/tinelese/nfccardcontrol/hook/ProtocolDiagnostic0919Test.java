package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Repair065Test;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Existing HCI/quiet/persistence fixture -> NativeLx -> request publication ->
 * actual coordinator admission -> deferred backend. No profile or candidate is
 * fabricated. The opaque payload is synthetic; only its 25/104/0 shape is logged. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class ProtocolDiagnostic0919Test {
    private static final String CURRENT = "0102030405", TARGET = "060708090A";
    private ProtocolSelection0913FlowTest flow;
    private ReaderRuntime reader;

    @Before public void setup() throws Exception {
        flow = new ProtocolSelection0913FlowTest(); flow.setup();
        reader = (ReaderRuntime)get(flow, "reader");
    }
    @After public void cleanup() { if (flow != null) flow.cleanup(); }
    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = ProtocolSelection0913FlowTest.class.getDeclaredMethod(name, types); method.setAccessible(true);
        try { return method.invoke(flow, args); }
        catch (InvocationTargetException error) {
            if (error.getCause() instanceof Error assertion) throw assertion;
            if (error.getCause() instanceof Exception failure) throw failure;
            throw error;
        }
    }
    private Object call(String name) throws Exception { return call(name, new Class<?>[0]); }
    private static Bundle candidate() { return ProtocolSelection0913FlowTest.Broker.candidate; }
    @SuppressWarnings("unchecked") private List<String> hardware() throws Exception { return (List<String>)get(flow, "hardware"); }
    private void advance(long millis) { ShadowSystemClock.advanceBy(Duration.ofMillis(millis)); }
    private void opaque(long micros) {
        byte[] packet = Repair065Test.packet(25, 4, new byte[]{0x60, 0x2c}, micros);
        reader.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime());
        shadowOf(Looper.getMainLooper()).idle();
    }
    private Bundle queue() throws Exception {
        call("queueVehicle");
        assertTrue(candidate().getBoolean("requestComplete")); assertEquals(TARGET, candidate().getString("value"));
        return new Bundle(candidate());
    }
    private void sameRequest(Bundle issued) throws Exception {
        assertEquals(TARGET, candidate().getString("value")); assertTrue(candidate().getBoolean("requestComplete"));
        for (String key : List.of("revision", "requestEpoch", "requestQualifiedAt", "requestObservedAt"))
            assertEquals("Unknown RX must not alter or renew " + key, issued.getLong(key), candidate().getLong(key));
        // Inspect the producer too: an unpublished mutation must not hide behind
        // an unchanged provider snapshot.
        assertEquals(issued.getLong("requestEpoch"), (long)get(reader, "requestEpoch"));
        assertEquals(issued.getLong("requestObservedAt"), (long)get(reader, "requestObservedAt"));
        assertFalse(candidate().getBoolean("evidenceReady"));
    }
    private void drain() throws Exception {
        Object executor = get(flow, "executor"); Method drain = executor.getClass().getDeclaredMethod("drain");
        drain.setAccessible(true); drain.invoke(executor); shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void opaque104KeepsTheOriginalCapabilityThroughDelayedBackendAdmission() throws Exception {
        Bundle issued = queue();
        advance(9); opaque(30000); sameRequest(issued);
        advance(11); opaque(41000); sameRequest(issued);
        assertTrue(hardware().isEmpty());
        advance(445); drain();
        call("assertTrialDelivered", new Class<?>[]{String.class}, TARGET);
    }

    @Test public void opaque104CannotRenewTheOriginalRequestBeyondItsExpiry() throws Exception {
        Bundle issued = queue();
        advance(9); opaque(30000); sameRequest(issued);
        advance(991); opaque(1021000); sameRequest(issued);
        advance(501); opaque(1522000);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(-1, candidate().getLong("requestObservedAt"));
        assertEquals(-1L, (long)get(reader, "requestObservedAt"));
        drain(); assertTrue(hardware().isEmpty());
        ActivationController controller = (ActivationController)get(flow, "controller");
        assertFalse(controller.snapshot().getBundle("last").getBoolean("activationStarted"));
    }

    @Test public void opaque104AloneCannotCreateARequestOrAnEpochDespiteLearnedTemplates() throws Exception {
        call("learnFloorsAndParking");
        call("beginSelection", new Class<?>[]{String.class, String.class}, CURRENT, CURRENT);
        long before = (long)get(reader, "requestEpoch");
        opaque(1000); advance(9); opaque(10000);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(-1L, (long)get(reader, "requestObservedAt"));
        assertEquals(-1L, (long)get(reader, "requestQualifiedAt"));
        assertEquals(before, (long)get(reader, "requestEpoch"));
        assertTrue(hardware().isEmpty());
    }
}
