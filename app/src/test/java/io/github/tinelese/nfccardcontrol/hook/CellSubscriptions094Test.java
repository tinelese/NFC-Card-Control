package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.ClassName;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.CellIdentityLteBuilder;
import org.robolectric.shadows.CellInfoLteBuilder;
import org.robolectric.shadows.CellSignalStrengthLteBuilder;
import org.robolectric.shadows.ShadowSubscriptionManager;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowTelephonyManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Actual SystemEnvironment entry points with separate radios and a complete (possibly hidden) list. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = { CellSubscriptions094Test.Radios.class, CellSubscriptions094Test.Subscriptions.class })
public class CellSubscriptions094Test {
    private static final List<Registration> registrations = new ArrayList<>();
    private static final List<Request> requests = new ArrayList<>();
    private static List<CellInfo> global = List.of();
    private static boolean globalFailure;
    private static int globalReads;

    private static final class Registration {
        final Radios phone; final int subId; final Executor executor; final TelephonyCallback.CellInfoListener callback;
        boolean removed;
        Registration(Radios phone, int subId, Executor executor, Object callback) {
            this.phone = phone; this.subId = subId; this.executor = executor;
            this.callback = (TelephonyCallback.CellInfoListener) callback;
        }
        void deliver(List<CellInfo> cells) { executor.execute(() -> callback.onCellInfoChanged(cells)); }
    }
    private record Request(int subId, Executor executor, TelephonyManager.CellInfoCallback callback) {
        void deliver(List<CellInfo> cells) { executor.execute(() -> callback.onCellInfo(cells)); }
        void error() { executor.execute(() -> callback.onError(1, null)); }
    }
    @Implements(TelephonyManager.class)
    public static class Radios extends ShadowTelephonyManager {
        private Integer boundSub;
        private boolean registrationFailure;
        private boolean requestFailure;
        private int registrationAttempts;
        private int resolved() { return boundSub == null ? SubscriptionManager.getDefaultSubscriptionId() : boundSub; }
        @Override @Implementation protected List<CellInfo> getAllCellInfo() {
            globalReads++;
            if (globalFailure) throw new SecurityException("test cache failure");
            return global;
        }
        @Override @Implementation(minSdk = 31)
        public void registerTelephonyCallback(Executor executor, @ClassName("android.telephony.TelephonyCallback") Object callback) {
            registrationAttempts++;
            if (registrationFailure) throw new SecurityException("test registration failure");
            registrations.add(new Registration(this, resolved(), executor, callback));
        }
        @Override @Implementation(minSdk = 31)
        public void unregisterTelephonyCallback(@ClassName("android.telephony.TelephonyCallback") Object callback) {
            for (Registration row : registrations) if (row.phone == this && row.callback == callback) row.removed = true;
        }
        @Override @Implementation(minSdk = 29)
        protected void requestCellInfoUpdate(Executor executor,
                @ClassName("android.telephony.TelephonyManager$CellInfoCallback") Object callback) {
            if (requestFailure) throw new IllegalStateException("test request failure");
            requests.add(new Request(resolved(), executor, (TelephonyManager.CellInfoCallback) callback));
        }
    }
    @Implements(SubscriptionManager.class)
    public static class Subscriptions extends ShadowSubscriptionManager {
        private List<SubscriptionInfo> complete = List.of();
        private List<SubscriptionInfo> visible = List.of();
        private boolean failure;
        private int completeReads;
        private final List<SubscriptionManager.OnSubscriptionsChangedListener> listeners = new ArrayList<>();
        @Implementation(minSdk = 30) protected List<SubscriptionInfo> getCompleteActiveSubscriptionInfoList() {
            completeReads++;
            if (failure) throw new SecurityException("test list failure");
            return complete;
        }
        @Override @Implementation protected List<SubscriptionInfo> getActiveSubscriptionInfoList() { return visible; }
        @Override @Implementation(minSdk = 30)
        protected void addOnSubscriptionsChangedListener(Executor executor, SubscriptionManager.OnSubscriptionsChangedListener listener) {
            listeners.add(listener); super.addOnSubscriptionsChangedListener(executor, listener);
        }
        @Override @Implementation
        protected void removeOnSubscriptionsChangedListener(SubscriptionManager.OnSubscriptionsChangedListener listener) {
            listeners.remove(listener); super.removeOnSubscriptionsChangedListener(listener);
        }
        void publish(List<SubscriptionInfo> complete) {
            this.complete = complete;
            // The visible list deliberately omits the second active subscription.
            visible = complete == null || complete.isEmpty() ? List.of() : List.of(complete.get(0));
            super.setActiveSubscriptionInfoList(visible);
        }
    }

