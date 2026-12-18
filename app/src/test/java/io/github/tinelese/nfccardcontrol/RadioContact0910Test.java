package io.github.tinelese.nfccardcontrol;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.ContactEvidence;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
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
public class RadioContact0910Test {
    private static final long HCI = 100000;
    private static final String WIFI = "w:32:84:6A:91:0F:C2", BLE = "b:12:34:56:78:90:AC";
    private static Bundle packet(long at, Map<String,Long> observations) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle();
        Bundle sampled = new Bundle(), details = new Bundle(), aliases = new Bundle();
        observations.forEach((key, seen) -> {
            String id = "collector:" + key + ":" + seen;
            signals.putInt(key, -55); times.putLong(key, seen); ids.putString(key, id); sampled.putBoolean(key, true);
            Bundle row = RawEnvironmentDetails.create(seen, id);
            RawEnvironmentDetails.put(row, "source", "scan"); details.putBundle(key, row);
            if (key.startsWith("w:")) aliases.putString(key, "NorthGate-WiFi");
        });
        packet.putLong("at", at); packet.putString("source", "system");
        packet.putString("collectorSession", "collector-a"); packet.putBoolean("collectorConnected", true);
        packet.putLong("collectorStartedAt", at - 10000);
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
        packet.putBundle("signalMeasurements", ids); packet.putBundle("sampledSignals", sampled);
        packet.putBundle("signalDetails", details); packet.putBundle("wifiAliases", aliases);
        return packet;
    }
    @Test public void oneReadSeparatesHciFromLaterInContactMeasurementsAndKeepsBothClocks() {
        RadioSnapshotHistory h = new RadioSnapshotHistory();
        h.add(packet(HCI - 20, Map.of(WIFI, HCI - 20)), HCI - 10);
        h.add(packet(HCI + 900, Map.of(WIFI, HCI + 300, BLE, HCI + 800)), HCI + 1000);
        Bundle both = h.contactWindow(HCI - 100, HCI, HCI + 500, HCI + 3000);
        assertTrue(both.getBoolean("contactProjection"));
        assertEquals(Set.of(WIFI), both.getBundle("signals").keySet());
        assertEquals(HCI + 300, both.getBundle("signalTimes").getLong(WIFI));
        assertEquals(HCI + 1000, both.getBundle("signalReceivedTimes").getLong(WIFI));
        assertEquals(HCI + 900, both.getLong("at"));
        assertEquals(HCI - 20, both.getBundle("preHci").getBundle("signalTimes").getLong(WIFI));
        assertEquals(HCI, both.getBundle("preHci").getLong("causalCutoff"));
        assertEquals(HCI + 500, both.getLong("contactThrough"));
        assertEquals(HCI + 3000, both.getLong("contactReadAt"));
    }
    @Test public void clearAndStageStartBeforeNewCollectorCannotSupplyContactEvidence() {
        RadioSnapshotHistory h = new RadioSnapshotHistory();
        h.clear(HCI - 50); h.add(packet(HCI + 500, Map.of(WIFI, HCI + 200)), HCI + 500);
        assertTrue(h.contactWindow(HCI - 100, HCI, HCI + 400, HCI + 1000).isEmpty());
        assertFalse(h.contactWindow(HCI - 20, HCI, HCI + 400, HCI + 1000).isEmpty());
        h.clear(HCI + 100);
        assertTrue(h.contactWindow(HCI - 20, HCI, HCI + 400, HCI + 1000).isEmpty());
    }
    @Test public void futureWindowsUnboundedDurationAndExpiredReadAreRejected() {
        RadioSnapshotHistory h = new RadioSnapshotHistory();
        h.add(packet(HCI + 100, Map.of(WIFI, HCI + 50)), HCI + 100);
        assertTrue(h.contactWindow(HCI + 1, HCI, HCI + 500, HCI + 1000).isEmpty());
        assertTrue(h.contactWindow(HCI - 1, HCI, HCI, HCI + 1000).isEmpty());
        assertTrue(h.contactWindow(HCI - 1, HCI, HCI + 1001, HCI + 1000).isEmpty());
        assertTrue(h.contactWindow(HCI - 1, HCI, HCI + 2501, HCI + 3000).isEmpty());
        assertTrue(h.contactWindow(HCI - 1, HCI, HCI + 500, HCI + ContactEvidence.MAX_READ_MS + 1).isEmpty());
    }
    @Test public void lateSnapshotsCannotResurrectMembersRemovedDuringContact() {
        RadioSnapshotHistory h = new RadioSnapshotHistory();
        h.add(packet(HCI + 100, Map.of(WIFI, HCI + 50)), HCI + 100);
        Bundle empty = packet(HCI + 200, Map.of()), complete = new Bundle();
        complete.putLong("w:", HCI + 200); empty.putBundle("completeScans", complete);
        h.add(empty, HCI + 210);
        h.add(packet(HCI + 600, Map.of(WIFI, HCI + 50)), HCI + 610);
        Bundle result = h.contactWindow(HCI - 100, HCI, HCI + 500, HCI + 3000);
        assertTrue(result.getBundle("signals").isEmpty());
        assertFalse(result.containsKey("completeScans")); assertFalse(result.containsKey("location"));
    }
    @Test public void resendingMeasurementPreservesFirstDeliveryAndReturnedDataIsOwned() {
        RadioSnapshotHistory h = new RadioSnapshotHistory();
        h.add(packet(HCI + 100, Map.of(WIFI, HCI + 50)), HCI + 100);
        h.add(packet(HCI + 300, Map.of(WIFI, HCI + 50, BLE, HCI + 250)), HCI + 300);
        Bundle first = h.contactWindow(HCI - 100, HCI, HCI + 500, HCI + 3000);
        assertEquals(HCI + 100, first.getBundle("signalReceivedTimes").getLong(WIFI));
        first.getBundle("signalDetails").clear(); first.getBundle("preHci").clear();
        Bundle again = h.contactWindow(HCI - 100, HCI, HCI + 500, HCI + 3000);
        assertNotNull(again.getBundle("signalDetails").getBundle(WIFI));
        assertTrue(again.getBundle("preHci").getBoolean("causalProjection"));
    }
    @Test public void actualProviderUsesTheSamePermissionBoundaryAndKeepsCollectionDiagnostics() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200));
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET;
        info.applicationInfo.uid = 1027;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        ShadowBinder.setCallingUid(1027);
        EnvironmentProvider provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        provider.call("request", null, new Bundle());
        var sent = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        ResultReceiver reply = sent.get(sent.size() - 1).getParcelableExtra("reply", ResultReceiver.class);
        long hci = SystemClock.elapsedRealtime();
        reply.send(0, packet(hci, Map.of())); shadowOf(Looper.getMainLooper()).idle();
        ShadowSystemClock.advanceBy(Duration.ofMillis(700));
        Bundle fresh = packet(SystemClock.elapsedRealtime(), Map.of(WIFI, hci + 200, BLE, hci + 600));
        fresh.putLong("activeRequestedAt", hci - 50); fresh.putLong("bleStartedAt", hci + 10);
        reply.send(0, fresh); shadowOf(Looper.getMainLooper()).idle();
        Bundle query = new Bundle(); query.putLong("from", hci - 100); query.putLong("hci", hci); query.putLong("through", hci + 500);
        Bundle result = provider.call("contactWindow", null, query);
        assertTrue(result.getBoolean("contactProjection")); assertEquals(Set.of(WIFI), result.getBundle("signals").keySet());
        assertEquals(hci + 10, provider.call("peek", null, null).getLong("bleStartedAt"));
        Bundle invalid = new Bundle(query); invalid.putString("through", "500");
        assertTrue(provider.call("contactWindow", null, invalid).isEmpty());
        ShadowBinder.setCallingUid(12345);
        assertThrows(SecurityException.class, () -> provider.call("contactWindow", null, query));
    }
}
