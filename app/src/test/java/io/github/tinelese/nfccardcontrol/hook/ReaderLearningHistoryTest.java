package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.EnvironmentProviderTest;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Stateful history controls use the native worker, not an RF callback or card activation. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ReaderLearningHistoryTest {
    static final String A = "0102030405", B = "0102030406";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static ArrayList<Bundle> controls, answers, clearResults;
        static Bundle status;
        static int rowReports;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerLearningControlResult")) {
                answers.add(new Bundle(extras)); return new Bundle();
            }
            if (method.equals("readerClearResult")) {
                clearResults.add(new Bundle(extras)); Bundle receipt = new Bundle(); receipt.putString("code", "OK");
                receipt.putLong("generation", extras.getLong("generation")); return receipt;
            }
            if (method.equals("readerStatus")) {
                Bundle receipt = statusReceipt(extras);
                if ("OK".equals(receipt.getString("code"))) {
                    status.putAll(extras);
                    if (extras.containsKey("readerLearningRows")) rowReports++;
                }
                return receipt;
            }
            Bundle result = super.call(method, arg, extras);
            if (method.equals("readerConfig")) {
                result.putParcelableArrayList("readerLearningControls", new ArrayList<>(controls));
                result.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B)));
            }
            return result;
        }
    }
    ReaderRuntime runtime;
    Handler worker;
    Context context;
    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.enabled = true; Broker.generation = 0; Broker.rejected = new ArrayList<>(); Broker.resetSources();
        Broker.controls = new ArrayList<>(); Broker.answers = new ArrayList<>(); Broker.status = new Bundle();
        Broker.clearResults = new ArrayList<>();
        Broker.rowReports = 0;
        var broker = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, broker);
        runtime = new ReaderRuntime(getClass().getClassLoader());
        set("context", context); set("initState", "初始化完成"); runtime.startNative("history controls");
        worker = (Handler)get("nativeWorker"); idle();
    }
    @After public void cleanup() { assertTrue(runtime.retire()); }
    Object get(String name) throws Exception { Field field = ReaderRuntime.class.getDeclaredField(name); field.setAccessible(true); return field.get(runtime); }
    void set(String name, Object value) throws Exception { Field field = ReaderRuntime.class.getDeclaredField(name); field.setAccessible(true); field.set(runtime, value); }
    Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = ReaderRuntime.class.getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(runtime, args);
    }
    void save() throws Exception { call("save", new Class<?>[0]); }
    void load() throws Exception { call("load", new Class<?>[0]); }
    @SuppressWarnings("unchecked") List<ReaderProfileMatcher.Profile> live(String name) throws Exception { return (List<ReaderProfileMatcher.Profile>)get(name); }
    ReaderLearningHistory history() throws Exception { return (ReaderLearningHistory)get("learningHistory"); }
    void idle() { shadowOf(worker.getLooper()).idle(); }
    static List<ReaderProfileMatcher.Event> phase() {
        return List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52), new ReaderProfileMatcher.Event(103, 9, 21000, 0x16027));
    }
    ReaderProfileMatcher.Profile add(String aid, String contact, boolean trial) throws Exception {
        long wall = System.currentTimeMillis() - 1000;
        var profile = new ReaderProfileMatcher.Profile(aid, phase(), !trial, wall, contact,
            trial ? EvidenceIdentity.Origin.EXPLORATION : EvidenceIdentity.Origin.MANUAL, trial, wall + 500);
        live(trial ? "observedProfiles" : "profiles").add(profile); save(); return profile;
    }
    ReaderLearningHistory.Row row(ReaderProfileMatcher.Profile profile) throws Exception {
        return history().get(ReaderLearningHistory.id(profile.trialEligible() ? "observedProfiles" : "profiles", profile));
    }
    Bundle command(ReaderLearningHistory.Row row, String action) {
        Bundle request = new Bundle(); request.putString("controlId", UUID.randomUUID().toString()); request.putString("recordId", row.id());
        request.putString("aid", row.profile().aid()); request.putString("contact", row.profile().contact()); request.putString("action", action);
        request.putLong("expectedRevision", row.revision()); request.putLong("generation", Broker.generation);
        request.putLong("expiresAt", SystemClock.elapsedRealtime() + 15000); return request;
    }
    Bundle submit(Bundle request) throws Exception {
        Broker.controls = new ArrayList<>(List.of(request)); Broker.answers.clear();
        context.getContentResolver().notifyChange(Uri.parse("content://" + EnvironmentProvider.AUTHORITY + "/reader-learning"), null);
        idle(); assertFalse("Idle native process must consume the control", Broker.answers.isEmpty());
        return Broker.answers.get(Broker.answers.size() - 1);
    }
    @Test public void revokePreservesOriginalEvidenceAcrossReloadAndRemovesTeacher() throws Exception {
        var original = add(A, "original-explicit", false);
        assertEquals("original-explicit", ReaderProfileMatcher.explicitReference(phase(), live("profiles"), A));
        Bundle response = submit(command(row(original), "revoke"));
        assertEquals("revoked", response.getString("outcome")); assertTrue(live("profiles").isEmpty());
        assertEquals("", ReaderProfileMatcher.explicitReference(phase(), live("profiles"), A));
        load(); assertTrue(live("profiles").isEmpty()); assertEquals(original, row(original).profile());
        assertEquals("withdrawn", row(original).status()); assertFalse(row(original).reason().isEmpty());
    }
    @Test public void restoringTrialRetainsOriginalClockAndFlagsAndIsIdempotent() throws Exception {
        var original = add(A, "original-trial", true); submit(command(row(original), "revoke"));
        Bundle request = command(row(original), "restore");
        assertEquals("restored", submit(request).getString("outcome"));
        long revision = row(original).revision();
        assertEquals(original, live("observedProfiles").get(0)); assertTrue(live("profiles").isEmpty());
        assertEquals(original.wall(), row(original).profile().wall()); assertEquals(original.lastSeen(), row(original).profile().lastSeen());
        assertEquals("restored", submit(request).getString("outcome")); assertEquals(revision, row(original).revision());
        assertEquals(1, live("observedProfiles").size());
        load(); assertEquals(original, live("observedProfiles").get(0));
    }
    @Test public void restoringOverlappingOtherCardQuarantinesWithoutChangingEitherOriginal() throws Exception {
        var original = add(A, "old-card-contact", false); submit(command(row(original), "revoke"));
        var other = add(B, "other-card-contact", false);
        Bundle answer = submit(command(row(original), "restore"));
        assertEquals("conflict", answer.getString("outcome")); assertFalse(answer.getBoolean("success"));
        assertEquals("quarantined", row(original).status()); assertEquals(original, row(original).profile());
        assertEquals(List.of(other), live("profiles"));
        load(); assertEquals("quarantined", row(original).status()); assertEquals(List.of(other), live("profiles"));
        assertEquals("revoked", submit(command(row(original), "revoke")).getString("outcome"));
        assertEquals("withdrawn", row(original).status()); assertEquals(original, row(original).profile());
        assertEquals(List.of(other), live("profiles"));
    }
    @Test public void staleRevisionAndWrongContactCannotOperateAnotherRecord() throws Exception {
        var original = add(A, "revision-contact", false); Bundle stale = command(row(original), "revoke");
        submit(command(row(original), "revoke")); long revision = row(original).revision();
        assertEquals("stale", submit(stale).getString("outcome")); assertEquals(revision, row(original).revision());
        Bundle wrong = command(row(original), "restore"); wrong.putString("contact", "different-contact");
        assertEquals("invalid", submit(wrong).getString("outcome")); assertTrue(live("profiles").isEmpty());
    }
    @Test public void automaticReferenceWithdrawalKeepsEveryOriginalFlagAndTrialEvidence() throws Exception {
        var teacher = add(A, "teacher-contact", false); var trial = add(A, "trial-contact", true);
        call("rejectReference", new Class<?>[]{String.class, String.class, long.class}, A, teacher.contact(), SystemClock.elapsedRealtime());
        assertEquals("withdrawn", row(teacher).status()); assertEquals(teacher, row(teacher).profile());
        assertEquals("withdrawn", row(trial).status()); assertEquals(trial, row(trial).profile());
        assertTrue(live("profiles").isEmpty()); assertTrue(live("observedProfiles").isEmpty());
    }
    @Test public void delayedCallbackAndSameContactReplayCannotResurrectWithdrawal() throws Exception {
        runtime.nativeField(true, SystemClock.elapsedRealtime()); idle();
        byte[] packet = Review060RegressionTest.maturePacket(1000); runtime.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime()); idle();
        runtime.nativeTransaction(new byte[]{1,2,3,4,5}, SystemClock.elapsedRealtime()); idle();
        Runnable late = (Runnable)get("pendingTask"); assertNotNull(late);
        String contact = (String)call("sessionKey", new Class<?>[0]);
        var original = add(A, contact, true); submit(command(row(original), "revoke"));
        late.run(); call("retainObservation", new Class<?>[]{ReaderProfileMatcher.Profile.class}, original); save();
        assertTrue(live("profiles").isEmpty()); assertTrue(live("observedProfiles").isEmpty());
        assertEquals("withdrawn", row(original).status());
    }
    @Test public void historyDetailsAreReadOnlyAndUnchangedHistoryIsNotRepublished() throws Exception {
        List<ReaderProfileMatcher.Event> events = new ArrayList<>();
        for (int i = 0; i < 20; i++) events.add(new ReaderProfileMatcher.Event(103, 9, 1000 + i * 1000L, i % 2 == 0 ? 0x52 : 0x16027));
        long wall = System.currentTimeMillis() - 1000;
        var original = new ReaderProfileMatcher.Profile(A, events, true, wall, "long-detail", EvidenceIdentity.Origin.MANUAL);
        live("profiles").add(original); save(); call("publish", new Class<?>[]{boolean.class}, true);
        int reports = Broker.rowReports; long revision = row(original).revision();
        call("publish", new Class<?>[]{boolean.class}, true); assertEquals(reports, Broker.rowReports);
        ArrayList<Bundle> rows = Broker.status.getParcelableArrayList("readerLearningRows");
        assertEquals(1, rows.size()); assertTrue(rows.get(0).getBoolean("eventsTruncated"));
        Bundle detail = submit(command(row(original), "detail"));
        assertEquals("detail", detail.getString("outcome")); assertFalse(detail.getBoolean("eventsTruncated"));
        assertEquals(20, detail.getInt("eventCount")); assertEquals(20, detail.getString("protocolEvents").split("\\n").length);
        assertEquals(revision, row(original).revision()); assertEquals(original, live("profiles").get(0));
        assertEquals(reports, Broker.rowReports);
    }
    @Test public void currentVersionRequiresHistoryFieldsAndVersionFiveIsNeverMigrated() throws Exception {
        var original = add(A, "strict-contact", false); var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        JSONObject row = new JSONArray(prefs.getString("profiles", "")).getJSONObject(0); row.remove("status");
        prefs.edit().putString("profiles", new JSONArray().put(row).toString()).commit(); load();
        assertTrue(live("profiles").isEmpty()); assertTrue(history().rows().isEmpty());
        live("profiles").add(original); save(); prefs.edit().putInt("schema", 5).commit(); load();
        assertTrue(live("profiles").isEmpty()); assertTrue(history().rows().isEmpty()); assertEquals(ReaderRuntime.MEMORY_SCHEMA, prefs.getInt("schema", -1));
    }
    @Test public void retirementRejectsAlreadyDeliveredControlNotification() throws Exception {
        var original = add(A, "retired-contact", false);
        ContentObserver observer = (ContentObserver)get("learningControlObserver");
        Broker.controls = new ArrayList<>(List.of(command(row(original), "revoke")));
        assertTrue(runtime.retire()); observer.onChange(false); assertNull(get("nativeWorker"));
        assertTrue(Broker.answers.isEmpty()); assertEquals("active", row(original).status());
    }
    @Test public void failedNativeClearKeepsOldGenerationUntilDurableRetrySucceeds() throws Exception {
        var original = add(A, "before-clear", false);
        SharedPreferences backing = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        String saved = backing.getString("profiles", "");
        EnvironmentProviderTest.CommitFault fault = new EnvironmentProviderTest.CommitFault(backing, false);
        Context app = context;
        set("context", new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return name.equals("nfc_probe_reader_v1") ? fault.preferences : super.getSharedPreferences(name, mode);
            }
        });
        Broker.generation = 1; set("checked", -1L);
        runtime.nativeField(true, SystemClock.elapsedRealtime()); idle();
        assertEquals(0L, get("generation")); assertEquals(List.of(original), live("profiles"));
        assertEquals(saved, backing.getString("profiles", "")); assertEquals(0, backing.getLong("generation", 0));
        assertEquals("SAVE_FAILED", Broker.clearResults.get(Broker.clearResults.size() - 1).getString("code"));
        assertNotEquals(1, Broker.status.getLong("readerLearningGeneration", -1));
        shadowOf(worker.getLooper()).idleFor(java.time.Duration.ofMillis(1000));
        assertEquals(1L, get("generation")); assertTrue(live("profiles").isEmpty()); assertEquals("[]", backing.getString("profiles", ""));
        assertEquals(1, backing.getLong("generation", -1)); assertEquals("OK", Broker.clearResults.get(Broker.clearResults.size() - 1).getString("code"));
        assertEquals(0, fault.applies);
    }
    @Test public void historyHasBoundedRetentionWithoutErasingLatestWithdrawals() {
        ReaderLearningHistory history = new ReaderLearningHistory();
        for (int i = 0; i < 400; i++) {
            var profile = new ReaderProfileMatcher.Profile(A, phase(), true, 1000, "history-" + i, EvidenceIdentity.Origin.MANUAL);
            history.retain("profiles", profile); history.withdraw("profiles", profile, "automatic correction");
        }
        assertEquals(ReaderLearningHistory.MAX_ROWS, history.rows().size());
        var newest = history.rows().get(history.rows().size() - 1);
        assertEquals("history-399", newest.profile().contact()); assertEquals("withdrawn", newest.status());
        assertFalse(history.retain("profiles", newest.profile()));
    }
}
