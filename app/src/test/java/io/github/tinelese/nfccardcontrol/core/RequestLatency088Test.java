package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class RequestLatency088Test {
    private static List<ReaderProfileMatcher.Event> phase(int operand) {
        return List.of(new ReaderProfileMatcher.Event(101,9,1000,0x52),
            new ReaderProfileMatcher.Event(101,9,21000,0x16000+operand));
    }
    private static ReaderProfileMatcher.Profile trial(String aid,int operand,String contact) {
        return new ReaderProfileMatcher.Profile(aid,phase(operand),false,1000,contact,EvidenceIdentity.Origin.UNATTRIBUTED,true);
    }
    @Test public void exactKnownRequestCanExecuteImmediatelyWithoutBecomingAConfirmedLabel() {
        var history=List.of(trial("A",7,"one"),trial("B",8,"two"));
        assertTrue(ReaderProfileMatcher.completeTrialMatch(phase(8),history,List.of(),"B","new",3000,Set.of("A","B")));
        ReaderCandidates candidates=new ReaderCandidates();
        candidates.replace(Map.of("B",95),"new",1,1000,false,true, 1000, 1000, 1000, Set.of("A", "B"), Set.of(), -1);
        assertEquals(0,candidates.activationDelay("B",Set.of("A","B"),1000));
        assertEquals(0,candidates.activationDelay("B",Set.of("A","B"),1219));
        assertEquals(0,candidates.activationDelay("B",Set.of("A","B"),1220));
        assertFalse(candidates.ready("B",Set.of("A","B"),1220));
    }
    @Test public void unknownCardsRemainUnknownWhileKnownRivalsExpiredAndSameContactRejectFastTrial() {
        var known=trial("B",8,"two");
        // 0.9.13: absence of A's template cannot veto B's known whole request.
        assertTrue(ReaderProfileMatcher.completeTrialMatch(phase(8),List.of(known),List.of(),"B","new",3000,Set.of("A","B")));
        assertFalse(ReaderProfileMatcher.completeTrialMatch(phase(8),List.of(known,trial("A",8,"one")),List.of(),"B","new",3000,Set.of("A","B")));
        var all=List.of(known,trial("A",7,"one"));
        assertFalse(ReaderProfileMatcher.completeTrialMatch(phase(8),all,List.of(),"B","two",3000,Set.of("A","B")));
        assertFalse(ReaderProfileMatcher.completeTrialMatch(phase(8),all,List.of(),"B","new",9*86400000L,Set.of("A","B")));
    }
    @Test public void partialPhaseLooseTimingAndOperandConflictNeverCountAsComplete() {
        var complete=new ArrayList<>(phase(8));complete.add(new ReaderProfileMatcher.Event(101,9,41000,0x16109));
        assertFalse(ProtocolFeatures.completeRequestMatch(phase(8),complete));
        assertTrue(ProtocolFeatures.completeRequestMatch(complete,complete));
        assertFalse(ProtocolFeatures.completeRequestMatch(phase(7),phase(8)));
        assertFalse(ProtocolFeatures.completeRequestMatch(List.of(phase(8).get(0),
            new ReaderProfileMatcher.Event(101,9,25000,0x16008)),phase(8)));
    }
    @Test public void completenessWithdrawalStaleGapAndNewContactInvalidateTheOldLease() {
        ReaderCandidates c=new ReaderCandidates();var eligible=Set.of("A","B");
        c.replace(Map.of("B",95),"first",1,1000,false,true, 1000, 1000, 1000, Set.of("A", "B"), Set.of(), -1);var lease=c.lease(eligible,1100);
        c.replace(Map.of("B",95),"first",2,1100,false,false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertFalse(c.valid(lease,eligible,1100));assertEquals(550,c.activationDelay("B",eligible,1100));
        c.replace(Map.of("B",95),"first",3,1110,false,true, 1110, 1110, 1110, Set.of("A", "B"), Set.of(), -1);assertEquals(0,c.activationDelay("B",eligible,1110));
        var beforeGap=c.lease(eligible,1200);
        c.replace(Map.of("B",95),"first",3,3000,false,true, 3000, 3000, 3000, Set.of("A", "B"), Set.of(), -1);assertEquals(0,c.activationDelay("B",eligible,3000));
        assertFalse(c.valid(beforeGap,eligible,3000));
        c.replace(Map.of("B",95),"second",1,3300,false,true, 3300, 3300, 3300, Set.of("A", "B"), Set.of(), -1);assertEquals(0,c.activationDelay("B",eligible,3300));
        c.replace(Map.of(),"second",2,3400,false,false, -1, -1, -1, Set.of(), Set.of(), -1);assertEquals(-1,c.activationDelay("B",eligible,3500));
    }
}
