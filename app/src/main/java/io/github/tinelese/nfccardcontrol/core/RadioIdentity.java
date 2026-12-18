package io.github.tinelese.nfccardcontrol.core;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Set;

/** Identity contracts for radio observations; service UUIDs alone are never device identities. */
public final class RadioIdentity {
    /** Cellular signal strength uses a wider negative range than Wi-Fi/BLE RSSI. */
    public static boolean validCellDbm(int dbm) { return dbm >= -150 && dbm < -20; }
    public enum CellTechnology {
        GSM("gsm", 0xffff, 0xffffL), LTE("lte", 0xffff, 0xfffffffL),
        WCDMA("wcdma", 0xffff, 0xfffffffL), TD_SCDMA("td", 0xffff, 0xfffffffL),
        NR("nr", 0xffffff, 0xfffffffffL);

        public final int maxArea;
        public final long maxId;
        private final String collectorName;

        CellTechnology(String collectorName, int maxArea, long maxId) {
            this.collectorName = collectorName;
            this.maxArea = maxArea;
            this.maxId = maxId;
        }

        private static final java.util.Map<String,CellTechnology> NAMES;
        static {
            var names = new java.util.HashMap<String,CellTechnology>();
            for (CellTechnology technology : values()) {
                names.put(technology.collectorName, technology);
                names.put(technology.name().replace('_', '-'), technology);
            }
            NAMES = java.util.Map.copyOf(names);
        }

        public static CellTechnology named(String name) { return name == null ? null : NAMES.get(name); }
    }

    public static boolean validPlmn(String mcc, String mnc) {
        return mcc != null && mcc.length() == 3 && asciiDigits(mcc)
            && mnc != null && (mnc.length() == 2 || mnc.length() == 3) && asciiDigits(mnc);
    }

    private static boolean asciiDigits(String value) {
        for (int i = 0; i < value.length(); i++)
            if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
        return true;
    }

    private static final Set<String> UNKNOWN_SSIDS = Set.of("<unknown ssid>", "unknown ssid", "<unknown>",
        "unknown", "<hidden ssid>", "hidden ssid", "<hidden>", "null", "<null>", "0x");
    public static String mac(String raw) {
        if (raw == null || raw.length() != 17) return "";
        if (raw.equals("00:00:00:00:00:00") || raw.equals("02:00:00:00:00:00")
                || raw.equalsIgnoreCase("FF:FF:FF:FF:FF:FF")) return "";
        for (int i = 0; i < 17; i += 3) {
            if (!hex(raw.charAt(i)) || !hex(raw.charAt(i + 1)) || i < 15 && raw.charAt(i + 2) != ':') return "";
        }
        return raw.toUpperCase(Locale.ROOT);
    }
    private static boolean hex(char c) {
        return c >= '0' && c <= '9' || (c | 0x20) >= 'a' && (c | 0x20) <= 'f';
    }
    public static String wifiKey(String raw) {
        String value = mac(raw);
        // BSSIDs are unicast addresses. BLE random addresses use different bit semantics.
        return value.isEmpty() || (Character.digit(value.charAt(1),16) & 1) != 0 ? "" : "w:" + value;
    }
    public static String bluetoothKey(String raw) {
        String value = mac(raw);
        return value.isEmpty() ? "" : "b:" + value;
    }
    /** Decode one pair of WifiInfo's enclosing quotes; raw ScanResult names use ssidValue. */
    public static String ssid(String raw) {
        if (raw == null) return "";
        String value = raw;
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) value = value.substring(1, value.length() - 1);
        return ssidValue(value);
    }
    /** Validate a decoded SSID without changing its quotes, whitespace, spelling or case. */
    public static String ssidValue(String raw) {
        if (raw == null || raw.length() > 32 || raw.indexOf('\0') >= 0) return "";
        String check = raw.trim().toLowerCase(Locale.ROOT);
        return check.isEmpty() || UNKNOWN_SSIDS.contains(check) ? "" : raw;
    }
    /**
     * Apple manufacturer data excludes its 0x004c company ID. Eddystone service data excludes
     * UUID 0xfeaa. UUID+major+minor and namespace+instance are the complete beacon identities.
     * Hashing avoids forwarding their raw payload identifiers; the broker still HMACs persistence.
     * Formats: github.com/google/eddystone/blob/master/eddystone-uid/README.md and
     * zephyrproject.org/developing-bluetooth-low-energy-apps-with-ibeacon-ex/ .
     */
    public static String bleKey(String address, byte[] apple, byte[] eddystone) {
        String fallback = bluetoothKey(address);
        if (fallback.isEmpty()) return "";
        String beacon = advertisedBeacon(apple, eddystone);
        return beacon.isEmpty() ? fallback : beacon;
    }
    public static String advertisedBeacon(byte[] apple, byte[] eddystone) {
        if (apple != null && apple.length == 23 && apple[0] == 0x02 && apple[1] == 0x15
                && nontrivial(apple, 2, 16)) return digest("b:ibeacon:", apple, 2, 20);
        // The original UID spec also documents deployed 18-byte frames without the two RFU bytes.
        if (eddystone != null && (eddystone.length == 20 || eddystone.length == 18) && eddystone[0] == 0
                && eddystone[1] >= -100 && eddystone[1] <= 20
                && (eddystone.length == 18 || eddystone[18] == 0 && eddystone[19] == 0)
                && nontrivial(eddystone, 2, 16)) return digest("b:eddystone:", eddystone, 2, 16);
        return "";
    }
    private static boolean nontrivial(byte[] data, int offset, int length) {
        boolean anyNonzero = false, anyNonff = false;
        for (int i = offset; i < offset + length; i++) { anyNonzero |= data[i] != 0; anyNonff |= data[i] != (byte) 0xff; }
        return anyNonzero && anyNonff;
    }
    private static String digest(String prefix, byte[] data, int offset, int length) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(data,offset,length);
            byte[] hash = digest.digest();
            StringBuilder result = new StringBuilder(prefix);
            for (byte value : hash) result.append(Character.forDigit((value >>> 4) & 15, 16)).append(Character.forDigit(value & 15, 16));
            return result.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }
    private RadioIdentity() {}
}
