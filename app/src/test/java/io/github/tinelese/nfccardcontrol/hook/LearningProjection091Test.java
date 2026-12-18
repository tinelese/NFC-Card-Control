package io.github.tinelese.nfccardcontrol.hook;

import static org.junit.Assert.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowContentResolver;

/** A history read must not leave ordinary snapshots advertising an older protocol projection. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningProjection091Test {
    private static final String AID = "0102030405", CONTACT = "original-contact";
    private SmartCoordinator smart;
    private String recordId;
    private long wall;
    public static class Broker extends ContentProvider {
        static Bundle state;
        public boolean onCreate() { return true; }
        public Bundle call(String method, String arg, Bundle request) { return new Bundle(state); }
        public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        public String getType(Uri u) { return null; }
        public Uri insert(Uri u, ContentValues v) { return null; }
        public int delete(Uri u, String s, String[] a) { return 0; }
        public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }
    @Before public void setup() throws Exception {
        smart = new WalletRuntime(getClass().getClassLoader()).smart;
        Context context = RuntimeEnvironment.getApplication(); wall = System.currentTimeMillis();
        set("context", context); set("prefs", context.getSharedPreferences("projection-091", 0));
        set("salt", new byte[32]); set("worker", new Handler(Looper.getMainLooper())); set("enabled", true);
        set("cards", List.of(new SmartEngine.Card(AID, "Original card", true, "")));
        long now = SystemClock.elapsedRealtime();
        var identity = new EvidenceIdentity(CONTACT, "visit", "measurement", "", EvidenceIdentity.Origin.ASSOCIATION,
            Map.of("w:scene", "scan"));
        var frame = new SmartEngine.Frame(Map.of("w:scene", -50), Set.of(), now, 10, Map.of("w:scene", now));
        var ledger = (ObservationLedger)get("observations");
        recordId = LearningBrowserModel.observationId(ledger.record("original", AID, frame, wall, false, false, identity));
        Broker.state = authority(1, protocol(1));
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
    }
    private Object get(String name) throws Exception { Field f = SmartCoordinator.class.getDeclaredField(name); f.setAccessible(true); return f.get(smart); }
    private void set(String name, Object value) throws Exception { Field f = SmartCoordinator.class.getDeclaredField(name); f.setAccessible(true); f.set(smart, value); }
    private Bundle protocol(long revision) {
        Bundle row = new Bundle(); row.putString("id", "protocol:original"); row.putString("aid", AID);
        row.putString("contact", CONTACT); row.putString("source", "MANUAL"); row.putString("status", "active");
        row.putLong("wall", wall); row.putLong("lastSeen", wall); row.putLong("revision", revision);
        row.putBoolean("settled", true); row.putBoolean("trialEligible", false);
        row.putInt("eventCount", 2); row.putBoolean("eventsTruncated", true); return row;
    }
    private Bundle authority(long revision, Bundle... rows) {
        Bundle data = new Bundle(); data.putLong("readerLearningGeneration", 0); data.putLong("readerLearningRevision", revision);
        data.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(rows))); return data;
    }
    private Bundle read() {
        Bundle request = new Bundle(); request.putString("kind", "record"); request.putString("id", recordId);
        Bundle result = smart.learningRead(request); assertEquals("OK", result.getString("code")); return result.getBundle("row");
    }
    private Bundle recent() {
        return smart.status().<Bundle>getParcelableArrayList("learningRows").stream()
            .filter(row -> recordId.equals(row.getString("id"))).findFirst().orElseThrow();
    }
    @Test public void missingContextAndPendingTotalUseTheSameObservationWindow() throws Exception {
        DailyLearning daily = (DailyLearning) get("daily");
        var frame = new SmartEngine.Frame(Map.of(), Set.of(), SystemClock.elapsedRealtime(), 10);
        for (long time : List.of(wall - MemoryPolicy.OBSERVATION_MS - 10000, wall - 1000, wall + 86400000))
            daily.tentative.add(new DailyLearning.Observation(AID, frame, time));
        read();
        assertEquals(1, smart.status().getInt("tentative"));
        assertEquals(1, smart.status().getLong("missingLearningContext"));
        assertEquals(3, daily.tentative.size());
    }

    @Test public void reviewQueueCountsOnlyConflictsAndOrdinaryHistoryRemainsBrowsable() {
        ArrayList<Bundle> originals = new ArrayList<>();
        for (int i = 0; i < 48; i++) {
            Bundle row = protocol(4);
            if (i != 0) {
                row.putString("id", "protocol:observation-" + i);
                row.putString("contact", "contact-" + i);
            }
            row.putBoolean("settled", false);
            row.putString("source", i % 2 == 0 ? "MODEL" : "UNATTRIBUTED");
            originals.add(row);
        }
        Bundle conflict = protocol(4);
        conflict.putString("id", "protocol:quarantined");
        conflict.putString("contact", "conflict-contact");
        conflict.putString("status", "quarantined");
        originals.add(conflict);
        Bundle withdrawn = new Bundle(conflict);
        withdrawn.putString("id", "protocol:withdrawn");
        withdrawn.putString("status", "withdrawn");
        originals.add(withdrawn);
        Broker.state = authority(4, originals.toArray(new Bundle[0]));
        Bundle query = new Bundle();
        query.putString("kind", "group"); query.putString("id", "pending");
        Bundle queue = smart.learningRead(query);
        assertEquals("OK", queue.getString("code"));
        assertEquals(1, queue.getInt("total"));
        assertEquals("protocol:quarantined", queue.<Bundle>getParcelableArrayList("rows").get(0).getString("id"));
        assertEquals(queue.getInt("total"), smart.status().getInt("browserPendingCount"));
        assertEquals(0, smart.status().getInt("browserRadioReviewCount"));
        assertEquals(1, smart.status().getInt("browserProtocolReviewCount"));
        assertEquals("协议观察待佐证", read().getString("protocolSummary"));
        query.putString("id", "protocol");
        assertEquals(50, smart.learningRead(query).getInt("total"));
    }

    @Test public void newerProtocolReadPublishesMatchingRecentMetadataWithoutAnotherRfEvent() {
        long observationRevision = read().getLong("revision");
        assertEquals(1, recent().getLong("protocolRefRevision"));
        Broker.state = authority(2, protocol(2));
        Bundle detail = read(); assertEquals(observationRevision, detail.getLong("revision"));
        assertEquals(2, detail.getLong("protocolRefRevision")); assertEquals(2, recent().getLong("protocolRefRevision"));
        assertEquals(2, recent().getLong("protocolHistoryRevision")); assertEquals(0, recent().getLong("protocolHistoryGeneration"));
        assertFalse(smart.status().containsKey("readerLearningRows"));
    }
    @Test public void completeRemovalIsPublishedWithNewProjectionAndUnchangedObservation() {
        Bundle original = read(); Broker.state = authority(2);
        Bundle detail = read(), summary = recent();
        assertEquals(original.getLong("revision"), detail.getLong("revision"));
        assertFalse(detail.containsKey("protocolRefId")); assertFalse(summary.containsKey("protocolRefId"));
        assertEquals(2, summary.getLong("protocolHistoryRevision")); assertEquals(2, detail.getLong("protocolHistoryRevision"));
        assertEquals("Wi-Fi 线索 1", summary.getString("summary"));
    }
    @Test public void sameAuthorityReadDoesNotRebuildRecentSnapshotRepeatedly() {
        read(); ArrayList<Bundle> published = smart.status().getParcelableArrayList("learningRows");
        for (int i = 0; i < 8; i++) read();
        assertSame("Unchanged authority needs no extra publication or list allocation", published,
            smart.status().getParcelableArrayList("learningRows"));
    }
}
