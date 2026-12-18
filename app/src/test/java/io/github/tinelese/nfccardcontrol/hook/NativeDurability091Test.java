package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.EnvironmentProviderTest;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowContentResolver;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Failed controls remain rolled back even when a later independent write flushes Android's cache. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class NativeDurability091Test {
    private static final String AID = "0102030405";
    private static final int WALLET_UID = 1027, NFC_UID = 1028;
    private Context context;
    private ReaderRuntime runtime;

    /** Keep the production Provider's authorization, owner and clear-generation checks. */
    public static class NativeBridge extends ReaderAssociationFlowTest.Broker {
        static EnvironmentProvider delegate;
        static final Map<String,Integer> calls = new HashMap<>();
        @Override public Bundle call(String method, String arg, Bundle extras) {
            calls.merge(method, 1, Integer::sum);
            return asUid(NFC_UID, method, extras);
        }
        static Bundle asUid(int uid, String method, Bundle extras) {
            int previous = Binder.getCallingUid();
            ShadowBinder.setCallingUid(uid);
            try { return delegate.call(method, null, extras); }
            finally { ShadowBinder.setCallingUid(previous); }
        }
    }

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        context.getSharedPreferences("reader_config", 0).edit().clear().commit();
        runtime = new ReaderRuntime(getClass().getClassLoader());
        set("context", context); set("initState", "初始化完成"); set("accessAids", Set.of(AID));
    }
    @After public void cleanup() { assertTrue(runtime.retire()); }

    private Object get(String name) throws Exception {
        Field field = ReaderRuntime.class.getDeclaredField(name); field.setAccessible(true); return field.get(runtime);
    }
    private void set(String name, Object value) throws Exception {
        Field field = ReaderRuntime.class.getDeclaredField(name); field.setAccessible(true); field.set(runtime, value);
    }
    private Object call(String name, Class<?>[] parameters, Object... arguments) throws Exception {
        Method method = ReaderRuntime.class.getDeclaredMethod(name, parameters); method.setAccessible(true);
        return method.invoke(runtime, arguments);
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> live(String collection) throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(collection);
    }
    private ReaderLearningHistory history() throws Exception { return (ReaderLearningHistory)get("learningHistory"); }
    private ReaderProfileMatcher.Profile addOriginal(boolean trial) throws Exception {
        long wall = System.currentTimeMillis() - 1000;
        var profile = new ReaderProfileMatcher.Profile(AID, ReaderLearningHistoryTest.phase(), !trial, wall,
            "original-contact", trial ? EvidenceIdentity.Origin.EXPLORATION : EvidenceIdentity.Origin.MANUAL, trial, wall + 500);
        live(trial ? "observedProfiles" : "profiles").add(profile);
        call("save", new Class<?>[]{boolean.class}, true); return profile;
    }
    private Bundle control(ReaderLearningHistory.Row row, String action) {
        Bundle command = new Bundle(); command.putString("controlId", UUID.randomUUID().toString());
        command.putString("recordId", row.id()); command.putString("aid", AID); command.putString("contact", row.profile().contact());
        command.putString("action", action); command.putLong("generation", 0); command.putLong("expectedRevision", row.revision());
        command.putLong("expiresAt", SystemClock.elapsedRealtime() + 15000); return command;
    }
    private void failedControlThenScenesWrite(String action, boolean throwsAfterCommit, boolean trial) throws Exception {
        String collection = trial ? "observedProfiles" : "profiles";
        var profile = addOriginal(trial);
        String id = ReaderLearningHistory.id(collection, profile);
        if (action.equals("restore")) call("learningControl", new Class<?>[]{Bundle.class}, control(history().get(id), "revoke"));
        ReaderLearningHistory.Row before = history().get(id);
        long beforeRevision = history().revision(), beforeSerial = (Long)get("pendingSerial");
        Set<?> blockedBefore = Set.copyOf((Set<?>)get("blockedLearningContacts"));
        Runnable pending = () -> {};
        set("pendingTask", pending);
        List<ReaderProfileMatcher.Profile> liveBefore = List.copyOf(live(collection));
        SharedPreferences backing = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        Map<String,?> preferencesBefore = new HashMap<>(backing.getAll());
        EnvironmentProviderTest.CommitFault fault = new EnvironmentProviderTest.CommitFault(backing, throwsAfterCommit);
        Context app = context;
        set("context", new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return name.equals("nfc_probe_reader_v1") ? fault.preferences : super.getSharedPreferences(name, mode);
            }
        });
        Bundle config = new Bundle();
        config.putParcelableArrayList("readerLearningControls", new ArrayList<>(List.of(control(before, action))));
        call("readLearningControls", new Class<?>[]{Bundle.class}, config);
        assertEquals("协议记录操作失败：" + (throwsAfterCommit ? "IllegalStateException" : "JSONException"), get("result"));
        assertEquals(before, history().get(id)); assertEquals(beforeRevision, history().revision());
        assertEquals(liveBefore, live(collection)); assertEquals(preferencesBefore, backing.getAll());
        assertSame(pending, get("pendingTask")); assertEquals(beforeSerial, get("pendingSerial"));
        assertEquals(blockedBefore, get("blockedLearningContacts"));
        assertEquals("A failed commit must restore the actual Android preference cache", 2, fault.commits);

        live("scenes").add(new ReaderProfileMatcher.Profile("new-scene", ReaderLearningHistoryTest.phase()));
        call("saveScenes", new Class<?>[0]);
        assertEquals(1, fault.applies);
        assertEquals(preferencesBefore.get("profiles"), backing.getString("profiles", null));
        assertEquals(preferencesBefore.get("observedProfiles"), backing.getString("observedProfiles", null));
        assertNotEquals("[]", backing.getString("scenes", "[]"));
        call("load", new Class<?>[0]);
        assertEquals(before, history().get(id)); assertEquals(liveBefore, live(collection));
        assertEquals(1, live("scenes").size());
    }
    @Test public void failedRevokeThenOnlyScenesSaveKeepsActiveTeacher() throws Exception {
        failedControlThenScenesWrite("revoke", false, false);
    }
    @Test public void throwingRevokeThenOnlyScenesSaveKeepsActiveTrial() throws Exception {
        failedControlThenScenesWrite("revoke", true, true);
    }
    @Test public void failedRestoreThenOnlyScenesSaveKeepsTrialWithdrawn() throws Exception {
        failedControlThenScenesWrite("restore", false, true);
    }
    @Test public void throwingRestoreThenOnlyScenesSaveKeepsTeacherWithdrawn() throws Exception {
        failedControlThenScenesWrite("restore", true, false);
    }

    private void install(String name, int uid, String version, long code) {
        PackageInfo installed = new PackageInfo(); installed.packageName = name; installed.versionName = version;
        installed.setLongVersionCode(code); installed.applicationInfo = new ApplicationInfo();
        installed.applicationInfo.packageName = name; installed.applicationInfo.uid = uid;
        shadowOf(context.getPackageManager()).installPackage(installed);
    }
    @Test @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    public void notificationBurstReadsLatestConfigurationOnceAndRetirementDropsQueuedWork() throws Exception {
        install(Contract.NFC, NFC_UID, "17", 37);
        install(Contract.WALLET, WALLET_UID, Contract.WALLET_VERSION, Contract.WALLET_CODE);
        SharedPreferences config = context.getSharedPreferences("reader_config", 0);
        config.edit().putBoolean("enabled", true).putStringSet("accessAids", Set.of(AID)).commit();
        NativeBridge.calls.clear();
        NativeBridge.delegate = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
                Robolectric.buildContentProvider(NativeBridge.class).create().get());
        set("nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(runtime.enabled());
        var observer = (android.database.ContentObserver)get("learningControlObserver");
        int before = NativeBridge.calls.getOrDefault("readerConfig", 0);
        for (int i = 0; i < 20; i++) observer.onChange(false);
        config.edit().putBoolean("enabled", false).commit();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(before + 1, (int)NativeBridge.calls.get("readerConfig"));
        assertFalse((Boolean)get("enabled"));
        observer.onChange(false); assertTrue(runtime.retire());
        observer.onChange(false); shadowOf(Looper.getMainLooper()).idle();
        assertEquals(before + 1, (int)NativeBridge.calls.get("readerConfig"));
    }

    @Test public void replacedModuleStoreAdvancesBeyondSurvivingNativeGenerationAndReconnects() throws Exception {
        addOriginal(false);
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().putLong("generation", 7).commit();
        assertTrue(runtime.retire()); runtime = new ReaderRuntime(getClass().getClassLoader());
        install(Contract.NFC, NFC_UID, "17", 37);
        install(Contract.WALLET, WALLET_UID, Contract.WALLET_VERSION, Contract.WALLET_CODE);
        context.getSharedPreferences("reader_config", 0).edit().putBoolean("enabled", true)
                .putStringSet("accessAids", Set.of(AID)).commit();
        NativeBridge.delegate = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
                Robolectric.buildContentProvider(NativeBridge.class).create().get());
        assertTrue("Both stores must reconcile before accepting a fresh native exchange", runtime.enabled());
        call("publish", new Class<?>[0]);
        Bundle state = NativeBridge.asUid(WALLET_UID, "peek", null);
        assertEquals(8, state.getLong("readerGeneration"));
        assertEquals(8, state.getLong("readerLearningGeneration"));
        assertFalse(state.getBoolean("readerClearPending"));
        assertTrue(live("profiles").isEmpty());
        assertEquals(8, context.getSharedPreferences("nfc_probe_reader_v1", 0).getLong("generation", -1));
        set("checked", -1L); assertTrue(runtime.enabled());
        assertEquals("Repeating the handshake must not clear again", 8L, get("generation"));
    }

    @Test public void failedNativeRecoveryPreservesOldStoreUntilDurableClearSucceeds() throws Exception {
        addOriginal(false);
        SharedPreferences stored = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        stored.edit().putLong("generation", 7).commit();
        set("generation", 7L);
        Map<String,?> before = new HashMap<>(stored.getAll());
        EnvironmentProviderTest.CommitFault fault = new EnvironmentProviderTest.CommitFault(stored, false);
        Context app = context;
        set("context", new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return name.equals("nfc_probe_reader_v1") ? fault.preferences : super.getSharedPreferences(name, mode);
            }
        });
        install(Contract.NFC, NFC_UID, "17", 37);
        install(Contract.WALLET, WALLET_UID, Contract.WALLET_VERSION, Contract.WALLET_CODE);
        context.getSharedPreferences("reader_config", 0).edit().putBoolean("enabled", true)
                .putLong("generation", 1).putStringSet("accessAids", Set.of(AID)).commit();
        NativeBridge.delegate = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
                Robolectric.buildContentProvider(NativeBridge.class).create().get());
        assertFalse(runtime.enabled());
        assertEquals(before, stored.getAll());
        assertEquals(1, live("profiles").size());
        call("publish", new Class<?>[0]);
        Bundle failed = NativeBridge.asUid(WALLET_UID, "peek", null);
        assertEquals(8, failed.getLong("readerGeneration"));
        assertTrue(failed.getBoolean("readerClearPending"));
        assertEquals("SAVE_FAILED", failed.getString("readerClearCode"));
        assertTrue(failed.getString("readerResult", "").contains("保存失败"));
        set("checked", -1L);
        assertTrue(runtime.enabled());
        assertTrue(live("profiles").isEmpty());
        assertFalse(NativeBridge.asUid(WALLET_UID, "peek", null).getBoolean("readerClearPending"));
    }

    private void unsupportedDiagnosticsBeforeAndAfterClear(boolean unsupportedNfc) throws Exception {
        addOriginal(false);
        Map<String,?> nativeBefore = new HashMap<>(context.getSharedPreferences("nfc_probe_reader_v1", 0).getAll());
        assertTrue(runtime.retire()); runtime = new ReaderRuntime(getClass().getClassLoader());
        set("nativeWorker", new Handler(Looper.getMainLooper()));
        install(Contract.NFC, NFC_UID, unsupportedNfc ? "18" : "17", unsupportedNfc ? 99 : 37);
        install(Contract.WALLET, WALLET_UID, unsupportedNfc ? Contract.WALLET_VERSION : "unsupported",
            unsupportedNfc ? Contract.WALLET_CODE : 99);
        context.getSharedPreferences("reader_config", 0).edit().putBoolean("enabled", true)
            .putStringSet("accessAids", Set.of(AID)).commit();
        NativeBridge.calls.clear();
        NativeBridge.delegate = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(NativeBridge.class).create().get());
        String expected = unsupportedNfc ? "NFC版本不匹配" : "智能卡版本不匹配";
        for (int generation = 0; generation < 2; generation++) {
            if (generation == 1) {
                Bundle cleared = NativeBridge.asUid(WALLET_UID, "readerClear", null);
                assertEquals(1, cleared.getLong("generation")); assertTrue(cleared.getBoolean("readerClearPending"));
                assertTrue(NativeBridge.asUid(WALLET_UID, "peek", null).getString("readerInit", "").contains(expected));
            }
            set("checked", -1L); set("publishedAt", -1L);
            long now = SystemClock.elapsedRealtime();
            runtime.nativeField(true, now);
            byte[] packet = Review060RegressionTest.maturePacket(1000);
            runtime.nativeVendor(packet.length, packet, now);
            runtime.nativeTransaction(new byte[]{1, 2, 3, 4, 5}, now);
            runtime.nativeEeAction(134, 0, new byte[]{1, 2, 3, 4, 5}, null, now);
            shadowOf(Looper.getMainLooper()).idle();
            Bundle state = NativeBridge.asUid(WALLET_UID, "peek", null);
            assertTrue(state.getString("readerInit", "").contains(expected));
            assertEquals(generation, state.getLong("readerGeneration"));
            assertEquals(generation > 0, state.getBoolean("readerClearPending"));
            assertFalse(state.containsKey("readerLearningGeneration")); assertFalse(state.containsKey("readerLearningRows"));
            assertFalse(state.containsKey("readerLearningRevision")); assertFalse(runtime.enabled());
            assertEquals(nativeBefore, context.getSharedPreferences("nfc_probe_reader_v1", 0).getAll());
            assertEquals(0L, get("nativeOn")); assertEquals(0L, get("nativeVendor")); assertEquals(0L, get("hciEvents"));
            assertNull(get("learningControlObserver")); assertNull(get("extraFlushTask"));
            assertTrue(live("profiles").isEmpty()); assertTrue(live("observedProfiles").isEmpty());
        }
        assertTrue(NativeBridge.calls.getOrDefault("readerInit", 0) >= 2);
        for (String method : List.of("readerConfig", "readerEnabled", "readerStatus", "readerEvent", "readerClearResult", "readerLearningControlResult"))
            assertEquals("Refused version must not enter " + method, 0, (int)NativeBridge.calls.getOrDefault(method, 0));
        Bundle invalid = (Bundle)call("learningPublisherIdentity", new Class<?>[0]);
        invalid.putString("readerVersion", "test"); invalid.putString("readerResult", "test"); invalid.putString("readerInit", expected);
        invalid.putString("readerFeature", "unknown"); invalid.putString("readerHooks", "test");
        invalid.putLong("readerLearningGeneration", 1);
        assertEquals("INVALID", NativeBridge.asUid(NFC_UID, "readerInit", invalid).getString("code"));
        assertTrue(NativeBridge.asUid(WALLET_UID, "peek", null).getBoolean("readerClearPending"));
    }
    @Test public void unsupportedNfcPublishesDiagnosticsWithoutUsingOldEnabledConfigOrConfirmingClear() throws Exception {
        unsupportedDiagnosticsBeforeAndAfterClear(true);
    }
    @Test public void unsupportedWalletPublishesDiagnosticsWithoutUsingOldEnabledConfigOrConfirmingClear() throws Exception {
        unsupportedDiagnosticsBeforeAndAfterClear(false);
    }
}
