package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Diagnostics distinguish ingress, target admission and actual pairing without granting evidence. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
@LooperMode(LooperMode.Mode.PAUSED)
public class ReaderHciDiagnostics095Test {
    private static final String A = "0102030405", B = "060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config, status;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerConfig".equals(method)) return readConfig(config, extras);
            if ("readerStatus".equals(method)) {
                status = new Bundle(extras); return statusReceipt(extras);
            }
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            return new Bundle();
        }
    }
    private ReaderRuntime reader;
    private Context context;
    private long packetClock = 1000, sourceSequence;

    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.status = new Bundle(); Broker.events = new ArrayList<>();
        Broker.config.putBoolean("enabled", true); Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B)));
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        reader = new ReaderRuntime(getClass().getClassLoader());
        set(reader, "context", context); set(reader, "initState", "初始化完成");
        set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
    }
    @After public void cleanup() { if (reader != null) assertTrue(reader.retire()); }
    private long now() { return SystemClock.elapsedRealtime(); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void advance(long millis) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis)); }
    private void field(boolean on) { reader.nativeField(on, now()); idle(); }
    private String contact() throws Exception { return get(reader, "ingressId") + ":" + get(reader, "physicalSession"); }
    private void source(String aid, String origin) throws Exception {
        Bundle row = new Bundle(); row.putString("contact", contact()); row.putString("aid", aid);
        row.putString("origin", origin); row.putString("episode", "diagnostics:" + (++sourceSequence));
        row.putString("epoch", "wallet:diagnostics"); row.putLong("sequence", sourceSequence); row.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(row)));
    }
    private void execute(String aid) throws Exception {
        source(aid, "EXPLORATION");
        Broker.config.putString("executionId", "diagnostics:" + sourceSequence);
        Broker.config.putString("executionAid", aid); Broker.config.putString("executionSource", "exploration");
        Broker.config.putString("executionStage", "started"); Broker.config.putString("executionSession", contact());
        Broker.config.putString("executionEpoch", "wallet:diagnostics");
        Broker.config.putLong("executionSequence", sourceSequence); Broker.config.putLong("executionAt", now());
        set(reader, "checked", -1L); assertTrue(reader.enabled());
    }
    private byte[] aid(String text) {
        byte[] result = new byte[text.length() / 2];
        for (int i = 0; i < result.length; i++) result[i] = (byte)Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        return result;
    }
    private void hci(String value, long at) { reader.nativeTransaction(aid(value), new byte[]{4, 5, 6}, at); idle(); }
    private void packet(int kind, byte[] data) {
        byte[] packet = Repair065Test.packet(kind, kind == 16 || kind == 17 ? 0 : 3, data, packetClock);
        packetClock += 20000; reader.nativeVendor(packet.length, packet, now()); idle();
    }
    private void commands() { packet(9, new byte[]{0x52}); packet(9, new byte[]{0x60, 0x27}); }
    private Bundle status() throws Exception {
        Method publish = ReaderRuntime.class.getDeclaredMethod("publish", boolean.class);
        publish.setAccessible(true); publish.invoke(reader, true); return Broker.status;
    }
    private String trace() throws Exception { return status().getString("readerTrace", ""); }
    private void assertCounts(String counts) throws Exception { assertTrue(trace(), trace().contains("HCI " + counts)); }
    private void assertNoSamples() throws Exception {
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        assertTrue(((List<?>)get(reader, "observedProfiles")).isEmpty());
    }

    @Test public void receiptAndTargetAdmissionDoNotImplyAProtocolPair() throws Exception {
        field(true); advance(20); hci(A, now());
        assertCounts("收/接/配=1/1/0，拒卡/旧时/执行=0/0/0");
        assertTrue(trace().contains(A + " +20ms 目标已接收"));
        assertTrue(trace().contains("冻结待存=无")); assertNull(get(reader, "pendingTask")); assertNoSamples();
        Bundle published = Broker.events.stream().filter(e -> "HCI".equals(e.getString("type"))).findFirst().orElseThrow();
        assertEquals(Set.of("type", "value", "at", "session", "revision", "readerLearningGeneration", "fingerprint"), published.keySet());
        commands();
        assertCounts("收/接/配=1/1/1，拒卡/旧时/执行=0/0/0");
        assertNotNull(get(reader, "pendingTask")); assertNoSamples();
    }

    @Test public void missingOversizedAndUnknownAidNeverBorrowThePredictedTarget() throws Exception {
        field(true); commands(); set(reader, "predictedAid", A);
        reader.nativeTransaction(null, new byte[]{4, 5, 6}, now()); idle();
        assertTrue(trace().contains("末HCI=AID长度=0"));
        reader.nativeTransaction(new byte[33], new byte[]{4, 5, 6}, now()); idle();
        assertTrue(trace().contains("末HCI=AID长度=33"));
        hci("1011121314", now());
        assertCounts("收/接/配=3/0/0，拒卡/旧时/执行=3/0/0");
        assertTrue(trace().contains("不在普通卡集合")); assertTrue(trace().contains("本次未接收目标HCI"));
        assertFalse(trace().contains("1011121314"));
        assertEquals("", get(reader, "nativeHciAid")); assertNull(get(reader, "pendingTask"));
        field(false); advance(DailyLearning.QUIET_MS + 100); assertNoSamples();
    }

    @Test public void oldHciReportsItsRejectionAndPreservesTheAcceptedPair() throws Exception {
        field(true); long started = now(); source(B, "MANUAL"); commands(); advance(20); hci(B, now());
        Object pending = get(reader, "pendingTask"), data = get(reader, "pendingData");
        assertNotNull(pending);
        hci(A, started - 1); assertTrue(trace().contains("早于本次接触"));
        assertTrue(trace().contains(A + " -1ms"));
        hci(A, started + 1); assertTrue(trace().contains("早于已接收HCI"));
        assertCounts("收/接/配=3/1/1，拒卡/旧时/执行=0/2/0");
        assertSame(pending, get(reader, "pendingTask")); assertSame(data, get(reader, "pendingData"));
        assertEquals(B, get(reader, "nativeHciAid")); assertTrue(trace().contains("已接收=" + B + " +20ms"));
        assertEquals(1, Broker.events.stream().filter(e -> "HCI".equals(e.getString("type"))).count());
        field(false); advance(DailyLearning.QUIET_MS + 100);
        assertEquals(1, ((List<?>)get(reader, "profiles")).size());
    }

    @Test public void executionRejectionsRemainObservableWithoutPairing() throws Exception {
        field(true); advance(10); long oldAt = now(); advance(10); execute(B); commands();
        hci(A, now()); assertTrue(trace().contains("执行目标不符"));
        hci(B, oldAt); assertTrue(trace().contains("早于执行边界"));
        assertCounts("收/接/配=2/0/0，拒卡/旧时/执行=0/0/2");
        assertTrue(trace().contains("本次未接收目标HCI"));
        assertEquals("", get(reader, "nativeHciAid")); assertNull(get(reader, "pendingTask"));
        // Existing behavior still publishes these raw exchanges, without a target learning lease.
        assertEquals(2, Broker.events.stream().filter(e -> "HCI".equals(e.getString("type"))).count());
        field(false); advance(DailyLearning.QUIET_MS + 100); assertNoSamples();
    }

    @Test public void trailingPhaseClearKeepsAcceptedFactAndFrozenObservation() throws Exception {
        field(true); execute(B); packet(16, new byte[0]); commands(); advance(20); hci(B, now());
        Object pending = get(reader, "pendingTask"), data = get(reader, "pendingData");
        assertNotNull(pending); packet(17, new byte[0]);
        assertEquals("", get(reader, "nativeHciAid"));
        assertSame(pending, get(reader, "pendingTask")); assertSame(data, get(reader, "pendingData"));
        assertCounts("收/接/配=1/1/1，拒卡/旧时/执行=0/0/0");
        assertTrue(trace().contains("已接收=" + B + " +20ms"));
        assertTrue(trace().contains("当前阶段等待HCI（协议阶段变化）"));
        assertTrue(trace().contains("冻结待存=" + B + " 阶段配对"));
        field(false); advance(DailyLearning.QUIET_MS + 100);
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        assertEquals(1, ((List<?>)get(reader, "observedProfiles")).size());
        assertTrue(trace().contains("冻结待存=已提交"));
    }

    @Test public void eachRealContactHasItsOwnCountsWhileTotalsAndHistoryRemain() throws Exception {
        field(true); hci(A, now()); field(false); advance(TapExplorer.MIN_OFF_MS + 1); field(true);
        String rows = trace(); String current = rows.substring(rows.lastIndexOf('\n') + 1);
        assertTrue(rows.contains("协议#1")); assertTrue(rows.contains("HCI 收/接/配=1/1/0"));
        assertTrue(current.contains("协议#2")); assertTrue(current.contains("HCI 收/接/配=0/0/0"));
        assertTrue(current.contains("本次未接收目标HCI"));
        assertTrue(status().getString("readerResult").contains("HCI累计 收/接/配=1/1/0"));
        assertNoSamples();
    }

    @Test public void repeatedAcceptedCallbacksStillCommitOnlyOneProductionSample() throws Exception {
        field(true); source(A, "MANUAL"); commands(); hci(A, now()); hci(A, now());
        assertCounts("收/接/配=2/2/2，拒卡/旧时/执行=0/0/0");
        field(false); advance(DailyLearning.QUIET_MS + 100);
        assertEquals(1, ((List<?>)get(reader, "profiles")).size());
        assertTrue(((List<?>)get(reader, "observedProfiles")).isEmpty());
        assertFalse(trace().contains(HciFingerprint.of(aid(A), new byte[]{4, 5, 6})));
    }

    @Test public void clearDoesNotCarryAcceptedFactsIntoTheNextContact() throws Exception {
        field(true); commands(); hci(A, now()); assertNotNull(get(reader, "pendingTask"));
        Broker.config.putLong("generation", 1); set(reader, "checked", -1L); assertTrue(reader.enabled());
        assertNull(get(reader, "pendingTask")); assertNoSamples();
        advance(10); field(true);
        String rows = trace(); String current = rows.substring(rows.lastIndexOf('\n') + 1);
        assertTrue(current.contains("HCI 收/接/配=0/0/0")); assertTrue(current.contains("本次未接收目标HCI"));
        assertFalse(current.contains("已接收=")); assertNoSamples();
    }
}
