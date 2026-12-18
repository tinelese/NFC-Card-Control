package io.github.tinelese.nfccardcontrol.hook;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.FrameworkResultReceiver;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.ReaderCandidates;
import io.github.tinelese.nfccardcontrol.core.TapExplorer;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowContentResolver;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Cold wallet inventory recovery uses the real Provider's catalog invalidation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class ContactRecovery0929Test {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final String CONTACT = "contact0929:1", C = "1112131415";
    private static final Set<String> CARDS = Set.of(A, B);
    private FrameCapture097Test.Rig rig;

    public static class Catalog {
        static Set<String> aids;
        static boolean fail;
        public static Catalog getInstance(Context context) { return new Catalog(); }
        public List<SimpleSwipeFlowTest.Card> getLocalCards() {
            if (fail) throw new IllegalStateException("fixture catalog unavailable");
            return aids.stream().map(SimpleSwipeFlowTest.Card::new).toList();
        }
    }
    public static class Preferences extends Review060RegressionTest.Prefs {
        public static SimpleSwipeFlowTest.Card h(Context context, boolean ignored) {
            return new SimpleSwipeFlowTest.Card(A);
        }
    }
    public static class Broker extends FrameCapture097Test.Broker {
        static EnvironmentProvider provider;
        static boolean failCandidateRead;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerCandidateState") && failCandidateRead)
                throw new IllegalStateException("fixture candidate unavailable");
            if (Set.of("readerCandidateState", "readerSubscribe", "readerConfigWrite").contains(method))
                return readerCall(1027, method, extras);
            return super.call(method, arg, extras);
        }
        static Bundle readerCall(int caller, String method, Bundle extras) {
            int previous = Binder.getCallingUid(); ShadowBinder.setCallingUid(caller);
            try { return provider.call(method, null, extras); }
            finally { ShadowBinder.setCallingUid(previous); }
        }
    }

    @Before public void setup() throws Exception {
        rig = new FrameCapture097Test.Rig(); rig.setup();
        Catalog.aids = CARDS; Catalog.fail = false; Broker.failCandidateRead = false;
        ClassLoader original = (ClassLoader)get(rig.smart, "loader");
        set(rig.smart, "loader", new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "com.miui.tsmclient.entity.CardInfoManager" -> Catalog.class;
                    case "com.miui.tsmclient.util.w2" -> Preferences.class;
                    default -> original.loadClass(name);
                };
            }
        });
        set(rig.smart, "tapSerial", 0L); set(rig.smart, "handledTap", 0L);
        set(rig.smart, "contactReadySerial", -1L); set(rig.smart, "actual", "");
        set(rig.smart, "cards", List.of()); set(rig.smart, "cardObjects", Map.of());
        set(rig.smart, "accessAids", Set.of());
        for (String name : List.of(Contract.WALLET, Contract.NFC)) {
            PackageInfo info = new PackageInfo(); info.packageName = name; info.applicationInfo = new ApplicationInfo();
            info.applicationInfo.packageName = name; info.applicationInfo.uid = name.equals(Contract.WALLET) ? 1027 : 1028;
            if (name.equals(Contract.WALLET)) { info.versionName = Contract.WALLET_VERSION; info.setLongVersionCode(Contract.WALLET_CODE); }
            shadowOf(rig.fixture.context.getPackageManager()).installPackage(info);
        }
        assertTrue(rig.fixture.context.getSharedPreferences("reader_config", 0).edit().clear().commit());
        Broker.provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        configure(CARDS); FrameCapture097Test.advance(1);
        Bundle identity = contract(); identity.putString("readerLearningEpoch", "contact0929");
        identity.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos());
        assertEquals("OK", Broker.readerCall(1028, "readerInit", identity).getString("code"));
        assertTrue(Broker.readerCall(1028, "readerConfig", identity).getBoolean("readerLearningAccepted"));
        FrameCapture097Test.advance(1);
    }
    @After public void cleanup() { rig.close(); Broker.provider = null; }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static Bundle contract() {
        Bundle data = new Bundle(); data.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA); return data;
    }
    private static void configure(Set<String> aids) {
        Bundle data = new Bundle(); data.putBoolean("enabled", true);
        data.putStringArrayList("accessAids", new ArrayList<>(aids));
        Broker.readerCall(1027, "readerConfigWrite", data);
    }
    private static Bundle field(String type, long at) {
        Bundle event = FrameCapture097Test.event(type, "", CONTACT, at);
        event.putLong("revision", 0); event.putLong("readerLearningGeneration", 0); return event;
    }
    private Bundle seedRequest() {
        Broker.readerCall(1028, "readerEvent", field("RF_ON", now()));
        FrameCapture097Test.advance(10);
        Bundle event = field("CANDIDATE", now()), matches = new Bundle();
        event.putString("value", B); event.putLong("revision", 1);
        matches.putInt(B, 95); event.putBundle("matches", matches);
        event.putBoolean("evidenceReady", false); event.putBoolean("requestComplete", true);
        event.putLong("requestQualifiedAt", now()); event.putLong("requestObservedAt", now());
        event.putLong("requestEpoch", 1); event.putLong("requestConflictAt", -1);
        event.putStringArrayList("requestEligible", new ArrayList<>(CARDS));
        event.putStringArrayList("requestConflicts", new ArrayList<>());
        event.putString("scene", ""); event.putString("measurement", "request0929");
        event.putString("detail", "fixture complete request");
        Broker.readerCall(1028, "readerEvent", event);
        assertTrue(Broker.readerCall(1027, "readerCandidateState", contract()).getBoolean("requestComplete"));
        FrameCapture097Test.advance(10); return event;
    }
    private void genericOn() {
        rig.smart.nfcIntent(rig.fixture.context, new Intent("com.miui.nfc.action.RF_ON"));
    }
    private void genericOff() throws Exception {
        ((BroadcastReceiver)get(rig.smart, "receiver")).onReceive(rig.fixture.context,
            new Intent("com.android.nfc_extras.action.RF_FIELD_OFF_DETECTED"));
    }
    private boolean rebuild() throws Exception {
        Method method = SmartCoordinator.class.getDeclaredMethod("rebuild", Bundle.class); method.setAccessible(true);
        return (Boolean)method.invoke(rig.smart, FrameCapture097Test.packet(Map.of(), now(), "catalog0929"));
    }
    private void assertNoOldRequest(Bundle old) throws Exception {
        genericOn(); rig.fixture.idle();
        rig.smart.nativeEvent(old); rig.fixture.idle();
        ReaderCandidates candidates = (ReaderCandidates)get(rig.smart, "readerCandidates");
        assertNull(candidates.completeRequestLease(B, CONTACT, CARDS, now()));
        assertTrue(rig.activations.isEmpty());
    }

    @Test public void rejectedOlderNativeOnCannotSuppressGenericDeparture() throws Exception {
        long oldOn = now(); Broker.readerCall(1028, "readerEvent", field("RF_ON", oldOn));
        FrameCapture097Test.advance(251); genericOn(); rig.fixture.idle();
        assertEquals("", get(rig.smart, "nativeSessionKey"));
        assertEquals(oldOn, get(rig.smart, "lastNativeFieldAt"));
        long off = now(); genericOff();
        assertEquals(off, get(rig.smart, "pendingOffAt"));
        rig.fixture.waitMs(TapExplorer.MIN_OFF_MS + 1);
        assertFalse((Boolean)get(rig.smart, "rfActive")); assertEquals(1L, get(rig.smart, "tapSerial"));
        assertEquals(-1L, get(rig.smart, "contactEndedAt"));
        assertEquals(-1L, get(rig.smart, "nativeCandidateRevision")); assertTrue(rig.activations.isEmpty());
    }

    @Test public void boundNativeContactStillOwnsDepartureAndReliableCutoff() throws Exception {
        long on = now(); Broker.readerCall(1028, "readerEvent", field("RF_ON", on));
        FrameCapture097Test.advance(49); genericOn(); rig.fixture.idle();
        assertEquals(CONTACT, get(rig.smart, "nativeSessionKey"));
        genericOff(); assertEquals(-1L, get(rig.smart, "pendingOffAt"));
        FrameCapture097Test.advance(10); long off = now();
        Broker.readerCall(1028, "readerEvent", field("RF_OFF", off)); rig.fixture.idle();
        rig.fixture.waitMs(TapExplorer.MIN_OFF_MS + 1);
        assertFalse((Boolean)get(rig.smart, "rfActive")); assertEquals(off, get(rig.smart, "contactEndedAt"));
    }

    @Test public void firstUnchangedInventoryRecoversOriginalProviderRequestOnce() throws Exception {
        Bundle original = seedRequest(); genericOn(); rig.fixture.idle(); rig.fixture.waitMs(300);
        assertEquals(CONTACT, get(rig.smart, "nativeSessionKey"));
        assertEquals(List.of(B), rig.activations);
        assertEquals(original.getLong("requestObservedAt") - 1, get(rig.smart, "requestObservedAfter"));
        Bundle retained = Broker.readerCall(1027, "readerCandidateState", contract());
        assertEquals(original.getLong("at"), retained.getLong("at"));
        assertEquals(original.getLong("requestObservedAt"), retained.getLong("requestObservedAt"));
        rig.smart.nativeEvent(original); rig.fixture.idle(); assertEquals(List.of(B), rig.activations);
    }

    @Test public void failedOrEmptyFirstInventoryAndFailedRecoveryNeverRetryAsColdStart() throws Exception {
        for (int scenario = 0; scenario < 3; scenario++) {
            if (scenario > 0) { cleanup(); setup(); }
            Bundle original = seedRequest();
            Catalog.fail = scenario == 0; Catalog.aids = scenario == 1 ? Set.of() : CARDS;
            Broker.failCandidateRead = scenario == 2;
            assertEquals(scenario != 0, rebuild());
            Catalog.fail = false; Catalog.aids = CARDS; Broker.failCandidateRead = false;
            FrameCapture097Test.advance(1); assertTrue(rebuild());
            assertTrue((Long)get(rig.smart, "requestObservedAfter") >= original.getLong("requestObservedAt"));
            assertNoOldRequest(original);
        }
    }

    @Test public void realCatalogChangesAndProviderRoundTripCannotRestoreOldRequests() throws Exception {
        for (int scenario = 0; scenario < 3; scenario++) {
            if (scenario > 0) { cleanup(); setup(); }
            Bundle original = seedRequest();
            if (scenario == 0) {
                configure(Set.of(A, B, C)); FrameCapture097Test.advance(1); configure(CARDS);
                assertTrue(rebuild());
            } else {
                assertTrue(rebuild()); FrameCapture097Test.advance(1);
                if (scenario == 1) { Catalog.aids = Set.of(A, B, C); assertTrue(rebuild()); }
                else { Catalog.fail = true; assertFalse(rebuild()); Catalog.fail = false; }
                Catalog.aids = CARDS; FrameCapture097Test.advance(1); assertTrue(rebuild());
            }
            assertTrue((Long)get(rig.smart, "requestObservedAfter") >= original.getLong("requestObservedAt"));
            assertNoOldRequest(original);
        }
    }
}
