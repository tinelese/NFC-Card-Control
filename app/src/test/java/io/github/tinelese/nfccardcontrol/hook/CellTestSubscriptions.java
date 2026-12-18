package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import java.util.List;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowSubscriptionManager;
import static org.junit.Assert.assertNotNull;
import static org.robolectric.Shadows.shadowOf;

/** Explicit single-subscription platform fixture shared by the pre-0.9.4 regression suites. */
@Implements(SubscriptionManager.class)
public class CellTestSubscriptions extends ShadowSubscriptionManager {
    private static final int SUBSCRIPTION_ID = 37;

    // Robolectric 4.17 does not implement the complete-list API. This fixture declares
    // its configured active list complete, including any subscription hidden from ordinary callers.
    @Implementation(minSdk = 30)
    protected List<SubscriptionInfo> getCompleteActiveSubscriptionInfoList() {
        return getActiveSubscriptionInfoList();
    }

    static TelephonyManager activateSingle(Context context) {
        TelephonyManager base = context.getSystemService(TelephonyManager.class);
        TelephonyManager phone = Shadow.newInstance(TelephonyManager.class,
            new Class<?>[] {Context.class, int.class}, new Object[] {context, SUBSCRIPTION_ID});
        shadowOf(base).setAllCellInfo(List.of());
        shadowOf(base).setTelephonyManagerForSubscriptionId(SUBSCRIPTION_ID, phone);
        shadowOf(context.getSystemService(SubscriptionManager.class)).setActiveSubscriptionInfoList(List.of(
            SubscriptionInfoBuilder.newBuilder().setId(SUBSCRIPTION_ID).setSimSlotIndex(0).buildSubscriptionInfo()));
        return phone;
    }

    static TelephonyCallback.CellInfoListener listener(TelephonyManager phone) {
        Object callback = shadowOf(phone).getLastTelephonyCallback();
        assertNotNull("The active subscription must register its own cell callback", callback);
        return (TelephonyCallback.CellInfoListener) callback;
    }
}
