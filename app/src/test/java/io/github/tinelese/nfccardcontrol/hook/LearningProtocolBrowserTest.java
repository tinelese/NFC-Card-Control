package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.FrameworkResultReceiver;
import io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher;
import io.github.tinelese.nfccardcontrol.core.ReaderLearningHistory;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Protocol presentation preserves native evidence and waits only on an RPC worker. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36, shadows=FrameworkResultReceiver.class)
public class LearningProtocolBrowserTest {
    static final String A = "0102030405", B = "0102030406", C = "0102030407";
    static final String ID = "protocol:original-reader", CONTACT = "original-contact";
    static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card(A, "公司", true, ""),
        new SmartEngine.Card(B, "车辆", true, ""), new SmartEngine.Card(C, "仓库", true, ""));
    public static class Broker extends ContentProvider {
        static Bundle state, original, submitted, cached;
        static String submitCode;
        static boolean sendReply;
        static int submissions, queries, peeks;
        @Override public boolean onCreate() { return true; }
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("peek")) { peeks++; return new Bundle(state); }
            if (method.equals("readerLearningSubmit")) {
                submissions++; submitted = new Bundle(extras); Bundle accepted = new Bundle(); accepted.putString("code", submitCode);
                if (!submitCode.equals("QUEUED")) return accepted;
                accepted.putString("controlId", "control-for-this-request"); accepted.putLong("expiresAt", SystemClock.elapsedRealtime() + 15000);
                Bundle result = new Bundle(original); result.putString("code", "RESULT"); result.putString("controlId", "control-for-this-request");
                result.putString("recordId", extras.getString("recordId")); result.putString("action", extras.getString("action"));
                result.putLong("generation", extras.getLong("generation")); result.putBoolean("success", true);
                result.putString("outcome", extras.getString("action").equals("detail") ? "detail" : extras.getString("action").equals("revoke") ? "revoked" : "restored");
                if (!extras.getString("action").equals("detail")) {
                    result.putLong("revision", extras.getLong("expectedRevision") + 1);
                    result.putString("status", extras.getString("action").equals("revoke") ? "withdrawn" : "active");
                }
                result.putBoolean("eventsTruncated", false); cached = result;
                if (sendReply) extras.getParcelable("reply", ResultReceiver.class).send(0, new Bundle(result));
                return accepted;
            }
            if (method.equals("readerLearningResult")) { queries++; return cached == null ? new Bundle() : new Bundle(cached); }
            return new Bundle();
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues value) { return null; }
        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues value, String selection, String[] args) { return 0; }
    }
    /** Exercise the real Provider contract while assigning the two cross-process UID roles. */
    public static class ProviderBridge extends Broker {
        static EnvironmentProvider delegate;
        static Bundle nativeIdentity;
        static String oldEpochCode, completionCode;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            int before = Binder.getCallingUid();
            try {
                ShadowBinder.setCallingUid(1027);
                Bundle response = delegate.call(method, arg, extras);
                if (!method.equals("readerLearningSubmit") || !"QUEUED".equals(response.getString("code"))) return response;
                ShadowBinder.setCallingUid(1028);
                Bundle config = delegate.call("readerConfig", null, nativeIdentity);
                Bundle command = config.<Bundle>getParcelableArrayList("readerLearningControls").get(0);
                Bundle result = new Bundle(original); result.putAll(nativeIdentity);
                for (String key : List.of("controlId", "recordId", "aid", "contact", "action")) result.putString(key, command.getString(key));
                result.putLong("generation", command.getLong("generation")); result.putBoolean("success", true); result.putString("outcome", "detail");
                Bundle old = new Bundle(result); old.putString("readerLearningEpoch", "old-runtime");
                oldEpochCode = delegate.call("readerLearningControlResult", null, old).getString("code");
                completionCode = delegate.call("readerLearningControlResult", null, result).getString("code");
                return response;
            } finally { ShadowBinder.setCallingUid(before); }
        }
    }
    Context context; ExecutorService rpc;
    @Before public void setup() {
        context = RuntimeEnvironment.getApplication(); rpc = Executors.newSingleThreadExecutor(r -> new Thread(r, "history-rpc-test"));
        Broker.original = raw(); Broker.state = new Bundle(); Broker.state.putLong("readerLearningGeneration", 7);
        Broker.state.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(new Bundle(Broker.original))));
        Broker.submitted = null; Broker.cached = null; Broker.submitCode = "QUEUED"; Broker.sendReply = true;
        Broker.submissions = Broker.queries = Broker.peeks = 0;
        var provider = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
    }
    @After public void cleanup() { rpc.shutdownNow(); }
    static Bundle raw() {
        long wall = System.currentTimeMillis() - 2000;
        Bundle row = new Bundle(); row.putString("id", ID); row.putString("aid", A); row.putString("contact", CONTACT);
        row.putString("collection", "profiles"); row.putLong("wall", wall); row.putLong("lastSeen", wall + 500);
        row.putString("status", "active"); row.putString("reason", ""); row.putLong("revision", 3); row.putString("source", "MANUAL");
        row.putBoolean("settled", true); row.putBoolean("trialEligible", false); row.putInt("eventCount", 2); row.putBoolean("eventsTruncated", false);
        row.putString("protocolEvents", "1: 技术103/事件9 @1000μs 0x52 起点\n2: 技术103/事件9 @21000μs 0x16027 +20000μs");
        row.putString("technologies", "[103]"); row.putString("commands", "{0x52=1, 0x16027=1}"); row.putString("intervals", "起点、+20000μs");
        row.putParcelableArrayList("conflicts", new ArrayList<>()); row.putBoolean("conflictsComplete", true); return row;
    }
    Bundle onRpc(Callable<Bundle> work) throws Exception { return rpc.submit(work).get(5, TimeUnit.SECONDS); }
    @Test public void metadataUsesStableProtocolIdentityAndMapsWithdrawalWithoutChangingOriginal() {
        Bundle original = raw(); original.putString("status", "withdrawn");
        Bundle row = LearningProtocolBrowser.metadata(original, CARDS);
        assertEquals(ID, row.getString("id")); assertEquals("protocol", row.getString("kind")); assertEquals("公司", row.getString("name"));
        assertEquals("revoked", row.getString("status")); assertFalse(row.getBoolean("canRevoke")); assertTrue(row.getBoolean("canRestore"));
        assertEquals(original.getLong("wall"), row.getLong("wall")); assertEquals("MANUAL", row.getString("source"));
        assertTrue(original.getBoolean("settled")); assertEquals("withdrawn", original.getString("status"));
    }
    @Test public void observationsAwaitEvidenceAndExpiredTrialsAreMarkedExpired() {
        Bundle row = raw(); row.putBoolean("settled", false); row.putString("source", "UNATTRIBUTED");
        assertEquals("pending", LearningProtocolBrowser.metadata(row, CARDS).getString("status"));
        row.putBoolean("trialEligible", true); row.putString("source", "EXPLORATION");
        long old = System.currentTimeMillis() - ReaderProfileMatcher.TRIAL_MAX_AGE_MS - 1000;
        row.putLong("wall", old); row.putLong("lastSeen", old);
        assertEquals("expired", LearningProtocolBrowser.metadata(row, CARDS).getString("status"));
        assertEquals(old, row.getLong("wall"));
    }
    @Test public void recordShowsActualProtocolFieldsAndDoesNotConvertHciToAdmission() {
        Bundle original = raw(), record = LearningProtocolBrowser.record(original, CARDS);
        ArrayList<Bundle> clues = record.getParcelableArrayList("clues"); assertEquals(1, clues.size());
        Bundle reader = clues.get(0); assertEquals("reader", reader.getString("id")); assertEquals("读卡器", reader.getString("title"));
        assertEquals(2, reader.getInt("eventCount")); assertTrue(record.getBoolean("detailComplete"));
        ArrayList<Bundle> entries = reader.getParcelableArrayList("entries");
        Map<String,String> fields = new HashMap<>();
        for (Bundle entry : entries) for (Bundle field : entry.<Bundle>getParcelableArrayList("fields")) fields.put(field.getString("label"), field.getString("value"));
        assertEquals(original.getString("protocolEvents"), fields.get("原生协议事件"));
        assertEquals(original.getString("commands"), fields.get("命令指纹及次数"));
        assertEquals(original.getString("intervals"), fields.get("事件间隔"));
        assertTrue(fields.get("确认范围").contains("不代表门禁已放行"));
    }
    @Test public void conflictNamesComeOnlyFromExactNativeRivals() {
        Bundle raw = raw(); raw.putString("status", "quarantined");
        Bundle metadata = LearningProtocolBrowser.metadata(raw, CARDS);
        assertEquals("conflict", metadata.getString("status"));
        assertTrue("A quarantined restoration can be revoked", metadata.getBoolean("canRevoke"));
        assertTrue(metadata.getBoolean("canRestore"));
        Bundle rival = new Bundle(); rival.putString("id", "protocol:other-contact"); rival.putString("aid", B); rival.putString("reason", "原生模板精确重叠");
        raw.putParcelableArrayList("conflicts", new ArrayList<>(List.of(rival)));
        ArrayList<Bundle> conflicts = LearningProtocolBrowser.record(raw, CARDS).getParcelableArrayList("conflicts");
        assertEquals(1, conflicts.size()); assertEquals(B, conflicts.get(0).getString("aid")); assertEquals("车辆", conflicts.get(0).getString("name"));
        assertNotEquals(C, conflicts.get(0).getString("aid"));
        raw.remove("conflicts"); raw.putBoolean("conflictsComplete", false);
        Bundle unknown = LearningProtocolBrowser.record(raw, CARDS);
        assertTrue(unknown.getParcelableArrayList("conflicts").isEmpty()); assertFalse(unknown.getBoolean("detailComplete"));
    }
    @Test public void backgroundRequestUsesFreshGenerationAndReceivesFlatNativeResult() throws Exception {
        Bundle result = onRpc(() -> LearningProtocolBrowser.request(context, Broker.original, "detail", 3));
        assertEquals("RESULT", result.getString("code")); assertEquals("detail", result.getString("outcome"));
        assertEquals(2, result.getInt("eventCount")); assertEquals(7, Broker.submitted.getLong("generation"));
        assertEquals(ID, Broker.submitted.getString("recordId")); assertNotNull(Broker.submitted.getParcelable("reply", ResultReceiver.class));
        assertEquals(0, Broker.queries); assertEquals(1, Broker.submissions);
    }
    @Test public void completedResultCanBeReadWhenReceiverDeliveryIsMissed() throws Exception {
        Broker.sendReply = false;
        Bundle result = onRpc(() -> LearningProtocolBrowser.request(context, Broker.original, "revoke", 3));
        assertEquals("revoked", result.getString("outcome")); assertTrue(result.getBoolean("success")); assertEquals(1, Broker.queries);
    }
    @Test public void staleSnapshotIsRejectedBeforeAnyNativeMutationRequest() throws Exception {
        Bundle latest = new Bundle(Broker.original); latest.putLong("revision", 4);
        Broker.state.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(latest)));
        Bundle result = onRpc(() -> LearningProtocolBrowser.request(context, Broker.original, "restore", 3));
        assertEquals("STALE", result.getString("code")); assertEquals(0, Broker.submissions);
    }
    @Test public void unavailableFullQueryKeepsSummaryMarkedIncomplete() throws Exception {
        Broker.submitCode = "BUSY";
        Bundle detail = onRpc(() -> LearningProtocolBrowser.detail(context, Broker.original, CARDS, 3));
        assertFalse(detail.getBoolean("detailComplete")); assertEquals("BUSY", detail.getString("detailCode"));
        assertTrue(detail.getString("detail").contains("暂未读全")); assertEquals(Broker.original.getLong("wall"), detail.getLong("wall"));
        assertEquals(ID, detail.getString("id"));
    }
    @Test public void uiAndSmartWorkerCannotWaitOrSubmitProtocolControls() throws Exception {
        assertEquals("WRONG_THREAD", LearningProtocolBrowser.request(context, Broker.original, "detail", 3).getString("code"));
        ExecutorService smart = Executors.newSingleThreadExecutor(r -> new Thread(r, "NfcSmartLearning"));
        try {
            assertEquals("WRONG_THREAD", smart.submit(() -> LearningProtocolBrowser.request(context, Broker.original, "revoke", 3))
                .get(1, TimeUnit.SECONDS).getString("code"));
        } finally { smart.shutdownNow(); }
        assertEquals(0, Broker.submissions); assertEquals(0, Broker.peeks);
    }
    @Test public void missingGenerationAndInvalidActionFailBeforeSubmission() throws Exception {
        Broker.state.remove("readerLearningGeneration");
        assertEquals("NOT_READY", onRpc(() -> LearningProtocolBrowser.request(context, Broker.original, "detail", 3)).getString("code"));
        assertEquals("INVALID", onRpc(() -> LearningProtocolBrowser.request(context, Broker.original, null, 3)).getString("code"));
        assertEquals(0, Broker.submissions);
    }
    @Test public void nativeDetailRecomputesOnlyActualLiveRivalsForThisQuarantinedRecord() throws Exception {
        ReaderRuntime runtime = new ReaderRuntime(getClass().getClassLoader());
        var field = ReaderRuntime.class.getDeclaredField("learningHistory"); field.setAccessible(true);
        ReaderLearningHistory history = (ReaderLearningHistory)field.get(runtime);
        List<ReaderProfileMatcher.Event> events = List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16027));
        long wall = System.currentTimeMillis() - 1000;
        var a = new ReaderProfileMatcher.Profile(A, events, true, wall, "a", EvidenceIdentity.Origin.MANUAL);
        var b = new ReaderProfileMatcher.Profile(B, events, true, wall, "b", EvidenceIdentity.Origin.MANUAL);
        var c = new ReaderProfileMatcher.Profile(C, List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16028)), true, wall, "c", EvidenceIdentity.Origin.MANUAL);
        history.retain("profiles", a); history.retain("profiles", b); history.retain("profiles", c);
        var quarantined = history.control(history.get(ReaderLearningHistory.id("profiles", a)), "quarantined", "待复核", "restore-control", "conflict");
        var read = ReaderRuntime.class.getDeclaredMethod("learningRow", ReaderLearningHistory.Row.class, int.class); read.setAccessible(true);
        Bundle detail = (Bundle)read.invoke(runtime, quarantined, 60);
        ArrayList<Bundle> rivals = detail.getParcelableArrayList("conflicts");
        assertEquals(1, rivals.size()); assertEquals(B, rivals.get(0).getString("aid")); assertTrue(detail.getBoolean("conflictsComplete"));
        history.withdraw("profiles", b, "已撤回对手");
        Bundle updated = (Bundle)read.invoke(runtime, quarantined, 60);
        assertTrue(updated.getParcelableArrayList("conflicts").isEmpty()); assertTrue(updated.getBoolean("conflictsComplete"));
        Bundle preview = (Bundle)read.invoke(runtime, quarantined, 8);
        assertFalse(preview.getBoolean("conflictsComplete"));
    }
    @Test public void actualProviderDeliversParcelReceiverOnlyForCurrentNativeEpoch() throws Exception {
        for (String name : List.of(Contract.WALLET, Contract.NFC)) {
            android.content.pm.PackageInfo pkg = new android.content.pm.PackageInfo(); pkg.packageName = name;
            pkg.applicationInfo = new android.content.pm.ApplicationInfo(); pkg.applicationInfo.packageName = name;
            pkg.applicationInfo.uid = name.equals(Contract.WALLET) ? 1027 : 1028;
            shadowOf(context.getPackageManager()).installPackage(pkg);
        }
        context.getSharedPreferences("reader_config", 0).edit().clear().putLong("generation", 7).commit();
        ProviderBridge.delegate = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ProviderBridge.nativeIdentity = new Bundle(); ProviderBridge.nativeIdentity.putString("readerLearningEpoch", "current-native");
        ProviderBridge.nativeIdentity.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos());
        ProviderBridge.nativeIdentity.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        ShadowBinder.setCallingUid(1028);
        assertEquals("OK", ProviderBridge.delegate.call("readerInit", null, ProviderBridge.nativeIdentity).getString("code"));
        Bundle admitted = ProviderBridge.delegate.call("readerConfig", null, ProviderBridge.nativeIdentity);
        assertTrue("The current native publisher must complete its schema handshake before publishing history", admitted.getBoolean("readerLearningAccepted"));
        assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, admitted.getInt("candidateSchema", -1));
        Bundle published = new Bundle(ProviderBridge.nativeIdentity); published.putLong("readerLearningRevision", 3);
        published.putLong("readerLearningGeneration", 7); published.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(Broker.original)));
        assertEquals("OK", ProviderBridge.delegate.call("readerStatus", null, published).getString("code"));
        var bridge = Robolectric.buildContentProvider(ProviderBridge.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, bridge);
        Bundle result = onRpc(() -> LearningProtocolBrowser.request(context, Broker.original, "detail", 3));
        assertEquals("STALE", ProviderBridge.oldEpochCode); assertEquals("OK", ProviderBridge.completionCode);
        assertEquals("RESULT", result.getString("code")); assertEquals("detail", result.getString("outcome"));
        assertEquals("current-native", result.getString("readerLearningEpoch")); assertEquals(3, result.getLong("revision"));
        assertEquals(Broker.original.getString("protocolEvents"), result.getString("protocolEvents"));
        assertTrue(ProviderBridge.delegate.call("readerConfig", null, ProviderBridge.nativeIdentity).getParcelableArrayList("readerLearningControls").isEmpty());
    }
}
