package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic request shapes, never captured access credentials or reader outcomes. */
public class ProtocolRequests098Test {
    private static ReaderProfileMatcher.Event e(int command, long micros) {
        return new ReaderProfileMatcher.Event(103, 9, micros, command);
    }
    private static List<ReaderProfileMatcher.Event> unit(int operand) {
        return List.of(e(0x52, 1000), e(0x16000 + operand, 21000));
    }
    private static ReaderProfileMatcher.Profile trial(String aid, int operand) {
        return new ReaderProfileMatcher.Profile(aid, unit(operand), false, 1000,
            "prior:" + aid, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    @Test public void pollingRunKeepsLastRealPollAsTheFollowingRequestAnchor() {
        for (int polls : new int[]{2, 3, 20, 50}) {
            List<ReaderProfileMatcher.Event> current = new ArrayList<>();
            for (int i = 0; i < polls; i++) current.add(e(0x52, 1000 + i * 10000L));
            current.add(e(0x16007, 21000 + (polls - 1) * 10000L));
            assertEquals(2, ProtocolFeatures.strictRequests(current, unit(7)));
            assertEquals("A", ReaderProfileMatcher.trialCandidate(current, List.of(trial("A", 7)), List.of(), "new", 2000));
            assertEquals("A", ReaderProfileMatcher.completeRequestCandidate(current, List.of(trial("A", 7), trial("B", 8)),
                List.of(), "new", 2000, Set.of("A", "B")));
        }
    }
    @Test public void aTrailingPollingRunKeepsItsFirstReceiveIntervalToo() {
        var current = List.of(e(0x16007, 1000), e(0x52, 21000), e(0x52, 31000), e(0x52, 41000));
        var pattern = ProtocolFeatures.patterns(current).get(0);
        assertEquals(List.of(0x36007, 0x20052, 0x20052), pattern.keys());
        assertEquals(List.of(20000L, 20000L), pattern.gaps());
        assertFalse("A trailing poll cannot replace the missing leading request anchor",
            ProtocolFeatures.hasCompleteRequestPhase(current));
    }
    @Test public void repeatedAccessRequestsRemainVisibleAndCannotBecomeOneShortRequest() {
        var extra = List.of(e(0x52, 1000), e(0x16007, 21000), e(0x16007, 41000));
        assertEquals(List.of(0x20052, 0x36007, 0x36007), ProtocolFeatures.patterns(extra).get(0).keys());
        assertFalse(ProtocolFeatures.completeRequestMatch(extra, unit(7)));
        assertFalse(ReaderProfileMatcher.sameTrialProtocol(extra, unit(7)));
        assertFalse(ReaderProfileMatcher.sameTrialProtocol(unit(7), extra));
    }
    @Test public void wholeRequestsSeparatedByPublicPollingRemainTheSameTrial() {
        var repeated = List.of(e(0x52, 1000), e(0x16007, 21000), e(0x52, 41000),
            e(0x52, 51000), e(0x52, 61000), e(0x16007, 81000));
        assertTrue(ProtocolFeatures.completeRequestMatch(repeated, unit(7)));
        assertTrue(ProtocolFeatures.completeRequestMatch(unit(7), repeated));
        assertTrue(ReaderProfileMatcher.sameTrialProtocol(repeated, unit(7)));
        assertEquals("A", ReaderProfileMatcher.trialCandidate(repeated, List.of(trial("A", 7), trial("B", 8)),
            List.of(), "new", 2000));
        for (var foreign : List.of(e(0x16008, 81000), e(0x16007, 82000))) {
            var mismatch = new ArrayList<>(repeated); mismatch.set(mismatch.size() - 1, foreign);
            assertFalse(ProtocolFeatures.completeRequestMatch(mismatch, unit(7)));
        }
    }
    @Test public void requestOriginAndCompetingCardStillControlReadiness() {
        var current = List.of(e(0x52, 1000), e(0x52, 11000), e(0x16007, 31000));
        var ambiguous = List.of(trial("A", 7), trial("B", 7));
        assertEquals("", ReaderProfileMatcher.trialCandidate(current, ambiguous, List.of(), "new", 2000));
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(current, ambiguous, List.of(), "new", 2000, Set.of("A", "B")));
        assertFalse(ReaderProfileMatcher.analyze(current, ambiguous, "new").evidenceReady());
        assertEquals("", ReaderProfileMatcher.explicitReference(current, ambiguous, "A"));
    }
    @Test public void repeatedWholeRequestsKeepOneExplicitContactAndItsTeacherReference() {
        var repeated = List.of(e(0x52, 1000), e(0x16007, 21000), e(0x52, 100000), e(0x16007, 120000));
        for (var origin : List.of(EvidenceIdentity.Origin.MANUAL, EvidenceIdentity.Origin.NATIVE_RESULT)) {
            var teacher = new ReaderProfileMatcher.Profile("A", unit(7), true, 1000, "prior:explicit", origin);
            var result = ReaderProfileMatcher.analyze(repeated, List.of(teacher), "current");
            assertEquals("A", result.aid()); assertTrue(result.evidenceReady());
            assertEquals(1, result.hits().size()); assertEquals(1, result.hits().get(0).support());
            assertEquals("prior:explicit", ReaderProfileMatcher.explicitReference(repeated, List.of(teacher), "A"));
            assertEquals("", ReaderProfileMatcher.analyze(repeated, List.of(teacher), teacher.contact()).aid());
            var rival = new ReaderProfileMatcher.Profile("B", unit(7), true, 1000, "prior:rival", origin);
            assertEquals("", ReaderProfileMatcher.analyze(repeated, List.of(teacher, rival), "current").aid());
            assertEquals("", ReaderProfileMatcher.explicitReference(repeated, List.of(teacher, rival), "A"));
        }
    }
    @Test public void anExplicitTeacherCannotExplainAnExtraUnanchoredOrConflictingAccess() {
        for (var origin : List.of(EvidenceIdentity.Origin.MANUAL, EvidenceIdentity.Origin.NATIVE_RESULT)) {
            var teacher = new ReaderProfileMatcher.Profile("A", unit(7), true, 1000, "prior:explicit", origin);
            for (var invalid : List.of(
                    List.of(e(0x52, 1000), e(0x16007, 21000), e(0x16007, 41000)),
                    List.of(e(0x52, 1000), e(0x16007, 21000), e(0x52, 100000), e(0x16008, 120000)),
                    List.of(e(0x52, 1000), e(0x16007, 21000), e(0x52, 100000), e(0x16007, 121000)))) {
                var result = ReaderProfileMatcher.analyze(invalid, List.of(teacher), "current");
                assertEquals("", result.aid()); assertFalse(result.evidenceReady());
                assertEquals("", ReaderProfileMatcher.explicitReference(invalid, List.of(teacher), "A"));
            }
        }
    }
}
