package io.github.tinelese.nfccardcontrol.hook;

import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.RfSession;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import io.github.tinelese.nfccardcontrol.core.WalletShortcut;
import java.time.Duration;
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
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;

/** Delayed native observations and state changes during the real automatic-popup decision. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class AutomaticPopupLifecycle096Test {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final String RF = "com.miui.nfc.action.RF_ON";
    private static final String SMART = "com.miui.nfc.action.SMART_SELECT_CARD";
    private static final String TRANSACTION = "com.miui.nfc.action.TRANSACTION";
    private final AutomaticPopupFlow096Test flow = new AutomaticPopupFlow096Test();
    private Review060RegressionTest fixture;
    private SmartCoordinator smart;

    public static class CallbackCard extends SimpleSwipeFlowTest.Card {
        private Runnable duringAid;
        CallbackCard(Runnable callback) { super(A); duringAid = callback; }
        @Override public String getAid() {
            Runnable callback = duringAid; duringAid = null;
            if (callback != null) callback.run();
            return super.getAid();
        }
    }
    public static class BoundaryBroker extends AutomaticPopupFlow096Test.Broker {
        static Runnable duringVisit;
        static int callbacks;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerVisit".equals(method) && duringVisit != null) {
                Runnable callback = duringVisit; duringVisit = null; callbacks++;
                callback.run();
            }
            return super.call(method, arg, extras);
        }
    }

    @Before public void setup() throws Exception {
        flow.setup();
        fixture = (Review060RegressionTest)get(flow, "fixture");
        smart = (SmartCoordinator)get(flow, "smart");
        BoundaryBroker.duringVisit = null; BoundaryBroker.callbacks = 0;
    }
    @After public void cleanup() { BoundaryBroker.duringVisit = null; flow.cleanup(); }

    private static Object get(Object object, String field) throws Exception { return Review060RegressionTest.get(object, field); }
    private static void set(Object object, String field, Object value) throws Exception { Review060RegressionTest.set(object, field, value); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static void advance(long millis) { ShadowSystemClock.advanceBy(Duration.ofMillis(millis)); }
    private static Intent request(String type) {
        return new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET)
            .putExtra("event_source_type", type).putExtra("event_source", "key_rf_on");
    }
    private Intent transaction(Runnable whileParsing) {
        Bundle detail = new Bundle(); detail.putBoolean("need_auth", false);
        var hci = new AutomaticPopupFlow096Test.Hci(A, AutomaticPopupFlow096Test.HciKind.NonTransaction, detail);
        hci.beforeAid = whileParsing;
        return request(TRANSACTION).putExtra("extra_hci_event_info", hci);
    }
    private Bundle nativeEvent(String type, String aid, long at) throws Exception {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", aid);
        event.putString("session", (String)get(smart, "nativeSessionKey")); event.putLong("at", at); return event;
    }
    private void assertEvidenceRoutes(boolean expected) {
        fixture.idle();
        assertEquals("SMART must use a current, unexpired observation", expected,
            smart.suppressRfPopup("SMART_SELECT_CARD", request(SMART)));
        assertEquals("UNKNOWN must use a current, unexpired observation", expected,
            smart.suppressRfPopup("UNKNOWN", request(RF)));
    }
    private void complete(boolean verified, long cardRevision, SmartCoordinator.PopupStamp stamp) {
        // Card-cache acceptance and permission to reuse popup evidence are separate outcomes.
        if (verified) smart.controlActivated(A, cardRevision, stamp);
        else smart.controlReported(A, cardRevision, stamp);
        fixture.idle();
    }
    private void restartModule() {
        AutomaticPopupFlow096Test.Switches.enabled = false; smart.toggle(fixture.context); fixture.idle();
        AutomaticPopupFlow096Test.Switches.enabled = true; smart.toggle(fixture.context); fixture.idle();
    }
    private void prepareVisitCallback() throws Exception {
        ((RfSession)get(smart, "rfSession")).finish(); set(smart, "rfActive", false);
        Bundle on = nativeEvent("RF_ON", "", now()); on.putString("session", "native:popup-lifecycle096");
        smart.nativeEvent(on); fixture.idle();
        assertEquals("native:popup-lifecycle096", ((VisitTracker)get(smart, "visits")).snapshot().contact());
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(BoundaryBroker.class).create().get());
    }

    @Test public void lateHciCannotShortenANewerActivationEvidenceWindow() throws Exception {
        advance(1000); long hciAt = now();
        advance(1000); smart.activation(A, 0, "ENABLE_PAY"); fixture.idle();
        advance(1000); long count = (Long)get(smart, "nativeHciCount");
        smart.nativeEvent(nativeEvent("HCI", A, hciAt)); fixture.idle();
        assertEquals("The late HCI is valid and really reaches native ingress", count + 1,
            ((Long)get(smart, "nativeHciCount")).longValue());
        advance(10001); // HCI is 12,001 ms old; activation is only 11,001 ms old.
        assertEvidenceRoutes(true);
        advance(1000); assertEvidenceRoutes(false);
    }

    @Test public void staleControlObservationsCannotRestoreEvidenceAfterDisableOrFailedActivation() {
        for (boolean verified : List.of(false, true)) for (String operation : List.of("DISABLE_PAY", "ENABLE_PAY")) {
            smart.activation(A, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
            long cardRevision = smart.cardState().revision(); SmartCoordinator.PopupStamp stamp = smart.popupStamp();
            advance(1); smart.activation(A, operation.equals("ENABLE_PAY") ? 9 : 0, operation);
            complete(verified, cardRevision, stamp);
            assertEquals(A, smart.cardState().aid()); assertEvidenceRoutes(false);
        }
    }

    @Test public void staleControlObservationsCannotCrossANewExecutionBoundary() throws Exception {
        for (boolean verified : List.of(false, true)) {
            smart.activation(A, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
            long cardRevision = smart.cardState().revision(); SmartCoordinator.PopupStamp stamp = smart.popupStamp();
            advance(1); String id = verified ? "verified-next-execution" : "reported-next-execution";
            smart.manualPending(B, id); smart.manualAdmission(B, id).executing(); fixture.idle();
            assertEquals("The physical card revision has not changed yet", cardRevision, smart.cardState().revision());
            complete(verified, cardRevision, stamp);
            assertEvidenceRoutes(false);
        }
    }

    @Test public void staleControlObservationsCannotCrossModuleStopAndRestart() {
        for (boolean verified : List.of(false, true)) {
            smart.activation(A, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
            long cardRevision = smart.cardState().revision(); SmartCoordinator.PopupStamp stamp = smart.popupStamp();
            advance(1); restartModule();
            assertTrue("The module is enabled again", smart.suppressRfPopup("RF_ON", request(RF)));
            complete(verified, cardRevision, stamp); assertEvidenceRoutes(false);
            complete(verified, smart.cardState().revision(), smart.popupStamp()); assertEvidenceRoutes(true);
        }
    }

    @Test public void delayedCompletionUsesObservationTimeAndNeverStartsANewTwelveSecondWindow() {
        for (boolean verified : List.of(false, true)) for (long delay : List.of(11000L, 12001L)) {
            long cardRevision = smart.cardState().revision(); SmartCoordinator.PopupStamp stamp = smart.popupStamp();
            advance(delay); complete(verified, cardRevision, stamp);
            assertEvidenceRoutes(delay <= 12000);
            if (delay <= 12000) { advance(1001); assertEvidenceRoutes(false); }
        }
    }

    @Test public void manualProtectedChoiceDuringHciParsingKeepsTheNativePage() throws Exception {
        set(smart, "cardObjects", Map.of(A, new Review060RegressionTest.Card(A),
            B, new AutomaticPopupFlow096Test.Card(B, true, false, true)));
        assertTrue("The cached registry still contains the newly protected card", ((java.util.Set<?>)get(smart, "accessAids")).contains(B));
        assertTrue(smart.suppressRfPopup("TRANSACTION", transaction(null)));
        assertFalse(smart.suppressRfPopup("TRANSACTION", transaction(() -> smart.manualPending(B, "native-secure-choice"))));
        assertEquals(A, smart.cardState().aid());
    }

    @Test public void simpleSwitchTurnedOffDuringHciParsingKeepsTheNativePage() {
        assertTrue(smart.suppressRfPopup("TRANSACTION", transaction(null)));
        assertFalse(smart.suppressRfPopup("TRANSACTION", transaction(() ->
            Settings.Secure.putInt(fixture.context.getContentResolver(), "key_simple_card_swipe_switch", 0))));
    }

    @Test public void smartCardGetterCrossingEvidenceExpiryKeepsTheNativePage() {
        smart.activation(A, 0, "ENABLE_PAY"); fixture.idle();
        advance(11999); assertEvidenceRoutes(true);
        Intent smartRequest = request(SMART).putExtra("selected_card", new CallbackCard(() -> advance(2)));
        assertFalse("The native card getter crossed the evidence deadline", smart.suppressRfPopup("SMART_SELECT_CARD", smartRequest));
        assertEvidenceRoutes(false);
    }

    @Test public void activationCannotRestoreEvidenceInvalidatedWhileItsVisitIsBeingPublished() throws Exception {
        prepareVisitCallback(); smart.activation(A, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
        BoundaryBroker.duringVisit = () -> smart.activation(B, 9, "ENABLE_PAY");
        smart.activation(B, 0, "ENABLE_PAY"); fixture.idle();
        assertEquals("The failure ran between the activation's two state checks", 1, BoundaryBroker.callbacks);
        assertEquals(B, smart.cardState().aid()); assertEvidenceRoutes(false);
        smart.activation(B, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
    }

    @Test public void controlCompletionCannotRestoreEvidenceInvalidatedDuringManualConfirmation() throws Exception {
        prepareVisitCallback();
        for (boolean verified : List.of(false, true)) {
            smart.activation(A, 0, "ENABLE_PAY"); assertEvidenceRoutes(true);
            smart.manualPending(A, verified ? "verified-manual-completion" : "reported-manual-completion");
            int callbacks = BoundaryBroker.callbacks;
            BoundaryBroker.duringVisit = () -> smart.activation(A, 9, "ENABLE_PAY");
            complete(verified, smart.cardState().revision(), smart.popupStamp());
            assertEquals("The failure ran during actual manual confirmation", callbacks + 1, BoundaryBroker.callbacks);
            assertEvidenceRoutes(false);
        }
    }
}
