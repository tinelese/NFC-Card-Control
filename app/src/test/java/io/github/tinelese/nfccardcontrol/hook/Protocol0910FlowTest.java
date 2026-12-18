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

/** Reconstructs distinct callback streams compatible with the abbreviated 0.9.9 log.
 * HCI pairing counts alone must not distinguish a usable request from a public poll. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Protocol0910FlowTest {
    private static final String A = "0102030405", B = "060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    @Before public void setup() throws Exception {
        advance(20000);
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle();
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
    private void poll(long micros) { packet(9, new byte[]{0x26}, micros); }
    private void request(int operand, long micros) { packet(9, new byte[]{0x60, (byte)operand}, micros); }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, now()); idle();
    }
    private void exploration(String aid) throws Exception {
        String contact = get(reader, "ingressId") + ":" + get(reader, "physicalSession");
        Bundle source = new Bundle(); source.putString("contact", contact); source.putString("aid", aid);
        source.putString("origin", "EXPLORATION"); source.putString("episode", "protocol0910");
        source.putString("epoch", "wallet:0910"); source.putLong("sequence", 1); source.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(source)));
        Broker.config.putString("executionId", "protocol0910"); Broker.config.putString("executionAid", aid);
        Broker.config.putString("executionSession", contact); Broker.config.putString("executionSource", "exploration");
        Broker.config.putString("executionStage", "started"); Broker.config.putString("executionEpoch", "wallet:0910");
        Broker.config.putLong("executionSequence", 2); Broker.config.putLong("executionAt", now());
        set(reader, "checked", -1L); assertTrue(reader.enabled());
    }
    private void quiet() {
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100));
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observed() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    private List<ReaderProfileMatcher.Event> commands(int operand) {
        return List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x26),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16000 + operand));
    }
    private ReaderProfileMatcher.Profile template(String aid, int operand) {
        return new ReaderProfileMatcher.Profile(aid, commands(operand), false, System.currentTimeMillis(),
            "old:" + aid, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private String hciSummary() throws Exception {
        var method = ReaderRuntime.class.getDeclaredMethod("contactHciSummary"); method.setAccessible(true);
        return (String)method.invoke(reader);
    }
    @Test public void newContactClosesTheOldPendingDiagnosticAndCannotCommitItsCard() throws Exception {
        field(true); poll(1000); request(5, 21000); hci(A);
        assertNotNull(get(reader, "pendingTask")); field(false); advance(400); field(true);
        @SuppressWarnings("unchecked") var trace = (ArrayDeque<String>)get(reader, "contactTrace");
        String previous = trace.stream().filter(row -> row.contains("协议#1 ")).findFirst().orElseThrow();
        assertTrue(previous, previous.contains("已取消上次待存关联；未提交"));
        assertTrue(previous, previous.contains("冻结待存=无"));
        assertFalse(previous, previous.contains("等待安静提交"));
        quiet(); assertTrue(observed().isEmpty()); assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
    @Test public void executionResetDoesNotInventAnEarlierCompleteRequestQualification() throws Exception {
        field(true); exploration(B); packet(16, new byte[0], 0); poll(1000); request(6, 21000);
        String detail = (String)get(reader, "matchDetail");
        assertTrue(detail, detail.contains("本次尚未取得完整请求资格"));
        assertFalse(detail, detail.contains("前次请求资格已失效"));
        assertEquals(false, get(reader, "candidateRequestComplete"));
    }
    @Test public void aRealEarlierQualificationIsStillReportedAsInvalidated() throws Exception {
        observed().add(template(A, 5)); observed().add(template(B, 6));
        field(true); poll(1000); request(5, 21000);
        assertEquals(true, get(reader, "candidateRequestComplete"));
        exploration(B); packet(16, new byte[0], 0); poll(1001);
        String detail = (String)get(reader, "matchDetail");
        assertTrue(detail, detail.contains("前次请求资格已失效"));
        assertEquals(false, get(reader, "candidateRequestComplete"));
    }
    @Test public void twoPairedHcisAndExplorationCanCorrectlySaveOnlyPublicPolling() throws Exception {
        field(true); poll(1000); request(5, 21000); hci(A);
        exploration(B); packet(16, new byte[0], 0); poll(1001); hci(B);
        assertEquals(2, ((List<?>)get(reader, "pendingData")).size());
        packet(17, new byte[0], 2000); quiet();
        assertEquals(1, observed().size()); var saved = observed().get(0);
        assertEquals(B, saved.aid()); assertEquals(EvidenceIdentity.Origin.EXPLORATION, saved.origin());
        assertFalse(saved.trialEligible()); assertFalse(saved.settled());
        assertFalse(ProtocolFeatures.hasRequestShape(saved.events()));
        String summary = hciSummary();
        assertTrue(summary, summary.contains("收/接/配=2/2/2"));
        assertTrue(summary, summary.contains("协议片段不足以严格匹配请求"));
        assertTrue(summary, summary.contains(":26@1001"));
        assertTrue(summary, summary.contains("冻结待存=已提交"));
        field(true);
        @SuppressWarnings("unchecked") var trace = (ArrayDeque<String>)get(reader, "contactTrace");
        assertTrue("Committed detail survives the next contact's reset",
            trace.stream().anyMatch(row -> row.contains("协议#1 ") && row.contains(":26@1001")));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
    @Test public void completedExecutedRequestSurvivesLaterPollOnlyHciWithoutGainingSupport() throws Exception {
        field(true); exploration(B); packet(16, new byte[0], 0); poll(1000); request(6, 21000); hci(B);
        var frozen = List.copyOf((List<?>)get(reader, "pendingData"));
        assertEquals("protocol0910", get(reader, "pendingTrialExecutionId"));
        packet(17, new byte[0], 22000); packet(16, new byte[0], 0); poll(1001); hci(B);
        assertEquals(frozen, get(reader, "pendingData"));
        assertEquals("protocol0910", get(reader, "pendingTrialExecutionId")); quiet();
        assertEquals(1, observed().size()); var saved = observed().get(0);
        assertTrue(saved.trialEligible()); assertFalse(saved.settled()); assertEquals(frozen, saved.events());
        assertTrue(ProtocolFeatures.completeRequestMatch(commands(6), saved.events()));
        assertFalse("A different operand remains unknown", ProtocolFeatures.completeRequestMatch(commands(7), saved.events()));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        assertTrue(hciSummary().contains("可试用；门控结果未知"));
    }
    @Test public void preExecutionRequestAndTargetHciCannotManufactureAnExplorationTrial() throws Exception {
        field(true); poll(1000); request(5, 21000); advance(1); exploration(B); hci(B);
        assertNull(get(reader, "pendingTask")); quiet();
        assertTrue(observed().isEmpty()); assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
}
