package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.view.MotionEvent;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.libxposed.api.*;
import io.github.libxposed.api.XposedInterface.*;
import io.github.libxposed.api.XposedModuleInterface.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Runs real module lifecycle/Hooker code with a recording framework, without instrumenting ART. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class HookLifecycleTest {
    private static final String POPUP_AID = "A00000000001";
    private NfcModule module;
    private int detached;
    private final List<Registration> registrations = new ArrayList<>();
    private record Registration(Executable method, Hooker hooker, boolean[] removed, HookHandle handle) {}
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }
    @Before public void setup() {
        module = new NfcModule(); Prefs.enabled = true; Prefs.defaultEnabled = false;
        XposedInterface framework = proxy(XposedInterface.class, (p, m, a) -> {
            if (m.getName().equals("getModuleApplicationInfo")) {
                ApplicationInfo info = new ApplicationInfo(); info.uid = 10001; return info;
            }
            if (m.getName().equals("hook")) {
                Executable method = (Executable) a[0];
                return proxy(HookBuilder.class, (b, bm, ba) -> {
                    if (!bm.getName().equals("intercept")) return b;
                    boolean[] removed = {false};
                    HookHandle handle = proxy(HookHandle.class, (h, hm, ha) -> {
                        if (hm.getName().equals("unhook")) { removed[0] = true; return null; }
                        if (hm.getName().equals("getExecutable")) return method;
                        return null;
                    });
                    registrations.add(new Registration(method, (Hooker) ba[0], removed, handle));
                    return handle;
                });
            }
            return null;
        });
        module.attachFramework(framework, () -> detached++);
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.versionName = Contract.WALLET_VERSION; info.setLongVersionCode(Contract.WALLET_CODE);
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
    }
    @After public void cleanup() {
        assertTrue(module.onHotReloading(proxy(HotReloadingParam.class, (p,m,a) -> null)));
    }
    private ModuleLoadedParam loaded(String process, boolean system) {
        return proxy(ModuleLoadedParam.class, (p,m,a) -> m.getName().equals("isSystemServer") ? system : process);
    }
    private final ClassLoader host = new ClassLoader(getClass().getClassLoader()) {
        @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
            if (name.equals(Event.class.getName() + "$PayOperType")) return Operation.class;
            if (name.equals(Monitor.class.getName() + "$c")) return MonitorKind.class;
            return switch (name) {
                case "com.miui.tsmclient.database.TSMPublicProvider" -> Provider.class;
                case "com.miui.tsmclient.ui.quick.CardStackLayout" -> Stack.class;
                case "l7.l0" -> SwipeFragment.class;
                case "com.miui.tsmclient.entity.SwipingCardList" -> SwipeList.class;
                case "com.miui.tsmclient.ui.quick.CardStackAdapter" -> Adapter.class;
                case "com.miui.tsmclient.entity.eventbus.ContactLessPayEvent" -> Event.class;
                case "com.miui.tsmclient.entity.eventbus.ContactLessPayEvent$PayOperType" -> Operation.class;
                case "com.miui.tsmclient.App" -> App.class;
                case "i5.c" -> Prefs.class;
                case "com.miui.tsmclient.util.w2" -> NativePrefs.class;
                case "com.miui.tsmclient.ui.settings.d" -> DefaultSettings.class;
                case "com.miui.tsmclient.ui.settings.d$d" -> DefaultDialog.class;
                case "com.miui.tsmclient.service.NfcEventMonitorService" -> Monitor.class;
                case "i5.h" -> Reader.class;
                case "com.miui.tsmclient.hcievent.HciEventInfo" -> Hci.class;
                case "com.miui.tsmclient.util.l3" -> Island.class;
                case "com.miui.tsmclient.hcievent.d", "j6.a" -> Parser.class;
                case "com.miui.tsmclient.entity.CardInfo" -> Card.class;
                case "com.miui.tsmclient.service.DaemonService" -> Daemon.class;
                case "com.miui.tsmclient.aipick.SmartSelectCardCommunicateUtil" -> Report.class;
                case "com.android.server.am.ActivityManagerService" -> Ams.class;
                case "com.android.nfc.NfcReaderDetector" -> Detector.class;
                case "com.android.nfc.NfcReaderDetector$ReaderDetectorHandler" -> DetectorHandler.class;
                case "com.android.nfc.ReaderEntry" -> ReaderEntry.class;
                case "com.android.nfc.dhimpl.NativeNfcManager" -> NativeManager.class;
                default -> super.loadClass(name);
            };
        }
    };
    private void ready(String pkg) {
        module.onPackageReady(proxy(PackageReadyParam.class, (p,m,a) -> switch(m.getName()) {
            case "getPackageName" -> pkg;
            case "getClassLoader" -> host;
            default -> null;
        }));
    }
    public static class ReaderEntry {}
    public static class NativeManager {
        public void notifyRfFieldActivated() {}
        public void notifyRfFieldDeactivated() {}
        public void notifyTransactionListeners(byte[] aid, byte[] data, String source) {}
        public void notifyVendorSpecificEvent(int type, int length, byte[] data) {}
    }
    public static class Detector {public boolean isInFence(){return true;}}
    public static class DetectorHandler {
        public byte[] getBestAid(ReaderEntry a,ReaderEntry b){return null;}
        public void doReaderCardMatchLogic(byte[] aid){}
        public void handleMessage(android.os.Message message){}
    }
    @Test public void nfcRoleInstallsReaderAndHciHooksAndHonorsReloadGate()throws Exception{
        module.onModuleLoaded(loaded(Contract.NFC,false));ready(Contract.NFC);
        assertEquals(4,registrations.size());ReaderRuntime r=(ReaderRuntime)field("readerRuntime");assertNotNull(r);
        Field worker = ReaderRuntime.class.getDeclaredField("nativeWorker"); worker.setAccessible(true);
        shadowOf(((Handler)worker.get(r)).getLooper()).idle();
        assertTrue(r.gate.enter());assertFalse(module.onHotReloading(proxy(HotReloadingParam.class,(p,m,a)->null)));
        r.gate.leave();assertTrue(module.onHotReloading(proxy(HotReloadingParam.class,(p,m,a)->null)));
    }
    private Chain chain(Object[] args, Object nativeResult, int[] calls) {
        return proxy(Chain.class, (p,m,a) -> switch(m.getName()) {
            case "getArg" -> args[(Integer) a[0]];
            case "proceed" -> { calls[0]++; yield nativeResult; }
            default -> null;
        });
    }
    private Object field(String name) throws Exception {
        Field f = NfcModule.class.getDeclaredField(name); f.setAccessible(true); return f.get(module);
    }
    @Test public void unrelatedProcessesAndPackagesInstallNothing() {
        module.onModuleLoaded(loaded("android:ui", false));
        ready(Contract.WALLET);
        assertEquals(1, detached); assertTrue(registrations.isEmpty());
    }
    @Test public void mainInstallsOnceAndIgnoresOtherPackageCallbacks() {
        module.onModuleLoaded(loaded(Contract.WALLET, false));
        ready("unrelated.package"); assertTrue(registrations.isEmpty());
        ready(Contract.WALLET); assertEquals(21, registrations.size());
        ready(Contract.WALLET); assertEquals(21, registrations.size());
        assertTrue(registrations.stream().noneMatch(r -> r.removed()[0]));
        assertEquals(0, detached);
    }
    @Test public void bothModeWritesAreObservedAtTheSharedWriterAfterNativePersistence() throws Throwable {
        module.onModuleLoaded(loaded(Contract.WALLET, false)); ready(Contract.WALLET);
        List<Registration> writers = registrations.stream().filter(r -> r.method().getDeclaringClass() == NativePrefs.class
            && r.method().getName().equals("m")).toList();
        assertEquals(1, writers.size());
        assertTrue("The old intelligent-only hook must not double-notify", registrations.stream()
            .noneMatch(r -> r.method().getDeclaringClass() == Prefs.class && r.method().getName().equals("e")));
        SmartCoordinator smart = ((WalletRuntime)field("runtime")).smart;
        Context context = RuntimeEnvironment.getApplication();
        Object marker = new Object(); int[] writes = {0};
        for (String key : List.of("key_switch_quick_pick_card", "key_switch_intelligent_pick_card")) {
            long before = (Long) Review060RegressionTest.get(smart, "modeRevision");
            Object[] args = {context, key, true};
            Chain write = proxy(Chain.class, (p, method, values) -> switch (method.getName()) {
                case "getArg" -> args[(Integer)values[0]];
                case "proceed" -> {
                    assertEquals("The mode must be revoked after the native writer runs", before,
                        ((Long)Review060RegressionTest.get(smart, "modeRevision")).longValue());
                    NativePrefs.m(context, key, true); writes[0]++; yield marker;
                }
                default -> null;
            });
            assertSame(marker, writers.get(0).hooker().intercept(write));
            assertEquals(before + 1, Review060RegressionTest.get(smart, "modeRevision"));
            assertEquals(true, Review060RegressionTest.get(smart, "modeChangePending"));
            assertEquals(false, Review060RegressionTest.get(smart, "modeDecisionReady"));
        }
        assertEquals(2, writes[0]); assertTrue(Prefs.defaultEnabled); assertTrue(Prefs.enabled);
        assertTrue("Both enabled must remain an enabled quick-card mode", smart.switchOn(context));
    }
    @Test public void unrelatedSharedPreferenceWritesLeaveModeAndManualIntentUntouched() throws Throwable {
        PopupFixture fixture = automaticPopup(new PopupCard());
        Registration writer = registrations.stream().filter(r -> r.method().getDeclaringClass() == NativePrefs.class
            && r.method().getName().equals("m")).findFirst().orElseThrow();
        long revision = (Long)Review060RegressionTest.get(fixture.smart(), "modeRevision");
        int[] writes = {0};
        for (String key : Arrays.asList("key_switch_quick_pick_card_extra", "key_simple_card_swipe_switch", null))
            assertSame(fixture.original(), writer.hooker().intercept(chain(
                new Object[]{fixture.context(), key, false}, fixture.original(), writes)));
        assertEquals(3, writes[0]); assertEquals(revision, Review060RegressionTest.get(fixture.smart(), "modeRevision"));
        assertEquals(true, Review060RegressionTest.get(fixture.smart(), "modeDecisionReady"));
        assertNull("Unrelated writes must not turn off the automatic policy", automaticPopup(fixture));
        Intent manual = new Intent(fixture.intent()).putExtra("event_source", "double_click_power");
        assertSame(fixture.original(), fixture.hook().hooker().intercept(chain(
            new Object[]{MonitorKind.RF_ON, manual}, fixture.original(), fixture.calls())));
        assertEquals(1, fixture.calls()[0]);
    }
    @Test public void automaticPopupHookPassesTheRealEnumToPolicyAndBlocksOnlyAutomaticAccess() throws Throwable {
        module.onModuleLoaded(loaded(Contract.WALLET, false)); ready(Contract.WALLET);
        Registration popup = registrations.stream().filter(r -> r.method().getDeclaringClass() == Monitor.class
            && r.method().getName().equals("x")).findFirst().orElseThrow();
        WalletRuntime runtime = (WalletRuntime) field("runtime");
        SmartCoordinator smart = runtime.smart;
        Context context = RuntimeEnvironment.getApplication();
        String aid = "A00000000001";
        for (var state : Map.<String,Object>of("enabled", true, "context", context, "actual", aid,
                "accessAids", Set.of(aid), "cardObjects", Map.of(aid, new PopupCard())).entrySet()) {
            Field field = SmartCoordinator.class.getDeclaredField(state.getKey()); field.setAccessible(true); field.set(smart, state.getValue());
        }
        setSmart(smart, "quickMode", SmartCoordinator.QuickMode.SMART); setSmart(smart, "modeDecisionReady", true);
        android.provider.Settings.Secure.putInt(context.getContentResolver(), "key_simple_card_swipe_switch", 1);
        Intent automatic = new Intent("com.miui.intent.action.DOUBLE_CLICK").setPackage(Contract.WALLET)
            .putExtra("event_source", "key_rf_on").putExtra("event_source_type", "com.miui.nfc.action.RF_ON");
        int[] calls = {0}; Object nativeValue = new Object();
        assertNull(popup.hooker().intercept(chain(new Object[]{MonitorKind.RF_ON, automatic}, nativeValue, calls)));
        assertEquals(0, calls[0]);
        Intent explicit = new Intent(automatic).putExtra("event_source", "double_click_power");
        assertSame(nativeValue, popup.hooker().intercept(chain(new Object[]{MonitorKind.RF_ON, explicit}, nativeValue, calls)));
        assertEquals(1, calls[0]);
        android.provider.Settings.Secure.putInt(context.getContentResolver(), "key_simple_card_swipe_switch", 0);
        assertSame(nativeValue, popup.hooker().intercept(chain(new Object[]{MonitorKind.RF_ON, automatic}, nativeValue, calls)));
        assertEquals(2, calls[0]);
    }
    @Test public void coldAutomaticPopupEnumStillReachesTheOriginalWithoutHookTypeFailure() throws Throwable {
        module.onModuleLoaded(loaded(Contract.WALLET, false)); ready(Contract.WALLET);
        Registration popup = registrations.stream().filter(r -> r.method().getDeclaringClass() == Monitor.class
            && r.method().getName().equals("x")).findFirst().orElseThrow();
        Object nativeValue = new Object(); int[] calls = {0};
        assertSame(nativeValue, popup.hooker().intercept(chain(new Object[]{MonitorKind.RF_ON, new Intent()}, nativeValue, calls)));
        assertEquals(1, calls[0]);
    }
    private record PopupFixture(Registration hook, SmartCoordinator smart, Context context,
                                Intent intent, Object original, int[] calls) {}
    private PopupFixture automaticPopup(PopupCard card) throws Exception {
        module.onModuleLoaded(loaded(Contract.WALLET, false)); ready(Contract.WALLET);
        Registration hook = registrations.stream().filter(r -> r.method().getDeclaringClass() == Monitor.class
            && r.method().getName().equals("x")).findFirst().orElseThrow();
        SmartCoordinator smart = ((WalletRuntime) field("runtime")).smart;
        Context context = RuntimeEnvironment.getApplication();
        for (var state : Map.<String,Object>of("enabled", true, "context", context, "actual", POPUP_AID,
                "accessAids", Set.of(POPUP_AID), "cardObjects", Map.of(POPUP_AID, card)).entrySet())
            setSmart(smart, state.getKey(), state.getValue());
        setSmart(smart, "quickMode", SmartCoordinator.QuickMode.SMART); setSmart(smart, "modeDecisionReady", true);
        android.provider.Settings.Secure.putInt(context.getContentResolver(), "key_simple_card_swipe_switch", 1);
        // The actual NfcEventMonitorService.k envelope, passed to its installed x Hooker.
        Intent intent = new Intent("com.miui.intent.action.DOUBLE_CLICK").setPackage(Contract.WALLET)
            .putExtra("event_source", "key_rf_on").putExtra("event_source_type", "com.miui.nfc.action.RF_ON")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return new PopupFixture(hook, smart, context, intent, new Object(), new int[]{0});
    }
    private Object automaticPopup(PopupFixture fixture) throws Throwable {
        return fixture.hook().hooker().intercept(chain(new Object[]{MonitorKind.RF_ON, fixture.intent()}, fixture.original(), fixture.calls()));
    }
    private static void setSmart(SmartCoordinator smart, String name, Object value) {
        try {
            Field field = SmartCoordinator.class.getDeclaredField(name); field.setAccessible(true); field.set(smart, value);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    @Test public void equivalentCardRegistryRefreshStillSuppressesAutomaticPopup() throws Throwable {
        PopupCard card = new PopupCard(); PopupFixture fixture = automaticPopup(card);
        Map<String,Object> original = Map.of(POPUP_AID, card);
        setSmart(fixture.smart(), "cardObjects", original);
        card.onAid = () -> {
            if (card.aidReads == 1)
                setSmart(fixture.smart(), "cardObjects", Collections.unmodifiableMap(new HashMap<>(original)));
        };
        assertNull("Equivalent card registry refresh must not open the native automatic page", automaticPopup(fixture));
        assertEquals("Equivalent registry refresh must not proceed to native x", 0, fixture.calls()[0]);
        assertEquals("The refreshed card must be checked once more", 2, card.aidReads);
    }
    @Test public void equivalentAccessRegistryRefreshStillSuppressesAutomaticPopup() throws Throwable {
        PopupCard card = new PopupCard(); PopupFixture fixture = automaticPopup(card);
        card.onAid = () -> {
            if (card.aidReads == 1)
                setSmart(fixture.smart(), "accessAids", Collections.unmodifiableSet(new HashSet<>(Set.of(POPUP_AID))));
        };
        assertNull("Equivalent access registry refresh must not open the native automatic page", automaticPopup(fixture));
        assertEquals("Equivalent access refresh must not proceed to native x", 0, fixture.calls()[0]);
        assertEquals(2, card.aidReads);
    }
    @Test public void refreshedSecureOrMissingCardKeepsAutomaticPopup() throws Throwable {
        PopupFixture fixture = automaticPopup(new PopupCard());
        for (String change : List.of("secure", "missing_object", "missing_access")) {
            PopupCard initial = new PopupCard(), secured = new PopupCard(); secured.secure = true;
            setSmart(fixture.smart(), "cardObjects", Map.of(POPUP_AID, initial));
            setSmart(fixture.smart(), "accessAids", Set.of(POPUP_AID));
            initial.onAid = () -> {
                if (initial.aidReads != 1) return;
                if (change.equals("missing_access")) setSmart(fixture.smart(), "accessAids", Set.of());
                else setSmart(fixture.smart(), "cardObjects", change.equals("secure") ? Map.of(POPUP_AID, secured) : Map.of());
            };
            int before = fixture.calls()[0];
            assertSame(change + " must retain the native page", fixture.original(), automaticPopup(fixture));
            assertEquals(before + 1, fixture.calls()[0]);
        }
    }
    @Test public void refreshedProtectedManualTargetKeepsAutomaticPopup() throws Throwable {
        String manualAid = "A00000000002";
        PopupCard current = new PopupCard(), manual = new PopupCard(manualAid), secured = new PopupCard(manualAid);
        secured.secure = true;
        PopupFixture fixture = automaticPopup(current);
        setSmart(fixture.smart(), "cardObjects", Map.of(POPUP_AID, current, manualAid, manual));
        setSmart(fixture.smart(), "accessAids", Set.of(POPUP_AID, manualAid));
        setSmart(fixture.smart(), "manualAid", manualAid); setSmart(fixture.smart(), "manualUntil", Long.MAX_VALUE);
        current.onAid = () -> {
            if (current.aidReads == 1)
                setSmart(fixture.smart(), "cardObjects", Map.of(POPUP_AID, current, manualAid, secured));
        };
        assertSame("A protected manual target in the refreshed registry must keep native UI", fixture.original(), automaticPopup(fixture));
        assertEquals(1, fixture.calls()[0]); assertEquals(2, current.aidReads);
    }
    @Test public void continuouslyChangingRegistryFallsBackAfterOneReread() throws Throwable {
        PopupCard card = new PopupCard(); PopupFixture fixture = automaticPopup(card);
        card.onAid = () -> setSmart(fixture.smart(), "cardObjects",
            Collections.unmodifiableMap(new HashMap<>(Map.of(POPUP_AID, card))));
        assertSame("An unstable registry must keep native UI after the bounded reread", fixture.original(), automaticPopup(fixture));
        assertEquals("Registry validation is bounded to two reads", 2, card.aidReads);
        assertEquals(1, fixture.calls()[0]);
    }
    @Test public void registryRereadDoesNotResetPhysicalOrManualBoundaries() throws Throwable {
        PopupFixture fixture = automaticPopup(new PopupCard());
        for (String boundary : List.of("cardStateRevision", "popupRevision", "correctionSerial", "actual", "simple_switch")) {
            for (String revision : List.of("cardStateRevision", "popupRevision", "correctionSerial")) setSmart(fixture.smart(), revision, 0L);
            setSmart(fixture.smart(), "actual", POPUP_AID);
            android.provider.Settings.Secure.putInt(fixture.context().getContentResolver(), "key_simple_card_swipe_switch", 1);
            PopupCard card = new PopupCard(); setSmart(fixture.smart(), "cardObjects", Map.of(POPUP_AID, card));
            card.onAid = () -> {
                if (card.aidReads == 1)
                    setSmart(fixture.smart(), "cardObjects", Collections.unmodifiableMap(new HashMap<>(Map.of(POPUP_AID, card))));
                else if (card.aidReads == 2) {
                    if (boundary.equals("simple_switch"))
                        android.provider.Settings.Secure.putInt(fixture.context().getContentResolver(), "key_simple_card_swipe_switch", 0);
                    else if (boundary.equals("actual")) setSmart(fixture.smart(), boundary, "A00000000002");
                    else setSmart(fixture.smart(), boundary, 1L);
                }
            };
            int before = fixture.calls()[0];
            assertSame(boundary + " changed during the reread must keep native UI", fixture.original(), automaticPopup(fixture));
            assertEquals(2, card.aidReads); assertEquals(before + 1, fixture.calls()[0]);
        }
    }
    @Test public void daemonKeepsOnlyAutoSelectionGuardAndHonorsLandscapeOrDisabledPaths() throws Throwable {
        module.onModuleLoaded(loaded(Contract.WALLET + ":daemon", false)); ready(Contract.WALLET);
        assertEquals(1, registrations.size()); Registration guard = registrations.get(0);
        assertEquals(Daemon.class, guard.method().getDeclaringClass());
        Context c = RuntimeEnvironment.getApplication(); Object result = new Object(); int[] calls = {0};
        assertSame(result, guard.hooker().intercept(chain(new Object[]{c, new Card(), true, null}, result, calls)));
        assertEquals(1, calls[0]);
        assertNull(guard.hooker().intercept(chain(new Object[]{c, new Card(), false, null}, result, calls)));
        assertEquals(1, calls[0]); // original automatic strategy remains suppressed
        Prefs.enabled = false;
        assertSame(result, guard.hooker().intercept(chain(new Object[]{c, new Card(), false, null}, result, calls)));
        assertEquals(2, calls[0]);
        WalletRuntime runtime = (WalletRuntime) field("runtime");
        Field worker = SmartCoordinator.class.getDeclaredField("worker"); worker.setAccessible(true);
        assertNull(worker.get(runtime.smart));
    }
    @Test public void explicitDefaultSettingsScopeAllowsNativeWriteAndAlwaysRestoresAutomaticGuard() throws Throwable {
        module.onModuleLoaded(loaded(Contract.WALLET, false)); ready(Contract.WALLET);
        Registration guard = registrations.stream().filter(r -> r.method().getDeclaringClass() == Daemon.class).findFirst().orElseThrow();
        Registration select = registrations.stream().filter(r -> r.method().getDeclaringClass() == DefaultSettings.class).findFirst().orElseThrow();
        Registration confirm = registrations.stream().filter(r -> r.method().getDeclaringClass() == DefaultDialog.class).findFirst().orElseThrow();
        Context context = RuntimeEnvironment.getApplication(); Prefs.defaultEnabled = true;
        Card requested = new Card(); Object result = new Object(); int[] nativeCalls = {0};
        java.util.concurrent.Callable<Object> nativeWrite = () -> {
            try { return guard.hooker().intercept(chain(new Object[]{context, requested, false, null}, result, nativeCalls)); }
            catch (Throwable failure) { throw new AssertionError(failure); }
        };
        Chain selection = proxy(Chain.class, (p, method, args) -> switch (method.getName()) {
            case "getArg" -> 1;
            case "proceed" -> nativeWrite.call();
            default -> null;
        });
        assertSame(result, select.hooker().intercept(selection)); assertEquals(1, nativeCalls[0]);
        assertNull(nativeWrite.call()); assertEquals(1, nativeCalls[0]);
        Chain unrelated = proxy(Chain.class, (p, method, args) -> switch (method.getName()) {
            case "getArg" -> 0;
            case "proceed" -> nativeWrite.call();
            default -> null;
        });
        assertNull(select.hooker().intercept(unrelated)); assertEquals(1, nativeCalls[0]);
        RuntimeException expected = new IllegalStateException("settings write failed");
        Chain failingConfirmation = proxy(Chain.class, (p, method, args) -> {
            if (method.getName().equals("proceed")) {
                assertSame(result, nativeWrite.call()); throw expected;
            }
            return null;
        });
        try { confirm.hooker().intercept(failingConfirmation); fail("Expected settings failure"); }
        catch (RuntimeException failure) { assertSame(expected, failure); }
        assertEquals(2, nativeCalls[0]); assertNull(nativeWrite.call()); assertEquals(2, nativeCalls[0]);
    }
    @Test public void untrustedRpcUsesNativeProviderContractWithoutModuleReply() throws Throwable {
        module.onModuleLoaded(loaded(Contract.WALLET, false)); ready(Contract.WALLET);
        assertFalse(registrations.get(0).removed()[0]);
        ShadowBinder.setCallingUid(29999);
        int[] calls = {0}; Object original = new Object();
        assertSame(original, registrations.get(0).hooker().intercept(chain(new Object[]{Contract.RPC, "snapshot", null}, original, calls)));
        assertEquals(1, calls[0]);
    }
    @Test public void systemStartupHookIsRemovedAfterReceiverRegistration() throws Throwable {
        module.onModuleLoaded(loaded("system_server", true));
        module.onSystemServerStarting(proxy(SystemServerStartingParam.class, (p,m,a) -> host));
        assertTrue(registrations.size() >= 3);
        int installed = registrations.size();
        Registration startup = registrations.stream().filter(r -> r.method().getName().equals("systemReady")).findFirst().orElseThrow();
        Registration power = registrations.stream().filter(r -> r.method().getName().equals("obtainStarter")).findFirst().orElseThrow();
        startup.hooker().intercept(chain(new Object[]{}, null, new int[]{0}));
        assertNotNull(field("systemEnvironment")); assertTrue(startup.removed()[0]);
        assertEquals(installed - 1, ((List<?>) field("handles")).size());
        assertFalse("Power redirect must survive bootstrap cleanup", power.removed()[0]);
        assertTrue(registrations.stream().anyMatch(r -> r.method().getName().equals("startActivityAsUser") && !r.removed()[0]));
    }
    @Test public void readerHotReloadWithNoHandlesStillStartsTheNativeRuntime() throws Exception {
        module.onHotReloaded(proxy(HotReloadedParam.class, (p,m,a) -> switch(m.getName()) {
            case "getProcessName" -> Contract.NFC;
            case "isSystemServer" -> false;
            case "getOldHookHandles" -> List.of();
            default -> null;
        }));
        assertNotNull(field("readerRuntime"));
        ReaderRuntime reader = (ReaderRuntime) field("readerRuntime");
        Field worker = ReaderRuntime.class.getDeclaredField("nativeWorker"); worker.setAccessible(true);
        shadowOf(((Handler)worker.get(reader)).getLooper()).idle();
    }
    @Test public void systemHotReloadNeedsNoOldHookToRecreateCollector() throws Exception {
        module.onHotReloaded(proxy(HotReloadedParam.class, (p,m,a) -> switch(m.getName()) {
            case "isSystemServer" -> true;
            case "getProcessName" -> "system";
            case "getOldHookHandles" -> List.of();
            default -> null;
        }));
        shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(field("systemEnvironment")); assertTrue(registrations.isEmpty());
    }
    @Test public void retiringBeforeBootstrapPreventsLateReceiverRegistration() throws Exception {
        module.onModuleLoaded(loaded("system", true));
        module.onSystemServerStarting(proxy(SystemServerStartingParam.class, (p,m,a) -> host));
        assertTrue(module.onHotReloading(proxy(HotReloadingParam.class, (p,m,a) -> null)));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60));
        assertNull(field("systemEnvironment"));
    }

    public static class Provider { public Bundle call(String m, String a, Bundle b) { return null; } }
    public static class Stack { public void setAdapter(Adapter a) {} public boolean onTouchEvent(MotionEvent e) { return false; } }
    public static class Adapter {}
    public static class SwipeFragment { private void o8(Intent intent) {} public void a2(SwipeList list) {} }
    public static class SwipeList {}
    @Test public void pageCallbacksAreInstalledOnceAndPreserveTheHostResult() throws Throwable {
        module.onModuleLoaded(loaded(Contract.WALLET, false)); ready(Contract.WALLET);ready(Contract.WALLET);
        var page=registrations.stream().filter(r -> r.method().getDeclaringClass()==SwipeFragment.class).toList();
        assertEquals(2,page.size());assertEquals(21,registrations.size());
        for (Registration hook:page) {
            Object result=new Object(); int[] calls={0};
            assertSame(result,hook.hooker().intercept(chain(new Object[]{new Intent()},result,calls)));
            assertEquals(1,calls[0]);
        }
    }
    public enum Operation { ENABLE_PAY }
    public static class Event { public Event(Operation o, String a, int r) {} }
    public static class App { public void onCreate() {} }
    public static class Prefs {
        static boolean enabled, defaultEnabled;
        public static boolean a(Context c) { return defaultEnabled; }
        public static boolean b(Context c) { return enabled; }
        public static void e(Context c, boolean value) { enabled = value; }
    }
    public static class NativePrefs {
        public static void m(Context context, String key, boolean value) {
            if ("key_switch_quick_pick_card".equals(key)) Prefs.defaultEnabled = value;
            if ("key_switch_intelligent_pick_card".equals(key)) Prefs.enabled = value;
        }
    }
    public static class DefaultSettings { public void s(int event) {} }
    public static class DefaultDialog { public void onClick(DialogInterface dialog, int which) {} }
    public enum MonitorKind { RF_ON, TRANSACTION }
    public static class Monitor {
        private void x(MonitorKind kind, Intent intent) {}
        public int onStartCommand(Intent i, int f, int id) { return 0; }
        private void A(Card card, Hci event) {}
    }
    public static class Reader { public int w(Intent i) { return 0; } public void z(Card c) {} }
    public static class Card {}
    public static class PopupCard extends Card {
        final String aid;
        Runnable onAid;
        int aidReads;
        boolean secure;
        public PopupCard() { this(POPUP_AID); }
        public PopupCard(String aid) { this.aid = aid; }
        public String getAid() { aidReads++; if (onAid != null) onAid.run(); return aid; }
        public boolean isMiFareCard() { return true; }
        public boolean isTransCard() { return false; }
        public boolean isSecure() { return secure; }
        public boolean isKeepActivated() { return false; }
        public boolean isCanSwipe() { return true; }
    }
    public static class Hci { public void C(boolean success) {} }
    public static class Island { private static void f(Context c, Card card, Hci event, android.graphics.drawable.Icon icon) {} }
    public static class Parser { public Hci b(byte[] a, long at, byte[] b) { return null; } }
    public static class Daemon { public static void o(Context c, Card card, boolean landscape, Bundle extras) {} }
    public static class Report { public static void f(Card c) {} }
    public static class Ams { public void systemReady() {} }
}
