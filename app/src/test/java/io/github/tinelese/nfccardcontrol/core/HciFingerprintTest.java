package io.github.tinelese.nfccardcontrol.core;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class HciFingerprintTest {
    @Test public void onlyTheSameRawAidAndPayloadProduceTheSameTransientIdentity() {
        byte[] aid = {1, 2, 3, 4, 5}, payload = {6, 7, 8, 9};
        String fingerprint = HciFingerprint.of(aid, payload);
        assertEquals("dd8efdaec45f40ea3fa534294ce7e89390332a4369431d7539dff32dae559493", fingerprint);
        assertTrue(fingerprint.matches("[0-9a-f]{64}"));
        assertTrue(HciFingerprint.valid(fingerprint));
        assertFalse(HciFingerprint.valid(null));
        for (String invalid : java.util.List.of("", "0".repeat(63), "0".repeat(65), "A".repeat(64),
                "０".repeat(64), "0".repeat(63) + "g"))
            assertFalse(HciFingerprint.valid(invalid));
        assertEquals(fingerprint, HciFingerprint.of(aid.clone(), payload.clone()));
        byte[] otherAid = aid.clone(); otherAid[0]++;
        byte[] otherPayload = payload.clone(); otherPayload[0]++;
        assertNotEquals(fingerprint, HciFingerprint.of(otherAid, payload));
        assertNotEquals(fingerprint, HciFingerprint.of(aid, otherPayload));
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5}, aid); assertArrayEquals(new byte[]{6, 7, 8, 9}, payload);
    }
    @Test public void lengthBoundariesPreventAmbiguousAidPayloadConcatenation() {
        assertNotEquals(HciFingerprint.of(new byte[]{1}, new byte[]{2, 3}),
            HciFingerprint.of(new byte[]{1, 2}, new byte[]{3}));
    }
    @Test public void missingOrOversizedInputsNeverProduceAMatchableFingerprint() {
        byte[] aid = {1, 2, 3, 4, 5}, payload = {1};
        assertEquals("", HciFingerprint.of(null, payload)); assertEquals("", HciFingerprint.of(new byte[0], payload));
        assertEquals("", HciFingerprint.of(aid, null)); assertEquals("", HciFingerprint.of(aid, new byte[0]));
        assertEquals("", HciFingerprint.of(new byte[33], payload)); assertEquals("", HciFingerprint.of(aid, new byte[8193]));
        byte[] largest = new byte[8192]; Arrays.fill(largest, (byte) 9);
        assertTrue(HciFingerprint.of(new byte[32], largest).matches("[0-9a-f]{64}"));
    }
}
