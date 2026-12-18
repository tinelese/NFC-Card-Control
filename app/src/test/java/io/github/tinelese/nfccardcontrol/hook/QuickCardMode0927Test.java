package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.RfSession;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;

/** Actual preference reads, coalesced writes and current-policy filtering of historical packets. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class QuickCardMode0927Test {
    private static final String A = Review060RegressionTest.A, FIX = ObservationLedger.LOCATION_RAW_KEY;
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    private SmartCoordinator smart;

    public static class Switches {
        static boolean defaults, intelligent;
        public static boolean a(Context context) { return defaults; }
        public static boolean b(Context context) { return intelligent; }
    }

    public static class Broker extends FrameCapture097Test.Broker {
        static int clears, unsubscribes;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("clear")) clears++;
            if (method.equals("radioUnsubscribe")) unsubscribes++;
            return super.call(method, arg, extras);
        }
    }

    /** Identity converter isolates mode permission from third-party geographic conversion. */
    public static class LatLng {
        public double latitude, longitude;
        public LatLng(double latitude, double longitude) { this.latitude = latitude; this.longitude = longitude; }
    }
    public static class Converter {
        public enum CoordType { GPS }
        private LatLng value;
        public Converter from(CoordType type) { return this; }
        public Converter coord(LatLng value) { this.value = value; return this; }
        public LatLng convert() { return value; }
    }

    @Before public void setup() throws Exception {
        fixture.setup(); smart = fixture.smart;
        Switches.defaults = false; Switches.intelligent = true; Broker.clears = Broker.unsubscribes = 0;
        Broker.reset(); Broker.receive(packet());
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        ClassLoader original = (ClassLoader)get(smart, "loader");
        set(smart, "loader", new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "i5.c" -> Switches.class;
                    case "com.amap.api.maps2d.model.LatLng" -> LatLng.class;
                    case "com.amap.api.maps2d.CoordinateConverter" -> Converter.class;
                    case "com.amap.api.maps2d.CoordinateConverter$CoordType" -> Converter.CoordType.class;
                    default -> original.loadClass(name);
                };
            }
        });
        Shadows.shadowOf(fixture.context.getSystemService(LocationManager.class)).setLocationEnabled(true);
        Object points = call("parsePoints", new Class<?>[]{String.class}, "{\"m\":{\"" + A
            + "\":[{\"f\":{\"la\":31.1,\"lo\":121.9,\"r\":200}}]}}");
        set(smart, "points", points);
    }

    @After public void cleanup() { fixture.cleanup(); }

    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = SmartCoordinator.class.getDeclaredMethod(name, types); method.setAccessible(true);
        return method.invoke(smart, args);
    }

    private static Object part(Object record, String name) throws Exception {
        Method method = record.getClass().getDeclaredMethod(name); method.setAccessible(true); return method.invoke(record);
    }

    private static Bundle packet() {
        long now = SystemClock.elapsedRealtime(), sampled = now - 10;
        Bundle packet = FrameCapture097Test.packet(Map.of("w:site", -48, "b:beacon", -59, "r:reader", -40), sampled, "mode0927");
        Location location = new Location("gps"); location.setLatitude(31.1); location.setLongitude(121.9);
        location.setAccuracy(8); location.setElapsedRealtimeNanos(sampled * 1_000_000L);
        packet.putParcelable("location", location); packet.putBoolean("locationEnabled", true);
        packet.putLong("receivedAt", now); packet.putLong("locationReceivedAt", now);
        packet.putLong("causalReadAt", now); packet.putLong("contactHci", now);
        Bundle receipts = new Bundle(); for (String key : packet.getBundle("signals").keySet()) receipts.putLong(key, now);
        packet.putBundle("signalReceivedTimes", receipts);
        return packet;
    }

    @SuppressWarnings("unchecked") private Map<String,Map<String,String>> raw(Object captured) throws Exception {
        return (Map<String,Map<String,String>>)part(captured, "rawDetails");
    }

    private Object capture(Bundle packet, boolean causal) throws Exception {
        return call("capturePacket", new Class<?>[]{Bundle.class, Set.class, long.class, boolean.class},
            packet, Set.of(A), SystemClock.elapsedRealtime(), causal);
    }

    @Test public void defaultSwitchWinsBothTrueAndEitherModeKeepsTakeoverEnabled() throws Exception {
        for (boolean defaults : new boolean[]{false, true}) for (boolean intelligent : new boolean[]{false, true}) {
            Switches.defaults = defaults; Switches.intelligent = intelligent;
            String expected = defaults ? "DEFAULT" : intelligent ? "SMART" : "OFF";
            assertEquals(expected, call("readMode", new Class<?>[]{Context.class}, fixture.context).toString());
            assertEquals(defaults || intelligent, smart.switchOn(fixture.context));
        }
        set(smart, "available", false);
        assertFalse(smart.switchOn(fixture.context));
    }

    @Test public void defaultModeDropsNearAndRawLocationButKeepsRadioAndProtocolInCurrentAndHistoricalCaptures() throws Exception {
        Bundle oldPacket = packet();
        Object allowed = capture(oldPacket, false);
        assertTrue(raw(allowed).containsKey(FIX));
        assertEquals(Set.of(A), call("near", new Class<?>[]{Bundle.class}, oldPacket));
        set(smart, "quickMode", SmartCoordinator.QuickMode.DEFAULT);
        assertEquals(Set.of(), call("near", new Class<?>[]{Bundle.class}, oldPacket));
        for (boolean causal : new boolean[]{false, true}) {
            Object captured = capture(oldPacket, causal);
            SmartEngine.Frame frame = (SmartEngine.Frame)part(captured, "frame");
            assertTrue(frame.near().isEmpty()); assertFalse(raw(captured).containsKey(FIX));
            for (String prefix : List.of("w:", "b:", "r:")) {
                assertTrue(prefix, frame.signals().keySet().stream().anyMatch(key -> key.startsWith(prefix)));
                assertTrue(prefix, raw(captured).keySet().stream().anyMatch(key -> key.startsWith(prefix)));
            }
        }
        assertTrue("Filtering must not mutate historical Provider packets", oldPacket.getBoolean("locationEnabled"));
        assertNotNull(oldPacket.getParcelable("location"));
    }

    @Test public void systemLocationOffCannotBeOverruledByOldSmartModePacket() throws Exception {
        Bundle oldPacket = packet(); assertTrue(raw(capture(oldPacket, true)).containsKey(FIX));
        Shadows.shadowOf(fixture.context.getSystemService(LocationManager.class)).setLocationEnabled(false);
        assertEquals(Set.of(), call("near", new Class<?>[]{Bundle.class}, oldPacket));
        assertFalse(raw(capture(oldPacket, false)).containsKey(FIX));
        assertFalse(raw(capture(oldPacket, true)).containsKey(FIX));
        call("publish", new Class<?>[]{String.class}, "system location off");
        Bundle status = smart.status(); assertEquals("SMART", status.getString("quickCardMode"));
        assertFalse(status.getBoolean("systemLocationEnabled")); assertFalse(status.getBoolean("locationEnabled"));
    }

    @Test public void transientOffBetweenWritesAppliesOnlyFinalDefaultAndKeepsPhysicalSessionAndLearnedHistory() throws Exception {
        long now = SystemClock.elapsedRealtime();
        SmartEngine.Frame before = new SmartEngine.Frame(Map.of("w:retained", -50), Set.of(A), now, 9);
        ObservationLedger ledger = (ObservationLedger)get(smart, "observations");
        var saved = ledger.record("mode-preserved", A, before, System.currentTimeMillis(), false, false,
            new EvidenceIdentity("old-contact", "old-visit", "old-measure", "", EvidenceIdentity.Origin.PASSIVE));
        Object engine = get(smart, "engine"), daily = get(smart, "daily"), visits = get(smart, "visits");
        set(smart, "frame", before); set(smart, "tapFrame", before);
        set(smart, "tapRawDetails", raw(capture(packet(), false)));
        set(smart, "tapFrameAt", now - 1);
        // A real HCI freezes the wireless observation and its quiet-window commit.
        smart.nativeEvent(fixture.event("HCI", A)); fixture.idle();
        Runnable pending = (Runnable)get(smart, "pendingLearning"); assertNotNull(pending);
        long serial = (Long)get(smart, "tapSerial"), revision = (Long)get(smart, "modeRevision");
        long epoch = ((AtomicLong)get(smart, "learningEpoch")).get();
        Switches.intelligent = false; smart.toggle(fixture.context);
        Switches.defaults = true; Switches.intelligent = true; smart.toggle(fixture.context);
        assertEquals(revision + 2, get(smart, "modeRevision"));
        assertEquals("Enabled mode changes preserve the original learning observation", epoch,
            ((AtomicLong)get(smart, "learningEpoch")).get());
        assertEquals(true, get(smart, "modeChangePending")); assertEquals(false, get(smart, "modeDecisionReady"));
        fixture.idle();
        assertEquals(SmartCoordinator.QuickMode.DEFAULT, get(smart, "quickMode")); assertTrue(smart.enabled());
        assertEquals(serial, get(smart, "tapSerial")); assertEquals(true, get(smart, "rfActive"));
        assertNotEquals("已离场", ((RfSession)get(smart, "rfSession")).blocked(SystemClock.elapsedRealtime()));
        assertEquals(0, Broker.clears); assertEquals(0, Broker.unsubscribes);
        assertSame(pending, get(smart, "pendingLearning"));
        assertTrue(((SmartEngine.Frame)get(smart, "tapFrame")).near().isEmpty());
        assertFalse(((Map<?,?>)get(smart, "tapRawDetails")).containsKey(FIX));
        assertEquals(List.of(saved), ledger.visits); assertSame(engine, get(smart, "engine"));
        assertSame(daily, get(smart, "daily")); assertSame(visits, get(smart, "visits"));
        Bundle status = smart.status(); assertEquals("DEFAULT", status.getString("quickCardMode"));
        assertTrue(status.getBoolean("systemLocationEnabled")); assertFalse(status.getBoolean("locationEnabled"));
        Switches.defaults = false; smart.toggle(fixture.context); fixture.idle();
        assertEquals(SmartCoordinator.QuickMode.SMART, get(smart, "quickMode"));
        assertEquals(0, Broker.clears); assertEquals(true, get(smart, "rfActive"));
        assertEquals(List.of(saved), ledger.visits);
        assertTrue("New SMART evaluation may use a still-fresh system fix",
            raw(capture(packet(), false)).containsKey(FIX));
        fixture.settleSmart();
        assertEquals("The original pending observation still commits once", 2, ledger.visits.size());
        var learned = ledger.visits.stream().filter(row -> !row.recordId().equals(saved.recordId())).findFirst().orElseThrow();
        assertFalse(learned.frame().signals().isEmpty()); assertTrue(learned.frame().near().isEmpty());
        assertFalse(learned.rawDetails().containsKey(FIX));
        if (learned.contactEvidence() != null) assertFalse(learned.contactEvidence().rawDetails().containsKey(FIX));
        assertEquals(saved, ledger.visits.stream().filter(row -> row.recordId().equals(saved.recordId())).findFirst().orElseThrow());
    }

    @Test public void bothOffStopsPhysicalTakeoverAndClearsBrokerOnlyAfterFinalRead() throws Exception {
        Switches.defaults = false; Switches.intelligent = false; smart.toggle(fixture.context);
        assertEquals(0, Broker.clears); fixture.idle();
        assertEquals(SmartCoordinator.QuickMode.OFF, get(smart, "quickMode")); assertFalse(smart.enabled());
        assertFalse((Boolean)get(smart, "rfActive")); assertEquals(1, Broker.clears);
        assertEquals("已离场", ((RfSession)get(smart, "rfSession")).blocked(SystemClock.elapsedRealtime()));
    }

    @Test public void modeChangeRejectsOldAutomaticDeliveryWhileManualDeliveryRemainsNative() throws Exception {
        Review060RegressionTest.Card card = new Review060RegressionTest.Card(A);
        assertTrue(smart.deliverChoice(card));
        set(smart, "deliveryAid", A); set(smart, "deliveryTap", get(smart, "tapSerial"));
        set(smart, "expectedAuto", A); set(smart, "preparedAid", A);
        Switches.defaults = true; smart.toggle(fixture.context);
        assertFalse(smart.deliverChoice(card));
        assertEquals("", get(smart, "expectedAuto")); assertEquals("", get(smart, "preparedAid"));
        set(smart, "deliveryAid", "");
        assertTrue("Mode changes must not suppress unrelated native/manual card delivery", smart.deliverChoice(card));
    }
}
