package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.Hooker;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Runs the shipped queued-refresh and hook paths against real Handler ordering. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class BackgroundWork0814Test {
    private static final String A = "0102030405", B = "060708090A";
    public static class RefreshBroker extends RefreshOwnershipTest.Broker {
        static int subscriptions, peeks;
        static List<Boolean> scans;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerSubscribe")) {
                assertNotNull(extras); assertTrue(extras.get("candidateSchema") instanceof Integer);
                assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, extras.getInt("candidateSchema")); subscriptions++;
            }
            if (method.equals("peek")) peeks++;
            if (method.equals("request")) scans.add(extras.getBoolean("scan"));
            return super.call(method, arg, extras);
        }
    }
    private RefreshOwnershipTest fixture;
    private HookLifecycleTest hooks;
    private SmartCoordinator smart;
    private ReaderRuntime reader;
    private Handler nativeWorker;
    private Context context;
    private static Object get(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field f = owner.getClass().getDeclaredField(name); f.setAccessible(true); f.set(owner, value);
    }
    @Before public void setup() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300)); context = RuntimeEnvironment.getApplication();
    }
    @After public void cleanup() {
        if (fixture != null) fixture.cleanup();
        if (hooks != null) hooks.cleanup();
        if (reader != null) assertTrue(reader.retire());
    }
    private void refreshSetup() throws Exception {
        fixture = new RefreshOwnershipTest(); fixture.setup(); smart = (SmartCoordinator) get(fixture, "smart");
        RefreshBroker.subscriptions = RefreshBroker.peeks = 0; RefreshBroker.scans = new ArrayList<>();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(RefreshBroker.class).create().get());
    }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    @Test public void queuedRefreshBurstHasOneAcquisitionAndOneCompletionSequence() throws Exception {
        refreshSetup();
        for (int i = 0; i < 80; i++) smart.refresh(true, "");
        idle(); assertEquals(1, RefreshBroker.requests); assertEquals(1, RefreshBroker.subscriptions);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
        assertEquals(2, RefreshBroker.peeks); // one early observation and one completion
        assertEquals(List.of(true), RefreshBroker.scans);
    }
    @Test public void activeUpgradePreservesImmediateCachedDecisionWithoutDuplicateRequest() throws Exception {
        refreshSetup();
        assertEquals(-1L, get(smart, "decisionCardRevision"));
        smart.refresh(false, ""); smart.refresh(true, ""); idle();
        assertEquals(1, RefreshBroker.requests); assertEquals(List.of(true), RefreshBroker.scans);
        assertTrue("The passive decision must not wait for the active scan deadline", (long) get(smart, "decisionCardRevision") >= 0);
    }
    @Test public void repeatedExplicitTeachingKeepsOneLabelAndOneAcquisition() throws Exception {
        refreshSetup();
        for (int i = 0; i < 40; i++) smart.refresh(true, A);
        idle(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
        assertEquals(1, RefreshBroker.requests);
        SmartEngine engine = (SmartEngine) get(fixture, "engine");
        assertEquals(1, engine.samples.size()); assertEquals(A, engine.samples.get(0).aid());
    }
    @Test public void distinctContactsAndRequestsAfterStartStillGetTheirOwnAcquisition() throws Exception {
        refreshSetup(); smart.refresh(true, "");
        set(smart, "tapSerial", 1L); smart.refresh(true, ""); idle();
        assertEquals(2, RefreshBroker.requests);
        smart.refresh(true, ""); idle(); assertEquals(3, RefreshBroker.requests);
    }
    @Test public void distinctTeachingTargetsAreNotMergedAndClearRemovesQueuedOwner() throws Exception {
        refreshSetup(); smart.refresh(true, A); smart.refresh(true, B); idle();
        assertEquals(2, RefreshBroker.requests);
        smart.refresh(true, A); assertEquals("OK", smart.clearLearningResult().getString("code")); smart.refresh(true, B); idle();
        assertEquals(3, RefreshBroker.requests);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
        SmartEngine engine = (SmartEngine) get(fixture, "engine");
        assertEquals(1, engine.samples.size()); assertEquals(B, engine.samples.get(0).aid());
    }
    private void installPackage(String name, String version, long code) {
        PackageInfo p = new PackageInfo(); p.packageName = name; p.versionName = version; p.setLongVersionCode(code);
        p.applicationInfo = new ApplicationInfo(); p.applicationInfo.packageName = name;
        shadowOf(context.getPackageManager()).installPackage(p);
    }
    private void startReader() throws Exception {
        ReaderAssociationFlowTest.Broker.enabled = true; ReaderAssociationFlowTest.Broker.generation = 0;
        ReaderAssociationFlowTest.Broker.rejected = new ArrayList<>(); ReaderAssociationFlowTest.Broker.resetSources();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(ReaderAssociationFlowTest.Broker.class).create().get());
        reader = new ReaderRuntime(getClass().getClassLoader()); reader.startNative("initialization regression");
        nativeWorker = (Handler) get(reader, "nativeWorker"); shadowOf(nativeWorker.getLooper()).idle();
    }
    private void verifyRecoveredReader() throws Exception {
        shadowOf(nativeWorker.getLooper()).idleFor(Duration.ofMillis(1500));
        reader.nativeField(true, SystemClock.elapsedRealtime()); shadowOf(nativeWorker.getLooper()).idle();
        assertEquals("初始化完成", get(reader, "initState")); assertEquals(1L, get(reader, "nativeOn"));
    }
    @Test public void missingWalletPackageDuringStartupRecoversWithoutReopeningApk() throws Exception {
        installPackage(Contract.NFC, "17", 37); startReader();
        installPackage(Contract.WALLET, Contract.WALLET_VERSION, Contract.WALLET_CODE);
        verifyRecoveredReader();
    }
    @Test public void missingNfcPackageDuringStartupRecoversWithoutReopeningApk() throws Exception {
        installPackage(Contract.WALLET, Contract.WALLET_VERSION, Contract.WALLET_CODE); startReader();
        installPackage(Contract.NFC, "17", 37); verifyRecoveredReader();
    }
    @Test public void unsupportedNfcContractRemainsDisabled() throws Exception {
        installPackage(Contract.WALLET, Contract.WALLET_VERSION, Contract.WALLET_CODE);
        installPackage(Contract.NFC, "different", 99); startReader();
        shadowOf(nativeWorker.getLooper()).idleFor(Duration.ofSeconds(20));
        reader.nativeField(true, SystemClock.elapsedRealtime()); shadowOf(nativeWorker.getLooper()).idle();
        assertEquals(0L, get(reader, "nativeOn")); assertTrue(((String) get(reader, "initState")).contains("版本不匹配"));
    }
    private Hooker reportedHook() throws Exception {
        hooks = new HookLifecycleTest(); hooks.setup();
        NfcModule module = (NfcModule) get(hooks, "module");
        Method loaded = HookLifecycleTest.class.getDeclaredMethod("loaded", String.class, boolean.class); loaded.setAccessible(true);
        module.onModuleLoaded((io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam) loaded.invoke(hooks, Contract.WALLET, false));
        Method ready = HookLifecycleTest.class.getDeclaredMethod("ready", String.class); ready.setAccessible(true); ready.invoke(hooks, Contract.WALLET);
        WalletRuntime wallet = (WalletRuntime) get(module, "runtime"); smart = wallet.smart;
        for (Object registration : (List<?>) get(hooks, "registrations")) {
            Method method = registration.getClass().getDeclaredMethod("method"); method.setAccessible(true);
            Executable target = (Executable) method.invoke(registration);
            if (target.getDeclaringClass() == HookLifecycleTest.Report.class) {
                Method hooker = registration.getClass().getDeclaredMethod("hooker"); hooker.setAccessible(true);
                return (Hooker) hooker.invoke(registration);
            }
        }
        throw new AssertionError("Missing report hook");
    }
    public static class Card {
        int reads; boolean broken;
        public String getAid() { reads++; if (broken) throw new IllegalStateException("Unavailable observation"); return A; }
    }
    private void observe(Hooker hook, Object card) throws Throwable {
        Object result = new Object(); int[] originals = {0};
        Chain chain = (Chain) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Chain.class}, (p, m, a) -> {
            if (m.getName().equals("getArg")) return card;
            if (m.getName().equals("proceed")) { originals[0]++; return result; }
            return null;
        });
        Object actual;
        try { actual = hook.intercept(chain); }
        catch (Throwable e) { throw new AssertionError("Optional observation escaped into the wallet", e); }
        assertSame(result, actual); assertEquals(1, originals[0]);
    }
    @Test public void disabledObservationHookDoesNotReadCard() throws Throwable {
        Hooker hook = reportedHook(); Card card = new Card(); set(smart, "enabled", false);
        observe(hook, card); assertEquals(0, card.reads);
    }
    @Test public void nullObservationCannotFailCompletedWalletCall() throws Throwable {
        Hooker hook = reportedHook(); set(smart, "enabled", true); observe(hook, null);
    }
    @Test public void failedCardReadCannotFailCompletedWalletCall() throws Throwable {
        Hooker hook = reportedHook(); Card card = new Card(); card.broken = true; set(smart, "enabled", true);
        observe(hook, card); assertEquals(1, card.reads);
    }
    @Test public void validObservationStillReadsCardAndRetiredHookDoesNot() throws Throwable {
        Hooker hook = reportedHook(); Card card = new Card(); set(smart, "enabled", true);
        observe(hook, card); assertEquals(1, card.reads);
        smart.close(); observe(hook, card); assertEquals(1, card.reads);
    }
}
