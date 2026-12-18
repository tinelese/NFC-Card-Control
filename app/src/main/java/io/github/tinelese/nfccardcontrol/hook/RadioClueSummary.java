package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.util.Map;

/** Describes archived source facts, never infers a scan from a connection read clock. */
final class RadioClueSummary {
    static String wifi(SmartEngine.Frame frame, Map<String,Map<String,String>> details) {
        int scan=0, connection=0, unknown=0;
        for (String key : frame.signals().keySet()) if (key.startsWith("w:")) {
            String source=details.getOrDefault(key,Map.of()).getOrDefault("source","");
            if (source.equals("scan")) scan++;
            else if (source.equals("connection")) connection++;
            else unknown++;
        }
        return "Wi-Fi来源：周边扫描 " + scan + " / 已连接 " + connection + " / 未记录来源 " + unknown;
    }
    private RadioClueSummary() {}
}
