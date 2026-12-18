package io.github.tinelese.nfccardcontrol;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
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

/** Real provider admission, retained state and subscription ownership for request inventories. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class RequestInventory0913Test {
    private static final int WALLET_UID = 1027, NFC_UID = 1028, OTHER_UID = 23456;
    private static final String A = "0102030405", B = "060708090A", C = "1112131415";
    private static final String CONTACT = "inventory:current";
    private EnvironmentProvider provider;
    private Bundle publisher;
    private final List<Bundle> received = new ArrayList<>();

    @Before public void setup() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        assertTrue(RuntimeEnvironment.getApplication().getSharedPreferences("reader_config", 0).edit().clear().commit());
        install(Contract.WALLET, WALLET_UID); install(Contract.NFC, NFC_UID);
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        configure(true, List.of(A, B)); advance();
        publisher = publisherIdentity("inventory"); authorizePublisher(publisher);
        // Authorization establishes its own cutoff after the earlier config write.
        advance();
        subscribe();
        Bundle field = new Bundle(); field.putString("type", "RF_ON"); field.putString("session", CONTACT);
        field.putString("value", ""); field.putLong("at", now()); field.putLong("revision", 0);
        send(field); idle(); received.clear();
    }
    private void subscribe() {
        Bundle subscription = candidateAccess();
        subscription.putParcelable("reply", new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle data) { received.add(data); }
        });
        ShadowBinder.setCallingUid(WALLET_UID); provider.call("readerSubscribe", null, subscription);
    }
    private static void install(String name, int uid) {
        PackageInfo info = new PackageInfo(); info.packageName = name; info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = name; info.applicationInfo.uid = uid;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
    }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static Bundle publisherIdentity(String epoch) {
        Bundle identity = candidateAccess(); identity.putString("readerLearningEpoch", epoch);
        identity.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos()); return identity;
    }
    private void authorizePublisher(Bundle identity) {
        ShadowBinder.setCallingUid(NFC_UID);
        assertEquals("OK", provider.call("readerInit", null, identity).getString("code"));
        Bundle config = provider.call("readerConfig", null, identity);
        assertTrue(config.getBoolean("readerLearningAccepted"));
        assertTrue(config.get("candidateSchema") instanceof Integer);
        assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, config.getInt("candidateSchema"));
        assertEquals(identity.getString("readerLearningEpoch"), config.getString("readerLearningEpoch"));
        assertEquals(identity.getLong("readerLearningStarted"), config.getLong("readerLearningStarted"));
    }
    private static Bundle candidateAccess() {
        Bundle request = new Bundle(); request.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA); return request;
    }
    private static void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private static void advance() { ShadowSystemClock.advanceBy(Duration.ofMillis(1)); }
    private void configure(boolean enabled, List<String> aids) {
        Bundle config = new Bundle(); config.putBoolean("enabled", enabled);
        if (aids != null) config.putStringArrayList("accessAids", new ArrayList<>(aids));
        ShadowBinder.setCallingUid(WALLET_UID); provider.call("readerConfigWrite", null, config);
    }
    private void send(Bundle event) {
        ShadowBinder.setCallingUid(NFC_UID); provider.call("readerEvent", null, event);
    }
    private Bundle state() {
        ShadowBinder.setCallingUid(WALLET_UID); Bundle state = provider.call("readerCandidateState", null, candidateAccess());
        assertTrue(state.get("candidateSchema") instanceof Integer);
        assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, state.getInt("candidateSchema")); return state;
    }
    private boolean noCandidate() { return state().keySet().equals(Set.of("candidateSchema")); }
    private static Bundle candidate(String target, long revision, boolean complete, ArrayList<String> eligible) {
        return candidateFor(CONTACT, target, revision, complete, eligible);
    }
    private static Bundle candidateFor(String contact, String target, long revision, boolean complete, ArrayList<String> eligible) {
        Bundle event = new Bundle(), matches = new Bundle(); if (!target.isEmpty()) matches.putInt(target, 95);
        event.putString("type", "CANDIDATE"); event.putString("value", target); event.putString("session", contact);
        event.putLong("at", now()); event.putLong("revision", revision); event.putLong("readerLearningGeneration", 0);
        event.putBundle("matches", matches); event.putString("scene", ""); event.putString("measurement", "request:" + revision);
        event.putString("detail", "complete request inventory fixture"); event.putBoolean("evidenceReady", false);
        event.putBoolean("requestComplete", complete); event.putStringArrayList("requestEligible", eligible);
        event.putStringArrayList("requestConflicts", new ArrayList<>()); event.putLong("requestConflictAt", -1);
        event.putLong("requestQualifiedAt", complete ? now() : -1); event.putLong("requestObservedAt", complete ? now() : -1);
        event.putLong("requestEpoch", complete ? revision : -1); return event;
    }
    private static ArrayList<String> aids(int count) {
        ArrayList<String> result = new ArrayList<>(); result.add(A);
        for (int index = 1; index < count; index++) result.add(String.format(java.util.Locale.ROOT, "A0000000%02X", index));
        return result;
    }
    private static void assertSnapshot(Bundle event, String target, List<String> eligible, long revision) {
        assertEquals(target, event.getString("value")); assertEquals(revision, event.getLong("revision"));
        assertEquals(List.of(), event.getStringArrayList("requestConflicts")); assertEquals(-1, event.getLong("requestConflictAt"));
        assertEquals(eligible, event.getStringArrayList("requestEligible"));
        assertEquals(Set.of(target), event.getBundle("matches").keySet()); assertEquals(95, event.getBundle("matches").getInt(target));
    }
    private static Bundle conflict(long revision, long observed, ArrayList<String> eligible, ArrayList<String> conflicts) {
        Bundle event = candidate("", revision, false, eligible);
        event.putStringArrayList("requestConflicts", conflicts); event.putLong("requestConflictAt", observed); return event;
    }
    private static void assertConflict(Bundle event, List<String> eligible, List<String> conflicts, long observed, long revision) {
        assertEquals("", event.getString("value")); assertEquals(revision, event.getLong("revision"));
        assertEquals(eligible, event.getStringArrayList("requestEligible"));
        assertEquals(conflicts, event.getStringArrayList("requestConflicts")); assertEquals(observed, event.getLong("requestConflictAt"));
        assertFalse(event.getBoolean("evidenceReady")); assertFalse(event.getBoolean("requestComplete"));
        assertEquals(-1, event.getLong("requestQualifiedAt")); assertEquals(-1, event.getLong("requestObservedAt"));
        assertEquals(-1, event.getLong("requestEpoch")); assertTrue(event.getBundle("matches").isEmpty());
    }

    @Test public void requestInventoryRemainsRestrictedToNativeWriterAndWalletReaders() {
        Bundle valid = candidate(A, 1, true, new ArrayList<>(List.of(A, B)));
        for (int uid : new int[]{OTHER_UID, WALLET_UID}) {
            ShadowBinder.setCallingUid(uid);
            assertThrows(SecurityException.class, () -> provider.call("readerEvent", null, valid));
        }
        for (int uid : new int[]{OTHER_UID, NFC_UID}) {
            ShadowBinder.setCallingUid(uid);
            assertThrows(SecurityException.class, () -> provider.call("readerCandidateState", null, null));
            assertThrows(SecurityException.class, () -> provider.call("readerSubscribe", null, new Bundle()));
        }
        assertTrue(noCandidate()); assertTrue(received.isEmpty());
        send(valid); idle(); assertEquals(1, received.size()); assertSnapshot(state(), A, List.of(A, B), 1);
    }

    @Test public void completeInventoriesFromOneThroughSixteenCardsRetainTheirActualTargetAndOrder() {
        long revision = 0;
        for (int count : new int[]{1, 2, 16}) {
            ArrayList<String> inventory = aids(count); String target = inventory.get(count - 1);
            configure(true, inventory); advance();
            send(candidate(target, ++revision, true, inventory)); idle();
            assertSnapshot(state(), target, inventory, revision);
            assertSnapshot(received.get(received.size() - 1), target, inventory, revision);
        }
        assertEquals(3, received.size());
    }

    private record Invalid(String name, Consumer<Bundle> change) {}
    @Test public void malformedOrMissingInventoryNeverReplacesOrPublishesTheAcceptedCandidate() {
        send(candidate(A, 1, true, new ArrayList<>(List.of(A, B)))); idle();
        List<Invalid> invalid = List.of(
            new Invalid("missing", event -> event.remove("requestEligible")),
            new Invalid("null", event -> event.putStringArrayList("requestEligible", null)),
            new Invalid("string", event -> event.putString("requestEligible", A)),
            new Invalid("array", event -> event.putStringArray("requestEligible", new String[]{A, B})),
            new Invalid("other list type", event -> event.putSerializable("requestEligible", new LinkedList<>(List.of(A, B)))),
            new Invalid("wrong element type", event -> event.putIntegerArrayList("requestEligible", new ArrayList<>(List.of(1)))),
            new Invalid("null element", event -> event.putStringArrayList("requestEligible", new ArrayList<>(Arrays.asList(A, null)))),
            new Invalid("empty complete", event -> event.putStringArrayList("requestEligible", new ArrayList<>())),
            new Invalid("duplicate", event -> event.putStringArrayList("requestEligible", new ArrayList<>(List.of(A, A)))),
            new Invalid("target omitted", event -> event.putStringArrayList("requestEligible", new ArrayList<>(List.of(B, C)))),
            new Invalid("seventeen", event -> event.putStringArrayList("requestEligible", aids(17))),
            new Invalid("invalid hex", event -> event.putStringArrayList("requestEligible", new ArrayList<>(List.of(A, "not-an-aid")))),
            new Invalid("odd hex", event -> event.putStringArrayList("requestEligible", new ArrayList<>(List.of(A, "123")))),
            new Invalid("empty aid", event -> event.putStringArrayList("requestEligible", new ArrayList<>(List.of(A, "")))),
            new Invalid("oversized aid", event -> event.putStringArrayList("requestEligible", new ArrayList<>(List.of(A, "AB".repeat(33))))),
            new Invalid("noncanonical aid", event -> event.putStringArrayList("requestEligible", new ArrayList<>(List.of(A, B.toLowerCase(java.util.Locale.ROOT))))),
            new Invalid("unexpected diagnostic field", event -> event.putString("requestInventoryReason", "must remain in detail"))
        );
        long revision = 1;
        for (Invalid bad : invalid) {
            Bundle event = candidate(A, ++revision, true, new ArrayList<>(List.of(A, B))); bad.change().accept(event);
            send(event); idle();
            assertEquals(bad.name(), 1, received.size()); assertSnapshot(state(), A, List.of(A, B), 1);
        }
    }

    @Test public void incompleteAndWithdrawnCandidatesRequireAnExplicitEmptyInventory() {
        send(candidate(A, 1, true, new ArrayList<>(List.of(A, B)))); idle();
        Bundle nonempty = candidate(A, 2, false, new ArrayList<>(List.of(A, B)));
        send(nonempty); idle(); assertEquals(1, received.size()); assertEquals(1, state().getLong("revision"));
        Bundle absent = candidate("", 3, false, new ArrayList<>()); absent.remove("requestEligible");
        send(absent); idle(); assertEquals(1, received.size()); assertEquals(1, state().getLong("revision"));
        send(candidate(A, 4, false, new ArrayList<>())); idle();
        assertFalse(state().getBoolean("requestComplete")); assertEquals(List.of(), state().getStringArrayList("requestEligible"));
        send(candidate("", 5, false, new ArrayList<>())); idle();
        Bundle withdrawn = state(); assertEquals("", withdrawn.getString("value")); assertTrue(withdrawn.getBundle("matches").isEmpty());
        assertEquals(List.of(), withdrawn.getStringArrayList("requestEligible")); assertEquals(3, received.size());
    }

    @Test public void producerMutationCannotChangeSavedOrAlreadyQueuedCandidateData() {
        ArrayList<String> inventory = new ArrayList<>(List.of(A, B));
        Bundle source = candidate(A, 1, true, inventory), scores = source.getBundle("matches");
        send(source);
        inventory.clear(); inventory.add(C); scores.clear(); scores.putInt(C, 100);
        source.putString("value", C); source.putLong("revision", 99);
        assertSnapshot(state(), A, List.of(A, B), 1);
        idle(); assertEquals(1, received.size()); assertSnapshot(received.get(0), A, List.of(A, B), 1);
    }

    @Test public void responseAndSubscriberMutationCannotRewriteAuthorityOrEachOthersSnapshot() {
        send(candidate(A, 1, true, new ArrayList<>(List.of(A, B))));
        Bundle first = state(); first.getStringArrayList("requestEligible").clear(); first.getBundle("matches").putInt(A, 1);
        idle(); assertEquals(1, received.size()); assertSnapshot(received.get(0), A, List.of(A, B), 1);
        Bundle second = state();
        received.get(0).getStringArrayList("requestEligible").add(C); received.get(0).getBundle("matches").clear();
        assertSnapshot(second, A, List.of(A, B), 1); assertSnapshot(state(), A, List.of(A, B), 1);
        second.getStringArrayList("requestEligible").remove(B); second.getBundle("matches").putInt(A, 0);
        assertSnapshot(state(), A, List.of(A, B), 1);
    }

    @Test public void directoryRoundTripWithdrawsImmediatelyAndFreshEventTimeCannotRenewOldRx() {
        Bundle original = candidate(A, 1, true, new ArrayList<>(List.of(A, B)));
        send(original); idle(); assertSnapshot(state(), A, List.of(A, B), 1);
        advance(); configure(true, List.of(A, B, C)); assertTrue(noCandidate());
        advance(); configure(true, List.of(A, B)); assertTrue(noCandidate());
        Bundle delayed = original.deepCopy(); delayed.putLong("revision", 2); delayed.putLong("at", now());
        send(delayed); idle(); assertTrue(noCandidate()); assertEquals(1, received.size());
        // RX exactly on the directory change millisecond cannot prove it followed that change.
        send(candidate(A, 3, true, new ArrayList<>(List.of(A, B)))); idle(); assertTrue(noCandidate());
        advance(); send(candidate(A, 4, true, new ArrayList<>(List.of(A, B, C))));
        idle(); assertTrue("Even fresh RX must identify the actual current directory", noCandidate());
        send(candidate(A, 5, true, new ArrayList<>(List.of(A, B)))); idle();
        assertSnapshot(state(), A, List.of(A, B), 5); assertEquals(2, received.size());
    }

    @Test public void unchangedReorderedDirectoryDoesNotRevokeTheSameQualification() {
        Bundle original = candidate(A, 1, true, new ArrayList<>(List.of(A, B)));
        send(original); idle(); advance(); configure(true, List.of(B, A));
        assertSnapshot(state(), A, List.of(A, B), 1);
        original.putLong("at", now()); original.putLong("revision", 2); send(original); idle();
        assertSnapshot(state(), A, List.of(A, B), 2); assertEquals(2, received.size());
    }

    @Test public void noConfiguredDirectoryAndFirstConfigurationCannotAdmitAnEarlierRequest() {
        assertTrue(RuntimeEnvironment.getApplication().getSharedPreferences("reader_config", 0).edit().clear().commit());
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        authorizePublisher(publisher); advance(); subscribe();
        Bundle earlier = candidate(A, 1, true, new ArrayList<>(List.of(A, B)));
        configure(true, null); advance(); earlier.putLong("at", now());
        send(earlier); idle(); assertTrue(noCandidate()); assertTrue(received.isEmpty());
        configure(true, List.of(A, B)); earlier.putLong("at", now());
        send(earlier); idle(); assertTrue(noCandidate());
        advance(); send(candidate(A, 2, true, new ArrayList<>(List.of(A, B)))); idle();
        assertSnapshot(state(), A, List.of(A, B), 2); assertEquals(1, received.size());
    }

    @Test public void invalidDirectoryWritesCannotPartiallyDisableOrReplaceAcceptedAuthority() {
        send(candidate(A, 1, true, new ArrayList<>(List.of(A, B)))); idle();
        List<Invalid> invalid = List.of(
            new Invalid("null", config -> config.putStringArrayList("accessAids", null)),
            new Invalid("string", config -> config.putString("accessAids", A)),
            new Invalid("array", config -> config.putStringArray("accessAids", new String[]{A, B})),
            new Invalid("other list", config -> config.putSerializable("accessAids", new LinkedList<>(List.of(A, B)))),
            new Invalid("wrong element", config -> config.putIntegerArrayList("accessAids", new ArrayList<>(List.of(1)))),
            new Invalid("null element", config -> config.putStringArrayList("accessAids", new ArrayList<>(Arrays.asList(A, null)))),
            new Invalid("duplicate", config -> config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, A)))),
            new Invalid("invalid aid", config -> config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, "unknown")))),
            new Invalid("lowercase aid", config -> config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B.toLowerCase(java.util.Locale.ROOT))))),
            new Invalid("too many cards", config -> config.putStringArrayList("accessAids", aids(121)))
        );
        for (Invalid bad : invalid) {
            Bundle config = new Bundle(); config.putBoolean("enabled", false); bad.change().accept(config);
            ShadowBinder.setCallingUid(WALLET_UID);
            assertEquals(bad.name(), "INVALID", provider.call("readerConfigWrite", null, config).getString("code"));
            ShadowBinder.setCallingUid(NFC_UID); Bundle actual = provider.call("readerConfig", null, null);
            assertTrue(bad.name(), actual.getBoolean("enabled")); assertEquals(Set.of(A, B), Set.copyOf(actual.getStringArrayList("accessAids")));
            assertSnapshot(state(), A, List.of(A, B), 1);
        }
        assertEquals(1, received.size());
    }

    @Test public void pauseAndProviderRecreationRequireNewRxWithoutPersistingMonotonicCutoffs() {
        Bundle original = candidate(A, 1, true, new ArrayList<>(List.of(A, B)));
        send(original); idle(); advance(); configure(false, null); assertTrue(noCandidate());
        advance(); send(candidate(A, 2, true, new ArrayList<>(List.of(A, B)))); idle(); assertTrue(noCandidate());
        configure(true, null); original.putLong("at", now()); send(original); idle(); assertTrue(noCandidate());
        advance(); Bundle fresh = candidate(A, 3, true, new ArrayList<>(List.of(A, B))); send(fresh); idle();
        assertSnapshot(state(), A, List.of(A, B), 3);
        // An old boot's stored pause timestamp is not used as this process's RX cutoff.
        RuntimeEnvironment.getApplication().getSharedPreferences("reader_config", 0).edit().putLong("pausedAt", Long.MAX_VALUE).commit();
        advance(); provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        authorizePublisher(publisher); subscribe();
        fresh.putLong("at", now()); send(fresh); idle(); assertTrue(noCandidate());
        advance(); send(candidate(A, 4, true, new ArrayList<>(List.of(A, B)))); idle(); assertSnapshot(state(), A, List.of(A, B), 4);
    }

    @Test public void newPublisherRevokesOldQualificationButRepeatedSamePublisherReadDoesNot() {
        Bundle first = candidate(A, 1, true, new ArrayList<>(List.of(A, B))); send(first); idle();
        advance(); ShadowBinder.setCallingUid(NFC_UID);
        assertTrue(provider.call("readerConfig", null, publisher).getBoolean("readerLearningAccepted"));
        assertSnapshot(state(), A, List.of(A, B), 1);
        first.putLong("revision", 2); first.putLong("at", now()); send(first); idle(); assertSnapshot(state(), A, List.of(A, B), 2);
        Bundle replacement = publisherIdentity("replacement"); authorizePublisher(replacement);
        assertTrue(noCandidate()); first.putLong("revision", 3); send(first); idle(); assertTrue(noCandidate());
        Bundle replacementField = new Bundle(); replacementField.putString("type", "RF_ON"); replacementField.putString("session", "replacement:current");
        replacementField.putString("value", ""); replacementField.putLong("at", now()); replacementField.putLong("revision", 0); send(replacementField); idle();
        advance(); send(candidateFor("replacement:current", A, 4, true, new ArrayList<>(List.of(A, B)))); idle(); assertSnapshot(state(), A, List.of(A, B), 4);
    }

    @Test public void failedClearKeepsAuthorityButSuccessfulClearRequiresNewGenerationAndRx() {
        Context app = RuntimeEnvironment.getApplication(); SharedPreferences backing = app.getSharedPreferences("reader_config", 0);
        EnvironmentProviderTest.CommitFault fault = new EnvironmentProviderTest.CommitFault(backing, false);
        Context wrapped = new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return name.equals("reader_config") ? fault.preferences : super.getSharedPreferences(name, mode);
            }
        };
        provider = new EnvironmentProvider(); android.content.pm.ProviderInfo info = new android.content.pm.ProviderInfo();
        info.authority = EnvironmentProvider.AUTHORITY; provider.attachInfo(wrapped, info);
        authorizePublisher(publisher); subscribe();
        advance(); Bundle original = candidate(A, 1, true, new ArrayList<>(List.of(A, B))); send(original); idle();
        Bundle target = new Bundle(); target.putLong("generation", 1); advance(); ShadowBinder.setCallingUid(WALLET_UID);
        assertEquals("SAVE_FAILED", provider.call("readerClear", null, target).getString("code"));
        assertSnapshot(state(), A, List.of(A, B), 1);
        assertEquals("OK", provider.call("readerClear", null, target).getString("code")); assertTrue(noCandidate());
        original.putLong("readerLearningGeneration", 1); original.putLong("at", now()); send(original); idle(); assertTrue(noCandidate());
        advance(); Bundle fresh = candidate(A, 2, true, new ArrayList<>(List.of(A, B)));
        send(fresh); idle(); assertTrue("Old generation remains inadmissible even with new RX", noCandidate());
        fresh.putLong("readerLearningGeneration", 1); send(fresh); idle(); assertSnapshot(state(), A, List.of(A, B), 2);
    }

    @Test public void bothConflictFieldsAreRequiredEvenWhenNoConflictExists() {
        send(candidate(A, 1, true, new ArrayList<>(List.of(A, B)))); idle();
        List<Invalid> invalid = List.of(
            new Invalid("missing group", event -> event.remove("requestConflicts")),
            new Invalid("missing timestamp", event -> event.remove("requestConflictAt")),
            new Invalid("wrong timestamp type", event -> event.putInt("requestConflictAt", -1)),
            new Invalid("empty group with timestamp", event -> event.putLong("requestConflictAt", now())),
            new Invalid("empty group with other sentinel", event -> event.putLong("requestConflictAt", -2)),
            new Invalid("null group", event -> event.putStringArrayList("requestConflicts", null))
        );
        long revision = 1;
        for (boolean complete : new boolean[]{true, false}) for (Invalid bad : invalid) {
            Bundle event = candidate(A, ++revision, complete, complete ? new ArrayList<>(List.of(A, B)) : new ArrayList<>());
            bad.change().accept(event); send(event); idle();
            assertEquals(bad.name(), 1, received.size()); assertSnapshot(state(), A, List.of(A, B), 1);
        }
    }

    @Test public void conflictEnvelopeRejectsMalformedGroupsAndMixedReadinessWithoutChangingAuthority() {
        long observed = now();
        send(conflict(1, observed, new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B)))); idle();
        List<Invalid> invalid = List.of(
            new Invalid("string group", event -> event.putString("requestConflicts", A)),
            new Invalid("array group", event -> event.putStringArray("requestConflicts", new String[]{A, B})),
            new Invalid("other list type", event -> event.putSerializable("requestConflicts", new LinkedList<>(List.of(A, B)))),
            new Invalid("wrong element type", event -> event.putIntegerArrayList("requestConflicts", new ArrayList<>(List.of(1, 2)))),
            new Invalid("null element", event -> event.putStringArrayList("requestConflicts", new ArrayList<>(Arrays.asList(A, null)))),
            new Invalid("single card", event -> event.putStringArrayList("requestConflicts", new ArrayList<>(List.of(A)))),
            new Invalid("duplicate", event -> event.putStringArrayList("requestConflicts", new ArrayList<>(List.of(A, A)))),
            new Invalid("unknown directory member", event -> event.putStringArrayList("requestConflicts", new ArrayList<>(List.of(A, C)))),
            new Invalid("empty directory", event -> event.putStringArrayList("requestEligible", new ArrayList<>())),
            new Invalid("invalid aid", event -> event.putStringArrayList("requestConflicts", new ArrayList<>(List.of(A, "not-hex")))),
            new Invalid("odd aid", event -> event.putStringArrayList("requestConflicts", new ArrayList<>(List.of(A, "ABC")))),
            new Invalid("lowercase aid", event -> event.putStringArrayList("requestConflicts", new ArrayList<>(List.of(A, B.toLowerCase(java.util.Locale.ROOT))))),
            new Invalid("seventeen cards", event -> event.putStringArrayList("requestConflicts", aids(17))),
            new Invalid("negative timestamp", event -> event.putLong("requestConflictAt", -1)),
            new Invalid("future timestamp", event -> event.putLong("requestConflictAt", now() + 1)),
            new Invalid("selected target", event -> event.putString("value", A)),
            new Invalid("independent readiness", event -> event.putBoolean("evidenceReady", true)),
            new Invalid("qualified metadata", event -> event.putLong("requestQualifiedAt", observed)),
            new Invalid("observed metadata", event -> event.putLong("requestObservedAt", observed)),
            new Invalid("epoch metadata", event -> event.putLong("requestEpoch", 1)),
            new Invalid("complete and conflict", event -> {
                event.putBoolean("requestComplete", true); event.putString("value", A);
                Bundle scores = new Bundle(); scores.putInt(A, 95); event.putBundle("matches", scores);
                event.putLong("requestQualifiedAt", observed); event.putLong("requestObservedAt", observed); event.putLong("requestEpoch", 2);
            })
        );
        long revision = 1;
        for (Invalid bad : invalid) {
            Bundle event = conflict(++revision, observed, new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B)));
            bad.change().accept(event); send(event); idle();
            assertEquals(bad.name(), 1, received.size()); assertConflict(state(), List.of(A, B), List.of(A, B), observed, 1);
        }
    }

    @Test public void conflictListsAreIsolatedFromProducerStateReaderAndSubscriberMutations() {
        ArrayList<String> eligible = new ArrayList<>(List.of(A, B)), conflicts = new ArrayList<>(List.of(A, B));
        long observed = now(); Bundle original = conflict(1, observed, eligible, conflicts); send(original);
        eligible.clear(); conflicts.clear(); original.getBundle("matches").putInt(C, 100);
        Bundle returned = state(); assertConflict(returned, List.of(A, B), List.of(A, B), observed, 1);
        returned.getStringArrayList("requestConflicts").remove(B); returned.getStringArrayList("requestEligible").add(C);
        idle(); assertEquals(1, received.size()); assertConflict(received.get(0), List.of(A, B), List.of(A, B), observed, 1);
        received.get(0).getStringArrayList("requestConflicts").clear(); received.get(0).getStringArrayList("requestEligible").clear();
        received.get(0).getBundle("matches").putInt(A, 100);
        assertConflict(state(), List.of(A, B), List.of(A, B), observed, 1);
    }

    @Test public void conflictSurvivesRequestLeaseAgeAndEmptySnapshotsUntilAnotherContact() {
        long observed = now(); Bundle original = conflict(1, observed, new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B)));
        send(original); idle(); ShadowSystemClock.advanceBy(Duration.ofMillis(4000));
        assertConflict(state(), List.of(A, B), List.of(A, B), observed, 1);
        original.putLong("at", now()); original.putLong("revision", 2); send(original); idle();
        assertConflict(state(), List.of(A, B), List.of(A, B), observed, 2);
        send(candidate("", 3, false, new ArrayList<>())); idle();
        assertConflict(state(), List.of(A, B), List.of(A, B), observed, 3);
        assertConflict(received.get(received.size() - 1), List.of(A, B), List.of(A, B), observed, 3);
        int afterWithdrawal = received.size(); original.putLong("at", now()); send(original); idle();
        assertEquals(3, state().getLong("revision")); assertEquals(afterWithdrawal, received.size());
        advance(); Bundle next = conflict(4, now(), new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B))); send(next); idle();
        Bundle field = new Bundle(); field.putString("type", "RF_ON"); field.putString("session", "inventory:next");
        field.putString("value", ""); field.putLong("at", now()); field.putLong("revision", 0); send(field); idle();
        assertTrue(noCandidate()); int deliveries = received.size(); next.putLong("revision", 5); send(next); idle();
        assertTrue(noCandidate()); assertEquals(deliveries, received.size());
    }

    @Test public void conflictDirectoryRoundTripRequiresActualNewRxAndMatchingCurrentInventory() {
        long observed = now(); Bundle original = conflict(1, observed, new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B)));
        original.getBundle("matches").putInt(A, 90); original.getBundle("matches").putInt(B, 90);
        send(original); idle(); advance(); configure(true, List.of(A, B, C));
        assertConflict(state(), List.of(A, B), List.of(A, B), observed, 1);
        advance(); Bundle wrongDirectory = conflict(2, now(), new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B)));
        send(wrongDirectory); idle(); assertConflict(state(), List.of(A, B), List.of(A, B), observed, 1);
        configure(true, List.of(A, B)); original.putLong("at", now()); original.putLong("revision", 3);
        send(original); idle(); assertConflict(state(), List.of(A, B), List.of(A, B), observed, 1); assertEquals(1, received.size());
        // Both conflict and complete-request RX exactly at the catalog cutoff must remain rejected.
        send(conflict(4, now(), new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B)))); idle();
        assertConflict(state(), List.of(A, B), List.of(A, B), observed, 1);
        advance(); long freshAt = now(); send(conflict(5, freshAt, new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B)))); idle();
        assertConflict(state(), List.of(A, B), List.of(A, B), freshAt, 5); assertEquals(2, received.size());
    }

    @Test public void knownConflictSubsetAndSixteenCardGroupPreserveTheWholeCurrentDirectory() {
        configure(true, List.of(A, B, C)); advance(); long firstAt = now();
        send(conflict(1, firstAt, new ArrayList<>(List.of(A, B, C)), new ArrayList<>(List.of(A, B)))); idle();
        assertConflict(state(), List.of(A, B, C), List.of(A, B), firstAt, 1);
        ArrayList<String> sixteen = aids(16); configure(true, sixteen); advance(); long nextAt = now();
        send(conflict(2, nextAt, sixteen, new ArrayList<>(sixteen))); idle();
        assertConflict(state(), sixteen, sixteen, nextAt, 2); assertEquals(2, received.size());
    }

    @Test public void conflictRevisionAndRxOrderingCannotEraseNewerNegativeEvidence() {
        configure(true, List.of(A, B, C)); advance(); long olderRx = now(); advance(); long heldAt = now();
        ArrayList<String> eligible = new ArrayList<>(List.of(A, B, C));
        send(conflict(10, heldAt, eligible, new ArrayList<>(List.of(A, B)))); idle(); advance();
        Bundle backward = conflict(11, olderRx, eligible, new ArrayList<>(List.of(A, B)));
        Bundle sameRevisionGroup = conflict(10, heldAt, eligible, new ArrayList<>(List.of(A, C)));
        Bundle sameRevisionTime = conflict(10, now(), eligible, new ArrayList<>(List.of(A, B)));
        Bundle sameRevisionScore = conflict(10, heldAt, eligible, new ArrayList<>(List.of(A, B)));
        sameRevisionScore.getBundle("matches").putInt(A, 90);
        Bundle sameRevisionWithdraw = candidate("", 10, false, new ArrayList<>());
        Bundle olderEnvelope = candidate("", 11, false, new ArrayList<>()); olderEnvelope.putLong("at", olderRx);
        Bundle sameRevisionComplete = candidate(A, 10, true, eligible);
        Bundle ordinary = candidate(A, 11, false, new ArrayList<>());
        Bundle mature = candidate(A, 11, false, new ArrayList<>()); mature.getBundle("matches").putInt(A, 100);
        mature.putBoolean("evidenceReady", true);
        Bundle ambiguousScores = candidate("", 11, false, new ArrayList<>()); ambiguousScores.getBundle("matches").putInt(A, 90);
        Bundle emptyReady = candidate("", 11, false, new ArrayList<>()); emptyReady.putBoolean("evidenceReady", true);
        Bundle olderComplete = candidate(A, 11, true, eligible);
        olderComplete.putLong("requestQualifiedAt", olderRx); olderComplete.putLong("requestObservedAt", olderRx);
        Bundle tiedComplete = candidate(A, 11, true, eligible);
        tiedComplete.putLong("requestQualifiedAt", heldAt); tiedComplete.putLong("requestObservedAt", heldAt);
        for (Bundle invalid : List.of(backward, sameRevisionGroup, sameRevisionTime, sameRevisionScore,
                sameRevisionWithdraw, olderEnvelope, sameRevisionComplete, ordinary, mature, ambiguousScores, emptyReady, olderComplete, tiedComplete)) {
            send(invalid); idle(); assertEquals(1, received.size());
            assertConflict(state(), List.of(A, B, C), List.of(A, B), heldAt, 10);
        }
        // Same-revision diagnostic refresh is harmless and retains the original RX.
        Bundle refresh = conflict(10, heldAt, eligible, new ArrayList<>(List.of(B, A)));
        refresh.putString("detail", "current conflict diagnostic"); send(refresh); idle();
        assertConflict(state(), List.of(A, B, C), List.of(B, A), heldAt, 10);
        Bundle resolved = candidate(A, 11, true, eligible); send(resolved); idle();
        assertSnapshot(state(), A, List.of(A, B, C), 11); assertEquals(3, received.size());
    }

    @Test public void emptySnapshotOnlyWithdrawsPositiveScoresAndCopiesHeldNegativeConstraint() {
        long heldAt = now(); Bundle held = conflict(10, heldAt, new ArrayList<>(List.of(A, B)), new ArrayList<>(List.of(A, B)));
        held.getBundle("matches").putInt(A, 90); held.getBundle("matches").putInt(B, 90); send(held); idle();
        advance(); Bundle empty = candidate("", 11, false, new ArrayList<>()); send(empty); idle();
        assertEquals(List.of(), empty.getStringArrayList("requestConflicts")); assertEquals(-1, empty.getLong("requestConflictAt"));
        assertConflict(state(), List.of(A, B), List.of(A, B), heldAt, 11);
        Bundle delivered = received.get(received.size() - 1); assertConflict(delivered, List.of(A, B), List.of(A, B), heldAt, 11);
        delivered.getStringArrayList("requestConflicts").clear(); delivered.getStringArrayList("requestEligible").clear();
        assertConflict(state(), List.of(A, B), List.of(A, B), heldAt, 11);
    }

    /** An unchanged old consumer: only legacy endpoint names and their old argument shapes. */
    private static final class LegacyWallet {
        private final android.content.ContentProvider endpoint;
        LegacyWallet(android.content.ContentProvider endpoint) { this.endpoint = endpoint; }
        Bundle subscribe(ResultReceiver receiver) {
            Bundle request = new Bundle(); request.putParcelable("reply", receiver);
            return endpoint.call("readerSubscribe", null, request);
        }
        Bundle candidate() { return endpoint.call("readerCandidateState", null, null); }
    }
    private static Bundle ordinaryEvent(String type, String value) {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", value);
        event.putString("session", CONTACT); event.putLong("at", now()); event.putLong("revision", 0);
        if (type.equals("HCI")) { event.putString("fingerprint", ""); event.putLong("readerLearningGeneration", 0); }
        return event;
    }
    @Test public void unchangedLegacyConsumerCannotReadCandidatesOrSubscribeToSharedRfHciEvents() {
        send(candidate(A, 1, true, new ArrayList<>(List.of(A, B)))); idle();
        List<Bundle> legacyEvents = new ArrayList<>(); LegacyWallet legacy = new LegacyWallet(provider);
        ShadowBinder.setCallingUid(WALLET_UID); assertTrue(legacy.candidate().isEmpty());
        Bundle refusal = legacy.subscribe(new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle event) { legacyEvents.add(event); }
        });
        assertEquals("INCOMPATIBLE_CANDIDATE_SCHEMA", refusal.getString("code"));
        send(ordinaryEvent("RF_ON", "")); send(ordinaryEvent("HCI", A));
        send(candidate(A, 2, true, new ArrayList<>(List.of(A, B)))); idle();
        assertTrue(legacyEvents.isEmpty()); assertEquals(4, received.size());
        assertEquals(List.of("CANDIDATE", "RF_ON", "HCI", "CANDIDATE"), received.stream().map(event -> event.getString("type")).toList());
        assertSnapshot(state(), A, List.of(A, B), 2);
        ShadowBinder.setCallingUid(WALLET_UID); assertTrue(legacy.candidate().isEmpty());
    }

    @Test public void missingWrongTypeOrWrongSchemaCannotReadStateReplaceOrClearValidSubscription() {
        send(candidate(A, 1, true, new ArrayList<>(List.of(A, B)))); idle();
        List<Bundle> rejectedEvents = new ArrayList<>();
        List<Invalid> invalid = List.of(
            new Invalid("absent", request -> request.remove("candidateSchema")),
            new Invalid("long", request -> request.putLong("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA)),
            new Invalid("string", request -> request.putString("candidateSchema", "2")),
            new Invalid("boolean", request -> request.putBoolean("candidateSchema", true)),
            new Invalid("older", request -> request.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA - 1)),
            new Invalid("future", request -> request.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA + 1)),
            new Invalid("null", request -> request.putString("candidateSchema", null))
        );
        for (Invalid bad : invalid) {
            Bundle request = candidateAccess(); request.putParcelable("reply", new ResultReceiver(new Handler(Looper.getMainLooper())) {
                @Override protected void onReceiveResult(int code, Bundle event) { rejectedEvents.add(event); }
            });
            bad.change().accept(request); ShadowBinder.setCallingUid(WALLET_UID);
            assertTrue(bad.name(), provider.call("readerCandidateState", null, request).isEmpty());
            assertEquals(bad.name(), "INCOMPATIBLE_CANDIDATE_SCHEMA", provider.call("readerSubscribe", null, request).getString("code"));
            request.remove("reply");
            assertEquals(bad.name(), "INCOMPATIBLE_CANDIDATE_SCHEMA", provider.call("readerSubscribe", null, request).getString("code"));
        }
        ShadowBinder.setCallingUid(WALLET_UID);
        assertTrue(provider.call("readerCandidateState", null, null).isEmpty());
        assertEquals("INCOMPATIBLE_CANDIDATE_SCHEMA", provider.call("readerSubscribe", null, null).getString("code"));
        Bundle wrongReceiver = candidateAccess(); wrongReceiver.putString("reply", "not a callback");
        assertEquals("INVALID_RECEIVER", provider.call("readerSubscribe", null, wrongReceiver).getString("code"));
        send(candidate(A, 2, true, new ArrayList<>(List.of(A, B)))); idle();
        assertEquals(2, received.size()); assertTrue(rejectedEvents.isEmpty()); assertSnapshot(state(), A, List.of(A, B), 2);
    }

    @Test public void onlyCurrentSchemaMayUnsubscribeAndProviderRecreationKeepsNoPreviousReceiver() {
        ShadowBinder.setCallingUid(WALLET_UID); provider.call("readerSubscribe", null, candidateAccess());
        send(candidate(A, 1, true, new ArrayList<>(List.of(A, B)))); idle();
        assertTrue(received.isEmpty()); assertSnapshot(state(), A, List.of(A, B), 1);
        subscribe(); send(candidate(A, 2, true, new ArrayList<>(List.of(A, B)))); idle(); assertEquals(1, received.size());
        advance(); provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get(); advance();
        send(candidate(A, 3, true, new ArrayList<>(List.of(A, B)))); idle(); assertTrue(noCandidate());
        authorizePublisher(publisher); advance();
        send(candidate(A, 3, true, new ArrayList<>(List.of(A, B)))); idle();
        assertEquals("A recreated provider never retains a prior process's receiver", 1, received.size());
        assertSnapshot(state(), A, List.of(A, B), 3); subscribe();
        send(candidate(A, 4, true, new ArrayList<>(List.of(A, B)))); idle(); assertEquals(2, received.size());
    }
}
