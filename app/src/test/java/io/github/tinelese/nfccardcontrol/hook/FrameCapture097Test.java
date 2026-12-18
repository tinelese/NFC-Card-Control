package io.github.tinelese.nfccardcontrol.hook;

import android.app.KeyguardManager;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSystemClock;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Coordinator ingress regressions; the controlled Provider boundary uses only pre-0.9.7 APIs. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class FrameCapture097Test {
    static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    static final Map<String,Integer> RADIOS = Map.of("w:site", -50, "b:beacon", -61, "t:cell", -90);

    /** Provider history itself is tested separately. These replies isolate the consumer's cutoff contract. */
    public static class Broker extends Review060RegressionTest.Broker {
        static final List<Bundle> packets = new ArrayList<>();
        static int beforeCalls;
        static long lastCutoff;
        static void reset() { packets.clear(); beforeCalls = 0; lastCutoff = -1; }
        static void receive(Bundle packet) {
            Bundle received = packet.deepCopy(); received.putLong("receivedAt", now()); packets.add(received);
        }
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("before")) {
                beforeCalls++; lastCutoff = extras.getLong("cutoff", -1);
                for (int i = packets.size() - 1; i >= 0; i--)
                    if (packets.get(i).getLong("receivedAt") <= lastCutoff) return packets.get(i).deepCopy();
                return new Bundle();
            }
            Bundle reply = super.call(method, arg, extras);
            if ((method.equals("peek") || method.equals("request")) && !packets.isEmpty())
                reply.putAll(packets.get(packets.size() - 1).deepCopy());
            return reply;
        }
    }

    static final class ImmediateExecutor extends AbstractExecutorService {
        private boolean stopped;
        public void shutdown() { stopped = true; }
        public List<Runnable> shutdownNow() { stopped = true; return List.of(); }
        public boolean isShutdown() { return stopped; }
        public boolean isTerminated() { return stopped; }
        public boolean awaitTermination(long timeout, TimeUnit unit) { return stopped; }
        public void execute(Runnable runnable) { runnable.run(); }
    }

    /** Only initial test state is seeded. All RF contacts, protocol advice and exchanges use real ingress. */
    static final class Rig {
        final Review060RegressionTest fixture = new Review060RegressionTest();
        final List<String> activations = new ArrayList<>();
        SmartCoordinator smart;
        ActivationController controller;
        String contact;
        void setup() throws Exception {
            fixture.setup(); smart = fixture.smart; Broker.reset();
            ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
                Robolectric.buildContentProvider(Broker.class).create().get());
            ((RfSession)get(smart, "rfSession")).finish(); set(smart, "rfActive", false);
            set(smart, "frame", new SmartEngine.Frame(Map.of(), Set.of(), now(), 9));
            set(smart, "visits", new VisitTracker("coordinator-097-boot"));
            long elapsed = now(), wall = 2_000_000_000_000L;
            set(smart, "wallClock", (java.util.function.LongSupplier) () -> wall + now() - elapsed);
            shadowOf(fixture.context.getSystemService(KeyguardManager.class)).setKeyguardLocked(true);
            var prefs = fixture.context.getSharedPreferences("coordinator097-controller", 0);
            assertTrue(prefs.edit().clear().commit());
            controller = new ActivationController(prefs, fixture.wallet.gate, aid -> new ActivationController.Session() {
                public boolean activate() { activations.add(aid); smart.activation(aid, 0, "ENABLE_PAY"); return true; }
                public boolean avoidChipRead() { return true; }
                public Bundle verify() { throw new AssertionError("Automatic selection must not read the chip"); }
                public void close() {}
            }, "coordinator097", new ImmediateExecutor());
            set(fixture.wallet, "activationController", controller);
        }
        void close() { fixture.cleanup(); }
        void begin(String session, String measurement) throws Exception { begin(session, packet(RADIOS, now(), measurement)); }
        void begin(String session, Bundle packet) throws Exception {
            Broker.receive(packet); contact = session;
            smart.nativeEvent(event("RF_ON", "", contact, now())); fixture.idle();
            assertEquals(contact, get(smart, "nativeSessionKey"));
            assertTrue((Boolean)get(smart, "rfActive")); assertNotNull(get(smart, "tapFrame"));
        }
        void candidate(String aid, boolean complete) {
            Bundle candidate = event("CANDIDATE", aid, contact, now()), matches = new Bundle();
            matches.putInt(aid, 95); candidate.putBundle("matches", matches);
            candidate.putLong("revision", 1); candidate.putLong("readerLearningGeneration", 0);
            candidate.putBoolean("evidenceReady", false); candidate.putBoolean("requestComplete", complete);
            candidate.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); candidate.putLong("requestConflictAt", -1);
            candidate.putStringArrayList("requestEligible", Review060RegressionTest.requestEligible(smart, complete));
            candidate.putLong("requestQualifiedAt", complete ? now() : -1);
            candidate.putLong("requestObservedAt", complete ? now() : -1);
            candidate.putLong("requestEpoch", complete ? 0 : -1);
            candidate.putString("scene", ""); candidate.putString("measurement", "protocol:" + contact);
            candidate.putString("detail", "unique trial request");
            Review060RegressionTest.Broker.candidate = candidate;
            smart.nativeEvent(candidate); fixture.idle();
        }
        void hci(String aid, long at) throws Exception {
            long count = (Long)get(smart, "nativeHciCount");
            smart.nativeEvent(event("HCI", aid, contact, at)); fixture.idle();
            assertEquals(count + 1, ((Long)get(smart, "nativeHciCount")).longValue());
        }
        void finish() {
            smart.nativeEvent(event("RF_OFF", "", contact, now())); fixture.idle(); fixture.waitMs(14000);
        }
        SmartEngine engine() throws Exception { return (SmartEngine)get(smart, "engine"); }
        ObservationLedger ledger() throws Exception { return (ObservationLedger)get(smart, "observations"); }
        DailyLearning daily() throws Exception { return (DailyLearning)get(smart, "daily"); }
        SmartEngine.Frame frozen() throws Exception { return (SmartEngine.Frame)get(smart, "lastUnknownFrame"); }
        EvidenceIdentity identity() throws Exception { return (EvidenceIdentity)get(smart, "lastUnknownIdentity"); }
    }

    static long now() { return SystemClock.elapsedRealtime(); }
    static void advance(long ms) { ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); }
    static Bundle event(String type, String aid, String contact, long at) {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", aid);
        event.putString("session", contact); event.putLong("at", at); return event;
    }
    static Bundle packet(Map<String,Integer> values, long at, String measurement) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle(), details = new Bundle();
        values.forEach((key, value) -> {
            signals.putInt(key, value); times.putLong(key, at); ids.putString(key, measurement + ":" + key);
            Bundle detail = new Bundle(); detail.putLong("sampledElapsed", at); detail.putString("measurementId", measurement + ":" + key);
            detail.putString("label", measurement); details.putBundle(key, detail);
        });
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
        packet.putBundle("signalMeasurements", ids); packet.putBundle("signalDetails", details);
        packet.putLong("at", at); packet.putBoolean("collectorConnected", true); return packet;
    }

    private Rig rig;
    @Before public void setup() throws Exception { rig = new Rig(); rig.setup(); }
    @After public void cleanup() { rig.close(); }

    @Test public void observationReusesCompleteClockMapAndFillsMissingClocksFromOriginalHeader() throws Exception {
        var at = SmartCoordinator.class.getDeclaredMethod("atObservation", SmartEngine.Frame.class, long.class);
        at.setAccessible(true);
        Map<String,Integer> signals = Map.of("w:one", -62, "b:two", -73);
        var full = new SmartEngine.Frame(signals, Set.of("site"), 200, 12, Map.of("w:one", 180L, "b:two", 210L));
        assertSame(full, at.invoke(null, full, 200L));
        var moved = (SmartEngine.Frame) at.invoke(null, full, 230L);
        assertEquals(230L, moved.elapsed());
        assertEquals(full.observed(), moved.observed());
        var partial = new SmartEngine.Frame(signals, Set.of("site"), 200, 12, Map.of("b:two", 210L));
        var restored = (SmartEngine.Frame) at.invoke(null, partial, 230L);
        assertEquals(Map.of("w:one", 200L, "b:two", 210L), restored.observed());
        assertEquals(Map.of("b:two", 210L), partial.observed());
    }

    @Test public void hciReplacesExistingEntryFrameWithLatestPreHciSnapshotAndRawDetails() throws Exception {
        rig.begin("latest-before", packet(Map.of("w:site", -50), now(), "entry"));
        assertEquals(1, ((SmartEngine.Frame)get(rig.smart, "tapFrame")).signals().size());
        advance(40); Broker.receive(packet(RADIOS, now(), "before-hci")); advance(10); long hciAt = now();
        rig.hci(A, hciAt);
        assertEquals(1, Broker.beforeCalls); assertEquals(hciAt, Broker.lastCutoff);
        assertEquals(3, rig.frozen().signals().size());
        assertEquals(rig.frozen().signals().keySet(), rig.identity().featureMeasurements().keySet());
        rig.finish(); assertEquals(1, rig.ledger().visits.size());
        var recorded = rig.ledger().visits.get(0);
        assertEquals(3, recorded.rawDetails().size());
        assertTrue(recorded.rawDetails().values().stream().allMatch(raw -> "before-hci".equals(raw.get("label"))));
    }

    @Test public void emptyPreHciSnapshotRemovesEntryCluesInsteadOfReusingTheirOldMeasurements() throws Exception {
        rig.begin("empty-before", "entry"); advance(40);
        Broker.receive(packet(Map.of(), now(), "empty")); advance(10); rig.hci(A, now());
        assertEquals(1, Broker.beforeCalls); assertTrue(rig.frozen().signals().isEmpty());
        assertTrue(rig.identity().featureMeasurements().isEmpty()); assertEquals("", rig.identity().measurementId());
        rig.finish(); assertEquals(1, rig.ledger().visits.size());
        assertTrue(rig.ledger().visits.get(0).rawDetails().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
    }

    @Test public void delayedHciUsesLatestAlreadyReceivedPacketAndExcludesFutureFeatureTimes() throws Exception {
        rig.begin("delayed-hci", packet(Map.of("w:site", -50), now(), "entry")); advance(40);
        Bundle before = packet(RADIOS, now(), "latest-before");
        before.getBundle("signalTimes").putLong("t:cell", now() + 100);
        Broker.receive(before); advance(10); long hciAt = now(); advance(100);
        // Even a backdated measurement is unavailable if its packet reached the Provider after HCI.
        Broker.receive(packet(Map.of("w:after", -40), hciAt - 1, "received-after"));
        rig.hci(A, hciAt);
        assertEquals(hciAt, Broker.lastCutoff); assertEquals(2, rig.frozen().signals().size());
        assertTrue(rig.frozen().signals().keySet().stream().noneMatch(key -> key.startsWith("t:")));
        assertTrue(rig.frozen().observed().values().stream().allMatch(at -> at <= hciAt));
        rig.finish(); var recorded = rig.ledger().visits.get(0);
        assertEquals(2, recorded.rawDetails().size());
        assertTrue(recorded.rawDetails().values().stream().allMatch(raw -> "latest-before".equals(raw.get("label"))));
    }

    @Test public void postHciNonemptyPacketCannotUndoAnEarlierEmptySnapshot() throws Exception {
        rig.begin("empty-then-late", "entry"); advance(40);
        Broker.receive(packet(Map.of(), now(), "empty")); advance(10); long hciAt = now(); advance(50);
        Broker.receive(packet(RADIOS, now(), "after")); rig.hci(A, hciAt);
        assertEquals(hciAt, Broker.lastCutoff); assertTrue(rig.frozen().signals().isEmpty());
        rig.finish(); assertTrue(rig.engine().samples.isEmpty());
        assertTrue(rig.ledger().visits.get(0).rawDetails().isEmpty());
    }

    @Test public void authoritativePacketReceivedBeforeRfReplacesALaterStampedLocalPreviewEvenWhenEmpty() throws Exception {
        boolean first = true;
        for (boolean empty : List.of(false, true)) {
            if (!first) { rig.close(); rig = new Rig(); rig.setup(); } first = false;
            Broker.receive(packet(Map.of("w:old-preview", -50), now(), "old-preview"));
            rig.smart.refresh(false, ""); rig.fixture.idle();
            SmartEngine.Frame preview = (SmartEngine.Frame)get(rig.smart, "frame");
            assertEquals(1, preview.signals().size());
            advance(10); long receivedAt = now(), sampledWall = wallNow();
            Broker.receive(packet(empty ? Map.of() : Map.of("b:authoritative", -61), receivedAt, "before-rf"));
            advance(10);
            assertEquals("The wallet has not refreshed its still-fresh preview", preview.signals(),
                ((SmartEngine.Frame)get(rig.smart, "frame")).signals());
            rig.contact = "pre-rf-authority:" + empty;
            rig.smart.nativeEvent(event("RF_ON", "", rig.contact, now())); rig.fixture.idle();
            assertEquals(preview.signals(), ((SmartEngine.Frame)get(rig.smart, "tapFrame")).signals());
            assertTrue("The RF preview stamp must be later than the authoritative Provider receipt",
                (Long)get(rig.smart, "tapFrameAt") > receivedAt);
            advance(10); long hciAt = now(), hciWall = wallNow();
            rig.hci(A, hciAt);
            assertEquals(1, Broker.beforeCalls); assertEquals(hciAt, Broker.lastCutoff);
            assertEquals(receivedAt, ((Long)get(rig.smart, "tapFrameAt")).longValue());
            assertEquals(empty ? 0 : 1, rig.frozen().signals().size());
            assertTrue(rig.frozen().signals().keySet().stream().noneMatch(key -> key.startsWith("w:")));
            rig.finish(); assertEquals(1, rig.ledger().visits.size());
            ObservationLedger.Visit stored = rig.ledger().visits.get(0);
            assertEquals(hciWall, stored.wall()); assertEquals(hciAt, stored.frame().elapsed());
            if (empty) {
                assertTrue(stored.frame().observed().isEmpty()); assertTrue(stored.rawDetails().isEmpty());
                assertTrue(rig.engine().samples.isEmpty());
            } else {
                assertEquals(Set.of(receivedAt), new HashSet<>(stored.frame().observed().values()));
                assertEquals(sampledWall, storedClueEntry(stored, "bluetooth").getLong("sampledWall", -1));
            }
        }
    }

    private long wallNow() throws Exception {
        return ((java.util.function.LongSupplier)get(rig.smart, "wallClock")).getAsLong();
    }
    private Bundle storedClueEntry(ObservationLedger.Visit visit, String kind) throws Exception {
        var state = new LearningBrowserModel.State(rig.ledger(), rig.engine(), rig.daily(),
            List.of(new SmartEngine.Card(A, "A", true, "same"), new SmartEngine.Card(B, "B", true, "same")), wallNow());
        Bundle shown = LearningBrowserModel.record(state, LearningBrowserModel.observationId(visit));
        ArrayList<Bundle> clues = shown.getParcelableArrayList("clues"); assertNotNull(clues);
        Bundle clue = clues.stream().filter(value -> kind.equals(value.getString("kind"))).findFirst().orElseThrow();
        ArrayList<Bundle> entries = clue.getParcelableArrayList("entries");
        assertNotNull(entries); assertEquals(1, entries.size()); return entries.get(0);
    }

    @Test public void storedWifiEntryReportsAcquisitionWallTimeBeforePacketAndHci() throws Exception {
        rig.begin("wifi-sampled-clock", packet(Map.of("w:entry", -50), now(), "entry"));
        advance(20); long observedAt = now(), sampledWall = wallNow();
        advance(30); long packetAt = now();
        Bundle collected = packet(Map.of("w:site", -52), packetAt, "wifi-before-header");
        collected.getBundle("signalTimes").putLong("w:site", observedAt);
        Bundle raw = collected.getBundle("signalDetails").getBundle("w:site");
        raw.putLong("sampledElapsed", observedAt); raw.putString("bssid", "12:34:56:78:9A:BC"); raw.putString("ssid", "Test Wi-Fi");
        Broker.receive(collected); advance(40); long hciAt = now(), hciWall = wallNow();
        assertTrue(observedAt < packetAt && packetAt < hciAt);
        advance(75); rig.hci(A, hciAt); rig.finish();
        assertEquals(1, rig.ledger().visits.size()); ObservationLedger.Visit stored = rig.ledger().visits.get(0);
        assertEquals(hciWall, stored.wall()); assertEquals(hciAt, stored.frame().elapsed());
        assertEquals(Set.of(observedAt), new HashSet<>(stored.frame().observed().values()));
        Bundle entry = storedClueEntry(stored, "wifi");
        assertEquals("w:12:34:56:78:9A:BC", entry.getString("identity"));
        assertEquals("Packet collection and HCI delivery must not move the original Wi-Fi acquisition", sampledWall,
            entry.getLong("sampledWall", -1));
    }

    @Test public void storedBleEntryReportsKnownAcquisitionAfterPacketHeaderButBeforeHci() throws Exception {
        rig.begin("ble-sampled-clock", packet(Map.of("w:entry", -50), now(), "entry"));
        advance(20); long packetAt = now();
        Bundle collected = packet(Map.of("b:beacon", -61), packetAt, "ble-after-header");
        advance(30); long observedAt = now(), sampledWall = wallNow();
        collected.getBundle("signalTimes").putLong("b:beacon", observedAt);
        Bundle raw = collected.getBundle("signalDetails").getBundle("b:beacon");
        raw.putLong("sampledElapsed", observedAt); raw.putString("address", "C0:FF:EE:00:12:34"); raw.putString("source", "advertisement");
        Broker.receive(collected); advance(40); long hciAt = now(), hciWall = wallNow();
        assertTrue(packetAt < observedAt && observedAt < hciAt);
        advance(75); rig.hci(A, hciAt); rig.finish();
        assertEquals(1, rig.ledger().visits.size()); ObservationLedger.Visit stored = rig.ledger().visits.get(0);
        assertEquals(hciWall, stored.wall()); assertEquals(hciAt, stored.frame().elapsed());
        assertEquals(Set.of(observedAt), new HashSet<>(stored.frame().observed().values()));
        Bundle entry = storedClueEntry(stored, "bluetooth");
        assertFalse("Original BLE device facts must survive the frozen observation", entry.getString("identity", "").isEmpty());
        assertEquals("A BLE callback after the packet header still has a known acquisition time before HCI", sampledWall,
            entry.getLong("sampledWall", -1));
    }
}
