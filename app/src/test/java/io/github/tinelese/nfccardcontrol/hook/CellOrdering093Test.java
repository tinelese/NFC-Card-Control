package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowTelephonyManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Reorder the actual listener and request callbacks, retaining the collector's normal filtering and cache reads. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {CellOrdering093Test.DeferredPhone.class, CellTestSubscriptions.class})
public class CellOrdering093Test {
    private record Request(Executor executor, TelephonyManager.CellInfoCallback callback) {
        void respond(List<CellInfo> cells) { executor.execute(() -> callback.onCellInfo(cells)); }
    }
    @Implements(TelephonyManager.class)
    public static class DeferredPhone extends ShadowTelephonyManager {
        private final List<Request> requests = new ArrayList<>();
        // The full-radio cache and a registration's initial callback can arrive from different moments.
        private List<CellInfo> cachedCells = List.of();
        @Override @Implementation
        protected List<CellInfo> getAllCellInfo() { return cachedCells; }
        @Override @Implementation(minSdk = 29)
        protected void requestCellInfoUpdate(Executor executor,
                @ClassName("android.telephony.TelephonyManager$CellInfoCallback") Object callback) {
            requests.add(new Request(executor, (TelephonyManager.CellInfoCallback) callback));
        }
    }

    private SystemEnvironment collector;
    private DeferredPhone phone;
    private DeferredPhone globalPhone;
    private TelephonyManager subscriptionPhone;
    private TelephonyCallback.CellInfoListener listener;
    private int deliveries;
    private Bundle delivered;

    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name);
        field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name);
        field.setAccessible(true); field.set(collector, value);
    }
    private void invoke(String name) throws Exception {
        Method method = SystemEnvironment.class.getDeclaredMethod(name);
        method.setAccessible(true); method.invoke(collector);
    }
    private void idle() throws Exception { shadowOf(((Handler) get("handler")).getLooper()).idle(); }
    private Bundle packet() throws Exception { return (Bundle) get("packet"); }
    private static String key(int id) { return "t:lte:460:00:1:" + id; }
    private static CellInfoLte cell(long at, int id, int rsrp, boolean registered) {
        return CellInfoLteBuilder.newBuilder().setTimeStampNanos(at * 1000000).setRegistered(registered)
            .setCellIdentity(CellIdentityLteBuilder.newBuilder().setMcc("460").setMnc("00").setTac(1).setCi(id).build())
            .setCellSignalStrength(CellSignalStrengthLteBuilder.newBuilder().setRsrp(rsrp).build()).build();
    }
    private void listen(List<CellInfo> cells) throws Exception { listener.onCellInfoChanged(cells); idle(); }
    private Request request() throws Exception {
        int before = phone.requests.size(); invoke("requestCellsIfMissing");
        assertEquals(before + 1, phone.requests.size());
        assertTrue((boolean) get("cellUpdatePending"));
        return phone.requests.get(before);
    }
    private void respond(Request request, List<CellInfo> cells) throws Exception { request.respond(cells); idle(); }
    private void collect() throws Exception {
        set("lastRequest", -1L);
        Method method = SystemEnvironment.class.getDeclaredMethod("collect", boolean.class);
        method.setAccessible(true); method.invoke(collector, false); idle();
    }
    private void initialCache(List<CellInfo> cells) throws Exception {
        invoke("stopCells");
        globalPhone.cachedCells = cells;
        collect();
    }
    private void registerInitial(List<CellInfo> cells) throws Exception {
        // No callback is registered while configuring the platform's next initial delivery.
        phone.setAllCellInfo(cells);
        invoke("monitorCells"); idle();
        listener = CellTestSubscriptions.listener(subscriptionPhone);
    }
    private void assertObservation(int id, long at, int level, boolean registered) throws Exception {
        String key = key(id); Bundle current = packet();
        assertEquals(level, current.getBundle("signals").getInt(key));
        assertEquals(at, current.getBundle("signalTimes").getLong(key));
        String measurement = current.getBundle("signalMeasurements").getString(key);
        assertNotNull(measurement); assertTrue(measurement.endsWith(":cell:lte:460:00:1:" + id + ":" + at));
        Bundle detail = current.getBundle("signalDetails").getBundle(key);
        assertNotNull(detail); assertEquals(at, detail.getLong("sampledElapsed"));
        assertEquals(measurement, detail.getString("measurementId"));
        assertEquals(Integer.toString(id), detail.getString("cellId"));
        assertEquals(Boolean.toString(registered), detail.getString("registered"));
    }
    private void assertAbsent(int id) throws Exception {
        for (String field : List.of("signals", "signalTimes", "signalMeasurements", "signalDetails"))
            assertFalse(field, packet().getBundle(field).containsKey(key(id)));
    }
    private void assertSource(String mode, int ready) throws Exception {
        assertEquals(mode, packet().getString("cellSourceMode"));
        assertEquals(1, packet().getInt("cellOwnerCount"));
        assertEquals(ready, packet().getInt("cellOwnerReady"));
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        Context context = RuntimeEnvironment.getApplication();
        subscriptionPhone = CellTestSubscriptions.activateSingle(context);
        phone = Shadow.extract(subscriptionPhone);
        globalPhone = Shadow.extract(context.getSystemService(TelephonyManager.class));
        collector = new SystemEnvironment(context);
        shadowOf(((Handler) get("handler")).getLooper()).pause();
        set("reply", new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) { deliveries++; delivered = data; }
        });
        invoke("monitorCells"); idle();
        listener = CellTestSubscriptions.listener(subscriptionPhone);
        collect();
    }
    @After public void cleanup() { if (collector != null) assertTrue(collector.retire()); }

    @Test public void firstOldListenerCannotRollBackInitialGlobalReadOrSubsequentCollection() throws Exception {
        long now = SystemClock.elapsedRealtime(); CellInfo latest = cell(now - 100, 1, -95, true);
        initialCache(List.of(latest)); assertObservation(1, now - 100, -95, true);
        registerInitial(List.of(cell(now - 1000, 1, -70, false)));
        assertObservation(1, now - 100, -95, true);
        assertSource("owners", 1);
        collect(); assertObservation(1, now - 100, -95, true);
    }
    @Test public void firstNewListenerReplacesInitialGlobalReadAndSurvivesCollection() throws Exception {
        long now = SystemClock.elapsedRealtime();
        initialCache(List.of(cell(now - 1000, 1, -95, true)));
        registerInitial(List.of(cell(now - 100, 1, -70, false)));
        assertObservation(1, now - 100, -70, false);
        collect(); assertObservation(1, now - 100, -70, false);
    }
    @Test public void firstCallbackDoesNotUnionOtherMembersFromGlobalRead() throws Exception {
        long now = SystemClock.elapsedRealtime();
        initialCache(List.of(cell(now - 100, 1, -95, true), cell(now - 100, 2, -85, false)));
        assertObservation(2, now - 100, -85, false);
        registerInitial(List.of(cell(now - 1000, 1, -70, false)));
        assertObservation(1, now - 100, -95, true); assertAbsent(2);
        assertEquals(1, packet().getInt("cellCount")); collect(); assertAbsent(2);
    }
    @Test public void emptyFirstCallbackConsumesGlobalComparisonSeed() throws Exception {
        long now = SystemClock.elapsedRealtime();
        initialCache(List.of(cell(now - 100, 1, -95, true)));
        registerInitial(List.of()); assertAbsent(1);
        listen(List.of(cell(now - 1000, 1, -70, false)));
        // The empty callback retired the prior global comparison, so this is the new incoming observation.
        assertObservation(1, now - 1000, -70, false);
    }
    @Test public void invalidFirstCallbackCannotReuseInitialGlobalMeasurement() throws Exception {
        long now = SystemClock.elapsedRealtime();
        initialCache(List.of(cell(now - 100, 1, -95, true)));
        registerInitial(List.of(cell(now - 1000, 1, -160, false)));
        assertAbsent(1); assertEquals(1, packet().getInt("cellWeak"));
        listen(List.of(cell(now - 1000, 1, -70, false)));
        assertObservation(1, now - 1000, -70, false);
    }
    @Test public void actualGlobalReadAfterCallbackExpiryAlsoOrdersTheNextCallback() throws Exception {
        long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 100, 1, -95, true)));
        ShadowSystemClock.advanceBy(Duration.ofMillis(120001)); long later = SystemClock.elapsedRealtime();
        globalPhone.cachedCells = List.of(cell(later - 100, 1, -85, true));
        collect(); assertObservation(1, later - 100, -85, true);
        listen(List.of(cell(later - 1000, 1, -70, false)));
        assertObservation(1, later - 100, -85, true);
        collect(); assertObservation(1, later - 100, -85, true);
    }
    @Test public void stoppedCollectorCannotReuseGlobalSeedOnNewRegistration() throws Exception {
        long now = SystemClock.elapsedRealtime();
        initialCache(List.of(cell(now - 100, 1, -95, true)));
        invoke("stopCells");
        // Registration may now read a fresh fallback before its first callback. An empty
        // platform cache isolates the guarantee that stop discarded the earlier comparison seed.
        globalPhone.cachedCells = List.of();
        registerInitial(List.of(cell(now - 1000, 1, -70, false)));
        assertObservation(1, now - 1000, -70, false);
    }
    @Test public void retirementRejectsLateCallbackAfterGlobalRead() throws Exception {
        long now = SystemClock.elapsedRealtime();
        initialCache(List.of(cell(now - 100, 1, -95, true)));
        int before = deliveries;
        assertTrue(collector.retire());
        listener.onCellInfoChanged(List.of(cell(now, 2, -80, false)));
        assertEquals(before, deliveries); assertObservation(1, now - 100, -95, true); assertAbsent(2);
    }
    @Test public void oldRequestCannotRollBackListenerMeasurementOrSubsequentCollection() throws Exception {
        Request pending = request(); long now = SystemClock.elapsedRealtime();
        CellInfo latest = cell(now - 100, 1, -95, true);
        listen(List.of(latest)); String measurement = packet().getBundle("signalMeasurements").getString(key(1));
        Bundle firstDelivery = delivered;
        respond(pending, List.of(cell(now - 1000, 1, -70, false)));
        assertObservation(1, now - 100, -95, true);
        assertFalse((boolean) get("cellUpdatePending")); assertNull(get("cellTimeout"));
        assertEquals(measurement, packet().getBundle("signalMeasurements").getString(key(1)));
        collect(); assertObservation(1, now - 100, -95, true);
        assertEquals(now - 100, firstDelivery.getBundle("signalDetails").getBundle(key(1)).getLong("sampledElapsed"));
    }
    @Test public void oldListenerCannotRollBackCompletedRequestMeasurement() throws Exception {
        Request pending = request(); long now = SystemClock.elapsedRealtime();
        respond(pending, List.of(cell(now - 100, 1, -95, true)));
        listen(List.of(cell(now - 1000, 1, -70, false)));
        assertObservation(1, now - 100, -95, true);
        collect(); assertObservation(1, now - 100, -95, true);
    }
    @Test public void laterRequestMeasurementStillReplacesListener() throws Exception {
        Request pending = request(); long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 1000, 1, -95, true)));
        respond(pending, List.of(cell(now - 100, 1, -70, false)));
        assertObservation(1, now - 100, -70, false);
        collect(); assertObservation(1, now - 100, -70, false);
    }
    @Test public void incomingMembershipRemovesMissingCellAndAcceptsNewIdentity() throws Exception {
        Request pending = request(); long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 200, 1, -95, true), cell(now - 200, 3, -80, false)));
        respond(pending, List.of(cell(now - 1000, 1, -70, false), cell(now - 100, 2, -85, true)));
        assertObservation(1, now - 200, -95, true); assertObservation(2, now - 100, -85, true);
        assertAbsent(3); assertEquals(2, packet().getInt("cellCount"));
        collect(); assertAbsent(3); assertEquals(2, packet().getInt("cellCount"));
    }
    @Test public void equalTimestampIncomingWinsWithoutPromotingItsOlderDuplicate() throws Exception {
        Request pending = request(); long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 100, 1, -70, true)));
        respond(pending, List.of(cell(now - 1000, 1, -60, true),
            cell(now - 100, 1, -105, false), cell(now - 100, 1, -95, false)));
        assertObservation(1, now - 100, -95, false);
        assertEquals(3, packet().getInt("cellReceived")); assertEquals(1, packet().getInt("cellCount"));
        collect(); assertObservation(1, now - 100, -95, false);
    }
    @Test public void emptyRequestStillClearsListenerSnapshot() throws Exception {
        Request pending = request(); long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 100, 1, -95, true)));
        respond(pending, List.of()); assertAbsent(1);
        assertEquals(0, packet().getInt("cellReceived")); assertSource("owners", 1);
        collect(); assertAbsent(1);
    }
    @Test public void emptyAndNullListenerResultsDoNotRetainOldMembers() throws Exception {
        long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 100, 1, -95, true)));
        listen(List.of()); assertAbsent(1); assertEquals(0, packet().getInt("cellReceived"));
        assertSource("owners", 1);
        listen(List.of(cell(now - 100, 1, -95, true)));
        globalPhone.cachedCells = List.of(cell(now - 50, 2, -85, true));
        listen(null); assertAbsent(1); assertSource("global", 0);
        // Null makes the subscription unavailable. Diagnostics now describe the independent
        // fallback (currently []), rather than mislabeling null as a complete empty snapshot.
        assertEquals(0, packet().getInt("cellReceived"));
        collect(); assertAbsent(1); assertObservation(2, now - 50, -85, true);
        assertSource("global", 0); assertEquals(1, packet().getInt("cellReceived"));
    }
    @Test public void invalidAndWeakIncomingRowsCannotBeRescuedFromValidCache() throws Exception {
        Request pending = request(); long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 100, 1, -95, true)));
        respond(pending, Arrays.asList(cell(now - 1000, 1, -160, false),
            cell(now - 120001, 1, -80, true), cell(now + 1, 1, -80, true),
            cell(now - 1000, Integer.MAX_VALUE, -80, true), null));
        assertAbsent(1); assertEquals(0, packet().getInt("cellCount"));
        assertEquals(1, packet().getInt("cellWeak")); assertEquals(2, packet().getInt("cellStale"));
        assertEquals(2, packet().getInt("cellInvalid")); assertEquals(5, packet().getInt("cellReceived"));
    }
    @Test public void retainedMeasurementExpiresAtItsOriginalTimestamp() throws Exception {
        long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 100, 1, -95, true)));
        listen(List.of(cell(now - 1000, 1, -70, false)));
        assertObservation(1, now - 100, -95, true);
        ShadowSystemClock.advanceBy(Duration.ofMillis(119901));
        collect(); assertAbsent(1); assertEquals(1, packet().getInt("cellStale"));
    }
    @Test public void retirementRejectsQueuedAndLateListenerAndRequestCallbacks() throws Exception {
        Request pending = request(); long now = SystemClock.elapsedRealtime();
        listen(List.of(cell(now - 100, 1, -95, true)));
        long callbacks = (long) get("cellCallbacks"); int before = deliveries;
        // Both production callbacks have queued their collector work before retirement.
        pending.callback().onCellInfo(List.of(cell(now, 2, -80, false)));
        listener.onCellInfoChanged(List.of(cell(now, 3, -80, false)));
        assertTrue(collector.retire());
        pending.callback().onCellInfo(List.of(cell(now, 4, -80, false)));
        listener.onCellInfoChanged(List.of(cell(now, 5, -80, false)));
        assertEquals(callbacks, get("cellCallbacks"));
        assertEquals(before, deliveries); assertFalse(collector.gate.enter());
        assertEquals(Set.of(key(1)), packet().getBundle("signals").keySet());
    }
}
