package io.github.tinelese.nfccardcontrol;

import android.os.Bundle;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Missing Wi-Fi and failed requests remain diagnosable without moving acquisition boundaries. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class RadioCapture0920Test {
    private static final long HCI = 100000;
    private static final String WIFI = "w:12:34:56:78:90:AB", BLE = "b:12:34:56:78:90:AC";
    private static final List<String> COUNTS = List.of("wifiScanReceived", "wifiScanUsable", "wifiScanEligible",
        "wifiScanOmitted", "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak");
    private static final List<String> TEXT = List.of("wifiRequestReason", "wifiRequestState", "wifiObservationState",
        "wifiRequestError", "wifiError", "wifiConnectionError");

    private static Bundle packet(long at, Map<String,Long> observations) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle();
        observations.forEach((key, sampled) -> {
            signals.putInt(key, -55); times.putLong(key, sampled); ids.putString(key, "collector:" + key + ":" + sampled);
        });
        packet.putString("source", "system"); packet.putString("collectorSession", "capture-0920");
        packet.putBoolean("collectorConnected", true); packet.putLong("collectorStartedAt", HCI - 1000);
        packet.putLong("at", at); packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
        packet.putBundle("signalMeasurements", ids); return packet;
    }
    private static RadioSnapshotHistory history() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 100, Map.of()), HCI - 100); return history;
    }
    private static void diagnostics(Bundle packet, int received, int usable) {
        packet.putString("wifiRequestReason", "active"); packet.putString("wifiRequestState", "rejected");
        packet.putString("wifiObservationState", "observed"); packet.putString("wifiRequestError", "");
        packet.putString("wifiError", "read-diagnostic"); packet.putString("wifiConnectionError", "connection-diagnostic");
        packet.putBoolean("wifiResultsUpdated", true);
        packet.putInt("wifiScanReceived", received); packet.putInt("wifiScanUsable", usable);
        packet.putInt("wifiScanEligible", usable); packet.putInt("wifiScanOmitted", 0);
        packet.putInt("wifiFilteredStale", 0); packet.putInt("wifiFilteredInvalid", 0);
        packet.putInt("wifiFilteredWeak", received - usable);
    }

    @Test public void rejectedRequestAndObservedResultsRemainIndependentWhileSamplesKeepTheirOwnBoundaries() {
        RadioSnapshotHistory history = history();
        Bundle supplied = packet(HCI + 200, Map.of(WIFI, HCI - 10, BLE, HCI + 50));
        diagnostics(supplied, 2, 1); history.add(supplied, HCI + 300);
        Bundle contact = history.contactWindow(HCI - 100, HCI, HCI + 100, HCI + 300);
        assertTrue(contact.getBoolean("contactProjection"));
        for (String key : TEXT) assertEquals(supplied.getString(key), contact.getString(key));
        for (String key : COUNTS) {
            assertTrue(key, contact.containsKey(key)); assertEquals(supplied.getInt(key), contact.getInt(key));
        }
        assertTrue(contact.getBoolean("wifiResultsUpdated"));
        assertEquals(Set.of(WIFI), contact.getBundle("preHci").getBundle("signals").keySet());
        assertEquals(HCI - 10, contact.getBundle("preHci").getBundle("signalTimes").getLong(WIFI));
        assertEquals(Set.of(BLE), contact.getBundle("signals").keySet());
        assertEquals(HCI + 50, contact.getBundle("signalTimes").getLong(BLE));
        assertEquals(HCI + 300, contact.getBundle("signalReceivedTimes").getLong(BLE));
        // Caller and input mutation must not rewrite the frozen supplemental diagnostics.
        contact.putInt("wifiScanReceived", 99); supplied.putString("wifiRequestState", "accepted");
        Bundle repeated = history.contactWindow(HCI - 100, HCI, HCI + 100, HCI + 300);
        assertEquals(2, repeated.getInt("wifiScanReceived"));
        assertEquals("rejected", repeated.getString("wifiRequestState"));
    }

    @Test public void emptyProjectionKeepsRecordedZeroButNeverManufacturesMissingCounters() {
        RadioSnapshotHistory history = history(); Bundle empty = packet(HCI + 100, Map.of());
        diagnostics(empty, 0, 0); empty.putString("wifiObservationState", "empty");
        history.add(empty, HCI + 100);
        Bundle contact = history.contactWindow(HCI - 100, HCI, HCI + 100, HCI + 100);
        assertTrue(contact.getBundle("signals").isEmpty()); assertTrue(contact.getBundle("preHci").getBundle("signals").isEmpty());
        assertEquals("empty", contact.getString("wifiObservationState"));
        assertTrue(contact.containsKey("wifiScanReceived")); assertEquals(0, contact.getInt("wifiScanReceived"));
        RadioSnapshotHistory legacy = history(); legacy.add(packet(HCI + 100, Map.of()), HCI + 100);
        Bundle unknown = legacy.contactWindow(HCI - 100, HCI, HCI + 100, HCI + 100);
        assertTrue(unknown.getBoolean("contactProjection"));
        for (String key : COUNTS) assertFalse(key, unknown.containsKey(key));
        for (String key : TEXT) assertFalse(key, unknown.containsKey(key));
        assertFalse(unknown.containsKey("wifiResultsUpdated"));
    }

    @Test public void deliveryAfter6500CannotOverwriteDiagnosticsDuringTheProcessingAllowance() {
        RadioSnapshotHistory history = history(); Bundle accepted = packet(HCI + 100, Map.of(WIFI, HCI - 10));
        diagnostics(accepted, 1, 1); history.add(accepted, HCI + 6200);
        Bundle late = packet(HCI + 200, Map.of(BLE, HCI + 50)); diagnostics(late, 0, 0);
        late.putString("wifiRequestState", "accepted"); late.putString("wifiObservationState", "empty");
        history.add(late, HCI + 6501);
        Bundle contact = history.contactWindow(HCI - 100, HCI, HCI + 100, HCI + 7000);
        assertEquals("rejected", contact.getString("wifiRequestState"));
        assertEquals("observed", contact.getString("wifiObservationState"));
        assertEquals(1, contact.getInt("wifiScanReceived")); assertEquals(HCI + 6200, contact.getLong("receivedAt"));
        assertEquals(Set.of(WIFI), contact.getBundle("preHci").getBundle("signals").keySet());
        assertTrue(contact.getBundle("signals").isEmpty());
        assertTrue(history.contactWindow(HCI - 100, HCI, HCI + 100, HCI + 7001).isEmpty());
    }

    @Test public void malformedDiagnosticTypesStayUnknownWithoutDiscardingValidMeasurements() {
        RadioSnapshotHistory history = history(); Bundle supplied = packet(HCI + 100, Map.of(BLE, HCI + 50));
        for (String key : COUNTS) supplied.putString(key, "0");
        for (String key : TEXT) supplied.putInt(key, 0);
        supplied.putString("wifiResultsUpdated", "true"); history.add(supplied, HCI + 100);
        Bundle contact = history.contactWindow(HCI - 100, HCI, HCI + 100, HCI + 100);
        assertEquals(Set.of(BLE), contact.getBundle("signals").keySet());
        for (String key : COUNTS) assertFalse(key, contact.containsKey(key));
        for (String key : TEXT) assertFalse(key, contact.containsKey(key));
        assertFalse(contact.containsKey("wifiResultsUpdated"));
    }
}
