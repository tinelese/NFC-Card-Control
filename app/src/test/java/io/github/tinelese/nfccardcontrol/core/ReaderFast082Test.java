package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** A labelled exchange can be remembered once without inventing a reader result. */
public class ReaderFast082Test {
    private static List<ReaderProfileMatcher.Event> phase(int... commands) {
        List<ReaderProfileMatcher.Event> events = new ArrayList<>();
        for (int i = 0; i < commands.length; i++) events.add(new ReaderProfileMatcher.Event(101, 9, 1000 + i * 20000, commands[i]));
        return events;
    }
    private static ReaderProfileMatcher.Profile profile(String aid, List<ReaderProfileMatcher.Event> events,
                                                         String contact, EvidenceIdentity.Origin origin) {
        return new ReaderProfileMatcher.Profile(aid, events, true, 1000, contact, origin);
    }
    @Test public void oneExplicitSettledTargetIsReadyOnTheNextContact() {
        for (var origin : List.of(EvidenceIdentity.Origin.MANUAL, EvidenceIdentity.Origin.NATIVE_RESULT))
            for (var events : List.of(phase(0x52, 0x60), phase(0x52, 0x16007))) {
                var p = profile("A", events, "first", origin);
                var next = ReaderProfileMatcher.analyze(events, List.of(p), "second");
                assertEquals("A", next.aid()); assertTrue(next.evidenceReady());
                assertEquals(1, next.hits().get(0).support());
                assertEquals("", ReaderProfileMatcher.analyze(events, List.of(p), "first").aid());
            }
    }
    @Test public void passiveNeedsTwoContactsAndLegacyOrControlledRowsNeverMature() {
        var events = phase(0x52, 0x60);
        for (var origin : EvidenceIdentity.Origin.values()) {
            var first = profile("A", events, "one", origin);
            var second = profile("A", events, "two", origin);
            if (origin == EvidenceIdentity.Origin.MANUAL || origin == EvidenceIdentity.Origin.NATIVE_RESULT) continue;
            assertEquals("", ReaderProfileMatcher.analyze(events, List.of(first)).aid());
            var result = ReaderProfileMatcher.analyze(events, List.of(first, second));
            boolean eligible = origin == EvidenceIdentity.Origin.PASSIVE;
            assertEquals(eligible ? "A" : "", result.aid()); assertEquals(eligible, result.evidenceReady());
        }
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, new ReaderProfileMatcher.Profile("A", events).origin());
    }
    @Test public void explicitLabelStillRequiresSettledRealContactAndWallTime() {
        var events = phase(0x52, 0x60);
        for (var p : List.of(new ReaderProfileMatcher.Profile("A", events, false, 1000, "one", EvidenceIdentity.Origin.MANUAL),
                new ReaderProfileMatcher.Profile("A", events, true, 0, "one", EvidenceIdentity.Origin.MANUAL),
                new ReaderProfileMatcher.Profile("A", events, true, 1000, "", EvidenceIdentity.Origin.MANUAL)))
            assertEquals("", ReaderProfileMatcher.analyze(events, List.of(p)).aid());
    }
    @Test public void requestFingerprintNeedsTheExactOperandAndCannotBorrowLegacyOpcode() {
        var stored = phase(0x26, 0x9320, 0x9370, 0x16007);
        var p = profile("A", stored, "one", EvidenceIdentity.Origin.MANUAL);
        for (int different : new int[]{0x16008, 0x16107, 0x60}) {
            var result = ReaderProfileMatcher.analyze(phase(0x26, 0x9320, 0x9370, different), List.of(p));
            assertEquals("", result.aid()); assertFalse(result.evidenceReady());
        }
        assertFalse("A request shape is not an authentication result", ProtocolFeatures.accessCommand(0x16007));
        var legacy = profile("A", phase(0x52, 0x60), "one", EvidenceIdentity.Origin.MANUAL);
        assertEquals("", ReaderProfileMatcher.analyze(phase(0x52, 0x16007), List.of(legacy)).aid());
    }
    @Test public void twoTypedPassiveRequestContactsBecomeProtocolSupportButNeverATeacher() {
        var events = phase(0x52, 0x16007);
        var profiles = List.of(profile("A", events, "one", EvidenceIdentity.Origin.PASSIVE),
            profile("A", events, "two", EvidenceIdentity.Origin.PASSIVE));
        var result = ReaderProfileMatcher.analyze(events, profiles);
        assertEquals("A", result.aid()); assertTrue(result.evidenceReady()); assertEquals(2, result.hits().get(0).support());
        assertEquals("", ReaderProfileMatcher.explicitReference(events, profiles, "A"));
    }
    @Test public void firstTypedPassiveRequestMayBeTriedButRepeatedRowsCannotGrantReadiness() {
        var events = phase(0x52, 0x16007);
        var first = profile("A", events, "one", EvidenceIdentity.Origin.PASSIVE);
        for (var history : List.of(List.of(first), List.of(first, first),
                List.of(first, new ReaderProfileMatcher.Profile("A", events, true, 0, "two", EvidenceIdentity.Origin.PASSIVE)),
                List.of(first, new ReaderProfileMatcher.Profile("A", events, true, 1000, "", EvidenceIdentity.Origin.PASSIVE)),
                List.of(first, new ReaderProfileMatcher.Profile("A", events, false, 1000, "two", EvidenceIdentity.Origin.PASSIVE)))) {
            var result = ReaderProfileMatcher.analyze(events, history);
            assertEquals("A", result.aid()); assertFalse(result.evidenceReady());
            assertEquals(1,result.hits().get(0).support());
        }
    }
    @Test public void legacyUnknownAndControlledRequestOriginsCannotSupplyTheSecondPassiveSupport() {
        var events = phase(0x52, 0x16007);
        var first = profile("A", events, "one", EvidenceIdentity.Origin.PASSIVE);
        for (var origin : List.of(EvidenceIdentity.Origin.MODEL, EvidenceIdentity.Origin.EXPLORATION,
                EvidenceIdentity.Origin.UNATTRIBUTED, EvidenceIdentity.Origin.READER_REFERENCE)) {
            var other = profile("A", events, "two", origin);
            for (var history : List.of(List.of(first, other), List.of(other, profile("A", events, "three", origin)))) {
                var result = ReaderProfileMatcher.analyze(events, history);
                assertEquals(history.contains(first) ? "A" : "", result.aid()); assertFalse(result.evidenceReady());
            }
        }
        var missingOrigin = new ReaderProfileMatcher.Profile("A", events, true, 1000, "two");
        assertEquals("A", ReaderProfileMatcher.analyze(events, List.of(first, missingOrigin)).aid());
        var opcodeOnly = profile("A", phase(0x52, 0x60), "two", EvidenceIdentity.Origin.PASSIVE);
        assertEquals("A", ReaderProfileMatcher.analyze(events, List.of(first, opcodeOnly)).aid());
    }
    @Test public void twoPassiveContactsCannotConvertPollingConflictingOperandsOrLooseTimingIntoEvidence() {
        var events = phase(0x26, 0x9320, 0x9370, 0x16007);
        var history = List.of(profile("A", events, "one", EvidenceIdentity.Origin.PASSIVE),
            profile("A", events, "two", EvidenceIdentity.Origin.PASSIVE));
        for (var current : List.of(phase(0x26, 0x9320, 0x9370, 0x16008), phase(0x26, 0x9320, 0x9370, 0x16107))) {
            var result = ReaderProfileMatcher.analyze(current, history);
            assertEquals("", result.aid()); assertFalse(result.evidenceReady());
        }
        var shortRequest = phase(0x52, 0x16007);
        var mixed = List.of(profile("A", shortRequest, "one", EvidenceIdentity.Origin.PASSIVE),
            profile("A", phase(0x52, 0x16008), "two", EvidenceIdentity.Origin.PASSIVE));
        assertEquals("A", ReaderProfileMatcher.analyze(shortRequest, mixed).aid());
        assertFalse(ReaderProfileMatcher.analyze(shortRequest,mixed).evidenceReady());
        var strictHistory = List.of(profile("A", shortRequest, "one", EvidenceIdentity.Origin.PASSIVE),
            profile("A", shortRequest, "two", EvidenceIdentity.Origin.PASSIVE));
        var loose = List.of(new ReaderProfileMatcher.Event(101, 9, 1000, 0x52), new ReaderProfileMatcher.Event(101, 9, 26000, 0x16007));
        assertEquals("", ReaderProfileMatcher.analyze(loose, strictHistory).aid());
        var polls = phase(0x26, 0x52, 0x26, 0x52);
        assertEquals("", ReaderProfileMatcher.analyze(polls, List.of(profile("A", polls, "one", EvidenceIdentity.Origin.PASSIVE),
            profile("A", polls, "two", EvidenceIdentity.Origin.PASSIVE))).aid());
    }
    @Test public void publicPrefixPollingAndOpaqueTimingNeverUseSingleSampleAdmission() {
        var opaque = List.of(new ReaderProfileMatcher.Event(1, 1, 1000), new ReaderProfileMatcher.Event(1, 2, 11000),
            new ReaderProfileMatcher.Event(1, 4, 41000), new ReaderProfileMatcher.Event(1, 1, 61000),
            new ReaderProfileMatcher.Event(1, 7, 111000), new ReaderProfileMatcher.Event(1, 5, 151000));
        for (var events : List.of(phase(0x26, 0x9320, 0x9370, 0x50), phase(0x26, 0x52, 0x26, 0x52), opaque))
            assertEquals("", ReaderProfileMatcher.analyze(events,
                List.of(profile("A", events, "one", EvidenceIdentity.Origin.MANUAL))).aid());
    }
    @Test public void anotherCardsSpecificAssociationVetoesFastSelectionEvenWithOnlyOnePassiveRow() {
        for (var events : List.of(phase(0x52, 0x60), phase(0x52, 0x16007))) {
            var result = ReaderProfileMatcher.analyze(events, List.of(profile("A", events, "one", EvidenceIdentity.Origin.MANUAL),
                profile("B", events, "two", EvidenceIdentity.Origin.PASSIVE)));
            assertEquals("", result.aid()); assertFalse(result.evidenceReady());
        }
    }
    @Test public void duplicateRowsForOneContactCannotInflateSupportOrHideItsExplicitCorrection() {
        var events = phase(0x52, 0x60);
        var passive = profile("A", events, "one", EvidenceIdentity.Origin.PASSIVE);
        assertEquals("", ReaderProfileMatcher.analyze(events, List.of(passive, passive)).aid());
        var result = ReaderProfileMatcher.analyze(events,
            List.of(passive, profile("A", events, "one", EvidenceIdentity.Origin.MANUAL)));
        assertEquals("A", result.aid()); assertEquals(1, result.hits().get(0).support());
    }
    @Test public void singleTemplateCannotLearnTimingToleranceOrJoinAcrossRfReset() {
        var stored = phase(0x52, 0x16007);
        var changedTiming = List.of(new ReaderProfileMatcher.Event(101, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(101, 9, 25000, 0x16007));
        var split = List.of(stored.get(0), new ReaderProfileMatcher.Event(100, 16, 0), stored.get(1));
        var p = profile("A", stored, "one", EvidenceIdentity.Origin.MANUAL);
        assertEquals("", ReaderProfileMatcher.analyze(changedTiming, List.of(p)).aid());
        assertEquals("", ReaderProfileMatcher.analyze(split, List.of(p)).aid());
    }
    @Test public void boundedHistoryRetainsExplicitTargetAndItsProvenanceBeforeInferredDuplicates() {
        List<ReaderProfileMatcher.Profile> profiles = new ArrayList<>();
        var explicit = profile("A", phase(0x52, 0x16007), "explicit", EvidenceIdentity.Origin.MANUAL);
        profiles.add(explicit);
        for (int i = 0; i < 15; i++) profiles.add(profile("A", phase(0x52, 0x16007), "passive-" + i, EvidenceIdentity.Origin.PASSIVE));
        ReaderProfileMatcher.trim(profiles);
        assertEquals(15, profiles.size()); assertTrue(profiles.contains(explicit));
        assertEquals("A", ReaderProfileMatcher.analyze(explicit.events(), profiles).aid());
    }
    @Test public void crossModalReferenceRequiresAnExplicitTeacherAndUniqueStrictAgreement() {
        var events = phase(0x52, 0x16007);
        var teacher = profile("A", events, "manual-contact", EvidenceIdentity.Origin.MANUAL);
        assertEquals("manual-contact", ReaderProfileMatcher.explicitReference(events, List.of(teacher), "A"));
        assertEquals("", ReaderProfileMatcher.explicitReference(events, List.of(teacher), "B"));
        assertEquals("", ReaderProfileMatcher.explicitReference(phase(0x52, 0x16008), List.of(teacher), "A"));
        assertEquals("", ReaderProfileMatcher.explicitReference(events, List.of(teacher,
            profile("B", events, "passive-contact", EvidenceIdentity.Origin.PASSIVE)), "A"));
        var legacyEvents = phase(0x52, 0x60);
        var inferred = List.of(profile("A", legacyEvents, "one", EvidenceIdentity.Origin.PASSIVE),
            profile("A", legacyEvents, "two", EvidenceIdentity.Origin.PASSIVE));
        assertEquals("A", ReaderProfileMatcher.analyze(legacyEvents, inferred).aid());
        assertEquals("", ReaderProfileMatcher.explicitReference(legacyEvents, inferred, "A"));
    }
    private static ReaderProfileMatcher.Profile trial(String aid, List<ReaderProfileMatcher.Event> events) {
        return new ReaderProfileMatcher.Profile(aid, events, false, 1000, "trial-contact", EvidenceIdentity.Origin.EXPLORATION, true);
    }
    @Test public void trialIsOnlyAttemptOrderingAndNeverMatureSupportOrACrossModalTeacher() {
        var events = phase(0x52, 0x16007); var trial = trial("B", events);
        assertEquals("B", ReaderProfileMatcher.trialCandidate(events, List.of(trial), List.of(), "next", 2000));
        assertEquals("", ReaderProfileMatcher.analyze(events, List.of(trial)).aid());
        assertEquals("", ReaderProfileMatcher.explicitReference(events, List.of(trial), "B"));
        assertFalse(new ReaderProfileMatcher.Profile("B", events, false, 1000, "old", EvidenceIdentity.Origin.EXPLORATION).trialEligible());
    }
    @Test public void trialNeedsAnotherContactExactInformativeShapeAndUnexpiredWallTime() {
        var events = phase(0x52, 0x16007); var trial = trial("B", events);
        assertEquals("", ReaderProfileMatcher.trialCandidate(events, List.of(trial), List.of(), "trial-contact", 2000));
        assertEquals("", ReaderProfileMatcher.trialCandidate(events, List.of(trial), List.of(), "", 2000));
        assertEquals("", ReaderProfileMatcher.trialCandidate(events, List.of(trial), List.of(), "next", 999));
        assertEquals("", ReaderProfileMatcher.trialCandidate(events, List.of(trial), List.of(), "next", 1001 + ReaderProfileMatcher.TRIAL_MAX_AGE_MS));
        assertEquals("", ReaderProfileMatcher.trialCandidate(phase(0x52, 0x16008), List.of(trial), List.of(), "next", 2000));
        var publicPrefix = phase(0x26, 0x9320, 0x9370, 0x50);
        assertEquals("", ReaderProfileMatcher.trialCandidate(publicPrefix, List.of(trial("B", publicPrefix)), List.of(), "next", 2000));
        var loose = List.of(new ReaderProfileMatcher.Event(101, 9, 1000, 0x52), new ReaderProfileMatcher.Event(101, 9, 25000, 0x16007));
        assertEquals("", ReaderProfileMatcher.trialCandidate(loose, List.of(trial), List.of(), "next", 2000));
    }
    @Test public void compatibleCurrentCardVetoesTrialButLegacyMemoryCannotCompete() {
        var events = phase(0x52, 0x16007); var trial = trial("B", events);
        var legacy = List.of(new ReaderProfileMatcher.Event(101, 9, 1000, 0x52), new ReaderProfileMatcher.Event(101, 9, 25000, 0x60));
        assertEquals("B", ReaderProfileMatcher.trialCandidate(events, List.of(trial),
            List.of(profile("A", legacy, "other", EvidenceIdentity.Origin.UNATTRIBUTED)), "next", 2000));
        assertEquals("", ReaderProfileMatcher.trialCandidate(events, List.of(trial),
            List.of(profile("A", legacy, "other", EvidenceIdentity.Origin.PASSIVE)), "next", 2000));
        assertEquals("", ReaderProfileMatcher.trialCandidate(events, List.of(trial, trial("A", events)), List.of(), "next", 2000));
        assertEquals("B", ReaderProfileMatcher.trialCandidate(events, List.of(trial),
            List.of(profile("A", phase(0x52, 0x16008), "other", EvidenceIdentity.Origin.PASSIVE)), "next", 2000));
        assertEquals("", ReaderProfileMatcher.trialCandidate(events, List.of(trial),
            List.of(profile("A", events, "manual", EvidenceIdentity.Origin.MANUAL)), "next", 2000));
    }
    @Test public void trialConstructorRejectsSettledReferenceAndMissingContactProvenance() {
        var events = phase(0x52, 0x16007);
        assertThrows(IllegalArgumentException.class, () -> new ReaderProfileMatcher.Profile("B", events, true, 1000, "contact", EvidenceIdentity.Origin.EXPLORATION, true));
        assertThrows(IllegalArgumentException.class, () -> new ReaderProfileMatcher.Profile("B", events, false, 1000, "contact", EvidenceIdentity.Origin.READER_REFERENCE, true));
        assertThrows(IllegalArgumentException.class, () -> new ReaderProfileMatcher.Profile("B", events, false, 1000, "", EvidenceIdentity.Origin.EXPLORATION, true));
    }
}
