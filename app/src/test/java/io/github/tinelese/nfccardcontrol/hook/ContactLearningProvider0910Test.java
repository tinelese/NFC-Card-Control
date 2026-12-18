package io.github.tinelese.nfccardcontrol.hook;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.FrameworkResultReceiver;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowContentResolver;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Actual capability delivery and Provider history projection; only unrelated wallet/protocol services are fakes. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class ContactLearningProvider0910Test {
    private static final String A = FrameCapture097Test.A;
    private static final String INSIDE = "w:12:34:56:78:90:AB", OUTSIDE = "w:12:34:56:78:90:AC";
    private static final String COLLECTOR = "provider0910-system-collector";
    public static class Broker extends Review060RegressionTest.Broker {
        static EnvironmentProvider sensors;
        static int contactCalls, causalCalls, beforeCalls;
        static Bundle contactQuery, contactResult;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (Set.of("peek", "request", "clear", "before", "causalBefore", "contactWindow", "radioSubscribe", "radioUnsubscribe").contains(method)) {
                if (method.equals("before")) beforeCalls++;
                if (method.equals("causalBefore")) causalCalls++;
                if (method.equals("contactWindow")) { contactCalls++; contactQuery = extras.deepCopy(); }
                Bundle result = sensors.call(method, arg, extras);
                if (method.equals("contactWindow")) contactResult = result.deepCopy();
                return result; // No synthesized or amended projection fields.
            }
            return super.call(method, arg, extras);
        }
    }
    private FrameCapture097Test.Rig rig;
    private ResultReceiver collectorReply;
    private long collectorStarted, hci, hciWall, off;
    @Before public void setup() throws Exception {
        rig = new FrameCapture097Test.Rig(); rig.setup();
        PackageInfo wallet = rig.fixture.context.getPackageManager().getPackageInfo(Contract.WALLET, 0);
        wallet.applicationInfo.uid = 1027; shadowOf(rig.fixture.context.getPackageManager()).installPackage(wallet);
        ShadowBinder.setCallingUid(1027);
        Broker.sensors = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        Broker.contactCalls = Broker.causalCalls = Broker.beforeCalls = 0; Broker.contactQuery = Broker.contactResult = null;
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        collectorStarted = now() - 1000;
        Broker.sensors.call("request", null, new Bundle());
        collectorReply = latestCollectorReply();
        deliver(Map.of()); // A real, authoritative empty snapshot before the contact.
        assertTrue(Broker.sensors.call("peek", null, null).getBundle("signals").isEmpty());
    }
    @After public void cleanup() {
        try { if (rig != null) rig.close(); }
        finally { ShadowBinder.setCallingUid(android.os.Process.myUid()); Broker.sensors = null; }
    }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private long wall() throws Exception { return ((java.util.function.LongSupplier)get(rig.smart, "wallClock")).getAsLong(); }
    private ResultReceiver latestCollectorReply() {
        List<Intent> broadcasts = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        for (int i = broadcasts.size() - 1; i >= 0; i--) {
            Intent intent = broadcasts.get(i);
            if (!EnvironmentProvider.REQUEST.equals(intent.getAction())) continue;
            ResultReceiver receiver = intent.getParcelableExtra("reply", ResultReceiver.class);
            if (receiver != null) return receiver;
        }
        throw new AssertionError("Actual Provider did not publish a collector capability");
    }
    /** Raw collector packets never contain contactProjection, preHci, cutoff or broker receipt maps. */
    private void deliver(Map<String,Long> measurements) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle();
        Bundle sampled = new Bundle(), details = new Bundle(), aliases = new Bundle();
        for (var measurement : measurements.entrySet()) {
            String key = measurement.getKey(), identity = COLLECTOR + ":wifi:" + key + ":" + measurement.getValue();
            signals.putInt(key, -50); times.putLong(key, measurement.getValue()); ids.putString(key, identity); sampled.putBoolean(key, true);
            Bundle row = RawEnvironmentDetails.create(measurement.getValue(), identity);
            RawEnvironmentDetails.put(row, "bssid", key.substring(2)); RawEnvironmentDetails.put(row, "ssid", "Provider E2E");
            details.putBundle(key, row); aliases.putString(key, "Provider E2E");
        }
        packet.putLong("at", now()); packet.putLong("capturedAt", now());
        packet.putString("source", "system"); packet.putString("collectorSession", COLLECTOR); packet.putLong("collectorStartedAt", collectorStarted);
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times); packet.putBundle("signalMeasurements", ids);
        packet.putBundle("sampledSignals", sampled); packet.putBundle("signalDetails", details); packet.putBundle("wifiAliases", aliases);
        collectorReply.send(0, packet); rig.fixture.idle();
    }
    private void begin() throws Exception {
        rig.fixture.waitMs(1); rig.contact = "provider0910-contact";
        rig.smart.nativeEvent(FrameCapture097Test.event("RF_ON", "", rig.contact, now())); rig.fixture.idle();
        assertTrue((Boolean)get(rig.smart, "rfActive"));
        assertTrue(((SmartEngine.Frame)get(rig.smart, "frame")).signals().isEmpty());
        // Answer the real active request. Its returned capability owns all later sensor deliveries.
        collectorReply = latestCollectorReply(); deliver(Map.of());
        ((VisitTracker)get(rig.smart, "visits")).selected(A, "provider0910-stage", EvidenceIdentity.Origin.EXPLORATION, now(), wall());
        set(rig.smart, "tapWasPredicted", true); set(rig.smart, "tapWasExplored", true);
        set(rig.smart, "tapSubmittedAid", A); set(rig.smart, "tapSelectedAid", A);
        rig.fixture.waitMs(40); hci = now(); hciWall = wall(); rig.hci(A, hci);
        assertNotNull(get(rig.smart, "pendingLearning")); assertTrue(rig.frozen().signals().isEmpty());
    }
    private void end() {
        off = now(); rig.smart.nativeEvent(FrameCapture097Test.event("RF_OFF", "", rig.contact, off)); rig.fixture.idle();
    }
    private ObservationLedger.Visit finish() throws Exception {
        rig.fixture.waitMs(Math.max(0, hci + 3000 - now()));
        assertEquals(1, Broker.contactCalls); assertEquals(0, Broker.causalCalls); assertEquals(1, Broker.beforeCalls);
        assertNotNull(Broker.contactResult); assertTrue(Broker.contactResult.getBoolean("contactProjection"));
        assertEquals(hci, Broker.contactQuery.getLong("hci")); assertEquals(off, Broker.contactQuery.getLong("through"));
        assertTrue(Broker.contactResult.getBundle("preHci").getBundle("signals").isEmpty());
        rig.fixture.waitMs(14000); assertEquals(1, rig.ledger().visits.size()); return rig.ledger().visits.get(0);
    }
    private LearningBrowserModel.State state() throws Exception {
        return new LearningBrowserModel.State(rig.ledger(), rig.engine(), rig.daily(), List.of(new SmartEngine.Card(A, "A", true, "")), wall());
    }
    @Test public void emptyBeforeHciThenRealProviderDeliveryWithinContactCreatesOneWeakArchivedSample() throws Exception {
        begin(); rig.fixture.waitMs(400); long deliveredInside = now(); deliver(Map.of(INSIDE, hci + 200));
        assertTrue(Broker.sensors.call("peek", null, null).getBundle("signals").containsKey(INSIDE));
        rig.fixture.waitMs(200); end(); rig.fixture.waitMs(300);
        // The live snapshot now includes a real post-departure AP. The contact projection must omit it.
        deliver(Map.of(INSIDE, hci + 200, OUTSIDE, off + 100));
        assertTrue(Broker.sensors.call("peek", null, null).getBundle("signals").containsKey(OUTSIDE));
        ObservationLedger.Visit visit = finish(); ContactEvidence contact = visit.contactEvidence();
        assertTrue(visit.frame().signals().isEmpty()); assertEquals(hci, visit.frame().elapsed()); assertEquals(hciWall, visit.wall());
        assertNotNull(contact); assertTrue(contact.usedForLearning()); assertEquals(COLLECTOR, contact.collectorSession());
        assertEquals(Set.of(INSIDE), Broker.contactResult.getBundle("signals").keySet());
        assertEquals(deliveredInside, Broker.contactResult.getBundle("signalReceivedTimes").getLong(INSIDE));
        assertEquals(1, contact.frame().signals().size());
        assertTrue(contact.frame().observed().values().stream().allMatch(value -> value == hci + 200));
        assertTrue(contact.received().values().stream().allMatch(value -> value == deliveredInside));
        assertEquals(1, rig.engine().samples.size()); assertEquals(1, visit.samples().size());
        var sample = rig.engine().samples.get(0); assertEquals(contact.identity().measurementId(), sample.identity().measurementId());
        assertTrue(sample.inferred()); assertFalse(sample.settled()); assertFalse(sample.identity().supportsMatureSupport());
        String encoded = rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", "");
        assertEquals(11, new JSONObject(encoded).getInt("version"));
        var restored = LearningPersistence.readDetailed(encoded); assertEquals(0, restored.rejectedRows()); assertEquals(visit, restored.data().visits().get(0));
        Bundle shown = LearningBrowserModel.record(state(), LearningBrowserModel.observationId(visit));
        ArrayList<Bundle> clues = shown.getParcelableArrayList("clues");
        Bundle wifi = clues.stream().filter(clue -> "wifi".equals(clue.getString("kind"))).findFirst().orElseThrow();
        ArrayList<Bundle> entries = wifi.getParcelableArrayList("entries"); assertEquals(1, wifi.getInt("count")); assertEquals(1, entries.size());
        Bundle entry = entries.get(0); assertEquals("contact", entry.getString("phase")); assertEquals(hciWall + 200, entry.getLong("sampledWall"));
        ArrayList<Bundle> fields = entry.getParcelableArrayList("fields");
        assertTrue(fields.stream().anyMatch(field -> "BSSID".equals(field.getString("label")) && INSIDE.substring(2).equals(field.getString("value"))));
        assertFalse(fields.stream().anyMatch(field -> OUTSIDE.substring(2).equals(field.getString("value"))));
    }
    @Test public void actualProviderPostDepartureOnlyDataCannotFillTheEarlierEmptyHciRecord() throws Exception {
        begin(); rig.fixture.waitMs(600); end(); rig.fixture.waitMs(300); deliver(Map.of(OUTSIDE, off + 100));
        assertTrue(Broker.sensors.call("peek", null, null).getBundle("signals").containsKey(OUTSIDE));
        ObservationLedger.Visit visit = finish();
        assertTrue(Broker.contactResult.getBundle("signals").isEmpty()); assertNull(visit.contactEvidence());
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty()); assertTrue(visit.samples().isEmpty());
        assertEquals(hciWall, visit.wall()); assertEquals(hci, visit.frame().elapsed());
        var restored = LearningPersistence.readDetailed(rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", ""));
        assertEquals(0, restored.rejectedRows()); assertEquals(visit, restored.data().visits().get(0));
        Bundle shown = LearningBrowserModel.record(state(), LearningBrowserModel.observationId(visit));
        // Empty modalities now remain visible as collection diagnostics. They must
        // not introduce a device, a sample, or a later live acquisition into history.
        ArrayList<Bundle> clues = shown.getParcelableArrayList("clues");
        assertEquals(3, clues.size());
        assertEquals(Set.of("wifi", "bluetooth", "cell"), clues.stream()
            .map(clue -> clue.getString("kind")).collect(java.util.stream.Collectors.toSet()));
        for (Bundle clue : clues) {
            assertEquals(0, clue.getInt("count"));
            assertTrue(clue.<Bundle>getParcelableArrayList("entries").isEmpty());
            assertEquals("当时采集状态未记录", clue.getString("collectionStatus"));
            ArrayList<Bundle> fields = clue.getParcelableArrayList("collectionDetails");
            assertTrue(fields.stream().anyMatch(field -> "当时采集状态".equals(field.getString("label"))
                && "当时采集状态未记录".equals(field.getString("value"))));
            assertFalse(fields.stream().anyMatch(field -> OUTSIDE.substring(2).equals(field.getString("value"))));
        }
    }
}
