package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic protocol counterexamples; these are not captured physical-reader traces. */
public class ProtocolUpgradeTest {
    private static List<ReaderProfileMatcher.Event> phase(long gap, int... commands) {
        List<ReaderProfileMatcher.Event> out = new ArrayList<>();
        for (int i = 0; i < commands.length; i++) out.add(new ReaderProfileMatcher.Event(101, 9, 1000 + i * gap, commands[i]));
        return out;
    }
    private static List<ReaderProfileMatcher.Profile> history(String aid, List<ReaderProfileMatcher.Event> events) {
        return List.of(new ReaderProfileMatcher.Profile(aid, events, true, 1000, aid + ":one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE),
            new ReaderProfileMatcher.Profile(aid, events, true, 21000, aid + ":two", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
    }
    @Test public void shorterLaterPhaseRemainsVisibleAndVetoesAnOldUniqueCandidate() {
        var first = phase(10000, 0x26, 0x50, 0x60);
        var later = phase(20000, 0x52, 0x61);
        ProtocolTrace trace = new ProtocolTrace(); first.forEach(trace::add);
        trace.add(new ReaderProfileMatcher.Event(100, 16, 0)); later.forEach(trace::add);
        var observed = trace.snapshot();
        assertTrue(observed.stream().anyMatch(e -> e.command() == 0x60));
        assertTrue(observed.stream().anyMatch(e -> e.command() == 0x61));
        List<ReaderProfileMatcher.Profile> profiles = new ArrayList<>(history("A", first)); profiles.addAll(history("B", later));
        var result = ReaderProfileMatcher.analyze(observed, profiles);
        assertEquals("", result.aid()); assertFalse(result.evidenceReady());
        assertEquals(Set.of("A", "B"), result.scores().keySet());
        assertTrue(result.hits().stream().allMatch(hit -> hit.support() == 2));
    }
    @Test public void pollingTailDoesNotEraseUsefulPhasesAndStorageRemainsBounded() {
        ProtocolTrace trace = new ProtocolTrace(); phase(10000, 0x26, 0x50, 0x60).forEach(trace::add);
        for (int i = 0; i < 900; i++) trace.add(new ReaderProfileMatcher.Event(101, 9, 40000L + i * 10000, 0x26));
        assertTrue(trace.snapshot().stream().anyMatch(e -> e.command() == 0x60));
        for (int i = 0; i < 20; i++) {
            trace.add(new ReaderProfileMatcher.Event(100, 16, 0)); phase(10000 + i * 100, 0x52, 0x61).forEach(trace::add);
            assertTrue(trace.snapshot().size() <= 60);
        }
        assertTrue(trace.snapshot().stream().anyMatch(e -> e.command() == 0x61));
    }
    @Test public void backwardsClockKeepsFirstCommandAndNeverSplicesWindows() {
        ProtocolTrace trace = new ProtocolTrace(); phase(10000, 0x26, 0x50, 0x60).forEach(trace::add);
        trace.add(new ReaderProfileMatcher.Event(101, 9, 10, 0x52));
        trace.add(new ReaderProfileMatcher.Event(101, 9, 20010, 0x61));
        assertTrue(trace.snapshot().stream().anyMatch(e -> e.command() == 0x52 && e.micros() == 10));
        assertFalse(ProtocolFeatures.patterns(trace.snapshot()).stream()
            .anyMatch(p -> p.keys().contains(0x20000 + 0x60) && p.keys().contains(0x20000 + 0x61)));
    }
    @Test public void repeatedPublicAnticollisionPrefixDoesNotBecomeUniqueReaderEvidence() {
        var publicPrefix = phase(10000, 0x26, 0x9320, 0x9370, 0xe0);
        var result = ReaderProfileMatcher.analyze(publicPrefix, history("B", publicPrefix));
        assertEquals("", result.aid()); assertFalse(result.evidenceReady()); assertEquals(Integer.valueOf(80), result.scores().get("B"));
        ReaderCandidates candidates = new ReaderCandidates(); candidates.replace(result.scores(), "contact", 1, 1000, result.evidenceReady());
        assertEquals("", candidates.choose(Set.of("A", "B"), 1700));
    }
    @Test public void independentShortAccessPhaseIsReadyWhenEvidenceArrives() {
        var access = phase(12000, 0x52, 0x60);
        var result = ReaderProfileMatcher.analyze(access, history("B", access));
        assertEquals("B", result.aid()); assertTrue(result.evidenceReady());
        ReaderCandidates candidates = new ReaderCandidates(); candidates.replace(result.scores(), "contact", 1, 1000, result.evidenceReady());
        assertTrue(candidates.ready("B", Set.of("A", "B"), 1000));
        assertEquals(0, candidates.activationDelay("B", Set.of("A", "B"), 1000));
        var lease = candidates.lease(Set.of("A", "B"), 1000);
        candidates.replace(Map.of(), "contact", 2, 1001, false);
        assertFalse(candidates.ready("B", Set.of("A", "B"), 1001));
        assertFalse(candidates.valid(lease, Set.of("A", "B"), 1001));
    }
    @Test public void publicPrefixForAnotherCardCannotVetoACompleteAccessPhase() {
        var publicPrefix = phase(10000, 0x26, 0x9320, 0x9370);
        var complete = phase(10000, 0x26, 0x9320, 0x9370, 0x60);
        List<ReaderProfileMatcher.Profile> profiles = new ArrayList<>(history("A", complete));
        profiles.addAll(history("B", publicPrefix));
        var result = ReaderProfileMatcher.analyze(complete, profiles);
        assertEquals("A", result.aid()); assertTrue(result.evidenceReady());
        assertEquals(Integer.valueOf(80), result.scores().get("B"));
    }
    @Test public void replayedSameContactCannotGrantImmediateReadiness() {
        var access = phase(12000, 0x52, 0x60);
        var p = new ReaderProfileMatcher.Profile("B", access, true, 1000, "one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE);
        var result = ReaderProfileMatcher.analyze(access, List.of(p, p, p));
        assertFalse(result.evidenceReady()); assertEquals("", result.aid());
    }
    @Test public void completedLegacyBatchesReplaceAndEmptyBatchWithdraws() {
        ReaderCandidates c = new ReaderCandidates(); c.offer(Map.of("A", 95), false, 1000);
        c.offer(Map.of("B", 95), false, 1100); assertEquals("B", c.choose(Set.of("A", "B"), 1100));
        c.offer(Map.of(), false, 1200); assertEquals("", c.choose(Set.of("A", "B"), 1200));
    }
    @Test public void olderHeartbeatCannotMoveCurrentCandidateBackwards() {
        ReaderCandidates c = new ReaderCandidates(); c.replace(Map.of("B", 100), "one", 1, 1000, true);
        assertFalse(c.replace(Map.of("A", 100), "one", 1, 900, true));
        assertEquals("B", c.choose(Set.of("A", "B"), 1100));
    }
    @Test public void scoreAndElapsedWaitingCannotForgeExplicitReadiness() {
        ReaderCandidates c = new ReaderCandidates(); c.replace(Map.of("B", 100), "one", 1, 1000);
        assertFalse(c.ready("B", Set.of("A", "B"), 1400));
        c.replace(Map.of("B", 100), "one", 2, 1400, true);
        assertTrue(c.ready("B", Set.of("A", "B"), 1400));
        assertFalse(c.ready("B", Set.of("A", "B"), 3001));
        c.replace(Map.of("A", 100, "B", 100), "two", 1, 3100, true);
        assertFalse(c.ready("A", Set.of("A"), 3100));
    }
    @Test public void legacy95CandidateRetainsABoundedExecutionWindowWithoutImmediateReadiness() {
        ReaderCandidates c = new ReaderCandidates(); Set<String> aids = Set.of("A", "B");
        c.replace(Map.of("B", 95), "contact", 1, 1000, false);
        RfSession rf = new RfSession(); rf.begin(1000); rf.readerCandidate(1000);
        var unknown = new SmartEngine.Decision("A", false, "no independent scene", List.of());
        var choice = SelectionFusion.choose("A", c.choose(aids, 1000), c.snapshot(aids, 1000), c.ready("B", aids, 1000), unknown, unknown);
        assertEquals("B", choice.readerAid()); assertTrue(choice.decision().change());
        assertEquals(650, c.activationDelay("B", aids, 1000));
        assertEquals(0, c.activationDelay("B", aids, 1650)); assertFalse(c.ready("B", aids, 1650));
        assertTrue(c.valid(c.lease(aids, 1000), aids, 1650)); assertTrue(rf.claim(1650)); assertTrue(rf.canDeliver(1650));
    }
    @Test public void delayedSameContactResumeCannotCreateOrExtendAnExecutionWindow() {
        RfSession rf = new RfSession(); assertFalse(rf.resumeContact(1000));
        rf.begin(1000); rf.suspend(); rf.finish(); assertFalse(rf.resumeContact(999));
        assertTrue(rf.resumeContact(1500)); assertEquals("", rf.blocked(1500));
        assertFalse(rf.claim(1601)); assertEquals("选卡窗口已过期", rf.blocked(1601));
    }
    @Test public void delayedSameContactResumePreservesClaimAndExtendedDeadline() {
        RfSession rf = new RfSession(); rf.begin(1000); rf.readerCandidate(1100); assertTrue(rf.claim(1200));
        rf.suspend(); rf.finish(); assertTrue(rf.resumeContact(1300));
        assertTrue(rf.canDeliver(1400)); assertFalse(rf.claim(1400));
        rf.finish(); assertTrue(rf.resumeContact(5900));
        assertTrue(rf.canDeliver(6000)); assertFalse(rf.canDeliver(6001));
    }
    @Test public void delayedSameContactResumePreservesQuietExchangeAndCompletion() {
        RfSession rf = new RfSession(); rf.begin(1000); rf.exchange(1100); rf.suspend(); rf.finish();
        assertTrue(rf.resumeContact(1150)); assertEquals(150, rf.retryDelay(1150));
        assertFalse(rf.claim(1150)); assertTrue(rf.claim(1300));
        rf.transaction(); rf.finish(); assertTrue(rf.resumeContact(1400));
        assertFalse(rf.canDeliver(1400)); assertFalse(rf.claim(1400)); assertEquals("本次交易已明确结束", rf.deliveryBlock(1400));
    }
    @Test public void longHistoricalPhaseRetainsItsShortDiscriminatingTail() {
        int[] commands = {0x26, 0x9320, 0x9370, 0x50, 0x26, 0x9320, 0x9370, 0x50, 0x52, 0x60};
        var result = ReaderProfileMatcher.analyze(phase(10000, 0x52, 0x60), history("B", phase(10000, commands)));
        assertEquals("B", result.aid()); assertTrue(result.evidenceReady());
    }
    @Test public void shortTailCanUseTimingDispersionFromLongIndependentHistory() {
        int[] commands = {0x26, 0x9320, 0x9370, 0x50, 0x26, 0x9320, 0x9370, 0x50, 0x52, 0x60};
        var profiles = List.of(new ReaderProfileMatcher.Profile("B", phase(10000, commands), true, 1000, "one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE),
            new ReaderProfileMatcher.Profile("B", phase(11000, commands), true, 21000, "two", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        var result = ReaderProfileMatcher.analyze(phase(10500, 0x52, 0x60), profiles);
        assertEquals("B", result.aid()); assertTrue(result.evidenceReady());
    }
    @Test public void tailWindowsNeverJoinAcrossARealPhaseBoundary() {
        var split = new ArrayList<>(phase(10000, 0x26, 0x9320, 0x9370, 0x50, 0x26, 0x9320, 0x9370, 0x50, 0x52));
        split.add(new ReaderProfileMatcher.Event(100, 16, 0)); split.add(new ReaderProfileMatcher.Event(101, 9, 1000, 0x60));
        assertEquals("", ReaderProfileMatcher.analyze(phase(10000, 0x52, 0x60), history("B", split)).aid());
    }
    @Test public void protocolPatternStorageIsBoundedEvenForLongPhases() {
        List<ReaderProfileMatcher.Event> events = new ArrayList<>(); int[] cycle = {0x26, 0x60, 0x50, 0x61};
        for (int i = 0; i < 1000; i++) events.add(new ReaderProfileMatcher.Event(101, 9, 1000L + i * 1100, cycle[i % cycle.length]));
        var patterns = ProtocolFeatures.patterns(events);
        assertTrue(patterns.size() <= 16); assertTrue(patterns.stream().allMatch(p -> p.keys().size() <= 8));
    }
    private static List<ReaderProfileMatcher.Event> opaque(boolean uniform, int... kinds) {
        List<ReaderProfileMatcher.Event> events = new ArrayList<>(); long micros = 1000;
        for (int i = 0; i < kinds.length; i++) {
            events.add(new ReaderProfileMatcher.Event(103, kinds[i], micros)); micros += uniform ? 1000 : (i + 1) * 1000L;
        }
        return events;
    }
    @Test public void opaqueCompatibilityNeedsNonrepeatingPhasesAndAHistoricalTimingShape() {
        var measured = opaque(false, 9, 8, 12, 9, 24, 25);
        var qualified = ReaderProfileMatcher.analyze(measured, history("B", measured));
        assertEquals("B", qualified.aid()); assertEquals(Integer.valueOf(95), qualified.scores().get("B"));
        assertFalse(qualified.evidenceReady());
        for (var weak : List.of(opaque(true, 9, 12, 9, 12), opaque(true, 9, 8, 12, 9, 24, 25), opaque(false, 9, 8, 12, 9, 8, 12))) {
            var result = ReaderProfileMatcher.analyze(weak, history("B", weak));
            assertEquals("", result.aid()); assertFalse(result.evidenceReady()); assertEquals(Integer.valueOf(80), result.scores().get("B"));
        }
    }
    @Test public void explorerResumesExistingAttemptWithoutGrantingSelectionOrLosingNextRealOff() {
        TapExplorer explorer = new TapExplorer(); assertFalse(explorer.resumeContact(1000));
        var scene = new SmartEngine.Frame(Map.of(), Set.of(), 1000, 9);
        explorer.begin(1000, "A", scene, false); explorer.off(1200);
        assertFalse(explorer.resumeContact(999)); assertTrue(explorer.resumeContact(1250));
        assertFalse(explorer.retrying()); explorer.off(20000); explorer.begin(21000, "A", scene, false);
        assertTrue(explorer.retrying()); assertEquals("B", explorer.next(21350, "A", List.of("A", "B"), scene, false, false));
        explorer.attempted("B"); explorer.off(21500); assertTrue(explorer.resumeContact(21550));
        assertEquals("", explorer.next(21551, "B", List.of("A", "B"), scene, false, false));
        assertEquals(2, explorer.attempts()); explorer.success(); explorer.off(21600); explorer.resumeContact(21650);
        assertFalse(explorer.retrying());
    }
    @Test public void stRequestShapeKeepsEveryOperandAndKeyClassWithoutInventingSectorOrResult() {
        for (int kind : new int[]{9, 25}) for (int tech : new int[]{1, 3})
            for (int opcode : new int[]{0x60, 0x61}) for (int operand : new int[]{0, 7, 0x7f, 0x80, 255}) {
            byte[] packet = Repair065Test.packet(kind, tech, new byte[]{(byte)opcode, (byte)operand}, 1000);
            var batch = NativeLx.parse(packet.length, packet);
            assertTrue(batch.recognized()); assertFalse(batch.malformed());
            assertEquals(0x10000 | opcode << 8 | operand, batch.events().get(0).command());
            assertFalse(ProtocolFeatures.accessCommand(batch.events().get(0).command()));
        }
    }
    @Test public void stRequestShapeRejectsOtherLengthsTransmitAndUnprovedCrcLayouts() {
        for (byte[] data : new byte[][]{{0x60}, {0x60, 1, 2}, {0x60, 1, 2, 3}, {0x61, 1, 2, 3, 4, 5, 6, 7}}) {
            byte[] packet = Repair065Test.packet(9, 3, data, 1000);
            assertEquals(0, NativeLx.parse(packet.length, packet).events().get(0).command());
        }
        for (int[] format : new int[][]{{8, 3}, {12, 3}, {9, 7}, {25, 9}}) {
            byte[] packet = Repair065Test.packet(format[0], format[1], new byte[]{0x60, 1}, 1000);
            assertEquals(0, NativeLx.parse(packet.length, packet).events().get(0).command());
        }
        byte[] spare = Repair065Test.packet(9, 3, new byte[]{0x60, 1, 2}, 1000); spare[13] = 2;
        assertEquals(0, NativeLx.parse(spare.length, spare).events().get(0).command());
        byte[] shortBody = Repair065Test.packet(9, 3, new byte[]{0x60}, 1000); shortBody[13] = 2;
        assertEquals(0, NativeLx.parse(shortBody.length, shortBody).events().get(0).command());
    }
    @Test public void exactRequestShapesUseTwoExplicitPassiveContacts() {
        var request = phase(12000, 0x52, 0x16007);
        var result = ReaderProfileMatcher.analyze(request, history("A", request));
        assertEquals(Integer.valueOf(98), result.scores().get("A")); assertEquals("A", result.aid()); assertTrue(result.evidenceReady());
        ReaderCandidates candidates = new ReaderCandidates(); candidates.replace(result.scores(), "one", 1, 1000, result.evidenceReady());
        assertEquals("A", candidates.choose(Set.of("A", "B"), 1700));
        var old = history("A", request).stream().map(p -> new ReaderProfileMatcher.Profile(p.aid(), p.events(),
            p.settled(), p.wall(), p.contact(), EvidenceIdentity.Origin.UNATTRIBUTED)).toList();
        var rejected = ReaderProfileMatcher.analyze(request, old);
        assertTrue(rejected.scores().isEmpty()); assertEquals("", rejected.aid()); assertFalse(rejected.evidenceReady());
    }
    @Test public void opcodeOnlyHistoryIsRetainedAsWeakCompatibilityInBothDirections() {
        var detailed = phase(12000, 0x52, 0x16000); var legacy = phase(12000, 0x52, 0x60);
        for (var result : List.of(ReaderProfileMatcher.analyze(detailed, history("A", legacy)),
                ReaderProfileMatcher.analyze(legacy, history("A", detailed)))) {
            assertEquals(Integer.valueOf(80), result.scores().get("A")); assertEquals("", result.aid()); assertFalse(result.evidenceReady());
        }
        assertEquals(0x60, legacy.get(1).command()); assertEquals(0x16000, detailed.get(1).command());
    }
    @Test public void operandAndKeyClassConflictsCannotFallBackToTheLongPublicPrefix() {
        var stored = phase(10000, 0x26, 0x9320, 0x9370, 0x16007);
        for (int other : new int[]{0x16008, 0x16107}) {
            var current = phase(10000, 0x26, 0x9320, 0x9370, other);
            assertTrue(ProtocolFeatures.requestConflict(current, stored)); assertEquals(0, ReaderProfileMatcher.match(current, stored));
            assertFalse(ProtocolFeatures.sameFamily(current, stored));
            assertTrue(ReaderProfileMatcher.analyze(current, history("A", stored)).scores().isEmpty());
        }
    }
    @Test public void laterRequestConflictVetoesOldBestButAStoredMatchingPhaseResolvesIt() {
        var first = phase(10000, 0x26, 0x9320, 0x9370, 0x16007); var later = phase(10000, 0x52, 0x16008);
        var current = new ArrayList<>(first); current.add(new ReaderProfileMatcher.Event(100, 16, 0)); current.addAll(later);
        var old = new ArrayList<>(first); old.add(new ReaderProfileMatcher.Event(100, 16, 0)); old.addAll(phase(10000, 0x52, 0x16007));
        assertEquals(0, ReaderProfileMatcher.match(current, old));
        assertTrue(ReaderProfileMatcher.analyze(current, history("A", old)).scores().isEmpty());
        assertFalse(ProtocolFeatures.requestConflict(current, current));
        var known = ReaderProfileMatcher.analyze(current, history("A", current));
        assertEquals(Integer.valueOf(100), known.scores().get("A")); assertEquals("A", known.aid()); assertTrue(known.evidenceReady());
    }
    @Test public void aLegacyWildcardCannotRestoreADetailedConflictingCandidate() {
        var current = phase(10000, 0x52, 0x16008);
        var profiles = new ArrayList<>(history("A", phase(10000, 0x52, 0x16007)));
        profiles.addAll(history("B", phase(10000, 0x52, 0x60)));
        var result = ReaderProfileMatcher.analyze(current, profiles);
        assertFalse(result.scores().containsKey("A")); assertEquals(Integer.valueOf(80), result.scores().get("B"));
        assertEquals("", result.aid()); assertFalse(result.evidenceReady());
    }
    private static List<ReaderProfileMatcher.Event> oneInsertedPoll(long gap) {
        return List.of(new ReaderProfileMatcher.Event(101, 9, 1000, 0x9320),
            new ReaderProfileMatcher.Event(101, 9, 1000 + gap, 0x9370),
            new ReaderProfileMatcher.Event(101, 9, 1000 + gap + gap / 2, 0x26),
            new ReaderProfileMatcher.Event(101, 9, 1000 + gap * 2, 0x60));
    }
    @Test public void oneInteriorPublicPollPreservesMatureMatchingAndRealAnchorTiming() {
        var stored = phase(1000, 0x9320, 0x9370, 0x60); var inserted = oneInsertedPoll(1000);
        assertEquals(3, ProtocolFeatures.strict(inserted, stored, true));
        var result = ReaderProfileMatcher.analyze(inserted, history("A", stored));
        assertEquals("A", result.aid()); assertTrue(result.evidenceReady()); assertEquals(2, result.hits().get(0).support());
        assertEquals("A", ReaderProfileMatcher.analyze(stored, history("A", inserted)).aid());
    }
    @Test public void insertedPollUsesIndependentHistoricalTimingDispersion() {
        var profiles = List.of(new ReaderProfileMatcher.Profile("A", phase(1000, 0x9320, 0x9370, 0x60), true, 1000, "one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE),
            new ReaderProfileMatcher.Profile("A", phase(1300, 0x9320, 0x9370, 0x60), true, 21000, "two", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        // The pair remains within the 25% cohort radius measured from its larger anchor.
        var result = ReaderProfileMatcher.analyze(oneInsertedPoll(1150), profiles);
        assertEquals("A", result.aid()); assertTrue(result.evidenceReady());
        var sameContact = new ReaderProfileMatcher.Profile("A", oneInsertedPoll(1150), true, 1000, "one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE);
        assertFalse(ReaderProfileMatcher.analyze(oneInsertedPoll(1150), List.of(sameContact, sameContact)).evidenceReady());
    }
    @Test public void elasticAlignmentCannotDropTwoPollsOrACompetingAccessCommand() {
        var stored = phase(1000, 0x9320, 0x9370, 0x60);
        var twoPolls = phase(500, 0x9320, 0x26, 0x9370, 0x52, 0x60);
        var otherAccess = phase(1000, 0x9320, 0x61, 0x9370, 0x60);
        for (var current : List.of(twoPolls, otherAccess)) {
            assertEquals(0, ProtocolFeatures.strict(current, stored, true));
            assertFalse(ReaderProfileMatcher.analyze(current, history("A", stored)).evidenceReady());
        }
    }
    @Test public void elasticAlignmentCannotSpliceAcrossRfOffOrPromoteOnlyPublicTokens() {
        var stored = phase(1000, 0x9320, 0x9370, 0x60);
        var split = new ArrayList<>(oneInsertedPoll(1000)); split.add(2, new ReaderProfileMatcher.Event(100, 17, 2200));
        assertEquals(0, ProtocolFeatures.strict(split, stored, true));
        assertFalse(ReaderProfileMatcher.analyze(split, history("A", stored)).evidenceReady());
        var publicOnly = phase(1000, 0x26, 0x9320, 0x52, 0x9370);
        assertFalse(ReaderProfileMatcher.analyze(publicOnly, history("A", publicOnly)).evidenceReady());
    }
    @Test public void insertedPollCannotHideARequestOperandConflict() {
        var stored = phase(1000, 0x9320, 0x9370, 0x16007);
        var current = new ArrayList<>(oneInsertedPoll(1000));
        current.set(3, new ReaderProfileMatcher.Event(101, 9, 3000, 0x16008));
        assertTrue(ProtocolFeatures.requestConflict(current, stored)); assertEquals(0, ReaderProfileMatcher.match(current, stored));
    }
}
