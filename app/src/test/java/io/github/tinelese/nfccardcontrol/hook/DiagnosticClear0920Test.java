package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Clearing diagnostic output must not reset learning or cancel/replay work. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class DiagnosticClear0920Test {
    private static final String AID = "0102030405";
    private Context context;
    private ActivationController controller;
    private ReaderRuntime reader;
    private PowerShortcutRuntime power;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        for (String name : List.of("diagnostic_clear_test", "diagnostic_history", "reader_config", "controller_ui", "nfc_probe_reader_v1"))
            context.getSharedPreferences(name, 0).edit().clear().commit();
        install(Contract.WALLET, 1027); install(Contract.NFC, 1028);
        ShadowBinder.setCallingUid(android.os.Process.myUid());
    }
    @After public void cleanup() {
        if (controller != null) controller.close();
        if (reader != null) assertTrue(reader.retire());
        if (power != null) power.close();
        ShadowBinder.setCallingUid(android.os.Process.myUid());
    }
    private void install(String name, int uid) {
        PackageInfo info = new PackageInfo(); info.packageName = name;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = name; info.applicationInfo.uid = uid;
        shadowOf(context.getPackageManager()).installPackage(info);
    }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private static List<Bundle> history(Bundle data) {
        ArrayList<Bundle> rows = data.getParcelableArrayList("history"); return rows == null ? List.of() : rows;
    }
    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(target, args);
    }

    @Test public void inFlightCompletionStaysHiddenAcrossReloadWithoutReplayingItsRequest() throws Exception {
        SharedPreferences prefs = context.getSharedPreferences("diagnostic_clear_test", 0);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), done = new CountDownLatch(1);
        AtomicInteger activations = new AtomicInteger(); ReloadGate gate = new ReloadGate();
        controller = new ActivationController(prefs, gate, aid -> new ActivationController.Session() {
            public boolean activate() throws Exception {
                activations.incrementAndGet(); entered.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS)); return true;
            }
            public Bundle verify() { Bundle result = new Bundle(); result.putString("chipState", "ACTIVATED"); return result; }
            public void close() {}
        }, "before-clear");
        controller.submit("old_request", AID, "manual", () -> true, result -> done.countDown());
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(1, history(controller.snapshot()).size());
            assertEquals("OK", controller.clearDiagnosticHistory().getString("code"));
            assertEquals("old_request", controller.snapshot().getString("activeId"));
            assertTrue(history(controller.snapshot()).isEmpty()); assertNull(controller.snapshot().getBundle("last"));
            assertFalse(gate.retire());
            assertEquals("BUSY", controller.submit("new_request", AID, "manual", () -> true, result -> {}).getString("code"));
            assertFalse(prefs.getString("journal", "").contains("stages"));
        } finally { release.countDown(); }
        assertTrue(done.await(5, TimeUnit.SECONDS)); assertEquals(1, activations.get());
        assertEquals("VERIFIED", controller.status("old_request").getString("stage"));
        assertFalse(controller.status("old_request").containsKey("stages"));
        Bundle repeat = controller.submit("old_request", AID, "manual", () -> true, result -> {});
        assertFalse(repeat.containsKey("chipState")); assertEquals("VERIFIED", repeat.getString("stage"));
        assertEquals(AID, controller.snapshot().getString("confirmedAid")); assertTrue(history(controller.snapshot()).isEmpty());
        assertFalse(prefs.getString("journal", "").contains("chipState"));
        controller.close();
        controller = new ActivationController(prefs, new ReloadGate(), aid -> new ActivationController.Session() {
            public boolean activate() { activations.incrementAndGet(); return true; }
            public Bundle verify() { Bundle result = new Bundle(); result.putString("chipState", "ACTIVATED"); return result; }
            public void close() {}
        }, "after-clear");
        assertTrue(history(controller.snapshot()).isEmpty());
        assertEquals("VERIFIED", controller.submit("old_request", AID, "manual", () -> true, result -> {}).getString("stage"));
        assertEquals(1, activations.get());
        CountDownLatch fresh = new CountDownLatch(1);
        controller.submit("fresh_request", AID, "manual", () -> true, result -> fresh.countDown());
        assertTrue(fresh.await(5, TimeUnit.SECONDS)); assertEquals(2, activations.get());
        assertEquals("fresh_request", history(controller.snapshot()).get(0).getString("id"));
    }

    @Test public void providerRejectsLateHistoryButRetainsLearningConfigAndLiveReportsAcrossRecreation() {
        EnvironmentProvider provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        Bundle config = new Bundle(); config.putBoolean("enabled", true);
        config.putStringArrayList("accessAids", new ArrayList<>(List.of(AID)));
        ShadowBinder.setCallingUid(1027); provider.call("readerConfigWrite", null, config);
        Bundle reject = new Bundle(); reject.putString("aid", AID); provider.call("readerReject", null, reject);
        Map<String, ?> persistedConfig = new HashMap<>(context.getSharedPreferences("reader_config", 0).getAll());
        Bundle identity = new Bundle(); identity.putString("readerLearningEpoch", "clear-native");
        identity.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos());
        identity.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        ShadowBinder.setCallingUid(1028); provider.call("readerConfig", null, identity);
        Bundle status = new Bundle(identity); status.putLong("readerLearningGeneration", 0); status.putLong("readerLearningRevision", 0);
        status.putParcelableArrayList("readerLearningRows", new ArrayList<Bundle>());
        status.putString("readerTrace", "old history"); status.putString("readerResult", "live reader");
        assertEquals("OK", provider.call("readerStatus", null, status).getString("code"));
        ShadowBinder.setCallingUid(23456);
        assertThrows(SecurityException.class, () -> provider.call("clearDiagnostics", null, null));
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        Bundle cleared = provider.call("clearDiagnostics", null, null);
        assertEquals("OK", cleared.getString("code")); assertEquals(1, cleared.getLong("diagnosticGeneration"));
        assertNull(provider.call("peek", null, null).getString("readerTrace"));
        ShadowBinder.setCallingUid(1028);
        assertEquals("OK", provider.call("readerStatus", null, status).getString("code"));
        Bundle after = provider.call("readerConfig", null, identity);
        assertEquals(0, after.getLong("generation")); assertEquals(1, after.getLong("diagnosticGeneration"));
        assertEquals(1, after.<Bundle>getParcelableArrayList("rejections").size());
        assertEquals(persistedConfig, context.getSharedPreferences("reader_config", 0).getAll());
        status.putLong("diagnosticGeneration", 1); status.putString("readerTrace", "fresh history");
        provider.call("readerStatus", null, status);
        Bundle late = new Bundle(status); late.remove("diagnosticGeneration"); late.putString("readerTrace", "old history");
        provider.call("readerStatus", null, late);
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        Bundle snapshot = provider.call("peek", null, null);
        assertEquals("fresh history", snapshot.getString("readerTrace")); assertEquals("live reader", snapshot.getString("readerResult"));
        assertNotNull(snapshot.getParcelableArrayList("readerLearningRows"));
        EnvironmentProvider recreated = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowBinder.setCallingUid(1028); recreated.call("readerConfig", null, identity);
        recreated.call("readerStatus", null, late);
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        assertNull(recreated.call("peek", null, null).getString("readerTrace"));
        assertEquals(1, recreated.call("peek", null, null).getLong("diagnosticGeneration"));
    }

    public static class ReaderBroker extends ReaderAssociationFlowTest.Broker {
        static Bundle config, status;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerConfig".equals(method)) return readConfig(config, extras);
            if ("readerStatus".equals(method)) { status = new Bundle(extras); return statusReceipt(extras); }
            return new Bundle();
        }
    }
    private Bundle readerStatus() throws Exception {
        Method publish = ReaderRuntime.class.getDeclaredMethod("publish", boolean.class); publish.setAccessible(true);
        publish.invoke(reader, true); return ReaderBroker.status;
    }
    @Test public void readerKeepsProtocolEvidenceAndCountsWhileCurrentContactCannotRebuildOldHistory() throws Exception {
        ReaderBroker.config = new Bundle(); ReaderBroker.status = new Bundle();
        ReaderBroker.config.putBoolean("enabled", true); ReaderBroker.config.putLong("generation", 0);
        ReaderBroker.config.putLong("pauseRevision", 0); ReaderBroker.config.putLong("pausedAt", -1);
        ReaderBroker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(AID)));
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(ReaderBroker.class).create().get());
        reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context);
        set(reader, "initState", "初始化完成"); set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
        reader.nativeField(true, SystemClock.elapsedRealtime()); idle();
        byte[] packet = Review060RegressionTest.maturePacket(1000000);
        reader.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime()); idle();
        assertFalse(readerStatus().getString("readerTrace", "").isEmpty());
        List<?> protocol = List.copyOf((List<?>)get(reader, "nativeEvents"));
        long contact = (long)get(reader, "physicalSession"), measurements = (long)get(reader, "nativeMeasurement");
        ReaderBroker.config.putLong("diagnosticGeneration", 1);
        set(reader, "checked", -1L); assertTrue(reader.enabled());
        assertEquals(protocol, get(reader, "nativeEvents")); assertEquals(contact, get(reader, "physicalSession"));
        assertEquals(measurements, get(reader, "nativeMeasurement")); assertEquals(0L, get(reader, "generation"));
        assertEquals("", readerStatus().getString("readerTrace"));
        assertEquals("", readerStatus().getString("readerTrace"));
        reader.nativeField(false, SystemClock.elapsedRealtime()); idle();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(15));
        reader.nativeField(true, SystemClock.elapsedRealtime()); idle();
        assertFalse(readerStatus().getString("readerTrace", "").isEmpty());
        assertEquals(1, readerStatus().getLong("diagnosticGeneration"));
    }

    @Test public void powerRoutesClearThroughExistingObserverAndLateStatusCannotRestoreThem() throws Exception {
        EnvironmentProvider provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        ActivityInfo activity = new ActivityInfo(); activity.packageName = Contract.APP; activity.name = WalletShortcut.ACTIVITY;
        activity.enabled = true; activity.applicationInfo = context.getApplicationInfo();
        shadowOf(context.getPackageManager()).addOrUpdateActivity(activity);
        ShadowBinder.setCallingUid(1000);
        power = new PowerShortcutRuntime(context, "dispatch", Looper.getMainLooper()); idle();
        Intent original = new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET);
        assertNotSame(original, power.redirect(original, "old route")); idle();
        Bundle before = provider.call("shortcutStatus", null, null);
        assertTrue(before.getString("routes").contains("old route"));
        ShadowBinder.setCallingUid(android.os.Process.myUid()); provider.call("clearDiagnostics", null, null);
        ShadowBinder.setCallingUid(1000); provider.call("shortcutStatus", null, before);
        assertNull(provider.call("shortcutStatus", null, null).getString("routes"));
        idle(); assertEquals("", provider.call("shortcutStatus", null, null).getString("routes"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        assertNotSame(original, power.redirect(original, "new route")); idle();
        Bundle after = provider.call("shortcutStatus", null, null);
        assertTrue(after.getString("routes").contains("new route")); assertFalse(after.getString("routes").contains("old route"));
        assertEquals(2, after.getLong("matches")); assertEquals(2, after.getLong("redirects"));
        assertTrue(after.getBoolean("enabled")); assertEquals(1, after.getLong("diagnosticGeneration"));
    }

    @Test public void smartClearOnOwnerPreservesLearningAndCandidatesRejectsLateTapAndIsIdempotent() throws Exception {
        SmartCoordinator smart = new WalletRuntime(getClass().getClassLoader()).smart;
        Handler owner = new Handler(Looper.getMainLooper());
        set(smart, "context", context); set(smart, "worker", owner); set(smart, "enabled", true);
        assertSame("The real clear API must execute on its model owner", owner.getLooper(), Looper.myLooper());
        SharedPreferences prefs = context.getSharedPreferences("diagnostic-smart-test", 0);
        prefs.edit().clear().putString("model", "retained model bytes").putLong("learning_generation", 3).commit();
        set(smart, "prefs", prefs); set(smart, "learningDataGeneration", 3L);
        set(smart, "cards", List.of(new SmartEngine.Card(AID, "北门", true, "")));
        long now = SystemClock.elapsedRealtime(), wall = System.currentTimeMillis();
        SmartEngine.Frame frame = new SmartEngine.Frame(Map.of("w:diagnostic", -50), Set.of(), now, 9,
            Map.of("w:diagnostic", now));
        EvidenceIdentity identity = new EvidenceIdentity("contact-7", "visit-7", "scan-7", "",
            EvidenceIdentity.Origin.PASSIVE, Map.of("w:diagnostic", "measurement-7"));
        SmartEngine engine = (SmartEngine)get(smart, "engine");
        ObservationLedger ledger = (ObservationLedger)get(smart, "observations");
        ObservationLedger.Visit visit = ledger.record("diagnostic-row", AID, frame, wall, false, false, identity, Map.of());
        engine.learn(AID, frame, wall, true, false, false, identity);
        List<SmartEngine.Sample> samples = List.copyOf(engine.samples);
        List<ObservationLedger.Visit> visits = List.copyOf(ledger.visits);
        ReaderCandidates candidates = (ReaderCandidates)get(smart, "readerCandidates");
        assertTrue(candidates.replace(Map.of(AID, 100), "native:7", 1, now, true));
        ReaderCandidates.Lease lease = candidates.lease(Set.of(AID), now);
        set(smart, "actual", AID); set(smart, "frame", frame); set(smart, "tapSerial", 7L);
        set(smart, "tapStarted", now); set(smart, "rfActive", true); set(smart, "transactionCount", 9L);
        Runnable pending = () -> {}; set(smart, "pendingLearning", pending);
        Bundle cache = new Bundle(); cache.putString("readerTrace", "old reader cache"); set(smart, "status", cache);
        SmartEngine.Decision decision = new SmartEngine.Decision(AID, false, "保持当前卡", List.of());
        SelectionFusion.Choice choice = new SelectionFusion.Choice(decision, AID, false, false);
        Class<?> captureType = Class.forName(SmartCoordinator.class.getName() + "$LearningCapture");
        var captureConstructor = captureType.getDeclaredConstructor(SmartEngine.Frame.class, EvidenceIdentity.class,
            Map.class, ContactEvidence.class, int.class, String.class, String.class, String.class);
        captureConstructor.setAccessible(true);
        Object capture = captureConstructor.newInstance(frame, identity, Map.of(), null, 0, "采集时间", "接触完成", "HCI时间");
        Class<?>[] freezeTypes = {long.class, SmartEngine.Decision.class, Map.class, boolean.class,
            ReaderCandidates.CompleteRequestLease.class, SmartEngine.Decision.class, SelectionFusion.Choice.class};
        Class<?>[] learningTypes = {long.class, String.class, DailyLearning.Evidence.class, SmartEngine.Frame.class,
            long.class, int.class, EvidenceIdentity.class, ObservationLedger.Visit.class, captureType};
        call(smart, "trace", new Class<?>[]{String.class}, "#7 old event");
        String oldText = smart.status().getString("eventTrace");
        for (int i = 0; i < 10; i++) assertSame(oldText, smart.status().getString("eventTrace"));
        call(smart, "trace", new Class<?>[]{String.class}, "#7 old event");
        assertTrue(smart.status().getString("eventTrace").contains("重复 2 次"));
        call(smart, "freezeDecision", freezeTypes, now, decision, Map.of(AID, 100), true, null, decision, choice);
        call(smart, "recordLearningTrace", learningTypes, 7L, AID, DailyLearning.Evidence.ACTIVATION,
            frame, now, 1, identity, visit, capture);
        call(smart, "publish", new Class<?>[]{String.class}, "before clear");
        for (String key : List.of("eventTrace", "decisionTrace", "learningTrace", "readerTrace"))
            assertFalse(key, smart.status().getString(key, "").isEmpty());
        // A concurrent collection may see the durable provider generation before
        // the explicit wallet command reaches this owner. It has not applied clear.
        set(smart, "diagnosticGeneration", 4L);
        assertEquals("OK", smart.clearDiagnosticHistory(4).getString("code"));
        for (String key : List.of("eventTrace", "decisionTrace", "learningTrace", "readerTrace"))
            assertEquals(key, "", smart.status().getString(key, ""));
        assertEquals(samples, engine.samples); assertEquals(visits, ledger.visits);
        assertEquals(lease, candidates.lease(Set.of(AID), now)); assertEquals(AID, get(smart, "actual"));
        assertEquals(AID, smart.status().getString("actualAid")); assertSame(pending, get(smart, "pendingLearning"));
        assertEquals(9L, get(smart, "transactionCount")); assertEquals(3L, get(smart, "learningDataGeneration"));
        assertEquals("retained model bytes", prefs.getString("model", "")); assertEquals(3, prefs.getLong("learning_generation", -1));
        call(smart, "trace", new Class<?>[]{String.class}, "#7 late old event");
        call(smart, "freezeDecision", freezeTypes, now, decision, Map.of(AID, 100), true, null, decision, choice);
        call(smart, "recordLearningTrace", learningTypes, 7L, AID, DailyLearning.Evidence.ACTIVATION,
            frame, now, 1, identity, visit, capture);
        call(smart, "publish", new Class<?>[]{String.class}, "late callback");
        for (String key : List.of("eventTrace", "decisionTrace", "learningTrace", "readerTrace"))
            assertEquals(key, "", smart.status().getString(key, ""));
        set(smart, "tapSerial", 8L);
        call(smart, "trace", new Class<?>[]{String.class}, "#8 new event");
        call(smart, "freezeDecision", freezeTypes, now, decision, Map.of(AID, 100), true, null, decision, choice);
        call(smart, "recordLearningTrace", learningTypes, 8L, AID, DailyLearning.Evidence.ACTIVATION,
            frame, now, 0, identity, visit, capture);
        call(smart, "publish", new Class<?>[]{String.class}, "new tap");
        Bundle fresh = smart.status();
        for (String key : List.of("eventTrace", "decisionTrace", "learningTrace")) assertTrue(key, fresh.getString(key).contains("#8"));
        assertEquals("OK", smart.clearDiagnosticHistory(4).getString("code"));
        for (String key : List.of("eventTrace", "decisionTrace", "learningTrace"))
            assertEquals(key, fresh.getString(key), smart.status().getString(key));
        assertEquals(samples, engine.samples); assertEquals(visits, ledger.visits); assertSame(pending, get(smart, "pendingLearning"));
    }
}
