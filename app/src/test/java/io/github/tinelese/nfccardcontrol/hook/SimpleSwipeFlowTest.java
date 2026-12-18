package io.github.tinelese.nfccardcontrol.hook;

import android.app.KeyguardManager;
import android.content.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class SimpleSwipeFlowTest {
    private static final String A = "0102030405", B = "060708090A";
    private SmartCoordinator smart;
    private WalletRuntime runtime;
    private RfSession rf;
    private TapExplorer explorer;
    private SmartEngine.Frame scene;
    public static class Card implements Parcelable {
        final String aid;
        Card(String aid) { this.aid = aid; }
        public String getAid() { return aid; }
        public String getCardName() { return aid; }
        public int matchAid(String value) { return aid.equals(value)?1:aid.startsWith(value)?2:3; }
        public boolean isSecure() { return false; }
        public boolean isKeepActivated() { return false; }
        public boolean isMiFareCard() { return true; }
        public boolean isTransCard() { return false; }
        public boolean isCanSwipe() { return true; }
        public int describeContents() { return 0; }
        public void writeToParcel(Parcel p, int f) { p.writeString(aid); }
        public static final Creator<Card> CREATOR = new Creator<>() {
            public Card createFromParcel(Parcel p) { return new Card(p.readString()); }
            public Card[] newArray(int n) { return new Card[n]; }
        };
    }
    public static class Manager {
        public static Manager getInstance(Context c) { return new Manager(); }
        public List<Card> getLocalCards() { return List.of(new Card(A), new Card(B)); }
    }
    public static class NativePrefs {
        static boolean defaults;
        public static String j(Context c, String key, String fallback) { return "{}"; }
        public static boolean a(Context c) { return defaults; }
        public static boolean b(Context c) { return true; }
    }
    public static class SimpleMode { public static boolean a(Context c) { return true; } }
    public static class SceneProvider extends ContentProvider {
        static boolean radios = true;
        static int candidateReads;
        public boolean onCreate() { return true; }
        public Bundle call(String method, String arg, Bundle extras) {
            if ("readerCandidateState".equals(method)) {
                assertNotNull("Automatic admission must declare its candidate contract", extras);
                assertEquals(io.github.tinelese.nfccardcontrol.EnvironmentProvider.CANDIDATE_SCHEMA, extras.getInt("candidateSchema", -1));
                candidateReads++;
                Bundle empty = new Bundle();
                empty.putInt("candidateSchema", io.github.tinelese.nfccardcontrol.EnvironmentProvider.CANDIDATE_SCHEMA);
                return empty;
            }
            Bundle b = new Bundle(), signals = new Bundle(); if (radios) signals.putInt("w:site", -50);
            b.putBundle("signals", signals); b.putLong("at", SystemClock.elapsedRealtime());
            Bundle measuredAt=new Bundle();for(String key:signals.keySet())measuredAt.putLong(key,SystemClock.elapsedRealtime());b.putBundle("signalTimes",measuredAt);
            b.putBoolean("collectorConnected", true); return b;
        }
        public android.database.Cursor query(android.net.Uri u,String[] p,String s,String[] a,String o) { return null; }
        public String getType(android.net.Uri u) { return null; }
        public android.net.Uri insert(android.net.Uri u, ContentValues v) { return null; }
        public int delete(android.net.Uri u,String s,String[] a) { return 0; }
        public int update(android.net.Uri u,ContentValues v,String s,String[] a) { return 0; }
    }
    public static class NativeService {
        static int calls;
        static String selected;
        static boolean guard;
        public NativeService(Context c) {}
        public boolean o3(Intent request) {
            calls++; selected = ((Card) request.getParcelableExtra("card_info")).aid;
            guard = request.getBooleanExtra("guardRF", false); return true;
        }
    }
    private void set(String name, Object value) throws Exception {
        Field f = SmartCoordinator.class.getDeclaredField(name); f.setAccessible(true); f.set(smart, value);
    }
    private Object get(String name) throws Exception {
        Field f = SmartCoordinator.class.getDeclaredField(name); f.setAccessible(true); return f.get(smart);
    }
    @Before public void setup() throws Exception {
        NativePrefs.defaults = false;
        SceneProvider.radios = true;
        SceneProvider.candidateReads = 0;
        NativeService.calls = 0; NativeService.selected = ""; NativeService.guard = false;
        ClassLoader host = new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                if (name.equals("com.miui.tsmclient.entity.CardInfoManager")) return Manager.class;
                if (name.equals("com.miui.tsmclient.entity.CardInfo")) return Card.class;
                if (name.equals("com.miui.tsmclient.hcievent.HciEventInfo$b")) return HciKind.class;
                if (name.equals("com.miui.tsmclient.util.w2") || name.equals("i5.c")) return NativePrefs.class;
                if (name.equals("f5.m")) return SimpleMode.class;
                return super.loadClass(name);
            }
        };
        runtime = new WalletRuntime(host); smart = runtime.smart;
        Context c = RuntimeEnvironment.getApplication();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(io.github.tinelese.nfccardcontrol.EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(SceneProvider.class).create().get());
        var modelPreferences = c.getSharedPreferences("simple_model_test", 0);
        assertTrue(modelPreferences.edit().clear().putString("salt", android.util.Base64.encodeToString(new byte[32], android.util.Base64.NO_WRAP)).commit());
        set("prefs", modelPreferences); set("salt", new byte[32]);
        Field controller = WalletRuntime.class.getDeclaredField("activationController"); controller.setAccessible(true);
        var preferences = c.getSharedPreferences("simple_control_test", 0); preferences.edit().clear().commit();
        controller.set(runtime, new ActivationController(preferences, runtime.gate, aid -> new ActivationController.Session() {
            public boolean activate() { return new NativeService(c).o3(new Intent().putExtra("card_info", new Card(aid)).putExtra("guardRF", true)); }
            public Bundle verify() { Bundle b = new Bundle(); b.putString("chipState", "UNKNOWN"); return b; }
            public void close() {}
        }, "test", new ImmediateExecutor()));
        shadowOf(c.getSystemService(KeyguardManager.class)).setKeyguardLocked(true);
        shadowOf(c.getSystemService(KeyguardManager.class)).setIsKeyguardSecure(true);
        set("context", c); set("enabled", true); set("simpleTap", true);
        set("quickMode", SmartCoordinator.QuickMode.SMART); set("modeDecisionReady", true);
        set("cardObjects", Map.of(A, new Card(A), B, new Card(B)));
        set("accessAids", Set.of(A, B)); set("actual", A);
        set("cards", List.of(new SmartEngine.Card(A, "first", true, "same"), new SmartEngine.Card(B, "second", true, "same")));
        set("decisionCardRevision", 0L);
        rf = (RfSession) get("rfSession"); explorer = (TapExplorer) get("explorer");
        long now = SystemClock.elapsedRealtime();
        scene = new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), now, 9); set("frame", scene);
        rf.begin(now); set("rfActive", true); set("tapSerial", 1L); set("contactReadySerial", 1L);
        set("decision", new SmartEngine.Decision(B, true, "matched", List.of(new SmartEngine.Rank(B, 90, "matched")), SmartEngine.Readiness.SCENE));
    }
    @After public void cleanup() { runtime.clear(); }
    private static class ImmediateExecutor extends java.util.concurrent.AbstractExecutorService {
        boolean stopped;
        public void shutdown() { stopped = true; }
        public List<Runnable> shutdownNow() { stopped = true; return List.of(); }
        public boolean isShutdown() { return stopped; }
        public boolean isTerminated() { return stopped; }
        public boolean awaitTermination(long time, java.util.concurrent.TimeUnit unit) { return stopped; }
        public void execute(Runnable task) { task.run(); }
    }
    private void choose() throws Exception {
        Method m = SmartCoordinator.class.getDeclaredMethod("forwardChoice", Object.class); m.setAccessible(true); m.invoke(smart, new Object[]{null});
    }
    @Test public void lockedSimpleModeUsesNativeActivationWithoutPageOrHelper() throws Exception {
        choose(); assertEquals(1, NativeService.calls); assertEquals(B, NativeService.selected); assertTrue(NativeService.guard);
        assertTrue("Ordinary radio selection must accept schema-only authoritative empty state", SceneProvider.candidateReads > 0);
    }
    @Test public void lockedDefaultModeUsesTheSameGuardedWirelessActivationWithoutNativePage() throws Exception {
        android.content.pm.PackageInfo wallet = new android.content.pm.PackageInfo();
        wallet.packageName = Contract.WALLET; wallet.versionName = Contract.WALLET_VERSION;
        wallet.setLongVersionCode(Contract.WALLET_CODE); wallet.applicationInfo = new android.content.pm.ApplicationInfo();
        wallet.applicationInfo.packageName = Contract.WALLET;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(wallet);
        NativePrefs.defaults = true;
        set("quickMode", SmartCoordinator.QuickMode.DEFAULT);
        assertTrue(smart.switchOn(RuntimeEnvironment.getApplication()));
        choose(); assertEquals(1, NativeService.calls); assertEquals(B, NativeService.selected); assertTrue(NativeService.guard);
        assertTrue(SceneProvider.candidateReads > 0);
        assertTrue(((SmartEngine.Frame)get("frame")).near().isEmpty());
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity());
    }
    @Test public void modeChangeAfterExecutingButBeforeHardwareRestoresPreviousSelectionSource() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        VisitTracker visits = (VisitTracker)get("visits");
        visits.selected(A, "previous-native-request", EvidenceIdentity.Origin.PASSIVE,
            SystemClock.elapsedRealtime(), System.currentTimeMillis());
        VisitTracker.State previous = visits.snapshot();
        Field controllerField = WalletRuntime.class.getDeclaredField("activationController"); controllerField.setAccessible(true);
        ActivationController old = (ActivationController)controllerField.get(runtime); old.close();
        var preferences = context.getSharedPreferences("mode_revoked_source_test", 0); preferences.edit().clear().commit();
        int[] finalBoundary = {0};
        ActivationController controller = new ActivationController(preferences, runtime.gate, aid -> new ActivationController.Session() {
            public boolean activate() { fail("Hardware must not be called after the mode change"); return false; }
            public boolean activate(java.util.function.BooleanSupplier permission) throws Exception {
                finalBoundary[0]++;
                assertEquals(B, visits.snapshot().selectedAid());
                assertEquals(EvidenceIdentity.Origin.MODEL, visits.origin());
                smart.toggle(context);
                assertEquals("", get("expectedRequest"));
                assertFalse(permission.getAsBoolean());
                throw new ActivationController.NotExecuted();
            }
            public Bundle verify() { fail("Automatic mode must not read the chip"); return null; }
            public void close() {}
        }, "mode-revoked", new ImmediateExecutor());
        controllerField.set(runtime, controller);
        choose();
        assertEquals(1, finalBoundary[0]); assertEquals(0, NativeService.calls);
        assertEquals(previous.selectedAid(), visits.snapshot().selectedAid());
        assertEquals(previous.origin(), visits.origin());
        assertEquals(previous.episode(), visits.snapshot().episode());
        var durable = SelectionSourceStore.load(context.getSharedPreferences("simple_model_test", 0));
        assertEquals(SelectionSourceStore.Status.VALID, durable.status());
        assertEquals(previous.selectedAid(), durable.state().selectedAid()); assertEquals(previous.origin(), durable.state().origin());
        Bundle row = controller.snapshot().getBundle("last"); assertNotNull(row);
        assertEquals("CANCELLED", row.getString("stage")); assertFalse(row.getBoolean("activationStarted"));
    }
    @Test public void transactionAndManualSelectionPreventSimpleActivation() throws Exception {
        rf.transaction(); choose(); assertEquals(0, NativeService.calls);
        rf.finish(); rf.begin(SystemClock.elapsedRealtime()); set("manualUntil", SystemClock.elapsedRealtime() + 1000);
        choose(); assertEquals(0, NativeService.calls);
    }
    @Test public void protectedOrTransitCandidateCannotUseSimpleAccessPath() throws Exception {
        set("accessAids", Set.of(A)); choose(); assertEquals(0, NativeService.calls);
    }
    @Test public void secondRealTapAfterUnknownTransactionTriesOtherCardWithoutSamples() throws Exception {
        long now = SystemClock.elapsedRealtime();
        explorer.begin(now, A, scene, false); explorer.transaction(); explorer.off(now); rf.finish();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(500));
        now = SystemClock.elapsedRealtime(); rf.begin(now); explorer.begin(now, A, scene, false);
        set("tapSerial", 2L); set("contactReadySerial", 2L); set("decision", new SmartEngine.Decision(A, false, "no samples", List.of()));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS));
        choose(); assertEquals(1, NativeService.calls); assertEquals(B, NativeService.selected);
        choose(); assertEquals(1, NativeService.calls);
    }
    @Test public void realIngressOrderingWaitsForProtocolBeforeOneGuardedRetry() throws Exception {
        rf.finish(); set("rfActive", false);
        Context context = RuntimeEnvironment.getApplication();
        set("worker", new Handler(Looper.getMainLooper())); set("salt", new byte[32]);
        SceneProvider provider = Robolectric.buildContentProvider(SceneProvider.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(io.github.tinelese.nfccardcontrol.EnvironmentProvider.AUTHORITY, provider);
        smart.nfcIntent(context, new Intent("com.miui.nfc.action.RF_ON"));
        shadowOf(Looper.getMainLooper()).idle(); assertEquals(0, NativeService.calls);
        smart.nfcIntent(context, new Intent("com.miui.nfc.action.TRANSACTION"));
        ((BroadcastReceiver) get("receiver")).onReceive(context, new Intent("com.android.nfc_extras.action.RF_FIELD_OFF_DETECTED"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        smart.nfcIntent(context, new Intent("com.miui.nfc.action.RF_ON"));
        new Handler(Looper.getMainLooper()).postDelayed(() -> smart.nfcIntent(context, new Intent("com.miui.nfc.action.TRANSACTION")), 20);
        // The early unknown exchange must no longer be preempted by a blind RF_ON switch.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS - 1));
        assertEquals("The second physical tap waits for its own protocol candidate", 0, NativeService.calls);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1));
        assertEquals("An unknown transaction still permits one retry after the fixed observation window", 1, NativeService.calls);
        assertEquals(B, NativeService.selected);
        // Noise on the same field must never count as more attempts.
        for (int i=0;i<8;i++) smart.nfcIntent(context, new Intent("com.miui.nfc.action.RF_ON"));
        shadowOf(Looper.getMainLooper()).idle(); assertEquals(1, NativeService.calls);
    }
    private void ingressSetup() throws Exception {
        rf.finish(); set("rfActive", false); set("worker", new Handler(Looper.getMainLooper())); set("salt", new byte[32]);
        set("prefs", RuntimeEnvironment.getApplication().getSharedPreferences("ingress", 0));
        SceneProvider provider = Robolectric.buildContentProvider(SceneProvider.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(io.github.tinelese.nfccardcontrol.EnvironmentProvider.AUTHORITY, provider);
    }
    private void off() throws Exception {
        ((BroadcastReceiver) get("receiver")).onReceive(RuntimeEnvironment.getApplication(), new Intent("com.android.nfc_extras.action.RF_FIELD_OFF_DETECTED"));
    }
    private void on() { smart.nfcIntent(RuntimeEnvironment.getApplication(), new Intent("com.miui.nfc.action.RF_ON")); }
    @Test public void offBeforeWorkerInitializationCannotLeaveExplorerStuckActive() throws Exception {
        ingressSetup(); on(); off();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        on(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS));
        assertEquals(1, NativeService.calls); assertEquals(B, NativeService.selected);
    }
    @Test public void queuedOffAndOnKeepExplorationOrderWhenWorkerHasNotRun() throws Exception {
        ingressSetup(); on(); shadowOf(Looper.getMainLooper()).idle();
        off(); org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(500));
        on(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS));
        assertEquals(1, NativeService.calls);
    }
    @Test public void touchingAndReactivatingSameCardNeverCreatesManualHold() throws Exception {
        ingressSetup(); smart.touched(); smart.activation(A, 0, "ENABLE_PAY");
        assertEquals(0L, get("manualUntil"));
        on(); shadowOf(Looper.getMainLooper()).idle(); off();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        on(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS)); assertEquals(1, NativeService.calls);
    }
    @Test public void genuineManualChoiceOwnsFirstAttemptButUnknownResultCanBeRetried() throws Exception {
        ingressSetup(); smart.manual(A); shadowOf(Looper.getMainLooper()).idle();
        on(); shadowOf(Looper.getMainLooper()).idle(); assertEquals(0, NativeService.calls);
        smart.nfcIntent(RuntimeEnvironment.getApplication(), new Intent("com.miui.nfc.action.TRANSACTION"));
        off(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        assertEquals(0L, get("manualUntil")); on(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS));
        assertEquals(1, NativeService.calls);
    }
    @Test public void changedCardFollowingPageTouchIsStillManual() throws Exception {
        ingressSetup(); smart.touched(); smart.activation(B, 0, "ENABLE_PAY");
        assertTrue((Long)get("manualUntil") > SystemClock.elapsedRealtime());
    }
    @Test public void nativeReaderCandidateWorksWithoutWirelessSamplesOrPageAfter600ms() throws Exception {
        ingressSetup();on();shadowOf(Looper.getMainLooper()).idle();
        set("frame",new SmartEngine.Frame(Map.of(),Set.of(),-90001,9));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(900));
        smart.nfcIntent(RuntimeEnvironment.getApplication(),new Intent("com.miui.nfc.action.SMART_SELECT_CARD").putExtra("aid",B).putExtra("score",95).putExtra("more",false));
        shadowOf(Looper.getMainLooper()).idle();assertEquals(1,NativeService.calls);assertEquals(B,NativeService.selected);
        assertTrue("The local native hint still checks current authoritative conflicts", SceneProvider.candidateReads > 0);
    }
    @Test public void nativeReaderBatchAndTransactionAreRespected() throws Exception {
        ingressSetup();on();shadowOf(Looper.getMainLooper()).idle();
        smart.nfcIntent(RuntimeEnvironment.getApplication(),new Intent("com.miui.nfc.action.SMART_SELECT_CARD").putExtra("aid",B).putExtra("score",95).putExtra("more",true));
        shadowOf(Looper.getMainLooper()).idle();assertEquals(0,NativeService.calls);
        smart.nfcIntent(RuntimeEnvironment.getApplication(),new Intent("com.miui.nfc.action.TRANSACTION"));
        smart.nfcIntent(RuntimeEnvironment.getApplication(),new Intent("com.miui.nfc.action.SMART_SELECT_CARD").putExtra("more",false));
        shadowOf(Looper.getMainLooper()).idle();assertEquals(0,NativeService.calls);
    }
    @Test public void blockedRetapCannotPromoteEarlierUnknownObservation() throws Exception {
        ingressSetup(); on(); shadowOf(Looper.getMainLooper()).idle();
        smart.swipe(A); shadowOf(Looper.getMainLooper()).idle(); off();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        on(); rf.transaction();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(11));
        assertEquals(0, NativeService.calls);
        assertEquals(0, ((DailyLearning)get("daily")).tentative.size());
    }
    @Test public void radioFreeRetapSurvivesTransactionBeforeWorkerAndSubmitsOnlyOnce() throws Exception {
        SceneProvider.radios = false;
        ingressSetup(); on(); shadowOf(Looper.getMainLooper()).idle();
        set("frame", new SmartEngine.Frame(Map.of(), Set.of(), -90001, 9));
        smart.nfcIntent(RuntimeEnvironment.getApplication(), new Intent("com.miui.nfc.action.TRANSACTION"));
        off(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        on(); smart.nfcIntent(RuntimeEnvironment.getApplication(), new Intent("com.miui.nfc.action.TRANSACTION"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS));
        assertEquals(1, NativeService.calls); assertEquals(B, NativeService.selected);
        for (int n=0;n<10;n++) smart.nfcIntent(RuntimeEnvironment.getApplication(), new Intent("com.miui.nfc.action.TRANSACTION"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6));
        assertEquals(1, NativeService.calls);
    }
    @Test public void historicalCurrentCandidateDoesNotGrantAnExtraGraceContact() throws Exception {
        long now = SystemClock.elapsedRealtime(); explorer.begin(now,A,scene,false); explorer.off(now);rf.finish();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(500));
        now = SystemClock.elapsedRealtime(); explorer.begin(now,A,scene,false);rf.begin(now);
        set("decision",new SmartEngine.Decision(A,false,"matched",List.of(new SmartEngine.Rank(A,90,"matched")),SmartEngine.Readiness.SCENE));
        choose(); assertEquals(0, NativeService.calls);
        // Historical model support cannot consume this retap as an extra grace contact.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS));
        set("lastChoiceKey", ""); choose(); assertEquals(1, NativeService.calls); assertEquals(B, NativeService.selected);
    }
    @Test public void completeProtocolCandidateAfterUnknownTransactionIsDeferredNotDiscarded() throws Exception {
        ingressSetup(); on(); shadowOf(Looper.getMainLooper()).idle();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(900));
        smart.nfcIntent(RuntimeEnvironment.getApplication(),new Intent("com.miui.nfc.action.TRANSACTION"));
        smart.nfcIntent(RuntimeEnvironment.getApplication(),new Intent("com.miui.nfc.action.SMART_SELECT_CARD").putExtra("aid",B).putExtra("score",95));
        shadowOf(Looper.getMainLooper()).idle();assertEquals(0,NativeService.calls);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250));
        assertEquals(1,NativeService.calls);assertEquals(B,NativeService.selected);
        assertTrue("The deferred local hint must pass authoritative admission", SceneProvider.candidateReads > 0);
    }
    @Test public void oldCardReportBeforeRetryCannotSwallowNewCardLearning() throws Exception {
        ingressSetup();on();shadowOf(Looper.getMainLooper()).idle();smart.swipe(A);
        off();shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        on();smart.nfcIntent(RuntimeEnvironment.getApplication(),new Intent("com.miui.nfc.action.TRANSACTION"));smart.swipe(A);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS));
        assertEquals(B,NativeService.selected);smart.swipe(B);
        shadowOf(Looper.getMainLooper()).idle();off();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(14));
        DailyLearning learning=(DailyLearning)get("daily");
        assertEquals(1, learning.tentative.size());
        assertEquals(B, learning.tentative.get(0).aid());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, learning.tentative.get(0).identity().origin());
        ObservationLedger ledger = (ObservationLedger)get("observations");
        assertEquals(1, ledger.visits.size()); assertEquals(B, ledger.visits.get(0).aid());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, ledger.visits.get(0).identity().origin());
        // A retry is a module intervention, not a human choice or reader acceptance.
        assertTrue(((SmartEngine)get("engine")).samples.isEmpty());
    }
    public enum HciKind { NonTransaction, CpuCardActivated }
    public static class SwipeEvidence {
        public HciKind kind = HciKind.NonTransaction;
        public String aid = A;
        public String e() { return aid; }
    }
    @Test public void unknownHardwareObservationCannotReinforceAutomaticPrediction() throws Exception {
        ingressSetup(); on(); shadowOf(Looper.getMainLooper()).idle();
        set("tapWasPredicted", true);
        Card card = new Card(A); SwipeEvidence event = new SwipeEvidence();
        smart.hciSwipe(card, null);
        event.kind = HciKind.CpuCardActivated; smart.hciSwipe(card, event);
        event.kind = HciKind.NonTransaction; event.aid = B; smart.hciSwipe(card, event);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(11));
        DailyLearning learning = (DailyLearning)get("daily"); assertTrue(learning.tentative.isEmpty());
        event.aid = A; smart.hciSwipe(card, event);
        shadowOf(Looper.getMainLooper()).idle();off();
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(14));
        assertEquals(0, learning.tentative.size()); assertEquals(0, ((SmartEngine)get("engine")).samples.size());
    }
    @Test public void tenLockedHeadlessUnknownContactsNeverGetStuckAtExhaustedRound() throws Exception {
        ingressSetup(); on(); shadowOf(Looper.getMainLooper()).idle();
        for (int i = 1; i <= 9; i++) {
            off(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
            on(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(TapExplorer.RETRY_OBSERVE_MS));
            assertEquals("At most one switch per deliberate retap", i, NativeService.calls);
            smart.controlActivated(NativeService.selected); // fake native activation callback, not a door result
            for (int n = 0; n < 8; n++) on();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(i, NativeService.calls);
        }
        assertTrue(explorer.recoveryRounds() > 0);
        assertTrue(RuntimeEnvironment.getApplication().getSystemService(KeyguardManager.class).isKeyguardLocked());
    }
}
