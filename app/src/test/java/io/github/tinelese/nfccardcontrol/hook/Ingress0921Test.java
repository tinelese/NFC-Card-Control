package io.github.tinelese.nfccardcontrol.hook;

import android.content.Intent;
import android.os.SystemClock;
import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36) @LooperMode(LooperMode.Mode.PAUSED)
public class Ingress0921Test {
    private FrameCapture097Test.Rig rig;
    @Before public void setup() throws Exception { rig = new FrameCapture097Test.Rig(); rig.setup();
        set(rig.smart,"tapSerial",0L); set(rig.smart,"handledTap",0L); }
    @After public void cleanup() { rig.close(); }
    private void generic(boolean drain) {
        rig.smart.nfcIntent(rig.fixture.context, new Intent("com.miui.nfc.action.RF_ON"));
        if (drain) rig.fixture.idle();
    }
    private void nativeOn(String contact,long at) {
        rig.contact = contact; rig.smart.nativeEvent(FrameCapture097Test.event("RF_ON", "", contact, at));
        rig.fixture.idle();
    }
    private VisitTracker tracker() throws Exception { return (VisitTracker)get(rig.smart,"visits"); }
    @Test public void walletBroadcastThenNativeOnKeepsOneTapAndDeliversItsCompleteCandidate() throws Exception {
        generic(true); long serial=(Long)get(rig.smart,"tapSerial"), started=(Long)get(rig.smart,"tapStarted");
        VisitTracker.State before=tracker().snapshot();
        rig.fixture.waitMs(30); nativeOn("native-first-contact",started);
        assertEquals(serial,get(rig.smart,"tapSerial")); assertEquals(started,get(rig.smart,"tapStarted"));
        assertEquals(before.visit(),tracker().snapshot().visit()); assertEquals(before.origin(),tracker().origin());
        assertEquals("native-first-contact",tracker().snapshot().contact());
        long at=SystemClock.elapsedRealtime();
        Bundle candidate=FrameCapture097Test.event("CANDIDATE",FrameCapture097Test.B,rig.contact,at), matches=new Bundle();
        matches.putInt(FrameCapture097Test.B,95); candidate.putBundle("matches",matches);
        candidate.putInt("candidateSchema",EnvironmentProvider.CANDIDATE_SCHEMA);
        candidate.putLong("revision",1); candidate.putLong("readerLearningGeneration",0);
        candidate.putBoolean("evidenceReady",false); candidate.putBoolean("requestComplete",true);
        candidate.putStringArrayList("requestConflicts",new ArrayList<>()); candidate.putLong("requestConflictAt",-1);
        candidate.putStringArrayList("requestEligible",Review060RegressionTest.requestEligible(rig.smart,true));
        candidate.putLong("requestQualifiedAt",at); candidate.putLong("requestObservedAt",at); candidate.putLong("requestEpoch",1);
        candidate.putString("scene",""); candidate.putString("measurement","protocol:"+rig.contact);
        Review060RegressionTest.Broker.candidate=candidate;
        rig.smart.nativeEvent(candidate); rig.fixture.idle(); rig.fixture.waitMs(300);
        assertEquals(rig.smart.status().toString(),List.of(FrameCapture097Test.B),rig.activations);
        rig.hci(FrameCapture097Test.B,SystemClock.elapsedRealtime());
    }
    @Test public void nativeBindBeforeGenericWorkerRunsStillCreatesOnlyOneVisit() throws Exception {
        generic(false); long serial=(Long)get(rig.smart,"tapSerial");
        nativeOn("native-before-worker",SystemClock.elapsedRealtime());
        assertEquals(serial,get(rig.smart,"tapSerial")); assertEquals("native-before-worker",tracker().snapshot().contact());
        assertEquals(serial,get(rig.smart,"acceptedFields"));
    }
    @Test public void duplicateNativeBindingDoesNotReleaseTheExistingDeliveryClaim() throws Exception {
        generic(true); long at=SystemClock.elapsedRealtime();
        RfSession rf=(RfSession)get(rig.smart,"rfSession"); assertTrue(rf.claim(at));
        nativeOn("claimed-contact",at); nativeOn("claimed-contact",at);
        assertEquals("本次已提交候选",rf.blocked(at)); assertEquals(1L,get(rig.smart,"tapSerial"));
    }
    @Test public void unrelatedLaterNativeOnReplacesUnboundContactWithoutInventingRetry() throws Exception {
        generic(true); rig.fixture.waitMs(1000); nativeOn("later-contact",SystemClock.elapsedRealtime());
        assertEquals(2L,get(rig.smart,"tapSerial"));
        assertEquals("later-contact",tracker().snapshot().contact());
        assertFalse(((TapExplorer)get(rig.smart,"explorer")).retrying());
    }
    @Test public void delayedSameOnBindsWithoutCancellingAnAlreadyObservedOffOrClaim() throws Exception {
        generic(true); long at=SystemClock.elapsedRealtime(), serial=(Long)get(rig.smart,"tapSerial");
        RfSession rf=(RfSession)get(rig.smart,"rfSession"); assertTrue(rf.claim(at));
        rig.fixture.waitMs(100); long off=SystemClock.elapsedRealtime();
        var method=SmartCoordinator.class.getDeclaredMethod("fieldOff",long.class); method.setAccessible(true); method.invoke(rig.smart,off);
        nativeOn("late-same-on",at);
        assertEquals(serial,get(rig.smart,"tapSerial")); assertEquals(off,get(rig.smart,"pendingOffAt"));
        assertEquals("感应信号已消失，等待确认移开",rf.blocked(SystemClock.elapsedRealtime()));
        rig.fixture.waitMs(TapExplorer.MIN_OFF_MS+1);
        assertFalse((Boolean)get(rig.smart,"rfActive")); assertEquals("已离场",rf.blocked(SystemClock.elapsedRealtime()));
    }
    @Test public void olderNativeOnCannotReplaceTheNewerGenericContact() throws Exception {
        long old=SystemClock.elapsedRealtime(); rig.fixture.waitMs(500); generic(true);
        long serial=(Long)get(rig.smart,"tapSerial"), started=(Long)get(rig.smart,"tapStarted");
        VisitTracker.State before=tracker().snapshot(); nativeOn("old-contact",old);
        assertEquals(serial,get(rig.smart,"tapSerial")); assertEquals(started,get(rig.smart,"tapStarted"));
        assertEquals("",get(rig.smart,"nativeSessionKey")); assertEquals(before,tracker().snapshot());
    }
    @Test public void contactBindingPreservesSourceAndCancellationWithoutRebindingAnOlderVisit() {
        long elapsed=SystemClock.elapsedRealtime(), wall=System.currentTimeMillis();
        for(EvidenceIdentity.Origin origin:List.of(EvidenceIdentity.Origin.MODEL,EvidenceIdentity.Origin.EXPLORATION,EvidenceIdentity.Origin.MANUAL)) {
            VisitTracker tracker=new VisitTracker("boot");
            SmartEngine.Frame frame=new SmartEngine.Frame(Map.of("w:a",-50),Set.of(),elapsed,9,Map.of("w:a",elapsed));
            tracker.begin("generic",FrameCapture097Test.A,frame,elapsed,elapsed,wall,false);
            VisitTracker.State previous=tracker.snapshot();
            tracker.selected(FrameCapture097Test.B,"request",origin,elapsed,wall);
            VisitTracker.State selected=tracker.snapshot();
            assertTrue(tracker.bindContact("generic","native"));
            assertEquals(selected.origin(),tracker.origin()); assertEquals(selected.visit(),tracker.snapshot().visit());
            assertEquals(selected.episode(),tracker.snapshot().episode()); assertEquals(selected.clock(),tracker.snapshot().clock());
            assertTrue(tracker.rollbackSelection("request",previous,elapsed,wall));
            assertEquals("native",tracker.snapshot().contact()); assertEquals(previous.origin(),tracker.origin());
            tracker.off(elapsed,wall); assertFalse(tracker.bindContact("native","another"));
        }
    }
}
