package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Synthetic native callback streams with a broker execution notice read at HCI time. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ProtocolReplay099FlowTest {
    private static final String A = "0102030405", B = "060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.events = new ArrayList<>();
        Broker.config.putBoolean("enabled", true); Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B)));
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context);
        set(reader, "initState", "初始化完成"); set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
    }
    @After public void cleanup() { assertTrue(reader.retire()); }
    private long now() { return SystemClock.elapsedRealtime(); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void advance(long ms) { org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); }
    private void field(boolean on) { reader.nativeField(on, now()); idle(); }
    private void packet(int kind, byte[] data, long micros) {
        byte[] raw = Repair065Test.packet(kind, kind == 16 || kind == 17 ? 0 : 3, data, micros);
        reader.nativeVendor(raw.length, raw, now()); idle();
    }
    private void poll(long micros) { packet(9, new byte[]{0x52}, micros); }
    private void request(long micros) { packet(9, new byte[]{0x60, 0x27}, micros); }
    private void responses(int count, long micros) {
        for (int i = 0; i < count; i++) { advance(1); packet(8, new byte[]{0}, micros + i); }
    }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, now()); idle();
    }
    private void publishExecution(long at, String origin) throws Exception {
        String contact = get(reader, "ingressId") + ":" + get(reader, "physicalSession");
        Bundle source = new Bundle(); source.putString("contact", contact); source.putString("aid", B);
        source.putString("origin", origin); source.putString("episode", "replay-request");
        source.putString("epoch", "wallet:099"); source.putLong("sequence", 1); source.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(source)));
        Broker.config.putString("executionId", "replay-request"); Broker.config.putString("executionAid", B);
        Broker.config.putString("executionSession", contact);
        Broker.config.putString("executionSource", origin.equals("EXPLORATION") ? "exploration" : "prediction");
        Broker.config.putString("executionStage", "started"); Broker.config.putString("executionEpoch", "wallet:099");
        Broker.config.putLong("executionSequence", 2); Broker.config.putLong("executionAt", at);
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observed() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    private void assertTrialSaved() throws Exception {
        assertEquals(B, get(reader, "pendingAid")); assertEquals(true, get(reader, "pendingTrialOnly"));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100));
        assertEquals(1, observed().size());
        var saved = observed().get(0);
        assertEquals(B, saved.aid()); assertTrue(saved.trialEligible()); assertFalse(saved.settled());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, saved.origin());
        assertEquals("", ReaderProfileMatcher.explicitReference(saved.events(), observed(), B));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        field(true); poll(1000); request(21000);
        assertEquals(B, get(reader, "predictedAid"));
        Bundle candidate = Broker.events.stream().filter(b -> "CANDIDATE".equals(b.getString("type")))
            .reduce((a, b) -> b).orElseThrow();
        assertTrue(candidate.getBoolean("requestComplete")); assertFalse(candidate.getBoolean("evidenceReady"));
        assertEquals(95, candidate.getBundle("matches").getInt(B));
        assertEquals(Set.of(A, B), Set.copyOf(candidate.getStringArrayList("requestEligible")));
    }
    @Test public void responseBatchesCannotEvictARequestBeforeItsExecutionNoticeIsRead() throws Exception {
        field(true); publishExecution(now(), "EXPLORATION");
        responses(70, 100); poll(1000);
        responses(70, 1100); request(21000); long requestAt = now();
        responses(70, 22000);
        assertEquals("The broker notice is still hidden by the bounded config cache", "", get(reader, "executionId"));
        hci(B);
        assertEquals(requestAt, get(reader, "trialLastAt"));
        Object pending = get(reader, "pendingTask"); hci(A);
        assertSame("An old-card HCI cannot replace the executed target", pending, get(reader, "pendingTask"));
        assertTrialSaved();
    }
    @Test public void repeatedPublicPollsKeepTheRealRequestAndDoNotRenewItsMeasurement() throws Exception {
        field(true); publishExecution(now(), "EXPLORATION"); advance(1);
        poll(1000); request(21000); long requestAt = now();
        for (int i = 0; i < 100; i++) { advance(1); poll(22000 + i * 1000L); }
        assertEquals("", get(reader, "executionId")); hci(B);
        assertEquals(requestAt, get(reader, "trialLastAt"));
        assertTrialSaved();
    }
    @Test public void responseClockRollbackCannotDisappearFromTheDelayedCommandReplay() throws Exception {
        field(true); publishExecution(now(), "EXPLORATION"); advance(1); poll(1000);
        packet(8, new byte[]{0}, 10); responses(70, 20); request(21000); hci(B);
        var replay = ((ReaderRuntime.RequestTrace)get(reader, "trialTrace")).snapshot();
        assertFalse(ReaderProfileMatcher.sameTrialProtocol(replay, replay));
        assertNull(get(reader, "pendingTask"));
        packet(16, new byte[0], 0); poll(100000); request(120000); hci(B);
        assertNotNull("A genuinely new whole phase can still pair after the rollback", get(reader, "pendingTask"));
    }
    @Test public void responseRetentionCannotMovePreExecutionCommandsIntoTheNewTarget() throws Exception {
        field(true); poll(1000); request(21000); advance(10);
        publishExecution(now(), "EXPLORATION"); responses(70, 22000); hci(B);
        assertNull(get(reader, "pendingTask"));
        assertTrue(((ReaderRuntime.RequestTrace)get(reader, "trialTrace")).snapshot().isEmpty());
        assertTrue(observed().isEmpty());
    }
    @Test public void retainedResponsesCannotMakeAModelExecutionAnExplorationTrial() throws Exception {
        field(true); publishExecution(now(), "MODEL"); advance(1); poll(1000); request(21000);
        responses(70, 22000); hci(B);
        assertNull(get(reader, "pendingTask"));
        assertTrue(observed().isEmpty()); assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
}
