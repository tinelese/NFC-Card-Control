package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class FusionAndNativeTest {
    private static List<SmartEngine.Card> cards() { return List.of(new SmartEngine.Card("A", "A", true, "same"), new SmartEngine.Card("B", "B", true, "same")); }
    @Test public void cellularCacheCannotRenewOldWirelessOrCreateDoorSuccess() {
        SmartEngine.Frame frame = new SmartEngine.Frame(Map.of("w:old", -45, "t:region", -85), Set.of(), 200000, 9,
            Map.of("w:old", 1L, "t:region", 199000L));
        assertFalse(frame.current(200000).signals().containsKey("w:old"));
        assertTrue(TapExplorer.fresh(frame, 200000));
        SmartEngine engine = new SmartEngine(); io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"B", frame.current(200000), 1000); io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"B", frame.current(200000), 12000);
        assertFalse(engine.decide(cards(), frame, "A", "", 0, Map.of(), 12000, 200000).change());
    }
    @Test public void distinctReaderScenesLearnTwoCoLocatedCardsWithoutConflict() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
        for (int i = 0; i < 4; i++) {
            String aid = i % 2 == 0 ? "A" : "B";
            SmartEngine.Frame scene = new SmartEngine.Frame(Map.of("w:same", -50, "r:" + aid, -40, "t:region", -80), Set.of(), 1000 + i * 11000, 9);
            var learned = EvidenceFixtures.accept(daily,aid, scene, DailyLearning.Evidence.DIRECTED_OBSERVATION, 1000 + i * 11000, 1000 + i * 11000);
            assertFalse(learned.trusted()); assertTrue(learned.directed());
            for (var sample : learned.samples()) io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,aid, sample.frame(), sample.wall(), true, learned.directed(), sample.settled());
        }
        SmartEngine.Frame b = new SmartEngine.Frame(Map.of("w:same", -50, "r:B", -40, "t:region", -80), Set.of(), 34000, 9);
        var choice = engine.decide(cards(), b, "A", "", 0, Map.of(), 34000, 34000);
        assertTrue(choice.change()); assertEquals("B", choice.aid());
        assertTrue(daily.tentative.isEmpty());
    }
    @Test public void futureObservationCannotBeRelabeledAsEarlierEvidence() {
        var frame = new SmartEngine.Frame(Map.of("w:future", -50, "t:past", -90), Set.of(), 10000, 9,
            Map.of("w:future", 10001L, "t:past", 9000L));
        assertEquals(Set.of("t:past"), frame.current(10000).signals().keySet());
    }
    public static byte[] packet(long base) {
        byte[] data = new byte[6 + 4 * 7]; data[3] = 49; data[4] = 32;
        for (int i = 0; i < 4; i++) {
            int offset = 6 + i * 7; data[offset] = (byte)(i % 2 == 0 ? 9 : 12); data[offset + 1] = 5; data[offset + 2] = 3;
            long time = base + i * 10000;
            for (int j = 0; j < 4; j++) data[offset + 3 + j] = (byte)(time >> (24 - j * 8));
        }
        return data;
    }
    @Test public void vendorMetadataUsesHardwareTimingAndRejectsTruncation() {
        byte[] bytes = packet(1000); var parsed = NativeLx.parse(bytes.length, bytes);
        assertTrue(parsed.recognized()); assertFalse(parsed.malformed()); assertEquals(4, parsed.events().size());
        assertEquals(103, parsed.events().get(0).technology()); assertEquals(31000, parsed.events().get(3).micros());
        assertTrue(ReaderProfileMatcher.match(parsed.events(), NativeLx.parse(bytes.length, packet(80000)).events()) >= 4);
        var history=List.of(new ReaderProfileMatcher.Profile("B",parsed.events(),true,1000,"one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE),
            new ReaderProfileMatcher.Profile("B",parsed.events(),true,21000,"two", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        var weak=ReaderProfileMatcher.analyze(parsed.events(),history);
        assertEquals("",weak.aid());assertEquals(Integer.valueOf(80),weak.scores().get("B"));assertFalse(weak.evidenceReady());
        ReaderCandidates candidates=new ReaderCandidates();candidates.replace(weak.scores(),"contact",1,1000,weak.evidenceReady());
        assertEquals("",candidates.choose(Set.of("A","B"),1650));
        assertTrue(NativeLx.parse(bytes.length - 1, bytes).malformed());
        assertTrue(NativeLx.parse(bytes.length - 1, Arrays.copyOf(bytes, bytes.length - 1)).malformed());
    }
    @Test public void fieldNoiseDoesNotAllowDeliveryAndUnexecutedClaimsCanBeReleased() {
        RfSession session = new RfSession(); session.begin(1000); session.claim(1000); session.suspend();
        assertFalse(session.canDeliver(1020)); session.resume(); assertTrue(session.canDeliver(1040));
        session.releaseUnexecuted(); assertTrue(session.claim(1050)); session.transaction(); session.releaseUnexecuted();
        assertFalse(session.claim(1100));
    }
    @Test public void unrelatedShortVendorTlvDoesNotHideValidRfMetadata() {
        byte[] raw = packet(1000), mixed = new byte[raw.length + 2];
        System.arraycopy(raw, 0, mixed, 0, 6); mixed[6] = 99; mixed[7] = 0;
        System.arraycopy(raw, 6, mixed, 8, raw.length - 6);
        var parsed = NativeLx.parse(mixed.length, mixed);
        assertFalse(parsed.malformed()); assertEquals(4, parsed.events().size());
    }
}
