package io.github.tinelese.nfccardcontrol.core;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class RadioIdentityUpgradeTest {
    private static final String MAC = "12:34:56:78:90:AB";
    private static byte[] ibeacon() {
        byte[] data = new byte[23]; data[0] = 2; data[1] = 0x15;
        for (int i = 2; i < 18; i++) data[i] = (byte) i;
        data[19] = 7; data[21] = 9; data[22] = -59;
        return data;
    }
    private static byte[] uid() {
        byte[] data = new byte[20]; data[1] = -25;
        for (int i = 2; i < 18; i++) data[i] = (byte) (40 + i);
        return data;
    }
    @Test public void addressesAreCanonicalAndUnavailableAddressesAreRejected() {
        assertEquals("w:" + MAC, RadioIdentity.wifiKey(MAC.toLowerCase(java.util.Locale.ROOT)));
        assertEquals("b:" + MAC, RadioIdentity.bluetoothKey(MAC));
        for (String bad : new String[]{null, "", "bad", "12-34-56-78-90-ab", "12:34:56:78:90:AZ",
                "00:00:00:00:00:00", "02:00:00:00:00:00", "ff:ff:ff:ff:ff:ff"}) {
            assertEquals("", RadioIdentity.wifiKey(bad)); assertEquals("", RadioIdentity.bluetoothKey(bad));
        }
    }
    @Test public void bleRandomAddressesDoNotUseWifiMulticastRules() {
        assertEquals("", RadioIdentity.wifiKey("C1:22:33:44:55:66"));
        assertEquals("b:C1:22:33:44:55:66", RadioIdentity.bluetoothKey("c1:22:33:44:55:66"));
    }
    @Test public void ssidMetadataPreservesCaseButRejectsPlaceholders() {
        assertEquals("Office-A", RadioIdentity.ssid("\"Office-A\""));
        assertEquals(" office A ", RadioIdentity.ssid(" office A "));
        for (String value : new String[]{null, "", "  ", "\"\"", "<unknown ssid>", "UNKNOWN", "\"<Hidden SSID>\"", "null", "0x"})
            assertEquals("", RadioIdentity.ssid(value));
        assertNotEquals(RadioIdentity.ssid("Office"), RadioIdentity.ssid("office"));
    }
    @Test public void rawSsidValuesPreserveLiteralQuotesAndStayDistinct() {
        String plain = RadioIdentity.ssidValue("Work");
        String quoted = RadioIdentity.ssidValue("\"Work\"");
        assertEquals("Work", plain);
        assertEquals("\"Work\"", quoted);
        assertNotEquals(plain, quoted);
        assertEquals(quoted, RadioIdentity.ssidValue(quoted));
        assertEquals("\"\"", RadioIdentity.ssidValue("\"\""));
        assertEquals("界".repeat(16), RadioIdentity.ssidValue("界".repeat(16)));
        assertEquals("n".repeat(32), RadioIdentity.ssidValue("n".repeat(32)));
        assertEquals("", RadioIdentity.ssidValue("n".repeat(33)));
        for (String value : new String[]{null, "", "  ", "<unknown ssid>", "UNKNOWN", "<Hidden SSID>", "null", "0x", "Wo\0rk"})
            assertEquals("", RadioIdentity.ssidValue(value));
    }
    @Test public void wifiInfoSsidDecodingRemovesExactlyOneOuterPair() {
        assertEquals("Work", RadioIdentity.ssid("\"Work\""));
        String decoded = RadioIdentity.ssid("\"\"Work\"\"");
        assertEquals("\"Work\"", decoded);
        assertEquals(RadioIdentity.ssidValue("\"Work\""), decoded);
        assertEquals(decoded, RadioIdentity.ssidValue(decoded));
        assertNotEquals(RadioIdentity.ssid("\"Work\""), decoded);
    }
    @Test public void fullIbeaconIdentitySurvivesMacAndPowerChangesButIncludesMinor() {
        byte[] data = ibeacon(); String first = RadioIdentity.bleKey(MAC, data, null);
        assertTrue(first.startsWith("b:ibeacon:")); assertFalse(first.contains(MAC));
        data[22] = -70;
        assertEquals(first, RadioIdentity.bleKey("C1:22:33:44:55:66", data, null));
        data[21]++;
        assertNotEquals(first, RadioIdentity.bleKey(MAC, data, null));
    }
    @Test public void truncatedOrEmptyIbeaconPayloadDoesNotClaimAStableDevice() {
        assertEquals("b:" + MAC, RadioIdentity.bleKey(MAC, Arrays.copyOf(ibeacon(), 22), null));
        byte[] data = ibeacon(); Arrays.fill(data, 2, 18, (byte) 0);
        assertEquals("b:" + MAC, RadioIdentity.bleKey(MAC, data, null));
        assertEquals("", RadioIdentity.bleKey("00:00:00:00:00:00", ibeacon(), null));
    }
    @Test public void eddystoneUsesNamespaceAndInstanceAndRejectsOtherFrameTypes() {
        byte[] data = uid(); String full = RadioIdentity.bleKey(MAC, null, data);
        assertTrue(full.startsWith("b:eddystone:"));
        assertEquals(full, RadioIdentity.bleKey("C1:22:33:44:55:66", null, Arrays.copyOf(data, 18)));
        data[1] = -50; assertEquals(full, RadioIdentity.bleKey(MAC, null, data));
        data[17]++; assertNotEquals(full, RadioIdentity.bleKey(MAC, null, data));
        data[0] = 0x10; assertEquals("b:" + MAC, RadioIdentity.bleKey(MAC, null, data));
        data[0] = 0; data[18] = 1; assertEquals("b:" + MAC, RadioIdentity.bleKey(MAC, null, data));
        assertEquals("b:" + MAC, RadioIdentity.bleKey(MAC, null, null));
    }
    @Test public void oldestExpiredBeaconDoesNotDiscardNewerBeaconOrRenewIt() {
        RadioCache cache = new RadioCache();
        cache.put(Map.of("b:old", -50, "b:new", -60), Map.of("b:old", 1000L, "b:new", 10000L));
        assertEquals(Set.of("b:new"), cache.get(31000, true).keySet());
        assertEquals(Map.of("b:new", 10000L), cache.observedTimes());
        assertEquals(Set.of("b:new"), cache.get(39999, true).keySet());
        assertTrue(cache.get(40000, true).isEmpty());
    }
    @Test public void cacheRejectsFutureOrMissingTimesPerItemAndCopiesInput() {
        RadioCache cache = new RadioCache(); Map<String, Long> times = new HashMap<>();
        times.put("b:valid", 2000L); times.put("b:future", 10000L);
        cache.put(Map.of("b:valid", -50, "b:future", -60, "b:missing", -70), times);
        times.put("b:valid", 9000L);
        assertEquals(Map.of("b:valid", -50), cache.get(5000, true));
        assertEquals(2000L, cache.observedTimes().get("b:valid").longValue());
        assertTrue(cache.get(5000, false).isEmpty());
    }
}
