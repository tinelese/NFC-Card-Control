package io.github.tinelese.nfccardcontrol.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/** Reconstructs logged ST kind/technology/command shapes, not a captured raw
 * payload. Unknown technology must neither veto nor create reader authority. */
public class NativeQualification0919Test {
    private static ReaderProfileMatcher.Event rx(int kind, int technology, byte[] data, long micros) {
        byte[] packet = Repair065Test.packet(kind, technology, data, micros);
        var parsed = NativeLx.parse(packet.length, packet);
        assertTrue(parsed.recognized()); assertFalse(parsed.malformed());
        assertEquals(1, parsed.events().size());
        return parsed.events().get(0);
    }
    private static List<ReaderProfileMatcher.Event> request(int operand) {
        return List.of(rx(25, 1, new byte[]{0x52}, 1000),
            rx(25, 3, new byte[]{0x60, (byte)operand}, 21000));
    }
    private static ReaderProfileMatcher.Profile trial(String aid, int operand) {
        return new ReaderProfileMatcher.Profile(aid, request(operand), false, 1000, "old:" + aid,
            EvidenceIdentity.Origin.EXPLORATION, true);
    }

    @Test public void loggedOpaque104PreservesTheCompleteRequestButCannotQualifyByItself() {
        var history = List.of(trial("vehicle", 0x27), trial("company", 0x2c));
        var witness = request(0x27);
        var opaque = rx(25, 4, new byte[]{0x60, 0x2c}, 289282487);
        assertEquals(25, opaque.kind()); assertEquals(104, opaque.technology());
        assertEquals(0, opaque.command()); assertEquals(289282487L, opaque.micros());
        assertTrue(ReaderProfileMatcher.compatibleRequestUpdate(List.of(opaque), witness));
        var withTail = new ArrayList<>(witness); withTail.add(opaque);
        assertEquals("vehicle", ReaderProfileMatcher.completeRequestCandidate(withTail, history,
            List.of(), "current", 2000, Set.of("vehicle", "company")));
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(List.of(opaque), history,
            List.of(), "current", 2000, Set.of("vehicle", "company")));
        assertFalse(ProtocolFeatures.hasCompleteRequestPhase(List.of(opaque)));
    }

    @Test public void bothReceiveKindsStillRejectKnownTypeBAndTypeFDespiteOpaqueData() {
        for (int kind : List.of(9, 25)) for (int technology : List.of(7, 9)) {
            var incoming = rx(kind, technology, new byte[]{1, 2}, 27000);
            assertEquals(100 + technology, incoming.technology()); assertEquals(0, incoming.command());
            assertFalse("Known technology " + technology + " in RX " + kind + " must remain counter-evidence",
                ReaderProfileMatcher.compatibleRequestUpdate(List.of(incoming), request(0x27)));
        }
    }

    @Test public void companyAndVehicleOperandsStillConflictInBothDirectionsAndReceiveKinds() {
        for (int kind : List.of(9, 25)) for (int technology : List.of(1, 3)) {
            var company = rx(kind, technology, new byte[]{0x60, 0x2c}, 27000);
            var vehicle = rx(kind, technology, new byte[]{0x60, 0x27}, 27000);
            assertEquals(0x1602c, company.command()); assertEquals(0x16027, vehicle.command());
            assertFalse(ReaderProfileMatcher.compatibleRequestUpdate(List.of(company), request(0x27)));
            assertFalse(ReaderProfileMatcher.compatibleRequestUpdate(List.of(vehicle), request(0x2c)));
        }
    }
}
