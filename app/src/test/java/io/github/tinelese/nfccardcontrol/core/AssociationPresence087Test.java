package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AssociationPresence087Test {
    private static final long WALL=2_000_000_000_000L, DAY=86400000;
    private static final List<SmartEngine.Card> CARDS=List.of(new SmartEngine.Card("A","first",true,"shared"),new SmartEngine.Card("B","second",true,"shared"));
    private static final Map<String,Integer> RADIO=Map.of("w:one",-48,"w:two",-56);
    private EvidenceIdentity identity(String contact,EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact,contact,contact+":scan","choice",origin,Map.of("w:one",contact+":scan","w:two",contact+":scan"));
    }
    private SmartEngine.Frame frame() { return new SmartEngine.Frame(RADIO,Set.of(),1000,9,Map.of("w:one",1000L,"w:two",1000L)); }
    private SmartEngine.Sample sample(String aid,long created) { return new SmartEngine.Sample(aid,RADIO,9,created,true,false,false,identity("original",EvidenceIdentity.Origin.ASSOCIATION)); }
    private List<ReaderProfileMatcher.Event> commands(int operand) {
        return List.of(new ReaderProfileMatcher.Event(103,9,1000,0x52),new ReaderProfileMatcher.Event(103,9,21000,0x16000+operand));
    }
    @Test public void freshPresenceExtendsAvailabilityWithoutUpdatingTheEvidence() {
        SmartEngine engine=new SmartEngine();var before=sample("A",WALL-6*DAY);engine.samples.add(before);
        assertEquals(1,engine.observeAssociations("A",frame(),identity("next",EvidenceIdentity.Origin.MODEL),CARDS,WALL));
        var after=engine.samples.get(0); assertEquals(before.time(),after.time());assertEquals(before.identity(),after.identity());
        assertEquals(before.signals(),after.signals());assertEquals(WALL,after.lastSeen());assertEquals(1,engine.samples.size());
        assertFalse(after.settled());assertFalse(MemoryPolicy.calibrationTarget(after));assertFalse(MemoryPolicy.established(after));
        assertTrue(MemoryPolicy.usable(after,WALL+6*DAY));assertFalse(MemoryPolicy.usable(after,WALL+8*DAY));
        assertTrue(engine.trips.isEmpty());assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
    }
    @Test public void missingFreshSignalsSameContactWrongTargetOrExpiredAssociationCannotRefresh() {
        for(int mode=0;mode<4;mode++) {
            SmartEngine engine=new SmartEngine();var before=sample("A",WALL-(mode==3?8:6)*DAY);engine.samples.add(before);
            var current=mode==0?new SmartEngine.Frame(RADIO,Set.of(),1000,9):frame();
            var id=identity(mode==1?"original":"next",EvidenceIdentity.Origin.MODEL);
            assertEquals(0,engine.observeAssociations(mode==2?"B":"A",current,id,CARDS,WALL));assertEquals(before,engine.samples.get(0));
        }
    }
    @Test public void rivalSharedSceneAndClockRollbackCannotRenewEitherSide() {
        SmartEngine engine=new SmartEngine();var first=sample("A",WALL-6*DAY);var second=sample("B",WALL-6*DAY);
        engine.samples.add(first);engine.samples.add(second);
        assertEquals(0,engine.observeAssociations("A",frame(),identity("next",EvidenceIdentity.Origin.MODEL),CARDS,WALL));
        assertEquals(List.of(first,second),engine.samples);
        var future=new SmartEngine.Sample("A",RADIO,9,first.time(),true,false,false,first.identity(),WALL+DAY);
        assertFalse(MemoryPolicy.usable(future,WALL));
    }
    @Test public void radioAliasMappingPreservesLastPresenceAndOriginalCutoff() {
        var first=sample("A",WALL-6*DAY);
        var seen=new SmartEngine.Sample(first.aid(),first.signals(),first.hour(),first.time(),true,false,false,first.identity(),WALL);
        var mapped=SmartEngine.remap(seen,Map.of("w:one","w:renamed"));
        assertEquals(WALL,mapped.lastSeen());assertEquals(first.time(),mapped.time());assertFalse(mapped.settled());
    }
    @Test public void protocolPresenceRequiresAUniqueExistingRequestAndAnotherContact() {
        var first=new ReaderProfileMatcher.Profile("A",commands(7),false,WALL-6*DAY,"first",EvidenceIdentity.Origin.EXPLORATION,true);
        assertEquals(Set.of("first"),ReaderProfileMatcher.presenceMatches(commands(7),List.of(first),List.of(),"A","next",WALL));
        assertTrue(ReaderProfileMatcher.presenceMatches(commands(8),List.of(first),List.of(),"A","next",WALL).isEmpty());
        assertTrue(ReaderProfileMatcher.presenceMatches(commands(7),List.of(first),List.of(),"B","next",WALL).isEmpty());
        assertTrue(ReaderProfileMatcher.presenceMatches(commands(7),List.of(first),List.of(),"A","first",WALL).isEmpty());
        assertTrue(ReaderProfileMatcher.presenceMatches(commands(7),List.of(first),List.of(),"A","next",WALL+2*DAY).isEmpty());
        var rival=new ReaderProfileMatcher.Profile("B",commands(7),false,WALL,"rival",EvidenceIdentity.Origin.EXPLORATION,true);
        assertTrue(ReaderProfileMatcher.presenceMatches(commands(7),List.of(first,rival),List.of(),"A","next",WALL).isEmpty());
    }    @Test public void scoreAloneCannotCreateRadioQualificationOrProtocolReadiness() {
        var untyped=new SmartEngine.Decision("A",true,"unknown",List.of(new SmartEngine.Rank("A",100,"display only")));
        assertEquals(SmartEngine.Readiness.NONE,untyped.readiness());assertFalse(SelectionFusion.confident(untyped));
        assertTrue(SelectionFusion.choose("B","",Map.of(),untyped,untyped).conflict());
        var qualified=new SmartEngine.Decision("A",false,"scene",untyped.ranks(),SmartEngine.Readiness.SCENE);
        assertTrue(SelectionFusion.choose("A","B",Map.of("B",100),qualified,qualified).conflict());
        assertFalse(SelectionFusion.choose("A","B",Map.of("B",100),true,qualified,qualified).conflict());
    }
    @Test public void clockRollbackOfPresenceCannotInvalidateAnIndependentlyEstablishedLabel() {
        var direct=identity("direct",EvidenceIdentity.Origin.MANUAL);
        var sample=new SmartEngine.Sample("A",RADIO,9,WALL-DAY,false,true,true,direct,WALL+DAY);
        assertTrue(MemoryPolicy.usable(sample,WALL));assertTrue(MemoryPolicy.established(sample));
    }

}
