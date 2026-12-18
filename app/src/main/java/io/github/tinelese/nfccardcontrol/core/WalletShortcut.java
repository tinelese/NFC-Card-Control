package io.github.tinelese.nfccardcontrol.core;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

/** Smart-card 4230 accepts implicit DOUBLE_CLICK and VIEW links, as well as explicit intents. */
public final class WalletShortcut {
    public static final String ACTIVITY = Contract.APP + ".CardActivity";
    public static final String DOUBLE_CLICK = "com.miui.intent.action.DOUBLE_CLICK";
    private static final String NATIVE_ACTIVITY = Contract.WALLET + ".ui.quick.DoubleClickActivity";
    private WalletShortcut() {}
    public static boolean matches(Intent intent) {
        if (intent == null) return false;
        ComponentName component = intent.getComponent();
        if (intent.getSelector() != null) return false;
        if (component != null && (!Contract.WALLET.equals(component.getPackageName())
            || !NATIVE_ACTIVITY.equals(component.getClassName()))) return false;
        if (intent.getPackage() != null && !Contract.WALLET.equals(intent.getPackage())) return false;
        try {
            boolean link = swipeLink(intent.getData());
            String source = source(intent, link);
            // Other explicitly labelled gestures (home/RF/transit shortcuts) keep their own routes.
            if (!source.isEmpty() && !"double_click_power".equals(source)) return false;
            boolean action = DOUBLE_CLICK.equals(intent.getAction());
            if (action) return true; // Manifest-registered action may have no component/package/extra yet.
            boolean destination = component != null || Contract.WALLET.equals(intent.getPackage())
                || link && Intent.ACTION_VIEW.equals(intent.getAction());
            return destination && "double_click_power".equals(source);
        }
        catch (RuntimeException e) { return false; }
    }
    private static String source(Intent intent, boolean link) {
        if (link) {
            java.util.List<String> values = intent.getData().getQueryParameters("event_source");
            if (values.size() > 1) return "ambiguous";
            if (values.size() == 1) return values.get(0); // Xiaomi's web link overrides the extra.
        }
        return intent.getStringExtra("event_source") == null ? "" : intent.getStringExtra("event_source");
    }
    static boolean swipeLink(Uri uri) {
        if (uri == null || !uri.isHierarchical() || uri.getUserInfo() != null) return false;
        return "https".equals(uri.getScheme()) && "tsmclient.mi.com".equals(uri.getHost()) && "/swiping".equals(uri.getPath())
            || "tsmclient".equals(uri.getScheme()) && ("swiping".equals(uri.getHost()) || "swiping.mi.com".equals(uri.getHost()))
                && (uri.getPath() == null || uri.getPath().isEmpty() || "/".equals(uri.getPath()));
    }
    public static boolean related(Intent intent) {
        if (intent == null) return false;
        return DOUBLE_CLICK.equals(intent.getAction()) || Contract.WALLET.equals(intent.getPackage())
            || intent.getComponent() != null && Contract.WALLET.equals(intent.getComponent().getPackageName())
            || swipeLink(intent.getData());
    }
    /** Only routing metadata; never dump extras, card AIDs, or URI queries. */
    public static String describe(Intent intent) {
        String source;
        try {
            String value = source(intent, swipeLink(intent.getData()));
            source = java.util.Set.of("", "double_click_power", "key_rf_on", "double_click_home", "shortcut_of_trans_card").contains(value) ? value : "other";
        } catch (RuntimeException e) { source = "unreadable"; }
        String component = intent.getComponent() == null ? "implicit" : intent.getComponent().flattenToShortString();
        if (component.length() > 160) component = component.substring(0, 160);
        String action = DOUBLE_CLICK.equals(intent.getAction()) ? "DOUBLE_CLICK" : Intent.ACTION_VIEW.equals(intent.getAction()) ? "VIEW" : "other";
        return action + " · " + component + " · source=" + (source.isEmpty() ? "absent" : source)
            + " · swipeLink=" + swipeLink(intent.getData());
    }
    public static Intent redirect(Intent original) {
        // Deliberately no AID, data URI, ClipData, grants, selector or foreign Parcelable extras.
        return new Intent(Intent.ACTION_MAIN).setClassName(Contract.APP, ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
}
