package io.github.tinelese.nfccardcontrol;

import android.location.Location;
import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.ContactEvidence;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class RadioCausal099Test {
    private static final long HCI = 100000;
    private static final String WIFI = "w:12:34:56:78:90:AB", BLE = "b:12:34:56:78:90:AC";
    private static Bundle packet(long at, Map<String,Long> observed) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle();
        Bundle sampled = new Bundle(), details = new Bundle(), aliases = new Bundle();
        observed.forEach((key, time) -> {
            String id = "collector:sample:" + key + ":" + time;
            signals.putInt(key, -55); times.putLong(key, time); ids.putString(key, id);
            if (key.startsWith("w:") || key.startsWith("b:")) sampled.putBoolean(key, true);
            Bundle row = RawEnvironmentDetails.create(time, id);
            RawEnvironmentDetails.put(row, "source", "original"); details.putBundle(key, row);
            if (key.startsWith("w:")) aliases.putString(key, "Network");
        });
        packet.putLong("at", at); packet.putLong("capturedAt", at); packet.putString("source", "system");
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
        packet.putBundle("signalMeasurements", ids); packet.putBundle("sampledSignals", sampled);
        packet.putBundle("signalDetails", details); packet.putBundle("wifiAliases", aliases);
        return packet;
    }
    @Test public void offBoundarySurvivesPruningForImmediateAndCausalRows() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        long reset = HCI - 20000;
        Bundle off = packet(reset, Map.of());
        for (String field : java.util.List.of("wifiEnabled", "bluetoothEnabled", "locationEnabled"))
            off.putBoolean(field, false);
        history.add(off, reset);
        history.add(packet(reset + 10, Map.of()), reset + 10);
        String fresh = "w:12:34:56:78:90:AD", cell = "t:cell", classic = "c:headset";
        Bundle cached = packet(HCI - 1, Map.of(WIFI, reset - 1, BLE, reset, classic, reset - 1,
                cell, reset - 1, fresh, reset + 1));
        Location location = new Location("passive");
        location.setElapsedRealtimeNanos(reset * 1000000);
        cached.putParcelable("location", location);
        Bundle aliases = new Bundle(); aliases.putString("old", BLE); cached.putBundle("bleAliases", aliases);
        history.add(cached, HCI - 1);
        assertEquals(2, history.size());
        for (Bundle result : java.util.List.of(history.before(HCI, HCI), history.causalBefore(HCI, HCI))) {
            for (String field : java.util.List.of("signals", "signalTimes", "signalMeasurements", "signalDetails"))
                assertEquals(field, java.util.Set.of(cell, fresh), result.getBundle(field).keySet());
            assertFalse(result.containsKey("location"));
            assertTrue(result.getBundle("bleAliases").isEmpty());
        }
    }

    @Test public void prunedEmptyScanRetainsConnectionAndGenuinelyNewMeasurements() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        long reset = HCI - 20000;
        Bundle empty = packet(reset, Map.of());
        empty.putLong("wifiScanCompletedAt", reset);
        empty.putString("wifiObservationState", "empty"); empty.putInt("wifiScanUsable", 0);
        history.add(empty, reset);
        history.add(packet(reset + 10, Map.of()), reset + 10);
        String connected = "w:12:34:56:78:90:AD", fresh = "w:12:34:56:78:90:AE";
        Bundle cached = packet(HCI - 1, Map.of(WIFI, reset, connected, reset - 1, BLE, reset - 1, fresh, reset + 1));
        cached.getBundle("sampledSignals").remove(connected);
        history.add(cached, HCI - 1);
        for (Bundle result : java.util.List.of(history.before(HCI, HCI), history.causalBefore(HCI, HCI))) {
            assertEquals(java.util.Set.of(connected, BLE, fresh), result.getBundle("signals").keySet());
            assertFalse(result.getBundle("sampledSignals").getBoolean(connected));
        }
    }

    @Test public void delayedDeliveryUsesOnlyNativePreHciTimesAndPreservesRealReceipt() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 20, Map.of()), HCI - 20);
        history.add(packet(HCI + 100, Map.of(WIFI, HCI - 5, BLE, HCI + 1)), HCI + 120);
        Bundle causal = history.causalBefore(HCI, HCI + 3000);
        assertEquals(java.util.Set.of(WIFI), causal.getBundle("signals").keySet());
        assertEquals(HCI - 5, causal.getBundle("signalTimes").getLong(WIFI));
        assertEquals(HCI + 100, causal.getLong("at")); assertEquals(HCI + 120, causal.getLong("receivedAt"));
        assertEquals(HCI + 120, causal.getBundle("signalReceivedTimes").getLong(WIFI));
        assertEquals(HCI, causal.getLong("causalCutoff")); assertEquals(HCI + 3000, causal.getLong("causalReadAt"));
        assertTrue(causal.getBoolean("causalProjection"));
        assertTrue(history.before(HCI, HCI + 3000).getBundle("signals").isEmpty());
        Bundle detail = causal.getBundle("signalDetails").getBundle(WIFI);
        assertTrue(RawEnvironmentDetails.matches(detail, HCI - 5, causal.getBundle("signalMeasurements").getString(WIFI)));
        assertEquals("Network", causal.getBundle("wifiAliases").getString(WIFI));
    }
    @Test public void turningOffEachRadioInvalidatesOnlyItsEarlierCoverage() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Bundle first = packet(HCI - 20, Map.of());
        Bundle completed = new Bundle();
        completed.putLong("w:", HCI - 21); completed.putLong("b:", HCI - 21);
        first.putBundle("completeScans", completed); history.add(first, HCI - 20);
        Bundle off = packet(HCI - 10, Map.of()); off.putBoolean("wifiEnabled", false);
        history.add(off, HCI - 10);
        Bundle atOff = history.causalBefore(HCI, HCI).getBundle("completeScans");
        assertFalse(atOff.containsKey("w:"));
        assertEquals(HCI - 21, atOff.getLong("b:"));
        Bundle restart = packet(HCI + 5, Map.of()); restart.putBoolean("wifiEnabled", true);
        restart.putBoolean("bluetoothEnabled", false);
        completed.putLong("w:", HCI + 4);
        restart.putBundle("completeScans", completed); history.add(restart, HCI + 5);
        Bundle after = history.causalBefore(HCI + 5, HCI + 5).getBundle("completeScans");
        assertEquals(HCI + 4, after.getLong("w:")); assertFalse(after.containsKey("b:"));
    }

    @Test public void aliasesFollowOnlyRetainedDevicesAndTheirLatestReport() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        String other = "b:other";
        Bundle first = packet(HCI - 10, Map.of(BLE, HCI - 10));
        Bundle old = new Bundle(); old.putString("old", BLE); first.putBundle("bleAliases", old);
        history.add(first, HCI - 10);
        Bundle second = packet(HCI + 10, Map.of(BLE, HCI - 1, other, HCI + 1));
        Bundle aliases = new Bundle(); aliases.putString("one", BLE); aliases.putString("two", BLE);
        aliases.putString("late", other); aliases.putString("missing", "b:missing"); second.putBundle("bleAliases", aliases);
        history.add(second, HCI + 10);
        Bundle projected = history.causalBefore(HCI, HCI + 20).getBundle("bleAliases");
        assertEquals(java.util.Set.of("one", "two"), projected.keySet());
        assertEquals(BLE, projected.getString("one")); assertEquals(BLE, projected.getString("two"));
    }
    @Test public void postHciReplacementCannotEraseTheOlderPreHciMeasurement() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 10, Map.of(WIFI, HCI - 10)), HCI - 10);
        history.add(packet(HCI + 30, Map.of(WIFI, HCI + 20)), HCI + 30);
        Bundle result = history.causalBefore(HCI, HCI + 3000);
        assertEquals(HCI - 10, result.getBundle("signalTimes").getLong(WIFI));
        assertEquals(HCI - 10, result.getBundle("signalReceivedTimes").getLong(WIFI));
    }
    @Test public void nativeSampleNewerThanTheCollectionStartHeaderRemainsEligibleBeforeHci() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 100, Map.of(WIFI, HCI - 5)), HCI + 10);
        Bundle result = history.causalBefore(HCI, HCI + 20);
        assertEquals(HCI - 5, result.getBundle("signalTimes").getLong(WIFI));
        assertEquals(HCI - 100, result.getLong("at"));
        assertEquals(HCI + 10, result.getBundle("signalReceivedTimes").getLong(WIFI));
    }
    @Test public void preHciFullEmptyPacketSupersedesAnEarlierNonemptyPacketEvenWhenLate() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 20, Map.of(WIFI, HCI - 20)), HCI - 20);
        Bundle empty = packet(HCI - 5, Map.of()); empty.putBoolean("wifiEnabled", false);
        history.add(empty, HCI + 50);
        Bundle result = history.causalBefore(HCI, HCI + 100);
        assertTrue(result.getBundle("signals").isEmpty());
        assertFalse(result.getBoolean("wifiEnabled")); assertEquals(HCI + 50, result.getLong("receivedAt"));
    }
    @Test public void oldNativeMeasurementsCannotCrossTheirOwnRadioOffBoundary() {
        String connected = "c:12:34:56:78:90:AF", cell = "t:cell";
        for (String disabled : java.util.List.of("wifiEnabled", "bluetoothEnabled")) {
            RadioSnapshotHistory history = new RadioSnapshotHistory();
            Bundle off = packet(HCI - 10, Map.of()); off.putBoolean(disabled, false);
            history.add(off, HCI - 10);
            history.add(packet(HCI + 5, Map.of(WIFI, HCI - 20, BLE, HCI - 10, connected, HCI - 20, cell, HCI - 20)), HCI + 5);
            java.util.Set<String> expected = disabled.equals("wifiEnabled") ? java.util.Set.of(BLE, connected, cell)
                    : java.util.Set.of(WIFI, cell);
            assertEquals(expected, history.causalBefore(HCI, HCI + 6).getBundle("signals").keySet());
            history.add(packet(HCI + 7, Map.of(WIFI, HCI - 1, BLE, HCI - 1, connected, HCI - 1)), HCI + 7);
            assertEquals(java.util.Set.of(WIFI, BLE, connected, cell),
                    history.causalBefore(HCI, HCI + 8).getBundle("signals").keySet());
        }
    }

    @Test public void completeScanAbsenceBlocksAnOldRowFromResurfacingInALaterCachedPacket() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 20, Map.of(WIFI, HCI - 20)), HCI - 20);
        Bundle empty = packet(HCI + 10, Map.of()), complete = new Bundle(); complete.putLong("w:", HCI - 5);
        empty.putBundle("completeScans", complete); history.add(empty, HCI + 10);
        history.add(packet(HCI + 20, Map.of(WIFI, HCI - 20)), HCI + 20);
        assertTrue(history.causalBefore(HCI, HCI + 30).getBundle("signals").isEmpty());
        history.add(packet(HCI + 40, Map.of(WIFI, HCI - 1)), HCI + 40);
        assertEquals(HCI - 1, history.causalBefore(HCI, HCI + 50).getBundle("signalTimes").getLong(WIFI));
    }
    @Test public void successfulEmptyWifiScanInvalidatesOldSamplesAndPreservesConnectedContext() {
        String connected = "w:12:34:56:78:90:AD";
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 20, Map.of(WIFI, HCI - 20)), HCI - 20);
        Bundle empty = packet(HCI - 5, Map.of(connected, HCI - 5));
        empty.getBundle("sampledSignals").clear();
        empty.getBundle("signalMeasurements").putString(connected, "collector:connection:1");
        empty.putString("wifiObservationState", "empty"); empty.putInt("wifiScanUsable", 0);
        empty.putLong("wifiScanCompletedAt", HCI - 5); history.add(empty, HCI + 10);
        Bundle stale = packet(HCI + 30, Map.of(WIFI, HCI - 20)); history.add(stale, HCI + 30);
        Bundle result = history.causalBefore(HCI, HCI + 100);
        assertEquals(java.util.Set.of(connected), result.getBundle("signals").keySet());
        assertFalse(result.getBundle("sampledSignals").getBoolean(connected));
        assertEquals("collector:connection:1", result.getBundle("signalMeasurements").getString(connected));
        assertFalse(result.getBundle("signalDetails").containsKey(connected));
    }
    @Test public void unchangedMeasurementRetainsFirstReceiptAcrossFreshEnvelopeResends() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI + 10, Map.of(WIFI, HCI - 10)), HCI + 10);
        history.add(packet(HCI + 200, Map.of(WIFI, HCI - 10, BLE, HCI - 1)), HCI + 200);
        Bundle result = history.causalBefore(HCI, HCI + 300);
        assertEquals(HCI + 10, result.getBundle("signalReceivedTimes").getLong(WIFI));
        assertEquals(HCI + 200, result.getBundle("signalReceivedTimes").getLong(BLE));
    }
    @Test public void unknownIdentityFutureTimestampAndMismatchedDetailsDoNotBecomeAcquisitions() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Bundle invalid = packet(HCI + 10, Map.of(WIFI, HCI - 10, BLE, HCI - 1, "t:cell", HCI - 1));
        invalid.getBundle("signalMeasurements").putString(BLE, "");
        invalid.getBundle("signalTimes").putLong("t:cell", HCI + 100);
        invalid.getBundle("signalDetails").getBundle(WIFI).putLong("sampledElapsed", HCI - 100);
        history.add(invalid, HCI + 10);
        Bundle result = history.causalBefore(HCI, HCI + 20);
        assertEquals(java.util.Set.of(WIFI), result.getBundle("signals").keySet());
        assertTrue(result.getBundle("signalDetails").isEmpty());
    }
    @Test public void clearBoundaryCannotBeCrossedByAPostClearPacketWithAnOldNativeClock() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI - 10, Map.of(WIFI, HCI - 10)), HCI - 10);
        history.clear(HCI + 1);
        history.add(packet(HCI + 20, Map.of(WIFI, HCI - 10)), HCI + 20);
        assertTrue(history.causalBefore(HCI, HCI + 100).isEmpty());
        assertFalse(history.causalBefore(HCI + 20, HCI + 100).isEmpty());
    }
    @Test public void lateQueryAndFutureCutoffAreRejectedWithoutExtendingHistory() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(HCI, Map.of(WIFI, HCI)), HCI);
        assertTrue(history.causalBefore(HCI, HCI + ContactEvidence.MAX_READ_MS + 1).isEmpty());
        assertTrue(history.causalBefore(HCI + 1, HCI).isEmpty());
    }
    @Test public void locationKeepsItsOwnAcquisitionClockAcrossAPostHciReplacement() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Bundle earlier = packet(HCI - 20, Map.of(WIFI, HCI - 20));
        Location location = new Location("passive"); location.setElapsedRealtimeNanos((HCI - 30) * 1000000);
        location.setLatitude(12); location.setLongitude(34); location.setAccuracy(30); earlier.putParcelable("location", location);
        history.add(earlier, HCI - 20);
        Bundle newer = packet(HCI + 20, Map.of(WIFI, HCI + 10));
        Location after = new Location(location); after.setElapsedRealtimeNanos((HCI + 10) * 1000000); newer.putParcelable("location", after);
        history.add(newer, HCI + 20);
        Location result = history.causalBefore(HCI, HCI + 30).getParcelable("location", Location.class);
        assertNotNull(result); assertEquals(location.getElapsedRealtimeNanos(), result.getElapsedRealtimeNanos());
        assertEquals(HCI - 20, history.causalBefore(HCI, HCI + 30).getLong("locationReceivedAt"));
    }

    @Test public void locationOffRejectsOldFixButKeepsEarlierHistoryAndNewFix() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Location fix = new Location("passive"); fix.setElapsedRealtimeNanos((HCI - 30) * 1000000);
        fix.setLatitude(12); fix.setLongitude(34); fix.setAccuracy(30);
        Bundle earlier = packet(HCI - 20, Map.of(WIFI, HCI - 20));
        earlier.putParcelable("location", fix); history.add(earlier, HCI - 20);
        Bundle off = packet(HCI - 10, Map.of(WIFI, HCI - 20));
        off.putBoolean("locationEnabled", false); history.add(off, HCI - 10);
        Bundle late = packet(HCI + 10, Map.of(WIFI, HCI - 20));
        late.putBoolean("locationEnabled", true); late.putParcelable("location", new Location(fix));
        history.add(late, HCI + 10);
        Bundle beforeOff = history.causalBefore(HCI - 15, HCI + 20);
        assertNotNull(beforeOff.getParcelable("location", Location.class));
        Bundle afterOff = history.causalBefore(HCI, HCI + 20);
        assertFalse(afterOff.containsKey("location")); assertFalse(afterOff.containsKey("locationReceivedAt"));
        assertEquals(java.util.Set.of(WIFI), afterOff.getBundle("signals").keySet());
        fix.setElapsedRealtimeNanos((HCI - 1) * 1000000);
        Bundle fresh = packet(HCI + 21, Map.of()); fresh.putParcelable("location", new Location(fix));
        history.add(fresh, HCI + 21);
        assertEquals(fix.getElapsedRealtimeNanos(), history.causalBefore(HCI, HCI + 30)
                .getParcelable("location", Location.class).getElapsedRealtimeNanos());
    }
    @Test public void identicalLocationKeepsFirstReceiptAcrossDifferentEnvelopeResends() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Location location = new Location("passive"); location.setElapsedRealtimeNanos((HCI - 30) * 1000000);
        location.setLatitude(12); location.setLongitude(34); location.setAccuracy(30);
        Bundle first = packet(HCI - 20, Map.of()); first.putParcelable("location", location); history.add(first, HCI + 10);
        Bundle fullResend = packet(HCI - 10, Map.of()); fullResend.putParcelable("location", new Location(location));
        history.add(fullResend, HCI + 20);
        Bundle lateResend = packet(HCI + 100, Map.of()); lateResend.putParcelable("location", new Location(location));
        history.add(lateResend, HCI + 100);
        Bundle result = history.causalBefore(HCI, HCI + 200);
        assertEquals(HCI + 10, result.getLong("locationReceivedAt"));
        assertEquals(HCI + 100, result.getLong("receivedAt"));
    }
    @Test public void changedLocationIdentityCannotBorrowTheEarlierReceipt() {
        for (String field : java.util.List.of("provider", "timestamp", "latitude", "longitude", "accuracy", "accuracy-presence", "mock")) {
            RadioSnapshotHistory history = new RadioSnapshotHistory();
            Location initial = new Location("passive"); initial.setElapsedRealtimeNanos((HCI - 30) * 1000000);
            initial.setLatitude(12); initial.setLongitude(34); initial.setAccuracy(30);
            Bundle first = packet(HCI - 20, Map.of()); first.putParcelable("location", initial); history.add(first, HCI + 10);
            Location replacement = new Location(initial);
            switch (field) {
                case "provider" -> replacement.setProvider("network");
                case "timestamp" -> replacement.setElapsedRealtimeNanos((HCI - 20) * 1000000);
                case "latitude" -> replacement.setLatitude(13);
                case "longitude" -> replacement.setLongitude(35);
                case "accuracy" -> replacement.setAccuracy(31);
                case "accuracy-presence" -> replacement.removeAccuracy();
                case "mock" -> replacement.setMock(true);
            }
            Bundle second = packet(HCI + 20, Map.of()); second.putParcelable("location", replacement); history.add(second, HCI + 20);
            assertEquals(field, HCI + 20, history.causalBefore(HCI, HCI + 100).getLong("locationReceivedAt"));
        }
    }
    @Test public void aFullSnapshotWithoutLocationClearsItsReceiptToo() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Location location = new Location("passive"); location.setElapsedRealtimeNanos((HCI - 30) * 1000000);
        location.setLatitude(12); location.setLongitude(34); location.setAccuracy(30);
        Bundle first = packet(HCI - 20, Map.of()); first.putParcelable("location", location); history.add(first, HCI - 20);
        Bundle empty = packet(HCI - 10, Map.of()); empty.putLong("locationReceivedAt", HCI - 20); history.add(empty, HCI + 20);
        Bundle result = history.causalBefore(HCI, HCI + 100);
        assertFalse(result.containsKey("location")); assertFalse(result.containsKey("locationReceivedAt"));
    }
    private static Bundle aliasHistory(long newest) {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        for (int i=0;i<2;i++) {
            long at = i == 0 ? HCI-10 : HCI+10;
            String target = "b:ibeacon:" + i;
            Bundle sample = packet(at, Map.of(target, i == 0 ? HCI-10 : newest));
            Bundle aliases = new Bundle(); aliases.putString(BLE, target);
            sample.putBundle("bleAliases", aliases); history.add(sample, at);
        }
        return history.causalBefore(HCI,HCI+10);
    }
    @Test public void rotatedAddressFollowsNewestEligibleBeaconRegardlessOfPacketOrder() {
        assertEquals("b:ibeacon:1", aliasHistory(HCI-1).getBundle("bleAliases").getString(BLE));
        assertEquals("b:ibeacon:0", aliasHistory(HCI-20).getBundle("bleAliases").getString(BLE));
        assertEquals("b:ibeacon:0", aliasHistory(HCI+1).getBundle("bleAliases").getString(BLE));
    }
    @Test public void equalTimeConflictingAliasesDoNotGuessOrDropTheBeacons() {
        Bundle result = aliasHistory(HCI-10);
        assertEquals(2, result.getBundle("signals").size());
        assertFalse(result.getBundle("bleAliases").containsKey(BLE));
    }
    @Test public void equalAcquisitionPreservesNewestExtrasAndNeverSharesMutableLocation() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Location fix = new Location("passive"); fix.setLatitude(12); fix.setLongitude(34);
        fix.setElapsedRealtimeNanos((HCI-20)*1000000L);
        for(int i=0;i<2;i++) {
            Bundle extras = new Bundle(); extras.putInt("value", i); fix.setExtras(extras);
            Bundle row = packet(HCI-10+i, Map.of()); row.putParcelable("location",fix);
            history.add(row,HCI-10+i);
        }
        fix.getExtras().putInt("value", 3); fix.setLatitude(50);
        for (int i=0;i<2;i++) {
            Bundle packet = history.causalBefore(HCI,HCI);
            Location result = packet.getParcelable("location",Location.class);
            assertEquals(12,result.getLatitude(),0); assertEquals(1,result.getExtras().getInt("value"));
            assertEquals(HCI-10,packet.getLong("locationReceivedAt"));
            result.getExtras().clear(); result.setLatitude(16);
        }
    }
}
