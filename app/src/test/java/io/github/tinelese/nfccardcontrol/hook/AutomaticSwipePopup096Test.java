package io.github.tinelese.nfccardcontrol.hook;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.BadParcelableException;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.WalletShortcut;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** The final native-page boundary must retain manual, foreign-card and unreadable events. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class AutomaticSwipePopup096Test {
    private static final String A = "A000000001020304", B = "A000000005060708";
    private static final String RF = "RF_ON", UNKNOWN = "UNKNOWN", SMART = "SMART_SELECT_CARD", TX = "TRANSACTION";
    private static final Set<String> ACCESS = Set.of(A, B);

    public static class Card implements Parcelable {
        Object aid;
        boolean mifare = true, trans, secure, keep, canSwipe = true;
        Card(Object aid) { this.aid = aid; }
        public Object getAid() { return aid; }
        public boolean isMiFareCard() { return mifare; }
        public boolean isTransCard() { return trans; }
        public boolean isSecure() { return secure; }
        public boolean isKeepActivated() { return keep; }
        public boolean isCanSwipe() { return canSwipe; }
        @Override public int describeContents() { return 0; }
        @Override public void writeToParcel(Parcel parcel, int flags) {
            parcel.writeValue(aid); parcel.writeBoolean(mifare); parcel.writeBoolean(trans);
            parcel.writeBoolean(secure); parcel.writeBoolean(keep); parcel.writeBoolean(canSwipe);
        }
        public static final Creator<Card> CREATOR = new Creator<>() {
            @Override public Card createFromParcel(Parcel parcel) {
                Card card = new Card(parcel.readValue(Card.class.getClassLoader()));
                card.mifare = parcel.readBoolean(); card.trans = parcel.readBoolean();
                card.secure = parcel.readBoolean(); card.keep = parcel.readBoolean(); card.canSwipe = parcel.readBoolean();
                return card;
            }
            @Override public Card[] newArray(int size) { return new Card[size]; }
        };
    }

    public enum HciKind { Bank, Ticket, TransCard, CpuCardActivated, QRPay, NonTransaction, DCEP, Unknown }
    public static class Hci implements Parcelable {
        Object aid = A, detail = new Bundle();
        HciKind kind = HciKind.NonTransaction;
        public Object e() { return aid; }
        public Object c() { return detail; }
        @Override public int describeContents() { return 0; }
        @Override public void writeToParcel(Parcel parcel, int flags) {
            parcel.writeValue(aid); parcel.writeValue(detail); parcel.writeString(kind == null ? null : kind.name());
        }
        public static final Creator<Hci> CREATOR = new Creator<>() {
            @Override public Hci createFromParcel(Parcel parcel) {
                Hci event = new Hci(); event.aid = parcel.readValue(Hci.class.getClassLoader());
                event.detail = parcel.readValue(Hci.class.getClassLoader());
                String name = parcel.readString(); event.kind = name == null ? null : HciKind.valueOf(name); return event;
            }
            @Override public Hci[] newArray(int size) { return new Hci[size]; }
        };
    }

    /** Matching method names and enum strings do not make an object a host HciEventInfo/CardInfo. */
    public static class Lookalike implements Parcelable {
        HciKind kind = HciKind.NonTransaction;
        public String e() { return A; }
        public Bundle c() { return new Bundle(); }
        public String getAid() { return A; }
        public boolean isMiFareCard() { return true; }
        public boolean isTransCard() { return false; }
        public boolean isSecure() { return false; }
        public boolean isKeepActivated() { return false; }
        public boolean isCanSwipe() { return true; }
        @Override public int describeContents() { return 0; }
        @Override public void writeToParcel(Parcel parcel, int flags) {}
        public static final Creator<Lookalike> CREATOR = new Creator<>() {
            @Override public Lookalike createFromParcel(Parcel parcel) { return new Lookalike(); }
            @Override public Lookalike[] newArray(int size) { return new Lookalike[size]; }
        };
    }

    public static class BrokenParcel implements Parcelable {
        @Override public int describeContents() { return 0; }
        @Override public void writeToParcel(Parcel parcel, int flags) { parcel.writeInt(1); }
        public static final Creator<BrokenParcel> CREATOR = new Creator<>() {
            @Override public BrokenParcel createFromParcel(Parcel parcel) { throw new BadParcelableException("unreadable"); }
            @Override public BrokenParcel[] newArray(int size) { return new BrokenParcel[size]; }
        };
    }

    public static class ThrowingHci extends Hci {
        @Override public Object c() { throw new BadParcelableException("detail unreadable"); }
    }
    public static class AmbiguousHci extends Hci { HciKind other = HciKind.NonTransaction; }
    public static class ThrowingCard extends Card {
        ThrowingCard() { super(A); }
        @Override public boolean isSecure() { throw new IllegalStateException("unreadable"); }
    }
    private final ClassLoader host = new ClassLoader(getClass().getClassLoader()) {
        @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
            return switch (name) {
                case "com.miui.tsmclient.entity.CardInfo" -> Card.class;
                case "com.miui.tsmclient.hcievent.HciEventInfo" -> Hci.class;
                case "com.miui.tsmclient.hcievent.HciEventInfo$b" -> HciKind.class;
                default -> super.loadClass(name);
            };
        }
    };

    @Before public void setup() { Reflect.clear(); }

    private static Intent intent(String kind) {
        return new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET)
            .putExtra("event_source_type", "com.miui.nfc.action." + (UNKNOWN.equals(kind) ? RF : kind))
            .putExtra("event_source", "key_rf_on");
    }
    private AutomaticSwipePopup.Decision decide(String kind, Intent intent, boolean recent) {
        return AutomaticSwipePopup.decide(host, kind, intent, A, ACCESS, recent);
    }
    private void suppress(String kind, Intent intent, boolean recent) {
        AutomaticSwipePopup.Decision decision = decide(kind, intent, recent);
        assertTrue(decision.toString(), decision.suppress());
    }
    private void keep(String kind, Intent intent, boolean recent) {
        AutomaticSwipePopup.Decision decision = decide(kind, intent, recent);
        assertFalse(decision.toString(), decision.suppress());
    }
    private static Intent selected(Parcelable card) { return intent(SMART).putExtra("selected_card", card); }
    private static Intent transaction(Parcelable event) { return intent(TX).putExtra("extra_hci_event_info", event); }
    private static Intent parcelled(Intent original) {
        Parcel parcel = Parcel.obtain();
        try { original.writeToParcel(parcel, 0); parcel.setDataPosition(0); return Intent.CREATOR.createFromParcel(parcel); }
        finally { parcel.recycle(); }
    }

    @Test public void ordinaryRfDoesNotNeedATimingWindowButUnknownNeedsCurrentEvidence() {
        suppress(RF, intent(RF), false); suppress(RF, intent(RF), true);
        keep(UNKNOWN, intent(UNKNOWN), false); suppress(UNKNOWN, intent(UNKNOWN), true);
    }

    @Test public void packageActionAndOptionalComponentMustIdentifyTheNativePageExactly() {
        keep(RF, intent(RF).setPackage(null), true);
        keep(RF, intent(RF).setPackage("com.mipay.wallet"), true);
        keep(RF, intent(RF).setAction(Intent.ACTION_VIEW), true);
        keep(RF, intent(RF).setData(Uri.parse("tsmclient://swiping")), true);
        keep(RF, intent(RF).setComponent(new ComponentName(Contract.WALLET, Contract.WALLET + ".MainActivity")), true);
        keep(RF, intent(RF).setComponent(new ComponentName("other.app", Contract.WALLET + ".ui.quick.DoubleClickActivity")), true);
        suppress(RF, intent(RF).setComponent(new ComponentName(Contract.WALLET, Contract.WALLET + ".ui.quick.DoubleClickActivity")), false);
        Intent selector = intent(RF).setPackage(null); selector.setSelector(new Intent(Intent.ACTION_MAIN));
        keep(RF, selector, true);
    }

    @Test public void missingContextOrCurrentOrdinaryCardCannotAuthorizeSuppression() {
        assertFalse(AutomaticSwipePopup.decide(null, RF, intent(RF), A, ACCESS, true).suppress());
        keep(RF, null, true);
        for (String aid : new String[] {null, "", "A0", "UNKNOWN"})
            assertFalse(AutomaticSwipePopup.decide(host, RF, intent(RF), aid, ACCESS, true).suppress());
        assertFalse(AutomaticSwipePopup.decide(host, RF, intent(RF), A, Set.of(B), true).suppress());
        assertFalse(AutomaticSwipePopup.decide(host, RF, intent(RF), A, null, true).suppress());
    }

    @Test public void everyExplicitUserSourceKeepsAllFourNativePaths() {
        for (String source : new String[] {"double_click_power", "double_click_home", "notification", "shortcut_of_trans_card", "key_wired", "key_contactless", "other"}) {
            keep(RF, intent(RF).putExtra("event_source", source), true);
            keep(UNKNOWN, intent(UNKNOWN).putExtra("event_source", source), true);
            keep(SMART, selected(new Card(A)).putExtra("event_source", source), true);
            keep(TX, transaction(new Hci()).putExtra("event_source", source), true);
        }
    }

    @Test public void onlyTransactionMayOmitItsSourceOrUseAnEmptySource() {
        for (String kind : new String[] {RF, UNKNOWN, SMART}) {
            Intent absent = intent(kind); absent.removeExtra("event_source"); keep(kind, absent, true);
            keep(kind, intent(kind).putExtra("event_source", ""), true);
        }
        Intent absent = transaction(new Hci()); absent.removeExtra("event_source"); suppress(TX, absent, false);
        suppress(TX, transaction(new Hci()).putExtra("event_source", ""), false);
        keep(TX, transaction(new Hci()).putExtra("event_source", 1), true);
        keep(TX, transaction(new Hci()).putExtra("event_source", (String)null), true);
    }

    @Test public void kindAndEventSourceTypeCannotBeMissingWronglyTypedOrCrossed() {
        keep(null, intent(RF), true); keep("SIMPLE_CARD_RECORD_EVENT", intent(RF), true);
        for (String kind : new String[] {RF, UNKNOWN, SMART, TX}) {
            Intent absent = intent(kind); absent.removeExtra("event_source_type"); keep(kind, absent, true);
            keep(kind, intent(kind).putExtra("event_source_type", 1), true);
            keep(kind, intent(kind).putExtra("event_source_type", (String)null), true);
            keep(kind, intent(kind).putExtra("event_source_type", "com.miui.nfc.action.WRONG"), true);
        }
        keep(RF, intent(SMART), true); keep(UNKNOWN, intent(TX), true); keep(SMART, intent(RF), true);
        keep(TX, transaction(new Hci()).putExtra("event_source_type", "com.miui.nfc.action.RF_ON"), true);
    }

    @Test public void topLevelAuthenticationAlwaysRetainsTheNativeFlow() {
        for (String kind : new String[] {RF, UNKNOWN, SMART, TX}) {
            Intent base = TX.equals(kind) ? transaction(new Hci()) : intent(kind);
            keep(kind, new Intent(base).putExtra("need_auth", true), true);
            keep(kind, new Intent(base).putExtra("need_auth", "false"), true);
            keep(kind, new Intent(base).putExtra("need_auth", 0), true);
            keep(kind, new Intent(base).putExtra("need_auth", (String)null), true);
            suppress(kind, new Intent(base).putExtra("need_auth", false), true);
        }
    }

    @Test public void automaticPathsDoNotConsumeMixedSelectedCardOrHciIntents() {
        for (String kind : new String[] {RF, UNKNOWN}) {
            keep(kind, intent(kind).putExtra("selected_card", new Card(A)), true);
            keep(kind, intent(kind).putExtra("selected_card", (Parcelable)null), true);
            keep(kind, intent(kind).putExtra("extra_hci_event_info", new Hci()), true);
            keep(kind, intent(kind).putExtra("extra_hci_event_info", (Parcelable)null), true);
        }
        for (Parcelable event : new Parcelable[] {new Hci(), null}) {
            Intent mixed = selected(new Card(A)).putExtra("extra_hci_event_info", event);
            keep(SMART, mixed, true);
            assertEquals("mixed_smart", decide(SMART, mixed, true).reason());
            keep(SMART, intent(SMART).putExtra("extra_hci_event_info", event), true);
        }
        for (Parcelable card : new Parcelable[] {new Card(A), null}) {
            Intent mixed = transaction(new Hci()).putExtra("selected_card", card);
            keep(TX, mixed, true);
            assertEquals("mixed_transaction", decide(TX, mixed, true).reason());
        }
    }

    @Test public void smartEmptyFailureAndCurrentSelectionNeedRecentCurrentEvidence() {
        suppress(SMART, intent(SMART), true); suppress(SMART, selected(null), true);
        suppress(SMART, selected(new Card(A)), true);
        keep(SMART, intent(SMART), false); keep(SMART, selected(null), false);
        keep(SMART, selected(new Card(A)), false);
    }

    @Test public void anotherSelectedCardRetainsItsNativeSwitchEvenWhenBothAreOrdinary() {
        keep(SMART, selected(new Card(B)), true);
        for (Object aid : new Object[] {null, "", A.substring(0, A.length() - 2), A + "01", A.toLowerCase(java.util.Locale.ROOT), 17})
            keep(SMART, selected(new Card(aid)), true);
        keep(SMART, selected(new Lookalike()), true);
        keep(SMART, intent(SMART).putExtra("selected_card", A), true);
    }

    @Test public void selectedCardEligibilityIsReadFromThatObject() {
        Card card = new Card(A); card.mifare = false; keep(SMART, selected(card), true);
        card = new Card(A); card.trans = true; keep(SMART, selected(card), true);
        card = new Card(A); card.secure = true; keep(SMART, selected(card), true);
        card = new Card(A); card.keep = true; keep(SMART, selected(card), true);
        card = new Card(A); card.canSwipe = false; keep(SMART, selected(card), true);
        keep(SMART, selected(new ThrowingCard()), true);
    }

    @Test public void ordinaryHciKindsIdentifyTheCurrentCardWithoutRecentRfEvidence() {
        Hci event = new Hci(); suppress(TX, transaction(event), false);
        event.kind = HciKind.CpuCardActivated; suppress(TX, transaction(event), false);
        assertEquals("transaction_current", decide(TX, transaction(event), false).reason());
    }

    @Test public void financialTransitTicketAndUnknownHciKindsKeepThePage() {
        for (HciKind kind : HciKind.values()) {
            if (kind == HciKind.NonTransaction || kind == HciKind.CpuCardActivated) continue;
            Hci event = new Hci(); event.kind = kind; keep(TX, transaction(event), true);
        }
        Hci event = new Hci(); event.kind = null; keep(TX, transaction(event), true);
        keep(TX, transaction(new AmbiguousHci()), true);
    }

    @Test public void hciMustBeTheRealHostTypeAndItsFullAidMustMatch() {
        keep(TX, intent(TX), true); keep(TX, transaction(null), true);
        keep(TX, transaction(new Lookalike()), true);
        keep(TX, intent(TX).putExtra("extra_hci_event_info", A), true);
        for (Object aid : new Object[] {null, "", B, A.substring(0, A.length() - 2), A + "01", A.toLowerCase(java.util.Locale.ROOT), 17}) {
            Hci event = new Hci(); event.aid = aid; keep(TX, transaction(event), true);
        }
    }

    @Test public void rawAidAndPayloadCannotRescueAMissingOrMismatchedHciIdentity() {
        Intent raw = intent(TX).putExtra("com.miui.nfc.extras.AID", new byte[] {(byte)0xA0, 0, 0, 0, 1, 2, 3, 4})
            .putExtra("com.miui.nfc.extras.DATA", new byte[] {1, 2, 3});
        keep(TX, raw, true);
        Hci event = new Hci(); event.aid = B;
        keep(TX, new Intent(raw).putExtra("extra_hci_event_info", event), true);
        event.aid = A; suppress(TX, new Intent(raw).putExtra("extra_hci_event_info", event), false);
    }

    @Test public void hciAuthenticationAndInvalidDetailsKeepThePage() {
        Hci event = new Hci(); Bundle detail = (Bundle)event.detail;
        detail.putBoolean("need_auth", true); keep(TX, transaction(event), true);
        detail.putString("need_auth", "false"); keep(TX, transaction(event), true);
        detail.putInt("need_auth", 0); keep(TX, transaction(event), true);
        detail.putString("need_auth", null); keep(TX, transaction(event), true);
        detail.putBoolean("need_auth", false); suppress(TX, transaction(event), false);
        event.detail = null; keep(TX, transaction(event), true);
        event.detail = "false"; keep(TX, transaction(event), true);
        keep(TX, transaction(new ThrowingHci()), true);
    }

    @Test public void parcelledHostObjectsResolveThroughTheAliasLoader() {
        suppress(SMART, parcelled(selected(new Card(A))), true);
        suppress(TX, parcelled(transaction(new Hci())), false);
    }

    @Test public void unreadableParcelableKeepsTheNativePageWithAConstantReason() {
        AutomaticSwipePopup.Decision smart = decide(SMART, parcelled(selected(new BrokenParcel())), true);
        AutomaticSwipePopup.Decision transaction = decide(TX, parcelled(transaction(new BrokenParcel())), true);
        assertFalse(smart.suppress()); assertEquals("parse_failed", smart.reason());
        assertFalse(transaction.suppress()); assertEquals("parse_failed", transaction.reason());
    }

    @Test public void missingHostContractsPreserveNativeProcessing() {
        ClassLoader unavailable = new ClassLoader(null) {};
        assertFalse(AutomaticSwipePopup.decide(unavailable, SMART, selected(new Card(A)), A, ACCESS, true).suppress());
        assertFalse(AutomaticSwipePopup.decide(unavailable, TX, transaction(new Hci()), A, ACCESS, true).suppress());
    }

    @Test public void inspectionDoesNotRewriteNativeIntentOrCardDetails() {
        Hci event = new Hci(); ((Bundle)event.detail).putBoolean("need_auth", false);
        Intent original = transaction(event); Bundle before = original.getExtras();
        suppress(TX, original, false);
        assertEquals(before.keySet(), original.getExtras().keySet());
        assertSame(event, original.getParcelableExtra("extra_hci_event_info"));
        assertEquals(Set.of("need_auth"), ((Bundle)event.detail).keySet());
        assertEquals(Contract.WALLET, original.getPackage());
    }
}
