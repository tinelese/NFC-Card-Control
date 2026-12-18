package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class Association086Test {
    private static final long WALL=2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS=List.of(new SmartEngine.Card("A","one",true,"same"),new SmartEngine.Card("B","two",true,"same"));
    private SmartEngine.Frame frame(long at) {
        return new SmartEngine.Frame(Map.of("w:one",-48,"w:two",-54),Set.of(),at,9,Map.of("w:one",at,"w:two",at));
    }
    private EvidenceIdentity identity(String contact) {
        return new EvidenceIdentity(contact,contact,contact+":scan","original-selection",EvidenceIdentity.Origin.ASSOCIATION,
            Map.of("w:one",contact+":one","w:two",contact+":two"));
    }
    private void learn(SmartEngine engine,String aid,String contact,long at) {
        var result=new DailyLearning().accept(aid,frame(at),DailyLearning.Evidence.REPORTED,WALL+at,at,contact,identity(contact));
        assertEquals(1,result.samples().size()); assertFalse(result.trusted()); assertFalse(result.directed());
        var sample=result.samples().get(0); engine.learn(aid,sample.frame(),sample.wall(),true,false,false,sample.identity());
    }
    private SmartEngine.Decision choose(SmartEngine engine,long at) {
        return engine.decide(CARDS,frame(at),"B","",0,Map.of(),WALL+at,at);
    }
    @Test public void firstObservedAssociationCanBeUsedWithoutMatureOrSuccessCounters() {
        var engine=new SmartEngine(); learn(engine,"A","first",1000);
        var selected=choose(engine,21000); assertEquals("A",selected.aid()); assertTrue(selected.change());
        assertEquals(SmartEngine.Readiness.TRIAL,selected.readiness()); assertEquals(1,engine.samples.size());
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty()); assertTrue(engine.trips.isEmpty());
        assertFalse(MemoryPolicy.established(engine.samples.get(0))); assertFalse(MemoryPolicy.calibrationTarget(engine.samples.get(0)));
    }
    @Test public void sharedEnvironmentDoesNotBecomeUniqueJustBecauseOneCardHasMoreUses() {
        var engine=new SmartEngine(); learn(engine,"A","one",1000); learn(engine,"A","two",21000); learn(engine,"B","three",41000);
        assertFalse(choose(engine,42000).change());
    }
    @Test public void callerCannotTurnAssociationIntoSuccessBySettingFlags() {
        var engine=new SmartEngine(); engine.learn("A",frame(1000),WALL+1000,false,true,true,identity("first"));
        var sample=engine.samples.get(0); assertTrue(sample.inferred()); assertFalse(sample.directed()); assertFalse(sample.settled());
        assertFalse(sample.identity().supportsMatureSupport());
    }
    @Test public void unmeasuredWirelessCannotCreateAnAssociation() {
        var raw=new SmartEngine.Frame(Map.of("w:one",-48),Set.of(),1000,9);
        var result=new DailyLearning().accept("A",raw,DailyLearning.Evidence.REPORTED,WALL+1000,1000,"first",identity("first"));
        assertTrue(result.samples().isEmpty());
    }
    @Test public void laterCorrectionRemovesOnlyTheMatchedCardAndScene() {
        var engine=new SmartEngine(); learn(engine,"A","one",1000); learn(engine,"B","two",21000);
        var elsewhere=new SmartEngine.Frame(Map.of("w:else",-50),Set.of(),22000,9,Map.of("w:else",22000L));
        var id=new EvidenceIdentity("else","else","else","old",EvidenceIdentity.Origin.ASSOCIATION,Map.of("w:else","else"));
        engine.learn("A",elsewhere,WALL+22000,true,false,false,id);
        engine.correctRecent("A",frame(23000),WALL+23000,identity("correction"));
        assertEquals(2,engine.samples.size()); assertTrue(engine.samples.stream().anyMatch(s -> s.aid().equals("B")));
        assertTrue(engine.samples.stream().anyMatch(s -> s.signals().containsKey("w:else")));
    }
    @Test public void specificProtocolIsNotBlockedByWeakWirelessAssociation() {
        var wireless=new SmartEngine.Decision("B",false,"trial",List.of(new SmartEngine.Rank("B",75,"trial")),SmartEngine.Readiness.TRIAL);
        var choice=SelectionFusion.choose("B","A",Map.of("A",95),false,wireless,wireless);
        assertTrue(choice.conflict()); assertFalse(choice.decision().change());
        choice=SelectionFusion.choose("B","A",Map.of("A",95),true,wireless,wireless);
        assertFalse(choice.conflict()); assertEquals("A",choice.decision().aid()); assertTrue(choice.decision().change());
    }
    @Test public void weakProtocolStillCannotOverrideIndependentConflictingScene() {
        var wireless=new SmartEngine.Decision("B",false,"label",List.of(new SmartEngine.Rank("B",90,"label")),SmartEngine.Readiness.LABELLED);
        assertTrue(SelectionFusion.choose("B","A",Map.of("A",95),false,wireless,wireless).conflict());
    }
    private List<ReaderProfileMatcher.Event> protocol(long gap,int operand) {
        return List.of(new ReaderProfileMatcher.Event(103,9,1000,0x52),new ReaderProfileMatcher.Event(103,9,1000+gap,0x16000+operand));
    }
    private ReaderProfileMatcher.Profile profile(String contact,long gap,int operand) {
        return new ReaderProfileMatcher.Profile("A",protocol(gap,operand),false,WALL,contact,EvidenceIdentity.Origin.EXPLORATION,true);
    }
    @Test public void separateContactsCanRefineRequestTimingWithoutDroppingRequestIdentity() {
        var history=List.of(profile("one",20000,7),profile("two",22000,7));
        assertEquals("A",ReaderProfileMatcher.trialCandidate(protocol(21000,7),history,List.of(),"next",WALL+1000));
        assertEquals("",ReaderProfileMatcher.trialCandidate(protocol(21000,8),history,List.of(),"next",WALL+1000));
        assertEquals("",ReaderProfileMatcher.trialCandidate(protocol(40000,7),history,List.of(),"next",WALL+1000));
        assertTrue(history.stream().noneMatch(ReaderProfileMatcher.Profile::settled));
    }
    @Test public void repeatedSameContactCannotWidenProtocolTimingEnvelope() {
        var history=List.of(profile("one",20000,7),profile("one",22000,7));
        assertEquals("",ReaderProfileMatcher.trialCandidate(protocol(21000,7),history,List.of(),"next",WALL+1000));
    }
    @Test public void aCompetingCardStillVetoesAnAdaptedProtocolAssociation() {
        var history=new ArrayList<>(List.of(profile("one",20000,7),profile("two",22000,7)));
        history.add(new ReaderProfileMatcher.Profile("B",protocol(21000,7),false,WALL,"other",EvidenceIdentity.Origin.UNATTRIBUTED,true));
        assertEquals("",ReaderProfileMatcher.trialCandidate(protocol(21000,7),history,List.of(),"next",WALL+1000));
    }
}
