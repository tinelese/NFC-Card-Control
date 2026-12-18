package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class CandidateRevisionTest {
    @Test public void withdrawalAndCardChangesInvalidatePreviouslyGrantedLease() {
        ReaderCandidates r = new ReaderCandidates(); Set<String> aids = Set.of("A", "B");
        r.replace(Map.of("A",95), "scene", 1,1000); var lease = r.lease(aids,1000);
        assertTrue(r.valid(lease,aids,1100));
        r.replace(Map.of(),"scene",2,1100); assertFalse(r.valid(lease,aids,1100));
        r.replace(Map.of("B",95),"scene",3,1200); assertEquals("B",r.choose(aids,1200));
        assertFalse(r.valid(lease,aids,1200));
    }
    @Test public void refreshOfSameRevisionExtendsFreshnessWithoutAnotherDecision() {
        ReaderCandidates r=new ReaderCandidates(); var aids=Set.of("A");
        assertTrue(r.replace(Map.of("A",95),"s",1,1000));var lease=r.lease(aids,1000);
        assertFalse(r.replace(Map.of("A",95),"s",1,2000));assertTrue(r.valid(lease,aids,3000));
        assertFalse(r.valid(lease,aids,3501));
    }
    @Test public void staleSnapshotCannotResurrectWithdrawnCandidate() {
        ReaderCandidates r=new ReaderCandidates();
        r.replace(Map.of("A",95),"s",1,1000);r.replace(Map.of(),"s",2,1100);
        assertFalse(r.replace(Map.of("A",95),"s",1,1200));assertEquals("",r.choose(Set.of("A"),1200));
    }
    @Test public void nativeSnapshotDoesNotAlterOemFragmentMergeContract() {
        ReaderCandidates r=new ReaderCandidates();r.replace(Map.of("A",95),"s",1,1000);
        r.offer(Map.of("B",95),true,1100);assertTrue(r.waiting(1101));
        r.offer(Map.of("A",95),false,1102);assertEquals("",r.choose(Set.of("A","B"),1102));
    }
    @Test public void sameSourceExchangesAndTheirForwardingsPairOneToOne() {
        ExchangeDeduplicator d=new ExchangeDeduplicator();
        assertTrue(d.accept(1,"A","native",1000));assertTrue(d.accept(1,"A","native",1010));
        assertFalse(d.accept(1,"A","wallet",1020));assertFalse(d.accept(1,"A","wallet",1030));
        assertTrue(d.accept(1,"A","wallet",1040));
    }
    @Test public void reversedDeliveryPairsButOtherCardContactAndLateExchangeDoNot() {
        ExchangeDeduplicator d=new ExchangeDeduplicator();
        assertTrue(d.accept(1,"A","wallet",1000));assertFalse(d.accept(1,"A","native",1050));
        assertTrue(d.accept(1,"A","native",1100));assertTrue(d.accept(1,"B","wallet",1150));
        assertTrue(d.accept(2,"A","wallet",1200));assertTrue(d.accept(2,"A","native",2000));
    }
}
