package io.github.tinelese.nfccardcontrol.hook;

import static org.junit.Assert.*;
import android.os.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

/** Real coordinator entry points, with its owner on the controlled test looper. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class SmartLearningBrowserFlowTest {
    SmartCoordinator smart; SmartEngine engine; ObservationLedger ledger;
    public static class ClearBroker extends ContentProvider {
        private long generation;
        @Override public boolean onCreate() { return true; }
        @Override public Bundle call(String method, String arg, Bundle request) {
            if (method.equals("readerClear")) generation = request.getLong("generation");
            Bundle reply = new Bundle(); reply.putString("code", "OK");
            reply.putLong("readerGeneration", generation); reply.putLong("readerLearningGeneration", generation);
            reply.putLong("readerClearGeneration", generation); reply.putBoolean("readerClearPending", false);
            reply.putString("readerClearCode", "OK"); return reply;
        }
        @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String s, String[] a) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String s, String[] a) { return 0; }
    }
    @Before public void setup() throws Exception {
        smart = new WalletRuntime(getClass().getClassLoader()).smart;
        set("context", RuntimeEnvironment.getApplication());
        set("prefs", RuntimeEnvironment.getApplication().getSharedPreferences("browser-flow", 0));
        set("salt", new byte[32]); set("worker", new Handler(Looper.getMainLooper()));
        set("enabled", true); set("rfActive", false);
        set("cards", List.of(new SmartEngine.Card("A", "北门", true, ""), new SmartEngine.Card("B", "另一张", true, "")));
        engine = (SmartEngine) get("engine"); ledger = (ObservationLedger) get("observations");
    }
    private void set(String name, Object value) throws Exception { Field f = SmartCoordinator.class.getDeclaredField(name); f.setAccessible(true); f.set(smart, value); }
    private Object get(String name) throws Exception { Field f = SmartCoordinator.class.getDeclaredField(name); f.setAccessible(true); return f.get(smart); }
    private void save() throws Exception { Method m = SmartCoordinator.class.getDeclaredMethod("save"); m.setAccessible(true); m.invoke(smart); }
    private ObservationLedger.Visit add(String suffix, boolean sample) {
        long now = SystemClock.elapsedRealtime(), wall = System.currentTimeMillis();
        String key = "w:" + suffix;
        var frame = new SmartEngine.Frame(Map.of(key, -50), Set.of(), now, 9, Map.of(key, now));
        var identity = new EvidenceIdentity("contact-" + suffix, "visit-" + suffix, "measurement-" + suffix,
            "", EvidenceIdentity.Origin.ASSOCIATION, Map.of(key, "scan-" + suffix));
        var visit = ledger.record("row-" + suffix, "A", frame, wall, false, false, identity,
            Map.of(key, Map.of("ssid", "NorthGate-WiFi", "bssid", "32:84:6A:91:0F:C2")));
        if (sample) engine.learn("A", frame, wall, true, false, false, identity);
        return visit;
    }
    private Bundle read(String kind, String id) {
        Bundle request = new Bundle(); request.putString("kind", kind); request.putString("id", id); return smart.learningRead(request);
    }
    private Bundle action(String id, String action, long revision) {
        Bundle request = new Bundle(); request.putString("id", id); request.putString("action", action); request.putLong("revision", revision);
        return smart.learningAction(request);
    }
    @Test public void fullRawDetailsStayOutOfRecentMetadataAndRemainReadableAfterRevoke() throws Exception {
        var visit = add("original", true); save();
        String id = LearningBrowserModel.observationId(visit);
        Bundle before = read("record", id); assertEquals("OK", before.getString("code"));
        Bundle row = before.getBundle("row"); assertTrue(row.containsKey("clues"));
        assertTrue(UiBundleText.text(row).contains("32:84:6A:91:0F:C2"));
        Bundle revoked = action(id, "revoke", row.getLong("revision")); assertEquals("OK", revoked.getString("code"));
        assertTrue(engine.samples.isEmpty()); assertEquals("revoked", revoked.getBundle("row").getString("status"));
        Bundle group = read("group", "radio"); assertEquals(1, group.getInt("total")); assertEquals(0, group.getInt("activeCount"));
        Bundle metadata = group.<Bundle>getParcelableArrayList("rows").get(0); assertFalse(metadata.containsKey("clues"));
        assertEquals("OK", read("record", id).getString("code"));
        Bundle restored = action(id, "restore", revoked.getBundle("row").getLong("revision"));
        assertEquals("OK", restored.getString("code")); assertEquals(1, engine.samples.size());
        assertEquals(visit.wall(), engine.samples.get(0).time()); assertFalse(engine.samples.get(0).settled());
    }
    @Test public void firstZeroRevisionObservationCanBeRevokedWithoutTraining() {
        var visit = add("first", false); assertEquals(0, visit.revision());
        Bundle reply = action(LearningBrowserModel.observationId(visit), "revoke", 0);
        assertEquals("OK", reply.getString("code")); assertEquals(ObservationLedger.State.REVOKED, ledger.find(visit.recordId()).state());
        assertTrue(engine.samples.isEmpty());
    }
    @Test public void historicalRowsBeyondRecentLimitRemainReachableAndClearInvalidatesIds() throws Exception {
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(ClearBroker.class).create().get());
        var first = add("0", false);
        for (int i = 1; i < 40; i++) add(Integer.toString(i), false);
        save(); assertEquals(40, read("group", "radio").getInt("total"));
        assertEquals("OK", read("record", LearningBrowserModel.observationId(first)).getString("code"));
        long generation = read("group", "radio").getLong("learningGeneration");
        smart.clearLearningResult(); Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals("NOT_FOUND", read("record", LearningBrowserModel.observationId(first)).getString("code"));
        assertTrue(read("group", "radio").getLong("learningGeneration") > generation);
    }
    @Test public void activeRfAndStaleRevisionDoNotMutateRecords() throws Exception {
        var visit = add("protected", true); save(); String id = LearningBrowserModel.observationId(visit);
        long revision = read("record", id).getBundle("row").getLong("revision");
        set("rfActive", true); assertEquals("BUSY", action(id, "revoke", revision).getString("code"));
        set("rfActive", false); assertEquals("STALE", action(id, "revoke", revision + 5).getString("code"));
        assertTrue(ledger.find(visit.recordId()).isActive()); assertEquals(1, engine.samples.size());
    }
    @Test public void collectorFactsRequireExactObservedTimeAndMeasurementIdentity() throws Exception {
        long now = SystemClock.elapsedRealtime(); String rawKey = "w:32:84:6A:91:0F:C2";
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), measurements = new Bundle(), details = new Bundle();
        packet.putLong("at", now); signals.putInt(rawKey, -50); times.putLong(rawKey, now); measurements.putString(rawKey, "scan-real");
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times); packet.putBundle("signalMeasurements", measurements);
        Bundle row = RawEnvironmentDetails.create(now, "scan-real"); RawEnvironmentDetails.put(row, "ssid", "Exact Wi-Fi");
        RawEnvironmentDetails.put(row, "bssid", "32:84:6A:91:0F:C2"); details.putBundle(rawKey, row); packet.putBundle("signalDetails", details);
        Method capture = SmartCoordinator.class.getDeclaredMethod("capturePacket", Bundle.class, Set.class, long.class); capture.setAccessible(true);
        Object valid = capture.invoke(smart, packet, Set.of(), now);
        Method facts = valid.getClass().getDeclaredMethod("rawDetails"); facts.setAccessible(true);
        Map<?,?> frozen = (Map<?,?>) facts.invoke(valid); assertEquals(1, frozen.size());
        row.putString("ssid", "Later Wi-Fi"); row.putString("measurementId", "different");
        assertTrue(frozen.toString().contains("Exact Wi-Fi"));
        assertTrue(((Map<?,?>)facts.invoke(capture.invoke(smart, packet, Set.of(), now))).isEmpty());
    }
    private static final class UiBundleText {
        static String text(Bundle row) {
            StringBuilder out = new StringBuilder();
            for (String key : row.keySet()) {
                Object value = row.get(key);
                if (value instanceof Bundle child) out.append(text(child));
                else if (value instanceof ArrayList<?> list) for (Object item : list) out.append(item instanceof Bundle b ? text(b) : item);
                else out.append(value);
            }
            return out.toString();
        }
    }
}
