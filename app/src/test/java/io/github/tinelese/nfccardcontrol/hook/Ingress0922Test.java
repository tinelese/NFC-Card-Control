package io.github.tinelese.nfccardcontrol.hook;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.FrameworkResultReceiver;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowBinder;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Ordered ingress tests: the Provider boundary retains original source events.
 * ProviderIngress0922Test separately verifies its UID, publisher and cache contract. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, shadows=FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class Ingress0922Test {
    public static class Broker extends FrameCapture097Test.Broker {
        static Bundle field;
        static ResultReceiver subscriber;
        static int subscriptions, subscriptionSchema;
        static boolean failCandidateRead;
        static Runnable duringCandidateRead;
        static EnvironmentProvider realReaderProvider;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerSubscribe")) {
                subscriptions++;
                subscriber = extras.getParcelable("reply", ResultReceiver.class);
                if (realReaderProvider != null) return readerCall(1027, method, extras);
                Bundle state = new Bundle(); state.putInt("candidateSchema", subscriptionSchema);
                if (field != null) state.putBundle("rfState", field.deepCopy());
                return state;
            }
            if (method.equals("readerCandidateState")) {
                Runnable change = duringCandidateRead; duringCandidateRead = null;
                if (change != null) change.run();
                if (failCandidateRead) throw new IllegalStateException("fixture candidate read unavailable");
                if (realReaderProvider != null) return readerCall(1027, method, extras);
            }
            if (realReaderProvider != null && method.equals("readerConfigWrite")) return readerCall(1027, method, extras);
            return super.call(method, arg, extras);
        }
        static Bundle readerCall(int caller, String method, Bundle extras) {
            int previous = Binder.getCallingUid(); ShadowBinder.setCallingUid(caller);
            try { return realReaderProvider.call(method, null, extras); }
            finally { ShadowBinder.setCallingUid(previous); }
        }
        static void sourceField(String type, String session, long at) {
            field = event(type, "", session, at);
            if (realReaderProvider != null) { readerCall(1028, "readerEvent", field); return; }
            if (subscriber != null) subscriber.send(0, field.deepCopy());
        }
        static void sourceCandidate(Bundle value) {
            Review060RegressionTest.Broker.candidate = value.deepCopy();
            if (realReaderProvider != null) {
                Bundle event = value.deepCopy(); event.remove("candidateSchema");
                readerCall(1028, "readerEvent", event); return;
            }
            if (subscriber != null) subscriber.send(0, value.deepCopy());
        }
    }
    private FrameCapture097Test.Rig rig;
    @Before public void setup() throws Exception {
        rig = new FrameCapture097Test.Rig(); rig.setup();
        set(rig.smart, "tapSerial", 0L); set(rig.smart, "handledTap", 0L);
        Broker.field = null; Broker.subscriber = null; Broker.subscriptions = 0;
        Broker.subscriptionSchema = EnvironmentProvider.CANDIDATE_SCHEMA;
        Broker.failCandidateRead = false; Broker.duringCandidateRead = null;
        Broker.realReaderProvider = null;
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
    }
    @After public void cleanup() { rig.close(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static Bundle event(String type, String aid, String contact, long at) {
        Bundle event = FrameCapture097Test.event(type, aid, contact, at);
        event.putLong("revision", 0); event.putLong("readerLearningGeneration", 0); return event;
    }
    private Bundle candidate(String contact, long at) {
        Bundle value = event("CANDIDATE", FrameCapture097Test.B, contact, at), matches = new Bundle();
        matches.putInt(FrameCapture097Test.B, 95); value.putBundle("matches", matches);
        value.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA); value.putLong("revision", 1);
        value.putBoolean("evidenceReady", false); value.putBoolean("requestComplete", true);
        value.putStringArrayList("requestConflicts", new ArrayList<>()); value.putLong("requestConflictAt", -1);
        value.putStringArrayList("requestEligible", Review060RegressionTest.requestEligible(rig.smart, true));
        value.putLong("requestQualifiedAt", at); value.putLong("requestObservedAt", at); value.putLong("requestEpoch", 1);
        value.putString("scene", ""); value.putString("measurement", "protocol:" + contact);
        value.putString("detail", "fixture exact request"); return value;
    }
    private void subscribe() throws Exception {
        var method = SmartCoordinator.class.getDeclaredMethod("subscribeReader"); method.setAccessible(true); method.invoke(rig.smart);
    }
    private void generic() {
        rig.smart.nfcIntent(rig.fixture.context, new Intent("com.miui.nfc.action.RF_ON"));
    }
    private VisitTracker tracker() throws Exception { return (VisitTracker)get(rig.smart, "visits"); }
    private RfSession rf() throws Exception { return (RfSession)get(rig.smart, "rfSession"); }
    private long wall() throws Exception { return ((java.util.function.LongSupplier)get(rig.smart, "wallClock")).getAsLong(); }
    private void finish(String contact) {
        Broker.sourceField("RF_OFF", contact, now()); rig.fixture.idle(); rig.fixture.waitMs(TapExplorer.MIN_OFF_MS + 1);
    }

    @Test public void nativeOnAndExactCandidateBeforeSubscriptionRecoverThroughGenericRefresh() throws Exception {
        long on = now(); Broker.sourceField("RF_ON", "publisher:3", on);
        FrameCapture097Test.advance(49); Broker.sourceCandidate(candidate("publisher:3", now()));
        generic(); long started = (Long)get(rig.smart, "tapStarted"); rig.fixture.idle(); rig.fixture.waitMs(300);
        assertTrue(Broker.subscriptions > 0); assertEquals("publisher:3", get(rig.smart, "nativeSessionKey"));
        assertEquals(1L, get(rig.smart, "tapSerial")); assertEquals(started, get(rig.smart, "tapStarted"));
        assertEquals("publisher:3", tracker().snapshot().contact());
        assertEquals(List.of(FrameCapture097Test.B), rig.activations);
        assertEquals(on, get(rig.smart, "lastNativeFieldAt"));
        subscribe(); rig.fixture.idle(); assertEquals(List.of(FrameCapture097Test.B), rig.activations);
        Broker.subscriber.send(0, event("HCI", FrameCapture097Test.B, "publisher:3", now())); rig.fixture.idle();
        rig.smart.nfcIntent(rig.fixture.context, new Intent("com.miui.nfc.action.TRANSACTION")
            .putExtra("com.miui.nfc.extras.AID", new byte[]{6,7,8,9,10})); rig.fixture.idle();
        assertEquals(1L, get(rig.smart, "nativeHciCount")); assertEquals(1L, get(rig.smart, "unknownExchanges"));
        assertEquals(1L, get(rig.smart, "duplicateExchanges"));
    }

    @Test public void oldNativeContactThenLostNewOnAndLateGenericRecoverTheNewContact() throws Exception {
        subscribe(); Broker.sourceField("RF_ON", "publisher:2", now()); rig.fixture.idle();
        rig.fixture.waitMs(30); finish("publisher:2"); rig.fixture.waitMs(13000);
        assertEquals("publisher:2", get(rig.smart, "nativeSessionKey"));
        Broker.subscriber = null; long on = now(); Broker.sourceField("RF_ON", "publisher:3", on);
        FrameCapture097Test.advance(49); Broker.sourceCandidate(candidate("publisher:3", now()));
        generic(); assertEquals("", get(rig.smart, "nativeSessionKey"));
        rig.fixture.idle(); rig.fixture.waitMs(300);
        assertEquals("publisher:3", get(rig.smart, "nativeSessionKey")); assertEquals(2L, get(rig.smart, "tapSerial"));
        assertEquals(List.of(FrameCapture097Test.B), rig.activations);
        assertFalse(((TapExplorer)get(rig.smart, "explorer")).retrying());
    }

    @Test public void nativeFirstThenGenericDoesNotReplaceItsContactOrClaim() throws Exception {
        subscribe(); Broker.sourceField("RF_ON", "publisher:1", now()); rig.fixture.idle();
        assertTrue(rf().claim(now())); VisitTracker.State before = tracker().snapshot();
        rig.fixture.waitMs(49); generic(); rig.fixture.idle(); subscribe(); rig.fixture.idle();
        assertEquals("publisher:1", get(rig.smart, "nativeSessionKey")); assertEquals(1L, get(rig.smart, "tapSerial"));
        assertEquals(before.visit(), tracker().snapshot().visit()); assertEquals(before.origin(), tracker().origin());
        assertEquals("本次已提交候选", rf().blocked(now()));
    }

    @Test public void replayBindsTheExistingSourceAndPreservesItsCancellation() throws Exception {
        generic(); rig.fixture.idle(); VisitTracker.State previous = tracker().snapshot();
        tracker().selected(FrameCapture097Test.B, "queued-execution", EvidenceIdentity.Origin.MODEL, now(), wall());
        VisitTracker.State selected = tracker().snapshot(); assertTrue(rf().claim(now()));
        Broker.field = event("RF_ON", "", "publisher:bound", (Long)get(rig.smart, "tapStarted"));
        subscribe(); rig.fixture.idle(); subscribe(); rig.fixture.idle();
        assertEquals(selected.visit(), tracker().snapshot().visit()); assertEquals(selected.episode(), tracker().snapshot().episode());
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker().origin()); assertEquals("本次已提交候选", rf().blocked(now()));
        assertEquals("publisher:bound", tracker().snapshot().contact());
        assertTrue(tracker().rollbackSelection("queued-execution", previous, now(), wall()));
        assertEquals("publisher:bound", tracker().snapshot().contact()); assertEquals(previous.origin(), tracker().origin());
        assertEquals(1L, get(rig.smart, "acceptedFields"));
    }

    @Test public void subscriptionOriginalOnAtThreeSecondsKeepsItsOriginalDeadline() throws Exception {
        long on = now(); Broker.sourceField("RF_ON", "publisher:limit", on); FrameCapture097Test.advance(3000);
        subscribe(); rig.fixture.idle();
        assertEquals("publisher:limit", get(rig.smart, "nativeSessionKey")); assertEquals(on, get(rig.smart, "tapStarted"));
        assertEquals("选卡窗口已过期", rf().blocked(now()));
        assertTrue(rig.activations.isEmpty());
    }

    @Test public void originalOnBeyondThreeSecondsCannotBeRenewedByAFreshCandidate() throws Exception {
        long on = now(); Broker.sourceField("RF_ON", "publisher:expired", on); FrameCapture097Test.advance(3001);
        Broker.sourceCandidate(candidate("publisher:expired", now())); generic(); rig.fixture.idle();
        assertEquals("", get(rig.smart, "nativeSessionKey")); assertEquals(1L, get(rig.smart, "tapSerial"));
        assertTrue(rig.activations.isEmpty()); assertEquals(-1L, get(rig.smart, "nativeCandidateRevision"));
    }

    @Test public void oldNativeOnWithinTtlCannotBindANewerGenericContactOutsideTheSameContactTolerance() throws Exception {
        long on = now(); Broker.sourceField("RF_ON", "publisher:older", on); FrameCapture097Test.advance(251);
        Broker.sourceCandidate(candidate("publisher:older", now())); generic(); rig.fixture.idle();
        assertEquals("", get(rig.smart, "nativeSessionKey")); assertEquals(1L, get(rig.smart, "tapSerial"));
        assertTrue(rig.activations.isEmpty()); assertEquals(-1L, get(rig.smart, "nativeCandidateRevision"));
    }

    @Test public void offDeliveredDuringCandidateReadDefeatsTheEarlierOnSnapshot() throws Exception {
        long on = now(); Broker.sourceField("RF_ON", "publisher:race", on);
        FrameCapture097Test.advance(49); Broker.sourceCandidate(candidate("publisher:race", now()));
        long off = now();
        Broker.duringCandidateRead = () -> Broker.sourceField("RF_OFF", "publisher:race", now());
        subscribe(); rig.fixture.idle(); rig.fixture.waitMs(TapExplorer.MIN_OFF_MS + 1);
        assertFalse((Boolean)get(rig.smart, "rfActive")); assertEquals(0L, get(rig.smart, "acceptedFields"));
        assertTrue(rig.activations.isEmpty()); assertEquals(off, get(rig.smart, "lastNativeFieldAt"));
    }

    @Test public void equalTimestampOffCannotBeUndoneByAReplayedOnOrLateGeneric() throws Exception {
        subscribe(); long on = now(); Broker.sourceField("RF_ON", "publisher:equal", on); rig.fixture.idle();
        assertTrue(rf().claim(now())); Broker.sourceField("RF_OFF", "publisher:equal", on); rig.fixture.idle();
        Broker.field = event("RF_ON", "", "publisher:equal", on); subscribe(); rig.fixture.idle(); generic(); rig.fixture.idle();
        assertEquals(on, get(rig.smart, "pendingOffAt")); assertEquals(1L, get(rig.smart, "tapSerial"));
        rig.fixture.waitMs(TapExplorer.MIN_OFF_MS + 1);
        assertFalse((Boolean)get(rig.smart, "rfActive")); assertTrue(rig.activations.isEmpty());
    }

    @Test public void repeatedOffReplayDoesNotPostponeDepartureAndOldSessionOffDoesNotCloseANewOne() throws Exception {
        subscribe(); Broker.sourceField("RF_ON", "publisher:one", now()); rig.fixture.idle(); rig.fixture.waitMs(10);
        long off = now(); Broker.sourceField("RF_OFF", "publisher:one", off); rig.fixture.idle();
        rig.fixture.waitMs(100); subscribe(); rig.fixture.idle();
        assertEquals(off, get(rig.smart, "pendingOffAt")); assertEquals(1L, get(rig.smart, "rfOffCount"));
        rig.fixture.waitMs(TapExplorer.MIN_OFF_MS - 99); assertFalse((Boolean)get(rig.smart, "rfActive"));
        Broker.sourceField("RF_ON", "publisher:two", now()); rig.fixture.idle(); rig.fixture.waitMs(1);
        Broker.subscriber.send(0, event("RF_OFF", "", "publisher:one", now())); rig.fixture.idle();
        assertEquals("publisher:two", get(rig.smart, "nativeSessionKey")); assertTrue((Boolean)get(rig.smart, "rfActive"));
        assertEquals(-1L, get(rig.smart, "pendingOffAt"));
    }

    @Test public void candidateLookupFailureStillRestoresOnlyTheRealRfEdge() throws Exception {
        long on = now(); Broker.sourceField("RF_ON", "publisher:available-rf", on); Broker.failCandidateRead = true;
        subscribe(); rig.fixture.idle();
        assertEquals("publisher:available-rf", get(rig.smart, "nativeSessionKey")); assertEquals(on, get(rig.smart, "tapStarted"));
        assertTrue(rig.activations.isEmpty());
    }

    @Test public void candidateWithoutAnAuthenticatedRfSnapshotCannotCreateContact() throws Exception {
        Broker.sourceCandidate(candidate("publisher:no-rf", now())); generic(); rig.fixture.idle();
        assertEquals("", get(rig.smart, "nativeSessionKey")); assertEquals(-1L, get(rig.smart, "nativeCandidateRevision"));
        assertTrue(rig.activations.isEmpty());
    }

    @Test public void schemaThreeSubscriptionCannotRestoreTheNewRequestContract() throws Exception {
        Broker.subscriptionSchema = 3; Broker.sourceField("RF_ON", "publisher:old-schema", now());
        Broker.sourceCandidate(candidate("publisher:old-schema", now())); generic(); rig.fixture.idle();
        assertEquals("", get(rig.smart, "nativeSessionKey")); assertEquals(-1L, get(rig.smart, "nativeCandidateRevision"));
        assertTrue(rig.activations.isEmpty());
    }

    private void useRealReaderProvider() {
        for (String name : List.of(Contract.WALLET, Contract.NFC)) {
            PackageInfo info = new PackageInfo(); info.packageName = name; info.applicationInfo = new ApplicationInfo();
            info.applicationInfo.packageName = name; info.applicationInfo.uid = name.equals(Contract.WALLET) ? 1027 : 1028;
            if (name.equals(Contract.WALLET)) { info.versionName = Contract.WALLET_VERSION; info.setLongVersionCode(Contract.WALLET_CODE); }
            shadowOf(rig.fixture.context.getPackageManager()).installPackage(info);
        }
        assertTrue(rig.fixture.context.getSharedPreferences("reader_config", 0).edit().clear().commit());
        Broker.realReaderProvider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        // Creating the manifest Provider also registers its authority in Robolectric.
        // Restore the bridge so reader RPCs reach the real delegate with wallet UID,
        // while radio and hardware remain the controlled integration fixtures.
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        Bundle config = new Bundle(); config.putBoolean("enabled", true);
        config.putStringArrayList("accessAids", Review060RegressionTest.requestEligible(rig.smart, true));
        Broker.readerCall(1027, "readerConfigWrite", config); FrameCapture097Test.advance(1);
        Bundle identity = new Bundle(); identity.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        identity.putString("readerLearningEpoch", "real-replay"); identity.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos());
        assertEquals("OK", Broker.readerCall(1028, "readerInit", identity).getString("code"));
        assertTrue(Broker.readerCall(1028, "readerConfig", identity).getBoolean("readerLearningAccepted"));
        FrameCapture097Test.advance(1);
    }
    private void assertOlderOffReplayCannotSuspendNewGeneric(long gap) throws Exception {
        useRealReaderProvider(); Broker.sourceField("RF_ON", "real-replay:old", now());
        FrameCapture097Test.advance(10); long oldOff = now(); Broker.sourceField("RF_OFF", "real-replay:old", oldOff);
        FrameCapture097Test.advance(gap); long started = now(); generic(); rig.fixture.idle();
        assertTrue(Broker.subscriptions > 0); assertEquals("", get(rig.smart, "nativeSessionKey"));
        assertEquals(started, get(rig.smart, "tapStarted")); assertEquals(-1L, get(rig.smart, "pendingOffAt"));
        assertEquals(0L, get(rig.smart, "rfOffCount")); assertTrue((Boolean)get(rig.smart, "rfActive"));
        Bundle proof = new Bundle(); proof.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        proof.putParcelable("reply", Broker.subscriber);
        assertEquals(oldOff, Broker.readerCall(1027, "readerSubscribe", proof).getBundle("rfState").getLong("at"));
        Broker.sourceField("RF_ON", "real-replay:new", started); rig.fixture.idle();
        rig.fixture.waitMs(49); Broker.sourceCandidate(candidate("real-replay:new", now())); rig.fixture.idle(); rig.fixture.waitMs(300);
        assertEquals("real-replay:new", get(rig.smart, "nativeSessionKey")); assertEquals(1L, get(rig.smart, "tapSerial"));
        assertEquals(-1L, get(rig.smart, "pendingOffAt")); assertEquals(List.of(FrameCapture097Test.B), rig.activations);
    }
    @Test public void realProviderOldOffOneSecondBeforeNewGenericCannotCancelItsNewNativeCandidate() throws Exception {
        assertOlderOffReplayCannotSuspendNewGeneric(1000);
    }
    @Test public void realProviderOldOffWithinOnBindingToleranceStillCannotCancelNewGeneric() throws Exception {
        assertOlderOffReplayCannotSuspendNewGeneric(100);
    }
    @Test public void equalTimeUnboundOffStillSuspendsAndKeepsItsOriginalDebounce() throws Exception {
        generic(); long started = (Long)get(rig.smart, "tapStarted"); rig.fixture.idle();
        Broker.sourceField("RF_OFF", "publisher:same", started); rig.fixture.idle();
        assertEquals(started, get(rig.smart, "pendingOffAt")); assertEquals(1L, get(rig.smart, "rfOffCount"));
        rig.fixture.waitMs(TapExplorer.MIN_OFF_MS + 1); assertFalse((Boolean)get(rig.smart, "rfActive"));
    }
}