    private SystemEnvironment collector;
    private Radios rootPhone, phone1, phone2;
    private Subscriptions subscriptions;
    private int deliveries;
    private static SubscriptionInfo sim(int id, int slot) {
        return ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder().setId(id).setSimSlotIndex(slot)
            .setIsOpportunistic(id == 2).buildSubscriptionInfo();
    }
    private static CellInfo cell(long at, int id, int level) {
        return CellInfoLteBuilder.newBuilder().setTimeStampNanos(at * 1000000).setRegistered(true)
            .setCellIdentity(CellIdentityLteBuilder.newBuilder().setMcc("460").setMnc("00").setTac(1).setCi(id).build())
            .setCellSignalStrength(CellSignalStrengthLteBuilder.newBuilder().setRsrp(level).build()).build();
    }
    private static String key(int id) { return "t:lte:460:00:1:" + id; }
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private void invoke(String name) throws Exception {
        Method method = SystemEnvironment.class.getDeclaredMethod(name); method.setAccessible(true); method.invoke(collector);
    }
    private void idle() throws Exception { shadowOf(((Handler) get("handler")).getLooper()).idle(); }
    private Bundle packet() throws Exception { return (Bundle) get("packet"); }
    private void collect() throws Exception {
        set("lastRequest", -1L);
        Method method = SystemEnvironment.class.getDeclaredMethod("collect", boolean.class);
        method.setAccessible(true); method.invoke(collector, false); idle();
    }
    private void monitor() throws Exception { invoke("monitorCells"); idle(); }
    private void emit(int subId, List<CellInfo> cells) throws Exception {
        for (Registration row : List.copyOf(registrations)) if (!row.removed && row.subId == subId) row.deliver(cells);
        idle();
    }
    private Registration registration(int subId) {
        return registrations.stream().filter(row -> row.subId == subId && !row.removed).findFirst().orElseThrow();
    }
    private void expect(int id, long at, int level) throws Exception {
        Bundle current = packet(); assertEquals(level, current.getBundle("signals").getInt(key(id)));
        assertEquals(at, current.getBundle("signalTimes").getLong(key(id)));
        Bundle detail = current.getBundle("signalDetails").getBundle(key(id)); assertNotNull(detail);
        assertEquals(at, detail.getLong("sampledElapsed"));
        assertEquals(current.getBundle("signalMeasurements").getString(key(id)), detail.getString("measurementId"));
    }
    private void absent(int id) throws Exception {
        for (String field : List.of("signals", "signalTimes", "signalDetails", "signalMeasurements"))
            assertFalse(field, packet().getBundle(field).containsKey(key(id)));
    }
    private Radios bound(int id) {
        TelephonyManager phone = Shadow.newInstanceOf(TelephonyManager.class);
        Radios radio = Shadow.extract(phone); radio.boundSub = id;
        rootPhone.setTelephonyManagerForSubscriptionId(id, phone); return radio;
    }
    @Before public void setup() throws Exception {
        registrations.clear(); requests.clear(); global = List.of(); globalFailure = false; globalReads = 0;
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        ShadowSubscriptionManager.setDefaultSubscriptionId(1);
        Context context = RuntimeEnvironment.getApplication();
        rootPhone = Shadow.extract(context.getSystemService(TelephonyManager.class));
        phone1 = bound(1); phone2 = bound(2);
        subscriptions = Shadow.extract(context.getSystemService(SubscriptionManager.class));
        subscriptions.publish(List.of(sim(1, 0), sim(2, 1)));
        collector = new SystemEnvironment(context);
        shadowOf(((Handler) get("handler")).getLooper()).pause();
        set("reply", new ResultReceiver(null) { @Override protected void onReceiveResult(int code, Bundle data) { deliveries++; } });
    }
    @After public void cleanup() { if (collector != null) assertTrue(collector.retire()); }

