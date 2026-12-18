package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Repair065Test;
import io.github.tinelese.nfccardcontrol.core.TapExplorer;
import java.io.ByteArrayOutputStream;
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

/** Actual learned NativeLx requests -> coordinator -> delayed activation backend.
 * The earlier fixture builds every protocol row through source/HCI/quiet/reload;
 * no candidate or profile is fabricated here. Arrival offsets model the reported
 * 6-10 ms withdrawal versus a 465 ms activation delay, not a captured vendor dump. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class ProtocolLease0916FlowTest {
    private static final String TARGET = "060708090A";
    private ProtocolSelection0913FlowTest flow;
    private ReaderRuntime reader;
    private long issuedAt;
    private Bundle issued;

    @Before public void setup() throws Exception {
        flow = new ProtocolSelection0913FlowTest(); flow.setup();
        reader = (ReaderRuntime)get(flow, "reader");
        call("queueVehicle");
        issued = new Bundle(candidate()); issuedAt = SystemClock.elapsedRealtime();
        assertTrue(issued.getBoolean("requestComplete")); assertEquals(TARGET, issued.getString("value"));
        assertFalse(issued.getBoolean("evidenceReady")); assertTrue(hardware().isEmpty());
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
    private void at(long offset) {
        long delay = issuedAt + offset - SystemClock.elapsedRealtime();
        assertTrue("Offsets must describe a monotonic arrival timeline", delay >= 0);
        ShadowSystemClock.advanceBy(Duration.ofMillis(delay));
    }
    private void packet(int kind, int technology, byte[] data, long micros) {
        batch(Repair065Test.packet(kind, technology, data, micros));
    }
    private void batch(byte[]... packets) {
        ByteArrayOutputStream joined = new ByteArrayOutputStream(); joined.writeBytes(new byte[]{0, 0, 0, 49, 32, 0});
        for (byte[] packet : packets) joined.write(packet, 6, packet.length - 6);
        byte[] raw = joined.toByteArray(); reader.nativeVendor(raw.length, raw, SystemClock.elapsedRealtime());
        shadowOf(Looper.getMainLooper()).idle();
    }
    private void poll(long micros) { packet(25, 1, new byte[]{0x52}, micros); }
    private void drain() throws Exception {
        Object executor = get(flow, "executor"); Method drain = executor.getClass().getDeclaredMethod("drain"); drain.setAccessible(true);
        drain.invoke(executor); shadowOf(Looper.getMainLooper()).idle();
    }
    private void sameCapability() {
        Bundle current = candidate();
        assertEquals(TARGET, current.getString("value")); assertTrue(current.toString(), current.getBoolean("requestComplete"));
        for (String key : List.of("revision", "requestEpoch", "requestQualifiedAt", "requestObservedAt"))
            assertEquals("Metadata/polls must not replace or renew " + key, issued.getLong(key), current.getLong(key));
        assertFalse(current.getBoolean("evidenceReady"));
    }
    private void cancelled() throws Exception {
        drain(); assertTrue("Contradictory or expired authority must never enter the backend", hardware().isEmpty());
        ActivationController controller = (ActivationController)get(flow, "controller");
        assertFalse(controller.snapshot().getBundle("last").getBoolean("activationStarted"));
    }

    @Test public void nonRxActivationMetadataAndPublicTailKeepTheOriginalRequestUntilDelayedBackendRuns() throws Exception {
        at(6); packet(12, 4, new byte[]{0}, 27000); sameCapability();
        at(10); poll(31000); sameCapability();
        at(16); packet(8, 7, new byte[]{0x60, 0x55}, 37000); sameCapability();
        at(20); packet(9, 3, new byte[]{1, 2, 3, 4}, 41000); sameCapability();
        for (int offset = 30; offset <= 450; offset += 30) { at(offset); poll(21000L + offset * 1000); sameCapability(); }
        assertTrue(hardware().isEmpty());
        at(465); drain();
        call("assertTrialDelivered", new Class<?>[]{String.class}, TARGET);
        assertEquals(1, hardware().size());
    }

    @Test public void aMixedMetadataBatchCannotHideANewContradictoryReceivedOperand() throws Exception {
        at(6); batch(Repair065Test.packet(12, 4, new byte[]{0}, 27000),
            Repair065Test.packet(8, 7, new byte[]{0}, 28000),
            Repair065Test.packet(25, 3, new byte[]{0x60, 0x55}, 29000));
        assertFalse(candidate().getBoolean("requestComplete")); cancelled();
    }

    @Test public void aDifferentReceivedTechnologyStillRevokesEvenWithoutADecodedOperand() throws Exception {
        at(6); packet(9, 7, new byte[]{1, 2}, 27000);
        assertFalse(candidate().getBoolean("requestComplete")); cancelled();
    }

    @Test public void anUnanchoredRepeatedAccessStillCannotBorrowThePreviousAnchor() throws Exception {
        at(6); packet(25, 3, new byte[]{0x60, 0x27}, 27000);
        assertFalse(candidate().getBoolean("requestComplete")); cancelled();
    }

    @Test public void aNewPhaseWithAnUnanchoredAccessStillWithdrawsTheOldCapability() throws Exception {
        at(6); batch(Repair065Test.packet(16, 0, new byte[0], 0),
            Repair065Test.packet(25, 3, new byte[]{0x60, 0x27}, 1000));
        assertFalse(candidate().getBoolean("requestComplete")); cancelled();
    }

    @Test public void aRealRfDepartureCannotBeHiddenByTheOldRequestAndPublicTail() throws Exception {
        at(6); packet(12, 4, new byte[]{0}, 27000); sameCapability();
        reader.nativeField(false, SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        at(6 + TapExplorer.MIN_OFF_MS + 1);
        reader.nativeField(true, SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idle();
        assertNotEquals(issued.getString("session"), get(get(flow, "smart"), "nativeSessionKey")); cancelled();
    }

    @Test public void metadataAndPollsNeverExtendTheOriginal1500msCapability() throws Exception {
        at(6); packet(12, 4, new byte[]{0}, 27000); sameCapability();
        at(1000); poll(1021000); sameCapability();
        at(1501); poll(1522000);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(-1, candidate().getLong("requestObservedAt")); cancelled();
    }
}
