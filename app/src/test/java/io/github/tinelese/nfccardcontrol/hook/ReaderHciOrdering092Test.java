package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Captured HCI timestamps can arrive out of order without retiring a newer paired contact. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
@LooperMode(LooperMode.Mode.PAUSED)
public class ReaderHciOrdering092Test {
    private static final String A = "0102030405", B = "060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    private Context context;
    private long sourceSequence, packetClock = 1000;

    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.config.putBoolean("enabled", true);
        Broker.config.putLong("generation", 0); Broker.config.putLong("pauseRevision", 0);
        Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B)));
        Broker.events = new ArrayList<>();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        reader = new ReaderRuntime(getClass().getClassLoader());
        set(reader, "context", context); set(reader, "initState", "初始化完成");
        set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
    }
    @After public void cleanup() { if (reader != null) assertTrue(reader.retire()); }

    private long now() { return SystemClock.elapsedRealtime(); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void advance(long millis) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis)); }
    private String contact() throws Exception { return get(reader, "ingressId") + ":" + get(reader, "physicalSession"); }
    private void field(boolean on) { reader.nativeField(on, now()); idle(); }
    private void source(String aid) throws Exception {
        Bundle source = new Bundle(); source.putString("contact", contact()); source.putString("aid", aid);
        source.putString("origin", "MANUAL"); source.putString("episode", "ordering:" + (++sourceSequence));
        source.putString("epoch", "wallet:ordering"); source.putLong("sequence", sourceSequence); source.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(source)));
    }
    private void hci(String aid, long capturedAt) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, new byte[]{4, 5, 6}, capturedAt); idle();
    }
    private void packet(int kind, byte[] data) {
        byte[] packet = Repair065Test.packet(kind, kind == 16 ? 0 : 3, data, packetClock);
        packetClock += 20000;
        reader.nativeVendor(packet.length, packet, now()); idle();
    }
    private void commands() { packet(9, new byte[]{0x52}); packet(9, new byte[]{0x60, 7}); }
    private Runnable pair(String aid) throws Exception {
        source(aid); commands(); hci(aid, now());
        Runnable pending = (Runnable)get(reader, "pendingTask");
        assertNotNull("A real target exchange must reach the quiet-window queue", pending);
        assertEquals(aid, get(reader, "pendingAid")); return pending;
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> profiles() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
    }
    private List<ReaderProfileMatcher.Event> phase() throws Exception {
        return ((ReaderRuntime.RequestTrace)get(reader, "associationTrace")).snapshot();
    }
    private long hciPublications() {
        return Broker.events.stream().filter(event -> "HCI".equals(event.getString("type"))).count();
    }
    private void assertCommitted(String aid, String expectedContact) throws Exception {
        advance(DailyLearning.QUIET_MS + 100);
        assertEquals(1, profiles().size());
        assertEquals(aid, profiles().get(0).aid()); assertEquals(expectedContact, profiles().get(0).contact());
        assertEquals(EvidenceIdentity.Origin.MANUAL, profiles().get(0).origin());
        assertNull(get(reader, "pendingTask"));
        assertFalse(((PowerManager.WakeLock)get(reader, "learningWakeLock")).isHeld());
        assertEquals(1, new org.json.JSONArray(context.getSharedPreferences("nfc_probe_reader_v1", 0)
            .getString("profiles", "[]")).length());
    }
    private void deliverOldAWhileBWaits(long capturedAt) throws Exception {
        String expectedContact = contact();
        field(false);
        Runnable pending = (Runnable)get(reader, "pendingTask");
        List<ReaderProfileMatcher.Event> expectedPhase = phase();
        assertFalse(expectedPhase.isEmpty());
        Map<String,Object> state = new LinkedHashMap<>();
        for (String name : List.of("nativeReader", "nativeHciAid", "nativeHciAt", "nativeHciSession",
                "nativeLastAt", "associationCutoff", "associationLastAt", "associationMeasurementId",
                "associationFirstBatch", "associationAwaitPhase", "associationControlled", "pendingSerial", "pendingData"))
            state.put(name, get(reader, name));
        long publications = hciPublications();
        hci(A, capturedAt);
        assertSame("An obsolete exchange must not cancel the scheduled B settlement", pending, get(reader, "pendingTask"));
        assertEquals(B, get(reader, "pendingAid")); assertEquals(expectedPhase, phase());
        for (var entry : state.entrySet()) assertEquals(entry.getKey(), entry.getValue(), get(reader, entry.getKey()));
        assertEquals("An obsolete target must not reach the wallet event bridge", publications, hciPublications());
        assertTrue(((PowerManager.WakeLock)get(reader, "learningWakeLock")).isHeld());
        assertCommitted(B, expectedContact);
    }

    @Test public void previousContactsDelayedHciKeepsCurrentBPhaseAndCommit() throws Exception {
        field(true); pair(A); long capturedAt = now(); field(false);
        advance(TapExplorer.MIN_OFF_MS + 1); field(true); pair(B);
        assertTrue(capturedAt < (Long)get(reader, "nativeStarted"));
        deliverOldAWhileBWaits(capturedAt);
    }
    @Test public void sameContactsEarlierHciKeepsNewerBPhaseAndCommit() throws Exception {
        field(true); advance(10); long capturedAt = now(); advance(10); pair(B);
        assertTrue(capturedAt >= (Long)get(reader, "nativeStarted"));
        assertTrue(capturedAt < (Long)get(reader, "nativeHciAt"));
        deliverOldAWhileBWaits(capturedAt);
    }
    @Test public void firstHciAtTheRfStartTimestampStillCommits() throws Exception {
        field(true); pair(B);
        assertEquals(get(reader, "nativeStarted"), get(reader, "nativeHciAt"));
        String expectedContact = contact(); field(false); assertCommitted(B, expectedContact);
    }
    @Test public void phaseBoundaryCannotLetAnOldTargetRetireTheFrozenBObservation() throws Exception {
        field(true); pair(A); long oldAt = now(); advance(10);
        source(B); hci(B, now()); packet(16, new byte[0]); commands();
        Runnable pending = (Runnable)get(reader, "pendingTask");
        assertNotNull(pending); assertEquals(B, get(reader, "pendingAid"));
        Object frozen = get(reader, "pendingData"), serial = get(reader, "pendingSerial");
        String expectedContact = contact();
        advance(10); packet(17, new byte[0]);
        assertSame("A trailing phase marker keeps the completed B observation", pending, get(reader, "pendingTask"));
        assertEquals("", get(reader, "nativeHciAid")); assertEquals(-1L, get(reader, "nativeHciAt"));
        assertEquals("Only the real trailing boundary remains in the new phase", 1, phase().size());
        assertEquals(17, phase().get(0).kind()); assertEquals(0, phase().get(0).command());
        long publications = hciPublications();
        hci(A, oldAt); hci(B, now());
        assertSame("The old A delivery must not make the next B exchange cancel frozen B", pending, get(reader, "pendingTask"));
        assertEquals(serial, get(reader, "pendingSerial")); assertEquals(frozen, get(reader, "pendingData"));
        assertEquals(B, get(reader, "nativeHciAid")); assertEquals(B, get(reader, "pendingAid"));
        assertEquals(publications + 1, hciPublications());
        field(false); assertCommitted(B, expectedContact);
    }
    @Test public void firstHciWithoutRfRemainsObservableAndTheNextRfLearnsNormally() throws Exception {
        hci(A, now());
        assertEquals(1, hciPublications()); assertEquals(A, get(reader, "nativeHciAid"));
        assertEquals(-1L, get(reader, "nativeStarted")); assertNull(get(reader, "pendingTask"));
        assertTrue(profiles().isEmpty()); assertTrue(((List<?>)get(reader, "observedProfiles")).isEmpty());
        assertNull(get(reader, "learningWakeLock"));
        advance(10); field(true);
        assertEquals("", get(reader, "nativeHciAid")); assertEquals(-1L, get(reader, "nativeHciAt"));
        pair(B); String expectedContact = contact(); field(false); assertCommitted(B, expectedContact);
    }
    private void changeCardAndCommit(long gap) throws Exception {
        field(true); Runnable oldPending = pair(A); long firstAt = now(); advance(gap);
        source(B); hci(B, now());
        assertEquals(firstAt + gap, get(reader, "nativeHciAt")); assertEquals(B, get(reader, "nativeHciAid"));
        assertNull("A real card change must retire the old target's quiet-window task", get(reader, "pendingTask"));
        assertTrue(phase().isEmpty()); assertEquals(Boolean.TRUE, get(reader, "associationAwaitPhase"));
        assertEquals(2, hciPublications());
        packet(16, new byte[0]); commands();
        Runnable replacement = (Runnable)get(reader, "pendingTask");
        assertNotNull("The new target's fresh protocol phase must pair normally", replacement);
        assertNotSame(oldPending, replacement); assertEquals(B, get(reader, "pendingAid"));
        String expectedContact = contact(); field(false); assertCommitted(B, expectedContact);
    }
    @Test public void sameTimestampCardChangeStillLearnsItsFreshPhase() throws Exception { changeCardAndCommit(0); }
    @Test public void newerCardChangeStillLearnsItsFreshPhase() throws Exception { changeCardAndCommit(10); }
}
