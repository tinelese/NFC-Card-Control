package io.github.tinelese.nfccardcontrol;

import static org.junit.Assert.*;

import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Display merging cannot manufacture identity or replace archived raw values. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningClueRows097Test {
    static Bundle field(String label, String value) {
        Bundle field = new Bundle();
        field.putString("label", label); field.putString("value", value);
        return field;
    }

    static Bundle entry(String id, String identity, long sampledWall, String title, Bundle... fields) {
        Bundle entry = new Bundle();
        entry.putString("id", id); entry.putString("identity", identity);
        entry.putLong("sampledWall", sampledWall); entry.putString("displayTitle", title);
        entry.putString("groupTitle", "NorthGate-WiFi");
        entry.putParcelableArrayList("fields", new ArrayList<>(List.of(fields)));
        return entry;
    }

    static Bundle clue(String kind, Bundle... entries) {
        Bundle clue = new Bundle();
        clue.putString("id", kind); clue.putString("kind", kind);
        clue.putInt("count", entries.length);
        clue.putParcelableArrayList("entries", new ArrayList<>(List.of(entries)));
        return clue;
    }

    @Test public void countsMatchExpandedRowsForAnonymousDuplicatesAndRepeatedDevicePhases() {
        Bundle named = entry("x", "radio:1", 3, "same");
        Bundle older = new Bundle(named); older.putString("phase", "preHci");
        Bundle anonymous = entry("x", "  ", 4, "same");
        Bundle noId = entry("", "", 1, "");
        for (String kind : List.of("wifi", "bluetooth", "cell", "location", "reader", "legacy")) {
            Bundle clue = clue(kind, named, anonymous, noId, older, anonymous, noId);
            clue.putInt("count", 50);
            assertEquals(kind, LearningClueRows.rows(clue).size(), LearningClueRows.count(clue));
            assertEquals(0, LearningClueRows.count(clue(kind)));
        }
    }

    @Test public void sameMacKeepsLatestObservationWithoutMergingOtherAccessPointsOnSameSsid() {
        String a = "32:84:6A:91:0F:C2", b = "32:84:6A:91:0F:C3";
        Bundle old = entry("old", "wifi:" + a, 100, a, field("SSID", "NorthGate-WiFi"),
                field("BSSID", a), field("信号强度", "-82 dBm"));
        Bundle current = entry("current", "wifi:" + a, 300, a, field("SSID", "NorthGate-WiFi"),
                field("BSSID", a), field("信号强度", "-54 dBm"), field("厂商原值", "raw:完整:FF"));
        Bundle other = entry("other", "wifi:" + b, 200, b, field("SSID", "NorthGate-WiFi"), field("BSSID", b));
        List<LearningClueRows.Row> rows = LearningClueRows.rows(clue("wifi", current, other, old));
        assertEquals(2, rows.size());
        assertEquals("NorthGate-WiFi", rows.get(0).title());
        assertEquals("NorthGate-WiFi", rows.get(1).title());
        assertNotEquals(rows.get(0).key(), rows.get(1).key());
        assertEquals(a, rows.get(0).fields().get(1).getString("value"));
        assertEquals(b, rows.get(1).fields().get(1).getString("value"));
        assertEquals(rows.get(0).group(), rows.get(1).group());
        assertTrue(rows.get(0).summary().contains("-54 dBm"));
        assertFalse(rows.get(0).summary().contains("-82 dBm"));
        assertEquals("raw:完整:FF", rows.get(0).fields().get(3).getString("value"));
        assertEquals("-82 dBm", UiState.rows(old, "fields").get(2).getString("value"));
    }

    @Test public void unknownNetworkTitleUsesValidatedGroupAndPreservesRawFields() {
        Bundle row = entry("a", "", 2, "", field("SSID", "<unknown ssid>"));
        var displayed = LearningClueRows.rows(clue("wifi", row)).get(0);
        assertEquals("NorthGate-WiFi", displayed.title());
        assertEquals("<unknown ssid>", displayed.fields().get(0).getString("value"));
    }

    @Test public void unknownNetworkInLegacyArchiveHasNoNamedGroup() {
        Bundle row = entry("a", "", 2, "", field("SSID", "0x"));
        row.remove("groupTitle");
        var displayed = LearningClueRows.rows(clue("wifi", row)).get(0);
        assertEquals("未命名接入点", displayed.title());
        assertEquals("", displayed.group());
    }

    @Test public void legacyValidNetworkPreservesExactSpacesAndCase() {
        String name = " NorthGate WiFi ";
        Bundle row = entry("a", "", 2, "", field("SSID", name));
        row.remove("groupTitle");
        var displayed = LearningClueRows.rows(clue("wifi", row)).get(0);
        assertEquals(name, displayed.title());
        assertEquals(name, displayed.group());
    }

    @Test public void missingIdentityDoesNotMergeByEmptyAddressSharedNameOrServiceUuid() {
        for (String kind : List.of("wifi", "bluetooth", "cell")) {
            Bundle a = entry("a", "", 1, "Same name", field("设备地址", ""), field("服务 UUID", "180F"));
            Bundle b = entry("b", "", 2, "Same name", field("设备地址", ""), field("服务 UUID", "180F"));
            List<LearningClueRows.Row> rows = LearningClueRows.rows(clue(kind, a, b));
            assertEquals(kind, 2, rows.size());
            assertNotEquals(rows.get(0).key(), rows.get(1).key());
            assertEquals("entry:a", rows.get(0).key());
            List<LearningClueRows.Row> reversed = LearningClueRows.rows(clue(kind, b, a));
            assertEquals(rows.get(0).key(), reversed.get(1).key());
            a.putString("id", ""); b.putString("id", "");
            assertEquals("Even missing entry IDs keep separate observations", 2,
                    LearningClueRows.rows(clue(kind, a, b)).size());
        }
    }

    @Test public void physicalIdentityAndBluetoothObservationDomainComeFromTheOwner() {
        for (String kind : List.of("bluetooth", "cell")) {
            Bundle old = entry("old", kind + ":valid-identity", 20, "device", field("原始值", "old"));
            Bundle latest = entry("latest", kind + ":valid-identity", 40, "device", field("原始值", "latest"));
            Bundle other = entry("other", kind + ":other-identity", 30, "device", field("原始值", "other"));
            List<LearningClueRows.Row> rows = LearningClueRows.rows(clue(kind, old, latest, other));
            assertEquals(2, rows.size());
            assertEquals("latest", rows.get(0).fields().get(0).getString("value"));
        }
    }

    @Test public void readerSectionsAndEventsAreNotCountedAsDistinctReaders() {
        Bundle a = entry("a", "same", 1, "原始协议关联", field("接触标识", "C:0123"));
        Bundle b = entry("b", "same", 2, "协议事件", field("原生协议事件", "23 events"));
        Bundle reader = clue("reader", a, b);
        reader.putInt("count", 23); reader.putInt("eventCount", 23);
        assertEquals(2, LearningClueRows.rows(reader).size());
    }
}
