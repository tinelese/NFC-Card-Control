package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher.*;

/** 0.9.20 export: only the printed command vectors are measured evidence.
 * Extra fields, timing mutations and rivals below are labelled counterexamples. */
public class Protocol0921Test {
    private static Event rx(int command, long micros) {
        return new Event(command == 0x26 || command == 0x52 ? 101 : 103, 25, micros, command);
    }
    private static List<Event> company(long first, long between, long second) {
        return List.of(rx(0x26, 0), rx(0x1602c, first), rx(0x26, first + between),
            rx(0x1602c, first + between + second));
    }
    private static List<Event> stored() { return company(4817, 4787, 1681); }
    private static Profile trial(String aid, List<Event> events) {
        return new Profile(aid, events, false, 1000, "prior:" + aid, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private static RequestDecision decision(List<Event> current, List<Profile> profiles) {
        return completeRequestDecision(current, profiles, List.of(), "current", 2000, Set.of("company", "vehicle"));
    }
    private static List<Profile> profiles() {
        return List.of(trial("company", stored()), trial("vehicle", List.of(rx(0x52, 0), rx(0x16027, 4690))));
    }
    @Test public void printedFirstPairTrialsAsOneUnitWithoutCompletingTheTwoPairTemplate() {
        var current = List.of(rx(0x26, 45012), rx(0x1602c, 49860));
        assertTrue(ProtocolFeatures.compatibleRequestPrefix(current, stored()));
        assertFalse(ProtocolFeatures.completeRequestMatch(current, stored()));
        assertEquals(RequestReason.FIRST_REQUEST_UNIT_TRIAL, decision(current, profiles()).reason());
        assertEquals("company", decision(current, profiles()).aid());
    }
    @Test public void printedPostSwitchFourCommandsMatchEveryOriginalMeasuredInterval() {
        var current = List.of(rx(0x26, 1882494249), rx(0x1602c, 1882499095),
            rx(0x26, 1882503977), rx(0x1602c, 1882505663));
        assertTrue(ProtocolFeatures.completeRequestMatch(current, stored()));
        var match = decision(current, profiles());
        assertEquals("company", match.aid()); assertEquals(RequestReason.EXACT_MATCH, match.reason());
        assertFalse(analyze(current, profiles(), "current").evidenceReady());
    }
    @Test public void eachIntervalIncludingTheInterRequestGapRemainsMandatory() {
        for (var changed : List.of(company(5050, 4787, 1681), company(4817, 5010, 1681), company(4817, 4787, 1900))) {
            assertFalse(ProtocolFeatures.completeRequestMatch(changed, stored()));
            assertEquals("", decision(changed, profiles()).aid());
        }
    }
    @Test public void realFieldBoundaryCannotSpliceTheFirstAndSecondPairs() {
        var split = new ArrayList<>(stored().subList(0, 2));
        split.add(new Event(100, 17, 6000)); split.add(new Event(100, 16, 6100));
        split.addAll(stored().subList(2, 4));
        assertFalse(ProtocolFeatures.completeRequestMatch(split, stored()));
        ProtocolTrace trace = new ProtocolTrace(); split.forEach(trace::add);
        assertFalse(ProtocolFeatures.completeRequestMatch(trace.snapshot(), stored()));
        assertEquals("", decision(split, profiles()).aid());
    }
    @Test public void missingAnchorExtraAccessAndDifferentOperandRemainRejected() {
        var extra = new ArrayList<>(stored()); extra.add(rx(0x1602c, 14000));
        var other = new ArrayList<>(stored()); other.set(3, rx(0x1602d, 11285));
        for (var changed : List.of(stored().subList(1, 4), extra, other)) {
            assertFalse(ProtocolFeatures.completeRequestMatch(changed, stored()));
            assertEquals("", decision(changed, profiles()).aid());
        }
    }
    @Test public void publicPollingAndHaltCannotCreateACompleteRequest() {
        var noise = List.of(new Event(100, 16, 0), rx(0x26, 603), new Event(100, 17, 831),
            new Event(100, 16, 896), rx(0x26, 1045), rx(0x50, 2713));
        assertFalse(ProtocolFeatures.hasCompleteRequestPhase(noise));
        assertEquals(RequestReason.INCOMPLETE_REQUEST, decision(noise, profiles()).reason());
        assertEquals("", decision(noise, profiles()).aid());
    }
    @Test public void knownRivalWithTheSameFullRequestBlocksUniqueTrial() {
        var conflict = List.of(trial("company", stored()), trial("vehicle", stored()));
        var result = decision(company(4846, 4882, 1686), conflict);
        assertEquals(RequestReason.COMPETING_REQUEST, result.reason());
        assertEquals(Set.of("company", "vehicle"), result.conflictingAids()); assertEquals("", result.aid());
    }
}
