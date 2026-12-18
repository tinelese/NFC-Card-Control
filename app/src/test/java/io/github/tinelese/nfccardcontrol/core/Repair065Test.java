package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic regressions only. Real reader acceptance and first-contact recall require device captures. */
public class Repair065Test {
    private static ReaderProfileMatcher.Event command(int c, long at) {
        return new ReaderProfileMatcher.Event(103, 9, at, c);
    }
    private static List<ReaderProfileMatcher.Event> commands(long at) {
        return List.of(command(0x26, at), command(0x9320, at+10000), command(0x9370, at+20000));
    }
    private static List<ReaderProfileMatcher.Event> raw(int count) {
        List<ReaderProfileMatcher.Event> out = new ArrayList<>();
        for (int i=0;i<count;i++) out.add(new ReaderProfileMatcher.Event(1, i+1, 1000+(i*i+i)*2500L));
        return out;
    }
    private static List<ReaderProfileMatcher.Profile> twice(String aid, List<ReaderProfileMatcher.Event> data) {
        return List.of(new ReaderProfileMatcher.Profile(aid, data, true, 1000, "one", EvidenceIdentity.Origin.PASSIVE),
            new ReaderProfileMatcher.Profile(aid, data, true, 21000, "two", EvidenceIdentity.Origin.PASSIVE));
    }
    public static byte[] packet(int kind, int tech, byte[] data, long at) {
        int len = 8+data.length+4;
        byte[] out = new byte[6+len]; out[3]=49; out[4]=32;
        int start=6; out[start]=(byte)kind; out[start+1]=(byte)(len-2); out[start+2]=(byte)tech;
        out[start+6]=(byte)(data.length >> 8); out[start+7]=(byte)data.length;
        System.arraycopy(data,0,out,start+8,data.length);
        for (int j=0;j<4;j++) out[out.length-4+j]=(byte)(at >> (24-j*8));
        return out;
    }
    @Test public void stReceivePreservesRequestShapeOperandButStillIgnoresUid() {
        for (int block : List.of(0,7,255)) {
            byte[] p=packet(9,3,new byte[]{0x60,(byte)block},1000);
            assertEquals(0x16000 | block,NativeLx.parse(p.length,p).events().get(0).command());
        }
        byte[] p=packet(25,3,new byte[]{(byte)0x93,0x70,1,2,3,4,5},1000);
        assertEquals(0x9370,NativeLx.parse(p.length,p).events().get(0).command());
    }
    @Test public void stTransmitAndOpaqueEncryptedPayloadAreNeverCommands() {
        byte[] tx=packet(8,3,new byte[]{0x60,1},1000);
        assertEquals(0,NativeLx.parse(tx.length,tx).events().get(0).command());
        byte[] encrypted=packet(9,3,new byte[]{0x60,1,2,3,4,5,6,7},1000);
        assertEquals(0,NativeLx.parse(encrypted.length,encrypted).events().get(0).command());
    }
    @Test public void truncatedCommandCannotConsumeTimestamp() {
        byte[] p=packet(9,3,new byte[]{(byte)0xe0,0x50},1000); p[13]=8;
        assertEquals(0,NativeLx.parse(p.length,p).events().get(0).command());
        byte[] old=FusionAndNativeTest.packet(1000);
        assertTrue(NativeLx.parse(old.length,old).events().stream().allMatch(e -> e.command()==0));
    }
    @Test public void rxViewMatchesPublicPrefixAcrossCardResponsesWithoutInventingUniqueIdentity() {
        var a=commands(1000); List<ReaderProfileMatcher.Event> b=new ArrayList<>();
        for (var e:commands(90000)) {
            b.add(new ReaderProfileMatcher.Event(101,25,e.micros(),e.command()));
            b.add(new ReaderProfileMatcher.Event(103,8,e.micros()+230));
            b.add(new ReaderProfileMatcher.Event(103,12,e.micros()+750));
        }
        assertTrue(ReaderProfileMatcher.match(a,b)>=4);
        var result=ReaderProfileMatcher.analyze(b,twice("A",a));
        assertEquals("",result.aid()); assertEquals(Integer.valueOf(80),result.scores().get("A"));
        assertFalse(result.evidenceReady());
    }
    @Test public void repeatedPollingAloneDoesNotCreateReaderIdentity() {
        var poll=List.of(command(0x26,1000),command(0x26,11000),command(0x26,21000));
        assertEquals(0,ReaderProfileMatcher.match(poll,poll));
        List<ReaderProfileMatcher.Event> longer=new ArrayList<>();
        for(int i=0;i<8;i++)longer.add(command(0x26,1000+i*10000));
        assertEquals(0,ReaderProfileMatcher.match(longer,longer));
    }
    @Test public void semanticViewCannotBridgeFieldBoundary() {
        var stored=commands(1000); List<ReaderProfileMatcher.Event> broken=new ArrayList<>(stored);
        broken.add(2,new ReaderProfileMatcher.Event(100,17,15000));
        assertEquals(0,ReaderProfileMatcher.match(stored,broken));
    }
    @Test public void knownDifferentCommandsCannotFallBackToRawEventCoincidence() {
        List<ReaderProfileMatcher.Event> a=new ArrayList<>(), b=new ArrayList<>();
        for(int i=0;i<4;i++) { a.add(command(0x60,1000+i*10000)); b.add(command(0x61,1000+i*10000)); }
        assertEquals(0,ReaderProfileMatcher.match(a,b));
    }
    @Test public void currentOpaqueMetadataStillMatchesWithoutInventedCommands() {
        assertEquals(4,ReaderProfileMatcher.match(ReaderEvidenceTest.scene(1000,10000),ReaderEvidenceTest.scene(90000,10000)));
        var shortRaw=ReaderProfileMatcher.analyze(raw(4),twice("A",raw(4)));
        assertEquals("",shortRaw.aid()); assertEquals(Integer.valueOf(80),shortRaw.scores().get("A"));
    }
    @Test public void twoLongMatchesCanOutrankSharedShortPrefix() {
        var profiles=new ArrayList<>(twice("A",raw(8))); profiles.addAll(twice("B",raw(4)));
        var decision=ReaderProfileMatcher.analyze(raw(8),profiles);
        assertEquals("A",decision.aid()); assertEquals(Integer.valueOf(95),decision.scores().get("A"));
        assertFalse("Coarse metadata does not grant immediate access-phase readiness",decision.evidenceReady());
    }
    @Test public void singleLongOrEqualMatchesStayAmbiguous() {
        var profiles=new ArrayList<>(twice("A",raw(4))); profiles.add(new ReaderProfileMatcher.Profile("A",raw(8),true,41000,"three",EvidenceIdentity.Origin.PASSIVE));
        profiles.addAll(twice("B",raw(4)));
        assertEquals("",ReaderProfileMatcher.analyze(raw(8),profiles).aid());
        assertEquals(Set.of("A","B"),ReaderProfileMatcher.analyze(raw(8),profiles).scores().keySet());
    }
    @Test public void observedOnlyProfilesNeverUnlockSelection() {
        var p=new ReaderProfileMatcher.Profile("A",raw(8),false);
        assertTrue(ReaderProfileMatcher.analyze(raw(8),List.of(p,p)).scores().isEmpty());
    }
    private static SmartEngine.Frame scene(String reader,long elapsed) {
        return new SmartEngine.Frame(Map.of("w:site",-50,"r:"+reader,-40),Set.of(),elapsed,9);
    }
    @Test public void changingTemplateDoesNotEraseSameRadioPlace() {
        assertEquals(1,SmartEngine.similarity(scene("old",1000).signals(),scene("new",12000).signals()),.001);
        SmartEngine engine=new SmartEngine();
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"A",scene("old",1000),1000,true,false,true);
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"A",scene("new",12000),12000,true,false,true);
        var cards=List.of(new SmartEngine.Card("A","A",true,""),new SmartEngine.Card("B","B",true,""));
        assertTrue(engine.decide(cards,scene("third",24000),"B","",0,Map.of(),24000,24000).change());
    }
    @Test public void twoCoLocatedCardsWithoutCurrentProtocolStillRemainAmbiguous() {
        SmartEngine engine=new SmartEngine();
        // Each scene needs two independent observations, including co-located competing cards.
        for(int i=0;i<2;i++) for (String aid:List.of("A","B")) io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,aid,scene(aid,1000+i*11000),1000+i*11000,true,false,true);
        var current=new SmartEngine.Frame(Map.of("w:site",-50),Set.of(),24000,9);
        var cards=List.of(new SmartEngine.Card("A","A",true,""),new SmartEngine.Card("B","B",true,""));
        assertFalse(engine.decide(cards,current,"A","",0,Map.of(),24000,24000).change());
    }
    @Test public void distinctTemplatesDoNotDeadlockCoLocatedWeakLearning() {
        DailyLearning daily=new DailyLearning();
        for(int i=0;i<2;i++) {
            long t=1000+i*22000;
            var a=EvidenceFixtures.accept(daily,"A",scene("lift",t),DailyLearning.Evidence.REPORTED,t,t);
            var b=EvidenceFixtures.accept(daily,"B",scene("vehicle",t+11000),DailyLearning.Evidence.REPORTED,t+11000,t+11000);
            if(i==1) { assertEquals(2,a.samples().size()); assertEquals(2,b.samples().size()); }
        }
    }
    @Test public void changingSameCardTemplateCanPromoteWithoutDestructiveCrossReaderCorrection() {
        DailyLearning daily=new DailyLearning();
        EvidenceFixtures.accept(daily,"A",scene("one",1000),DailyLearning.Evidence.REPORTED,1000,1000);
        assertEquals(2,EvidenceFixtures.accept(daily,"A",scene("two",12000),DailyLearning.Evidence.REPORTED,12000,12000).samples().size());
        assertEquals(0,SmartEngine.correctionSimilarity(scene("one",1).signals(),scene("two",2).signals()),.001);
    }
    private static SmartEngine.Decision confident(String aid) {
        return new SmartEngine.Decision(aid,true,"wireless",List.of(new SmartEngine.Rank(aid,72,"wireless")),SmartEngine.Readiness.SCENE);
    }
    @Test public void ambiguityCanUseIndependentWirelessAndConflictsCannotForceSwitch() {
        var fused=SelectionFusion.choose("A","",Map.of("A",80,"B",80),confident("B"),confident("B"));
        assertTrue(fused.fused()); assertEquals("B",fused.readerAid()); assertTrue(fused.decision().change());
        var conflict=SelectionFusion.choose("A","B",Map.of("B",98),confident("A"),confident("B"));
        assertTrue(conflict.conflict()); assertFalse(conflict.decision().change());
    }
    @Test public void inferredReaderBonusCannotServeAsIndependentRadioConfirmation() {
        var radio=new SmartEngine.Decision("A",false,"ambiguous",List.of(new SmartEngine.Rank("B",72,"x"),new SmartEngine.Rank("A",72,"x")));
        assertFalse(SelectionFusion.choose("A","",Map.of("A",80,"B",80),radio,confident("B")).decision().change());
    }
    @Test public void repeatedlyDistinguishingReaderOutranksConflictingCoarsePlace() {
        var choice=SelectionFusion.choose("A","B",Map.of("B",100),true,confident("A"),confident("A"));
        assertTrue(choice.decision().change());assertEquals("B",choice.readerAid());
    }
    @Test public void fusedLeaseRequiresFreshMembershipAndExactRevision() {
        ReaderCandidates c=new ReaderCandidates(); c.replace(Map.of("A",80,"B",80),"tap",1,1000);
        assertEquals("",c.choose(Set.of("A","B"),1001));
        var lease=c.fusedLease("B",Set.of("A","B"),1001); assertTrue(c.valid(lease,Set.of("A","B"),1002));
        c.replace(Map.of("A",98),"tap",2,1003); assertFalse(c.valid(lease,Set.of("A","B"),1004));
        assertFalse(c.valid(c.fusedLease("A",Set.of("A"),1004),Set.of("A"),2504));
    }
    @Test public void minorityOneVisitDoesNotBecomeUniqueAfterMapFiltering() {
        ReaderCandidates c=new ReaderCandidates(); c.replace(Map.of("A",80),"tap",1,1000);
        assertEquals("",c.choose(Set.of("A"),1001));
    }
    @Test public void predictedLedgerNeedsLaterIndependentSupportAndNeverEmitsLabels() {
        ObservationLedger ledger=new ObservationLedger();
        for(int i=0;i<20;i++) EvidenceFixtures.record(ledger,"p"+i,"A",scene("x",1000),1000+i,true,false);
        assertEquals(0,ledger.corroborated());
        EvidenceFixtures.record(ledger,"i1","A",scene("x",12000),12000,false,false);
        assertEquals(0,ledger.corroborated());
        EvidenceFixtures.record(ledger,"i2","A",scene("x",23000),23000,false,false);
        assertEquals(20,ledger.corroborated());
        ledger.correct("A",scene("x",23001),23001);
        assertEquals(22, ledger.visits.size());
        assertTrue(ledger.visits.stream().allMatch(v -> v.state() == ObservationLedger.State.REVOKED));
        assertEquals(0, ledger.corroborated());
    }
    @Test public void ledgerDeduplicatesContactAndBoundsStorage() {
        ObservationLedger ledger=new ObservationLedger();
        for(int i=0;i<200;i++) EvidenceFixtures.record(ledger,"p"+i,"A",scene("x",i),1000+i,true,false);
        assertEquals(120,ledger.visits.size());
        EvidenceFixtures.record(ledger,"p199","A",scene("x",200),1199,true,false);assertEquals(120,ledger.visits.size());
    }
    @Test public void coherentWifiShiftNeedsItsOwnIndependentSceneEvidence() {
        SmartEngine engine = new SmartEngine();
        var old = new SmartEngine.Frame(Map.of("w:a",-42,"w:b",-58,"w:c",-69),Set.of(),1000,9);
        for (int visit=0;visit<2;visit++) {
            long at=1000+visit*11000L;String measurement="old-scan:"+visit;
            Map<String,String> measured=new HashMap<>();old.signals().keySet().forEach(key->measured.put(key,measurement));
            engine.learn("A",new SmartEngine.Frame(old.signals(),Set.of(),at,9),at,false,false,true,
                new EvidenceIdentity("old-contact:"+visit,"old-visit:"+visit,measurement,"",EvidenceIdentity.Origin.NATIVE_RESULT,measured));
        }
        var now = new SmartEngine.Frame(Map.of("w:a",-57,"w:b",-73,"w:c",-84),Set.of(),24000,9);
        var cards=List.of(new SmartEngine.Card("A","A",true,""),new SmartEngine.Card("B","B",true,""));
        assertTrue("A uniform 15dB change is not proof of phone posture",SmartEngine.similarity(old.signals(),now.signals())<.4);
        var unobserved=engine.decide(cards,now,"B","",0,Map.of(),24000,24000);
        assertFalse(unobserved.change());assertEquals(SmartEngine.Readiness.NONE,unobserved.readiness());
        for (int visit=0;visit<2;visit++) {
            long at=24000+visit*11000L;String measurement="shifted-scan:"+visit;
            Map<String,String> measured=new HashMap<>();now.signals().keySet().forEach(key->measured.put(key,measurement));
            engine.learn("A",new SmartEngine.Frame(now.signals(),Set.of(),at,9),at,false,false,true,
                new EvidenceIdentity("shifted-contact:"+visit,"shifted-visit:"+visit,measurement,"",EvidenceIdentity.Origin.NATIVE_RESULT,measured));
        }
        var recognized=engine.decide(cards,new SmartEngine.Frame(now.signals(),Set.of(),36000,9),"B","",0,Map.of(),36000,36000);
        assertTrue(recognized.change());assertEquals(SmartEngine.Readiness.SCENE,recognized.readiness());
        assertTrue(recognized.ranks().stream().anyMatch(rank->rank.aid().equals("A")&&rank.score()>=65));
        assertEquals("Original and newly measured RSSI groups remain separate",2,SceneFingerprint.prototypes(engine.samples).size());
    }
    @Test public void singleApOrBleCannotClaimOrientationCompensation() {
        assertTrue(SmartEngine.similarity(Map.of("w:a",-40),Map.of("w:a",-55))<.4);
        assertTrue(SmartEngine.similarity(Map.of("b:a",-40,"b:b",-50,"b:c",-60),Map.of("b:a",-55,"b:b",-65,"b:c",-75))<.4);
    }
    @Test public void differentWifiShapeAndLargeAttenuationCannotUseCommonShift() {
        var a=Map.of("w:a",-40,"w:b",-55,"w:c",-70);
        assertTrue(SmartEngine.similarity(a,Map.of("w:a",-70,"w:b",-55,"w:c",-40))<.5);
        assertTrue(SmartEngine.similarity(a,Map.of("w:a",-65,"w:b",-80,"w:c",-95))<.1);
    }
    @Test public void sameShiftedWifiOnBothCardsStillCannotResolveCoLocation() {
        SmartEngine engine=new SmartEngine();
        var old=new SmartEngine.Frame(Map.of("w:a",-42,"w:b",-58,"w:c",-69),Set.of(),1000,9);
        for(int i=0;i<2;i++) for(String aid:List.of("A","B"))io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,aid,old,1000+i*11000,true,false,true);
        var now=new SmartEngine.Frame(Map.of("w:a",-57,"w:b",-73,"w:c",-84),Set.of(),24000,9);
        var cards=List.of(new SmartEngine.Card("A","A",true,""),new SmartEngine.Card("B","B",true,""));
        assertFalse(engine.decide(cards,now,"B","",0,Map.of(),24000,24000).change());
    }
}
