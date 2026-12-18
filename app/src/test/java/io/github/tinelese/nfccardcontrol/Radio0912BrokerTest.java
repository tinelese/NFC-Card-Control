package io.github.tinelese.nfccardcontrol;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
public class Radio0912BrokerTest {
    private static final String BEFORE = "w:12:34:56:78:90:AB", DURING = "w:12:34:56:78:90:AC", LATE = "w:12:34:56:78:90:AD";
    private EnvironmentProvider provider;
    @Before public void setup() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET;
        info.applicationInfo.uid = 1027;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        ShadowBinder.setCallingUid(1027);
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
    }
    private Intent lastBroadcast() {
        var sent = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents(); return sent.get(sent.size() - 1);
    }
    private void enabled(boolean enabled) {
        Bundle input = new Bundle(); input.putBoolean("enabled", enabled); provider.call("readerConfigWrite", null, input);
    }
    private static Bundle packet(long at, Map<String,Long> rows) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle(), sampled = new Bundle(), details = new Bundle();
        rows.forEach((key, measured) -> {
            String id = "collector:wifi:" + measured * 1000;
            signals.putInt(key, -55); times.putLong(key, measured); ids.putString(key, id); sampled.putBoolean(key, true);
            details.putBundle(key, RawEnvironmentDetails.create(measured, id));
        });
        packet.putString("source", "system"); packet.putString("collectorSession", "radio-0912");
        packet.putBoolean("collectorConnected", true); packet.putLong("collectorStartedAt", at - 10000); packet.putLong("at", at);
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times); packet.putBundle("signalMeasurements", ids);
        packet.putBundle("sampledSignals", sampled); packet.putBundle("signalDetails", details); return packet;
    }
    @Test public void preparationPermissionComesFromSmartSwitchAndCannotBeRequestedThroughExtras() {
        Bundle forged = new Bundle(); forged.putBoolean("wifiPrewarmAllowed", true);
        provider.call("request", null, forged);
        assertFalse("Permission must be explicitly derived from the smart switch", lastBroadcast().getBooleanExtra("wifiPrewarmAllowed", true));
        assertTrue(lastBroadcast().getLongExtra("wifiPrewarmRevision", -1) >= 0);
        ShadowBinder.setCallingUid(12345);
        assertThrows(SecurityException.class, () -> provider.call("request", null, forged));
        assertThrows(SecurityException.class, () -> provider.call("readerConfigWrite", null, forged));
    }
    @Test public void disablingSendsNewerRevocationBeforeWalletClearAndSubsequentRequestsStayPassive() {
        enabled(true); provider.call("request", null, new Bundle());
        Intent request = lastBroadcast(); assertTrue(request.getBooleanExtra("wifiPrewarmAllowed", false));
        long permitted = request.getLongExtra("wifiPrewarmRevision", -1);
        enabled(false); Intent revoked = lastBroadcast();
        assertEquals(EnvironmentProvider.REQUEST, revoked.getAction()); assertTrue(revoked.getBooleanExtra("prewarmConfig", false));
        assertFalse(revoked.getBooleanExtra("wifiPrewarmAllowed", true));
        assertTrue(revoked.getLongExtra("wifiPrewarmRevision", -1) > permitted);
        assertFalse(revoked.hasExtra("reply"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); provider.call("request", null, new Bundle());
        assertFalse(lastBroadcast().getBooleanExtra("wifiPrewarmAllowed", true));
    }
    @Test public void diagnosticsSurviveBrokerHandshakeWithoutChangingTheNativeMeasurement() {
        enabled(true); provider.call("request", null, new Bundle());
        ResultReceiver reply = lastBroadcast().getParcelableExtra("reply", ResultReceiver.class);
        long now = SystemClock.elapsedRealtime(); Bundle data = packet(now, Map.of(BEFORE, now - 200));
        data.putLong("wifiRequestedAt", now - 1000); data.putLong("wifiBroadcastAt", now - 10); data.putLong("wifiReadAt", now);
        data.putLong("wifiNativeNewestAt", now - 200); data.putString("wifiRequestReason", "prewarm:screen-on");
        data.putBoolean("wifiResultsUpdated", false); data.putLong("wifiPrewarms", 1);
        reply.send(0, data); shadowOf(Looper.getMainLooper()).idle();
        Bundle result = provider.call("peek", null, null);
        assertEquals(now - 1000, result.getLong("wifiRequestedAt")); assertEquals(now - 10, result.getLong("wifiBroadcastAt"));
        assertEquals(now, result.getLong("wifiReadAt")); assertEquals(now - 200, result.getLong("wifiNativeNewestAt"));
        assertEquals(now - 200, result.getBundle("signalTimes").getLong(BEFORE));
        assertFalse(result.getBoolean("wifiResultsUpdated")); assertEquals("prewarm:screen-on", result.getString("wifiRequestReason"));
    }
    @Test public void enablingReachesExistingCollectorEvenWhenDataRequestWasMerged() {
        provider.call("request", null, new Bundle());
        Intent first = lastBroadcast(); assertFalse(first.getBooleanExtra("wifiPrewarmAllowed", false));
        enabled(true); Intent config = lastBroadcast();
        assertTrue("Enable must reach the existing collector even when the data request is merged", config.getBooleanExtra("prewarmConfig", false));
        assertTrue(config.getBooleanExtra("wifiPrewarmAllowed", false));
        assertTrue(config.getLongExtra("wifiPrewarmRevision", -1) > first.getLongExtra("wifiPrewarmRevision", -1));
        assertFalse(config.hasExtra("reply"));
        provider.call("request", null, new Bundle()); assertSame(config, lastBroadcast());
        enabled(true); assertSame("Unchanged settings must not create background radio work", config, lastBroadcast());
    }
    @Test public void delayedResultUsesNativeCutoffsForPreHciAndThe131msContactTail() {
        long hci = 100000; RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(hci - 200, Map.of()), hci - 100);
        Bundle delivered = packet(hci + 1800, Map.of(BEFORE, hci - 50, DURING, hci + 80, LATE, hci + 200));
        delivered.putLong("wifiRequestedAt", hci - 574); delivered.putLong("wifiBroadcastAt", hci + 1700);
        delivered.putLong("wifiReadAt", hci + 1800); delivered.putLong("wifiNativeNewestAt", hci + 200);
        delivered.putBoolean("wifiResultsUpdated", true); delivered.putString("wifiRequestReason", "active");
        history.add(delivered, hci + 1900);
        Bundle before = history.causalBefore(hci, hci + 2000);
        assertEquals(Set.of(BEFORE), before.getBundle("signals").keySet());
        assertEquals(hci - 50, before.getBundle("signalTimes").getLong(BEFORE));
        assertEquals(hci + 1900, before.getBundle("signalReceivedTimes").getLong(BEFORE));
        Bundle contact = history.contactWindow(hci - 1000, hci, hci + 131, hci + 2000);
        assertEquals(Set.of(DURING), contact.getBundle("signals").keySet());
        assertEquals(hci + 80, contact.getBundle("signalTimes").getLong(DURING));
        assertEquals(hci + 1700, contact.getLong("wifiBroadcastAt"));
        assertEquals(hci + 1800, contact.getLong("wifiReadAt")); assertEquals("active", contact.getString("wifiRequestReason"));
        assertFalse(contact.getBundle("signals").containsKey(LATE));
        assertEquals(Set.of(BEFORE), contact.getBundle("preHci").getBundle("signals").keySet());
    }
    @Test public void acceptedRequestAndBroadcastBeforeHciCannotBackdateAPMeasuredAfterDeparture() {
        long hci = 100000; RadioSnapshotHistory history = new RadioSnapshotHistory();
        Bundle packet = packet(hci + 1000, Map.of(LATE, hci + 200));
        packet.putLong("wifiRequestedAt", hci - 574); packet.putLong("wifiBroadcastAt", hci - 10);
        packet.putBoolean("wifiResultsUpdated", true); packet.putLong("wifiReadAt", hci + 1000);
        history.add(packet, hci + 1100);
        assertTrue(history.causalBefore(hci, hci + 2000).getBundle("signals").isEmpty());
        assertTrue(history.contactWindow(hci - 100, hci, hci + 131, hci + 2000).getBundle("signals").isEmpty());
        history.clear(hci + 1200);
        assertTrue(history.causalBefore(hci, hci + 2000).isEmpty());
    }
}
