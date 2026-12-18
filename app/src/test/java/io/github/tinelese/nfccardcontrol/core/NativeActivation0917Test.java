package io.github.tinelese.nfccardcontrol.core;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** ST activation has a fixed technology, unlike receive/transmit payloads. */
public class NativeActivation0917Test {
    private static byte[] activation(int length, int body, long micros) {
        byte[] packet = new byte[6 + length];
        packet[3] = 49; packet[4] = 32;
        packet[6] = 12; packet[7] = (byte) (length - 2);
        for (int i = 8; i < packet.length - 4; i++) packet[i] = (byte) body;
        for (int i = 0; i < 4; i++) packet[packet.length - 4 + i] = (byte) (micros >> (24 - 8 * i));
        return packet;
    }
    @Test public void activationNeverReadsBodyOrTimestampAsTechnologyOrRequest() {
        for (int length : List.of(6, 7, 14)) for (int body : List.of(0, 1, 3, 7, 15, 0x60)) {
            byte[] packet = activation(length, body, 0xf1234567L);
            var parsed = NativeLx.parse(packet.length, packet);
            assertTrue(parsed.recognized()); assertFalse(parsed.malformed());
            assertEquals(1, parsed.events().size());
            var event = parsed.events().get(0);
            assertEquals(101, event.technology()); assertEquals(12, event.kind());
            assertEquals(0xf1234567L, event.micros()); assertEquals(0, event.command());
            assertFalse(ProtocolFeatures.hasCompleteRequestPhase(parsed.events()));
        }
    }
    @Test public void receiveTechnologyAndOperandsRemainMeasuredAndTransmitStaysOpaque() {
        for (int kind : List.of(9, 25)) {
            byte[] request = Repair065Test.packet(kind, 3, new byte[]{0x60, 0x27}, 1000);
            var event = NativeLx.parse(request.length, request).events().get(0);
            assertEquals(103, event.technology()); assertEquals(0x16027, event.command());
            byte[] typeB = Repair065Test.packet(kind, 7, new byte[]{0x05, 0, 0}, 2000);
            var other = NativeLx.parse(typeB.length, typeB).events().get(0);
            assertEquals(107, other.technology()); assertEquals(0x10005, other.command());
        }
        byte[] transmit = Repair065Test.packet(8, 7, new byte[]{0x60, 0x27}, 3000);
        var tx = NativeLx.parse(transmit.length, transmit).events().get(0);
        assertEquals(107, tx.technology()); assertEquals(0, tx.command());
    }
    @Test public void malformedActivationCannotPartiallyContributeEvidence() {
        byte[] packet = activation(7, 3, 1000);
        packet[7] = 6;
        var parsed = NativeLx.parse(packet.length, packet);
        assertTrue(parsed.recognized()); assertTrue(parsed.malformed()); assertTrue(parsed.events().isEmpty());
    }
}