    /** Negative control: 0.9.3 registers only default SIM1 and cannot produce SIM2's row here. */
    @Test public void twoRealSubscriptionCallbacksSurviveAOneSimEmptyResult() throws Exception {
        monitor(); long now = SystemClock.elapsedRealtime();
        emit(1, List.of(cell(now - 100, 11, -90)));
        emit(2, List.of(cell(now - 100, 22, -80)));
        expect(11, now - 100, -90); expect(22, now - 100, -80);
        emit(1, List.of()); absent(11); expect(22, now - 100, -80);
        assertEquals(1, packet().getInt("cellCount")); collect(); expect(22, now - 100, -80);
    }
    @Test public void completeListIncludesHiddenActiveSubscriptionWithoutDefaultRegistration() throws Exception {
        monitor(); assertEquals(1, subscriptions.visible.size()); assertTrue(subscriptions.completeReads > 0);
        assertEquals(2, registrations.size()); assertSame(phone1, registration(1).phone); assertSame(phone2, registration(2).phone);
        assertTrue(registrations.stream().noneMatch(row -> row.phone == rootPhone));
    }
    @Test public void initialFallbackDoesNotUnionPartialOwnersAndLeavesOnlyOwnersOnceComplete() throws Exception {
        long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 99, -85)); monitor();
        emit(1, List.of(cell(now - 100, 11, -90)));
        assertEquals("global", packet().getString("cellSourceMode")); expect(99, now - 100, -85); absent(11);
        emit(2, List.of(cell(now - 100, 22, -80)));
        assertEquals("owners", packet().getString("cellSourceMode")); absent(99);
        expect(11, now - 100, -90); expect(22, now - 100, -80);
    }
    @Test public void fallbackCommonIdentityKeepsRealNewerOwnerMeasurement() throws Exception {
        long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 1000, 11, -85)); monitor();
        emit(1, List.of(cell(now - 100, 11, -90))); expect(11, now - 100, -90);
        collect(); expect(11, now - 100, -90);
        emit(2, List.of()); expect(11, now - 100, -90); assertEquals("owners", packet().getString("cellSourceMode"));
    }
    @Test public void globalNewerComparisonIsKeptWhenFinalOwnerArrives() throws Exception {
        long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 11, -85)); monitor();
        emit(1, List.of(cell(now - 1000, 11, -90))); emit(2, List.of());
        expect(11, now - 100, -85); collect(); expect(11, now - 100, -85);
    }
    @Test public void commonGeographicIdentityAcrossSimsUsesOneNewestMeasurement() throws Exception {
        monitor(); long now = SystemClock.elapsedRealtime();
        emit(1, List.of(cell(now - 1000, 11, -85))); emit(2, List.of(cell(now - 100, 11, -95)));
        assertEquals(1, packet().getInt("cellCount")); expect(11, now - 100, -95);
        assertEquals(Set.of(key(11)), packet().getBundle("signals").keySet());
    }
    @Test public void ownerMergeUsesExistingSixteenLimitAndOriginalTtl() throws Exception {
        monitor(); long now = SystemClock.elapsedRealtime(); List<CellInfo> first = new ArrayList<>(), second = new ArrayList<>();
        for (int id = 1; id <= 12; id++) first.add(cell(now - id, id, -85));
        for (int id = 13; id <= 24; id++) second.add(cell(now - id, id, -90));
        second.add(cell(now - 120001, 99, -80)); emit(1, first); emit(2, second);
        assertEquals(16, packet().getInt("cellCount")); assertEquals(1, packet().getInt("cellStale")); absent(99);
    }
    @Test public void expiredOwnersUseIndependentGlobalMembershipUntilFreshSnapshotsReturn() throws Exception {
        monitor(); long now = SystemClock.elapsedRealtime();
        emit(1, List.of(cell(now - 100, 11, -85))); emit(2, List.of());
        ShadowSystemClock.advanceBy(Duration.ofMillis(120001)); long later = SystemClock.elapsedRealtime();
        global = List.of(cell(later - 100, 77, -90)); collect();
        assertEquals("global", packet().getString("cellSourceMode")); expect(77, later - 100, -90); absent(11);
        emit(1, List.of(cell(now - 100, 11, -85))); emit(2, List.of());
        assertEquals("owners", packet().getString("cellSourceMode")); absent(77); absent(11);
        assertEquals(1, packet().getInt("cellStale"));
    }
    @Test public void failureAfterOwnerExpiryCannotReviveOldMeasurementOrMetadata() throws Exception {
        long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 11, -90)); monitor();
        emit(1, List.of(cell(now - 50, 11, -85))); emit(2, List.of()); expect(11, now - 50, -85);
        ShadowSystemClock.advanceBy(Duration.ofMillis(120001)); globalFailure = true; collect();
        assertEquals("global", packet().getString("cellSourceMode")); absent(11);
        assertEquals(0, packet().getInt("cellCount")); assertTrue(packet().getString("cellStatus").contains("读取失败"));
    }
    @Test public void globalCacheDoesNotHideUnknownOwnersAndFreshOwnersStopActiveRequests() throws Exception {
        long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 11, -85), cell(now - 100, 22, -80)); monitor();
        assertEquals("global", packet().getString("cellSourceMode"));
        expect(11, now - 100, -85); expect(22, now - 100, -80);
        invoke("requestCellsIfMissing"); assertEquals(2, requests.size()); assertEquals(1, requests.get(0).subId());
        invoke("requestCellsIfMissing"); assertEquals(2, requests.size()); // Each pending owner is coalesced.
        requests.get(0).deliver(List.of(cell(now - 50, 11, -82))); idle();
        assertEquals(2, requests.size()); // A callback cannot add work or retry either SIM.
        assertEquals("global", packet().getString("cellSourceMode"));
        expect(11, now - 50, -82); expect(22, now - 100, -80);
        invoke("requestCellsIfMissing"); assertEquals(2, requests.size()); assertEquals(2, requests.get(1).subId());
        invoke("requestCellsIfMissing"); assertEquals(2, requests.size());
        requests.get(1).deliver(List.of(cell(now - 50, 22, -78))); idle();
        assertEquals("owners", packet().getString("cellSourceMode"));
        expect(11, now - 50, -82); expect(22, now - 50, -78);
        invoke("requestCellsIfMissing"); collect(); invoke("requestCellsIfMissing");
        assertEquals(2, requests.size()); assertFalse((boolean) get("cellUpdatePending"));
    }
    @Test public void freshFirstSimDoesNotHideAnotherSimsAgingMeasurement() throws Exception {
        monitor(); long now = SystemClock.elapsedRealtime();
        emit(1, List.of(cell(now - 100, 11, -85))); emit(2, List.of(cell(now - 95000, 22, -80)));
        assertEquals("owners", packet().getString("cellSourceMode"));
        invoke("requestCellsIfMissing"); assertEquals(1, requests.size()); assertEquals(2, requests.get(0).subId());
        expect(11, now - 100, -85); expect(22, now - 95000, -80);
        requests.get(0).deliver(List.of(cell(now - 95000, 22, -80))); idle();
        invoke("requestCellsIfMissing"); assertEquals(1, requests.size()); // Usable old reply coalesces retries.
        emit(2, List.of(cell(now - 50, 22, -78))); invoke("requestCellsIfMissing");
        expect(22, now - 50, -78); assertEquals(1, requests.size());
    }
    @Test public void allMissingStartsOneRequestPerOwnerAndNeverRetriesFromReplies() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); invoke("requestCellsIfMissing");
        assertEquals(2, requests.size()); assertEquals(1, requests.get(0).subId()); assertEquals(2, requests.get(1).subId());
        long now = SystemClock.elapsedRealtime(); requests.get(0).deliver(List.of(cell(now - 100, 11, -85))); idle();
        assertTrue((boolean) get("cellUpdatePending")); assertEquals(1, packet().getInt("cellPendingCount"));
        requests.get(1).deliver(List.of()); idle(); expect(11, now - 100, -85);
        assertFalse((boolean) get("cellUpdatePending")); assertNull(get("cellTimeout")); assertEquals(2, requests.size());
    }
    @Test public void requestErrorCoalescesOnlyWhileTheOwnerStillHasUsableMeasurements() throws Exception {
        monitor(); long now = SystemClock.elapsedRealtime();
        emit(1, List.of(cell(now - 95000, 11, -85))); emit(2, List.of(cell(now - 100, 22, -80)));
        invoke("requestCellsIfMissing"); assertEquals(1, requests.size()); assertEquals(1, requests.get(0).subId());
        requests.get(0).error(); idle(); assertFalse((boolean) get("cellUpdatePending"));
        invoke("requestCellsIfMissing"); assertEquals(1, requests.size()); expect(11, now - 95000, -85);
        emit(1, List.of()); invoke("requestCellsIfMissing");
        assertEquals(2, requests.size()); assertEquals(1, requests.get(1).subId());
        requests.get(1).error(); idle(); assertFalse((boolean) get("cellUpdatePending"));
        invoke("requestCellsIfMissing"); assertEquals(3, requests.size()); assertEquals(1, requests.get(2).subId());
        requests.get(2).deliver(List.of(cell(now - 50, 11, -82))); idle();
        invoke("requestCellsIfMissing"); assertEquals(3, requests.size()); expect(11, now - 50, -82);
    }
    @Test public void defaultSimChangeCannotReassignAnInFlightRequest() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); Request pending = requests.get(0);
        ShadowSubscriptionManager.setDefaultSubscriptionId(2); subscriptions.publish(List.of(sim(1, 0), sim(2, 1))); idle();
        assertEquals(2, registrations.size()); assertTrue((boolean) get("cellUpdatePending"));
        long now = SystemClock.elapsedRealtime(); pending.deliver(List.of(cell(now - 100, 11, -90))); idle();
        emit(2, List.of(cell(now - 100, 22, -80))); emit(2, List.of());
        expect(11, now - 100, -90); absent(22);
    }
    @Test public void removedAndReaddedSubscriptionRejectsItsOldListenerAndRequest() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); Request pending = requests.get(0); Registration old = registration(1);
        subscriptions.publish(List.of(sim(2, 1))); idle(); assertTrue(old.removed);
        assertTrue((boolean) get("cellUpdatePending")); assertEquals(1, packet().getInt("cellPendingCount"));
        subscriptions.publish(List.of(sim(1, 0), sim(2, 1))); idle(); assertNotSame(old, registration(1));
        long callbacks = (long) get("cellCallbacks"), now = SystemClock.elapsedRealtime();
        old.deliver(List.of(cell(now - 100, 99, -90))); pending.deliver(List.of(cell(now - 100, 98, -90))); idle();
        assertEquals(callbacks, get("cellCallbacks")); absent(99); absent(98);
        emit(1, List.of(cell(now - 100, 11, -90))); emit(2, List.of()); expect(11, now - 100, -90);
    }
    @Test public void changedSlotReplacesOnlyItsOwnerAndRejectsQueuedOldCallbacks() throws Exception {
        monitor(); Registration old1 = registration(1), stable2 = registration(2);
        subscriptions.publish(List.of(sim(1, 2), sim(2, 1))); idle();
        assertTrue(old1.removed); assertSame(stable2, registration(2));
        long callbacks = (long) get("cellCallbacks"); old1.deliver(List.of(cell(SystemClock.elapsedRealtime(), 99, -80))); idle();
        assertEquals(callbacks, get("cellCallbacks")); absent(99);
    }
    @Test public void listenerMeasurementIsProcessedBeforeNextQueuedCollectorTask() throws Exception {
        monitor();
        long baseline = (long)get("cellCallbacks");
        registration(1).deliver(List.of(cell(SystemClock.elapsedRealtime(), 11, -80)));
        assertEquals(baseline, get("cellCallbacks"));
        long[] recorded = {-1};
        ((Handler)get("handler")).post(() -> {
            try { recorded[0] = (long)get("cellCallbacks"); }
            catch (Exception e) { throw new AssertionError(e); }
        });
        idle(); assertEquals(baseline + 1, recorded[0]);
    }
    @Test public void unchangedSubscriptionsDoNotReregisterOrStartPolling() throws Exception {
        monitor(); int reads = globalReads, initialDeliveries = deliveries;
        for (int i = 0; i < 10; i++) subscriptions.publish(List.of(sim(2, 1), sim(1, 0)));
        idle(); assertEquals(2, registrations.size());
        assertEquals(initialDeliveries, deliveries);
        assertEquals(reads, globalReads);
        ShadowSystemClock.advanceBy(Duration.ofMinutes(3)); idle();
        assertEquals(2, registrations.size()); assertEquals(reads, globalReads); assertEquals(0, requests.size());
    }
    @Test public void listFailureDoesNotRemoveOwnersAndReportsIndependentFallback() throws Exception {
        monitor(); long now = SystemClock.elapsedRealtime(); emit(1, List.of(cell(now - 100, 11, -85))); emit(2, List.of());
        global = List.of(cell(now - 100, 99, -80)); subscriptions.failure = true;
        subscriptions.publish(List.of(sim(1, 0), sim(2, 1))); idle(); collect();
        assertEquals("global", packet().getString("cellSourceMode")); expect(99, now - 100, -80); absent(11);
        assertTrue(packet().getString("cellStatus").contains("SecurityException"));
        assertTrue(registrations.stream().noneMatch(row -> row.removed));
        subscriptions.failure = false; subscriptions.publish(List.of(sim(1, 0), sim(2, 1))); idle(); expect(11, now - 100, -85);
    }
    @Test public void nullSubscriptionListDiffersFromAuthoritativeEmptyList() throws Exception {
        monitor(); subscriptions.publish(null); idle(); assertEquals(2, packet().getInt("cellOwnerCount"));
        assertTrue(packet().getString("cellStatus").contains("null"));
        subscriptions.publish(List.of()); idle(); assertEquals(0, packet().getInt("cellOwnerCount"));
        assertTrue(registrations.stream().allMatch(row -> row.removed));
    }
    @Test public void failedRegistrationKeepsGlobalFallbackWithoutUnionAndRetriesOnlyOnWork() throws Exception {
        phone2.registrationFailure = true; long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 99, -80));
        monitor(); emit(1, List.of(cell(now - 100, 11, -85))); absent(11); expect(99, now - 100, -80);
        assertEquals("global", packet().getString("cellSourceMode")); assertTrue(packet().getString("cellListener").contains("注册失败"));
        assertEquals(1, phone2.registrationAttempts);
        subscriptions.publish(List.of(sim(1, 0), sim(2, 1))); idle(); assertEquals(1, phone2.registrationAttempts);
        phone2.registrationFailure = false; ShadowSystemClock.advanceBy(Duration.ofSeconds(31)); idle(); assertEquals(1, registrations.size());
        monitor(); assertEquals(2, registrations.size()); emit(2, List.of()); expect(11, now - 100, -85); absent(99);
    }
    @Test public void singleOwnerRequestSnapshotIsUsableWhenPassiveRegistrationFails() throws Exception {
        subscriptions.publish(List.of(sim(1, 0))); phone1.registrationFailure = true; monitor();
        invoke("requestCellsIfMissing"); long now = SystemClock.elapsedRealtime();
        requests.get(0).deliver(List.of(cell(now - 100, 11, -85))); idle();
        assertEquals("owners", packet().getString("cellSourceMode")); expect(11, now - 100, -85);
        assertTrue(packet().getString("cellListener").contains("注册失败"));
        invoke("requestCellsIfMissing"); assertEquals(1, requests.size()); collect(); expect(11, now - 100, -85);
    }
    @Test public void twoFailedListenersCanCompleteFromOneExplicitCollection() throws Exception {
        phone1.registrationFailure = true; phone2.registrationFailure = true; monitor();
        long now = SystemClock.elapsedRealtime(); invoke("requestCellsIfMissing");
        requests.get(0).deliver(List.of(cell(now - 100, 11, -85))); idle();
        assertEquals("partial", packet().getString("cellSourceMode")); expect(11, now - 100, -85);
        assertEquals(2, requests.size()); assertEquals(1, packet().getInt("cellOwnerReady"));
        invoke("requestCellsIfMissing"); assertEquals(2, requests.size()); assertEquals(2, requests.get(1).subId());
        requests.get(1).deliver(List.of(cell(now - 100, 22, -80))); idle();
        assertEquals("owners", packet().getString("cellSourceMode")); expect(11, now - 100, -85); expect(22, now - 100, -80);
    }
    @Test public void absentGlobalCacheDoesNotHideAReadySubscriptionWhileAnotherIsUnknown098() throws Exception {
        globalFailure = true; monitor(); long now = SystemClock.elapsedRealtime();
        emit(1, List.of(cell(now - 100, 11, -85)));
        assertEquals("partial", packet().getString("cellSourceMode"));
        expect(11, now - 100, -85); assertEquals(1, packet().getInt("cellOwnerReady"));
        assertEquals(2, packet().getInt("cellOwnerCount")); assertTrue(packet().getString("cellStatus").contains("未知"));
        assertNull(packet().getBundle("completeScans"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(120001)); collect(); absent(11);
        assertEquals("global", packet().getString("cellSourceMode"));
    }
    @Test public void failedGlobalReadIsNotRepeatedByEveryPassiveCallback() throws Exception {
        globalFailure = true; monitor(); assertEquals(1, globalReads);
        emit(1, List.of()); emit(1, null); emit(2, null); assertEquals(1, globalReads);
        collect(); assertEquals(2, globalReads);
        globalFailure = false; long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 99, -85));
        collect(); expect(99, now - 100, -85); assertEquals(3, globalReads);
    }
    @Test public void failedGlobalReadKeepsLastRealSnapshotWithFailureDiagnostics() throws Exception {
        long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 99, -80)); monitor();
        globalFailure = true; collect(); expect(99, now - 100, -80);
        assertTrue(packet().getString("cellStatus").contains("读取失败")); assertEquals("global", packet().getString("cellSourceMode"));
    }
    @Test public void nullOwnerIsUnknownWhileEmptyOwnerCompletesItsSnapshot() throws Exception {
        monitor(); emit(1, List.of()); emit(2, List.of()); assertEquals("owners", packet().getString("cellSourceMode"));
        emit(1, null); assertEquals("global", packet().getString("cellSourceMode")); assertEquals(1, packet().getInt("cellOwnerReady"));
        emit(1, List.of()); assertEquals("owners", packet().getString("cellSourceMode")); assertEquals(0, packet().getInt("cellReceived"));
    }
    @Test public void noActiveSubscriptionUsesOnlyGlobalCacheWithoutAnonymousRequest() throws Exception {
        subscriptions.publish(List.of()); long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 99, -85));
        monitor(); invoke("requestCellsIfMissing"); expect(99, now - 100, -85);
        assertEquals(0, registrations.size()); assertEquals(0, requests.size()); assertEquals("global", packet().getString("cellSourceMode"));
    }
    @Test public void insertingSimAfterKnownEmptyInventoryDoesNotReuseOldTopologySeed() throws Exception {
        subscriptions.publish(List.of()); long now = SystemClock.elapsedRealtime(); global = List.of(cell(now - 100, 11, -90));
        monitor(); expect(11, now - 100, -90);
        global = List.of(); subscriptions.publish(List.of(sim(1, 0))); idle();
        emit(1, List.of(cell(now - 1000, 11, -85))); expect(11, now - 1000, -85);
    }
    @Test public void stoppedCollectorUnregistersAllAndRejectsOldQueuedDeliveries() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); Registration old = registration(2); Request pending = requests.get(0);
        invoke("stopCells"); long before = (long) get("cellCallbacks");
        old.deliver(List.of(cell(SystemClock.elapsedRealtime(), 99, -80))); pending.deliver(List.of(cell(SystemClock.elapsedRealtime(), 98, -80))); idle();
        assertEquals(before, get("cellCallbacks")); assertTrue(registrations.stream().allMatch(row -> row.removed));
        assertEquals(0, subscriptions.listeners.size()); assertFalse((boolean) get("cellUpdatePending"));
    }
    @Test public void retirementRejectsLateSubscriptionChangesAndAllRadioDeliveries() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); Registration old = registration(1); Request pending = requests.get(0);
        int before = deliveries; assertTrue(collector.retire());
        old.deliver(List.of()); pending.deliver(List.of()); subscriptions.publish(List.of(sim(2, 1)));
        assertEquals(before, deliveries); assertTrue(registrations.stream().allMatch(row -> row.removed));
        assertEquals(0, subscriptions.listeners.size()); assertFalse(collector.gate.enter());
    }
    @Test public void requestErrorKeepsOtherPendingOwnerAndNeverAutomaticallyRetries() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); Request pending = requests.get(0);
        pending.error(); idle(); assertEquals(2, requests.size()); assertTrue((boolean) get("cellUpdatePending"));
        long now = SystemClock.elapsedRealtime(); emit(1, List.of(cell(now - 100, 11, -90))); emit(2, List.of());
        expect(11, now - 100, -90); assertEquals(2, requests.size());
        requests.get(1).error(); idle(); assertFalse((boolean) get("cellUpdatePending")); assertEquals(2, requests.size());
    }
    @Test public void onTimeQueuedReplyIsNotRepostedBehindItsTimeout0915() throws Exception {
        subscriptions.publish(List.of(sim(1, 0))); monitor(); invoke("requestCellsIfMissing");
        long start = SystemClock.elapsedRealtime();
        ShadowSystemClock.advanceBy(Duration.ofMillis(3900));
        requests.get(0).deliver(List.of(cell(start + 100, 11, -85)));
        // Model a busy collector: the callback was queued before the deadline, but
        // neither it nor the timeout could run until the Binder work finished.
        ShadowSystemClock.advanceBy(Duration.ofMillis(300)); idle();
        expect(11, start + 100, -85); assertFalse((boolean) get("cellUpdatePending"));
        assertEquals(1, requests.size()); assertNull(get("cellTimeout"));
    }
    @Test public void oneOnTimeReplyDoesNotMoveAnotherOwnersDeadlinePastLateReply0915() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); long start = SystemClock.elapsedRealtime();
        ShadowSystemClock.advanceBy(Duration.ofMillis(3900));
        requests.get(0).deliver(List.of(cell(start + 100, 11, -85)));
        ShadowSystemClock.advanceBy(Duration.ofMillis(200));
        requests.get(1).deliver(List.of(cell(start + 100, 22, -80)));
        ShadowSystemClock.advanceBy(Duration.ofMillis(100)); idle();
        expect(11, start + 100, -85); absent(22);
        assertEquals("partial", packet().getString("cellSourceMode"));
        assertFalse((boolean) get("cellUpdatePending")); assertEquals(2, requests.size());
    }
    @Test public void supersededOwnerReplyCannotConsumeCurrentRequestOrOtherOwner0915() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); Request first = requests.get(0);
        first.error(); idle(); invoke("requestCellsIfMissing"); collect();
        assertEquals(3, requests.size()); assertEquals(1, requests.get(2).subId());
        long now = SystemClock.elapsedRealtime();
        first.deliver(List.of(cell(now - 100, 99, -80))); idle(); absent(99);
        assertEquals(2, packet().getInt("cellPendingCount"));
        requests.get(1).deliver(List.of(cell(now - 100, 22, -80))); idle();
        assertEquals(1, packet().getInt("cellPendingCount")); expect(22, now - 100, -80);
        requests.get(2).deliver(List.of(cell(now - 100, 11, -85))); idle();
        expect(11, now - 100, -85); expect(22, now - 100, -80);
        assertFalse((boolean) get("cellUpdatePending")); assertEquals(3, requests.size());
    }
    @Test public void removedOwnerCannotEraseOtherOwnersPendingResult0915() throws Exception {
        monitor(); invoke("requestCellsIfMissing");
        subscriptions.publish(List.of(sim(2, 1))); idle();
        long now = SystemClock.elapsedRealtime();
        requests.get(0).deliver(List.of(cell(now - 100, 99, -80))); idle(); absent(99);
        requests.get(1).deliver(List.of(cell(now - 100, 22, -80))); idle();
        expect(22, now - 100, -80); assertFalse((boolean) get("cellUpdatePending"));
        assertEquals(2, requests.size()); assertNull(get("cellTimeout"));
    }
    @Test public void allOwnerTimeoutsEndWithoutRetryAndLateCallbacksStayRejected0915() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); long now = SystemClock.elapsedRealtime();
        ShadowSystemClock.advanceBy(Duration.ofMillis(4000)); idle();
        assertFalse((boolean) get("cellUpdatePending")); assertNull(get("cellTimeout"));
        for (Request request : requests) request.deliver(List.of(cell(now + 100, request.subId(), -85)));
        idle(); absent(1); absent(2); assertEquals(2, requests.size());
    }
    @Test public void oneOwnerRequestExceptionDoesNotPreventTheOtherOwnerRequest0915() throws Exception {
        phone1.requestFailure = true; monitor(); invoke("requestCellsIfMissing");
        assertEquals(1, requests.size()); assertEquals(2, requests.get(0).subId());
        long now = SystemClock.elapsedRealtime(); requests.get(0).deliver(List.of(cell(now - 100, 22, -80))); idle();
        expect(22, now - 100, -80); assertFalse((boolean) get("cellUpdatePending"));
        assertEquals("partial", packet().getString("cellSourceMode")); assertEquals(1, requests.size());
    }
    @Test public void clearRejectsBothOldOwnerRequestsAfterEndpointReplacement0915() throws Exception {
        monitor(); invoke("requestCellsIfMissing"); List<Request> old = List.copyOf(requests);
        ((android.content.BroadcastReceiver) get("receiver")).onReceive(RuntimeEnvironment.getApplication(),
            new android.content.Intent(io.github.tinelese.nfccardcontrol.EnvironmentProvider.REQUEST).putExtra("clear", true));
        idle(); assertFalse((boolean) get("cellUpdatePending")); assertNull(get("cellTimeout"));
        set("reply", new ResultReceiver(null)); monitor(); collect(); long callbacks = (long) get("cellCallbacks");
        long now = SystemClock.elapsedRealtime();
        for (Request request : old) request.deliver(List.of(cell(now - 100, request.subId(), -85)));
        idle(); absent(1); absent(2); assertEquals(callbacks, get("cellCallbacks"));
    }
    @Test public void bluetoothOffCannotCancelIndependentCellOwnerRequests0915() throws Exception {
        monitor(); invoke("requestCellsIfMissing");
        ((android.content.BroadcastReceiver) get("passiveReceiver")).onReceive(RuntimeEnvironment.getApplication(),
            new android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
                .putExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, android.bluetooth.BluetoothAdapter.STATE_OFF));
        idle(); assertTrue((boolean) get("cellUpdatePending")); assertEquals(2, packet().getInt("cellPendingCount"));
        long now = SystemClock.elapsedRealtime();
        requests.get(0).deliver(List.of(cell(now - 100, 11, -85))); requests.get(1).deliver(List.of(cell(now - 100, 22, -80))); idle();
        expect(11, now - 100, -85); expect(22, now - 100, -80); assertFalse((boolean) get("cellUpdatePending"));
    }
    @Test public void queuedSubscriptionChangesShareOneInventoryReadAndPreserveNewTopology() throws Exception {
        monitor(); int reads = subscriptions.completeReads, before = deliveries;
        var listener = subscriptions.listeners.get(0);
        for(int i=0;i<24;i++) listener.onSubscriptionsChanged();
        idle(); assertEquals(reads+1, subscriptions.completeReads); assertEquals(before,deliveries);
        subscriptions.publish(List.of(sim(1,0))); listener.onSubscriptionsChanged(); idle();
        assertEquals(reads+2,subscriptions.completeReads); assertEquals(1,packet().getInt("cellOwnerCount"));
        long now=SystemClock.elapsedRealtime(); emit(1,List.of(cell(now,11,-90))); expect(11,now,-90);
        listener.onSubscriptionsChanged(); invoke("stopCells"); idle();
        assertEquals(reads+2,subscriptions.completeReads);
        monitor(); reads = subscriptions.completeReads; listener.onSubscriptionsChanged();
        subscriptions.listeners.get(0).onSubscriptionsChanged(); idle(); assertEquals(reads+1,subscriptions.completeReads);
    }
    @Test public void identicalInventoryFailuresAreStillRetriedButOnlyTransitionsArePublished() throws Exception {
        monitor(); int before = deliveries, reads = subscriptions.completeReads;
        subscriptions.failure=true;
        for (int i=0;i<5;i++) { subscriptions.listeners.get(0).onSubscriptionsChanged(); idle(); }
        assertEquals(reads+5,subscriptions.completeReads); assertEquals(before+1,deliveries);
        subscriptions.failure=false; subscriptions.listeners.get(0).onSubscriptionsChanged(); idle();
        assertEquals(before+2,deliveries); assertEquals(2,packet().getInt("cellOwnerCount"));
    }
}
