package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.ReaderCandidates;
import io.github.tinelese.nfccardcontrol.core.Repair065Test;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** HCI-learned, persisted requests enter the real coordinator and deferred backend.
 * Same-card request identity must remain separate from card identity. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class ProtocolEpoch0917Test {
    private static final String CURRENT = "0102030405", TARGET = "060708090A";
    private static final Set<String> CARDS = Set.of(CURRENT, TARGET);
    private ProtocolSelection0913FlowTest flow;
    private ReaderRuntime reader;
    private SmartCoordinator smart;

    @Before public void setup() throws Exception {
        flow = new ProtocolSelection0913FlowTest(); flow.setup();
        reader = (ReaderRuntime)get(flow, "reader"); smart = (SmartCoordinator)get(flow, "smart");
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
    private void learn(int... operands) throws Exception {
        call("learnMeasuredRelation", new Class<?>[]{String.class, String.class, int[].class}, TARGET, "EXPLORATION", operands);
    }
    private Bundle queue() throws Exception {
        call("beginSelection", new Class<?>[]{String.class, String.class}, CURRENT, CURRENT);
        set(get(flow, "executor"), "defer", true);
        call("complete", new Class<?>[]{int.class, int.class}, 0x52, 7);
        assertTrue(candidate().getBoolean("requestComplete")); assertTrue(hardware().isEmpty());
        assertFalse(candidate().getBoolean("evidenceReady"));
        return new Bundle(candidate());
    }
    private static Bundle candidate() { return ProtocolSelection0913FlowTest.Broker.candidate; }
    @SuppressWarnings("unchecked") private List<String> hardware() throws Exception { return (List<String>)get(flow, "hardware"); }
    private void advance(long delay) { ShadowSystemClock.advanceBy(Duration.ofMillis(delay)); }
    private static byte[] poll(long micros) { return Repair065Test.packet(25, 1, new byte[]{0x52}, micros); }
    private static byte[] request(long micros) { return Repair065Test.packet(25, 3, new byte[]{0x60, 7}, micros); }
    private void batch(byte[]... packets) {
        ByteArrayOutputStream joined = new ByteArrayOutputStream(); joined.writeBytes(new byte[]{0, 0, 0, 49, 32, 0});
        for (byte[] packet : packets) joined.write(packet, 6, packet.length - 6);
        byte[] raw = joined.toByteArray(); reader.nativeVendor(raw.length, raw, SystemClock.elapsedRealtime());
        shadowOf(Looper.getMainLooper()).idle();
    }
    private void drain() throws Exception {
        Object executor = get(flow, "executor"); Method drain = executor.getClass().getDeclaredMethod("drain"); drain.setAccessible(true);
        drain.invoke(executor); shadowOf(Looper.getMainLooper()).idle();
    }
    private void assertCancelled() throws Exception {
        drain(); assertTrue("The old request must not enter the hardware backend", hardware().isEmpty());
        ActivationController controller = (ActivationController)get(flow, "controller");
        assertFalse(controller.snapshot().getBundle("last").getBoolean("activationStarted"));
    }

    @Test public void sameCardDifferentCompleteSequenceCreatesANewEpochAndRevokesTheQueuedRequest() throws Exception {
        learn(7); learn(7, 7); Bundle issued = queue();
        // Simulate provider authority changing before its async wallet notification.
        ProtocolSelection0913FlowTest.Broker.receiver = null;
        advance(10); batch(poll(41000), request(61000), request(81000));
        assertEquals(TARGET, candidate().getString("value")); assertTrue(candidate().getBoolean("requestComplete"));
        assertTrue(candidate().getLong("requestEpoch") > issued.getLong("requestEpoch"));
        assertTrue(candidate().getLong("revision") > issued.getLong("revision"));
        assertEquals(SystemClock.elapsedRealtime(), candidate().getLong("requestQualifiedAt"));
        assertEquals(SystemClock.elapsedRealtime(), candidate().getLong("requestObservedAt"));
        assertFalse(candidate().getBoolean("evidenceReady"));
        assertCancelled();
    }

    @Test public void repeatedWholeUnitsPreserveEpochAndReachTheBackendWithoutMaturingTheLearnedTrial() throws Exception {
        learn(7); Bundle issued = queue();
        advance(10); batch(poll(41000), request(61000), poll(81000), request(101000));
        assertEquals(issued.getLong("requestEpoch"), candidate().getLong("requestEpoch"));
        assertEquals(issued.getLong("revision"), candidate().getLong("revision"));
        assertEquals(issued.getLong("requestQualifiedAt"), candidate().getLong("requestQualifiedAt"));
        assertEquals(SystemClock.elapsedRealtime(), candidate().getLong("requestObservedAt"));
        assertFalse(candidate().getBoolean("evidenceReady"));
        advance(455); drain();
        call("assertTrialDelivered", new Class<?>[]{String.class}, TARGET);
        String diagnostic = (String)get(smart, "tapDecisionDetail");
        assertTrue(diagnostic.contains("/revision=")); assertTrue(diagnostic.contains("/requestObservedAt="));
    }

    @Test public void aProducerCannotRebindTheSameEpochToAnotherCard() throws Exception {
        learn(7); Bundle issued = queue();
        Bundle altered = new Bundle(issued), matches = new Bundle(); matches.putInt(CURRENT, 95);
        altered.putString("value", CURRENT); altered.putBundle("matches", matches);
        altered.putLong("revision", issued.getLong("revision") + 1);
        ProtocolSelection0913FlowTest.Broker.candidate = new Bundle(altered);
        smart.nativeEvent(altered); shadowOf(Looper.getMainLooper()).idle();
        ReaderCandidates candidates = (ReaderCandidates)get(smart, "readerCandidates");
        assertNull(candidates.completeRequestLease(CURRENT, issued.getString("session"), CARDS, SystemClock.elapsedRealtime()));
        assertTrue(candidates.snapshot(CARDS, SystemClock.elapsedRealtime()).isEmpty());
        assertCancelled();
    }

    @Test public void alternatingTypeAReceiveFormatsCannotExhaustTheNextRequestsTraceOrRenewByPollingAlone() throws Exception {
        learn(7); Bundle issued = queue();
        byte[][] polls = new byte[65][];
        for (int index = 0; index < polls.length; index++) polls[index] = Repair065Test.packet(25,
            index % 2 == 0 ? 1 : 3, new byte[]{0x52}, 31000 + index * 1000L);
        advance(6); batch(polls);
        assertEquals(issued.getLong("requestObservedAt"), candidate().getLong("requestObservedAt"));
        assertEquals(issued.getLong("requestEpoch"), candidate().getLong("requestEpoch"));
        advance(4); batch(poll(115000), request(135000));
        assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals(issued.getLong("requestEpoch"), candidate().getLong("requestEpoch"));
        assertEquals(SystemClock.elapsedRealtime(), candidate().getLong("requestObservedAt"));
        advance(455); drain(); call("assertTrialDelivered", new Class<?>[]{String.class}, TARGET);
    }
}
