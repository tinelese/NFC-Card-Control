package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import android.content.Context;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Starts with an empty protocol store. NativeLx requests + fixture execution notices/HCI
 * create weak templates, then their actual emitted candidate crosses the coordinator,
 * WalletRuntime.activate and ActivationController into an instrumented backend.
 * No candidate or protocol profile is fabricated for the positive flow.
 * This class intentionally uses only pre-0.9.13 APIs so it runs as a 0.9.12 negative control. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ProtocolSelection0913FlowTest {
    private static final String A = "0102030405", B = "060708090A", C = "0B0C0D0E0F";
    private static final Set<String> CARDS = Set.of(A, B);
    private static final Map<String,Integer> RADIO = Map.of("w:site", -50, "b:beacon", -61, "t:cell", -95);
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    private final List<String> hardware = new ArrayList<>();
    private final List<Bundle> hardwareDeliveries = new ArrayList<>();
    private final DeferredExecutor executor = new DeferredExecutor();
    private ReaderRuntime reader;
    private SmartCoordinator smart;
    private ActivationController controller;
    private long executionSequence;
    private Runnable finalProviderChange;
    private int finalProviderReadNumber = 1;
    private int finalProviderChanges;
    private int finalAdmissionReads = -1;
    private Bundle beforeOwnNotice, afterOwnNotice;
    private String consumedExecutionId = "", consumedExecutionSource = "";
    public static class CatalogManager {
        static Set<String> aids = CARDS;
        static boolean fail;
        public static CatalogManager getInstance(Context context) { return new CatalogManager(); }
        public List<SimpleSwipeFlowTest.Card> getLocalCards() {
            if (fail) throw new IllegalStateException("fixture catalog unavailable");
            return aids.stream().sorted().map(SimpleSwipeFlowTest.Card::new).toList();
        }
    }
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config, candidate, lastField;
        static List<Bundle> events;
        static SmartCoordinator receiver;
        static Runnable beforeCandidateReply;
        static Runnable afterExecutionNotice;
        static Runnable beforeConfigReply;
        static int candidateRepliesUntilChange;
        static int candidateReads;
        static int catalogWrites;
        static boolean refuseCatalog;
        static List<Bundle> candidateContracts;
        static ResultReceiver subscriber;
        static int subscriptions;
        static boolean subscriptionDelivery;
        static java.util.function.UnaryOperator<Bundle> candidateResponse;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            // This deterministic bridge also runs against the frozen 0.9.12 source.
            // Record its old absent header instead of hiding fusion regressions behind
            // a mock handshake rejection. Real Provider refusal has separate UID tests.
            if ("readerCandidateState".equals(method) || "readerSubscribe".equals(method))
                candidateContracts.add(extras == null ? new Bundle() : new Bundle(extras));
            if ("readerSubscribe".equals(method)) {
                subscriber = extras == null ? null : extras.getParcelable("reply", ResultReceiver.class);
                subscriptions++;
                Bundle reply = new Bundle();
                if (subscriber != null && extras.getInt("candidateSchema", -1) == EnvironmentProvider.CANDIDATE_SCHEMA) {
                    reply.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
                    if (subscriptionDelivery && lastField != null && now() - lastField.getLong("at") <= 3000)
                        reply.putBundle("rfState", lastField.deepCopy());
                }
                return reply;
            }
            if ("readerConfig".equals(method)) return readConfig(config, extras);
            if ("readerConfigWrite".equals(method)) {
                if (extras.containsKey("accessAids")) {
                    catalogWrites++;
                    if (refuseCatalog) return null;
                }
                if (extras.containsKey("accessAids")) config.putStringArrayList("accessAids", new ArrayList<>(extras.getStringArrayList("accessAids")));
                if (extras.containsKey("enabled")) config.putBoolean("enabled", extras.getBoolean("enabled"));
                Runnable change = beforeConfigReply; beforeConfigReply = null; if (change != null) change.run();
                return new Bundle();
            }
            if ("readerStatus".equals(method)) return statusReceipt(extras);
            if ("readerCandidateState".equals(method)) {
                candidateReads++;
                Bundle reply = new Bundle(candidate);
                // A schema-2 provider must version even a header-only empty
                // authoritative state; otherwise the coordinator cannot distinguish
                // a valid empty snapshot from an old wallet/provider response.
                // Keep the negative overlay source-compatible with the audited
                // 0.9.12 Provider, which predates the named schema constant.
                reply.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
                if (candidateResponse != null) reply = candidateResponse.apply(reply);
                Runnable change = beforeCandidateReply != null && --candidateRepliesUntilChange <= 0 ? beforeCandidateReply : null;
                if (change != null) beforeCandidateReply = null;
                if (change != null) change.run();
                return reply;
            }
            if ("readerEvent".equals(method)) {
                Bundle event = new Bundle(extras); events.add(event);
                if (Set.of("RF_ON", "RF_OFF").contains(event.getString("type", ""))) lastField = event.deepCopy();
                if ("CANDIDATE".equals(event.getString("type"))) candidate = new Bundle(event);
                if (receiver != null) receiver.nativeEvent(new Bundle(event));
                else if (subscriptionDelivery && subscriber != null) subscriber.send(0, new Bundle(event));
            }
            if ("readerVisit".equals(method))
                config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(new Bundle(extras))));
            if ("readerExecution".equals(method)) {
                putExecution(config, extras);
                if (afterExecutionNotice != null && "started".equals(extras.getString("stage"))) afterExecutionNotice.run();
            }
            Bundle response = new Bundle(); response.putBoolean("enabled", true);
            response.putStringArrayList("accessAids", new ArrayList<>(CARDS));
            Bundle signals = new Bundle(), times = new Bundle();
            RADIO.forEach((key, value) -> { signals.putInt(key, value); times.putLong(key, SystemClock.elapsedRealtime()); });
            response.putBundle("signals", signals); response.putBundle("signalTimes", times);
            response.putLong("at", SystemClock.elapsedRealtime()); response.putBoolean("collectorConnected", true);
            return response;
        }
        private static void putExecution(Bundle config, Bundle execution) {
            for (String key : List.of("id", "aid", "session", "source", "stage", "epoch"))
                config.putString("execution" + Character.toUpperCase(key.charAt(0)) + key.substring(1), execution.getString(key));
            config.putLong("executionSequence", execution.getLong("sequence")); config.putLong("executionAt", execution.getLong("at"));
        }
    }
    private static final class DeferredExecutor extends AbstractExecutorService {
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        boolean stopped, defer;
        public void shutdown() { stopped = true; }
        public List<Runnable> shutdownNow() { stopped = true; var pending = new ArrayList<>(queue); queue.clear(); return pending; }
        public boolean isShutdown() { return stopped; }
        public boolean isTerminated() { return stopped && queue.isEmpty(); }
        public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
        public void execute(Runnable task) { if (defer) queue.addLast(task); else task.run(); }
        void drain() { while (!queue.isEmpty()) queue.removeFirst().run(); }
    }
    @Before public void setup() throws Exception {
        RuntimeEnvironment.getApplication().getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        fixture.setup(); reader = fixture.reader; smart = fixture.smart;
        CatalogManager.aids = CARDS; CatalogManager.fail = false;
        ClassLoader original = (ClassLoader)get(smart, "loader");
        set(smart, "loader", new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return "com.miui.tsmclient.entity.CardInfoManager".equals(name) ? CatalogManager.class : original.loadClass(name);
            }
        });
        Broker.config = new Bundle(); Broker.candidate = new Bundle(); Broker.events = new ArrayList<>(); Broker.receiver = null;
        Broker.catalogWrites = 0; Broker.refuseCatalog = false;
        Broker.beforeCandidateReply = null; Broker.afterExecutionNotice = null; Broker.beforeConfigReply = null; Broker.candidateReads = 0;
        Broker.candidateContracts = new ArrayList<>();
        Broker.subscriber = null; Broker.lastField = null; Broker.subscriptions = 0; Broker.subscriptionDelivery = false; Broker.candidateResponse = null;
        Broker.config.putBoolean("enabled", true); Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(CARDS));
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        assertTrue(reader.enabled()); assertTrue(observed().isEmpty()); assertTrue(established().isEmpty());
        var preferences = fixture.context.getSharedPreferences("protocol_selection_0913", 0); preferences.edit().clear().commit();
        controller = new ActivationController(preferences, fixture.wallet.gate, aid -> new ActivationController.Session() {
            public boolean activate() {
                Bundle delivery = controller.snapshot().getBundle("last");
                delivery = delivery == null ? new Bundle() : new Bundle(delivery);
                delivery.putLong("backendElapsed", now()); delivery.putInt("authorityReads", Broker.candidateReads);
                delivery.putString("walletNativeContact", String.valueOf(readNativeContact()));
                hardwareDeliveries.add(delivery); hardware.add(aid); return true;
            }
            public boolean activate(java.util.function.BooleanSupplier permitted) throws Exception {
                // Trigger only inside Session's final Admission call, after both controller
                // checks and executing(). Its Provider reply is otherwise still valid.
                if (finalProviderChange != null) {
                    Broker.candidateRepliesUntilChange = finalProviderReadNumber;
                    Broker.beforeCandidateReply = () -> { finalProviderChanges++; finalProviderChange.run(); };
                }
                int readsBefore = Broker.candidateReads;
                boolean allowed = permitted.getAsBoolean(); finalAdmissionReads = Broker.candidateReads - readsBefore;
                if (!allowed) throw new ActivationController.NotExecuted();
                return activate();
            }
            public boolean avoidChipRead() { return true; }
            public Bundle verify() { throw new AssertionError("Automatic RF delivery must not probe chip state"); }
            public void close() {}
        }, "protocol-selection-0913", executor);
        set(fixture.wallet, "activationController", controller);
    }
    @After public void cleanup() { Broker.receiver = null; Broker.subscriber = null; Broker.subscriptionDelivery = false;
        Broker.afterExecutionNotice = null; executor.drain(); fixture.cleanup(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private Object readNativeContact() {
        try { return get(smart, "nativeSessionKey"); }
        catch (Exception impossible) { throw new AssertionError(impossible); }
    }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void advance(long ms) { org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); }
    private void field(boolean on) { reader.nativeField(on, now()); idle(); }
    private String contact() throws Exception { return get(reader, "ingressId") + ":" + get(reader, "physicalSession"); }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observed() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> established() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
    }
    private void batch(byte[]... parts) {
        ByteArrayOutputStream packet = new ByteArrayOutputStream(); packet.writeBytes(new byte[]{0, 0, 0, 49, 32, 0});
        for (byte[] part : parts) packet.write(part, 6, part.length - 6);
        byte[] raw = packet.toByteArray(); reader.nativeVendor(raw.length, raw, now()); idle();
    }
    private static byte[] marker(int kind, long micros) { return Repair065Test.packet(kind, 0, new byte[0], micros); }
    private static byte[] poll(int command, long micros) { return Repair065Test.packet(25, 1, new byte[]{(byte)command}, micros); }
    private static byte[] request(int operand, long micros) { return Repair065Test.packet(25, 3, new byte[]{0x60, (byte)operand}, micros); }
    private void complete(int anchor, int operand) { batch(poll(anchor, 1000), request(operand, 21000)); }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, now()); idle();
    }
    private void refresh() throws Exception { set(reader, "checked", -1L); reader.enabled(); }
    private boolean rebuildCatalog() throws Exception {
        Bundle data = new Bundle(), signals = new Bundle(), times = new Bundle();
        RADIO.forEach((key, value) -> { signals.putInt(key, value); times.putLong(key, now()); });
        data.putBundle("signals", signals); data.putBundle("signalTimes", times); data.putLong("at", now());
        var rebuild = SmartCoordinator.class.getDeclaredMethod("rebuild", Bundle.class); rebuild.setAccessible(true);
        return (Boolean)rebuild.invoke(smart, data);
    }
    @Test public void firstEmptyInventoryReplacesPersistedCatalogAndRetriesFailedPublication() throws Exception {
        CatalogManager.aids = Set.of();
        set(smart, "accessAids", Set.of());
        Broker.refuseCatalog = true;
        assertFalse(rebuildCatalog());
        assertEquals(CARDS, Set.copyOf(Broker.config.getStringArrayList("accessAids")));
        Broker.refuseCatalog = false;
        assertTrue(rebuildCatalog()); assertEquals(List.of(), Broker.config.getStringArrayList("accessAids"));
        assertTrue(rebuildCatalog()); assertEquals(2, Broker.catalogWrites);
        assertTrue(hardware.isEmpty());
    }
    public static class NoDefaultCard {
        public static Object h(Context context, boolean flag) { return null; }
    }
    @Test public void emptyWalletWithoutDefaultStillReturnsAConnectedSnapshot() throws Exception {
        CatalogManager.aids = Set.of();
        var loader = new ClassLoader((ClassLoader)get(smart, "loader")) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "com.miui.tsmclient.util.w2" -> NoDefaultCard.class;
                    case "com.miui.tsmclient.entity.CardInfoManager" -> CatalogManager.class;
                    default -> super.loadClass(name);
                };
            }
        };
        var wallet = new WalletRuntime(loader);
        try {
            var method = WalletRuntime.class.getDeclaredMethod("snapshot", Context.class, String.class);
            method.setAccessible(true);
            Bundle snapshot = (Bundle)method.invoke(wallet, fixture.context, "");
            assertEquals("OK", snapshot.getString("code")); assertEquals("", snapshot.getString("defaultAid"));
            assertTrue(snapshot.getParcelableArrayList("cards").isEmpty());
        } finally { wallet.clear(); }
    }
    private void learn(String aid, int anchor, int operand) throws Exception {
        int before = observed().size(); field(true); String contact = contact();
        String id = "executed-learning:" + (++executionSequence);
        Bundle source = new Bundle(); source.putString("contact", contact); source.putString("aid", aid);
        source.putString("origin", "EXPLORATION"); source.putString("episode", id);
        source.putString("epoch", "learning-wallet"); source.putLong("sequence", executionSequence); source.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(source)));
        Bundle execution = new Bundle(); execution.putString("id", id); execution.putString("aid", aid);
        execution.putString("session", contact); execution.putString("source", "exploration"); execution.putString("stage", "started");
        execution.putString("epoch", "learning-wallet"); execution.putLong("sequence", executionSequence); execution.putLong("at", now());
        Broker.putExecution(Broker.config, execution); refresh(); advance(1);
        batch(marker(16, 0), poll(anchor, 1000), request(operand, 21000), marker(17, 22000)); hci(aid);
        assertNotNull("Real executed exploration/HCI must freeze the measured complete request", get(reader, "pendingTask"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100));
        assertEquals(before + 1, observed().size());
        var learned = observed().stream().filter(p -> contact.equals(p.contact())).findFirst().orElseThrow();
        assertEquals(aid, learned.aid()); assertTrue(learned.trialEligible()); assertFalse(learned.settled());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, learned.origin()); assertTrue(established().isEmpty());
    }
    private void learnFloorsAndParking() throws Exception {
        learn(A, 0x26, 0x2c); learn(A, 0x26, 0x2d); learn(B, 0x52, 0x27);
        assertEquals(2, observed().stream().filter(p -> A.equals(p.aid())).count());
        assertEquals(1, observed().stream().filter(p -> B.equals(p.aid())).count());
        var load = ReaderRuntime.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(reader);
        assertEquals("All measured floor/vehicle templates survive reload", 3, observed().size());
    }
    /** Round-two mature/weak collision fixture: target provenance is input, while
     * protocol parsing, HCI pairing, quiet commit and restored profile type are real. */
    private ReaderProfileMatcher.Profile learnMeasuredRelation(String aid, String origin, int... operands) throws Exception {
        field(true); String learnedContact = contact(); String id = "measured-relation:" + (++executionSequence);
        Bundle source = new Bundle(); source.putString("contact", learnedContact); source.putString("aid", aid);
        source.putString("origin", origin); source.putString("episode", id); source.putString("epoch", "measured-wallet");
        source.putLong("sequence", executionSequence); source.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(source)));
        if (!"MANUAL".equals(origin)) {
            Bundle execution = new Bundle(); execution.putString("id", id); execution.putString("aid", aid);
            execution.putString("session", learnedContact); execution.putString("source", "EXPLORATION".equals(origin) ? "exploration" : "prediction");
            execution.putString("stage", "started"); execution.putString("epoch", "measured-wallet");
            execution.putLong("sequence", executionSequence); execution.putLong("at", now()); Broker.putExecution(Broker.config, execution);
        }
        refresh(); advance(1);
        List<byte[]> packets = new ArrayList<>(); packets.add(marker(16, 0)); packets.add(poll(0x52, 1000));
        for (int i = 0; i < operands.length; i++) packets.add(request(operands[i], 21000 + i * 20000L));
        batch(packets.toArray(byte[][]::new)); hci(aid);
        assertNotNull("The measured relation must freeze through native HCI pairing", get(reader, "pendingTask"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100));
        List<ReaderProfileMatcher.Profile> owner = "MANUAL".equals(origin) ? established() : observed();
        var saved = owner.stream().filter(p -> learnedContact.equals(p.contact())).findFirst().orElseThrow();
        assertEquals(aid, saved.aid()); assertEquals(EvidenceIdentity.Origin.valueOf(origin), saved.origin());
        assertEquals("MANUAL".equals(origin), saved.settled());
        assertEquals("EXPLORATION".equals(origin), saved.trialEligible());
        var reload = ReaderRuntime.class.getDeclaredMethod("load"); reload.setAccessible(true); reload.invoke(reader);
        assertTrue(("MANUAL".equals(origin) ? established() : observed()).contains(saved));
        return saved;
    }
    private void assertMatureFirstContactDelivered(String expected) throws Exception {
        assertEquals(List.of(expected), hardware);
        assertFalse(((TapExplorer)get(smart, "explorer")).retrying()); assertFalse((Boolean)get(smart, "tapWasExplored"));
        Bundle last = controller.snapshot().getBundle("last"); assertNotNull(last);
        assertTrue(last.getBoolean("activationStarted")); assertTrue(last.getBoolean("backendOk"));
        assertEquals(1, established().size()); assertEquals(0L, get(smart, "parsedSuccesses"));
    }
    @Test public void matureProtocolCannotBypassALearnedSameRequestRivalThroughSharedRadio() throws Exception {
        learnMeasuredRelation(B, "EXPLORATION", 7); learnMeasuredRelation(A, "MANUAL", 7);
        beginSelection(B, A); addRadioMode(A, -61, true); complete(0x52, 7);
        assertTrue("Shared radio and mature protocol must not decide against the real competing request", hardware.isEmpty());
        assertEquals("", Broker.candidate.getString("value")); assertFalse(Broker.candidate.getBoolean("evidenceReady"));
        assertFalse(Broker.candidate.getBoolean("requestComplete")); assertEquals(1, established().size());
    }
    private void forwardAgain() throws Exception {
        set(smart, "lastChoiceKey", "");
        var forward = SmartCoordinator.class.getDeclaredMethod("forwardChoice", Object.class); forward.setAccessible(true);
        forward.invoke(smart, new Object[]{null}); idle();
    }
    private void beginMatureConflict() throws Exception {
        learnMeasuredRelation(B, "EXPLORATION", 7); learnMeasuredRelation(A, "MANUAL", 7);
        beginSelection(B, A); addRadioMode(A, -61, true); complete(0x52, 7);
        assertTrue(hardware.isEmpty()); assertEquals(CARDS, new HashSet<>(Broker.candidate.getStringArrayList("requestConflicts")));
    }
    private void addDistinctRivalRadioMode(boolean sharedInstead) throws Exception {
        addDistinctRivalRadioMode(B, sharedInstead, true);
    }
    private void addDistinctRivalRadioMode(boolean sharedInstead, boolean reevaluate) throws Exception {
        addDistinctRivalRadioMode(B, sharedInstead, reevaluate);
    }
    private void addDistinctRivalRadioMode(String rivalAid, boolean sharedInstead, boolean reevaluate) throws Exception {
        SmartEngine engine = (SmartEngine)get(smart, "engine"); SmartEngine.Frame current = (SmartEngine.Frame)get(smart, "frame");
        Map<String,Integer> rival = new HashMap<>(SceneFingerprint.radios(current.signals()));
        assertTrue(rival.keySet().stream().anyMatch(key -> key.startsWith("b:")));
        if (!sharedInstead) rival.replaceAll((key, value) -> key.startsWith("b:") ? -88 : value);
        long wall = System.currentTimeMillis();
        for (int visit = 0; visit < 2; visit++) {
            String identity = rivalAid + (sharedInstead ? "shared" : "separated") + "-rival-" + visit;
            Map<String,String> measured = new HashMap<>(); rival.keySet().forEach(key -> measured.put(key, identity + ":" + key));
            engine.learn(rivalAid, new SmartEngine.Frame(rival, Set.of(), now() - 20000 + visit * 10000L, current.hour()),
                wall - 20000 + visit * 10000L, false, false, true,
                new EvidenceIdentity(identity, identity, identity, "", EvidenceIdentity.Origin.NATIVE_RESULT, measured));
        }
        if (reevaluate) {
            var evaluate = SmartCoordinator.class.getDeclaredMethod("evaluate", boolean.class); evaluate.setAccessible(true); evaluate.invoke(smart, false);
        }
    }
    private void addRadioMode(String aid, int beacon, boolean reevaluate) throws Exception {
        SmartEngine engine = (SmartEngine)get(smart, "engine"); SmartEngine.Frame current = (SmartEngine.Frame)get(smart, "frame");
        Map<String,Integer> signals = new HashMap<>(SceneFingerprint.radios(current.signals()));
        String beaconKey = signals.keySet().stream().filter(key -> key.startsWith("b:")).findFirst().orElseThrow();
        signals.put(beaconKey, beacon); long wall = System.currentTimeMillis();
        for (int visit = 0; visit < 2; visit++) {
            String identity = aid + ":radio:" + visit; Map<String,String> measured = new HashMap<>();
            signals.keySet().forEach(key -> measured.put(key, identity + ":" + key));
            engine.learn(aid, new SmartEngine.Frame(signals, Set.of(), now() - 20000 + visit * 10000L, current.hour()),
                wall - 20000 + visit * 10000L, false, false, true,
                new EvidenceIdentity(identity, identity, identity, "", EvidenceIdentity.Origin.NATIVE_RESULT, measured));
        }
        if (reevaluate) {
            var evaluate = SmartCoordinator.class.getDeclaredMethod("evaluate", boolean.class); evaluate.setAccessible(true); evaluate.invoke(smart, false);
        }
    }
    private void prepareDisambiguatedConflict(boolean deferred) throws Exception {
        learnMeasuredRelation(B, "EXPLORATION", 7); learnMeasuredRelation(A, "MANUAL", 7);
        beginSelection(B, A); addDistinctRivalRadioMode(false); executor.defer = deferred;
        complete(0x52, 7); assertEquals(CARDS, new HashSet<>(Broker.candidate.getStringArrayList("requestConflicts")));
        assertFalse(Broker.candidate.getBoolean("evidenceReady")); assertFalse(Broker.candidate.getBoolean("requestComplete"));
        if (deferred) { assertEquals(1, executor.queue.size()); assertTrue(hardware.isEmpty()); }
    }
    @Test public void measuredStableRadioContrastAndActualProtocolSupportCanResolveTheKnownConflict() throws Exception {
        prepareDisambiguatedConflict(false); assertMatureFirstContactDelivered(A);
        assertTrue(controller.snapshot().getBundle("last").getString("decisionSource").contains("实测无线"));
        assertEquals(1, observed().size()); assertEquals(4, ((SmartEngine)get(smart, "engine")).samples.size());
    }
    private void bothMatureTargetsUseMeasuredRadio(String target, String current) throws Exception {
        learnMeasuredRelation(A, "MANUAL", 7); learnMeasuredRelation(B, "MANUAL", 7);
        beginSelection(current, target); addRadioMode(target, -61, false); addDistinctRivalRadioMode(current, false, true); complete(0x52, 7);
        assertEquals(List.of(target), hardware); assertFalse(((TapExplorer)get(smart, "explorer")).retrying());
        assertFalse((Boolean)get(smart, "tapWasExplored")); assertEquals(2, established().size());
        assertTrue(Broker.candidate.getBundle("matches").getInt(A) >= 80);
        assertTrue(Broker.candidate.getBundle("matches").getInt(B) >= 80);
        assertEquals(CARDS, new HashSet<>(Broker.candidate.getStringArrayList("requestConflicts")));
        assertTrue(controller.snapshot().getBundle("last").getString("decisionSource").contains("实测无线"));
        assertEquals(0L, get(smart, "parsedSuccesses"));
    }
    @Test public void independentRadioCanSelectTheFirstOfTwoActuallySupportedMatureProtocolTargets() throws Exception {
        bothMatureTargetsUseMeasuredRadio(A, B);
    }
    @Test public void independentRadioCanSelectTheSecondOfTwoActuallySupportedMatureProtocolTargets() throws Exception {
        bothMatureTargetsUseMeasuredRadio(B, A);
    }
    @Test public void independentlyStrongRadioCannotInventProtocolSupportForAKnownLongerPrefixRival() throws Exception {
        learnMeasuredRelation(B, "EXPLORATION", 7, 8); learnMeasuredRelation(A, "MANUAL", 7);
        beginSelection(A, B); addDistinctRivalRadioMode(A, false, true); complete(0x52, 7);
        assertTrue("B is a known competing longer request, but its missing suffix is not actual support", hardware.isEmpty());
        assertEquals(0, Broker.candidate.getBundle("matches").getInt(B));
        assertEquals(CARDS, new HashSet<>(Broker.candidate.getStringArrayList("requestConflicts")));
    }
    @Test public void anActuallyCompleteTrialRivalCanUseIndependentRadioToWinItsFirstContact() throws Exception {
        learnMeasuredRelation(B, "EXPLORATION", 7); learnMeasuredRelation(A, "MANUAL", 7);
        beginSelection(A, B); addRadioMode(B, -61, false); addDistinctRivalRadioMode(A, false, true); complete(0x52, 7);
        assertEquals("Actual complete B support plus independent radio must remain usable despite mature A", List.of(B), hardware);
        assertEquals(95, Broker.candidate.getBundle("matches").getInt(B));
        assertEquals(CARDS, new HashSet<>(Broker.candidate.getStringArrayList("requestConflicts")));
        assertFalse(Broker.candidate.getBoolean("evidenceReady")); assertFalse(Broker.candidate.getBoolean("requestComplete"));
        assertFalse(((TapExplorer)get(smart, "explorer")).retrying()); assertFalse((Boolean)get(smart, "tapWasExplored"));
        assertTrue(controller.snapshot().getBundle("last").getString("decisionSource").contains("实测无线"));
        assertEquals(1, established().size()); assertEquals(1, observed().size());
        assertFalse(observed().get(0).settled()); assertEquals(0L, get(smart, "parsedSuccesses"));
    }
    @Test public void fusedConflictCanConsumeItsOwnExecutionNoticeWithoutLosingTheOriginalConstraint() throws Exception {
        consumeExecutionBeforeFinalAdmission(); prepareDisambiguatedConflict(false); assertMatureFirstContactDelivered(A);
        assertNotNull(afterOwnNotice); assertEquals(Broker.config.getString("executionId"), consumedExecutionId);
        assertFalse(afterOwnNotice.getBoolean("requestComplete"));
        assertEquals(CARDS, new HashSet<>(afterOwnNotice.getStringArrayList("requestConflicts")));
        assertEquals(beforeOwnNotice.getLong("revision"), afterOwnNotice.getLong("revision"));
        assertEquals(beforeOwnNotice.getLong("requestConflictAt"), afterOwnNotice.getLong("requestConflictAt"));
        assertEquals(beforeOwnNotice.getBundle("matches").getInt(A), afterOwnNotice.getBundle("matches").getInt(A));
    }
    @Test public void aMissingRadioModalityBeforeFinalFusedAdmissionRevokesTheChoice() throws Exception {
        prepareDisambiguatedConflict(true); SmartEngine.Frame original = (SmartEngine.Frame)get(smart, "frame");
        Map<String,Integer> wifi = new HashMap<>(original.signals()); wifi.keySet().removeIf(key -> key.startsWith("b:"));
        set(smart, "frame", new SmartEngine.Frame(wifi, Set.of(), now(), original.hour()));
        set(smart, "environmentRevision", (Long)get(smart, "environmentRevision") + 1);
        executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void aNewUnexcludedRivalRadioModeRevokesTheAlreadyQueuedProof() throws Exception {
        prepareDisambiguatedConflict(true); long decisionBefore = (Long)get(smart, "decisionRevision");
        addDistinctRivalRadioMode(true, false); assertEquals(decisionBefore, (long)get(smart, "decisionRevision"));
        executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void providerConflictSetChangesBeforeFinalFusedAdmissionRevokeTheChoice() throws Exception {
        prepareDisambiguatedConflict(true); Broker.candidate.putStringArrayList("requestConflicts", new ArrayList<>(List.of(A, C)));
        executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test @Config(shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
    public void persistedConflictBlocksSharedRadioAfterLocalCandidateCacheIsLostAndResubscription() throws Exception {
        beginMatureConflict(); String originalContact = contact();
        long originalConflictAt = Broker.candidate.getLong("requestConflictAt");
        advance(3501); // A negative remains authoritative after positive and event TTLs.
        assertTrue("No execution belongs to the original conflicted contact", hardware.isEmpty());
        assertTrue("The old wallet still owns the delayed refresh scheduled by its original RF_ON",
            ((Handler)get(smart, "worker")).hasMessages(0, get(smart, "refreshToken")));
        int[] checkedAuthority = {0};
        Broker.candidateResponse = state -> {
            assertEquals("The authority must still hold the same native contact", originalContact, state.getString("session"));
            assertEquals(originalConflictAt, state.getLong("requestConflictAt"));
            assertEquals(CARDS, new HashSet<>(state.getStringArrayList("requestConflicts")));
            checkedAuthority[0]++;
            return state;
        };
        int readsBefore = Broker.candidateReads;
        resubscribeWithColdWalletContact(); replaySubscribedNativeContact();
        assertTrue("The resumed radio decision must reach authoritative admission, not a local Fusion hold",
            Broker.candidateReads > readsBefore);
        assertEquals(originalContact, contact());
        assertTrue("Admission must inspect the preserved negative snapshot", checkedAuthority[0] > 0);
        assertEquals(originalContact, get(smart, "nativeSessionKey"));
        assertTrue("Persistent negative must prevent every backend call: " + hardwareDeliveries, hardware.isEmpty());
        assertEquals(originalConflictAt, Broker.candidate.getLong("requestConflictAt"));
        assertEquals(CARDS, new HashSet<>(Broker.candidate.getStringArrayList("requestConflicts")));
        assertFalse(((TapExplorer)get(smart, "explorer")).retrying());
    }
    /** Preserve learned models and the independent native process, but recreate the
     * wallet's volatile contact state. The real subscription receiver gets native's
     * duplicate RF_ON; no CANDIDATE is injected to warm either local cache. */
    private void resubscribeWithColdWalletContact() throws Exception {
        Broker.receiver = null; Broker.subscriptionDelivery = true;
        // A new wallet process cannot inherit the old process's delayed radio
        // refresh. In particular, an overdue finishRefresh must not run between
        // resetting rfActive and receiving RF_ON, when it would otherwise execute
        // an unrelated off-field preparation before the admission under test.
        var epoch = (java.util.concurrent.atomic.AtomicLong)get(smart, "learningEpoch"); long previousEpoch = epoch.get();
        var invalidate = SmartCoordinator.class.getDeclaredMethod("invalidateRefresh");
        invalidate.setAccessible(true); invalidate.invoke(smart);
        assertEquals("A cold lifecycle retires the previous worker generation", previousEpoch + 1, epoch.get());
        assertFalse("No old-process refresh can run during RF recovery",
            ((Handler)get(smart, "worker")).hasMessages(0, get(smart, "refreshToken")));
        ((ReaderCandidates)get(smart, "readerCandidates")).clear();
        Object remembered = get(smart, "contactConflict");
        var constructor = remembered.getClass().getDeclaredConstructor(String.class, Set.class, long.class);
        constructor.setAccessible(true); set(smart, "contactConflict", constructor.newInstance("", Set.of(), -1L));
        ((RfSession)get(smart, "rfSession")).finish(); set(smart, "rfActive", false);
        ((TapExplorer)get(smart, "explorer")).reset(); set(smart, "nativeSessionKey", "");
        set(smart, "lastNativeFieldAt", -1L); set(smart, "lastNativeFieldType", ""); set(smart, "lastNativeFieldSession", "");
        set(smart, "lastChoiceKey", ""); set(smart, "requestObservedAfter", now());
        int subscriptionsBefore = Broker.subscriptions;
        var subscribe = SmartCoordinator.class.getDeclaredMethod("subscribeReader"); subscribe.setAccessible(true); subscribe.invoke(smart);
        assertEquals(subscriptionsBefore + 1, Broker.subscriptions);
        assertNotNull("Reconnection must register the real parcelled wallet receiver", Broker.subscriber);
        assertEquals("The subscription must exercise framework Parcel transport", ResultReceiver.class, Broker.subscriber.getClass());
        assertTrue(((ReaderCandidates)get(smart, "readerCandidates")).snapshot(CARDS, now()).isEmpty());
    }
    private void replaySubscribedNativeContact() throws Exception {
        String nativeContact = contact(); long walletTap = (Long)get(smart, "tapSerial");
        // These three tests use FrameworkResultReceiver: Robolectric's default
        // shadow calls the parcelled proxy directly and loses its Binder target.
        // A failed transport must not masquerade as successful negative admission.
        field(true);
        assertEquals("The native process remains in its original physical contact", nativeContact, contact());
        assertEquals("The subscribed RF callback must restore the cold wallet contact", nativeContact, get(smart, "nativeSessionKey"));
        assertEquals("Recovery must run the wallet RF ingress exactly once", walletTap + 1, (long)get(smart, "tapSerial"));
        assertTrue("The restored contact must reach RF-active selection", (Boolean)get(smart, "rfActive"));
    }
    @Test public void schemaOnlyAuthoritativeEmptyAllowsOrdinaryFirstContactRadioExecution() throws Exception {
        beginSelection(B, A); assertTrue(Broker.candidate.isEmpty());
        int readsBefore = Broker.candidateReads; forwardAgain();
        assertEquals(List.of(A), hardware); assertTrue(Broker.candidateReads > readsBefore);
        assertEquals(1, finalAdmissionReads); assertFalse(((TapExplorer)get(smart, "explorer")).retrying());
        assertFalse((Boolean)get(smart, "tapWasExplored")); assertEquals("prediction", Broker.config.getString("executionSource"));
        assertTrue(observed().isEmpty()); assertTrue(established().isEmpty());
    }
    @Test @Config(shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
    public void emptyAuthorityAfterColdResubscriptionAllowsTheRestoredRadioModel() throws Exception {
        beginSelection(B, A); assertTrue(Broker.candidate.isEmpty()); String originalContact = contact();
        int readsBefore = Broker.candidateReads; resubscribeWithColdWalletContact(); replaySubscribedNativeContact();
        assertEquals(List.of(A), hardware); assertTrue(Broker.candidateReads > readsBefore);
        assertEquals(originalContact, contact());
        assertFalse(((TapExplorer)get(smart, "explorer")).retrying()); assertEquals(1, finalAdmissionReads);
    }
    private void assertMalformedAuthorityCannotExecute(java.util.function.UnaryOperator<Bundle> response) throws Exception {
        beginSelection(B, A); assertTrue(Broker.candidate.isEmpty());
        Broker.candidateResponse = response; int readsBefore = Broker.candidateReads;
        forwardAgain();
        assertTrue("The malformed response must be exercised at the execution boundary", Broker.candidateReads > readsBefore);
        assertTrue(hardware.isEmpty()); assertFalse(((TapExplorer)get(smart, "explorer")).retrying());
        assertFalse(controller.snapshot().getBundle("last").getBoolean("activationStarted"));
    }
    @Test public void anUnversionedEmptyAuthorityCannotAuthorizeOrdinaryRadio() throws Exception {
        assertMalformedAuthorityCannotExecute(state -> { state.remove("candidateSchema"); return state; });
    }
    @Test public void anOldSchemaAuthorityCannotAuthorizeOrdinaryRadio() throws Exception {
        assertMalformedAuthorityCannotExecute(state -> { state.putInt("candidateSchema", 1); return state; });
    }
    @Test public void aStringSchemaCannotMasqueradeAsTheCurrentIntegerContract() throws Exception {
        assertMalformedAuthorityCannotExecute(state -> { state.putString("candidateSchema", "2"); return state; });
    }
    @Test public void unknownPayloadIsNotAValidSchemaOnlyEmptyAuthority() throws Exception {
        assertMalformedAuthorityCannotExecute(state -> { state.putString("unexpected", "payload"); return state; });
    }
    @Test public void aNullAuthoritativeReplyCannotAuthorizeOrdinaryRadio() throws Exception {
        assertMalformedAuthorityCannotExecute(state -> null);
    }
    @Test public void anUnavailableAuthoritativeReplyCannotAuthorizeOrdinaryRadio() throws Exception {
        assertMalformedAuthorityCannotExecute(state -> { throw new IllegalStateException("provider unavailable"); });
    }
    @Test @Config(shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
    public void aMalformedNegativeCannotBecomeAbsenceAfterColdResubscription() throws Exception {
        beginMatureConflict();
        Broker.candidateResponse = state -> {
            state.remove("evidenceReady"); state.putString("session", "another-contact"); return state;
        };
        int readsBefore = Broker.candidateReads; resubscribeWithColdWalletContact(); replaySubscribedNativeContact();
        assertTrue(Broker.candidateReads > readsBefore); assertTrue(hardware.isEmpty());
        assertFalse(controller.snapshot().getBundle("last").getBoolean("activationStarted"));
    }
    @Test public void catalogRoundTripAndReadFailureKeepTheSameContactNegativeConstraint() throws Exception {
        beginMatureConflict(); CatalogManager.aids = Set.of(A, B, C); assertTrue(rebuildCatalog());
        CatalogManager.aids = CARDS; assertTrue(rebuildCatalog()); forwardAgain(); assertTrue(hardware.isEmpty());
        CatalogManager.fail = true; assertFalse(rebuildCatalog()); CatalogManager.fail = false; assertTrue(rebuildCatalog());
        forwardAgain(); assertTrue(hardware.isEmpty());
    }
    @Test public void expiredConflictSupportStillHoldsInsteadOfFallingBackToSharedRadio() throws Exception {
        beginMatureConflict(); advance(1501); forwardAgain();
        assertTrue(hardware.isEmpty()); assertFalse(((ReaderCandidates)get(smart, "readerCandidates")).snapshot(CARDS, now()).containsKey(A));
    }
    @Test public void publicPollingDoesNotRenewConflictTimeOrEraseTheConstraint() throws Exception {
        beginMatureConflict(); long original = Broker.candidate.getLong("requestConflictAt");
        advance(1000); batch(marker(16, 0), poll(0x52, 1000));
        assertEquals(original, Broker.candidate.getLong("requestConflictAt"));
        advance(501); forwardAgain(); assertTrue(hardware.isEmpty());
    }
    @Test public void rejectedRegressingConflictUpdateCannotWashAwayTheExistingConstraint() throws Exception {
        beginMatureConflict(); Bundle invalid = new Bundle(Broker.candidate);
        invalid.putLong("revision", invalid.getLong("revision") + 1);
        invalid.putLong("requestConflictAt", invalid.getLong("requestConflictAt") - 1);
        smart.nativeEvent(invalid); idle(); forwardAgain(); assertTrue(hardware.isEmpty());
        assertTrue(((String)get(smart, "tapDecisionDetail")).contains("conflict=true"));
    }
    @Test public void aProviderConflictNotYetDeliveredToWalletRevokesAQueuedCompleteRequest() throws Exception {
        var rival = learnMeasuredRelation(B, "EXPLORATION", 7); learnMeasuredRelation(A, "MANUAL", 7);
        observed().remove(rival); beginSelection(B, B); executor.defer = true; complete(0x52, 7);
        assertEquals(1, executor.queue.size()); assertTrue(Broker.candidate.getBoolean("requestComplete"));
        observed().add(rival); Broker.receiver = null; advance(1); batch(poll(0x52, 41000));
        assertEquals(CARDS, new HashSet<>(Broker.candidate.getStringArrayList("requestConflicts")));
        executor.drain(); idle(); assertTrue(hardware.isEmpty());
        assertFalse(controller.snapshot().getBundle("last").getBoolean("activationStarted"));
    }
    @Test public void matureShortProtocolWaitsForTheKnownLongerRivalsRealSuffix() throws Exception {
        learnMeasuredRelation(B, "EXPLORATION", 7, 8); learnMeasuredRelation(A, "MANUAL", 7);
        beginSelection(A, A); addRadioMode(A, -61, true); complete(0x52, 7);
        assertTrue(hardware.isEmpty()); assertFalse(Broker.candidate.getBoolean("evidenceReady"));
        assertFalse(Broker.candidate.getBoolean("requestComplete"));
        advance(1); batch(request(8, 41000));
        assertEquals("The full measured longer request must remain usable after the prefix hold", List.of(B), hardware);
        assertTrue(Broker.candidate.getBoolean("requestComplete")); assertFalse(Broker.candidate.getBoolean("evidenceReady"));
        assertFalse(((TapExplorer)get(smart, "explorer")).retrying());
        assertEquals(1, established().size()); assertEquals(1, observed().size());
        assertEquals(0L, get(smart, "parsedSuccesses"));
    }
    @Test public void aModelOnlySameRequestObservationCannotVetoAMatureKnownTarget() throws Exception {
        learnMeasuredRelation(B, "MODEL", 7); learnMeasuredRelation(A, "MANUAL", 7);
        beginSelection(B, B); addRadioMode(A, -61, true); complete(0x52, 7); assertMatureFirstContactDelivered(A);
        assertTrue(Broker.candidate.getBoolean("evidenceReady"));
    }
    @Test public void anExpiredMeasuredSameRequestTrialCannotVetoAMatureKnownTarget() throws Exception {
        var learned = learnMeasuredRelation(B, "EXPLORATION", 7);
        // Robolectric's elapsed clock does not advance System.currentTimeMillis().
        // Age only the timestamps of the actual HCI-learned record, retaining its
        // measured events, contact and source; candidate generation remains real.
        long age = ReaderProfileMatcher.TRIAL_MAX_AGE_MS + 1000;
        var old = new ReaderProfileMatcher.Profile(learned.aid(), learned.events(), learned.settled(),
            learned.wall() - age, learned.contact(), learned.origin(), learned.trialEligible(), learned.lastSeen() - age);
        assertTrue(observed().remove(learned)); observed().add(old);
        learnMeasuredRelation(A, "MANUAL", 7);
        assertFalse(ReaderProfileMatcher.trialAvailable(old, System.currentTimeMillis()));
        beginSelection(B, B); addRadioMode(A, -61, true); complete(0x52, 7); assertMatureFirstContactDelivered(A);
        assertTrue(Broker.candidate.getBoolean("evidenceReady"));
    }
    @Test public void aKnownDifferentOperandTrialCannotVetoAMatureKnownTarget() throws Exception {
        learnMeasuredRelation(B, "EXPLORATION", 8); learnMeasuredRelation(A, "MANUAL", 7);
        beginSelection(B, B); addRadioMode(A, -61, true); complete(0x52, 7); assertMatureFirstContactDelivered(A);
        assertTrue(Broker.candidate.getBoolean("evidenceReady"));
    }
    private void beginSelection(String current, String radioAid) throws Exception {
        ((RfSession)get(smart, "rfSession")).finish(); set(smart, "rfActive", false); set(smart, "actual", current);
        ((TapExplorer)get(smart, "explorer")).reset(); set(smart, "nativeSessionKey", "");
        SmartEngine.Frame frame = new SmartEngine.Frame(RADIO, Set.of(), now(), 9);
        set(smart, "frame", frame); set(smart, "tapFrame", frame); set(smart, "tapFrameAt", now());
        Broker.receiver = smart; field(true);
        assertEquals(contact(), get(smart, "nativeSessionKey")); assertTrue(hardware.isEmpty());
        // Reuse the coordinator's actual normalized radio identity after its real refresh.
        frame = (SmartEngine.Frame)get(smart, "frame");
        Map<String,Integer> radios = SceneFingerprint.radios(frame.signals()); assertFalse(radios.isEmpty());
        SmartEngine engine = (SmartEngine)get(smart, "engine"); long wall = System.currentTimeMillis();
        for (int visit = 0; visit < 2; visit++) {
            long age = 20000 - visit * 10000L; String measurement = "prior-scan:" + visit;
            Map<String,String> measured = new HashMap<>(); radios.keySet().forEach(key -> measured.put(key, measurement));
            engine.learn(radioAid, new SmartEngine.Frame(radios, Set.of(), now() - age, frame.hour()), wall - age, false, false, true,
                new EvidenceIdentity("prior-contact:" + visit, "prior-visit:" + visit, measurement, "",
                    EvidenceIdentity.Origin.NATIVE_RESULT, measured));
        }
        var radio = engine.evaluate(List.of(new SmartEngine.Card(A, "Company", true, "same"),
            new SmartEngine.Card(B, "Vehicle", true, "same")), frame, current, "", 0, Map.of(), wall, now()).decision();
        assertEquals("The competing scene must be genuinely executable", SmartEngine.Readiness.SCENE, radio.readiness());
        assertEquals(radioAid, radio.aid());
        var evaluate = SmartCoordinator.class.getDeclaredMethod("evaluate", boolean.class); evaluate.setAccessible(true); evaluate.invoke(smart, false);
    }
    private void assertTrialDelivered(String expected) throws Exception {
        assertEquals(List.of(expected), hardware);
        assertFalse("Known evidence must work on the first contact, without the retry fallback",
            ((TapExplorer)get(smart, "explorer")).retrying());
        assertFalse((Boolean)get(smart, "tapWasExplored"));
        Bundle last = controller.snapshot().getBundle("last"); assertNotNull(last);
        assertTrue(last.toString(), last.getBoolean("activationStarted")); assertTrue(last.getBoolean("backendOk"));
        assertEquals("One external authority read precedes the final local execution boundary", 1, finalAdmissionReads);
        assertEquals("automatic", last.getString("source"));
        @SuppressWarnings("unchecked") Set<String> currentEligible = (Set<String>)get(smart, "accessAids");
        assertFalse(((ReaderCandidates)get(smart, "readerCandidates")).ready(expected, currentEligible, now()));
        assertTrue(established().isEmpty()); assertEquals(0L, get(smart, "parsedSuccesses"));
        assertEquals("prediction", Broker.config.getString("executionSource"));
        ArrayList<Bundle> sources = Broker.config.getParcelableArrayList("visitSources");
        assertEquals("MODEL", sources.get(0).getString("origin"));
        assertTrue(observed().stream().noneMatch(ReaderProfileMatcher.Profile::settled));
        assertEquals("The native selection must not train the independent radio model", 2,
            ((SmartEngine)get(smart, "engine")).samples.size());
    }
    @Test public void sharedMatureCompanyRadioCannotHideTheMeasuredCompleteVehicleRequest() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A); complete(0x52, 0x27);
        assertTrue(Broker.candidate.getBoolean("requestComplete")); assertFalse(Broker.candidate.getBoolean("evidenceReady"));
        assertTrialDelivered(B);
        assertTrue(((String)get(smart, "tapDecisionDetail")).contains("/SCENE"));
        assertTrue(((String)get(smart, "tapDecisionDetail")).contains("usable=true"));
    }
    @Test public void currentCandidateReadsAndSubscriptionDeclareTheBreakingChannelSchema() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A); complete(0x52, 0x27); assertTrialDelivered(B);
        var subscribe = SmartCoordinator.class.getDeclaredMethod("subscribeReader"); subscribe.setAccessible(true); subscribe.invoke(smart);
        assertTrue(Broker.candidateReads > 0); assertTrue(Broker.candidateContracts.size() > Broker.candidateReads);
        for (Bundle contract : Broker.candidateContracts) {
            assertTrue(contract.get("candidateSchema") instanceof Integer);
            assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, contract.getInt("candidateSchema"));
        }
    }
    @Test public void firstCompanyFloorSelectsTheSameCardAcrossSharedParkingRadio() throws Exception {
        learnFloorsAndParking(); beginSelection(B, B); complete(0x26, 0x2c); assertTrialDelivered(A);
    }
    @Test public void secondCompanyFloorSelectsTheSameCardWithoutReplacingTheFirstTemplate() throws Exception {
        learnFloorsAndParking(); beginSelection(B, B); complete(0x26, 0x2d); assertTrialDelivered(A);
        assertEquals(2, observed().stream().filter(p -> A.equals(p.aid())).count());
    }
    @Test public void repeatedlyReturningToBothLearnedTargetsUsesOneFirstContactWithoutRetry() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A);
        // Keep the complete learned model between visits. Radio may already select A
        // on entry; selecting B still needs its protocol to override that shared A scene.
        // The two dedicated floor tests above separately require protocol over radio B.
        String[] targets = {B, A, B, A};
        for (int visit = 0; visit < targets.length; visit++) {
            if (visit > 0) {
                var load = ReaderRuntime.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(reader);
                assertEquals(3, observed().size()); field(true);
            }
            String target = targets[visit];
            assertFalse("A new visit after quiet is not a physical re-tap", ((TapExplorer)get(smart, "explorer")).retrying());
            complete(target.equals(B) ? 0x52 : 0x26, target.equals(B) ? 0x27 : visit == 1 ? 0x2c : 0x2d);
            assertEquals("Exactly one backend call belongs to each first contact", visit + 1, hardware.size());
            assertEquals(target, hardware.get(visit)); assertFalse((Boolean)get(smart, "tapWasExplored"));
            assertEquals("prediction", Broker.config.getString("executionSource"));
            smart.activation(target, 0, "ENABLE_PAY"); idle();
            field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100));
            assertTrue(established().isEmpty()); assertEquals(0L, get(smart, "parsedSuccesses"));
        }
        assertEquals(List.of(B, A, B, A), hardware);
    }
    @Test public void executedTrialFollowedByTargetHciAndQuietCannotTeachAMatureReaderOrRadio() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A); consumeExecutionBeforeFinalAdmission();
        complete(0x52, 0x27); assertTrialDelivered(B); assertOwnNoticePreserved();
        String selectedContact = contact(); refresh(); advance(1);
        smart.activation(B, 0, "ENABLE_PAY"); idle();
        batch(marker(16, 0), poll(0x52, 41000), request(0x27, 61000)); hci(B);
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100));
        List<ReaderProfileMatcher.Profile> selected = observed().stream().filter(p -> selectedContact.equals(p.contact())).toList();
        assertEquals("The model-origin HCI remains available as one diagnostic observation", 1, selected.size());
        var profile = selected.get(0); assertEquals(B, profile.aid());
        assertEquals(EvidenceIdentity.Origin.MODEL, profile.origin()); assertFalse(profile.settled()); assertFalse(profile.trialEligible());
        assertEquals("", ReaderProfileMatcher.explicitReference(profile.events(), observed(), B));
        assertTrue(established().isEmpty()); assertEquals(0L, get(smart, "parsedSuccesses"));
        SmartEngine engine = (SmartEngine)get(smart, "engine");
        assertEquals("No new independent wireless teacher may be manufactured by target HCI", 2,
            engine.samples.stream().filter(MemoryPolicy::established).count());
        assertTrue(engine.samples.stream().filter(s -> s.identity().contactId().equals(selectedContact))
            .noneMatch(MemoryPolicy::established));
    }
    private void consumeExecutionBeforeFinalAdmission() {
        Broker.afterExecutionNotice = () -> {
            try {
                beforeOwnNotice = new Bundle(Broker.candidate); refresh(); afterOwnNotice = new Bundle(Broker.candidate);
                consumedExecutionId = (String)get(reader, "executionId"); consumedExecutionSource = (String)get(reader, "executionSource");
            } catch (Exception error) { throw new AssertionError(error); }
        };
    }
    private void assertOwnNoticePreserved() {
        assertNotNull(beforeOwnNotice); assertNotNull(afterOwnNotice);
        assertEquals("The native runtime consumed the actual executing notice before final Admission",
            Broker.config.getString("executionId"), consumedExecutionId);
        assertEquals("prediction", consumedExecutionSource); assertTrue(afterOwnNotice.getBoolean("requestComplete"));
        assertEquals(beforeOwnNotice.getLong("requestEpoch"), afterOwnNotice.getLong("requestEpoch"));
        assertEquals(beforeOwnNotice.getLong("requestObservedAt"), afterOwnNotice.getLong("requestObservedAt"));
        assertEquals(beforeOwnNotice.getLong("revision"), afterOwnNotice.getLong("revision"));
    }
    @Test public void consumingThisPredictionsStartedNoticeBeforeFinalAdmissionDoesNotCancelItsOwnRequest() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A); consumeExecutionBeforeFinalAdmission();
        complete(0x52, 0x27); assertTrialDelivered(B); assertOwnNoticePreserved();
    }
    @Test public void aMissingOtherCardTemplateStaysUnknownAndDoesNotBlockAKnownUniqueTrial() throws Exception {
        learn(B, 0x52, 0x27); beginSelection(A, A); complete(0x52, 0x27);
        assertTrue(Broker.candidate.getBoolean("requestComplete")); assertTrialDelivered(B);
        assertEquals("Unknown company history must not be fabricated", 1, observed().size());
    }
    @Test public void anUnknownThirdCardDoesNotBlockAKnownRequestQualifiedAgainstTheCurrentCatalog() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(Set.of(A, B, C)));
        set(smart, "accessAids", Set.of(A, B, C)); refresh(); complete(0x52, 0x27);
        assertTrue(Broker.candidate.getBoolean("requestComplete")); assertTrialDelivered(B);
        assertEquals(Set.of(A, B, C), new HashSet<>(Broker.candidate.getStringArrayList("requestEligible")));
        assertTrue(observed().stream().noneMatch(p -> C.equals(p.aid())));
    }
    @Test public void restoringARealMeasuredThirdCardCompetitorWithdrawsTheQueuedKnownRequest() throws Exception {
        learnFloorsAndParking(); Broker.config.putStringArrayList("accessAids", new ArrayList<>(Set.of(A, B, C))); refresh();
        learn(C, 0x52, 0x27);
        var restored = observed().stream().filter(p -> C.equals(p.aid())).findFirst().orElseThrow();
        observed().remove(restored); // Isolate an unavailable relation, then restore that same measured record below.
        beginSelection(A, A); set(smart, "accessAids", Set.of(A, B, C)); executor.defer = true;
        complete(0x52, 0x27); assertTrue(Broker.candidate.getBoolean("requestComplete")); assertEquals(1, executor.queue.size());
        observed().add(restored); advance(1); batch(poll(0x52, 41000));
        assertFalse(Broker.candidate.getBoolean("requestComplete")); executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void sameMeasuredCompleteRequestLearnedForBothCardsCannotSelectEither() throws Exception {
        learnFloorsAndParking(); learn(A, 0x52, 0x27); beginSelection(A, A); complete(0x52, 0x27);
        assertFalse(Broker.candidate.getBoolean("requestComplete")); assertTrue(hardware.isEmpty());
    }
    @Test public void aPublicPollDoesNotBecomeTheVehiclesCompleteRequest() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A); batch(poll(0x52, 1000));
        assertFalse(Broker.candidate.getBoolean("requestComplete")); assertTrue(hardware.isEmpty());
    }
    private void queueVehicle() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A); executor.defer = true; complete(0x52, 0x27);
        assertTrue(Broker.candidate.getBoolean("requestComplete"));
        assertEquals("The real coordinator must have submitted to WalletRuntime.activate", 1, executor.queue.size());
        assertTrue(hardware.isEmpty());
    }
    @Test public void withdrawnNativeAuthorityIsCheckedAgainEvenIfWalletHasNotReceivedTheWithdrawal() throws Exception {
        queueVehicle(); Broker.candidate.putBoolean("requestComplete", false); executor.drain(); idle();
        assertTrue(hardware.isEmpty()); assertFalse(controller.snapshot().getBundle("last").getBoolean("activationStarted"));
    }
    @Test public void providerCoverageChangeCannotBorrowTheWalletsPreviouslyValidCapability() throws Exception {
        queueVehicle(); Broker.candidate.putStringArrayList("requestEligible", new ArrayList<>(List.of(B)));
        executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void currentEligibleCardChangeRevokesAnAlreadyQueuedCapability() throws Exception {
        queueVehicle(); set(smart, "accessAids", Set.of(A, B, "0B0C0D0E0F"));
        executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void catalogChangeInvalidatesBeforeItsConfigurationIpcCanReenterActivation() throws Exception {
        queueVehicle(); CatalogManager.aids = Set.of(A, B, C);
        Broker.beforeConfigReply = () -> {
            try {
                assertEquals(Set.of(A, B, C), get(smart, "accessAids"));
                assertTrue(((ReaderCandidates)get(smart, "readerCandidates")).snapshot(Set.of(A, B, C), now()).isEmpty());
            } catch (Exception error) { throw new AssertionError(error); }
            executor.drain();
        };
        assertTrue(rebuildCatalog()); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void catalogRoundTripWithoutAnIntermediateNativeReadCannotReviveOldRequest() throws Exception {
        queueVehicle(); Bundle old = new Bundle(Broker.candidate);
        CatalogManager.aids = Set.of(A, B, C); assertTrue(rebuildCatalog());
        CatalogManager.aids = CARDS; assertTrue(rebuildCatalog());
        assertEquals("Native never observed the transient third card", CARDS, get(reader, "accessAids"));
        advance(1); old.putLong("at", now()); smart.nativeEvent(old); idle(); executor.drain(); idle();
        assertTrue(hardware.isEmpty()); assertTrue(((ReaderCandidates)get(smart, "readerCandidates")).snapshot(CARDS, now()).isEmpty());
    }
    @Test public void failedCardReadAndRecoveryCannotReviveAnOldRequest() throws Exception {
        queueVehicle(); Bundle old = new Bundle(Broker.candidate);
        CatalogManager.fail = true; assertFalse(rebuildCatalog()); assertEquals(Set.of(), get(smart, "accessAids"));
        CatalogManager.fail = false; assertTrue(rebuildCatalog());
        advance(1); old.putLong("at", now()); smart.nativeEvent(old); idle(); executor.drain(); idle();
        assertTrue(hardware.isEmpty()); assertTrue(((ReaderCandidates)get(smart, "readerCandidates")).snapshot(CARDS, now()).isEmpty());
    }
    @Test public void onlyRealRxStrictlyAfterACatalogRoundTripCanEarnANewCapability() throws Exception {
        queueVehicle(); CatalogManager.aids = Set.of(A, B, C); assertTrue(rebuildCatalog());
        CatalogManager.aids = CARDS; assertTrue(rebuildCatalog()); executor.drain(); idle(); assertTrue(hardware.isEmpty());
        // Same-millisecond RX is conservatively behind the directory boundary.
        batch(poll(0x52, 41000), request(0x27, 61000)); executor.drain(); idle(); assertTrue(hardware.isEmpty());
        advance(1); executor.defer = false; batch(poll(0x52, 81000), request(0x27, 101000));
        assertTrialDelivered(B);
    }
    @Test public void anomalousMultiCandidateCompleteUpdateWithdrawsThePreviousPermission() throws Exception {
        queueVehicle(); Bundle invalid = new Bundle(Broker.candidate), matches = new Bundle(invalid.getBundle("matches"));
        matches.putInt(A, 80); invalid.putBundle("matches", matches);
        invalid.putLong("revision", invalid.getLong("revision") + 1);
        smart.nativeEvent(invalid); idle(); executor.drain(); idle(); assertTrue(hardware.isEmpty());
        assertTrue(((ReaderCandidates)get(smart, "readerCandidates")).snapshot(CARDS, now()).isEmpty());
    }
    @Test public void delayedCandidateForTheOldCardCatalogCannotAuthorizeAnExpandedCatalog() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A); Broker.receiver = null; complete(0x52, 0x27);
        assertTrue(Broker.candidate.getBoolean("requestComplete"));
        set(smart, "accessAids", Set.of(A, B, "0B0C0D0E0F")); smart.nativeEvent(new Bundle(Broker.candidate)); idle();
        assertTrue(hardware.isEmpty()); assertTrue(((ReaderCandidates)get(smart, "readerCandidates")).snapshot(CARDS, now()).isEmpty());
    }
    @Test public void requestExpiryBeforeActivationNeverReachesTheBackend() throws Exception {
        queueVehicle(); advance(1501); executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void pollingDoesNotExtendTheQueuedRequestsLifetime() throws Exception {
        queueVehicle(); advance(1000); batch(marker(16, 0), poll(0x52, 1000), marker(17, 2000));
        advance(501); executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void aNewObservationCannotRenewTheOldQueuedCapabilitiesOwnDeadline() throws Exception {
        queueVehicle(); long original = Broker.candidate.getLong("requestObservedAt"); advance(1000);
        batch(poll(0x52, 41000), request(0x27, 61000));
        assertTrue(Broker.candidate.getLong("requestObservedAt") > original);
        advance(501); executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void aRealNewContactCannotBorrowTheOldQueuedRequest() throws Exception {
        queueVehicle(); String previous = contact(); field(false); advance(TapExplorer.MIN_OFF_MS + 1); field(true);
        assertNotEquals(previous, contact()); batch(poll(0x52, 1000)); executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void manualPriorityCancelsAQueuedCompleteRequest() throws Exception {
        queueVehicle(); set(smart, "manualUntil", now() + 90000); executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void disablingAutomaticSelectionCancelsAQueuedCompleteRequest() throws Exception {
        queueVehicle(); set(smart, "enabled", false); executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    @Test public void explicitRejectionWinsOverAQueuedCompleteRequest() throws Exception {
        queueVehicle();
        @SuppressWarnings("unchecked") Set<String> rejected = (Set<String>)get(smart, "rejectedTargets");
        rejected.add(B); set(smart, "rejectedVisit", ((VisitTracker)get(smart, "visits")).visitId());
        executor.drain(); idle(); assertTrue(hardware.isEmpty());
    }
    private void changeAtFinalProviderReply(String field, Object value) {
        finalProviderChange = () -> {
            try { set(smart, field, value); } catch (Exception error) { throw new AssertionError(error); }
        };
    }
    private void assertFinalReentryCancelled() {
        executor.drain(); idle(); assertEquals("The mutation must occur in the final Provider reply", 1, finalProviderChanges);
        assertEquals("No further external read may follow the final local execution check", 1, finalAdmissionReads);
        assertTrue(hardware.isEmpty()); Bundle last = controller.snapshot().getBundle("last");
        assertEquals("CANCELLED", last.getString("stage")); assertFalse(last.getBoolean("activationStarted"));
    }
    @Test public void manualPriorityReenteredDuringFinalProviderReadCannotReachHardware() throws Exception {
        queueVehicle(); changeAtFinalProviderReply("manualUntil", now() + 90000); assertFinalReentryCancelled();
    }
    @Test public void aSecondProviderReadAfterTheFinalLocalBoundaryMustNeverPermitTheReenteredManualChoice() throws Exception {
        queueVehicle(); finalProviderReadNumber = 2; changeAtFinalProviderReply("manualUntil", now() + 90000);
        executor.drain(); idle();
        // The fixed path has one read and executes normally. The initial 0.9.13
        // implementation performed a second IPC after its user checks: injecting
        // manual priority there must never be followed by a hardware call.
        if (finalProviderChanges == 0) assertEquals(List.of(B), hardware);
        else assertTrue("A manual choice arriving in the final Provider reply must win", hardware.isEmpty());
        Broker.beforeCandidateReply = null;
    }
    @Test public void correctionReenteredDuringFinalProviderReadCannotReachHardware() throws Exception {
        queueVehicle(); changeAtFinalProviderReply("correctionSerial", (Long)get(smart, "correctionSerial") + 1); assertFinalReentryCancelled();
    }
    @Test public void rejectionReenteredDuringFinalProviderReadCannotReachHardware() throws Exception {
        queueVehicle(); finalProviderChange = () -> {
            try {
                @SuppressWarnings("unchecked") Set<String> rejected = (Set<String>)get(smart, "rejectedTargets");
                rejected.add(B); set(smart, "rejectedVisit", ((VisitTracker)get(smart, "visits")).visitId());
            } catch (Exception error) { throw new AssertionError(error); }
        };
        assertFinalReentryCancelled();
    }
    @Test public void pauseReenteredDuringFinalProviderReadCannotReachHardware() throws Exception {
        queueVehicle(); changeAtFinalProviderReply("enabled", false); assertFinalReentryCancelled();
    }
    @Test public void cardChangeReenteredDuringFinalProviderReadCannotReachHardware() throws Exception {
        queueVehicle(); changeAtFinalProviderReply("cardStateRevision", smart.cardState().revision() + 1); assertFinalReentryCancelled();
    }
    @Test public void rfEndReenteredDuringFinalProviderReadCannotReachHardware() throws Exception {
        queueVehicle(); finalProviderChange = () -> {
            try { ((RfSession)get(smart, "rfSession")).finish(); } catch (Exception error) { throw new AssertionError(error); }
        };
        assertFinalReentryCancelled();
    }
    @Test public void pendingOffReenteredDuringFinalProviderReadCannotReachHardware() throws Exception {
        queueVehicle(); changeAtFinalProviderReply("pendingOffAt", now()); assertFinalReentryCancelled();
    }
    @Test public void inactiveFieldReenteredDuringFinalProviderReadCannotReachHardware() throws Exception {
        queueVehicle(); changeAtFinalProviderReply("rfActive", false); assertFinalReentryCancelled();
    }
    @Test public void refreshedRadioDoesNotRevokeAnOtherwiseCurrentProtocolCapability() throws Exception {
        queueVehicle(); set(smart, "environmentRevision", (Long)get(smart, "environmentRevision") + 1);
        set(smart, "decisionRevision", (Long)get(smart, "decisionRevision") + 1);
        executor.drain(); idle(); assertTrialDelivered(B);
    }
    @Test public void repeatedDecisionChecksKeepOneBoundedSnapshotUntilTheEvidenceChanges() throws Exception {
        learnFloorsAndParking(); beginSelection(A, A); complete(0x26, 0x2c);
        @SuppressWarnings("unchecked") ArrayDeque<String> trace = (ArrayDeque<String>)get(smart, "decisionTrace");
        int size = trace.size();
        var forward = SmartCoordinator.class.getDeclaredMethod("forwardChoice", Object.class); forward.setAccessible(true);
        for (int i = 0; i < 20; i++) { set(smart, "lastChoiceKey", ""); forward.invoke(smart, new Object[]{null}); }
        assertEquals(size, trace.size()); assertTrue(trace.size() <= 48); assertTrue(hardware.isEmpty());
    }
}
