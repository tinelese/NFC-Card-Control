package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;

import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;

/** Private subscription callbacks consume collected data without restarting acquisition. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class RadioDelivery098Test {
    private static final String A = Review060RegressionTest.A;
    private FrameCapture097Test.Rig rig;

    public static class Prefs {
        static boolean enabled = true;
        public static boolean a(Context context) { return false; }
        public static boolean b(Context context) { return enabled; }
        public static String j(Context context, String key, String fallback) { return "{}"; }
    }

    public static class Manager {
        static int reads;
        static boolean includeB;
        public static Manager getInstance(Context context) { return new Manager(); }
        public List<Review060RegressionTest.Card> getLocalCards() {
            reads++;
            return includeB ? List.of(new Review060RegressionTest.Card(A), new Review060RegressionTest.Card(Review060RegressionTest.B))
                : List.of(new Review060RegressionTest.Card(A));
        }
    }

    public static class Broker extends FrameCapture097Test.Broker {
        static int peeks, requests, subscriptions, unsubscriptions;
        static ResultReceiver reply;
        static String subscription;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("radioSubscribe")) {
                subscriptions++;
                assertNotNull(extras); assertEquals(java.util.Set.of("reply", "subscription"), extras.keySet());
                reply = extras.getParcelable("reply", ResultReceiver.class);
                subscription = extras.getString("subscription", "");
                assertNotNull(reply); assertFalse(subscription.isEmpty());
                Bundle receipt = new Bundle(); receipt.putBoolean("subscribed", true);
                receipt.putString("subscription", subscription); return receipt;
            }
            if (method.equals("radioUnsubscribe")) {
                unsubscriptions++;
                if (extras != null && subscription.equals(extras.getString("subscription", ""))) {
                    reply = null; subscription = "";
                }
                return new Bundle();
            }
            if (method.equals("peek")) peeks++;
            if (method.equals("request")) requests++;
            return super.call(method, arg, extras);
        }
    }

    @Before public void setup() throws Exception {
        rig = new FrameCapture097Test.Rig(); rig.setup();
        Prefs.enabled = true; Manager.includeB = true;
        Broker.peeks = Broker.requests = Broker.subscriptions = Broker.unsubscriptions = Manager.reads = 0;
        Broker.reply = null; Broker.subscription = "";
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        ClassLoader original = (ClassLoader)get(rig.smart, "loader");
        set(rig.smart, "loader", new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                if (name.equals("com.miui.tsmclient.entity.CardInfoManager")) return Manager.class;
                return name.equals("i5.c") || name.equals("com.miui.tsmclient.util.w2")
                    ? Prefs.class : original.loadClass(name);
            }
        });
    }

    @After public void cleanup() { if (rig != null) { rig.smart.close(); rig.close(); } }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private SmartEngine.Frame frame() throws Exception { return (SmartEngine.Frame)get(rig.smart, "frame"); }
    private void subscribe() throws Exception {
        Method method = SmartCoordinator.class.getDeclaredMethod("subscribeRadio");
        method.setAccessible(true); method.invoke(rig.smart);
        assertNotNull(Broker.reply); assertFalse(Broker.subscription.isEmpty());
        assertEquals(Broker.subscription, get(rig.smart, "radioSubscription"));
    }
    private void receive(Map<String,Integer> radios, String measurement, boolean busy) {
        Bundle packet = FrameCapture097Test.packet(radios, now(), measurement);
        packet.putLong("capturedAt", now()); packet.putBoolean("radioInProgress", busy);
        packet.putBoolean("scanInProgress", false); packet.putBoolean("wifiInProgress", busy);
        Broker.receive(packet);
    }
    private void notifyRadio() {
        assertNotNull("The wallet must have registered its private callback", Broker.reply);
        notifyRadio(Broker.reply, Broker.subscription);
    }
    private static void notifyRadio(ResultReceiver reply, String subscription) {
        Bundle event = new Bundle(); event.putString("subscription", subscription); reply.send(0, event);
    }

    @Test public void burstNotificationsMergeIntoOnePeekWithoutStartingAnotherScan() throws Exception {
        subscribe(); receive(Map.of("w:site", -50), "burst", false);
        for (int i = 0; i < 30; i++) notifyRadio();
        assertEquals("Notification delivery only schedules consumption", 0, Broker.peeks);
        assertEquals(0, Broker.requests); rig.fixture.idle();
        assertEquals(1, Broker.peeks); assertEquals(0, Broker.requests);
        assertEquals(1, frame().signals().size());
        assertFalse((Boolean)get(rig.smart, "radioRefreshQueued"));
    }

    @Test public void wifiCompletionAfterThreeSecondsUpdatesCurrentFrameWithoutNewRequest() throws Exception {
        rig.begin("late-radio098", FrameCapture097Test.packet(Map.of("w:site", -50), now(), "entry"));
        rig.fixture.waitMs(3100);
        assertEquals(1, frame().signals().size()); int requests = Broker.requests, peeks = Broker.peeks;
        receive(Map.of("w:site", -50, "w:late", -48), "wifi-complete", false);
        notifyRadio(); rig.fixture.idle();
        assertEquals(2, frame().signals().size());
        assertEquals("Delivered Wi-Fi completion must not request a second acquisition", requests, Broker.requests);
        assertEquals(peeks + 1, Broker.peeks);
    }

    @Test public void postHciRadioNotificationCannotReplaceTheAlreadyFrozenObservation() throws Exception {
        rig.begin("frozen-radio098", FrameCapture097Test.packet(Map.of("w:site", -50), now(), "before-hci"));
        rig.fixture.waitMs(40); rig.hci(A, now());
        SmartEngine.Frame frozen = rig.frozen(); EvidenceIdentity identity = rig.identity();
        assertEquals(1, frozen.signals().size());
        rig.fixture.waitMs(20);
        receive(Map.of("w:after", -48, "b:after", -60), "after-hci", false);
        notifyRadio(); rig.fixture.idle();
        assertEquals(2, frame().signals().size()); assertEquals(frozen, rig.frozen()); assertEquals(identity, rig.identity());
        rig.finish(); assertEquals(1, rig.ledger().visits.size());
        var stored = rig.ledger().visits.get(0);
        assertEquals(frozen.signals(), stored.frame().signals());
        assertTrue(stored.rawDetails().values().stream().allMatch(raw -> "before-hci".equals(raw.get("label"))));
        assertEquals(0L, ((Long)get(rig.smart, "parsedSuccesses")).longValue());
    }

    @Test public void disableCancelsQueuedRadioConsumptionAndIgnoresLaterNotifications() throws Exception {
        subscribe(); ResultReceiver reply = Broker.reply; String subscription = Broker.subscription;
        receive(Map.of("w:site", -50), "disabled", false); notifyRadio();
        Prefs.enabled = false; rig.smart.toggle(rig.fixture.context); rig.fixture.idle();
        assertEquals(0, Broker.peeks); assertEquals(0, Broker.requests); assertTrue(frame().signals().isEmpty());
        notifyRadio(reply, subscription); rig.fixture.idle();
        assertEquals(0, Broker.peeks); assertEquals(0, Broker.requests);
        assertFalse((Boolean)get(rig.smart, "radioRefreshQueued"));
    }

    @Test public void closeCancelsQueuedConsumptionAndRejectsAlreadyDeliveredCallbacks() throws Exception {
        subscribe(); ResultReceiver reply = Broker.reply; String subscription = Broker.subscription;
        receive(Map.of("w:site", -50), "closed", false); notifyRadio(); rig.smart.close();
        notifyRadio(reply, subscription); rig.fixture.idle();
        assertEquals(0, Broker.peeks); assertEquals(0, Broker.requests);
        assertNull(Broker.reply); assertEquals("", Broker.subscription); assertEquals(1, Broker.unsubscriptions);
        assertEquals("", get(rig.smart, "radioSubscription")); assertNull(get(rig.smart, "worker"));
        assertFalse((Boolean)get(rig.smart, "radioRefreshQueued"));
    }

    @Test public void manualTeachingWaitsForWifiBeyondBleWindowAndCompletesAtBoundedDeadline() throws Exception {
        receive(Map.of("w:site", -50), "teaching-pending", true);
        rig.smart.refresh(true, A); rig.fixture.idle();
        assertEquals(1, Broker.requests); rig.fixture.waitMs(3000);
        assertTrue("BLE may be done while Wi-Fi is still in progress", rig.engine().samples.isEmpty());
        rig.fixture.waitMs(2000);
        receive(Map.of("w:site", -50, "w:completed", -49), "teaching-complete", false);
        notifyRadio(); rig.fixture.idle(); assertEquals(2, frame().signals().size());
        rig.fixture.waitMs(1499); assertTrue(rig.engine().samples.isEmpty());
        rig.fixture.waitMs(1); assertEquals(1, rig.engine().samples.size());
        assertEquals(2, rig.engine().samples.get(0).signals().size());
        assertEquals(A, rig.engine().samples.get(0).aid()); assertEquals(1, Broker.requests);
        assertEquals(EvidenceIdentity.Origin.MANUAL, rig.engine().samples.get(0).identity().origin());
    }

    @Test public void persistentCollectionFlagCannotExtendTeachingPastSixPointFiveSeconds() throws Exception {
        receive(Map.of("w:site", -50), "pending-at-deadline", true);
        rig.smart.refresh(true, A); rig.fixture.idle(); rig.fixture.waitMs(6499);
        assertTrue(rig.engine().samples.isEmpty()); rig.fixture.waitMs(1);
        assertEquals(1, rig.engine().samples.size()); int peeks = Broker.peeks;
        rig.fixture.waitMs(7000);
        assertEquals("One bounded completion read must not become polling", peeks, Broker.peeks);
        assertEquals(1, Broker.requests); assertEquals(1, rig.engine().samples.size());
    }

    @Test public void callbackWithDifferentSubscriptionCannotReadOrChangeEnvironment() throws Exception {
        subscribe(); receive(Map.of("w:site", -50), "wrong-subscription", false);
        notifyRadio(Broker.reply, "obsolete-subscription"); rig.fixture.idle();
        assertEquals(0, Broker.peeks); assertEquals(0, Broker.requests); assertEquals(0, Manager.reads);
        assertTrue(frame().signals().isEmpty());
        notifyRadio(); rig.fixture.idle(); assertEquals(1, Broker.peeks); assertEquals(1, Manager.reads);
    }

    @Test public void repeatedRadioPushesReuseCardsWithinTheSameCollectionWindow() throws Exception {
        receive(Map.of("w:site", -50), "window-start", false);
        rig.smart.refresh(false, ""); rig.fixture.idle(); assertEquals(1, Manager.reads);
        int requests = Broker.requests, peeks = Broker.peeks;
        for (int i = 0; i < 4; i++) {
            rig.fixture.waitMs(20); receive(Map.of("w:site", -50, "b:beacon", -60 - i), "window:" + i, false);
            notifyRadio(); rig.fixture.idle();
        }
        assertEquals(1, Manager.reads); assertEquals(peeks + 4, Broker.peeks); assertEquals(requests, Broker.requests);
        assertEquals(2, frame().signals().size());
    }

    @Test public void explicitRefreshInsideTheWindowStillReadsCurrentCardInventory() throws Exception {
        receive(Map.of("w:site", -50), "inventory-start", false);
        rig.smart.refresh(false, ""); rig.fixture.idle(); assertEquals(1, Manager.reads);
        assertTrue(((Map<?,?>)get(rig.smart, "cardObjects")).containsKey(Review060RegressionTest.B));
        Manager.includeB = false; rig.smart.refresh(false, ""); rig.fixture.idle();
        assertEquals(2, Manager.reads);
        assertFalse("Explicit refresh cannot retain a card removed from the wallet", ((Map<?,?>)get(rig.smart, "cardObjects")).containsKey(Review060RegressionTest.B));
        assertEquals("Refresh renews subscription so a restarted Provider can recover", 2, Broker.subscriptions);
    }

    @Test public void notificationOutsideCollectionWindowReloadsCurrentCardInventory() throws Exception {
        receive(Map.of("w:site", -50), "outside-start", false);
        rig.smart.refresh(false, ""); rig.fixture.idle(); rig.fixture.waitMs(7001);
        int reads = Manager.reads, requests = Broker.requests;
        Manager.includeB = false; receive(Map.of("w:site", -49), "outside-finished", false);
        notifyRadio(); rig.fixture.idle();
        assertEquals(reads + 1, Manager.reads); assertEquals(requests, Broker.requests);
        assertFalse(((Map<?,?>)get(rig.smart, "cardObjects")).containsKey(Review060RegressionTest.B));
    }

    @Test public void missingAuthoritySnapshotCannotRelabelStaleReaderLearningRows() throws Exception {
        receive(Map.of("w:site", -50), "authority-start", false);
        rig.smart.refresh(false, ""); rig.fixture.idle();
        Bundle staleRow = new Bundle(); staleRow.putString("id", "old-protocol098");
        staleRow.putString("aid", A); staleRow.putString("contact", "old-contact098");
        staleRow.putLong("revision", 1); staleRow.putString("status", "active");
        Bundle status = new Bundle((Bundle)get(rig.smart, "status"));
        status.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(staleRow)));
        status.putLong("readerLearningGeneration", 1); status.putLong("readerLearningRevision", 1);
        set(rig.smart, "status", status); set(rig.smart, "radioCatalogDirty", false);
        int reads = Manager.reads, requests = Broker.requests;
        Bundle missingRows = FrameCapture097Test.packet(Map.of("w:site", -49), now(), "authority-new");
        missingRows.putLong("capturedAt", now());
        missingRows.putLong("readerLearningGeneration", 2); missingRows.putLong("readerLearningRevision", 1);
        Broker.receive(missingRows); notifyRadio(); rig.fixture.idle();
        Bundle current = (Bundle)get(rig.smart, "status");
        assertEquals(2L, current.getLong("readerLearningGeneration", -1));
        assertEquals(1L, current.getLong("readerLearningRevision", -1));
        assertFalse("Rows from generation 1 must not be presented as generation 2", current.containsKey("readerLearningRows"));
        assertEquals(reads, Manager.reads); assertEquals(requests, Broker.requests);
        assertFalse("The authority change must finish a full catalog publication", (Boolean)get(rig.smart, "radioCatalogDirty"));
    }
}
