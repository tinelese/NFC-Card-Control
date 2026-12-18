package io.github.tinelese.nfccardcontrol;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Provider-owned physical RF recovery; candidates cannot create contact identity. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class ProviderIngress0922Test {
    private static final int WALLET_UID = 1027, NFC_UID = 1028, OTHER_UID = 23456;
    private static final String A = "0102030405", B = "060708090A", CONTACT = "ingress:1";
    private EnvironmentProvider provider;
    private Bundle publisher;
    private final List<Bundle> received = new ArrayList<>();

    @Before public void setup() {
        advance(20000);
        assertTrue(RuntimeEnvironment.getApplication().getSharedPreferences("reader_config", 0).edit().clear().commit());
        install(Contract.WALLET, WALLET_UID); install(Contract.NFC, NFC_UID);
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        configure(true, List.of(A)); advance(1);
        publisher = identity("ingress"); authorize(publisher); advance(1);
    }
    private static void install(String name, int uid) {
        PackageInfo info = new PackageInfo(); info.packageName = name; info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = name; info.applicationInfo.uid = uid;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
    }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static void advance(long milliseconds) { ShadowSystemClock.advanceBy(Duration.ofMillis(milliseconds)); }
    private static void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private static Bundle access() {
        Bundle data = new Bundle(); data.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA); return data;
    }
    private static Bundle identity(String epoch) {
        Bundle data = access(); data.putString("readerLearningEpoch", epoch);
        data.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos()); return data;
    }
    private void authorize(Bundle identity) {
        ShadowBinder.setCallingUid(NFC_UID);
        assertEquals("OK", provider.call("readerInit", null, identity).getString("code"));
        assertTrue(provider.call("readerConfig", null, identity).getBoolean("readerLearningAccepted"));
    }
    private void configure(boolean enabled, List<String> aids) {
        Bundle data = new Bundle(); data.putBoolean("enabled", enabled);
        if (aids != null) data.putStringArrayList("accessAids", new ArrayList<>(aids));
        ShadowBinder.setCallingUid(WALLET_UID); provider.call("readerConfigWrite", null, data);
    }
    private static Bundle field(String type, String contact, long at, long generation) {
        Bundle data = new Bundle(); data.putString("type", type); data.putString("session", contact);
        data.putString("value", ""); data.putLong("at", at); data.putLong("revision", 0);
        data.putLong("readerLearningGeneration", generation); return data;
    }
    private void send(Bundle data) {
        ShadowBinder.setCallingUid(NFC_UID); provider.call("readerEvent", null, data);
    }
    private Bundle held() {
        ShadowBinder.setCallingUid(WALLET_UID); return provider.call("readerHeldFallback",null,access());
    }
    @Test public void heldDiscoveryIsBoundToPublisherCurrentFieldAndActualHci() {
        send(field("RF_ON",CONTACT,now(),0)); advance(1010);
        Bundle poll = field("DISCOVERY",CONTACT,now(),0); poll.putString("value","open"); send(poll);
        assertEquals(now(),held().getLong("discoveryAt",-1)); assertTrue(held().getBoolean("unmatched"));
        advance(1); Bundle hci = field("HCI",CONTACT,now(),0); hci.putString("value",A); hci.putString("fingerprint","");
        send(hci); assertEquals(-1,held().getLong("discoveryAt")); assertEquals(A,held().getString("hciAid"));
        advance(1); send(field("RF_OFF",CONTACT,now(),0)); assertFalse(held().getBoolean("fieldOn"));
    }
    @Test public void repeatedRequestEventIsBoundToTheCurrentField() {
        send(field("RF_ON",CONTACT,now(),0)); advance(1200);
        Bundle event = field("DISCOVERY",CONTACT,now(),0); event.putString("value","repeat"); send(event);
        assertEquals(now(),held().getLong("discoveryAt",-1));
        advance(1); event = field("DISCOVERY",CONTACT,now(),0); event.putString("value","end"); send(event);
        assertEquals(-1,held().getLong("discoveryAt"));
    }
    @Test public void previousSchemaCannotReadOrPublishAHeldTrial() {
        Bundle old = new Bundle(); old.putInt("candidateSchema",EnvironmentProvider.CANDIDATE_SCHEMA-1);
        ShadowBinder.setCallingUid(WALLET_UID); assertTrue(provider.call("readerHeldFallback",null,old).isEmpty());
        assertTrue(provider.call("readerCandidateState",null,old).isEmpty());
        ShadowBinder.setCallingUid(NFC_UID); old.putString("readerLearningEpoch","old");
        old.putLong("readerLearningStarted",SystemClock.elapsedRealtimeNanos());
        assertFalse(provider.call("readerConfig",null,old).getBoolean("readerLearningAccepted"));
    }
    @Test public void oldOfferCannotReopenAfterNewerWithdrawal() {
        send(field("RF_ON",CONTACT,now(),0)); advance(700);
        Bundle offer=field("DISCOVERY",CONTACT,now(),0); offer.putString("value","repeat"); send(offer);
        long original=held().getLong("discoveryEpoch");
        advance(2); Bundle end=field("DISCOVERY",CONTACT,now(),0); end.putString("value","end"); send(end);
        send(offer); assertEquals(-1,held().getLong("discoveryAt"));
        advance(1); offer.putLong("at",now()); send(offer); assertTrue(held().getLong("discoveryEpoch")>original);
    }
    @Test public void duplicateOffCannotPostponeDepartureOrReviveOldHci() {
        send(field("RF_ON",CONTACT,now(),0)); advance(20);
        Bundle hci=field("HCI",CONTACT,now(),0); hci.putString("fingerprint",""); hci.putString("value",A); send(hci);
        advance(1); send(field("RF_OFF",CONTACT,now(),0)); advance(300);
        send(field("RF_OFF",CONTACT,now(),0)); advance(51); assertTrue(held().isEmpty());
        send(field("RF_ON",CONTACT,now(),0)); assertEquals(-1,held().getLong("hciAt"));
    }
    private Bundle subscribe() {
        Bundle request = access(); request.putParcelable("reply", new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle event) { received.add(event); }
        });
        ShadowBinder.setCallingUid(WALLET_UID);
        Bundle result = provider.call("readerSubscribe", null, request);
        assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, result.getInt("candidateSchema", -1)); return result;
    }
    private void assertField(String type, String contact, long at, Bundle result) {
        assertEquals(Set.of("candidateSchema", "rfState"), result.keySet());
        Bundle field = result.getBundle("rfState"); assertNotNull(field);
        assertEquals(type, field.getString("type")); assertEquals(contact, field.getString("session"));
        assertEquals(at, field.getLong("at"));
    }
    private void assertNoField() { assertEquals(Set.of("candidateSchema"), subscribe().keySet()); }
    private static Bundle emptyCandidate(String contact, long generation) {
        Bundle data = field("CANDIDATE", contact, now(), generation);
        data.putString("scene", ""); data.putString("measurement", ""); data.putString("detail", "fixture");
        data.putBundle("matches", new Bundle()); data.putBoolean("evidenceReady", false); data.putBoolean("requestComplete", false);
        data.putLong("requestQualifiedAt", -1); data.putLong("requestObservedAt", -1); data.putLong("requestEpoch", -1);
        data.putStringArrayList("requestEligible", new ArrayList<>()); data.putStringArrayList("requestConflicts", new ArrayList<>());
        data.putLong("requestConflictAt", -1); return data;
    }

    @Test public void lateSubscriberRecoversOriginalAuthenticatedOnWithoutInventingAnObservation() {
        long observed = now(); Bundle original = field("RF_ON", CONTACT, observed, 0); send(original);
        advance(149); Bundle state = subscribe();
        assertField("RF_ON", CONTACT, observed, state);
        assertEquals(original.keySet(), state.getBundle("rfState").keySet());
        assertEquals(0, state.getBundle("rfState").getLong("readerLearningGeneration"));
        idle(); assertTrue("Recovery is a synchronous state read, not another callback", received.isEmpty());
        ShadowBinder.setCallingUid(WALLET_UID);
        assertEquals(Set.of("candidateSchema"), provider.call("readerCandidateState", null, access()).keySet());
    }

    @Test public void producerAndSubscriberMutationsCannotChangeTheRetainedPhysicalEdge() {
        long observed = now(); Bundle original = field("RF_ON", CONTACT, observed, 0); send(original);
        original.putString("session", "ingress:forged"); original.putLong("at", observed + 1);
        Bundle returned = subscribe(); returned.getBundle("rfState").putString("type", "RF_OFF");
        returned.getBundle("rfState").putLong("readerLearningGeneration", 99);
        assertField("RF_ON", CONTACT, observed, subscribe());
    }

    @Test public void recoveryExpiresAtTheOriginalThreeSecondLimitWithoutHeartbeatRenewal() {
        long observed = now(); send(field("RF_ON", CONTACT, observed, 0));
        advance(3000); assertField("RF_ON", CONTACT, observed, subscribe());
        advance(1); assertNoField(); assertNoField();
    }

    @Test public void latestOffIsReturnedInsteadOfEarlierOnAndResubscriptionDoesNotResendIt() {
        send(field("RF_ON", CONTACT, now(), 0)); advance(10);
        long off = now(); send(field("RF_OFF", CONTACT, off, 0));
        assertField("RF_OFF", CONTACT, off, subscribe());
        advance(1); assertField("RF_OFF", CONTACT, off, subscribe());
        idle(); assertTrue(received.isEmpty());
    }

    @Test public void candidatesAndHciCannotManufactureARecoverableField() {
        send(emptyCandidate(CONTACT, 0));
        Bundle hci = field("HCI", CONTACT, now(), 0); hci.putString("value", A); hci.putString("fingerprint", ""); send(hci);
        assertNoField();
        ShadowBinder.setCallingUid(WALLET_UID);
        assertEquals("CANDIDATE", provider.call("readerCandidateState", null, access()).getString("type"));
    }

    @Test public void replayRequiresExplicitCurrentGenerationAndCurrentPublisher() {
        Bundle missingGeneration = field("RF_ON", CONTACT, now(), 0); missingGeneration.remove("readerLearningGeneration"); send(missingGeneration);
        assertNoField(); advance(1);
        send(field("RF_ON", CONTACT, now(), 1)); assertNoField();
        send(field("RF_ON", "other:1", now(), 0)); assertNoField();
        long observed = now(); send(field("RF_ON", CONTACT, observed, 0)); assertField("RF_ON", CONTACT, observed, subscribe());
    }

    @Test public void pauseAndResumeDiscardOldEdgesEvenWhenTheNativeCallbackWasDelayed() {
        long observed = now(); Bundle old = field("RF_ON", CONTACT, observed, 0); send(old);
        advance(1); configure(false, null); assertNoField();
        advance(1); send(field("RF_ON", CONTACT, now(), 0)); assertNoField();
        configure(true, null); send(old); assertNoField();
        advance(1); long resumed = now(); send(field("RF_ON", CONTACT, resumed, 0));
        assertField("RF_ON", CONTACT, resumed, subscribe());
    }

    @Test public void catalogBoundaryRevokesReplayButAnUnchangedCatalogDoesNot() {
        long observed = now(); Bundle old = field("RF_ON", CONTACT, observed, 0); send(old);
        configure(true, List.of(A)); assertField("RF_ON", CONTACT, observed, subscribe());
        advance(1); configure(true, List.of(A, B)); assertNoField();
        send(old); assertNoField();
        send(field("RF_ON", CONTACT, now(), 0)); assertNoField();
        advance(1); long fresh = now(); send(field("RF_ON", CONTACT, fresh, 0));
        assertField("RF_ON", CONTACT, fresh, subscribe());
    }

    @Test public void successfulClearRequiresANewGenerationAndANewPhysicalTime() {
        long observed = now(); send(field("RF_ON", CONTACT, observed, 0)); advance(1);
        ShadowBinder.setCallingUid(WALLET_UID);
        assertEquals("OK", provider.call("readerClear", null, null).getString("code")); assertNoField();
        send(field("RF_ON", CONTACT, now(), 0)); assertNoField();
        send(field("RF_ON", CONTACT, observed, 1)); assertNoField();
        send(field("RF_ON", CONTACT, now(), 1)); assertNoField();
        advance(1); long fresh = now(); send(field("RF_ON", CONTACT, fresh, 1));
        Bundle state = subscribe(); assertField("RF_ON", CONTACT, fresh, state);
        assertEquals(1, state.getBundle("rfState").getLong("readerLearningGeneration"));
    }

    @Test public void newPublisherMustFinishItsHandshakeAndObserveANewEdge() {
        long observed = now(); send(field("RF_ON", CONTACT, observed, 0));
        ShadowBinder.setCallingUid(NFC_UID); assertTrue(provider.call("readerConfig", null, publisher).getBoolean("readerLearningAccepted"));
        assertField("RF_ON", CONTACT, observed, subscribe());
        advance(1); Bundle replacement = identity("replacement"); ShadowBinder.setCallingUid(NFC_UID);
        assertEquals("OK", provider.call("readerInit", null, replacement).getString("code"));
        send(field("RF_ON", CONTACT, now(), 0)); send(field("RF_ON", "replacement:1", now(), 0)); assertNoField();
        ShadowBinder.setCallingUid(NFC_UID); assertTrue(provider.call("readerConfig", null, replacement).getBoolean("readerLearningAccepted"));
        send(field("RF_ON", "replacement:1", observed, 0)); assertNoField();
        advance(1); long fresh = now(); send(field("RF_ON", "replacement:1", fresh, 0));
        assertField("RF_ON", "replacement:1", fresh, subscribe());
    }

    @Test public void providerRecreationRetainsNoProcessLocalFieldSnapshot() {
        send(field("RF_ON", CONTACT, now(), 0));
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get(); assertNoField();
        authorize(publisher); assertNoField();
    }

    @Test public void staleOffFromEarlierContactCannotCloseTheNewContact() {
        send(field("RF_ON", CONTACT, now(), 0)); advance(1);
        long currentOn = now(); send(field("RF_ON", "ingress:2", currentOn, 0)); subscribe();
        advance(1); send(field("RF_OFF", CONTACT, now(), 0)); idle();
        assertTrue(received.isEmpty()); assertField("RF_ON", "ingress:2", currentOn, subscribe());
    }

    @Test public void reorderedOlderEdgesCannotReplaceNewerOffAndSameTimeOnCannotReopenIt() {
        long on = now(); send(field("RF_ON", CONTACT, on, 0)); advance(10);
        long off = now(); send(field("RF_OFF", CONTACT, off, 0)); subscribe();
        send(field("RF_ON", CONTACT, on, 0)); send(field("RF_OFF", CONTACT, on, 0));
        send(field("RF_ON", CONTACT, off, 0)); idle(); assertTrue(received.isEmpty());
        assertField("RF_OFF", CONTACT, off, subscribe());
    }

    @Test public void aGenuineLaterShortFieldBounceCanResumeTheSamePhysicalContact() {
        send(field("RF_ON", CONTACT, now(), 0)); advance(10); send(field("RF_OFF", CONTACT, now(), 0));
        advance(1); long resumed = now(); send(field("RF_ON", CONTACT, resumed, 0));
        assertField("RF_ON", CONTACT, resumed, subscribe());
    }

    @Test public void failedAndLegacySubscriptionsCannotReplaceTheCurrentSubscriber() {
        subscribe(); Bundle legacy = access(); legacy.putInt("candidateSchema", 3);
        ShadowBinder.setCallingUid(WALLET_UID);
        assertEquals("INCOMPATIBLE_CANDIDATE_SCHEMA", provider.call("readerSubscribe", null, legacy).getString("code"));
        assertTrue(provider.call("readerCandidateState", null, legacy).isEmpty());
        Bundle invalid = access(); invalid.putString("reply", "invalid");
        assertEquals("INVALID_RECEIVER", provider.call("readerSubscribe", null, invalid).getString("code"));
        send(field("RF_ON", CONTACT, now(), 0)); idle(); assertEquals(1, received.size());
        assertField("RF_ON", CONTACT, now(), subscribe());
        advance(1); Bundle legacyPublisher = identity("old-schema"); legacyPublisher.putInt("candidateSchema", 3);
        ShadowBinder.setCallingUid(NFC_UID);
        assertEquals("INVALID", provider.call("readerInit", null, legacyPublisher).getString("code"));
        assertFalse(provider.call("readerConfig", null, legacyPublisher).getBoolean("readerLearningAccepted"));
        assertField("RF_ON", CONTACT, received.get(0).getLong("at"), subscribe());
    }

    @Test public void onlyWalletMayReadPhysicalStateAndUnsubscribeDoesNotExposeIt() {
        send(field("RF_ON", CONTACT, now(), 0));
        ShadowBinder.setCallingUid(OTHER_UID);
        assertThrows(SecurityException.class, () -> provider.call("readerSubscribe", null, access()));
        ShadowBinder.setCallingUid(NFC_UID);
        assertThrows(SecurityException.class, () -> provider.call("readerSubscribe", null, access()));
        ShadowBinder.setCallingUid(WALLET_UID);
        assertEquals(Set.of("candidateSchema"), provider.call("readerSubscribe", null, access()).keySet());
        advance(1); send(field("RF_OFF", CONTACT, now(), 0)); idle(); assertTrue(received.isEmpty());
    }

    @Test public void postHciFullRetryCanRenewLeaseButPollingAndOldEventsCannot() {
        send(field("RF_ON",CONTACT,now(),0)); advance(230);
        Bundle hci=field("HCI",CONTACT,now(),0); hci.putString("value",A); hci.putString("fingerprint",""); send(hci);
        Bundle stale=field("DISCOVERY",CONTACT,now(),0); stale.putString("value","repeat"); send(stale);
        assertEquals(-1,held().getLong("discoveryAt"));
        advance(650); Bundle repeat=field("DISCOVERY",CONTACT,now(),0); repeat.putString("value","repeat"); send(repeat);
        assertEquals(now(),held().getLong("discoveryAt"));
        advance(1); Bundle poll=field("DISCOVERY",CONTACT,now(),0); poll.putString("value","open"); send(poll);
        assertEquals(-1,held().getLong("discoveryAt"));
    }

    @Test public void stalledLeaseRequiresActualHciAndSurvivesOnlySameContactShortBounce() {
        send(field("RF_ON",CONTACT,now(),0)); advance(200);
        Bundle stall=field("STALLED",CONTACT,now(),0); stall.putString("value",A); send(stall);
        assertEquals(-1,held().getLong("stalledAt",-1));
        Bundle hci=field("HCI",CONTACT,now(),0); hci.putString("value",A); hci.putString("fingerprint",""); send(hci);
        advance(1);send(field("RF_OFF",CONTACT,now(),0));advance(2);send(field("RF_ON",CONTACT,now(),0));
        advance(900); stall=field("STALLED",CONTACT,now(),0); stall.putString("value",A); send(stall);
        Bundle discovery=field("DISCOVERY",CONTACT,now(),0); discovery.putString("value","stalled");send(discovery);
        assertEquals(now(),held().getLong("discoveryAt")); assertEquals(A,held().getString("stalledAid"));
        advance(1); send(field("RF_OFF",CONTACT,now(),0)); assertFalse(held().getBoolean("fieldOn"));
        advance(351);send(field("RF_ON","new-contact",now(),0)); assertEquals(-1,held().getLong("stalledAt",-1));
    }


    @Test public void discoveryEpochSurvivesRefreshAndShortGapButNotWithdrawal() {
        send(field("RF_ON",CONTACT,now(),0)); advance(700);
        Bundle offer=field("DISCOVERY",CONTACT,now(),0); offer.putString("value","repeat"); send(offer);
        long epoch=held().getLong("discoveryEpoch",-1), original=held().getLong("discoveryAt"); assertTrue(epoch>0);
        advance(210); offer.putLong("at",now()); send(offer);
        assertEquals(epoch,held().getLong("discoveryEpoch")); assertTrue(held().getLong("discoveryAt")>original);
        advance(1); send(field("RF_OFF",CONTACT,now(),0));
        assertEquals(epoch,held().getLong("discoveryEpoch")); assertFalse(held().getBoolean("fieldOn"));
        advance(20); send(field("RF_ON",CONTACT,now(),0));
        assertEquals(epoch,held().getLong("discoveryEpoch")); assertTrue(held().getBoolean("fieldOn"));
        advance(1); offer.putLong("at",now()); offer.putString("value","end"); send(offer);
        assertEquals(-1,held().getLong("discoveryAt"));
        offer.putString("value","repeat"); send(offer);
        assertTrue("Same millisecond cannot reuse a withdrawn capability",held().getLong("discoveryEpoch")>epoch);
    }
    @Test public void offSnapshotExpiresBySourceTimeWithoutHandlerOrNewContact() {
        send(field("RF_ON",CONTACT,now(),0)); advance(700);
        Bundle offer=field("DISCOVERY",CONTACT,now(),0); offer.putString("value","repeat"); send(offer);
        advance(1); send(field("RF_OFF",CONTACT,now(),0)); advance(349); assertFalse(held().isEmpty());
        advance(1); assertTrue(held().isEmpty());
        advance(1);send(field("RF_ON",CONTACT,now(),0)); assertEquals(-1,held().getLong("discoveryAt"));
    }
}
