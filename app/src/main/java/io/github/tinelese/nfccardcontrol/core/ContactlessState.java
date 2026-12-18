package io.github.tinelese.nfccardcontrol.core;

/** GlobalPlatform Amendment C v1.2, 3.11.2.2 and Table 8-1. */
public enum ContactlessState {
    ACTIVATED("已激活"), DEACTIVATED("未激活"), NON_ACTIVATABLE("不可激活"), UNKNOWN("未知");
    public final String label;
    ContactlessState(String label) { this.label = label; }
    public static ContactlessState decode(byte[] lifecycle) {
        // One byte is only the application lifecycle. Reserved bits are not interpreted as success.
        if (lifecycle == null || lifecycle.length != 2) return UNKNOWN;
        return switch (lifecycle[1] & 255) {
            case 0x01 -> ACTIVATED;
            case 0x00 -> DEACTIVATED;
            case 0x80 -> NON_ACTIVATABLE;
            default -> UNKNOWN;
        };
    }
}
