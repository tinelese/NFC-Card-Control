package io.github.tinelese.nfccardcontrol.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.SystemClock;
import android.provider.Settings;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.RfSession;
import io.github.tinelese.nfccardcontrol.core.TapExplorer;
import io.github.tinelese.nfccardcontrol.core.WalletShortcut;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSystemClock;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;

/** Real admission -> DISABLE_PAY -> OEM UNKNOWN -> ENABLE_PAY, compatible with the 0.9.11 sources. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class Popup0912Test {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final String CONTACT = "native:popup0912";
    private static final String RF = "com.miui.nfc.action.RF_ON", SMART = "com.miui.nfc.action.SMART_SELECT_CARD";
    private Review060RegressionTest fixture;
    private SmartCoordinator smart;
    private ActivationController controller;
    private QueuedWorker worker;
    private int activationCalls;
    private Action duringConnect = () -> {}, beforeHardware = () -> {};
    private Execution duringActivation = () -> true;
    private interface Action { void run() throws Exception; }
    private interface Execution { boolean run() throws Exception; }

    public static class Broker extends Review060RegressionTest.Broker {
        static final List<Bundle> executions = new ArrayList<>();
        static Action duringReport = () -> {};
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerExecution".equals(method)) executions.add(new Bundle(extras));
            Bundle result = super.call(method, arg, extras);
            if ("peek".equals(method)) result.putLong("readerGeneration", generation);
            if ("readerClear".equals(method)) {
                generation = extras.getLong("generation", generation);
                result.putString("code", "OK");
                result.putBoolean("readerClearPending", false); result.putString("readerClearCode", "OK");
                result.putLong("readerClearGeneration", generation);
            }
            if ("readerExecution".equals(method) && "started".equals(extras.getString("stage"))) {
                try { duringReport.run(); }
                catch (Exception error) { throw new AssertionError(error); }
            }
            return result;
        }
    }
    public static class Hci {}
    public static class Charging { public static int a() { return 0; } }
    public static class Island {
        static SmartCoordinator owner;
        static int calls;
        static String aid;
        static Object event;
        public static void e(Context context, SimpleSwipeFlowTest.Card card, Hci hci) {
            if (!owner.notices.allowPublication(card, hci)) return;
            calls++; aid = card.getAid(); event = hci;
            owner.notices.published(card);
        }
    }
    public static class Card extends SimpleSwipeFlowTest.Card {
        boolean secure, transit, keep, swipeable = true;
        Runnable whenChecked;
        Card(String aid) { super(aid); }
        @Override public boolean isSecure() {
            Runnable callback = whenChecked; whenChecked = null;
            if (callback != null) callback.run();
            return secure;
        }
        @Override public boolean isTransCard() { return transit; }
        @Override public boolean isKeepActivated() { return keep; }
        @Override public boolean isCanSwipe() { return swipeable; }
    }
    private static final class QueuedWorker extends AbstractExecutorService {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        private boolean stopped;
        @Override public void shutdown() { stopped = true; }
        @Override public List<Runnable> shutdownNow() {
            stopped = true; List<Runnable> pending = new ArrayList<>(tasks); tasks.clear(); return pending;
        }
        @Override public boolean isShutdown() { return stopped; }
        @Override public boolean isTerminated() { return stopped && tasks.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
        @Override public void execute(Runnable task) { tasks.addLast(task); }
        void runAll() { while (!tasks.isEmpty()) tasks.removeFirst().run(); }
    }

    @Before public void setup() throws Exception {
        fixture = new Review060RegressionTest(); fixture.setup(); smart = fixture.smart;
        Broker.executions.clear(); Broker.duringReport = () -> {};
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        ClassLoader original = (ClassLoader)get(smart, "loader");
        ClassLoader loader = new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "com.miui.tsmclient.hcievent.HciEventInfo" -> Hci.class;
                    case "com.miui.tsmclient.util.n" -> Charging.class;
                    case "com.miui.tsmclient.util.l3" -> Island.class;
                    default -> original.loadClass(name);
                };
            }
        };
        set(smart, "loader", loader); set(smart.notices, "loader", loader);
        Island.owner = smart; Island.calls = 0; Island.aid = ""; Island.event = new Object();
        Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 1);
        worker = new QueuedWorker();
        var preferences = fixture.context.getSharedPreferences("popup0912_controller", 0);
        assertTrue(preferences.edit().clear().commit());
        controller = new ActivationController(preferences, fixture.wallet.gate, aid -> {
            duringConnect.run();
            return new ActivationController.Session() {
                @Override public boolean activate(BooleanSupplier permitted) throws Exception {
                    beforeHardware.run();
                    return ActivationController.Session.super.activate(permitted);
                }
                @Override public boolean activate() throws Exception { activationCalls++; return duringActivation.run(); }
                @Override public Bundle verify() { throw new AssertionError("Automatic switching must not read the chip"); }
                @Override public void close() {}
            };
        }, "popup0912", worker);
        set(fixture.wallet, "activationController", controller);
        ((RfSession)get(smart, "rfSession")).finish(); set(smart, "rfActive", false);
        ((TapExplorer)get(smart, "explorer")).reset();
        smart.nativeEvent(event("RF_ON", "", CONTACT)); fixture.idle();
        assertEquals(CONTACT, get(smart, "nativeSessionKey"));
    }
    @After public void cleanup() {
        if (fixture != null) {
            smart.close(); worker.runAll(); fixture.cleanup(); fixture = null;
        }
        Island.owner = null; Broker.duringReport = () -> {};
    }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static void advance(long millis) { ShadowSystemClock.advanceBy(Duration.ofMillis(millis)); }
    private static Bundle event(String type, String aid, String contact) {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", aid);
        event.putString("session", contact); event.putLong("at", now()); return event;
    }
    private static Intent request(String type) {
        return new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET)
            .putExtra("event_source_type", type).putExtra("event_source", "key_rf_on");
    }
    private static byte[] bytes(Intent intent) {
        Parcel parcel = Parcel.obtain();
        try { intent.writeToParcel(parcel, 0); return parcel.marshall(); }
        finally { parcel.recycle(); }
    }
    private boolean timeout() { return smart.suppressRfPopup("UNKNOWN", request(RF)); }
    private void assertWaiting() throws Exception {
        assertEquals("EXECUTING", controller.snapshot().getBundle("last").getString("stage"));
        assertEquals(A, smart.cardState().aid());
        assertTrue("The actual executing request should hold its RF timeout page", timeout());
        assertTrue(smart.status().getString("popupDecision").contains("rf_timeout_switching"));
        assertNull("Holding a page must not restore activation or HCI evidence", get(smart, "popupEvidence"));
        assertFalse("SMART callback must still require physical evidence", smart.suppressRfPopup("SMART_SELECT_CARD", request(SMART)));
        assertEquals(0, Island.calls);
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
    }
    private void queue() {
        Bundle candidate = event("CANDIDATE", B, CONTACT), scores = new Bundle(); scores.putInt(B, 95);
        candidate.putBundle("matches", scores); candidate.putLong("revision", 1);
        candidate.putLong("readerLearningGeneration", Broker.generation);
        candidate.putBoolean("evidenceReady", false); candidate.putBoolean("requestComplete", true);
        candidate.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); candidate.putLong("requestConflictAt", -1);
        candidate.putStringArrayList("requestEligible", Review060RegressionTest.requestEligible(smart, true));
        candidate.putLong("requestQualifiedAt", now()); candidate.putLong("requestObservedAt", now()); candidate.putLong("requestEpoch", 1);
        candidate.putString("scene", ""); candidate.putString("measurement", "request0912");
        Broker.candidate = candidate; smart.nativeEvent(candidate); fixture.idle();
        assertEquals("QUEUED", controller.snapshot().getBundle("last").getString("stage"));
        assertEquals(0, activationCalls);
    }
    private void stopOld() { smart.activation(A, 0, "DISABLE_PAY"); }
    private void execute() { worker.runAll(); assertEquals(1, activationCalls); }

    @Test public void executingDisableUnknownEnableSequenceHoldsOnlyTheGapAndKeepsRealNotification() throws Exception {
        queue(); assertFalse(timeout()); assertTrue(Broker.executions.isEmpty());
        duringActivation = () -> {
            assertEquals(B, Broker.executions.get(0).getString("aid"));
            assertEquals("started", Broker.executions.get(0).getString("stage"));
            advance(1); smart.nativeEvent(event("HCI", A, CONTACT));
            assertNotNull(get(smart, "popupEvidence"));
            stopOld();
            Intent timeout = request(RF); byte[] original = bytes(timeout);
            assertTrue("0.9.11 reopens the native page here after DISABLE_PAY", smart.suppressRfPopup("UNKNOWN", timeout));
            assertArrayEquals(original, bytes(timeout));
            assertWaiting();
            smart.activation(B, 0, "ENABLE_PAY");
            assertEquals(B, smart.cardState().aid()); assertTrue(timeout());
            assertTrue(smart.status().getString("popupDecision").contains("rf_timeout_current"));
            assertEquals(0, Island.calls);
            advance(1); smart.nativeEvent(event("HCI", B, CONTACT));
            return true;
        };
        execute(); fixture.waitMs(800);
        assertEquals("SERVICE_ACCEPTED", controller.snapshot().getBundle("last").getString("stage"));
        assertEquals(1, Island.calls); assertEquals(B, Island.aid); assertNull(Island.event);
        assertEquals(1L, smart.notices.status().getLong("islandPublished"));
        assertEquals(1L, smart.notices.status().getLong("islandFallback"));
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
    }

    @Test public void queuedAndConnectingRequestsCannotHoldAnUnknownPage() {
        queue(); assertFalse(timeout());
        duringConnect = () -> { assertFalse(timeout()); assertTrue(Broker.executions.isEmpty()); };
        duringActivation = () -> { stopOld(); assertWaiting(); return true; };
        execute();
        assertFalse("Service acceptance without physical confirmation ends the hold before the posted completion", timeout());
    }

    @Test public void serviceFailureEndsHoldBeforePostedCompletion() {
        queue(); duringActivation = () -> { stopOld(); assertWaiting(); return false; }; execute();
        assertEquals("REJECTED", controller.snapshot().getBundle("last").getString("stage")); assertFalse(timeout());
    }

    @Test public void serviceExceptionEndsHoldBeforePostedCompletion() {
        queue(); duringActivation = () -> { stopOld(); assertWaiting(); throw new IllegalStateException("backend failed"); }; execute();
        assertEquals("ERROR", controller.snapshot().getBundle("last").getString("stage")); assertFalse(timeout());
    }

    @Test public void finalBackendRevocationRetractsTheExecutingHold() {
        queue(); beforeHardware = () -> { assertWaiting(); throw new ActivationController.NotExecuted(); };
        worker.runAll();
        assertEquals(0, activationCalls); assertEquals("CANCELLED", controller.snapshot().getBundle("last").getString("stage"));
        assertTrue(Broker.executions.stream().anyMatch(row -> "revoked".equals(row.getString("stage"))));
        assertFalse(timeout());
    }

    @Test public void withdrawnCandidateAtFinalAdmissionCancelsBeforeHardwareAndRetractsHold() {
        queue(); beforeHardware = () -> {
            assertWaiting(); Bundle withdrawn = new Bundle(Broker.candidate);
            withdrawn.putString("value", ""); withdrawn.putBundle("matches", new Bundle());
            withdrawn.putLong("revision", 2); Broker.candidate = withdrawn; smart.nativeEvent(withdrawn);
        };
        worker.runAll();
        assertEquals(0, activationCalls); assertEquals("CANCELLED", controller.snapshot().getBundle("last").getString("stage"));
        assertTrue(Broker.executions.stream().anyMatch(row -> "revoked".equals(row.getString("stage"))));
        assertFalse(timeout());
    }

    @Test public void laterProtocolChangesDoNotTurnExecutingHoldIntoCandidateEvidence() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); Bundle withdrawn = new Bundle(Broker.candidate);
            withdrawn.putString("value", ""); withdrawn.putBundle("matches", new Bundle());
            withdrawn.putLong("revision", 2); Broker.candidate = withdrawn; smart.nativeEvent(withdrawn);
            assertWaiting(); return true;
        }; execute(); assertFalse(timeout());
    }

    @Test public void failedNativeActivationCannotKeepTheExecutingHold() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); smart.activation(B, 9, "ENABLE_PAY"); assertFalse(timeout()); return false;
        }; execute();
    }

    @Test public void failedOldCardStopCannotKeepTheExecutingHold() {
        queue(); duringActivation = () -> {
            assertWaiting(); smart.activation(A, 9, "DISABLE_PAY"); assertFalse(timeout()); return false;
        }; execute();
    }

    @Test public void unrelatedCardStopCannotKeepTheExecutingHold() {
        queue(); duringActivation = () -> {
            assertWaiting(); smart.activation(B, 0, "DISABLE_PAY"); assertFalse(timeout()); return false;
        }; execute();
    }

    @Test public void timedDeactivationCannotBorrowAnOrdinarySwitchHold() {
        queue(); duringActivation = () -> {
            assertWaiting(); smart.activation(A, 0, "DISABLE_PAY_TIMER"); assertFalse(timeout()); return false;
        }; execute();
    }

    @Test public void manualChoiceCancelsTheHoldEvenBeforeItsActivation() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); smart.manualPending(B, "manual-popup0912"); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void newNativeContactCannotBorrowTheExecutingHold() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); advance(1);
            smart.nativeEvent(event("RF_ON", "", "native:next0912"));
            assertEquals("native:next0912", get(smart, "nativeSessionKey")); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void shortRfEdgesKeepTheSameExecutingHoldWithoutRenewingItsDeadline() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); long tap = (Long)get(smart, "tapSerial");
            advance(1); smart.nativeEvent(event("RF_OFF", "", CONTACT));
            assertTrue("The re-tap debounce is still pending", (Boolean)get(smart, "rfActive"));
            assertWaiting();
            advance(1); smart.nativeEvent(event("RF_ON", "", CONTACT));
            assertEquals(tap, ((Long)get(smart, "tapSerial")).longValue());
            assertWaiting(); advance(2998); assertWaiting();
            advance(1); assertFalse("RF resume cannot renew the original execution deadline", timeout()); return true;
        }; execute();
    }

    @Test public void shortOffAndResumeDuringExecutionReportPreserveTheSameContactHold() {
        queue(); Broker.duringReport = () -> {
            advance(1); smart.nativeEvent(event("RF_OFF", "", CONTACT));
            advance(1); smart.nativeEvent(event("RF_ON", "", CONTACT));
        };
        duringActivation = () -> { stopOld(); assertWaiting(); return true; }; execute();
    }

    @Test public void confirmedDepartureEndsHoldEvenWhenTheDebounceHandlerHasNotRun() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); advance(1); smart.nativeEvent(event("RF_OFF", "", CONTACT));
            advance(TapExplorer.MIN_OFF_MS - 1); assertWaiting();
            advance(1);
            assertTrue("The Handler has deliberately not processed the departure", (Boolean)get(smart, "rfActive"));
            assertFalse("A sustained RF loss synchronously ends the hold at 350ms", timeout());
            fixture.idle(); assertFalse((Boolean)get(smart, "rfActive")); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void confirmedDepartureDuringExecutionReportCannotCreateAHoldAfterDelayedResume() {
        queue(); Broker.duringReport = () -> {
            advance(1); Bundle off = event("RF_OFF", "", CONTACT); smart.nativeEvent(off);
            advance(1); Bundle delayedOn = event("RF_ON", "", CONTACT);
            advance(TapExplorer.MIN_OFF_MS); fixture.idle();
            assertFalse((Boolean)get(smart, "rfActive"));
            smart.nativeEvent(delayedOn);
            assertTrue("Delayed ingress can resume the original physical session", (Boolean)get(smart, "rfActive"));
        };
        duringActivation = () -> { stopOld(); assertFalse(timeout()); return true; }; execute();
    }

    @Test public void attemptChangeDuringExecutionReportCannotBorrowANewerAttemptVersion() {
        queue(); Broker.duringReport = () -> set(smart, "attemptRevision", (Long)get(smart, "attemptRevision") + 1);
        duringActivation = () -> { stopOld(); assertFalse(timeout()); return true; }; execute();
    }

    @Test public void changedRequestCannotBorrowOrRestoreTheExecutingHold() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); Object request = get(smart, "expectedRequest");
            set(smart, "expectedRequest", "replacement0912"); assertFalse(timeout());
            set(smart, "expectedRequest", request); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void simpleSwitchOffCancelsHoldAndTurningItBackOnDoesNotRestoreIt() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting();
            Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 0); assertFalse(timeout());
            Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 1); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void simpleSwitchMustBeEnabledWhenExecutionStarts() {
        queue(); Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 0);
        duringActivation = () -> {
            stopOld(); Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 1);
            assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void simpleSwitchOffDuringNativeEligibilityCheckPreventsHoldCreation() {
        queue(); Card target = new Card(B);
        target.whenChecked = () -> Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 0);
        duringConnect = () -> set(smart, "cardObjects", Map.of(A, new Card(A), B, target));
        duringActivation = () -> {
            stopOld(); Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 1);
            assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void disablingModuleCancelsHoldWithoutChangingCurrentCard() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); smart.disable(); assertFalse(timeout());
            set(smart, "available", true); set(smart, "enabled", true); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void clearingLearningCancelsTheExecutingHold() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); assertEquals("OK", smart.clearLearningResult().getString("code"));
            assertFalse(timeout()); assertEquals(A, smart.cardState().aid()); return true;
        }; execute();
    }

    @Test public void holdExpiresAfterThreeSecondsAndPopupChecksCannotRenewIt() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); advance(3000); assertWaiting();
            advance(1); assertFalse(timeout()); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void expirationDuringNativeCardCheckKeepsTheOriginalPage() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); Card target = new Card(B); target.whenChecked = () -> advance(3001);
            set(smart, "cardObjects", Map.of(A, new Card(A), B, target)); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void protectedOldCardCannotCreateAHold() {
        queue(); Card old = new Card(A); old.secure = true;
        duringConnect = () -> set(smart, "cardObjects", Map.of(A, old, B, new Card(B)));
        duringActivation = () -> { stopOld(); assertFalse(timeout()); return true; }; execute();
    }

    @Test public void protectedTargetCannotCreateAHold() {
        queue(); Card target = new Card(B); target.secure = true;
        duringConnect = () -> set(smart, "cardObjects", Map.of(A, new Card(A), B, target));
        duringActivation = () -> { stopOld(); assertFalse(timeout()); return true; }; execute();
    }

    @Test public void targetEligibilityIsRecheckedForEveryPage() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting();
            for (int kind = 0; kind < 4; kind++) {
                Card target = new Card(B);
                target.secure = kind == 0; target.transit = kind == 1; target.keep = kind == 2; target.swipeable = kind != 3;
                set(smart, "cardObjects", Map.of(A, new Card(A), B, target)); assertFalse(timeout());
            }
            return true;
        }; execute();
    }

    @Test public void targetEligibilityRecoveryCannotRestoreTheRevokedHold() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); Card target = new Card(B); target.secure = true;
            set(smart, "cardObjects", Map.of(A, new Card(A), B, target)); assertFalse(timeout());
            set(smart, "cardObjects", Map.of(A, new Card(A), B, new Card(B)));
            assertFalse("A lost card qualification permanently ends this request's hold", timeout()); return true;
        }; execute();
    }

    @Test public void previousCardEligibilityRecoveryCannotRestoreTheRevokedHold() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); Card previous = new Card(A); previous.keep = true;
            set(smart, "cardObjects", Map.of(A, previous, B, new Card(B))); assertFalse(timeout());
            set(smart, "cardObjects", Map.of(A, new Card(A), B, new Card(B))); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void registryReplacementRechecksTargetWithoutRefreshingRequestVersions() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); Card target = new Card(B);
            target.whenChecked = () -> {
                Card protectedTarget = new Card(B); protectedTarget.secure = true;
                try { set(smart, "cardObjects", Map.of(A, new Card(A), B, protectedTarget)); }
                catch (Exception error) { throw new AssertionError(error); }
            };
            set(smart, "cardObjects", Map.of(A, new Card(A), B, target)); assertFalse(timeout());
            set(smart, "cardObjects", Map.of(A, new Card(A), B, new Card(B))); assertFalse(timeout()); return true;
        }; execute();
    }

    @Test public void heldTimeoutStillRequiresTheExactAutomaticUnauthenticatedRfEnvelope() {
        queue(); duringActivation = () -> {
            stopOld(); assertWaiting(); Intent rf = request(RF);
            for (Intent other : List.of(new Intent(rf).setAction(Intent.ACTION_VIEW), new Intent(rf).setPackage("other.wallet"),
                    new Intent(rf).setComponent(new ComponentName(Contract.WALLET, Contract.WALLET + ".Other")),
                    new Intent(rf).setData(Uri.parse("wallet://card")), new Intent(rf).putExtra("need_auth", true),
                    new Intent(rf).putExtra("event_source", "double_click_power"),
                    new Intent(rf).putExtra("event_source", "notification_click"),
                    new Intent(rf).putExtra("event_source_type", SMART),
                    new Intent(rf).putExtra("selected_card", new Review060RegressionTest.Card(A)),
                    new Intent(rf).putExtra("extra_hci_event_info", new Bundle()))) {
                byte[] before = bytes(other); assertFalse(smart.suppressRfPopup("UNKNOWN", other)); assertArrayEquals(before, bytes(other));
            }
            assertFalse(smart.suppressRfPopup("UNKNOWN", null));
            assertFalse(smart.suppressRfPopup("OTHER", rf));
            assertFalse(smart.suppressRfPopup("TRANSACTION", request("com.miui.nfc.action.TRANSACTION")));
            assertWaiting(); return true;
        }; execute();
    }
}
