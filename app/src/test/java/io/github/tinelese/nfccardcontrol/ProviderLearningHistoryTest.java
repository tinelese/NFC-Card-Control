package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Provider capabilities, lifecycle boundaries and bounded asynchronous protocol controls. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36, shadows=FrameworkResultReceiver.class)
public class ProviderLearningHistoryTest {
    static final int WALLET_UID = 1027, NFC_UID = 1028;
    static final String AID = "0102030405", RECORD = "protocol:record-one", CONTACT = "contact-one";
    EnvironmentProvider provider;
    Context context;
    Bundle publisher;
    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("reader_config", 0).edit().clear().commit();
        install(Contract.WALLET, WALLET_UID); install(Contract.NFC, NFC_UID);
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        publisher = identity("native-first", SystemClock.elapsedRealtimeNanos());
        assertEquals("OK", nfc("readerInit", publisher).getString("code"));
        assertTrue(nfc("readerConfig", publisher).getBoolean("readerLearningAccepted"));
    }
    void install(String name, int uid) {
        PackageInfo pkg = new PackageInfo(); pkg.packageName = name; pkg.applicationInfo = new ApplicationInfo();
        pkg.applicationInfo.packageName = name; pkg.applicationInfo.uid = uid;
        shadowOf(context.getPackageManager()).installPackage(pkg);
    }
    Bundle call(int uid, String method, Bundle extras) { ShadowBinder.setCallingUid(uid); return provider.call(method, null, extras); }
    Bundle wallet(String method, Bundle extras) { return call(WALLET_UID, method, extras); }
    Bundle nfc(String method, Bundle extras) { return call(NFC_UID, method, extras); }
    static Bundle identity(String epoch, long started) {
        Bundle data = new Bundle(); data.putString("readerLearningEpoch", epoch); data.putLong("readerLearningStarted", started);
        data.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA); return data;
    }
    Bundle request(String action) {
        Bundle request = new Bundle(); request.putString("recordId", RECORD); request.putString("aid", AID); request.putString("contact", CONTACT);
        request.putString("action", action); request.putLong("expectedRevision", 1); request.putLong("generation", 0); return request;
    }
    Bundle read(String id) { Bundle request = new Bundle(); request.putString("controlId", id); return wallet("readerLearningResult", request); }
    ArrayList<Bundle> pending() { return nfc("readerConfig", publisher).getParcelableArrayList("readerLearningControls"); }
    Bundle result(Bundle command, String outcome) {
        Bundle result = new Bundle(publisher);
        for (String key : List.of("controlId", "recordId", "aid", "contact", "action")) result.putString(key, command.getString(key));
        result.putLong("generation", command.getLong("generation")); result.putString("outcome", outcome); result.putString("reason", "reviewed");
        result.putBoolean("success", Set.of("revoked", "restored", "detail").contains(outcome));
        result.putString("status", outcome.equals("restored") || outcome.equals("detail") ? "active" : outcome.equals("conflict") ? "quarantined" : "withdrawn");
        result.putLong("revision", 2); return result;
    }
    Bundle row(long revision, String status) {
        Bundle row = new Bundle(); row.putString("id", RECORD); row.putString("aid", AID); row.putString("contact", CONTACT);
        row.putString("collection", "profiles"); row.putLong("wall", 1000); row.putLong("lastSeen", 1500);
        row.putString("status", status); row.putString("reason", ""); row.putLong("revision", revision); row.putString("source", "MANUAL");
        row.putBoolean("settled", true); row.putBoolean("trialEligible", false); row.putInt("eventCount", 2); row.putBoolean("eventsTruncated", false);
        row.putString("protocolEvents", "1: 0x52\n2: 0x16027"); row.putString("technologies", "[103]");
        row.putString("commands", "{0x52=1,0x16027=1}"); row.putString("intervals", "起点、+20000μs"); return row;
    }
    Bundle status(long revision, long generation, boolean includeRows) {
        Bundle status = new Bundle(publisher); status.putLong("readerLearningRevision", revision); status.putLong("readerLearningGeneration", generation);
        status.putString("readerResult", "current diagnostics");
        if (includeRows) status.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(row(revision, "active")))); return status;
    }
    @Test public void capabilitiesNeverGrantBroadSystemOrOwnUidAccess() {
        for (int uid : new int[]{23456, android.os.Process.SYSTEM_UID, android.os.Process.myUid()}) {
            if (uid == WALLET_UID || uid == NFC_UID) continue;
            for (String method : List.of("readerLearningSubmit", "readerLearningResult", "readerLearningControlResult", "readerInit"))
                assertThrows(SecurityException.class, () -> call(uid, method, new Bundle()));
        }
        assertThrows(SecurityException.class, () -> wallet("readerLearningControlResult", new Bundle()));
        assertThrows(SecurityException.class, () -> nfc("readerLearningSubmit", request("revoke")));
    }
    @Test public void idleSubmitNotifiesAndResultReceiverMatchesReadableResult() {
        List<Bundle> replies = new ArrayList<>(); int[] notified = {0};
        ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) { notified[0]++; }
        };
        context.getContentResolver().registerContentObserver(Uri.parse("content://" + EnvironmentProvider.AUTHORITY + "/reader-learning"), false, observer);
        Bundle input = request("revoke"); input.putParcelable("reply", new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle data) { replies.add(new Bundle(data)); }
        });
        Bundle submitted = wallet("readerLearningSubmit", input); assertEquals("QUEUED", submitted.getString("code"));
        shadowOf(Looper.getMainLooper()).idle(); assertEquals(1, notified[0]);
        String id = submitted.getString("controlId"); assertEquals("PENDING", read(id).getString("code"));
        Bundle command = pending().get(0); assertEquals(id, command.getString("controlId")); assertFalse(command.containsKey("reply"));
        assertEquals(SystemClock.elapsedRealtime() + 15000, command.getLong("expiresAt"));
        assertEquals("OK", nfc("readerLearningControlResult", result(command, "revoked")).getString("code"));
        shadowOf(Looper.getMainLooper()).idle(); assertEquals(1, replies.size());
        assertEquals("RESULT", replies.get(0).getString("code")); assertEquals("revoked", read(id).getString("outcome"));
        assertTrue(read(id).getBoolean("success")); assertTrue(pending().isEmpty());
        context.getContentResolver().unregisterContentObserver(observer);
    }
    @Test public void invalidFieldsAndStaleGenerationNeverEnterJournal() {
        for (String field : List.of("recordId", "aid", "contact", "action", "expectedRevision", "generation")) {
            Bundle invalid = request("revoke"); invalid.remove(field); assertEquals("INVALID", wallet("readerLearningSubmit", invalid).getString("code"));
        }
        Bundle wrongType = request("revoke"); wrongType.putString("expectedRevision", "1");
        assertEquals("INVALID", wallet("readerLearningSubmit", wrongType).getString("code"));
        Bundle wrongReply = request("revoke"); wrongReply.putString("reply", "not a receiver");
        assertEquals("INVALID", wallet("readerLearningSubmit", wrongReply).getString("code"));
        Bundle injected = request("revoke"); injected.putString("controlId", "chosen-by-caller");
        assertEquals("INVALID", wallet("readerLearningSubmit", injected).getString("code"));
        Bundle stale = request("revoke"); stale.putLong("generation", 1);
        assertEquals("STALE_GENERATION", wallet("readerLearningSubmit", stale).getString("code")); assertTrue(pending().isEmpty());
    }
    @Test public void queuedControlsExpireBeforeNativeCanReadThem() {
        Bundle submitted = wallet("readerLearningSubmit", request("restore")); String id = submitted.getString("controlId");
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(15001));
        Bundle result = read(id); assertEquals("RESULT", result.getString("code")); assertEquals("expired", result.getString("outcome"));
        assertFalse(result.getBoolean("success")); assertTrue(pending().isEmpty());
    }
    @Test public void resultAtDeadlineExpiresEvenWhenHandlerHasNotDispatched() {
        Bundle submitted = wallet("readerLearningSubmit", request("restore"));
        String id = submitted.getString("controlId");
        Bundle answer = result(pending().get(0), "restored");
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(
                submitted.getLong("expiresAt") - SystemClock.elapsedRealtime()));
        assertEquals("MISSING", nfc("readerLearningControlResult", answer).getString("code"));
        assertEquals("expired", read(id).getString("outcome"));
        assertFalse(read(id).getBoolean("success"));
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("expired", read(id).getString("outcome"));
    }
    @Test public void pollingPendingControlsKeepsTheEarliestTimerAndAdvancesAfterCompletion() throws Exception {
        String first = wallet("readerLearningSubmit", request("restore")).getString("controlId");
        var field = EnvironmentProvider.class.getDeclaredField("learningExpiryTask"); field.setAccessible(true);
        Object timer = field.get(provider); assertNotNull(timer);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25));
        Bundle next = request("restore"); next.putString("recordId", "protocol:record-two");
        String second = wallet("readerLearningSubmit", next).getString("controlId");
        for (int i = 0; i < 10; i++) {
            assertEquals(2, pending().size());
            assertEquals("PENDING", read(second).getString("code"));
            assertSame(timer, field.get(provider));
        }
        assertEquals("OK", nfc("readerLearningControlResult", result(pending().get(0), "restored")).getString("code"));
        assertEquals("restored", read(first).getString("outcome"));
        assertNotSame(timer, field.get(provider));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(15000));
        assertEquals("expired", read(second).getString("outcome"));
        assertNull(field.get(provider));
    }
    @Test public void mismatchedOrOldPublisherResultCannotCompleteCurrentRequest() {
        String id = wallet("readerLearningSubmit", request("restore")).getString("controlId"); Bundle command = pending().get(0);
        Bundle forged = result(command, "restored"); forged.putString("contact", "other-contact");
        assertEquals("INVALID", nfc("readerLearningControlResult", forged).getString("code")); assertEquals("PENDING", read(id).getString("code"));
        Bundle old = result(command, "restored"); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));
        publisher = identity("native-next", SystemClock.elapsedRealtimeNanos()); assertEquals("OK", nfc("readerInit", publisher).getString("code"));
        assertEquals("STALE", nfc("readerLearningControlResult", old).getString("code")); assertEquals("PENDING", read(id).getString("code"));
        assertEquals("A new epoch has not yet completed the config handshake", "STALE",
            nfc("readerLearningControlResult", result(command, "restored")).getString("code"));
        assertTrue(nfc("readerConfig", publisher).getBoolean("readerLearningAccepted"));
        assertEquals("OK", nfc("readerLearningControlResult", result(command, "restored")).getString("code"));
    }
    @Test public void statusDeltasPreserveRowsAndOlderRevisionCannotOverwriteThem() {
        assertEquals("OK", nfc("readerStatus", status(4, 0, true)).getString("code"));
        Bundle delta = status(4, 0, false); delta.putString("readerResult", "new diagnostics");
        assertEquals("OK", nfc("readerStatus", delta).getString("code"));
        Bundle current = wallet("peek", null); assertEquals("new diagnostics", current.getString("readerResult"));
        assertEquals(1, current.getParcelableArrayList("readerLearningRows").size());
        assertEquals("STALE", nfc("readerStatus", status(3, 0, true)).getString("code"));
        Bundle changedAtSameRevision = status(4, 0, true);
        changedAtSameRevision.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(row(4, "withdrawn"))));
        assertEquals("STALE", nfc("readerStatus", changedAtSameRevision).getString("code"));
        assertEquals(4, nfc("readerConfig", publisher).getLong("readerLearningKnownRevision"));
        assertEquals("MISSING_ROWS", nfc("readerStatus", status(5, 0, false)).getString("code"));
    }
    @Test public void clearCancelsRequestsNotifiesIdleRuntimeAndRejectsOldGenerationStatus() {
        int[] notifications = {0};
        ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) { notifications[0]++; }
        };
        context.getContentResolver().registerContentObserver(Uri.parse("content://" + EnvironmentProvider.AUTHORITY + "/reader-learning"), false, observer);
        List<Bundle> replies = new ArrayList<>(); Bundle input = request("revoke");
        input.putParcelable("reply", new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle data) { replies.add(data); }
        });
        String id = wallet("readerLearningSubmit", input).getString("controlId"); Bundle lateResult = result(pending().get(0), "revoked");
        Bundle old = status(1, 0, true); assertEquals("OK", nfc("readerStatus", old).getString("code"));
        wallet("readerClear", null); shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2, notifications[0]);
        assertEquals("cleared", replies.get(0).getString("outcome")); assertEquals("MISSING", read(id).getString("code"));
        assertTrue(pending().isEmpty()); assertEquals(-1, nfc("readerConfig", publisher).getLong("readerLearningKnownRevision"));
        assertEquals(1, nfc("readerConfig", publisher).getLong("generation"));
        assertEquals("STALE", nfc("readerStatus", old).getString("code"));
        assertEquals("MISSING", nfc("readerLearningControlResult", lateResult).getString("code"));
        assertFalse(wallet("peek", null).containsKey("readerLearningRows"));
        context.getContentResolver().unregisterContentObserver(observer);
    }
    @Test public void newProviderOrPublisherRequestsCompleteHistoryAgain() {
        assertEquals("OK", nfc("readerStatus", status(8, 0, true)).getString("code")); Bundle oldPublisher = new Bundle(publisher);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1)); publisher = identity("new-runtime", SystemClock.elapsedRealtimeNanos());
        assertEquals(-1, nfc("readerConfig", publisher).getLong("readerLearningKnownRevision"));
        Bundle oldStatus = status(20, 0, true); oldStatus.putAll(oldPublisher);
        assertEquals("STALE", nfc("readerStatus", oldStatus).getString("code"));
        assertEquals("OK", nfc("readerStatus", status(2, 0, true)).getString("code"));
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        assertEquals(-1, nfc("readerConfig", publisher).getLong("readerLearningKnownRevision"));
        assertEquals("OK", nfc("readerStatus", status(2, 0, true)).getString("code"));
    }
    @Test public void detailResultKeepsOriginalEvidenceWithoutPersistentWrites() {
        var prefs = context.getSharedPreferences("reader_config", 0); Map<String,?> before = new HashMap<>(prefs.getAll());
        String id = wallet("readerLearningSubmit", request("detail")).getString("controlId"); Bundle answer = result(pending().get(0), "detail");
        answer.putAll(row(1, "active"));
        assertEquals("OK", nfc("readerLearningControlResult", answer).getString("code"));
        Bundle received = read(id); assertEquals("detail", received.getString("outcome")); assertEquals(1000, received.getLong("wall"));
        assertEquals(2, received.getInt("eventCount")); assertEquals(before, prefs.getAll());
    }
    @Test public void pendingAndCompletedCachesAreBoundedAtThirtyTwo() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 32; i++) ids.add(wallet("readerLearningSubmit", request("revoke")).getString("controlId"));
        assertEquals("BUSY", wallet("readerLearningSubmit", request("revoke")).getString("code")); assertEquals(32, pending().size());
        for (Bundle command : new ArrayList<>(pending())) assertEquals("OK", nfc("readerLearningControlResult", result(command, "revoked")).getString("code"));
        String newest = wallet("readerLearningSubmit", request("revoke")).getString("controlId");
        assertEquals("OK", nfc("readerLearningControlResult", result(pending().get(0), "revoked")).getString("code"));
        assertEquals("MISSING", read(ids.get(0)).getString("code")); assertEquals("RESULT", read(newest).getString("code"));
    }

    @Test public void schemaTwoControlReceiptsCompleteAllBusinessOutcomesAndDeliverToTheWallet() {
        var prefs = context.getSharedPreferences("reader_config", 0); Map<String,?> before = new HashMap<>(prefs.getAll());
        List<Bundle> callbacks = new ArrayList<>();
        for (String outcome : List.of("revoked", "restored", "detail", "conflict", "stale", "missing", "invalid", "expired")) {
            String action = outcome.equals("revoked") ? "revoke" : outcome.equals("detail") ? "detail" : "restore";
            Bundle input = request(action);
            input.putParcelable("reply", new ResultReceiver(new Handler(Looper.getMainLooper())) {
                @Override protected void onReceiveResult(int code, Bundle data) { callbacks.add(data); }
            });
            Bundle submitted = wallet("readerLearningSubmit", input); assertEquals("QUEUED", submitted.getString("code"));
            String id = submitted.getString("controlId"); ArrayList<Bundle> commands = pending(); assertEquals(1, commands.size());
            Bundle answer = result(commands.get(0), outcome);
            if (outcome.equals("detail")) {
                answer.putAll(row(1, "active")); answer.putParcelableArrayList("conflicts", new ArrayList<>());
                answer.putBoolean("conflictsComplete", true);
            } else if (outcome.equals("conflict")) {
                Bundle rival = new Bundle(); rival.putString("id", "other-record"); rival.putString("aid", "060708090A");
                rival.putString("reason", "known competing request");
                answer.putParcelableArrayList("conflicts", new ArrayList<>(List.of(rival))); answer.putBoolean("conflictsComplete", true);
            } else if (!Set.of("revoked", "restored").contains(outcome)) {
                answer.putString("status", ""); answer.putLong("revision", -1);
            }
            assertTrue(answer.get("candidateSchema") instanceof Integer);
            assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, answer.getInt("candidateSchema"));
            assertEquals(outcome, "OK", nfc("readerLearningControlResult", answer).getString("code"));
            shadowOf(Looper.getMainLooper()).idle(); Bundle delivered = callbacks.get(callbacks.size() - 1), polled = read(id);
            for (Bundle completed : List.of(delivered, polled)) {
                assertEquals("RESULT", completed.getString("code")); assertEquals(id, completed.getString("controlId"));
                assertEquals(outcome, completed.getString("outcome")); assertEquals(answer.getBoolean("success"), completed.getBoolean("success"));
                assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, completed.getInt("candidateSchema"));
            }
            assertTrue(pending().isEmpty());
        }
        assertEquals(8, callbacks.size()); assertEquals(before, prefs.getAll());
    }

    @Test public void controlReceiptsRequireTypedSchemaAndExactCurrentPublisherWithoutCompletingThePendingCommand() {
        String id = wallet("readerLearningSubmit", request("restore")).getString("controlId");
        Bundle accepted = result(pending().get(0), "restored");
        List<java.util.function.Consumer<Bundle>> malformed = List.of(
            receipt -> receipt.remove("candidateSchema"),
            receipt -> receipt.putLong("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA),
            receipt -> receipt.putString("candidateSchema", "2"),
            receipt -> receipt.putBoolean("candidateSchema", true),
            receipt -> receipt.putString("candidateSchema", null),
            receipt -> receipt.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA - 1),
            receipt -> receipt.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA + 1),
            receipt -> receipt.putString("readerLearningEpoch", "old-native"),
            receipt -> receipt.putLong("readerLearningStarted", publisher.getLong("readerLearningStarted") + 1),
            receipt -> receipt.putInt("readerLearningStarted", 0));
        for (var change : malformed) {
            Bundle bad = new Bundle(accepted); change.accept(bad);
            assertEquals("STALE", nfc("readerLearningControlResult", bad).getString("code"));
            assertEquals("PENDING", read(id).getString("code")); assertEquals(1, pending().size());
        }
        Bundle extra = new Bundle(accepted); extra.putString("arbitraryCompatibilityField", "not accepted");
        assertEquals("INVALID", nfc("readerLearningControlResult", extra).getString("code"));
        assertEquals("PENDING", read(id).getString("code"));
        assertEquals("OK", nfc("readerLearningControlResult", accepted).getString("code"));
        assertEquals("restored", read(id).getString("outcome"));
    }

    @Test public void malformedStoredGenerationCannotReplaceAnActivePublisher() {
        assertEquals("OK", nfc("readerStatus", status(1, 0, true)).getString("code"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2));
        for (Object bad : List.of(-1L, Long.MAX_VALUE, 0, "0")) {
            Bundle request = identity("new-invalid", SystemClock.elapsedRealtimeNanos());
            if (bad instanceof Long value) request.putLong("readerStoredGeneration", value);
            else if (bad instanceof Integer value) request.putInt("readerStoredGeneration", value);
            else request.putString("readerStoredGeneration", (String)bad);
            assertFalse(nfc("readerConfig", request).getBoolean("readerLearningAccepted"));
            assertTrue(nfc("readerConfig", publisher).getBoolean("readerLearningAccepted"));
            assertEquals(1, wallet("peek", null).getLong("readerLearningRevision"));
        }
    }
    @Test public void confirmedClearReplayDoesNotWakeReaderButPendingClearStillRetries() {
        int[] notifications = {0};
        ContentObserver observer = new ContentObserver(null) {
            @Override public void onChange(boolean selfChange) { notifications[0]++; }
        };
        context.getContentResolver().registerContentObserver(
                Uri.parse("content://" + EnvironmentProvider.AUTHORITY + "/reader-learning"), false, observer);
        try {
            Bundle target = new Bundle(); target.putLong("generation", 1);
            wallet("readerClear", target); wallet("readerClear", target);
            assertEquals(2, notifications[0]);
            Bundle receipt = new Bundle(publisher); receipt.putLong("generation", 1);
            receipt.putString("code", "OK"); receipt.putString("reason", "cleared");
            assertEquals("OK", nfc("readerClearResult", receipt).getString("code"));
            for (int i = 0; i < 20; i++)
                assertFalse(wallet("readerClear", target).getBoolean("readerClearPending"));
            assertEquals(2, notifications[0]);
            target.putLong("generation", 2); wallet("readerClear", target);
            assertEquals(3, notifications[0]);
        } finally { context.getContentResolver().unregisterContentObserver(observer); }
    }

    @Test public void onlyCurrentNfcOwnerCanRequestStoredGenerationRecovery() {
        Bundle request = new Bundle(publisher); request.putLong("readerStoredGeneration", 9);
        Bundle stale = new Bundle(request); stale.putString("readerLearningEpoch", "unaccepted-owner");
        assertFalse(nfc("readerConfig", stale).getBoolean("readerLearningAccepted"));
        assertEquals(0, wallet("peek", null).getLong("readerGeneration"));
        Bundle config = nfc("readerConfig", request);
        assertTrue(config.getBoolean("readerLearningAccepted"));
        assertEquals(10, config.getLong("generation"));
        assertTrue(config.getBoolean("readerClearPending"));
        assertEquals("STALE", nfc("readerStatus", status(1, 9, true)).getString("code"));
        assertEquals(10, nfc("readerConfig", request).getLong("generation"));
        Bundle ordinary = new Bundle(); ordinary.putLong("generation", 12);
        assertEquals("INVALID", wallet("readerClear", ordinary).getString("code"));
    }

    @Test public void statusAndClearReceiptsShareTheStrictPublisherSchemaRequirement() {
        assertEquals("OK", nfc("readerStatus", status(1, 0, true)).getString("code"));
        Bundle missing = status(2, 0, true); missing.remove("candidateSchema");
        Bundle wrong = status(2, 0, true); wrong.putLong("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        for (Bundle bad : List.of(missing, wrong)) {
            assertEquals("STALE", nfc("readerStatus", bad).getString("code"));
            assertEquals(1, nfc("readerConfig", publisher).getLong("readerLearningKnownRevision"));
        }
        Bundle clear = wallet("readerClear", null); assertEquals(1, clear.getLong("generation"));
        Bundle receipt = new Bundle(publisher); receipt.putLong("generation", 1);
        receipt.putString("code", "OK"); receipt.putString("reason", "cleared by current publisher");
        Bundle missingClear = new Bundle(receipt); missingClear.remove("candidateSchema");
        Bundle wrongClear = new Bundle(receipt); wrongClear.putLong("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        Bundle oldEpoch = new Bundle(receipt); oldEpoch.putString("readerLearningEpoch", "old-native");
        for (Bundle bad : List.of(missingClear, wrongClear, oldEpoch)) {
            assertEquals("STALE", nfc("readerClearResult", bad).getString("code"));
            assertTrue(wallet("peek", null).getBoolean("readerClearPending"));
        }
        assertEquals("OK", nfc("readerClearResult", receipt).getString("code"));
        assertFalse(wallet("peek", null).getBoolean("readerClearPending"));
    }
}
