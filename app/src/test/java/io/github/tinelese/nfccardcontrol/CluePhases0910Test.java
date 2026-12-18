package io.github.tinelese.nfccardcontrol;

import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class CluePhases0910Test {
    private static Bundle entry(String identity, String phase, long wall, String strength) {
        Bundle entry = new Bundle(); entry.putString("identity", identity); entry.putString("phase", phase);
        entry.putString("id", identity + ":" + phase + ":" + wall); entry.putLong("sampledWall", wall);
        ArrayList<Bundle> fields = new ArrayList<>();
        for (String[] value : List.of(new String[]{"SSID", "same-network"}, new String[]{"BSSID", identity},
                new String[]{"信号强度", strength}, new String[]{"单项采样时间", Long.toString(wall)})) {
            Bundle field = new Bundle(); field.putString("label", value[0]); field.putString("value", value[1]); fields.add(field);
        }
        entry.putParcelableArrayList("fields", fields); return entry;
    }
    private static Bundle clue(Bundle... entries) {
        Bundle clue = new Bundle(); clue.putString("kind", "wifi");
        clue.putParcelableArrayList("entries", new ArrayList<>(List.of(entries))); return clue;
    }
    @Test public void oneDeviceShowsLatestSummaryButRetainsBothAcquisitionsInExpandedDetails() {
        Bundle before = entry("32:84:6A:91:0F:C2", "preHci", 1000, "-60 dBm");
        Bundle during = entry("32:84:6A:91:0F:C2", "contact", 1200, "-51 dBm");
        var rows = LearningClueRows.rows(clue(before, during), 2000);
        assertEquals(1, rows.size()); assertTrue(rows.get(0).summary().contains("-51 dBm"));
        assertTrue(rows.get(0).fields().stream().anyMatch(f -> "交互时 · 信号强度".equals(f.getString("label")) && "-60 dBm".equals(f.getString("value"))));
        assertEquals("信号强度", before.getParcelableArrayList("fields", Bundle.class).get(2).getString("label"));
    }
    @Test public void identicalSsidNeverMergesDifferentAccessPointsOrAnonymousRows() {
        var rows = LearningClueRows.rows(clue(entry("32:84:6A:91:0F:C2", "preHci", 1000, "-60 dBm"),
            entry("32:84:6A:91:0F:C3", "contact", 1200, "-51 dBm"), entry("", "preHci", 1000, "-60 dBm"),
            entry("", "contact", 1200, "-51 dBm")), 2000);
        assertEquals(4, rows.size());
    }
    @Test public void repeatedSamePhaseKeepsTheNewestAcquisitionWithoutDuplicatingOldFields() {
        var rows = LearningClueRows.rows(clue(entry("32:84:6A:91:0F:C2", "contact", 1100, "-59 dBm"),
            entry("32:84:6A:91:0F:C2", "contact", 1200, "-51 dBm")), 2000);
        assertEquals(1, rows.size()); assertEquals(4, rows.get(0).fields().size());
        assertFalse(rows.get(0).fields().stream().anyMatch(f -> "-59 dBm".equals(f.getString("value"))));
    }
}
