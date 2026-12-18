package io.github.tinelese.nfccardcontrol;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.location.Location;
import android.os.Bundle;
import android.os.Looper;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import java.time.Duration;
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

/** Real Provider replies plus bounded history storage, without a radio, Activity or device. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
public class RadioSnapshotHistory097Test {
    private static final String WIFI = "w:12:34:56:78:90:AB";
    private static final long BASE = 100000;
    private EnvironmentProvider provider;

    @Before public void setup() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200));
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET;
        info.applicationInfo.uid = 1027;
        shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        ShadowBinder.setCallingUid(1027);
    }
    private ResultReceiver request() {
        provider.call("request", null, new Bundle());
        var sent = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        return sent.get(sent.size() - 1).getParcelableExtra("reply", ResultReceiver.class);
    }
    private void deliver(ResultReceiver reply, Bundle value) {
        reply.send(0, value); shadowOf(Looper.getMainLooper()).idle();
    }
    private Bundle before(long cutoff) {
        Bundle query = new Bundle(); query.putLong("cutoff", cutoff);
        return provider.call("before", null, query);
    }
    private static Bundle packet(long at, String measurement) {
        Bundle value = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle();
        signals.putInt(WIFI, -55); times.putLong(WIFI, at); ids.putString(WIFI, measurement);
        value.putLong("at", at); value.putLong("capturedAt", at); value.putBoolean("collectorConnected", true);
        value.putString("source", "system"); value.putBundle("signals", signals);
        value.putBundle("signalTimes", times); value.putBundle("signalMeasurements", ids);
        Bundle row = RawEnvironmentDetails.create(at, measurement), details = new Bundle();
        RawEnvironmentDetails.put(row, "bssid", WIFI.substring(2));
        RawEnvironmentDetails.put(row, "ssid", "Original network");
        details.putBundle(WIFI, row); value.putBundle("signalDetails", details);
        return value;
    }
    private static String measurement(Bundle packet) {
        return packet.getBundle("signalMeasurements").getString(WIFI);
    }

    @Test public void countPressureKeepsNewerEmptySnapshotWhenOldObservationsArriveLast() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(RadioSnapshotHistory.MAX_BYTES, 2);
        Bundle empty = packet(BASE + 9, "empty");
        for (String field : new String[]{"signals", "signalTimes", "signalMeasurements", "signalDetails"})
            empty.putBundle(field, new Bundle());
        history.add(empty, BASE + 9);
        history.add(packet(BASE + 1, "first"), BASE + 10);
        history.add(packet(BASE + 2, "second"), BASE + 11);
        assertEquals(2, history.size());
        assertTrue(history.before(BASE + 11, BASE + 11).getBundle("signals").isEmpty());
        assertTrue(history.causalBefore(BASE + 11, BASE + 11).getBundle("signals").isEmpty());
        assertTrue(history.before(BASE + 8, BASE + 11).isEmpty());
        assertEquals("second", measurement(history.causalBefore(BASE + 8, BASE + 11)));
    }

    @Test public void threeSecondLateHciKeepsPreEventPacketAcrossFortyRealProviderReplies() {
        ResultReceiver reply = request(); long cutoff = SystemClock.elapsedRealtime();
        deliver(reply, packet(cutoff, "before-hci"));
        for (int i = 1; i <= 40; i++) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(75));
            deliver(reply, packet(SystemClock.elapsedRealtime(), "later-" + i));
        }
        Bundle frozen = before(cutoff);
        assertEquals("before-hci", measurement(frozen));
        assertEquals(cutoff, frozen.getLong("receivedAt"));
        assertEquals(cutoff, frozen.getBundle("signalTimes").getLong(WIFI));
        assertEquals("before-hci", frozen.getBundle("signalDetails").getBundle(WIFI).getString("measurementId"));
        assertEquals("later-40", measurement(provider.call("peek", null, null)));
    }
    @Test public void identicalResendsKeepFirstReceiptAndDoNotAllocateNewSnapshots() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); Bundle first = packet(BASE, "same");
        history.add(first, BASE); long initialBytes = history.retainedBytes();
        for (int i = 1; i <= 100; i++) {
            Bundle resend = first.deepCopy(); resend.putLong("receivedAt", BASE + i * 10L);
            history.add(resend, BASE + i * 10L);
        }
        assertEquals(1, history.size()); assertEquals(initialBytes, history.retainedBytes());
        Bundle saved = history.before(BASE, BASE + 1000);
        assertEquals(BASE, saved.getLong("receivedAt"));
        assertEquals(BASE, saved.getLong("at")); assertEquals("same", measurement(saved));
    }
    @Test public void renamedNullAndRemovedFieldsCannotSurviveIncrementalFreeze() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); Bundle first = packet(BASE, "same");
        Bundle added = new Bundle(); added.putString("old", null); added.putString("removed", "value");
        first.putBundle("extra", added); history.add(first, BASE);
        added.remove("old"); added.putString("new", null); history.add(first, BASE + 1);
        added.remove("removed"); history.add(first, BASE + 2);
        assertTrue(history.before(BASE, BASE + 2).getBundle("extra").containsKey("old"));
        Bundle renamed = history.before(BASE + 1, BASE + 2).getBundle("extra");
        assertFalse(renamed.containsKey("old")); assertTrue(renamed.containsKey("new"));
        assertEquals("value", renamed.getString("removed"));
        Bundle latest = history.before(BASE + 2, BASE + 2).getBundle("extra");
        assertEquals(1, latest.size()); assertTrue(latest.containsKey("new"));
    }
    @Test public void sameTimestampAndValuesWithNewMeasurementRemainDifferentSnapshots() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(BASE, "first-scan"), BASE);
        history.add(packet(BASE, "second-scan"), BASE + 1);
        assertEquals(2, history.size());
        assertEquals("first-scan", measurement(history.before(BASE, BASE + 1)));
        assertEquals("second-scan", measurement(history.before(BASE + 1, BASE + 1)));
    }
    @Test public void sameReceiptMillisecondUsesLastCompletePacketWithoutSplicingFields() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(BASE, "first"), BASE); history.add(packet(BASE, "second"), BASE);
        Bundle result = history.before(BASE, BASE);
        assertEquals(2, history.size()); assertEquals("second", measurement(result));
        assertEquals("second", result.getBundle("signalDetails").getBundle(WIFI).getString("measurementId"));
    }
    @Test public void changedRawFactsAndEnvelopeTimeAreNeverCollapsedIntoOldAcquisition() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); Bundle first = packet(BASE, "same");
        history.add(first, BASE);
        Bundle changed = first.deepCopy(); changed.getBundle("signalDetails").getBundle(WIFI).putString("ssid", "Changed name");
        history.add(changed, BASE + 1);
        Bundle later = changed.deepCopy(); later.putLong("at", BASE + 2); history.add(later, BASE + 2);
        assertEquals(3, history.size());
        assertEquals("Original network", history.before(BASE, BASE + 2).getBundle("signalDetails").getBundle(WIFI).getString("ssid"));
        assertEquals(BASE + 2, history.before(BASE + 2, BASE + 2).getLong("at"));
    }
    @Test public void receiptAfterCutoffCannotBeUsedEvenWithAnEarlierNativeTimestamp() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); history.add(packet(BASE, "late-delivery"), BASE + 1);
        assertTrue(history.before(BASE, BASE + 1).isEmpty());
        assertEquals("late-delivery", measurement(history.before(BASE + 1, BASE + 1)));
    }
    @Test public void delayedOlderCapturePreservesEmptyBaselineAndOriginalDeliveryTime() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Bundle empty = packet(BASE + 2, "off");
        for (String key : new String[]{"signals", "signalTimes", "signalMeasurements", "signalDetails"})
            empty.putBundle(key, new Bundle());
        history.add(empty, BASE + 2);
        history.add(packet(BASE, "late"), BASE + 4);
        Bundle beforeOff = history.causalBefore(BASE + 1, BASE + 4);
        assertEquals("late", measurement(beforeOff));
        assertEquals(BASE + 4, beforeOff.getBundle("signalReceivedTimes").getLong(WIFI));
        assertTrue(history.causalBefore(BASE + 3, BASE + 4).getBundle("signals").isEmpty());
        assertTrue(history.before(BASE + 4, BASE + 4 + RadioSnapshotHistory.WINDOW_MS).getBundle("signals").isEmpty());
    }
    @Test public void latestAuthoritativeEmptySnapshotDoesNotFallBackToOlderRadios() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); history.add(packet(BASE, "present"), BASE);
        Bundle empty = packet(BASE + 1, "off");
        for (String key : new String[]{"signals", "signalTimes", "signalMeasurements", "signalDetails"})
            empty.putBundle(key, new Bundle());
        empty.putBoolean("wifiEnabled", false); history.add(empty, BASE + 1);
        Bundle result = history.before(BASE + 1, BASE + 1);
        assertEquals(BASE + 1, result.getLong("at")); assertFalse(result.getBoolean("wifiEnabled"));
        assertTrue(result.getBundle("signals").isEmpty());
        assertTrue(result.getBundle("signalDetails").isEmpty());
    }
    @Test public void futureEnvelopeAndExpiredEnvelopeRemainIneligible() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); history.add(packet(BASE + 1, "future"), BASE);
        assertTrue(history.before(BASE, BASE).isEmpty());
        assertTrue(history.before(BASE + 10, BASE + 10).isEmpty()); history.clear();
        history.add(packet(BASE, "current"), BASE);
        assertTrue(history.before(BASE + 1, BASE).isEmpty());
        assertEquals("current", measurement(history.before(BASE, BASE)));
        history.clear();
        history.add(packet(BASE - 90001, "expired"), BASE);
        assertTrue(history.before(BASE, BASE).isEmpty());
    }
    @Test public void rollingWindowKeepsOnlyOnePreWindowBoundaryForQuietRadios() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet(BASE, "old"), BASE); history.add(packet(BASE + 100, "boundary"), BASE + 100);
        long window = RadioSnapshotHistory.WINDOW_MS;
        assertEquals("old", measurement(history.before(BASE, BASE + window - 1)));
        long latest = BASE + window + 200;
        history.add(packet(latest, "latest"), latest);
        assertEquals(2, history.size());
        assertEquals("boundary", measurement(history.before(BASE + 200, latest)));
        assertTrue(history.before(BASE, latest).isEmpty());
        assertEquals("latest", measurement(history.before(latest + window, latest + window)));
        assertEquals(1, history.size());
    }
    @Test public void snapshotCountHasAnIndependentHardLimitAndNeverFallsForward() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        for (int i = 0; i <= RadioSnapshotHistory.MAX_SNAPSHOTS; i++) history.add(packet(BASE + i, "scan-" + i), BASE + i);
        assertEquals(RadioSnapshotHistory.MAX_SNAPSHOTS, history.size());
        assertTrue(history.before(BASE, BASE + 64).isEmpty());
        assertEquals("scan-1", measurement(history.before(BASE + 1, BASE + 64)));
    }
    private static Bundle largePacket(long at, String changing) {
        Bundle packet = packet(at, changing);
        Bundle signals = packet.getBundle("signals"), times = packet.getBundle("signalTimes");
        Bundle ids = packet.getBundle("signalMeasurements"), details = packet.getBundle("signalDetails");
        for (int i = 0; i < 40; i++) {
            String key = (i < 31 ? "w:" : "b:") + String.format(java.util.Locale.ROOT, "12:34:56:78:91:%02X", i);
            signals.putInt(key, -60); times.putLong(key, BASE); ids.putString(key, "fixed-" + i);
            Bundle row = RawEnvironmentDetails.create(BASE, "fixed-" + i);
            RawEnvironmentDetails.put(row, "bssid", key.substring(2));
            RawEnvironmentDetails.put(row, "description", Character.toString((char)(0x4e00 + i)).repeat(1024));
            details.putBundle(key, row);
        }
        return packet;
    }
    @Test public void eightyKiBOfRawDetailsSurviveFiftyFourChangesWithinTheMemoryBudget() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); Bundle initial = largePacket(BASE, "initial");
        Parcel parcel = Parcel.obtain();
        try { parcel.writeBundle(initial); assertTrue(parcel.dataSize() >= 80 * 1024); }
        finally { parcel.recycle(); }
        history.add(initial, BASE); long independentBytes = history.retainedBytes();
        for (int i = 1; i <= 54; i++) history.add(largePacket(BASE + i * 70L, "scan-" + i), BASE + i * 70L);
        assertEquals(55, history.size());
        assertTrue(history.retainedBytes() <= RadioSnapshotHistory.MAX_BYTES);
        assertTrue("Unchanged full rows must share storage", history.retainedBytes() < independentBytes * 55 / 3);
        Bundle frozen = history.before(BASE, BASE + 3780);
        assertEquals("initial", measurement(frozen));
        assertEquals(41, frozen.getBundle("signalDetails").size());
        for (int i = 0; i < 40; i++) {
            String key = (i < 31 ? "w:" : "b:") + String.format(java.util.Locale.ROOT, "12:34:56:78:91:%02X", i);
            assertEquals(Character.toString((char)(0x4e00 + i)).repeat(1024),
                frozen.getBundle("signalDetails").getBundle(key).getString("description"));
        }
    }
    @Test public void budgetEvictionReleasesSharedStorageAndOversizeSnapshotDoesNotLeak() {
        RadioSnapshotHistory probe = new RadioSnapshotHistory(); probe.add(packet(BASE, "probe"), BASE);
        long budget = probe.retainedBytes() * 3;
        RadioSnapshotHistory history = new RadioSnapshotHistory(budget, 64);
        for (int i = 0; i < 100; i++) {
            Bundle value = packet(BASE + i, "unique-" + i);
            value.getBundle("signalDetails").getBundle(WIFI).putString("payload", ("unique-" + i).repeat(100));
            history.add(value, BASE + i); assertTrue(history.retainedBytes() <= budget);
        }
        assertTrue(history.size() > 0); assertTrue(history.size() < 64);
        assertTrue(history.before(BASE, BASE + 99).isEmpty());
        history.clear(); assertEquals(0, history.size()); assertEquals(0, history.retainedBytes());
        RadioSnapshotHistory tiny = new RadioSnapshotHistory(256, 64);
        tiny.add(largePacket(BASE, "too-large"), BASE);
        assertEquals(0, tiny.size()); assertEquals(0, tiny.retainedBytes()); assertTrue(tiny.before(BASE, BASE).isEmpty());
    }
    @Test public void inputAndReturnedBundleMutationCannotRewriteHistoryOrSharedRows() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); Bundle source = packet(BASE, "original");
        history.add(source, BASE);
        source.getBundle("signalDetails").getBundle(WIFI).putString("ssid", "mutated input");
        Bundle result = history.before(BASE, BASE);
        assertEquals("Original network", result.getBundle("signalDetails").getBundle(WIFI).getString("ssid"));
        result.getBundle("signals").putInt(WIFI, -10);
        result.getBundle("signalDetails").getBundle(WIFI).putString("ssid", "mutated result");
        assertEquals(-55, history.before(BASE, BASE).getBundle("signals").getInt(WIFI));
        assertEquals("Original network", history.before(BASE, BASE).getBundle("signalDetails").getBundle(WIFI).getString("ssid"));
    }
    @Test public void projectionKeepsOnlyWinningEnvelopeMetadataWithIndependentNestedValues() {
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        Bundle first = packet(BASE, "first");
        first.putString("earlyOnly", "old");
        history.add(first, BASE);
        Bundle next = packet(BASE + 1, "second");
        Bundle diagnostics = new Bundle();
        diagnostics.putIntArray("counters", new int[]{3, 7});
        next.putBundle("futureSchema", diagnostics);
        next.putString("unknownNull", null);
        next.putString("locationReceivedAt", "stale");
        history.add(next, BASE + 1);
        Bundle incomplete = new Bundle(next);
        incomplete.putLong("at", BASE + 2);
        incomplete.remove("signalMeasurements");
        incomplete.putString("futureSchema", "incomplete packet");
        history.add(incomplete, BASE + 2);
        Bundle projection = history.causalBefore(BASE + 2, BASE + 2);
        assertEquals("second", measurement(projection));
        assertFalse(projection.containsKey("earlyOnly"));
        assertFalse(projection.containsKey("locationReceivedAt"));
        assertTrue(projection.containsKey("unknownNull"));
        int[] counters = projection.getBundle("futureSchema").getIntArray("counters");
        assertArrayEquals(new int[]{3, 7}, counters);
        counters[0] = 99;
        diagnostics.getIntArray("counters")[1] = 0;
        assertArrayEquals(new int[]{3, 7}, history.causalBefore(BASE + 2, BASE + 2)
                .getBundle("futureSchema").getIntArray("counters"));
    }

    @Test public void nonScalarMetadataRemainsCompleteAndOwned() {
        RadioSnapshotHistory history = new RadioSnapshotHistory(); Bundle source = packet(BASE, "original");
        Location location = new Location("passive"); location.setLatitude(31.12345); location.setLongitude(121.54321);
        int[] values = {1, 2, 3}; source.putParcelable("location", location); source.putIntArray("array", values);
        source.putString("nullable", null); history.add(source, BASE);
        location.setLatitude(0); values[0] = 99;
        Bundle result = history.before(BASE, BASE);
        assertEquals(31.12345, result.getParcelable("location", Location.class).getLatitude(), 0);
        assertArrayEquals(new int[]{1, 2, 3}, result.getIntArray("array"));
        assertTrue(result.containsKey("nullable")); assertNull(result.get("nullable"));
    }
    @Test public void clearAndOldRequestCallbacksCannotReviveHistoryAcrossGenerations() {
        ResultReceiver old = request(); long at = SystemClock.elapsedRealtime(); deliver(old, packet(at, "old"));
        provider.call("clear", null, null); deliver(old, packet(at, "late-old")); assertTrue(before(at).isEmpty());
        ResultReceiver current = request(); deliver(current, packet(at, "current"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(1000)); ResultReceiver newer = request();
        long now = SystemClock.elapsedRealtime(); deliver(newer, packet(now, "newer")); deliver(current, packet(now, "obsolete"));
        assertEquals("newer", measurement(before(now))); assertEquals("current", measurement(before(at)));
        ShadowBinder.setCallingUid(23456);
        assertThrows(SecurityException.class, () -> before(now));
    }
    @Test public void malformedNewEndpointCannotDisplaceLiveRadioOrClaimItsGeneration() {
        ResultReceiver original = request(); long at = SystemClock.elapsedRealtime();
        deliver(original, packet(at, "first"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(1000));
        ResultReceiver next = request(); long now = SystemClock.elapsedRealtime();
        Bundle bad = packet(now + 10, "future"); bad.putString("collectorSession", "invalid-session");
        deliver(next, bad);
        assertEquals("first", measurement(provider.call("peek", null, null)));
        ShadowSystemClock.advanceBy(Duration.ofMillis(20));
        assertEquals("first", measurement(before(SystemClock.elapsedRealtime())));
        deliver(original, packet(now, "still-owned"));
        assertEquals("still-owned", measurement(provider.call("peek", null, null)));
        bad.putString("at", "0"); deliver(next, bad);
        assertEquals("still-owned", measurement(provider.call("peek", null, null)));
        bad.putLong("at", now); bad.putLong("collectorStartedAt", Long.MAX_VALUE); deliver(next, bad);
        assertEquals("still-owned", measurement(provider.call("peek", null, null)));
        assertEquals("still-owned", measurement(before(SystemClock.elapsedRealtime())));
        deliver(next, packet(SystemClock.elapsedRealtime(), "valid-replacement"));
        assertEquals("valid-replacement", measurement(provider.call("peek", null, null)));
    }
    @Test public void providerRecreationCannotInheritOldInstanceHistoryOrItsLateReply() {
        ResultReceiver old = request(); long at = SystemClock.elapsedRealtime(); deliver(old, packet(at, "old-instance"));
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        deliver(old, packet(at, "old-instance-late"));
        assertTrue(before(at).isEmpty());
    }
}
