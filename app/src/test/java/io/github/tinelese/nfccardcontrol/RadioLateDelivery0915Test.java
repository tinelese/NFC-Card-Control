package io.github.tinelese.nfccardcontrol;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.ContactEvidence;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Delayed IPC may extend receipt time, never the HCI or in-contact acquisition boundary. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class RadioLateDelivery0915Test {
    private static final long HCI = 100000, WALL = 2_000_000_000_000L;
    private static final String WIFI = "w:32:84:6A:91:0F:C2", CELL = "t:cell", BLE = "b:12:34:56:78:90:AC";
    private static Bundle packet(String collector, long started, long at, Map<String,Long> observations) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle(), details = new Bundle();
        observations.forEach((key, sampled) -> {
            String id = collector + ":" + key + ":" + sampled;
            signals.putInt(key, -55); times.putLong(key, sampled); ids.putString(key, id);
            Bundle detail = RawEnvironmentDetails.create(sampled, id); RawEnvironmentDetails.put(detail, "source", "native-clock");
            details.putBundle(key, detail);
        });
        packet.putString("source", "system"); packet.putString("collectorSession", collector);
        packet.putLong("collectorStartedAt", started); packet.putBoolean("collectorConnected", true); packet.putLong("at", at);
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times); packet.putBundle("signalMeasurements", ids);
        packet.putBundle("signalDetails", details); return packet;
    }
    private static Bundle packet(long at, Map<String,Long> observations) {
        return packet("collector-a", HCI - 1000, at, observations);
    }
    @Test public void delayedWifiAndCellDeliveryPreserveOriginalPreHciAndContactSampleTimesAt6500() {
        for (long delay : new long[]{4000, 6000, 6500}) {
            RadioSnapshotHistory history = new RadioSnapshotHistory();
            history.add(packet(HCI - 100, Map.of()), HCI - 100);
            history.add(packet(HCI + 2600, Map.of(WIFI, HCI - 10, CELL, HCI + 2500, BLE, HCI + 2501)), HCI + delay);
            Bundle result = history.contactWindow(HCI - 100, HCI, HCI + 2500, HCI + delay);
            assertTrue(result.getBoolean("contactProjection"));
            assertEquals(Set.of(WIFI), result.getBundle("preHci").getBundle("signals").keySet());
            assertEquals(Set.of(CELL), result.getBundle("signals").keySet());
            assertEquals(HCI - 10, result.getBundle("preHci").getBundle("signalTimes").getLong(WIFI));
            assertEquals(HCI + 2500, result.getBundle("signalTimes").getLong(CELL));
            assertEquals(HCI + delay, result.getBundle("signalReceivedTimes").getLong(CELL));
            assertEquals(HCI + delay, result.getBundle("preHci").getBundle("signalReceivedTimes").getLong(WIFI));
            assertEquals(HCI + delay, result.getLong("contactReadAt"));
            assertFalse(result.containsKey("location")); assertFalse(result.containsKey("completeScans"));
            assertTrue(RawEnvironmentDetails.matches(result.getBundle("signalDetails").getBundle(CELL), HCI + 2500,
                result.getBundle("signalMeasurements").getString(CELL)));
        }
    }

    @Test public void contactRowsOwnTheirDetailsAndAliasesAfterProjection() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI, Map.of(WIFI, HCI)), HCI);
        Bundle after = packet(HCI + 20, Map.of(WIFI, HCI, BLE, HCI + 10));
        Bundle aliases = new Bundle(); aliases.putString("alias", BLE); after.putBundle("bleAliases", aliases);
        history.add(after, HCI + 20);
        Bundle first = history.contactWindow(HCI - 1, HCI, HCI + 20, HCI + 30);
        assertEquals(Set.of(BLE), first.getBundle("signalDetails").keySet());
        first.getBundle("signalDetails").getBundle(BLE).clear();
        first.getBundle("bleAliases").clear(); first.getBundle("preHci").getBundle("signals").clear();
        Bundle second = history.contactWindow(HCI - 1, HCI, HCI + 20, HCI + 30);
        assertFalse(second.getBundle("signalDetails").getBundle(BLE).isEmpty());
        assertEquals(BLE, second.getBundle("bleAliases").getString("alias"));
        assertEquals(Set.of(WIFI), second.getBundle("preHci").getBundle("signals").keySet());
    }

    @Test public void readWindowEndsAt7000WhileSamplingAndReliableOffBoundsRemainUnchanged() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 100, Map.of()), HCI - 100);
        history.add(packet(HCI + 2600, Map.of(WIFI, HCI + 500, CELL, HCI + 2000, BLE, HCI + 2501)), HCI + 6500);
        Bundle ended = history.contactWindow(HCI - 100, HCI, HCI + 600, HCI + 6500);
        assertEquals(Set.of(WIFI), ended.getBundle("signals").keySet());
        // An OFF callback delivered later can establish the actual through timestamp, never a later sample cutoff.
        Bundle reliable = history.contactWindow(HCI - 100, HCI, HCI + 2500, HCI + 6500);
        assertEquals(Set.of(WIFI, CELL), reliable.getBundle("signals").keySet());
        assertTrue(history.contactWindow(HCI - 100, HCI, HCI + 2501, HCI + 6500).isEmpty());
        assertTrue(history.contactWindow(HCI + 1, HCI, HCI + 2500, HCI + 6500).isEmpty());
        assertFalse(history.contactWindow(HCI - 100, HCI, HCI + 2500, HCI + 7000).isEmpty());
        assertTrue(history.contactWindow(HCI - 100, HCI, HCI + 2500, HCI + 7001).isEmpty());
        assertTrue(history.causalBefore(HCI, HCI + 7001).isEmpty());
        assertTrue(history.causalBefore(HCI + 1, HCI).isEmpty());
    }

    @Test public void processingGraceReadsAlreadyDeliveredRowsButNeverAccepts6501Delivery() {
        for (long read : new long[]{6501, 6999, 7000}) {
            RadioSnapshotHistory history = new RadioSnapshotHistory();
            history.add(packet(HCI - 100, Map.of()), HCI - 100);
            history.add(packet(HCI + 2600, Map.of(WIFI, HCI - 10, CELL, HCI + 2000)), HCI + 6200);
            // A packet actually delivered after the hard boundary must not add
            // either pre-HCI or in-contact rows during the processing allowance.
            history.add(packet(HCI + 2700, Map.of("w:too-late", HCI - 5, BLE, HCI + 2100)), HCI + 6501);
            Bundle result = history.contactWindow(HCI - 100, HCI, HCI + 2500, HCI + read);
            assertEquals(Set.of(CELL), result.getBundle("signals").keySet());
            assertEquals(Set.of(WIFI), result.getBundle("preHci").getBundle("signals").keySet());
            assertEquals(HCI + 6200, result.getBundle("signalReceivedTimes").getLong(CELL));
            assertEquals(HCI + read, result.getLong("contactReadAt"));
            assertEquals(Set.of(WIFI), history.causalBefore(HCI, HCI + read).getBundle("signals").keySet());
        }
    }

    @Test public void delayedReadDoesNotInventFutureSamplesOrResurrectInvalidatedScanMembers() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 100, Map.of()), HCI - 100);
        history.add(packet(HCI + 100, Map.of(WIFI, HCI + 50)), HCI + 100);
        Bundle empty = packet(HCI + 200, Map.of()), complete = new Bundle(); complete.putLong("w:", HCI + 200);
        empty.putBundle("completeScans", complete); history.add(empty, HCI + 4000);
        Bundle late = packet(HCI + 300, Map.of(WIFI, HCI + 50, CELL, HCI + 6501, BLE, HCI + 250));
        late.getBundle("signalMeasurements").putString(BLE, ""); history.add(late, HCI + 6000);
        Bundle result = history.contactWindow(HCI - 100, HCI, HCI + 2500, HCI + 6500);
        assertTrue(result.getBundle("signals").isEmpty());
        assertTrue(result.getBundle("signalReceivedTimes").isEmpty());
    }

    @Test public void realProviderKeepsLateDeliveryButRejectsCollectorChangeClearAndRetiredCallbacks() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200));
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET; info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = Contract.WALLET; info.applicationInfo.uid = 1027;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        ShadowBinder.setCallingUid(1027);
        EnvironmentProvider provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        provider.call("request", null, new Bundle());
        var sent = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        ResultReceiver reply = sent.get(sent.size() - 1).getParcelableExtra("reply", ResultReceiver.class);
        long hci = SystemClock.elapsedRealtime() + 100, started = hci - 1000;
        reply.send(0, packet("collector-old", started, hci - 100, Map.of())); shadowOf(Looper.getMainLooper()).idle();
        ShadowSystemClock.advanceBy(Duration.ofMillis(6100));
        reply.send(0, packet("collector-old", started, hci + 2000, Map.of(WIFI, hci - 10, CELL, hci + 2000)));
        shadowOf(Looper.getMainLooper()).idle();
        Bundle query = new Bundle(); query.putLong("from", hci - 100); query.putLong("hci", hci); query.putLong("through", hci + 2500);
        Bundle captured = provider.call("contactWindow", null, query);
        assertEquals(hci + 6000, captured.getLong("contactReadAt")); assertEquals(Set.of(CELL), captured.getBundle("signals").keySet());
        assertEquals(Set.of(WIFI), captured.getBundle("preHci").getBundle("signals").keySet());
        long replacementAt = SystemClock.elapsedRealtime();
        reply.send(0, packet("collector-new", replacementAt, replacementAt, Map.of(CELL, hci + 2000)));
        shadowOf(Looper.getMainLooper()).idle(); assertTrue(provider.call("contactWindow", null, query).isEmpty());
        reply.send(0, packet("collector-old", started, replacementAt, Map.of(WIFI, hci - 10)));
        shadowOf(Looper.getMainLooper()).idle(); assertTrue(provider.call("contactWindow", null, query).isEmpty());
        assertEquals("collector-new", provider.call("peek", null, null).getString("collectorSession"));
        provider.call("clear", null, null);
        reply.send(0, packet("collector-new", replacementAt, replacementAt, Map.of(CELL, hci + 2000)));
        shadowOf(Looper.getMainLooper()).idle(); assertTrue(provider.call("contactWindow", null, query).isEmpty());
    }

    private static EvidenceIdentity identity(String contact, String episode, long observed) {
        return new EvidenceIdentity(contact, "visit", "contact-snapshot", episode, EvidenceIdentity.Origin.EXPLORATION,
            Map.of(WIFI, "collector:" + observed));
    }
    private static ContactEvidence contact(long readAt, long observed, long received) {
        SmartEngine.Frame frame = new SmartEngine.Frame(Map.of(WIFI, -55), Set.of(), HCI + 2500, 9, Map.of(WIFI, observed));
        return new ContactEvidence(HCI - 100, HCI, WALL + 2500, "collector-a", readAt, Map.of(WIFI, received), frame,
            identity("contact", "selection", observed), Map.of(), false, 0);
    }
    @Test public void persistedContactAccepts7000ReadButRejects6501DeliveryOrImpossibleMeasurementClocks() throws Exception {
        ContactEvidence boundary = contact(HCI + 7000, HCI + 2500, HCI + 6500);
        assertEquals(6500, ContactEvidence.MAX_DELIVERY_MS); assertEquals(500, ContactEvidence.MAX_PROCESSING_DELAY_MS);
        assertEquals(7000, ContactEvidence.MAX_READ_MS); assertEquals(boundary, boundary.withoutRawDetails());
        Class<?> persistence = Class.forName("io.github.tinelese.nfccardcontrol.hook.LearningPersistence");
        Method write = persistence.getDeclaredMethod("writeContactEvidence", ContactEvidence.class);
        Method read = persistence.getDeclaredMethod("readContactEvidence", JSONObject.class); write.setAccessible(true); read.setAccessible(true);
        JSONObject encoded = (JSONObject)write.invoke(null, boundary); ContactEvidence restored = (ContactEvidence)read.invoke(null, encoded);
        assertEquals(boundary, restored); assertEquals(HCI + 2500, restored.frame().observed().get(WIFI).longValue());
        JSONObject overdue = new JSONObject(encoded.toString()).put("readAt", HCI + 7001);
        InvocationTargetException invalid = assertThrows(InvocationTargetException.class, () -> read.invoke(null, overdue));
        assertTrue(invalid.getCause() instanceof IllegalArgumentException);
        JSONObject lateReceipt = new JSONObject(encoded.toString()); lateReceipt.getJSONObject("received").put(WIFI, HCI + 6501);
        InvocationTargetException late = assertThrows(InvocationTargetException.class, () -> read.invoke(null, lateReceipt));
        assertTrue(late.getCause() instanceof IllegalArgumentException);
        assertThrows(IllegalArgumentException.class, () -> contact(HCI + 7001, HCI + 2500, HCI + 6000));
        assertThrows(IllegalArgumentException.class, () -> contact(HCI + 6500, HCI + 2501, HCI + 6000));
        assertThrows(IllegalArgumentException.class, () -> contact(HCI + 6500, HCI, HCI + 6000));
        assertThrows(IllegalArgumentException.class, () -> contact(HCI + 7000, HCI + 2500, HCI + 6501));
        assertThrows(IllegalArgumentException.class, () -> contact(HCI + 6500, HCI + 2500, HCI + 2499));
    }

    @Test public void laterDeliveryCannotRebindContactEvidenceToAnotherContactSelectionOrHci() {
        ContactEvidence delayed = contact(HCI + 6500, HCI + 2500, HCI + 6000);
        ObservationLedger ledger = new ObservationLedger();
        SmartEngine.Frame original = new SmartEngine.Frame(Map.of(), Set.of(), HCI, 9);
        EvidenceIdentity same = identity("contact", "selection", HCI + 2500);
        assertNotNull(ledger.record("original", "0102030405", original, WALL, false, false, same, Map.of(), delayed, 0));
        for (EvidenceIdentity wrong : List.of(identity("next-contact", "selection", HCI + 2500),
                identity("contact", "new-selection", HCI + 2500)))
            assertThrows(IllegalArgumentException.class,
                () -> ledger.record("other", "0102030405", original, WALL, false, false, wrong, Map.of(), delayed, 0));
        SmartEngine.Frame laterHci = new SmartEngine.Frame(Map.of(), Set.of(), HCI + 1, 9);
        assertThrows(IllegalArgumentException.class,
            () -> ledger.record("later-hci", "0102030405", laterHci, WALL + 1, false, false, same, Map.of(), delayed, 0));
        assertEquals(1, ledger.visits.size());
        assertEquals(3500, ObservationLedger.LOCATION_MAX_DELIVERY_DELAY_MS);
    }

    @Test public void capacityEvictionWithoutAPreHciBaselineReturnsUnknownInsteadOfAnEmptyScene() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(RadioSnapshotHistory.MAX_BYTES, 2);
        history.add(packet(HCI - 100, Map.of(WIFI, HCI - 100)), HCI - 100);
        assertEquals(Set.of(WIFI), history.causalBefore(HCI, HCI).getBundle("signals").keySet());
        history.add(packet(HCI + 100, Map.of()), HCI + 100);
        history.add(packet(HCI + 200, Map.of(BLE, HCI + 150)), HCI + 200);
        assertEquals(2, history.size());
        assertTrue("A lost baseline is unknown, not an authoritative empty pre-HCI scene",
            history.causalBefore(HCI, HCI + 6500).isEmpty());
        assertTrue(history.contactWindow(HCI - 100, HCI, HCI + 2500, HCI + 6500).isEmpty());
        // For a later boundary, the retained post-HCI full snapshots are valid baselines.
        assertFalse(history.causalBefore(HCI + 200, HCI + 6500).isEmpty());
    }

    @Test public void aGenuineRetainedPreHciEmptyBaselineStillClearsMembershipAfterEviction() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(RadioSnapshotHistory.MAX_BYTES, 2);
        history.add(packet(HCI - 100, Map.of(WIFI, HCI - 100)), HCI - 100);
        history.add(packet(HCI - 5, Map.of()), HCI + 4000);
        history.add(packet(HCI + 200, Map.of(BLE, HCI + 100)), HCI + 6200);
        assertEquals(2, history.size());
        Bundle before = history.causalBefore(HCI, HCI + 6999);
        assertTrue(before.getBoolean("causalProjection")); assertTrue(before.getBundle("signals").isEmpty());
        Bundle contact = history.contactWindow(HCI - 100, HCI, HCI + 2500, HCI + 6999);
        assertEquals(Set.of(BLE), contact.getBundle("signals").keySet());
    }

    @Test public void lateCompletePreHciBaselineRestoresProjectionAfterByteBudgetEvictsHistory() {
        Bundle original = packet(HCI - 100, Map.of(WIFI, HCI - 100));
        RadioSnapshotHistory measured = new RadioSnapshotHistory(); measured.add(original, HCI - 100);
        long budget = measured.retainedBytes() + 512;
        RadioSnapshotHistory history = new RadioSnapshotHistory(budget, RadioSnapshotHistory.MAX_SNAPSHOTS);
        history.add(original, HCI - 100);
        Bundle oversized = packet(HCI + 100, Map.of()); oversized.putString("diagnostic", "x".repeat((int)budget));
        history.add(oversized, HCI + 100); assertEquals(0, history.size());
        history.add(packet(HCI + 200, Map.of()), HCI + 200);
        assertTrue(history.causalBefore(HCI, HCI + 6000).isEmpty());
        history.add(packet(HCI - 5, Map.of(WIFI, HCI - 5)), HCI + 6200);
        assertTrue(history.retainedBytes() <= budget);
        Bundle recovered = history.causalBefore(HCI, HCI + 6999);
        assertTrue(recovered.getBoolean("causalProjection")); assertEquals(Set.of(WIFI), recovered.getBundle("signals").keySet());
        assertEquals(HCI + 6200, recovered.getBundle("signalReceivedTimes").getLong(WIFI));
        assertTrue(history.before(HCI + 6500, HCI + 6999).isEmpty());
        assertTrue(history.causalBefore(HCI + 200, HCI + 6999).isEmpty());
    }
}
