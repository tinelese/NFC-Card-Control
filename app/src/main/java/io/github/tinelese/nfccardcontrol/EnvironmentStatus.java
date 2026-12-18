package io.github.tinelese.nfccardcontrol;

import android.os.Bundle;

/** Unknown state is not a disabled setting; transport health is not sample freshness. */
public final class EnvironmentStatus {
    private EnvironmentStatus() {}
    public static String location(Bundle data) {
        if ("DEFAULT".equals(data.getString("quickCardMode"))) return "默认卡模式不使用定位";
        return !data.containsKey("locationEnabled") ? "定位状态未知" : data.getBoolean("locationEnabled") ? "定位开启" : "定位关闭";
    }
    public static String failure(Bundle data, long now, long requestedAt) {
        if (data.containsKey("brokerError")) return "环境通信失败：" + data.getString("brokerError");
        if (!data.getBoolean("collectorConnected")) return "系统采集器未应答；检查系统框架注入及热重载状态";
        if (data.containsKey("collectorError")) return "系统采集失败：" + data.getString("collectorError");
        long captured = data.getLong("capturedAt", -1), at = data.getLong("at", -1);
        if (requestedAt < 0 || requestedAt > now || captured < 0 || captured > at
                || captured < requestedAt - 2000 || now < at || now - at > 90000)
            return "采集器已应答，但未收到本次新鲜环境数据";
        Bundle signals = data.getBundle("signals");
        if (signals == null || signals.isEmpty()) {
            String reasons = errors(data);
            return "未获得可学习的无线线索" + (reasons.isEmpty() ? "；请检查 Wi-Fi/蓝牙状态，附近设备可能不在采集范围" : "：" + reasons);
        }
        return "";
    }
    public static String errors(Bundle data) {
        StringBuilder text = new StringBuilder();
        for (String key : new String[]{"brokerError", "collectorError", "wifiError", "btError", "bleError", "locationError", "scanStatus"})
            if (data.containsKey(key)) text.append(key).append("=").append(data.getString(key)).append(" ");
        return text.toString().trim();
    }
}
