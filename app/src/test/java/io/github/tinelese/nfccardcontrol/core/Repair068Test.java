package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class Repair068Test {
    static final long WALL = 2000000000000L;
    static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A", "One", true, ""), new SmartEngine.Card("B", "Two", true, ""));
    static SmartEngine.Frame frame(Map<String,Integer> signals, long at) { return new SmartEngine.Frame(signals, Set.of(), at, 9); }
    static SmartEngine.Decision decide(SmartEngine e, Map<String,Integer> signals) {
        return e.decide(CARDS, frame(signals, 1000000), "A", "", 0, Map.of(), WALL + 1000000, 1000000);
    }
    static Map<String,Integer> place(String id) { return Map.of("w:" + id + "1", -50, "w:" + id + "2", -65); }
    static void add(SmartEngine e, String aid, Map<String,Integer> signals, int i, boolean weak, boolean settled) {
        EvidenceFixtures.learnMeasured(e,aid, frame(signals,1000+i*20000L), WALL + i * 20000L, weak, false, settled,
            new EvidenceIdentity(aid+"contact"+i,aid+"visit"+i,aid+"measurement"+i,"",
                weak ? EvidenceIdentity.Origin.PASSIVE : EvidenceIdentity.Origin.NATIVE_RESULT));
    }
    @Test public void bleCounterevidenceAppliesAcrossBothWifiCompensationPaths() {
        for (int count = 2; count <= 8; count++) for (int shift : new int[]{12, 15, 18}) {
            Map<String,Integer> a = new HashMap<>(), b = new HashMap<>();
            for (int i = 0; i < count; i++) { a.put("w:" + i, -40-i*3); b.put("w:" + i, -40-i*3-shift); }
            a.put("b:fixed", -45); b.put("b:fixed", -80);
            assertTrue(SceneFingerprint.similarity(a,b) < .7);
            assertTrue(SmartEngine.similarity(a,b) < .7);
        }
    }
    @Test public void completeDecisionCannotBypassPrototypeCoverageWithWeightedSimilarity() {
        SmartEngine e = new SmartEngine();
        for (int i = 0; i < 2; i++) {
            add(e,"B",Map.of("w:unique",-50,"w:shared",-65,"w:passing"+i,-80,"r:template",-40),i,true,true);
            add(e,"A",Map.of("w:shared",-65,"w:other",-55),i,false,true);
        }
        var d = decide(e,Map.of("w:unique",-50,"r:template",-40));
        assertFalse(d.change()); assertTrue(d.ranks().stream().noneMatch(r -> r.reason().contains("跨次稳定无线")));
    }
    @Test public void weakAndRemovedCardRowsCannotUnlockAnotherCardsSupport() {
        SmartEngine e = new SmartEngine();
        for (int i = 0; i < 2; i++) add(e,"B",Map.of("w:unique",-50,"w:shared",-65,"r:template",-40),i,false,true);
        var query = Map.of("w:unique",-50,"r:template",-40);
        double before = decide(e,query).ranks().get(0).score();
        for (int i = 2; i < 4; i++) add(e,"REMOVED",Map.of("w:shared",-65,"w:else",-50),i,true,false);
        assertEquals(before,decide(e,query).ranks().get(0).score(),0); assertFalse(decide(e,query).change());
        for (int i = 4; i < 6; i++) add(e,"REMOVED",Map.of("w:shared",-65,"w:else",-50),i,false,true);
        assertEquals(before,decide(e,query).ranks().get(0).score(),0);
    }
    @Test public void repeatedPlaceDoesNotEvictOtherPlaceAndWeakTrafficDoesNotEraseEstablishedMemory() {
        SmartEngine e = new SmartEngine();
        for (int i=0;i<2;i++) add(e,"B",place("rare"),i,false,true);
        for (int i=2;i<26;i++) add(e,"B",place("frequent"),i,false,true);
        assertEquals(24,e.samples.size()); assertTrue(decide(e,place("rare")).change());
        for (int i=26;i<40;i++) add(e,"B",place("unconfirmed"+i),i,true,false);
        assertTrue(decide(e,place("rare")).change()); assertTrue(decide(e,place("frequent")).change());
    }
    @Test public void manualOrImportedBurstDoesNotCreateTwoIndependentSupports() {
        SmartEngine e = new SmartEngine();
        for (int i=0;i<8;i++) e.learn("B",frame(place("one"),1000),WALL+i*1000,false,false,true,
            EvidenceFixtures.source("single-contact",place("one"),EvidenceIdentity.Origin.PASSIVE));
        assertFalse(decide(e,place("one")).change());
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B",frame(place("one"),21000),WALL+20000);
        assertTrue(decide(e,place("one")).change());
    }
    @Test public void correctionRetractsRecentWeakContactWithoutErasingOldPlacesOrTrustedRows() {
        SmartEngine e = new SmartEngine();
        var f = new SmartEngine.Frame(place("one"), Set.of(), 1000, 9, Map.of("w:one1", 1000L, "w:one2", 1000L));
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B",f,WALL-100000,true,false,true); io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B",f,WALL-80000,true,false,true);
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B",f,WALL-1000,true,false,false); io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B",f,WALL-500,false,false,true);
        e.correctRecent("B",f,WALL,e.samples.stream().filter(row -> row.time()==WALL-1000).findFirst().orElseThrow().identity());
        assertEquals(3,e.samples.size()); assertTrue(e.samples.stream().noneMatch(s -> s.time()==WALL-1000));
    }
    @Test public void cellOnlyReportsDoNotAccumulateUnfulfillablePendingGroups() {
        DailyLearning d = new DailyLearning(); var f=frame(Map.of("t:region",-90),1000);
        assertTrue(EvidenceFixtures.accept(d,"B",f,DailyLearning.Evidence.REPORTED,WALL,1000,"one").samples().isEmpty());
        assertTrue(d.tentative.isEmpty());
        d.tentative.add(new DailyLearning.Observation("B",f,WALL,true));
        assertEquals(0,d.sceneGroups()); assertEquals(1,d.missingContext(WALL+20000)); assertTrue(d.reconcile(WALL+20000).isEmpty());
    }
    @Test public void directedVisitCanCorroborateOlderQuietVisitWithoutMakingItTrusted() {
        DailyLearning d = new DailyLearning(); var f=frame(place("one"),1000);
        EvidenceFixtures.accept(d,"B",f,DailyLearning.Evidence.REPORTED,WALL,1000,"one");
        var directed = EvidenceFixtures.accept(d,"B",frame(place("one"),21000),DailyLearning.Evidence.DIRECTED_OBSERVATION,WALL+20000,21000,"two");
        assertFalse(directed.trusted()); assertTrue(directed.directed());
        var promoted=d.reconcile(WALL+20000); assertEquals(2,promoted.size()); assertEquals(WALL,promoted.get(0).wall());
        assertTrue(d.reconcile(WALL+20000).isEmpty());
    }
    @Test public void refiningSameCardsProtocolIdDoesNotPreventIndependentRadioLearning() {
        DailyLearning d=new DailyLearning();
        var a=Map.of("w:shared",-50,"r:first",-40); var b=Map.of("w:shared",-50,"r:second",-40);
        EvidenceFixtures.accept(d,"B",frame(a,1000),DailyLearning.Evidence.REPORTED,WALL,1000,"a");
        var second=EvidenceFixtures.accept(d,"B",frame(b,21000),DailyLearning.Evidence.REPORTED,WALL+20000,21000,"b");
        assertEquals(2,second.samples().size()); assertTrue(second.samples().get(0).settled()); assertEquals(0,d.sceneGroups());
    }
    @Test public void strongDisjointRadiosResetRetryEvenWithSharedCellButMissingScansDoNot() {
        var a=new HashMap<>(place("one")); a.put("t:shared",-90);
        var b=new HashMap<>(place("two")); b.put("t:shared",-90);
        TapExplorer e=new TapExplorer(); e.begin(1000,"A",frame(a,1000),false); e.off(2000);
        e.begin(5000,"A",frame(b,5000),false); assertFalse(e.retrying());
        e.off(6000);e.begin(9000,"A",frame(Map.of(),9000),false);assertTrue(e.retrying());
    }
    static List<ReaderProfileMatcher.Event> phase(long gap, int... commands) {
        List<ReaderProfileMatcher.Event> out=new ArrayList<>();
        for(int i=0;i<commands.length;i++) out.add(new ReaderProfileMatcher.Event(101,9,1000+i*gap,commands[i]));
        return out;
    }
    @Test public void informativePhaseSurvivesHundredsOfPollingEventsAndControllerReset() {
        ProtocolTrace trace=new ProtocolTrace(); phase(10000,0x26,0x50,0x60).forEach(trace::add);
        for(int i=0;i<900;i++) trace.add(new ReaderProfileMatcher.Event(101,9,40000+i*10000L,0x26));
        assertTrue(trace.retainedPhase());assertTrue(trace.snapshot().stream().anyMatch(e->e.command()==0x60));
        trace.add(new ReaderProfileMatcher.Event(100,16,0));
        trace.add(new ReaderProfileMatcher.Event(101,9,10,0x26));
        assertTrue(trace.snapshot().stream().anyMatch(e->e.command()==0x60));
        trace.clear(); assertTrue(trace.snapshot().isEmpty());
    }
    @Test public void retainedPhaseIndicatorTracksOnlyCommandsStillReturnedToTheReader() {
        ProtocolTrace trace = new ProtocolTrace();
        phase(1000, 0x26, 0x60).forEach(trace::add);
        trace.add(new ReaderProfileMatcher.Event(100, 16, 3000));
        assertTrue(trace.retainedPhase());
        for (int i = 0; i < 60; i++) trace.add(new ReaderProfileMatcher.Event(101, 9, 4000 + i * 1000L, 0x30));
        assertFalse(trace.snapshot().stream().anyMatch(event -> event.command() == 0x60));
        assertFalse(trace.retainedPhase());
        trace.add(new ReaderProfileMatcher.Event(101, 9, 64000, 0x30));
        assertTrue(trace.snapshot().isEmpty());
        assertFalse(trace.retainedPhase());
    }

    @Test public void purePollingNeverBecomesReaderIdentityRegardlessOfPacketCount() {
        List<ReaderProfileMatcher.Event> polls=new ArrayList<>();
        for(int i=0;i<60;i++)polls.add(new ReaderProfileMatcher.Event(101,i%2==0?9:8,i*1000,i%2==0?0x26:0));
        assertEquals(0,ReaderProfileMatcher.match(polls,polls));
        assertEquals("",ReaderProfileMatcher.analyze(polls,List.of(new ReaderProfileMatcher.Profile("B",polls),new ReaderProfileMatcher.Profile("B",polls))).aid());
    }
    @Test public void learnedTimingDispersionToleratesMeasuredVariationButNotAnotherReader() {
        var a=phase(10000,0x26,0x50,0x60);var b=phase(11000,0x26,0x50,0x60);
        var profiles=List.of(new ReaderProfileMatcher.Profile("B",a,true,WALL,"one", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE),new ReaderProfileMatcher.Profile("B",b,true,WALL+20000,"two", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        assertEquals("B",ReaderProfileMatcher.analyze(phase(10500,0x26,0x50,0x60),profiles).aid());
        assertEquals("",ReaderProfileMatcher.analyze(phase(20000,0x26,0x50,0x60),profiles).aid());
        assertEquals("",ReaderProfileMatcher.analyze(phase(10500,0x26,0x50,0x60),profiles.subList(0,1)).aid());
    }
    @Test public void duplicateProfileContactsCannotTrainToleranceOrCreateSupport() {
        var a=phase(10000,0x52,0x60);var b=phase(11000,0x52,0x60);
        var duplicated=List.of(new ReaderProfileMatcher.Profile("B",a,true,WALL,"same", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE),new ReaderProfileMatcher.Profile("B",b,true,WALL+20000,"same", io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        assertEquals("",ReaderProfileMatcher.analyze(a,duplicated).aid());
    }
    @Test public void commandPhasesNeverJoinAcrossRfResetOrTransmitPayloads() {
        var a=phase(10000,0x26,0x50,0x60);
        var split=List.of(a.get(0),new ReaderProfileMatcher.Event(100,16,2000),a.get(1),new ReaderProfileMatcher.Event(100,17,12000),a.get(2));
        assertTrue(ProtocolFeatures.patterns(split).isEmpty());
        assertTrue(ProtocolFeatures.patterns(List.of(new ReaderProfileMatcher.Event(101,8,1000),new ReaderProfileMatcher.Event(101,8,2000))).isEmpty());
    }
    @Test public void sameCommandFamilyOnTwoCardsRemainsAmbiguous() {
        var a=phase(10000,0x26,0x50,0x60);List<ReaderProfileMatcher.Profile> profiles=new ArrayList<>();
        for(String aid:List.of("A","B"))for(int i=0;i<2;i++)profiles.add(new ReaderProfileMatcher.Profile(aid,a,true,WALL+i*20000,aid+i, io.github.tinelese.nfccardcontrol.core.EvidenceIdentity.Origin.PASSIVE));
        assertEquals("",ReaderProfileMatcher.analyze(a,profiles).aid());
    }
    @Test public void profileRetentionPreservesRareCommandFamily() {
        List<ReaderProfileMatcher.Profile> profiles=new ArrayList<>();var rare=phase(10000,0x26,0x50,0x60);
        for(int i=0;i<2;i++)profiles.add(new ReaderProfileMatcher.Profile("B",rare,true,WALL+i*20000,"rare:"+i,EvidenceIdentity.Origin.PASSIVE));
        for(int i=0;i<20;i++){profiles.add(new ReaderProfileMatcher.Profile("B",phase(10000,0x52,0x60),true,WALL+i*20000,"common:"+i,EvidenceIdentity.Origin.PASSIVE));ReaderProfileMatcher.trim(profiles);}
        assertEquals(15,profiles.size());assertEquals(2,profiles.stream().filter(p->ProtocolFeatures.sameFamily(p.events(),rare)).count());
    }
    @Test public void uniformTwoApOffsetStillRequiresEvidenceOfTheActualScene() {
        SmartEngine e=new SmartEngine();
        for(int i=0;i<3;i++)add(e,"B",Map.of("w:one",-50+(i-1)*9,"w:two",-65+(i-1)*9),i,true,true);
        assertTrue(SceneFingerprint.prototypes(e.samples).isEmpty());
        assertFalse(decide(e,Map.of("w:one",-50,"w:two",-65)).change());
    }
    @Test public void rssiDispersionUsesThreeMeasurementsWithoutInventingAThirdVisit() {
        SmartEngine e=new SmartEngine();
        for(int i=0;i<3;i++)EvidenceFixtures.learnMeasured(e,"B",frame(Map.of("w:one",-50+(i-1)*9,"w:anchor1",-50,"w:anchor2",-60,"w:anchor3",-65),1000+i*20000L),
            WALL+i*20000L,false,false,true,new EvidenceIdentity("contact"+i,"visit"+(i==2?1:0),"scan"+i,"",EvidenceIdentity.Origin.NATIVE_RESULT));
        var p=SceneFingerprint.prototypes(e.samples).get(0);
        assertEquals(2,p.visits()); assertEquals(3,p.measurements()); assertEquals(Integer.valueOf(3),p.featureMeasurements().get("w:one"));
        assertTrue(p.deviation().values().stream().allMatch(s->s>=4&&s<=16));
        assertTrue(p.deviation().get("w:one")>10);
        assertEquals(4,p.deviation().get("w:anchor1"),0);
        var observed=Map.of("w:one",-35,"w:anchor1",-50,"w:anchor2",-60,"w:anchor3",-65);
        assertTrue(SceneFingerprint.match(observed,p)>SmartEngine.rawSimilarity(observed,p.signals())+.04);
        assertTrue(decide(e,observed).change());
        assertEquals(0,SceneFingerprint.match(Map.of("w:one",-50),p),0);
    }
    @Test public void cardNamesAndOrderingDoNotDefineAnyRoute() {
        for(int i=0;i<12;i++){
            String target="target"+i,other="other"+i;SmartEngine e=new SmartEngine();
            for(int n=0;n<2;n++)add(e,target,place("test"),n,false,true);
            List<SmartEngine.Card> cards=new ArrayList<>(List.of(new SmartEngine.Card(target,"label"+i,true,""),new SmartEngine.Card(other,"arbitrary"+i,true,"")));
            if(i%2==0)Collections.reverse(cards);
            assertEquals(target,e.decide(cards,frame(place("test"),1000000),other,"",0,Map.of(),WALL+1000000,1000000).aid());
        }
    }
    @Test public void partialProtocolSetDoesNotVetoIndependentlyConfidentRadioButStrongConflictStillHolds() {
        var radio = new SmartEngine.Decision("B",true,"radio",List.of(new SmartEngine.Rank("B",72,"radio"),new SmartEngine.Rank("A",10,"other")),SmartEngine.Readiness.SCENE);
        assertEquals("B",SelectionFusion.choose("A","",Map.of("A",80),radio,radio).decision().aid());
        assertFalse(SelectionFusion.choose("A","A",Map.of("A",98),radio,radio).decision().change());
        var weak = new SmartEngine.Decision("A",false,"insufficient",List.of(new SmartEngine.Rank("B",60,"weak")));
        assertFalse(SelectionFusion.choose("A","",Map.of("A",80),weak,weak).decision().change());
    }
    @Test public void independentlyLearnedRssiContrastIsNotDrownedByManySharedAccessPoints() {
        for (int count : new int[]{4,16,32}) {
            SmartEngine e = new SmartEngine(); Map<String,Integer> a = new HashMap<>(), b = new HashMap<>();
            for (int i=0;i<count;i++) { a.put("w:"+i,-50);b.put("w:"+i,-50); }
            a.put("b:fixed",-45);b.put("b:fixed",-80);
            for (int i=0;i<2;i++) { add(e,"A",a,i,true,true); add(e,"B",b,i,true,true); }
            var decision=decide(e,b);assertEquals("B",decision.aid());assertTrue(decision.change());
        }
    }
    @Test public void identicalRadioOrUnconfirmedContrastNeverCreatesLearnedSeparation() {
        SmartEngine e=new SmartEngine();var same=Map.of("w:shared",-50,"b:fixed",-50);
        for(int i=0;i<2;i++)for(String aid:List.of("A","B"))add(e,aid,same,i,true,true);
        assertFalse(decide(e,same).change());
        for(int i=2;i<4;i++)add(e,"B",Map.of("w:shared",-50,"b:fixed",-80),i,true,false);
        assertFalse(decide(e,Map.of("w:shared",-50,"b:fixed",-80)).change());
    }
    @Test public void scoreRefreshKeepsQualifiedActionButQualificationLossOrTargetChangeRevokesIt() {
        var a=new SmartEngine.Decision("B",true,"one",List.of(new SmartEngine.Rank("B",72,"one")),SmartEngine.Readiness.SCENE);
        var b=new SmartEngine.Decision("B",true,"two",List.of(new SmartEngine.Rank("B",73,"two")),SmartEngine.Readiness.SCENE);
        assertTrue(SelectionFusion.sameAction(a,b));
        var lost=new SmartEngine.Decision("B",true,"weak",List.of(new SmartEngine.Rank("B",64,"weak")));
        assertFalse(SelectionFusion.sameAction(a,lost));
        assertFalse(SelectionFusion.sameAction(a,new SmartEngine.Decision("A",false,"hold",List.of())));
    }
}
