package io.github.tinelese.nfccardcontrol.core;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class ReaderEvidenceTest {
    public static List<ReaderProfileMatcher.Event> scene(long base,long interval) {
        return List.of(new ReaderProfileMatcher.Event(1,1,base),new ReaderProfileMatcher.Event(1,2,base+interval),
            new ReaderProfileMatcher.Event(1,4,base+interval*2),new ReaderProfileMatcher.Event(1,7,base+interval*3));
    }
    @Test public void readerBatchWaitsForCompletionAndRejectsAmbiguousCards() {
        ReaderCandidates r=new ReaderCandidates();r.offer(Map.of("A",90),true,100);assertTrue(r.waiting(101));assertFalse(r.waiting(1601));assertEquals("",r.choose(Set.of("A","B"),101));
        r.offer(Map.of("B",90),false,102);assertEquals("",r.choose(Set.of("A","B"),103));
        r.clear();r.offer(Map.of("A",80),false,200);assertEquals("A",r.choose(Set.of("A"),201));
        assertEquals("",r.choose(Set.of("A"),1701));assertEquals("",r.choose(Set.of("B"),201));
    }
    @Test public void protocolTimingDistinguishesSameLocationAndRejectsConflictingLabels(){
        var a=scene(1000,10000);var b=scene(2000,20000);
        assertEquals(4,ReaderProfileMatcher.match(scene(100000,10050),a));
        assertEquals(0,ReaderProfileMatcher.match(a,b));
        var profiles=List.of(new ReaderProfileMatcher.Profile("A",a),new ReaderProfileMatcher.Profile("B",b));
        assertEquals("Template lookup is not card-selection permission", "A",ReaderProfileMatcher.choose(a,profiles));
        assertEquals("",ReaderProfileMatcher.analyze(a,profiles).aid());
        assertFalse(ReaderProfileMatcher.analyze(a,profiles).evidenceReady());
        assertEquals("",ReaderProfileMatcher.choose(a,List.of(profiles.get(0),new ReaderProfileMatcher.Profile("B",a))));
        assertEquals(0,ReaderProfileMatcher.match(scene(0,0),scene(0,0)));
        assertEquals(0,ReaderProfileMatcher.match(a.subList(0,3),a));
    }
    @Test public void twoIndependentTimedAccessPhasesCanAuthorizeAUniqueCard() {
        var first=List.of(new ReaderProfileMatcher.Event(101,9,1000,0x52),new ReaderProfileMatcher.Event(101,9,21000,0x60));
        var second=List.of(new ReaderProfileMatcher.Event(101,9,80000,0x52),new ReaderProfileMatcher.Event(101,9,100000,0x60));
        var profiles=List.of(new ReaderProfileMatcher.Profile("A",first,true,1000,"contact-one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE),
            new ReaderProfileMatcher.Profile("A",second,true,2000,"contact-two", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        var selected=ReaderProfileMatcher.analyze(second,profiles);
        assertEquals("A",selected.aid()); assertTrue(selected.evidenceReady());
    }
    @Test public void onlyReaderBatchExtendsDecisionWindowAndNeverOverTransaction(){
        RfSession r=new RfSession();r.begin(100);assertFalse(r.claim(900));r.readerCandidate(900);assertTrue(r.claim(900));
        r.transaction();assertFalse(r.canDeliver(901));r.finish();r.readerCandidate(902);assertFalse(r.canDeliver(902));
        r.begin(1000);r.transaction();r.readerCandidate(2000);assertFalse(r.claim(2000));
    }
}
