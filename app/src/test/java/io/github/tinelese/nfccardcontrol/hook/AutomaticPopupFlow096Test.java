package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.SystemClock;
import android.provider.Settings;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.DailyLearning;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.WalletShortcut;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;

/** Coordinator ingress regressions; this file also compiles against the pre-0.9.6 implementation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class AutomaticPopupFlow096Test {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final String CONTACT = "native:popup096";
    private static final String TYPE = "event_source_type", SOURCE = "event_source";
    private static final String RF = "com.miui.nfc.action.RF_ON";
    private static final String TRANSACTION = "com.miui.nfc.action.TRANSACTION";
    private static final String SMART = "com.miui.nfc.action.SMART_SELECT_CARD";
    private static final String HCI = "extra_hci_event_info";
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    private final AtomicInteger activations = new AtomicInteger();
    private SmartCoordinator smart;

    public enum HciKind { NonTransaction, CpuCardActivated, TransCard, Unknown }
    public static class Hci implements Parcelable {
        public HciKind kind;
        final String aid;
        final Bundle data;
        Runnable beforeAid;
        Hci(String aid, HciKind kind, Bundle data) { this.aid = aid; this.kind = kind; this.data = data; }
        public String e() {
            Runnable callback = beforeAid; beforeAid = null;
            if (callback != null) callback.run();
            return aid;
        }
        public Bundle c() { return data; }
        public int describeContents() { return 0; }
        public void writeToParcel(Parcel out, int flags) {
            out.writeString(aid); out.writeString(kind == null ? null : kind.name()); out.writeBundle(data);
        }
        public static final Creator<Hci> CREATOR = new Creator<>() {
            public Hci createFromParcel(Parcel in) {
                String aid = in.readString(), kind = in.readString();
                return new Hci(aid, kind == null ? null : HciKind.valueOf(kind), in.readBundle(Hci.class.getClassLoader()));
            }
            public Hci[] newArray(int size) { return new Hci[size]; }
        };
    }
    public static class Card extends SimpleSwipeFlowTest.Card {
        final boolean secure, transit, swipeable;
        Card(String aid, boolean secure, boolean transit, boolean swipeable) {
            super(aid); this.secure = secure; this.transit = transit; this.swipeable = swipeable;
        }
        @Override public boolean isSecure() { return secure; }
        @Override public boolean isTransCard() { return transit; }
        @Override public boolean isCanSwipe() { return swipeable; }
    }
    public static class Switches {
        static boolean enabled;
        public static boolean a(Context context) { return false; }
        public static boolean b(Context context) { return enabled; }
    }
    public static class Broker extends Review060RegressionTest.Broker {
        static boolean powerEntry;
        static int shortcutReads;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("shortcutConfig".equals(method)) {
                shortcutReads++; Bundle result = new Bundle(); result.putBoolean("enabled", powerEntry); return result;
            }
            return super.call(method, arg, extras);
        }
    }
    private static class ImmediateExecutor extends AbstractExecutorService {
        private boolean stopped;
        public void shutdown() { stopped = true; }
        public List<Runnable> shutdownNow() { stopped = true; return List.of(); }
        public boolean isShutdown() { return stopped; }
        public boolean isTerminated() { return stopped; }
        public boolean awaitTermination(long timeout, TimeUnit unit) { return stopped; }
        public void execute(Runnable task) { task.run(); }
    }

    @Before public void setup() throws Exception {
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        fixture.setup(); smart = fixture.smart; Switches.enabled = true;
        Broker.powerEntry = false; Broker.shortcutReads = 0;
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        ClassLoader original = (ClassLoader)get("loader");
        set("loader", new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "com.miui.tsmclient.hcievent.HciEventInfo" -> Hci.class;
                    case "com.miui.tsmclient.hcievent.HciEventInfo$b" -> HciKind.class;
                    case "i5.c" -> Switches.class;
                    default -> original.loadClass(name);
                };
            }
        });
        set("nativeSessionKey", CONTACT);
        set("attemptStarted", now() - 1);
        Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 1);
        assertTrue(fixture.context.getSharedPreferences("controller_ui", 0).edit().putBoolean("powerEntry", false).commit());
        var preferences = fixture.context.getSharedPreferences("popup096_activation", 0);
        assertTrue(preferences.edit().clear().commit());
        Review060RegressionTest.set(fixture.wallet, "activationController",
            new ActivationController(preferences, fixture.wallet.gate, aid -> new ActivationController.Session() {
                public boolean activate() { activations.incrementAndGet(); return true; }
                public Bundle verify() { return new Bundle(); }
                public void close() {}
            }, "popup096", new ImmediateExecutor()));
    }
    @After public void cleanup() { fixture.cleanup(); }

    private Object get(String name) throws Exception { return Review060RegressionTest.get(smart, name); }
    private void set(String name, Object value) throws Exception { Review060RegressionTest.set(smart, name, value); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static void advance(long millis) { ShadowSystemClock.advanceBy(Duration.ofMillis(millis)); }
    private static Bundle auth(boolean required) { Bundle data = new Bundle(); data.putBoolean("need_auth", required); return data; }
    private static Hci hci(String aid) { return new Hci(aid, HciKind.NonTransaction, auth(false)); }
    private static Intent request(String type) {
        return new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET)
            .putExtra(TYPE, type).putExtra(SOURCE, "key_rf_on");
    }
    private static Intent transaction(Hci event) { return request(TRANSACTION).putExtra(HCI, event); }
    private static Intent without(Intent intent, String key) { Intent copy = new Intent(intent); copy.removeExtra(key); return copy; }
    private static Bundle nativeEvent(String type, String aid, String contact, long at) {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", aid);
        event.putString("session", contact); event.putLong("at", at); return event;
    }
    private void nativeHci(String aid) { smart.nativeEvent(nativeEvent("HCI", aid, CONTACT, now())); fixture.idle(); }
    private static byte[] bytes(Intent intent) {
        if (intent == null) return null;
        Parcel parcel = Parcel.obtain();
        try { intent.writeToParcel(parcel, 0); return parcel.marshall(); }
        finally { parcel.recycle(); }
    }
    private record Effects(int samples, int tentative, int visits, long exchanges, long successes, long failures,
                           int activationCalls, int noticesPending, long fallback, long published, long suppressed,
                           int readerEvents) {}
    private Effects effects() throws Exception {
        Bundle notices = smart.notices.status();
        return new Effects(((SmartEngine)get("engine")).samples.size(), ((DailyLearning)get("daily")).tentative.size(),
            ((ObservationLedger)get("observations")).visits.size(), (Long)get("unknownExchanges"),
            (Long)get("parsedSuccesses"), (Long)get("parsedFailures"), activations.get(),
            ((Map<?, ?>)Review060RegressionTest.get(smart.notices, "pending")).size(), notices.getLong("islandFallback"),
            notices.getLong("islandPublished"), notices.getLong("islandSuppressed"), Review060RegressionTest.Broker.events.size());
    }
    private void assertPopup(boolean expected, String kind, Intent intent) throws Exception {
        fixture.idle();
        Effects before = effects(); byte[] original = bytes(intent);
        assertEquals(kind + " popup decision", expected, smart.suppressRfPopup(kind, intent));
        fixture.idle();
        assertArrayEquals("Popup policy must preserve every original Intent field", original, bytes(intent));
        assertEquals("Popup policy must not learn, activate, notify, or emit native reader events", before, effects());
    }
    private void assertEvidenceRoutes(boolean expected) throws Exception {
        assertPopup(expected, "SMART_SELECT_CARD", request(SMART));
        assertPopup(expected, "UNKNOWN", request(RF));
    }

    @Test public void sameCardOrdinaryTransactionSuppressesWithoutCreatingAnExchange() throws Exception {
        for (HciKind kind : List.of(HciKind.NonTransaction, HciKind.CpuCardActivated)) {
            Intent intent = transaction(new Hci(A, kind, auth(false)));
            assertPopup(true, "TRANSACTION", intent);
            assertPopup(true, "TRANSACTION", without(intent, SOURCE));
            assertPopup(true, "TRANSACTION", new Intent(intent).putExtra(SOURCE, ""));
        }
        assertEquals(0L, ((Long)get("unknownExchanges")).longValue());
    }

    @Test public void manualOrdinaryCardStillSuppressesTheAutomaticRfFallback() throws Exception {
        smart.manual(A); fixture.idle();
        assertTrue((Long)get("manualUntil") > now());
        assertPopup(true, "RF_ON", request(RF));
        smart.manualPending(B, "ordinary-pending");
        assertEquals(A, smart.cardState().aid());
        assertPopup(true, "RF_ON", request(RF));
    }

    @Test public void delayedRfFallbackAfterFieldOffDoesNotReopenTheWalletPage() throws Exception {
        smart.nativeEvent(nativeEvent("RF_OFF", "", CONTACT, now())); fixture.waitMs(1100);
        assertFalse(smart.rfBusy());
        assertPopup(true, "RF_ON", request(RF));
    }

    @Test public void automaticPopupPolicyDoesNotDependOnPowerShortcutTakeoverOrForegroundPredicate() throws Exception {
        set("simpleTap", false);
        for (boolean powerEntry : List.of(false, true)) {
            Broker.powerEntry = powerEntry;
            assertTrue(fixture.context.getSharedPreferences("controller_ui", 0).edit().putBoolean("powerEntry", powerEntry).commit());
            assertPopup(true, "RF_ON", request(RF));
            assertPopup(true, "TRANSACTION", transaction(hci(A)));
        }
        assertEquals("The independent power-shortcut preference is not consulted", 0, Broker.shortcutReads);
    }

    @Test public void rfFallbackRequiresTheCompleteNativeAutomaticEnvelope() throws Exception {
        Intent rf = request(RF);
        for (Intent invalid : List.of(new Intent(rf).setAction(null), new Intent(rf).setAction(Intent.ACTION_VIEW),
                new Intent(rf).setPackage(null), new Intent(rf).setPackage("other.wallet"), without(rf, TYPE),
                new Intent(rf).putExtra(TYPE, "RF_ON"), without(rf, SOURCE),
                new Intent(rf).putExtra(SOURCE, "double_click_power"), new Intent(rf).putExtra("need_auth", true),
                new Intent(rf).putExtra("selected_card", new Review060RegressionTest.Card(A)),
                new Intent(rf).putExtra(HCI, hci(A)))) assertPopup(false, "RF_ON", invalid);
        assertPopup(false, "RF_ON", null);
        assertPopup(false, "TRANSACTION", rf);
        assertPopup(false, "SMART_SELECT_CARD", rf);
        assertPopup(false, "UNRECOGNIZED", rf);
    }

    @Test public void transactionMustCarryARealCompleteOrdinaryUnauthenticatedSameCardEvent() throws Exception {
        for (Hci invalid : List.of(hci(B), hci(A.substring(0, 6)), new Hci(A, HciKind.TransCard, auth(false)),
                new Hci(A, HciKind.Unknown, auth(false)), new Hci(A, null, auth(false)),
                new Hci(A, HciKind.NonTransaction, auth(true)), new Hci(A, HciKind.NonTransaction, null)))
            assertPopup(false, "TRANSACTION", transaction(invalid));
        // Xiaomi treats an absent need_auth in a real HCI detail Bundle as false.
        assertPopup(true, "TRANSACTION", transaction(new Hci(A, HciKind.NonTransaction, new Bundle())));
        assertPopup(false, "TRANSACTION", request(TRANSACTION));
        assertPopup(false, "TRANSACTION", request(TRANSACTION).putExtra(HCI, new Bundle()));
        assertPopup(false, "TRANSACTION", transaction(hci(A)).putExtra("need_auth", true));
        assertPopup(false, "TRANSACTION", transaction(hci(A)).putExtra("selected_card", new Review060RegressionTest.Card(B)));
        assertPopup(false, "TRANSACTION", transaction(hci(A)).putExtra(SOURCE, "shortcut_of_trans_card"));
    }

    @Test public void cachedCurrentCardAndModelSubmissionCannotSupplyRecentPhysicalEvidence() throws Exception {
        assertEquals(A, smart.cardState().aid());
        assertEvidenceRoutes(false);
        assertPopup(false, "SMART_SELECT_CARD", request(SMART).putExtra("selected_card", new Review060RegressionTest.Card(A)));
        set("expectedAuto", A); set("tapSubmittedAid", A); set("lastActivation", now());
        set("preparedAid", A); set("preparedAt", now());
        assertEvidenceRoutes(false);
    }

    @Test public void onlyCurrentCardHciFromTheCurrentRecentNativeContactSuppliesEvidence() throws Exception {
        long started = (Long)get("tapStarted");
        for (Bundle invalid : List.of(nativeEvent("HCI", B, CONTACT, now()),
                nativeEvent("HCI", A, "native:previous", now()), nativeEvent("HCI", A, CONTACT, now() + 1),
                nativeEvent("HCI", A, CONTACT, now() - 3001), nativeEvent("HCI", A, CONTACT, started - 251))) {
            smart.nativeEvent(invalid); fixture.idle(); assertEvidenceRoutes(false);
        }
        advance(1); nativeHci(A);
        assertEquals(A, smart.cardState().aid());
        assertEvidenceRoutes(true);
        assertPopup(true, "SMART_SELECT_CARD", request(SMART).putExtra("selected_card", new Review060RegressionTest.Card(A)));
    }

    @Test public void currentEvidenceExpiresAfterTwelveSecondsAndIsNotRenewedByPopupChecks() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY"); fixture.idle();
        advance(12000); assertEvidenceRoutes(true);
        advance(1); assertEvidenceRoutes(false);
        assertPopup(true, "RF_ON", request(RF));
        assertPopup(true, "TRANSACTION", transaction(hci(A)));
    }

    @Test public void successfulActivationAndVerifiedControlReportsEachRefreshEvidence() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
        advance(12001); assertEvidenceRoutes(false);
        assertTrue(smart.controlActivated(A)); assertEvidenceRoutes(true);
        advance(12001); assertEvidenceRoutes(false);
        assertTrue(smart.controlReported(A)); assertEvidenceRoutes(true);
    }

    @Test public void deactivationAndFailedActivationInvalidatePreviouslyRecentEvidence() throws Exception {
        for (String operation : List.of("DISABLE_PAY", "DISABLE_PAY_FOR_SWITCH", "ENABLE_PAY")) {
            smart.activation(A, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
            smart.activation(A, operation.equals("ENABLE_PAY") ? 9 : 0, operation);
            assertEvidenceRoutes(false);
        }
    }

    @Test public void changingCardsCannotReuseThePreviousCardProofOrStaleControlCallback() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY"); long oldRevision = smart.cardState().revision();
        smart.activation(B, 0, "ENABLE_PAY"); fixture.idle();
        assertEquals(B, smart.cardState().aid());
        assertPopup(false, "TRANSACTION", transaction(hci(A)));
        assertPopup(true, "TRANSACTION", transaction(hci(B)));
        assertPopup(false, "SMART_SELECT_CARD", request(SMART).putExtra("selected_card", new Review060RegressionTest.Card(A)));
        assertPopup(true, "SMART_SELECT_CARD", request(SMART).putExtra("selected_card", new Review060RegressionTest.Card(B)));
        advance(12001);
        assertFalse(smart.controlActivated(A, oldRevision));
        assertFalse(smart.controlReported(A, oldRevision));
        assertEquals(B, smart.cardState().aid()); assertEvidenceRoutes(false);
    }

    @Test public void startingANewExecutionInvalidatesProofWithoutChangingTheCachedCurrentCard() throws Exception {
        nativeHci(A); assertEvidenceRoutes(true);
        advance(5); long oldHciAt = now(); advance(5);
        smart.manualPending(B, "next-execution");
        smart.manualAdmission(B, "next-execution").executing(); fixture.idle();
        assertEquals(A, smart.cardState().aid()); assertEvidenceRoutes(false);
        smart.nativeEvent(nativeEvent("HCI", A, CONTACT, oldHciAt)); fixture.idle();
        assertEvidenceRoutes(false);
        smart.activation(B, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
    }

    @Test public void pendingNonOrdinaryManualChoiceKeepsEveryNativeAutomaticPage() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY");
        smart.manualPending("A00000000099", "protected-card"); fixture.idle();
        assertPopup(false, "RF_ON", request(RF));
        assertPopup(false, "TRANSACTION", transaction(hci(A)));
        assertEvidenceRoutes(false);
    }

    @Test public void secureTransitUnavailableAndUnregisteredCurrentCardsKeepNativePages() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY");
        for (Card card : List.of(new Card(A, true, false, true), new Card(A, false, true, true),
                new Card(A, false, false, false))) {
            set("cardObjects", Map.of(A, card, B, new Review060RegressionTest.Card(B)));
            assertPopup(false, "RF_ON", request(RF));
            assertPopup(false, "TRANSACTION", transaction(hci(A)));
            assertEvidenceRoutes(false);
        }
        set("cardObjects", Map.of(B, new Review060RegressionTest.Card(B)));
        assertPopup(false, "RF_ON", request(RF));
        set("cardObjects", Map.of(A, new Review060RegressionTest.Card(A), B, new Review060RegressionTest.Card(B)));
        set("accessAids", Set.of(B));
        assertPopup(false, "RF_ON", request(RF)); assertEvidenceRoutes(false);
    }

    @Test public void smartAndUnknownRoutesPreserveExplicitSelectionsAuthenticationAndGestures() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY");
        for (Intent invalid : List.of(request(SMART).putExtra("selected_card", new Review060RegressionTest.Card(B)),
                request(SMART).putExtra("selected_card", new Bundle()), request(SMART).putExtra("need_auth", true),
                request(SMART).putExtra(HCI, hci(A)), without(request(SMART), SOURCE),
                request(SMART).putExtra(SOURCE, "double_click_power"), request(SMART).putExtra(SOURCE, "shortcut_of_trans_card")))
            assertPopup(false, "SMART_SELECT_CARD", invalid);
        assertPopup(false, "UNKNOWN", request(TRANSACTION).putExtra(HCI, hci(A)));
        assertPopup(false, "UNKNOWN", request(SMART));
        assertPopup(false, "UNKNOWN", request(RF).putExtra(SOURCE, "double_click_power"));
        assertPopup(false, "UNKNOWN", request(RF).putExtra("selected_card", new Review060RegressionTest.Card(B)));
        assertPopup(false, "UNKNOWN", request(RF).putExtra("need_auth", true));
    }

    @Test public void simpleSwitchOffDisabledModuleAndMissingContextKeepNativePages() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY");
        Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 0);
        assertPopup(false, "RF_ON", request(RF)); assertPopup(false, "TRANSACTION", transaction(hci(A))); assertEvidenceRoutes(false);
        Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 1);
        set("enabled", false); assertPopup(false, "RF_ON", request(RF)); assertEvidenceRoutes(false);
        set("enabled", true); set("context", null);
        try { assertPopup(false, "RF_ON", request(RF)); assertEvidenceRoutes(false); }
        finally { set("context", fixture.context); }
    }

    @Test public void disablingAndReenablingTheModuleCannotResurrectRecentCardEvidence() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
        Switches.enabled = false; smart.toggle(fixture.context); fixture.idle();
        assertPopup(false, "RF_ON", request(RF)); assertEvidenceRoutes(false);
        Switches.enabled = true; smart.toggle(fixture.context); fixture.idle();
        assertPopup(true, "RF_ON", request(RF)); assertEvidenceRoutes(false);
    }

    @Test public void retiredCoordinatorCannotSuppressPagesEvenIfEnabledStateIsStale() throws Exception {
        smart.activation(A, 0, "ENABLE_PAY"); smart.close();
        set("enabled", true);
        assertPopup(false, "RF_ON", request(RF));
        assertPopup(false, "TRANSACTION", transaction(hci(A)));
        assertEvidenceRoutes(false);
    }

    @Test public void cardRevisionIsRecheckedAfterParsingEvenWhenTheAidChangesBack() throws Exception {
        for (boolean changeBack : List.of(false, true)) {
            smart.activation(A, 0, "ENABLE_PAY"); fixture.idle();
            long suppressed = (Long)get("suppressedRfPopups");
            Hci event = hci(A);
            event.beforeAid = () -> {
                smart.activation(B, 0, "ENABLE_PAY");
                if (changeBack) smart.activation(A, 0, "ENABLE_PAY");
            };
            Intent intent = transaction(event); byte[] original = bytes(intent);
            assertFalse("A card revision changed while parsing this native request", smart.suppressRfPopup("TRANSACTION", intent));
            assertEquals(suppressed, ((Long)get("suppressedRfPopups")).longValue());
            assertArrayEquals(original, bytes(intent));
        }
    }
}
