package io.github.tinelese.nfccardcontrol;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import java.time.Duration;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real Provider ingress and history projections using already-filtered collector rows.
 * The seven scan rows do not exercise or simulate the collector's RSSI filtering. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class RadioCausal0930Test {
    private static final String SESSION = "collector-0930";
    private static final String CONNECTED = "w:12:34:56:78:90:A0";
    private static final String[] SCANS = {
        "w:12:34:56:78:90:A1", "w:12:34:56:78:90:A2", "w:12:34:56:78:90:A3",
        "w:12:34:56:78:90:A4", "w:12:34:56:78:90:A5", "w:12:34:56:78:90:A6",
        "w:12:34:56:78:90:A7"
    };
    private EnvironmentProvider provider;
    private ResultReceiver reply;
    private long requested, hci, through, received;

    @Before public void setup() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200));
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET;
        info.applicationInfo.uid = 1027;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        ShadowBinder.setCallingUid(1027);
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        provider.call("request", null, new Bundle());
        var broadcasts = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        reply = broadcasts.get(broadcasts.size() - 1).getParcelableExtra("reply", ResultReceiver.class);
        assertNotNull(reply);
        requested = SystemClock.elapsedRealtime();
        // Relative to tap #2: request 7378.924, HCI 7379.365, RF end 7379.402,
        // result read 7381.100. Provider receipt is observed here, not supplied in the packet.
        hci = requested + 441; through = requested + 478; received = requested + 2176;
        advanceTo(requested + 6);
        deliver(packet());
    }

    private static void advanceTo(long at) {
        long delay = at - SystemClock.elapsedRealtime();
        assertTrue("Test deliveries must stay chronological", delay >= 0);
        ShadowSystemClock.advanceBy(Duration.ofMillis(delay));
    }

    private static String scanIdentity(long observed) { return SESSION + ":wifi:" + observed * 1000; }

    private Bundle packet(long... scans) {
        long now = SystemClock.elapsedRealtime();
        Bundle packet = new Bundle();
        packet.putLong("at", now); packet.putLong("capturedAt", now);
        packet.putString("source", "system"); packet.putString("collectorSession", SESSION);
        packet.putLong("collectorStartedAt", requested - 1000);
        for (String name : new String[]{"signals", "signalTimes", "signalMeasurements", "sampledSignals",
                "signalDetails", "wifiAliases"}) packet.putBundle(name, new Bundle());
        putRow(packet, CONNECTED, -43, now, SESSION + ":connection:1", false);
        for (int i = 0; i < scans.length; i++)
            putRow(packet, SCANS[i], -60 - i, scans[i], scanIdentity(scans[i]), true);
        return packet;
    }

    private static void putRow(Bundle packet, String key, int level, long observed, String identity, boolean scanned) {
        packet.getBundle("signals").putInt(key, level);
        packet.getBundle("signalTimes").putLong(key, observed);
        packet.getBundle("signalMeasurements").putString(key, identity);
        packet.getBundle("sampledSignals").putBoolean(key, scanned);
        Bundle details = RawEnvironmentDetails.create(observed, identity);
        RawEnvironmentDetails.put(details, "source", scanned ? "scan" : "connection");
        RawEnvironmentDetails.put(details, "bssid", key.substring(2));
        packet.getBundle("signalDetails").putBundle(key, details);
        packet.getBundle("wifiAliases").putString(key, scanned ? "Nearby network" : "Connected network");
    }

    private void deliver(Bundle packet) {
        reply.send(0, packet);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private long[] scanTimes(long first) {
        return new long[]{first, through + 100, through + 300, through + 500,
            through + 700, through + 1000, requested + 1962};
    }

    private Bundle contact() {
        Bundle query = new Bundle(); query.putLong("from", requested - 28);
        query.putLong("hci", hci); query.putLong("through", through);
        Bundle result = provider.call("contactWindow", null, query);
        assertTrue(result.getBoolean("contactProjection"));
        assertEquals(through, result.getLong("contactThrough"));
        assertEquals(hci + 3000, result.getLong("contactReadAt"));
        return result;
    }

    private Bundle causal() {
        Bundle query = new Bundle(); query.putLong("cutoff", hci);
        Bundle result = provider.call("causalBefore", null, query);
        assertTrue(result.getBoolean("causalProjection"));
        assertEquals(hci, result.getLong("causalCutoff"));
        return result;
    }

    private static void assertRow(Bundle packet, String key, int level, long observed, long receipt,
            String identity, boolean scanned) {
        assertEquals(level, packet.getBundle("signals").getInt(key));
        assertEquals(observed, packet.getBundle("signalTimes").getLong(key));
        assertEquals(receipt, packet.getBundle("signalReceivedTimes").getLong(key));
        assertEquals(identity, packet.getBundle("signalMeasurements").getString(key));
        assertEquals(scanned, packet.getBundle("sampledSignals").getBoolean(key));
        Bundle details = packet.getBundle("signalDetails").getBundle(key);
        assertTrue(RawEnvironmentDetails.matches(details, observed, identity));
        assertEquals(scanned ? "scan" : "connection", details.getString("source"));
    }

    @Test public void latePreHciScanKeepsNativeIdentityAndActualProviderReceipt() {
        long early = requested + 177;
        advanceTo(received); deliver(packet(scanTimes(early)));
        assertEquals(8, provider.call("peek", null, null).getBundle("signals").size());
        advanceTo(hci + 3000);
        Bundle result = contact(), before = result.getBundle("preHci");
        assertEquals(Set.of(CONNECTED, SCANS[0]), before.getBundle("signals").keySet());
        assertTrue(result.getBundle("signals").isEmpty());
        assertRow(before, SCANS[0], -60, early, received, scanIdentity(early), true);
        assertRow(causal(), SCANS[0], -60, early, received, scanIdentity(early), true);
        assertEquals("Nearby network", before.getBundle("wifiAliases").getString(SCANS[0]));
    }

    @Test public void newerSameBssidMeasurementDoesNotEraseLateDeliveredPreHciScan() {
        long early = requested + 177, newer = requested + 1962;
        advanceTo(received); deliver(packet(scanTimes(early)));
        advanceTo(requested + 2400); deliver(packet(scanTimes(newer)));
        Bundle live = provider.call("peek", null, null);
        assertEquals(newer, live.getBundle("signalTimes").getLong(SCANS[0]));
        assertEquals(scanIdentity(newer), live.getBundle("signalMeasurements").getString(SCANS[0]));
        advanceTo(hci + 3000);
        Bundle result = contact(), before = result.getBundle("preHci");
        assertEquals(Set.of(CONNECTED, SCANS[0]), before.getBundle("signals").keySet());
        assertTrue(result.getBundle("signals").isEmpty());
        assertRow(before, SCANS[0], -60, early, received, scanIdentity(early), true);
        assertRow(causal(), SCANS[0], -60, early, received, scanIdentity(early), true);
    }

    @Test public void sevenScansAfterReliableEndLeaveOnlyOriginalConnectedContext() {
        advanceTo(received); deliver(packet(scanTimes(through + 1)));
        assertEquals(8, provider.call("peek", null, null).getBundle("signals").size());
        advanceTo(hci + 3000);
        Bundle result = contact(), before = result.getBundle("preHci");
        assertEquals(Set.of(CONNECTED), before.getBundle("signals").keySet());
        assertTrue(result.getBundle("signals").isEmpty());
        assertTrue(result.getBundle("signalReceivedTimes").isEmpty());
        assertEquals(Set.of(CONNECTED), causal().getBundle("signals").keySet());
        assertRow(before, CONNECTED, -43, requested + 6, requested + 6, SESSION + ":connection:1", false);
    }
}
