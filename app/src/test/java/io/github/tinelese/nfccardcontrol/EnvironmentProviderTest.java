package io.github.tinelese.nfccardcontrol;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.ApplicationInfo;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.Contract;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
public class EnvironmentProviderTest {
    private EnvironmentProvider provider;
    @Before public void setup() {
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET;
        info.applicationInfo.uid = 1027;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
    }
    @Test public void arbitraryApplicationsCannotReadWriteOrClaimBudget() {
        ShadowBinder.setCallingUid(23456);
        for (String method : new String[]{"peek", "before", "causalBefore", "request", "clear", "push", "claimScan", "readerEnabled", "readerConfig", "readerConfigWrite", "readerStatus", "readerClear", "readerClearResult", "readerInit", "readerReject", "readerCandidateState", "shortcutConfig", "shortcutWrite", "shortcutStatus"})
            assertThrows(SecurityException.class, () -> provider.call(method, null, new Bundle()));
    }
    @Test public void shortcutPreferenceIsOwnedByModuleAndStatusBySystem() {
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        Bundle config = new Bundle(); config.putBoolean("enabled", false);
        provider.call("shortcutWrite", null, config);
        assertFalse(provider.call("shortcutConfig", null, null).getBoolean("enabled"));
        assertThrows(SecurityException.class, () -> provider.call("shortcutStatus", null, config));
        ShadowBinder.setCallingUid(1000);
        assertThrows(SecurityException.class, () -> provider.call("shortcutWrite", null, config));
        provider.call("shortcutStatus", null, config);
        assertFalse(provider.call("shortcutStatus", null, null).getBoolean("enabled"));
        ShadowBinder.setCallingUid(1027);
        assertThrows(SecurityException.class, () -> provider.call("shortcutConfig", null, null));
    }
    @Test public void shortcutOnlyNotifiesOnEffectiveEdgesAndRejectsMalformedSettings() {
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        var context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("controller_ui", 0).edit().clear().commit();
        var uri = android.net.Uri.parse("content://" + EnvironmentProvider.AUTHORITY + "/shortcut");
        var count = new java.util.concurrent.atomic.AtomicInteger();
        var observer = new android.database.ContentObserver(null) {
            @Override public void onChange(boolean self) { count.incrementAndGet(); }
        };
        context.getContentResolver().registerContentObserver(uri, false, observer);
        try {
            Bundle config = new Bundle(); config.putBoolean("enabled", true);
            for (int i = 0; i < 10; i++) provider.call("shortcutWrite", null, config);
            assertEquals(0, count.get());
            config.putString("enabled", "false");
            assertEquals("INVALID", provider.call("shortcutWrite", null, config).getString("code"));
            assertTrue(provider.call("shortcutConfig", null, null).getBoolean("enabled"));
            for (boolean enabled : new boolean[]{false, false, true}) {
                config.putBoolean("enabled", enabled); provider.call("shortcutWrite", null, config);
            }
            assertEquals(2, count.get());
        } finally { context.getContentResolver().unregisterContentObserver(observer); }
    }
    @Test public void malformedReaderConfigCannotDisableCollectionOrReplaceInventory() {
        ShadowBinder.setCallingUid(1027);
        Bundle config = new Bundle(); config.putBoolean("enabled", true);
        config.putStringArrayList("accessAids", new java.util.ArrayList<>(java.util.List.of("0102030405")));
        provider.call("readerConfigWrite", null, config);
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("reader_config", 0);
        var before = prefs.getAll();
        config.putString("enabled", "true");
        config.putStringArrayList("accessAids", new java.util.ArrayList<>());
        assertEquals("INVALID", provider.call("readerConfigWrite", null, config).getString("code"));
        assertEquals("INVALID", provider.call("readerConfigWrite", null, null).getString("code"));
        assertEquals(before, prefs.getAll()); assertTrue(prefs.getBoolean("enabled", false));
    }
    @Test public void walletCanReadButCannotForgeSensorData() {
        ShadowBinder.setCallingUid(1000);
        Bundle data = new Bundle(); data.putLong("at", SystemClock.elapsedRealtime()); data.putString("source", "system");
        requestReceiver().send(0,data);shadowOf(Looper.getMainLooper()).idle();
        ShadowBinder.setCallingUid(1027);
        assertEquals("system", provider.call("peek", null, null).getString("source"));
        ShadowBinder.setCallingUid(1000);
        assertThrows(SecurityException.class, () -> provider.call("push", null, new Bundle()));
        ShadowBinder.setCallingUid(1027);
        assertThrows(IllegalArgumentException.class, () -> provider.call("push", null, new Bundle()));
        assertThrows(IllegalArgumentException.class, () -> provider.call("claimScan", null, null));
    }
    @Test public void nativeEventBridgeChecksWriterAndFreshnessWithoutStartingUi() {
        PackageInfo info = new PackageInfo(); info.packageName = Contract.NFC; info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = Contract.NFC; info.applicationInfo.uid = 1028;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        java.util.List<Bundle> received = new java.util.ArrayList<>(); Bundle subscribe = candidateAccess();
        subscribe.putParcelable("reply", new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle data) { received.add(data); }
        });
        ShadowBinder.setCallingUid(1027); provider.call("readerSubscribe", null, subscribe);
        Bundle publisher = new Bundle(); publisher.putString("readerLearningEpoch", "native-test");
        publisher.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos()); publisher.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        ShadowBinder.setCallingUid(1028); assertEquals("OK", provider.call("readerInit", null, publisher).getString("code"));
        assertTrue(provider.call("readerConfig", null, publisher).getBoolean("readerLearningAccepted"));
        Bundle event = new Bundle(); event.putString("type", "RF_ON"); event.putLong("at", SystemClock.elapsedRealtime());event.putString("value", "");event.putString("session", "native-test:contact");event.putLong("revision",0);
        ShadowBinder.setCallingUid(23456); assertThrows(SecurityException.class, () -> provider.call("readerEvent", null, event));
        ShadowBinder.setCallingUid(1028); provider.call("readerEvent", null, event); shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, received.size());
        event.putLong("at", SystemClock.elapsedRealtime() - 3001); provider.call("readerEvent", null, event);
        shadowOf(Looper.getMainLooper()).idle(); assertEquals(1, received.size());
    }
    @Test public void readerScopeConfigStatusAndClearAreUidBoundAndPersistent() {
        PackageInfo info=new PackageInfo();info.packageName=Contract.NFC;info.applicationInfo=new ApplicationInfo();
        info.applicationInfo.packageName=Contract.NFC;info.applicationInfo.uid=1027;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        ShadowBinder.setCallingUid(1027);Bundle config=new Bundle();config.putBoolean("enabled",true);
        config.putStringArrayList("accessAids",new java.util.ArrayList<>(java.util.List.of("0102030405")));
        provider.call("readerConfigWrite",null,config);assertTrue(provider.call("readerConfig",null,null).getBoolean("enabled"));
        assertEquals(java.util.List.of("0102030405"),provider.call("readerConfig",null,null).getStringArrayList("accessAids"));
        Bundle rejection=new Bundle();rejection.putString("aid","0102030405");provider.call("readerReject",null,rejection);
        assertEquals(1,provider.call("readerConfig",null,null).getParcelableArrayList("rejections").size());
        Bundle identity = new Bundle(); identity.putString("readerLearningEpoch", "scope-test-native");
        identity.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        identity.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos());
        assertEquals("OK", provider.call("readerInit", null, identity).getString("code"));
        assertTrue(provider.call("readerConfig", null, identity).getBoolean("readerLearningAccepted"));
        Bundle status = new Bundle(identity); status.putString("readerVersion", "test");
        status.putLong("readerLearningGeneration", 0); status.putLong("readerLearningRevision", 0);
        status.putParcelableArrayList("readerLearningRows", new java.util.ArrayList<>());
        assertEquals("OK", provider.call("readerStatus", null, status).getString("code"));
        assertEquals("test",provider.call("peek",null,null).getString("readerVersion"));
        Bundle clear = provider.call("readerClear", null, null); assertEquals("OK", clear.getString("code"));
        assertEquals(1, clear.getLong("generation")); assertEquals(1,provider.call("readerConfig",null,null).getLong("generation"));
        Bundle nativeClear = new Bundle(identity); nativeClear.putLong("generation", 1);
        nativeClear.putString("code", "SAVE_FAILED"); nativeClear.putString("reason", "native storage failed");
        assertEquals("OK", provider.call("readerClearResult", null, nativeClear).getString("code"));
        assertEquals("SAVE_FAILED", provider.call("peek", null, null).getString("readerClearCode"));
        assertTrue(provider.call("peek", null, null).getBoolean("readerClearPending"));
        nativeClear.putString("code", "OK"); nativeClear.putString("reason", "native clear committed");
        provider.call("readerClearResult", null, nativeClear);
        assertFalse(provider.call("peek", null, null).getBoolean("readerClearPending"));
        EnvironmentProvider another=Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        assertEquals(1,another.call("readerConfig",null,null).getLong("generation"));
        ShadowBinder.setCallingUid(23456);assertThrows(SecurityException.class,()->provider.call("readerStatus",null,status));
    }
    @Test public void switchEndpointIsMinimalAndCorrectionIdsDoNotDependOnClock() {
        PackageInfo info=new PackageInfo();info.packageName=Contract.NFC;info.applicationInfo=new ApplicationInfo();
        info.applicationInfo.packageName=Contract.NFC;info.applicationInfo.uid=1028;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        ShadowBinder.setCallingUid(1027);
        assertThrows(SecurityException.class,()->provider.call("readerEnabled",null,null));
        Bundle config=new Bundle();config.putBoolean("enabled",true);provider.call("readerConfigWrite",null,config);
        Bundle rejection=new Bundle();rejection.putString("aid","0102030405");rejection.putString("id","caller-cannot-pick");
        provider.call("readerReject",null,rejection);provider.call("readerReject",null,rejection);
        ShadowBinder.setCallingUid(1028);
        Bundle flag=provider.call("readerEnabled",null,null);
        assertEquals(java.util.Set.of("enabled"),flag.keySet());assertTrue(flag.getBoolean("enabled"));
        java.util.ArrayList<Bundle> rows=provider.call("readerConfig",null,null).getParcelableArrayList("rejections");
        assertEquals(2,rows.size());assertEquals(rows.get(0).getLong("at"),rows.get(1).getLong("at"));
        assertNotEquals(rows.get(0).getString("id"),rows.get(1).getString("id"));
        assertNotEquals("caller-cannot-pick",rows.get(0).getString("id"));
        EnvironmentProvider replacement=Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowBinder.setCallingUid(1027);replacement.call("readerReject",null,rejection);
        config.putBoolean("enabled",false);replacement.call("readerConfigWrite",null,config);
        ShadowBinder.setCallingUid(1028);
        Bundle next=replacement.call("readerConfig",null,null).<Bundle>getParcelableArrayList("rejections").get(0);
        assertNotEquals(rows.get(0).getString("id"),next.getString("id"));
        assertFalse(replacement.call("readerEnabled",null,null).getBoolean("enabled"));
    }
    @Test public void candidateAdmissionReadsLatestWithdrawalWithoutWaitingForSubscriber() {
        PackageInfo info=new PackageInfo();info.packageName=Contract.NFC;info.applicationInfo=new ApplicationInfo();
        info.applicationInfo.packageName=Contract.NFC;info.applicationInfo.uid=1028;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        Bundle publisher = candidateAccess(); publisher.putString("readerLearningEpoch", "candidate-admission");
        publisher.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos());
        ShadowBinder.setCallingUid(1028);
        assertEquals("OK", provider.call("readerInit", null, publisher).getString("code"));
        assertTrue(provider.call("readerConfig", null, publisher).getBoolean("readerLearningAccepted"));
        Bundle snapshot=new Bundle();snapshot.putString("type","CANDIDATE");snapshot.putString("session","candidate-admission:1");
        snapshot.putLong("readerLearningGeneration", 0);
        snapshot.putBundle("matches",new Bundle());snapshot.putString("scene", "");snapshot.putString("measurement", "scan");snapshot.putString("detail", "fixture");
        snapshot.putBoolean("evidenceReady",false);snapshot.putBoolean("requestComplete",false);
        snapshot.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); snapshot.putLong("requestConflictAt", -1);
        snapshot.putStringArrayList("requestEligible", new java.util.ArrayList<>());
        snapshot.putLong("requestQualifiedAt", -1); snapshot.putLong("requestObservedAt", -1); snapshot.putLong("requestEpoch", -1);
        snapshot.putString("value","0102030405");snapshot.putLong("revision",1);snapshot.putLong("at",SystemClock.elapsedRealtime());
        ShadowBinder.setCallingUid(1028);provider.call("readerEvent",null,snapshot);
        ShadowBinder.setCallingUid(1027);assertEquals("0102030405",provider.call("readerCandidateState",null,candidateAccess()).getString("value"));
        snapshot.putString("value","");snapshot.putLong("revision",2);
        ShadowBinder.setCallingUid(1028);provider.call("readerEvent",null,snapshot);
        ShadowBinder.setCallingUid(1027);Bundle actual=provider.call("readerCandidateState",null,candidateAccess());
        assertEquals("",actual.getString("value"));assertEquals(2,actual.getLong("revision"));
    }
    @Test public void expiredSensorCacheIsNotReturned() {
        // An expired real observation still has a nonnegative boot clock.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(120));
        ShadowBinder.setCallingUid(1000);
        Bundle data = new Bundle(); data.putLong("at", SystemClock.elapsedRealtime() - 90001); data.putString("source", "system");
        Bundle signals=new Bundle();signals.putInt("w:expired",-50);data.putBundle("signals",signals);
        data.putParcelable("location",new android.location.Location("passive"));data.putLong("capturedAt",data.getLong("at"));
        requestReceiver().send(0,data);shadowOf(Looper.getMainLooper()).idle();
        ShadowBinder.setCallingUid(1027);Bundle received=provider.call("peek",null,null);
        assertEquals("system",received.getString("source"));
        for(String key:new String[]{"signals","location","at","capturedAt"})assertFalse(key,received.containsKey(key));
    }
    @Test public void expiredRawMapsNeverSurviveTheDiagnosticHandshake() {
        Bundle data = new Bundle(); data.putLong("at", SystemClock.elapsedRealtime()); data.putLong("capturedAt", data.getLong("at"));
        data.putString("source", "system"); data.putString("collectorVersion", "test-collector"); data.putInt("cellCount", 2);
        for (String key : java.util.List.of("signals", "signalTimes", "signalMeasurements", "signalDetails", "sampledSignals", "wifiAliases", "futureRawMap")) {
            Bundle raw = new Bundle(); raw.putString("private-radio", "original-identifier"); data.putBundle(key, raw);
        }
        data.putString("ssid", "original-name"); data.putLong("wifiConnectionObservedAt", data.getLong("at"));
        data.putLong("bleScanGeneration", 12);
        requestReceiver().send(0, data); shadowOf(Looper.getMainLooper()).idle(); ShadowBinder.setCallingUid(1027);
        assertTrue(provider.call("peek", null, null).containsKey("signalDetails"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(90001));
        for (int i = 0; i < 3; i++) {
            Bundle expired = provider.call("peek", null, null);
            for (String key : java.util.List.of("signals", "signalTimes", "signalMeasurements", "signalDetails", "sampledSignals",
                    "wifiAliases", "futureRawMap", "ssid", "wifiConnectionObservedAt", "bleScanGeneration", "at", "capturedAt"))
                assertFalse(key, expired.containsKey(key));
            assertEquals("test-collector", expired.getString("collectorVersion")); assertEquals(2, expired.getInt("cellCount"));
        }
    }
    @Test public void shortcutWriteReportsDurabilityFailureAndRestoresTheOldPreference() {
        Context app = RuntimeEnvironment.getApplication();
        SharedPreferences backing = app.getSharedPreferences("controller_ui", 0);
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        for (boolean existed : new boolean[]{false, true}) {
            for (boolean throwsAfterWrite : new boolean[]{false, true}) {
                var editor = backing.edit().clear().putString("other", "keep");
                if (existed) editor.putBoolean("powerEntry", false);
                assertTrue(editor.commit());
                var before = backing.getAll();
                CommitFault fault = new CommitFault(backing, throwsAfterWrite);
                Context wrapped = new ContextWrapper(app) {
                    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                        return name.equals("controller_ui") ? fault.preferences : super.getSharedPreferences(name, mode);
                    }
                };
                var info = new android.content.pm.ProviderInfo(); info.authority = EnvironmentProvider.AUTHORITY;
                var checked = new EnvironmentProvider(); checked.attachInfo(wrapped, info);
                Bundle target = new Bundle(); target.putBoolean("enabled", existed);
                Bundle failed = checked.call("shortcutWrite", null, target);
                assertEquals("SAVE_FAILED", failed.getString("code"));
                assertEquals(before, backing.getAll());
                assertEquals(!existed, checked.call("shortcutConfig", null, null).getBoolean("enabled"));
                Bundle retried = checked.call("shortcutWrite", null, target);
                assertEquals(existed, retried.getBoolean("enabled"));
                assertEquals(existed, backing.getBoolean("powerEntry", !existed));
            }
        }
    }

    @Test public void stalledShortcutStorageLeavesTheEnvironmentSnapshotReadable() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        var reading = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var seconds = java.util.concurrent.TimeUnit.SECONDS;
        Context wrapped = new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                if (name.equals("controller_ui")) {
                    reading.countDown();
                    try { assertTrue(release.await(15, seconds)); }
                    catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                }
                return super.getSharedPreferences(name, mode);
            }
        };
        var checked = new EnvironmentProvider();
        var info = new android.content.pm.ProviderInfo();
        info.authority = EnvironmentProvider.AUTHORITY;
        checked.attachInfo(wrapped, info);
        var callers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            Bundle target = new Bundle();
            target.putBoolean("enabled", false);
            var save = callers.submit(() -> {
                ShadowBinder.setCallingUid(android.os.Process.myUid());
                return checked.call("shortcutWrite", null, target);
            });
            assertTrue(reading.await(5, seconds));
            try {
                var snapshot = callers.submit(() -> {
                    ShadowBinder.setCallingUid(android.os.Process.myUid());
                    return checked.call("peek", null, null);
                });
                assertTrue(snapshot.get(3, seconds).containsKey("collectorConnected"));
            } finally { release.countDown(); }
            assertFalse(save.get(5, seconds).getBoolean("enabled", true));
        } finally {
            release.countDown();
            callers.shutdownNow();
            assertTrue(callers.awaitTermination(5, seconds));
        }
    }

    @Test public void failedClearCommitCannotPublishOrPersistANewGenerationAndSameTargetRetries() {
        Context app = RuntimeEnvironment.getApplication(); SharedPreferences backing = app.getSharedPreferences("reader_config", 0);
        for (boolean throwsAfterWrite : new boolean[]{false, true}) {
            assertTrue(backing.edit().clear().putLong("generation", 4).commit());
            CommitFault fault = new CommitFault(backing, throwsAfterWrite);
            Context wrapped = new ContextWrapper(app) {
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    return name.equals("reader_config") ? fault.preferences : super.getSharedPreferences(name, mode);
                }
            };
            EnvironmentProvider checked = new EnvironmentProvider(); android.content.pm.ProviderInfo info = new android.content.pm.ProviderInfo();
            info.authority = EnvironmentProvider.AUTHORITY; checked.attachInfo(wrapped, info);
            ShadowBinder.setCallingUid(1027); Bundle target = new Bundle(); target.putLong("generation", 5);
            Bundle failed = checked.call("readerClear", null, target);
            assertEquals("SAVE_FAILED", failed.getString("code")); assertEquals(4, failed.getLong("generation"));
            assertEquals(4, checked.call("peek", null, null).getLong("readerGeneration")); assertEquals(4, backing.getLong("generation", -1));
            Bundle retried = checked.call("readerClear", null, target);
            assertEquals("OK", retried.getString("code")); assertEquals(5, retried.getLong("generation"));
            assertTrue(retried.getBoolean("readerClearPending")); assertEquals(5, backing.getLong("generation", -1));
            assertEquals(5, checked.call("readerClear", null, target).getLong("generation"));
            assertEquals(0, fault.applies);
        }
    }
    /** An Android cache may change before a commit returns false or throws. */
    public static final class CommitFault {
        public final SharedPreferences preferences;
        public int commits, applies;
        public CommitFault(SharedPreferences backing, boolean throwAfterFirstCommit) {
            preferences = (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("edit")) return invoke(method, backing, args);
                    SharedPreferences.Editor editor = backing.edit();
                    return java.lang.reflect.Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.Editor.class}, (editorProxy, action, values) -> {
                            if (action.getName().equals("commit")) {
                                commits++; Object result = invoke(action, editor, values);
                                if (commits == 1) {
                                    if (throwAfterFirstCommit) throw new IllegalStateException("Injected commit failure");
                                    return false;
                                }
                                return result;
                            }
                            if (action.getName().equals("apply")) applies++;
                            Object result = invoke(action, editor, values); return result == editor ? editorProxy : result;
                        });
                });
        }
        private static Object invoke(java.lang.reflect.Method method, Object receiver, Object[] args) throws Throwable {
            try { return method.invoke(receiver, args); }
            catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
        }
    }
    @Test public void scanAccountingSurvivesRecreationWithoutDisablingNewCollection() {
        assertTrue(requestBudget(provider).getBoolean("allowed"));
        EnvironmentProvider replacement = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        assertTrue(requestBudget(replacement).getBoolean("allowed"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1100));
        assertEquals(3, requestBudget(replacement).getInt("count"));
    }
    private ResultReceiver requestReceiver() {
        ShadowBinder.setCallingUid(1027);
        provider.call("request", null, new Bundle());
        var broadcasts = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        return broadcasts.get(broadcasts.size() - 1).getParcelableExtra("reply", ResultReceiver.class);
    }
    private static Bundle candidateAccess() {
        Bundle request = new Bundle(); request.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA); return request;
    }
    private Bundle observation() {
        Bundle data = new Bundle();
        data.putLong("at", SystemClock.elapsedRealtime());
        data.putLong("capturedAt", SystemClock.elapsedRealtime());
        data.putString("source", "system");
        data.putBoolean("locationEnabled", false);
        Bundle signals = new Bundle(); signals.putInt("w:example", -50); data.putBundle("signals", signals);
        return data;
    }
    private String freshness(long now, long requestedAt, Long capturedAt, long publishedAt) {
        Bundle sample = observation();
        sample.putBoolean("collectorConnected", true);
        if (capturedAt == null) sample.remove("capturedAt");
        else sample.putLong("capturedAt", capturedAt);
        sample.putLong("at", publishedAt);
        return EnvironmentStatus.failure(sample, now, requestedAt);
    }

    @Test public void missingCaptureNearBootCannotPassFreshness() {
        assertTrue(freshness(500, 300, null, 400).contains("新鲜"));
    }

    @Test public void captureAfterPublicationCannotPassFreshness() {
        assertTrue(freshness(5000, 3000, 4500L, 4000).contains("新鲜"));
    }

    @Test public void impossibleRequestClockCannotPassFreshness() {
        assertTrue(freshness(1000, 1001, 999L, 1000).contains("新鲜"));
        assertTrue(freshness(1000, -1, 0L, 1000).contains("新鲜"));
    }

    @Test public void validBootAndExactFreshnessBoundariesStillPass() {
        assertEquals("", freshness(0, 0, 0L, 0));
        assertEquals("", freshness(94000, 4000, 2000L, 4000));
        assertTrue(freshness(94001, 4000, 2000L, 4000).contains("新鲜"));
        assertTrue(freshness(94000, 4001, 2000L, 4000).contains("新鲜"));
    }

    @Test public void requestCarriesCallbackAndDataReturnsWithoutSystemProviderLookup() {
        ResultReceiver reply = requestReceiver(); assertNotNull(reply);
        reply.send(0, observation()); shadowOf(Looper.getMainLooper()).idle();
        Bundle received = provider.call("peek", null, null);
        assertTrue(received.getBoolean("collectorConnected"));
        assertFalse(received.getBoolean("locationEnabled"));
        assertEquals(-50, received.getBundle("signals").getInt("w:example"));
        assertEquals("", EnvironmentStatus.failure(received, SystemClock.elapsedRealtime(), SystemClock.elapsedRealtime()));
    }
    @Test public void absentCollectorDoesNotClaimLocationIsOffOrEnvironmentIsReady() {
        requestReceiver();
        Bundle received = provider.call("peek", null, null);
        assertFalse(received.containsKey("locationEnabled"));
        assertEquals("定位状态未知", EnvironmentStatus.location(received));
        assertTrue(EnvironmentStatus.failure(received, SystemClock.elapsedRealtime(), 0).contains("未应答"));
    }
    @Test public void lateReplyAfterClearCannotRestorePrivateEnvironment() {
        ResultReceiver pending = requestReceiver();
        provider.call("clear", null, null);
        pending.send(0, observation()); shadowOf(Looper.getMainLooper()).idle();
        Bundle received = provider.call("peek", null, null);
        assertFalse(received.getBoolean("collectorConnected"));
        assertNull(received.getBundle("signals"));
    }
    @Test public void olderRequestCannotOverwriteNewerObservation() {
        ResultReceiver old = requestReceiver();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1000));
        ResultReceiver current = requestReceiver();
        current.send(0, observation()); shadowOf(Looper.getMainLooper()).idle();
        Bundle bad = observation(); bad.putString("source", "obsolete");
        old.send(0, bad); shadowOf(Looper.getMainLooper()).idle();
        assertEquals("system", provider.call("peek", null, null).getString("source"));
        ShadowBinder.setCallingUid(1000);
        assertThrows(SecurityException.class, () -> provider.call("push", null, new Bundle()));
        ShadowBinder.setCallingUid(1027);
    }
    @Test public void handshakeAloneDoesNotCreateFreshSampleAndDenialsAreExplained() {
        ResultReceiver reply = requestReceiver(); Bundle ack = new Bundle(); ack.putString("collectorVersion", "0.2.1");
        ack.putString("wifiRequestState", "rejected"); ack.putString("wifiRequestError", "request diagnostic");
        reply.send(0, ack); shadowOf(Looper.getMainLooper()).idle();
        Bundle handshake = provider.call("peek", null, null);
        assertEquals("rejected", handshake.getString("wifiRequestState"));
        assertEquals("request diagnostic", handshake.getString("wifiRequestError"));
        assertFalse(handshake.containsKey("at")); assertFalse(handshake.containsKey("signals"));
        assertTrue(EnvironmentStatus.failure(handshake, SystemClock.elapsedRealtime(), 0).contains("新鲜"));
        Bundle denied = observation(); denied.putBundle("signals", new Bundle()); denied.putString("wifiError", "SecurityException");
        reply.send(0, denied); shadowOf(Looper.getMainLooper()).idle();
        assertTrue(EnvironmentStatus.failure(provider.call("peek", null, null), SystemClock.elapsedRealtime(), 0).contains("SecurityException"));
    }


    private Intent lastBroadcast() {
        var list = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        return list.get(list.size() - 1);
    }
    @Test public void passiveRefreshDoesNotRevokeAnInFlightActiveCapability() {
        ShadowBinder.setCallingUid(1027);
        Bundle active = new Bundle(); active.putBoolean("scan", true);
        provider.call("request", null, active);
        ResultReceiver budget = lastBroadcast().getParcelableExtra("budget", ResultReceiver.class);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1100));
        provider.call("request", null, new Bundle());
        assertTrue(claim(budget).getBoolean("allowed"));
        assertFalse(claim(budget).getBoolean("allowed"));
    }
    @Test public void dailyCountAndPreviousWallClockCannotDisableARequestedScan() {
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("scan_budget", 0);
        prefs.edit().putLong("day", System.currentTimeMillis()/86400000)
            .putInt("count", 100).putLong("last", System.currentTimeMillis()+86400000).commit();
        ShadowBinder.setCallingUid(1000);
        Bundle result = requestBudget(provider);
        assertTrue(result.getBoolean("allowed")); assertEquals(101, result.getInt("count"));
    }
    private Bundle requestBudget(EnvironmentProvider broker) {
        ShadowBinder.setCallingUid(1027); Bundle active = new Bundle(); active.putBoolean("scan", true);
        broker.call("request", null, active);
        return claim(lastBroadcast().getParcelableExtra("budget", ResultReceiver.class));
    }
    private Bundle claim(ResultReceiver budget) {
        Bundle result = new Bundle(), request = new Bundle();
        request.putParcelable("reply", new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle data) { result.putAll(data); }
        });
        budget.send(0, request); shadowOf(Looper.getMainLooper()).idle();
        return result;
    }
    @Test public void budgetIsChargedOnlyWhenCollectorIsActuallyReady() {
        ShadowBinder.setCallingUid(1027);
        Bundle request = new Bundle(); request.putBoolean("scan", true);
        provider.call("request", null, request);
        assertEquals(0, provider.call("peek", null, null).getInt("scanCount"));
        assertNull(lastBroadcast().getBundleExtra("scanGrant"));
        ResultReceiver budget = lastBroadcast().getParcelableExtra("budget", ResultReceiver.class);
        assertNotNull(budget); assertTrue(claim(budget).getBoolean("allowed"));
        assertEquals(1, provider.call("peek", null, null).getInt("scanCount"));
        assertFalse(claim(budget).getBoolean("allowed"));
        assertEquals(1, provider.call("peek", null, null).getInt("scanCount"));
    }
    @Test public void burstRequestsMergeButActiveUpgradeDoesNotWait() {
        requestReceiver();
        int before = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size();
        for (int i = 0; i < 100; i++) provider.call("request", null, new Bundle());
        assertEquals(before, shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size());
        Bundle active = new Bundle(); active.putBoolean("scan", true);
        provider.call("request", null, active);
        assertEquals(before + 1, shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size());
        assertNotNull(lastBroadcast().getParcelableExtra("budget", ResultReceiver.class));
        assertEquals(100, provider.call("peek", null, null).getLong("requestsMerged"));
    }
    @Test public void clearRevokesUnspentBudgetAndAllowsImmediateNewRequest() {
        ShadowBinder.setCallingUid(1027);
        Bundle active = new Bundle(); active.putBoolean("scan", true);
        provider.call("request", null, active);
        ResultReceiver old = lastBroadcast().getParcelableExtra("budget", ResultReceiver.class);
        provider.call("clear", null, null);
        assertFalse(claim(old).getBoolean("allowed"));
        provider.call("request", null, active);
        assertTrue(claim(lastBroadcast().getParcelableExtra("budget", ResultReceiver.class)).getBoolean("allowed"));
    }
    @Test public void unusedOrExpiredRequestsDoNotConsumeDailyAllowance() {
        ShadowBinder.setCallingUid(1027);
        Bundle active = new Bundle(); active.putBoolean("scan", true);
        provider.call("request", null, active);
        ResultReceiver old = lastBroadcast().getParcelableExtra("budget", ResultReceiver.class);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5));
        assertFalse(claim(old).getBoolean("allowed"));
        assertEquals(0, provider.call("peek", null, null).getInt("scanCount"));
    }
    @Test public void historicalLookupNeverSubstitutesAResultReceivedAfterEvent() {
        ResultReceiver reply = requestReceiver();
        Bundle first = observation(); first.putString("marker", "before"); reply.send(0, first);
        long cutoff = SystemClock.elapsedRealtime();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20));
        Bundle later = observation(); later.putString("marker", "after"); reply.send(0, later);
        Bundle request = new Bundle(); request.putLong("cutoff", cutoff);
        assertEquals("before", provider.call("before", null, request).getString("marker"));
        assertEquals("after", provider.call("peek", null, null).getString("marker"));
        provider.call("clear", null, null);
        assertTrue(provider.call("before", null, request).isEmpty());
    }
    @Test public void historicalLookupDoesNotInventSceneForAnEarlierEvent() {
        ResultReceiver reply = requestReceiver(); long cutoff = SystemClock.elapsedRealtime();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); reply.send(0, observation());
        Bundle request = new Bundle(); request.putLong("cutoff", cutoff);
        assertTrue(provider.call("before", null, request).isEmpty());
    }
    @Test public void budgetRoundTripUsesFrameworkParcelableOnBothSides() {
        ShadowBinder.setCallingUid(1027); Bundle active = new Bundle(); active.putBoolean("scan", true);
        provider.call("request", null, active);
        ResultReceiver budget = lastBroadcast().getParcelableExtra("budget", ResultReceiver.class);
        assertEquals(ResultReceiver.class, budget.getClass());
        Bundle answer = new Bundle();
        ResultReceiver response = io.github.tinelese.nfccardcontrol.core.IpcReceivers.transport(new ResultReceiver(null) {
            protected void onReceiveResult(int code, Bundle data) { answer.putAll(data); }
        });
        Bundle request = new Bundle(); request.putParcelable("reply", response);
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(request); parcel.setDataPosition(0);
            ShadowBinder.setCallingUid(1000); budget.send(0, parcel.readBundle(ResultReceiver.class.getClassLoader()));
        } finally { parcel.recycle(); ShadowBinder.setCallingUid(1027); }
        assertTrue(answer.getBoolean("allowed"));
        Bundle status = provider.call("peek", null, null);
        assertEquals(1, status.getInt("scanCount"));
        assertEquals(1L, status.getLong("budgetCallbacks")); assertEquals(1L, status.getLong("budgetReplies"));
    }

    @Test public void shortcutRecoversTextOffAndAcceptsACanonicalWrite() {
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("controller_ui", 0);
        prefs.edit().putString("powerEntry", "false").commit();
        try {
            assertFalse(provider.call("shortcutConfig", null, null).getBoolean("enabled", true));
            Bundle request = new Bundle(); request.putBoolean("enabled", true);
            assertTrue(provider.call("shortcutWrite", null, request).getBoolean("enabled"));
            assertTrue(prefs.getBoolean("powerEntry", false));
        } finally { prefs.edit().remove("powerEntry").commit(); }
    }

    @Test public void malformedAccountingDayCannotBreakPeekOrTheNextRequestedScan() {
        ShadowBinder.setCallingUid(1027);
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("scan_budget", 0);
        prefs.edit().putString("day", "old").putInt("count", 12).commit();
        assertEquals(0, provider.call("peek", null, null).getInt("scanCount"));
        assertEquals(1, requestBudget(provider).getInt("count"));
        assertEquals(1, provider.call("peek", null, null).getInt("scanCount"));
    }
    @Test public void malformedAccountingCountCannotConsumeTheActiveScanWithoutAReply() {
        ShadowBinder.setCallingUid(1027);
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("scan_budget", 0);
        prefs.edit().putLong("day", System.currentTimeMillis()/86400000).putString("count", "NaN").commit();
        Bundle result = requestBudget(provider);
        assertTrue(result.getBoolean("allowed")); assertEquals(1, result.getInt("count"));
        assertEquals(1, provider.call("peek", null, null).getInt("scanCount"));
    }
    @Test public void accountingCannotUnderflowOrWrapAndNeverBlocksTheRequestedScan() {
        ShadowBinder.setCallingUid(1027);
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("scan_budget", 0);
        prefs.edit().putLong("day", System.currentTimeMillis()/86400000).putInt("count", -4).commit();
        assertEquals(0, provider.call("peek", null, null).getInt("scanCount"));
        prefs.edit().putInt("count", Integer.MAX_VALUE).commit();
        Bundle result = requestBudget(provider);
        assertTrue(result.getBoolean("allowed")); assertEquals(Integer.MAX_VALUE, result.getInt("count"));
        assertEquals(Integer.MAX_VALUE, provider.call("peek", null, null).getInt("scanCount"));
    }
    @Test public void failedDispatchIsRetryableAndLeavesPreviousHandshakeIntact() {
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        var sent = new java.util.ArrayList<Intent>();
        Context wrapped = new ContextWrapper(RuntimeEnvironment.getApplication()) {
            @Override public void sendBroadcast(Intent intent) {
                sent.add(intent);
                if (sent.size() == 2) throw new IllegalStateException("unavailable");
            }
        };
        var checked = new EnvironmentProvider();
        var info = new android.content.pm.ProviderInfo(); info.authority = EnvironmentProvider.AUTHORITY;
        checked.attachInfo(wrapped, info);
        checked.call("request", null, null);
        ResultReceiver live = sent.get(0).getParcelableExtra("reply", ResultReceiver.class);
        Bundle packet = new Bundle(); packet.putString("collectorSession", "original");
        live.send(0, packet);
        assertTrue(checked.call("peek", null, null).getBoolean("collectorConnected"));
        Bundle active = new Bundle(); active.putBoolean("scan", true);
        assertThrows(IllegalStateException.class, () -> checked.call("request", null, active));
        Bundle unchanged = checked.call("peek", null, null);
        assertTrue(unchanged.getBoolean("collectorConnected")); assertEquals(1, unchanged.getLong("requestsSent"));
        checked.call("request", null, null); assertEquals(2, sent.size());
        checked.call("request", null, active); assertEquals(3, sent.size());
        checked.call("request", null, active); assertEquals(3, sent.size());
    }
    @Test public void failedPrewarmSwitchRetriesOnceAcrossProviderRecreation() {
        Context app=RuntimeEnvironment.getApplication();
        var sent=new java.util.ArrayList<Intent>();
        Context wrapped=new ContextWrapper(app) {
            @Override public void sendBroadcast(Intent intent) {
                sent.add(intent);
                if (sent.size()==1 || sent.size()==3) throw new IllegalStateException("unavailable");
            }
        };
        var info=new android.content.pm.ProviderInfo(); info.authority=EnvironmentProvider.AUTHORITY;
        ShadowBinder.setCallingUid(1027);
        for (boolean enabled : new boolean[]{true,false}) {
            Bundle config=new Bundle(); config.putBoolean("enabled",enabled);
            var first=new EnvironmentProvider(); first.attachInfo(wrapped,info);
            assertThrows(IllegalStateException.class,()->first.call("readerConfigWrite",null,config));
            var second=new EnvironmentProvider(); second.attachInfo(wrapped,info);
            second.call("readerConfigWrite",null,config); second.call("readerConfigWrite",null,config);
            assertEquals(enabled?2:4,sent.size());
            assertEquals(enabled,sent.get(sent.size()-1).getBooleanExtra("wifiPrewarmAllowed",!enabled));
        }
        assertEquals(1L,app.getSharedPreferences("reader_config",0).getLong("pauseRevision",0));
    }
    @Test public void invalidSwitchCannotEnablePreparationOrBlockOrdinaryRequest() {
        var app=RuntimeEnvironment.getApplication(); var prefs=app.getSharedPreferences("reader_config",0);
        prefs.edit().putString("enabled","true").commit();
        ShadowBinder.setCallingUid(1027); provider.call("request",null,null);
        var intents=shadowOf(app).getBroadcastIntents();
        assertFalse(intents.get(intents.size()-1).getBooleanExtra("wifiPrewarmAllowed",true));
        Bundle config=new Bundle(); config.putBoolean("enabled",false);
        provider.call("readerConfigWrite",null,config); assertFalse(prefs.getBoolean("enabled",true));
    }
    @Test public void malformedReaderInventoryCanBeRestoredByExplicitCatalogWrite() {
        var prefs=RuntimeEnvironment.getApplication().getSharedPreferences("reader_config",0);
        prefs.edit().putInt("accessAids",1).commit();
        ShadowBinder.setCallingUid(1027); Bundle config=new Bundle(); config.putBoolean("enabled",true);
        config.putStringArrayList("accessAids",new java.util.ArrayList<>(java.util.List.of("0102030405")));
        provider.call("readerConfigWrite",null,config);
        assertEquals(java.util.Set.of("0102030405"),prefs.getStringSet("accessAids",null));
    }
}
