package io.github.tinelese.nfccardcontrol.hook;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class RadioClueSummary0922Test {
    @Test public void connectionReadDoesNotClaimANearbyScanAndMissingSourceStaysUnknown() {
        var f=new SmartEngine.Frame(Map.of("w:a",-40,"w:b",-50,"s:ssid",-40,"b:ble",-50),Set.of(),1000,9);
        assertEquals("Wi-Fi来源：周边扫描 0 / 已连接 1 / 未记录来源 1",RadioClueSummary.wifi(f,Map.of(
            "w:a",Map.of("source","connection"),"w:b",Map.of("source","unexpected"),"s:ssid",Map.of("source","scan"))));
    }
    @Test public void onlyArchivedMembersCountAndSourceDoesNotChangeFeatures() {
        var f=new SmartEngine.Frame(Map.of("w:a",-40),Set.of(),1000,9,Map.of("w:a",900L));
        assertEquals("Wi-Fi来源：周边扫描 1 / 已连接 0 / 未记录来源 0",RadioClueSummary.wifi(f,Map.of(
            "w:a",Map.of("source","scan"),"w:omitted",Map.of("source","connection"))));
        assertEquals(Map.of("w:a",900L),f.observed());
    }
}
