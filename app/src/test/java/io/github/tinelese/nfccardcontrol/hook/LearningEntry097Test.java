package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class LearningEntry097Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A", "first", true, ""));
    private static Bundle entry(String record, String key, Map<String,String> raw, Long observed, boolean measured) {
        ObservationLedger ledger = new ObservationLedger(); Map<String,Integer> signal = Map.of(key, -55);
        var identity = new EvidenceIdentity(record, record, record, "", EvidenceIdentity.Origin.PASSIVE,
            measured ? Map.of(key, record + ":measurement") : Map.of());
        var frame = new SmartEngine.Frame(signal, Set.of(), 1000, 9, observed == null ? Map.of() : Map.of(key, observed));
        var visit = ledger.record(record, "A", frame, WALL, false, false, identity, Map.of(key, raw));
        var state = new LearningBrowserModel.State(ledger, new SmartEngine(), new DailyLearning(), CARDS, WALL);
        Bundle shown = LearningBrowserModel.record(state, LearningBrowserModel.observationId(visit));
        ArrayList<Bundle> clues = shown.getParcelableArrayList("clues");
        ArrayList<Bundle> entries = clues.get(0).getParcelableArrayList("entries"); return entries.get(0);
    }
    private static String field(Bundle entry, String label) {
        ArrayList<Bundle> fields = entry.getParcelableArrayList("fields");
        return fields.stream().filter(value -> label.equals(value.getString("label")))
            .map(value -> value.getString("value")).findFirst().orElseThrow();
    }
    private static Map<String,String> cell(String type, String subscription) {
        Map<String,String> fields = new HashMap<>();
        fields.put("networkType", type); fields.put("mcc", "460"); fields.put("mnc", "01");
        fields.put("tac", "00432"); fields.put("cellId", "00012345");
        if (!subscription.isEmpty()) fields.put("subscriptionId", subscription);
        return fields;
    }

    @Test public void wifiUsesBssidForIdentityAndPreservesSsidOnlyAsAVisualGroup() {
        Map<String,String> first = Map.of("ssid", " Office ", "bssid", "12:ab:34:cd:56:ef");
        Bundle one = entry("one", "w:internal-one", first, 900L, true);
        Bundle same = entry("two", "w:internal-two", Map.of("ssid", "Renamed", "bssid", "12:AB:34:CD:56:EF"), 900L, true);
        Bundle other = entry("three", "w:internal-three", Map.of("ssid", " Office ", "bssid", "12:AB:34:CD:56:F0"), 900L, true);
        assertEquals("w:12:AB:34:CD:56:EF", one.getString("identity")); assertEquals(one.getString("identity"), same.getString("identity"));
        assertNotEquals(one.getString("identity"), other.getString("identity")); assertEquals(" Office ", one.getString("groupTitle"));
        assertEquals("12:AB:34:CD:56:EF", one.getString("displayTitle"));
        assertEquals("12:ab:34:cd:56:ef", field(one, "BSSID")); assertEquals(" Office ", field(one, "SSID"));
        assertFalse(one.containsKey("rawDetails")); assertFalse(one.containsKey("raw"));
    }

    @Test public void missingOrInvalidDeviceIdentityIsEmptyAndEachEntryKeepsItsOwnFallbackId() {
        Bundle one = entry("one", "w:opaque", Map.of("ssid", "Shared"), 900L, true);
        Bundle another = entry("two", "w:opaque", Map.of("ssid", "Shared"), 900L, true);
        Bundle placeholder = entry("three", "w:other", Map.of("ssid", "Shared", "bssid", "02:00:00:00:00:00"), 900L, true);
        assertEquals("", one.getString("identity")); assertEquals("", placeholder.getString("identity"));
        assertFalse(one.getString("id", "").isEmpty()); assertNotEquals(one.getString("id"), another.getString("id"));
        assertFalse(one.getString("id").contains("opaque"));
    }

    @Test public void bluetoothConnectionAdvertisementAndFullBeaconIdentityRemainSeparate() {
        String address = "C0:FF:EE:00:12:34";
        Bundle ad = entry("ad", "b:one", Map.of("address", address, "source", "advertisement"), 900L, true);
        Bundle connected = entry("connected", "c:one", Map.of("address", address, "source", "connection"), 900L, true);
        assertNotEquals(ad.getString("identity"), connected.getString("identity"));
        String uuid = "00112233-4455-6677-8899-aabbccddeeff";
        Map<String,String> beacon = new HashMap<>(Map.of("beaconUuid", uuid, "major", "1", "minor", "2", "address", address));
        Bundle first = entry("beacon1", "b:beacon1", beacon, 900L, true);
        beacon.put("address", "C0:FF:EE:00:12:35");
        Bundle rotated = entry("beacon2", "b:beacon2", beacon, 900L, true);
        assertEquals(first.getString("identity"), rotated.getString("identity"));
        beacon.put("minor", "3"); Bundle other = entry("beacon3", "b:beacon3", beacon, 900L, true);
        assertNotEquals(first.getString("identity"), other.getString("identity"));
        Bundle serviceOnly = entry("service", "b:service", Map.of("uuid", uuid), 900L, true);
        assertEquals("", serviceOnly.getString("identity"));
        assertEquals("", entry("contradiction", "b:other", Map.of("address", address, "source", "connection"), 900L, true).getString("identity"));
    }

    @Test public void physicalCellIdentityIncludesTechnologyPlmnAreaAndCellWhileKeepingSubscriptionFields() {
        Bundle first = entry("lte1", "t:first", cell("LTE", "1"), 900L, true);
        Bundle sim2 = entry("lte2", "t:second", cell("LTE", "2"), 900L, true);
        Bundle nr = entry("nr1", "t:third", cell("NR", "1"), 900L, true);
        Map<String,String> otherArea = cell("LTE", "1"); otherArea.put("tac", "433");
        Bundle away = entry("away", "t:away", otherArea, 900L, true);
        assertEquals("cell:LTE:460:01:432:12345", first.getString("identity"));
        assertEquals(first.getString("identity"), sim2.getString("identity"));
        for (Bundle other : List.of(nr, away)) assertNotEquals(first.getString("identity"), other.getString("identity"));
        assertEquals(first.getString("identity"), entry("unknown-sub", "t:unknown", cell("LTE", ""), 900L, true).getString("identity"));
        Map<String,String> noRat = cell("LTE", "1"); noRat.remove("networkType");
        assertEquals("", entry("unknown-rat", "t:no-rat", noRat, 900L, true).getString("identity"));
        assertEquals("00012345", field(first, "小区编号")); assertEquals("00432", field(first, "跟踪区域码"));
        assertEquals("1", field(first, "订阅编号"));
    }

    @Test public void restoredCellDetailsAreGroupedOnlyWithinTheirOwnTechnologyRange() {
        String[] types = {"NR", "LTE", "WCDMA", "TD-SCDMA", "GSM"};
        long[] maxima = {(1L << 36) - 1, (1L << 28) - 1, (1L << 28) - 1, (1L << 28) - 1, 65535};
        for (int i = 0; i < types.length; i++) {
            var fields = cell(types[i], "1");
            fields.put("lac", "432");
            for (long id : new long[]{Integer.MAX_VALUE, maxima[i], maxima[i] + 1}) {
                fields.put("cellId", Long.toString(id));
                Bundle row = entry("record", "t:key", fields, 900L, true);
                String expected = id <= maxima[i] ? "cell:" + types[i] + ":460:01:432:" + id : "";
                assertEquals(expected, row.getString("identity"));
                assertEquals(Long.toString(id), field(row, "小区编号"));
            }
        }
    }

    @Test public void sampledWallRequiresAnActualFeatureClockAndAcquisitionIdentity() {
        Map<String,String> raw = Map.of("bssid", "12:AB:34:CD:56:EF");
        assertEquals(WALL - 100, entry("known", "w:one", raw, 900L, true).getLong("sampledWall"));
        assertEquals(-1, entry("absent", "w:one", raw, null, true).getLong("sampledWall"));
        assertEquals(-1, entry("future", "w:one", raw, 1001L, true).getLong("sampledWall"));
        assertEquals(-1, entry("unknown-acquisition", "w:one", raw, 900L, false).getLong("sampledWall"));
    }

    @Test public void historicalTimesFollowTheCurrentTimezoneAcrossConsecutiveDetailReads() {
        TimeZone saved = TimeZone.getDefault();
        try {
            for (String zone : List.of("UTC", "Asia/Shanghai", "America/St_Johns", "UTC")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                var format = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.CHINA);
                Bundle row = entry("clock", "w:one", Map.of("bssid", "12:AB:34:CD:56:EF"), 900L, true);
                assertEquals(format.format(new Date(WALL)), field(row, "原记录时间"));
                assertEquals(format.format(new Date(WALL - 100)), field(row, "单项采样时间"));
            }
        } finally { TimeZone.setDefault(saved); }
    }

    @Test public void placeholderBeaconIdsCannotMergeArchivedAdvertisementsFromDifferentDevices() {
        for (String digit : List.of("0", "F")) {
            String uuid = String.join("-", digit.repeat(8), digit.repeat(4), digit.repeat(4), digit.repeat(4), digit.repeat(12));
            for (Map<String,String> raw : List.of(Map.of("beaconUuid", uuid, "major", "1", "minor", "2"),
                    Map.of("namespace", digit.repeat(20), "instance", digit.repeat(12)))) {
                Map<String,String> fields = new HashMap<>(raw);
                assertEquals("", entry("missing", "b:a", fields, 900L, true).getString("identity"));
                for (String address : List.of("C0:FF:EE:00:12:34", "C0:FF:EE:00:12:35")) {
                    fields.put("address", address);
                    assertEquals("bluetooth:advertisement:mac:" + address,
                        entry("record", "b:a", fields, 900L, true).getString("identity"));
                }
            }
        }
        Map<String,String> partialZero = Map.of("namespace", "0".repeat(20), "instance", "0".repeat(11) + "1");
        assertTrue(entry("valid", "b:a", partialZero, 900L, true).getString("identity").contains(":eddystone:"));
    }

    @Test public void archivedConnectionUsesItsAddressEvenIfOldAdvertisementFieldsArePresent() {
        Map<String,String> fields = Map.of("source", "connection", "address", "C0:FF:EE:00:12:34",
            "beaconUuid", "00112233-4455-6677-8899-aabbccddeeff", "major", "1", "minor", "2");
        assertEquals("bluetooth:connection:mac:C0:FF:EE:00:12:34",
            entry("record", "c:a", fields, 900L, true).getString("identity"));
    }
}
