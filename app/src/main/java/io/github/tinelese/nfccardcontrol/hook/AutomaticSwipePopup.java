package io.github.tinelese.nfccardcontrol.hook;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.WalletShortcut;
import java.util.Set;

/** Recognizes only the automatic native pages whose current ordinary card is already handled. */
final class AutomaticSwipePopup {
    private static final String NATIVE_ACTIVITY = Contract.WALLET + ".ui.quick.DoubleClickActivity";
    private static final String CARD_INFO = Contract.WALLET + ".entity.CardInfo";
    private static final String HCI_INFO = Contract.WALLET + ".hcievent.HciEventInfo";
    private static final String RF_TYPE = "com.miui.nfc.action.RF_ON";
    private static final String SMART_TYPE = "com.miui.nfc.action.SMART_SELECT_CARD";
    private static final String TRANSACTION_TYPE = "com.miui.nfc.action.TRANSACTION";
    private static final String SELECTED_CARD = "selected_card";
    private static final String HCI_EVENT = "extra_hci_event_info";

    record Decision(boolean suppress, String reason) {}

    private AutomaticSwipePopup() {}

    /** The caller owns the enabled/simple-switch/manual-target gates and final card revision check. */
    static Decision decide(ClassLoader loader, String kind, Intent intent, String currentAid,
            Set<String> accessAids, boolean recentCurrentEvidence) {
        return decide(loader, kind, intent, currentAid, accessAids, recentCurrentEvidence, false);
    }

    static Decision decide(ClassLoader loader, String kind, Intent intent, String currentAid,
            Set<String> accessAids, boolean recentCurrentEvidence, boolean automaticSwitchExecuting) {
        try {
            if (intent == null || loader == null) return keep("missing_intent");
            if (currentAid == null || currentAid.isEmpty() || accessAids == null
                    || !accessAids.contains(currentAid)) return keep("current_not_access");
            if (!WalletShortcut.DOUBLE_CLICK.equals(intent.getAction())
                    || !Contract.WALLET.equals(intent.getPackage())
                    || intent.getSelector() != null || intent.getData() != null) return keep("destination");
            ComponentName component = intent.getComponent();
            if (component != null && (!Contract.WALLET.equals(component.getPackageName())
                    || !NATIVE_ACTIVITY.equals(component.getClassName()))) return keep("component");

            String expectedType = switch (kind == null ? "" : kind) {
                case "RF_ON", "UNKNOWN" -> RF_TYPE;
                case "SMART_SELECT_CARD" -> SMART_TYPE;
                case "TRANSACTION" -> TRANSACTION_TYPE;
                default -> "";
            };
            if (expectedType.isEmpty()) return keep("kind");
            // getExtras returns a copy; resolving host Parcelables must not rewrite the native Intent.
            Bundle extras = intent.getExtras();
            if (extras == null) return keep("missing_extras");
            extras.setClassLoader(loader);
            if (!expectedType.equals(extras.get("event_source_type"))) return keep("event_type");
            if (!withoutAuth(extras)) return keep("intent_auth");
            Object source = extras.get("event_source");
            if (extras.containsKey("event_source") && !(source instanceof String)) return keep("source_type");
            boolean rfSource = "key_rf_on".equals(source);
            if (!rfSource && !("TRANSACTION".equals(kind)
                    && (source == null || "".equals(source)))) return keep("source");

            return switch (kind) {
                case "RF_ON", "UNKNOWN" -> {
                    if (extras.containsKey(SELECTED_CARD) || extras.containsKey(HCI_EVENT)) yield keep("mixed_rf");
                    if ("UNKNOWN".equals(kind) && !recentCurrentEvidence) {
                        // An executing switch can briefly hold only this exact RF timeout page.
                        // It is not evidence that either the old or target card is activated.
                        if (automaticSwitchExecuting) yield suppress("rf_timeout_switching");
                        yield keep("no_current_evidence");
                    }
                    yield suppress("RF_ON".equals(kind) ? "rf_current" : "rf_timeout_current");
                }
                case "SMART_SELECT_CARD" -> selected(loader, extras, currentAid, accessAids, recentCurrentEvidence);
                case "TRANSACTION" -> transaction(loader, extras, currentAid, accessAids);
                default -> keep("kind");
            };
        } catch (Exception | LinkageError ignored) {
            // Unreadable parcels or an unfamiliar host contract must preserve the native flow.
            return keep("parse_failed");
        }
    }

    private static Decision selected(ClassLoader loader, Bundle extras, String currentAid,
            Set<String> accessAids, boolean recentCurrentEvidence) throws Exception {
        if (extras.containsKey(HCI_EVENT)) return keep("mixed_smart");
        if (!recentCurrentEvidence) return keep("no_current_evidence");
        Object card = extras.get(SELECTED_CARD);
        // The OEM failure callback deliberately omits selected_card; explicit null means the same result.
        if (card == null) return suppress("smart_empty_current");
        if (!loader.loadClass(CARD_INFO).isInstance(card)) return keep("selected_type");
        if (!Boolean.TRUE.equals(Reflect.call(card, "isMiFareCard"))
                || !Boolean.FALSE.equals(Reflect.call(card, "isTransCard"))
                || !Boolean.FALSE.equals(Reflect.call(card, "isSecure"))
                || !Boolean.FALSE.equals(Reflect.call(card, "isKeepActivated"))
                || !Boolean.TRUE.equals(Reflect.call(card, "isCanSwipe"))) return keep("selected_not_access");
        Object aid = Reflect.call(card, "getAid");
        if (!(aid instanceof String value) || !currentAid.equals(value)
                || !accessAids.contains(value)) return keep("selected_other_card");
        return suppress("smart_current");
    }

    private static Decision transaction(ClassLoader loader, Bundle extras, String currentAid,
            Set<String> accessAids) throws Exception {
        if (extras.containsKey(SELECTED_CARD)) return keep("mixed_transaction");
        Object event = extras.get(HCI_EVENT);
        if (event == null || !loader.loadClass(HCI_INFO).isInstance(event)) return keep("hci_type");
        // e() owns the final card identity. Raw AID, payload and prefix matching cannot replace it.
        Object aid = Reflect.call(event, "e");
        if (!(aid instanceof String value) || !currentAid.equals(value)
                || !accessAids.contains(value)) return keep("hci_other_card");
        Object detail = Reflect.call(event, "c");
        if (!(detail instanceof Bundle bundle)) return keep("hci_extras_type");
        if (!withoutAuth(bundle)) return keep("hci_auth");
        Class<?> enumType = loader.loadClass(HCI_INFO + "$b");
        Object type = Reflect.fieldByType(event, enumType.getName());
        if (!enumType.isInstance(type) || !(type instanceof Enum<?> eventType)) return keep("hci_kind");
        if (!"NonTransaction".equals(eventType.name())
                && !"CpuCardActivated".equals(eventType.name())) return keep("hci_kind");
        return suppress("transaction_current");
    }

    private static boolean withoutAuth(Bundle extras) {
        return !extras.containsKey("need_auth") || Boolean.FALSE.equals(extras.get("need_auth"));
    }

    private static Decision keep(String reason) { return new Decision(false, reason); }
    private static Decision suppress(String reason) { return new Decision(true, reason); }
}
