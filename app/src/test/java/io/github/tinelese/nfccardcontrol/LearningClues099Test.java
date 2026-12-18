package io.github.tinelese.nfccardcontrol;

import static io.github.tinelese.nfccardcontrol.LearningClueRows097Test.*;
import static org.junit.Assert.*;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.hook.LearningProtocolBrowser;
import java.time.Instant;
import java.util.List;
import java.util.TimeZone;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** The compact presentation cannot erase archived identity or manufacture a sample clock. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningClues099Test {
    private static final long NOW = Instant.parse("2026-11-12T09:00:00Z").toEpochMilli();
    private static final long SAMPLE = Instant.parse("2026-11-12T08:46:02.123Z").toEpochMilli();

    @Test public void namesLeadWhileSameSsidDevicesAndEveryRawFieldRemainSeparate() {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            String a = "32:84:6A:91:0F:C2", b = "32:84:6A:91:0F:C3";
            String timestamp = "2026-11-12 16:46:02.123 +0800";
            Bundle first = entry("first", "wifi:" + a, SAMPLE, a, field("SSID", "NorthGate-WiFi"),
                    field("BSSID", a), field("信号强度", "-54 dBm"), field("单项采样时间", timestamp));
            Bundle second = entry("second", "wifi:" + b, SAMPLE + 1000, b,
                    field("SSID", "NorthGate-WiFi"), field("BSSID", b));
            List<LearningClueRows.Row> rows = LearningClueRows.rows(clue("wifi", first, second), NOW);
            assertEquals(2, rows.size());
            assertEquals("NorthGate-WiFi", rows.get(0).title());
            assertEquals("NorthGate-WiFi", rows.get(1).title());
            assertNotEquals(rows.get(0).key(), rows.get(1).key());
            assertEquals("-54 dBm · 16:46:02", rows.get(0).summary());
            assertEquals(a, rows.get(0).fields().get(1).getString("value"));
            assertEquals(b, rows.get(1).fields().get(1).getString("value"));
            assertEquals(timestamp, rows.get(0).fields().get(3).getString("value"));
            assertEquals(timestamp, UiState.rows(first, "fields").get(3).getString("value"));
        } finally { TimeZone.setDefault(previous); }
    }

    @Test public void bluetoothNamesAndUnnamedDevicesNeverPutAnAddressInTheCollapsedTitle() {
        String mac = "AA:BB:CC:DD:EE:FF";
        Bundle named = entry("named", "bluetooth:" + mac, SAMPLE, "Reader peripheral · " + mac,
                field("设备名称", "Reader peripheral"), field("设备地址", mac));
        Bundle unnamed = entry("unnamed", "", -1, mac, field("MAC 地址", mac));
        List<LearningClueRows.Row> rows = LearningClueRows.rows(clue("bluetooth", named, unnamed), NOW);
        assertEquals("Reader peripheral", rows.get(0).title());
        assertEquals("未命名蓝牙设备", rows.get(1).title());
        assertEquals(mac, rows.get(0).fields().get(1).getString("value"));
        assertEquals(mac, rows.get(1).fields().get(0).getString("value"));
        Bundle wifi = entry("wifi", "", -1, mac, field("BSSID", mac));
        wifi.putString("groupTitle", "");
        assertEquals("未命名接入点", LearningClueRows.rows(clue("wifi", wifi), NOW).get(0).title());
    }

    @Test public void datesFollowLocalCalendarAndUnknownTimeDoesNotBecomeToday() {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            assertEquals("16:46:02", LearningClueRows.compactTime(SAMPLE, NOW));
            assertEquals("11月11日 23:59:59", LearningClueRows.compactTime(
                    Instant.parse("2026-11-11T15:59:59Z").toEpochMilli(), NOW));
            assertEquals("2025年12月31日 23:59:59", LearningClueRows.compactTime(
                    Instant.parse("2025-12-31T15:59:59Z").toEpochMilli(), NOW));
            String savedText = "2026-11-12 16:46:02.123 +0800";
            Bundle missingClock = entry("missing-clock", "", -1, "保存的观察", field("采样时间", savedText));
            missingClock.remove("sampledWall");
            assertEquals("", LearningClueRows.rows(clue("reader", missingClock), NOW).get(0).summary());
            assertEquals(savedText, LearningClueRows.rows(clue("reader", missingClock), NOW)
                    .get(0).fields().get(0).getString("value"));
            Bundle unknown = entry("unknown", "", -1, "old",
                    field("单项采样时间", "未知（未保存单项采样时钟）"));
            assertEquals("", LearningClueRows.rows(clue("reader", unknown), NOW).get(0).summary());
            assertEquals("未知（未保存单项采样时钟）",
                    LearningClueRows.rows(clue("reader", unknown), NOW).get(0).fields().get(0).getString("value"));
        } finally { TimeZone.setDefault(previous); }
    }

    @Test public void protocolSectionsExposeTheOriginalTypedClockWithoutUsingLastPresence() {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            Bundle raw = new Bundle();
            raw.putString("id", "protocol:clock099"); raw.putString("aid", "A000000001");
            raw.putString("contact", "clock099"); raw.putString("source", "MANUAL"); raw.putString("status", "active");
            raw.putLong("revision", 1); raw.putLong("wall", SAMPLE); raw.putLong("lastSeen", SAMPLE + 5000);
            raw.putBoolean("settled", true); raw.putBoolean("trialEligible", true);
            raw.putInt("eventCount", 1); raw.putBoolean("eventsTruncated", false);
            raw.putString("protocolEvents", "1:FIELD_ON");
            Bundle record = LearningProtocolBrowser.record(raw,
                    List.of(new SmartEngine.Card("A000000001", "北门", true, "")));
            Bundle reader = UiState.rows(record, "clues").get(0);
            assertEquals(2, UiState.rows(reader, "entries").size());
            for (Bundle entry : UiState.rows(reader, "entries")) {
                assertTrue(entry.get("sampledWall") instanceof Long);
                assertEquals(SAMPLE, entry.getLong("sampledWall"));
                assertNotEquals(raw.getLong("lastSeen"), entry.getLong("sampledWall"));
            }
            for (LearningClueRows.Row row : LearningClueRows.rows(reader, NOW))
                assertEquals("16:46:02", row.summary());
        } finally { TimeZone.setDefault(previous); }
    }
}
