package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.IBinder;
import android.os.Bundle;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.IpcReceivers;
import java.lang.reflect.Field;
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

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
public class RadioDelivery098Test {
    private EnvironmentProvider provider;
    private ResultReceiver reply;
    private int changes;
    private Bundle hint;
    private Bundle subscription;
    @Before public void setup() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200));
        Context context = RuntimeEnvironment.getApplication();
        PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET; info.applicationInfo.uid = 1027;
        shadowOf(context.getPackageManager()).installPackage(info); ShadowBinder.setCallingUid(1027);
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        subscribe("initial");
        provider.call("request", null, new Bundle());
        var broadcasts = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        reply = broadcasts.get(broadcasts.size() - 1).getParcelableExtra("reply", ResultReceiver.class);
        assertNotNull(reply);
    }
    private Bundle subscribe(String token) {
        Bundle request = new Bundle(); request.putString("subscription", token);
        request.putParcelable("reply", IpcReceivers.transport(new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) { changes++; hint = data; }
        }));
        subscription = request;
        Bundle accepted = provider.call("radioSubscribe", null, request);
        assertTrue(accepted.getBoolean("subscribed")); return accepted;
    }
    private Bundle unsubscribe(String token) {
        Bundle request = new Bundle(); request.putString("subscription", token);
        return provider.call("radioUnsubscribe", null, request);
    }
    private Bundle packet(int level, long at, boolean pending) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle();
        signals.putInt("w:real", level); times.putLong("w:real", at);
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
        packet.putLong("at", at); packet.putBoolean("radioInProgress", pending); return packet;
    }
    private void send(Bundle packet) { reply.send(0, packet); shadowOf(Looper.getMainLooper()).idle(); }
    @Test public void changedNullValuedDetailKeyStillNotifiesOnce() {
        long now = SystemClock.elapsedRealtime();
        Bundle sample = packet(-55, now, false), first = new Bundle(), second = new Bundle();
        first.putString("previous", null); second.putString("current", null);
        sample.putBundle("signalDetails", first);
        send(sample);
        Bundle next = new Bundle(sample);
        next.putBundle("signalDetails", second);
        send(next); send(next);
        assertEquals(2, changes);
    }
    @Test public void repeatedRenewalKeepsListenerAndInvalidReplacementLeavesItWorking() throws Exception {
        Field field = EnvironmentProvider.class.getDeclaredField("radioSubscriber"); field.setAccessible(true);
        Object original = field.get(provider);
        for (int i = 0; i < 20; i++) {
            assertTrue(provider.call("radioSubscribe", null, subscription).getBoolean("subscribed"));
            assertSame(original, field.get(provider));
        }
        Bundle invalid = new Bundle(); invalid.putString("subscription", "unavailable");
        invalid.putParcelable("reply", new ResultReceiver(null) {
            @Override public void writeToParcel(android.os.Parcel target, int flags) { target.writeStrongBinder(null); }
        });
        assertFalse(provider.call("radioSubscribe", null, invalid).getBoolean("subscribed"));
        assertSame(original, field.get(provider));
        send(packet(-55, SystemClock.elapsedRealtime(), false));
        assertEquals(1, changes); assertEquals("initial", hint.getString("subscription"));
        subscribe("initial"); assertNotSame(original, field.get(provider));
    }
    @Test public void changesInRadioAvailabilityNotifyOnceWithoutNewMeasurements() {
        Bundle data = packet(-55, SystemClock.elapsedRealtime(), false);
        send(data);
        for (String key : java.util.List.of("wifiEnabled", "bluetoothEnabled", "locationEnabled")) {
            for (boolean enabled : new boolean[]{true, false}) {
                int before = changes;
                data.putBoolean(key, enabled); send(data.deepCopy()); send(data.deepCopy());
                assertEquals(key, before + 1, changes);
            }
        }
    }
    @Test public void onlyMeasurementsAndAcquisitionChangesNotifyConsumers() {
        Bundle acknowledgement = new Bundle(); acknowledgement.putBoolean("collectorConnected", true); send(acknowledgement);
        assertEquals(0, changes);
        long at = SystemClock.elapsedRealtime(); Bundle first = packet(-55, at, true); send(first); assertEquals(1, changes);
        assertEquals(java.util.Set.of("subscription"), hint.keySet()); assertEquals("initial", hint.getString("subscription"));
        Bundle same = first.deepCopy(); same.putLong("activeRequests", 20); send(same); assertEquals(1, changes);
        Bundle complete = first.deepCopy(); complete.putBoolean("radioInProgress", false); send(complete); assertEquals(2, changes);
        assertFalse(provider.call("peek", null, null).getBoolean("radioInProgress"));
        send(packet(-60, at, false)); assertEquals(3, changes);
        Bundle coverage = packet(-60, at, false), completeScans = new Bundle(); completeScans.putLong("w:", at);
        coverage.putBundle("completeScans", completeScans); send(coverage); assertEquals(4, changes);
        send(coverage.deepCopy()); assertEquals(4, changes);
    }
    @Test public void completionNotificationCannotInsertLaterMeasurementsBeforeHci() {
        long before = SystemClock.elapsedRealtime(); send(packet(-55, before, true));
        long cutoff = SystemClock.elapsedRealtime(); ShadowSystemClock.advanceBy(Duration.ofMillis(100));
        long after = SystemClock.elapsedRealtime(); send(packet(-60, after, false));
        Bundle query = new Bundle(); query.putLong("cutoff", cutoff);
        Bundle frozen = provider.call("before", null, query);
        assertEquals(-55, frozen.getBundle("signals").getInt("w:real"));
        assertEquals(before, frozen.getBundle("signalTimes").getLong("w:real"));
        assertEquals(after, provider.call("peek", null, null).getBundle("signalTimes").getLong("w:real"));
    }
    @Test public void latePacketCannotRollBackLiveStateOrStrictHistory() {
        long start = SystemClock.elapsedRealtime();
        Bundle old = packet(-55, start, false); old.putString("wifiObservationState", "observed");
        ShadowSystemClock.advanceBy(Duration.ofMillis(2));
        long emptyAt = SystemClock.elapsedRealtime();
        Bundle empty = new Bundle(); empty.putLong("at", emptyAt);
        empty.putBundle("signals", new Bundle()); empty.putBundle("signalTimes", new Bundle());
        empty.putString("wifiObservationState", "empty"); send(empty);
        ShadowSystemClock.advanceBy(Duration.ofMillis(2)); send(old);
        assertEquals(1, changes);
        Bundle live = provider.call("peek", null, null);
        assertEquals(emptyAt, live.getLong("at")); assertEquals("empty", live.getString("wifiObservationState"));
        Bundle query = new Bundle(); query.putLong("cutoff", SystemClock.elapsedRealtime());
        assertTrue(provider.call("before", null, query).getBundle("signals").isEmpty());
        query.putLong("cutoff", start); assertFalse(provider.call("before", null, query).containsKey("at"));
    }

    @Test public void replacementHandshakeInvalidatesVisibleRowsExactlyOnce() {
        long now = SystemClock.elapsedRealtime();
        Bundle old = packet(-55, now, true); old.putString("collectorSession", "old"); send(old);
        assertEquals(1, changes);
        Bundle replacement = new Bundle(); replacement.putString("collectorSession", "new");
        replacement.putLong("collectorStartedAt", now);
        send(replacement); send(replacement); send(old);
        assertEquals(2, changes); assertNull(provider.call("peek", null, null).getBundle("signals"));
        Bundle fresh = packet(-60, now, false); fresh.putString("collectorSession", "new");
        send(fresh); assertEquals(3, changes);
    }
    @Test public void retiredRequestCannotNotifyOrRestoreClearedObservations() {
        provider.call("clear", null, null); send(packet(-55, SystemClock.elapsedRealtime(), false));
        assertEquals(0, changes); assertNull(provider.call("peek", null, null).getBundle("signals"));
        assertFalse(unsubscribe("initial").getBoolean("unsubscribed"));
    }
    @Test public void arbitraryApplicationsCannotSubscribeReplaceOrUnsubscribe() {
        for (int uid : new int[]{23456, android.os.Process.SYSTEM_UID, android.os.Process.myUid()}) {
            ShadowBinder.setCallingUid(uid);
            assertThrows(SecurityException.class, () -> provider.call("radioSubscribe", null, new Bundle()));
            assertThrows(SecurityException.class, () -> provider.call("radioUnsubscribe", null, new Bundle()));
        }
        ShadowBinder.setCallingUid(1027); send(packet(-55, SystemClock.elapsedRealtime(), true));
        assertEquals(1, changes); assertEquals("initial", hint.getString("subscription"));
    }
    @Test public void oldUnsubscribeCannotRemoveReplacementAndCurrentUnsubscribeStopsHints() {
        subscribe("replacement"); assertFalse(unsubscribe("initial").getBoolean("unsubscribed"));
        send(packet(-55, SystemClock.elapsedRealtime(), true)); assertEquals(1, changes);
        assertEquals("replacement", hint.getString("subscription"));
        assertTrue(unsubscribe("replacement").getBoolean("unsubscribed"));
        send(packet(-60, SystemClock.elapsedRealtime(), false)); assertEquals(1, changes);
    }
    @Test public void oldEndpointDeathCannotRemoveReplacementAndCurrentDeathStopsHints() throws Exception {
        Field field = EnvironmentProvider.class.getDeclaredField("radioSubscriber"); field.setAccessible(true);
        Object original = field.get(provider); Field death = original.getClass().getDeclaredField("death"); death.setAccessible(true);
        IBinder.DeathRecipient oldDeath = (IBinder.DeathRecipient)death.get(original);
        subscribe("replacement"); oldDeath.binderDied();
        send(packet(-55, SystemClock.elapsedRealtime(), true)); assertEquals(1, changes);
        ((IBinder.DeathRecipient)death.get(field.get(provider))).binderDied();
        send(packet(-60, SystemClock.elapsedRealtime(), false)); assertEquals(1, changes);
        assertNull(field.get(provider));
    }
}
