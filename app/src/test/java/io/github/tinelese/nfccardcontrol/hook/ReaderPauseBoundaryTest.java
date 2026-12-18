package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real provider writes and native RF/HCI learning, with no Activity or scene-name rules. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class ReaderPauseBoundaryTest {
    public static class Relay extends ContentProvider {
        static EnvironmentProvider target;
        static boolean omitPauseFields;
        public boolean onCreate() { return true; }
        @Override public Bundle call(String method, String arg, Bundle extras) {
            int old = Binder.getCallingUid(); ShadowBinder.setCallingUid(1027);
            try {
                Bundle result = target.call(method, arg, extras);
                if (omitPauseFields && method.equals("readerConfig")) { result.remove("pauseRevision"); result.remove("pausedAt"); }
                return result;
            }
            finally { ShadowBinder.setCallingUid(old); }
        }
        public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        public String getType(Uri u) { return null; }
        public Uri insert(Uri u, ContentValues v) { return null; }
        public int delete(Uri u, String s, String[] a) { return 0; }
        public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }
    private ReaderRuntime reader;
    private Handler worker;
    private Relay relay;
    private RefreshOwnershipTest walletFixture;
    private SmartCoordinator smart;
    private String aid;
    private long clock, sourceSequence;
    private static Object get(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(o);
    }
    private static void set(Object o, String name, Object value) throws Exception {
        Field f = o.getClass().getDeclaredField(name); f.setAccessible(true); f.set(o, value);
    }
    private void setupFlow(String id, boolean wallet) throws Exception {
        cleanup(); aid = id; clock = 1000; sourceSequence = 0; Relay.omitPauseFields = false;
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60)); Context c = RuntimeEnvironment.getApplication();
        if (wallet) { walletFixture = new RefreshOwnershipTest(); walletFixture.setup(); smart = (SmartCoordinator) get(walletFixture, "smart"); }
        for (String name : List.of(Contract.WALLET, Contract.NFC)) {
            PackageInfo p = new PackageInfo(); p.packageName = name;
            p.versionName = name.equals(Contract.NFC) ? "17" : Contract.WALLET_VERSION;
            p.setLongVersionCode(name.equals(Contract.NFC) ? 37 : Contract.WALLET_CODE);
            p.applicationInfo = new ApplicationInfo(); p.applicationInfo.packageName = name; p.applicationInfo.uid = 1027;
            shadowOf(c.getPackageManager()).installPackage(p);
        }
        c.getSharedPreferences("reader_config", 0).edit().clear().commit();
        c.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Relay.target = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        relay = Robolectric.buildContentProvider(Relay.class).create().get();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, relay);
        configure(true);
        startReader(c);
    }
    private void startReader(Context c) throws Exception {
        reader = new ReaderRuntime(getClass().getClassLoader());
        set(reader, "context", c); set(reader, "initState", "初始化完成");
        reader.startNative("pause boundary integration"); worker = (Handler) get(reader, "nativeWorker");
        shadowOf(worker.getLooper()).pause(); idle();
    }
    private void configure(boolean enabled) {
        Bundle b = new Bundle(); b.putBoolean("enabled", enabled);
        b.putStringArrayList("accessAids", new ArrayList<>(List.of(aid)));
        relay.call("readerConfigWrite", null, b);
    }
    private void idle() { shadowOf(worker.getLooper()).idle(); }
    private void advance(long millis) { shadowOf(worker.getLooper()).idleFor(Duration.ofMillis(millis)); }
    private int learned() throws Exception { return ((List<?>) get(reader, "profiles")).size(); }
    private void contact() throws Exception {
        reader.nativeField(true, SystemClock.elapsedRealtime()); idle();
        Bundle source = new Bundle(); source.putString("contact", get(reader, "ingressId") + ":" + get(reader, "physicalSession"));
        source.putString("aid", aid); source.putString("origin", "NATIVE_RESULT");
        source.putString("episode", "independent:" + (++sourceSequence)); source.putString("epoch", "test-wallet");
        source.putLong("sequence", sourceSequence); source.putLong("at", SystemClock.elapsedRealtime());
        relay.call("readerVisit", null, source);
        byte[] packet = Review060RegressionTest.maturePacket(clock); clock += 1000000;
        reader.nativeVendor(packet.length, packet, SystemClock.elapsedRealtime()); idle();
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, SystemClock.elapsedRealtime()); idle();
        reader.nativeField(false, SystemClock.elapsedRealtime()); idle();
        assertNotNull("Contact must first have a real pending protocol association", get(reader, "pendingTask"));
    }
    @After public void cleanup() {
        if (reader != null) { assertTrue(reader.retire()); reader = null; }
        if (walletFixture != null) { walletFixture.cleanup(); walletFixture = null; smart = null; }
    }
    @Test public void pauseResumeCancelsPendingAssociationWithoutDeletingMatureMemory() throws Exception {
        List<String> failures = new ArrayList<>();
        for (String id : List.of("0102030405", "A102030405")) for (long gap : new long[]{0, 400, 3000}) {
            setupFlow(id, false); contact(); advance(14000); assertEquals(1, learned());
            contact(); configure(false); ShadowSystemClock.advanceBy(Duration.ofMillis(gap)); configure(true);
            advance(14000);
            if (learned() != 1) failures.add(id + "/" + gap + ": pending observation survived pause");
            contact(); advance(14000);
            if (learned() != 2) failures.add(id + "/" + gap + ": resumed learning count=" + learned());
        }
        assertEquals("Pause semantics must hold independently of card identity and OFF/ON interval", List.of(), failures);
    }
    @Test public void committedWalletOffOnBeforeNativeWorkerDrainStillInterruptsLearning() throws Exception {
        setupFlow("0102030405", true); contact();
        RefreshOwnershipTest.Prefs.enabled = false; smart.toggle(RuntimeEnvironment.getApplication());
        shadowOf(Looper.getMainLooper()).idle(); // Finish the wallet setting operation while the native worker remains paused.
        RefreshOwnershipTest.Prefs.enabled = true; smart.toggle(RuntimeEnvironment.getApplication());
        shadowOf(Looper.getMainLooper()).idle(); advance(14000);
        assertEquals("The captured OFF must reach the native control boundary", 0, learned());
    }
    @Test public void damagedPauseClockInterruptsOnlyOutstandingContact() throws Exception {
        setupFlow("0102030405", false); contact(); advance(14000); assertEquals(1,learned());
        contact();
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("reader_config", 0);
        prefs.edit().putString("pausedAt", "broken").commit();
        set(reader, "checked", -1L); assertTrue(reader.enabled());
        long revision = prefs.getLong("pauseRevision",0);
        assertTrue(revision > 0); assertTrue(prefs.getLong("pausedAt",-1) >= 0);
        advance(14000); assertEquals(1,learned());
        contact(); advance(14000); assertEquals(2,learned());
        assertEquals(revision,prefs.getLong("pauseRevision",0));
    }
    @Test public void invalidPauseRevisionDoesNotBlockAnExplicitStop() throws Exception {
        setupFlow("0102030405", false); contact();
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("reader_config", 0);
        prefs.edit().putString("pauseRevision","bad").commit();
        configure(false); assertFalse(prefs.getBoolean("enabled",true));
        assertTrue(prefs.getLong("pauseRevision",0) > 0);
        configure(true); advance(14000); assertEquals(0,learned());
        contact(); advance(14000); assertEquals(1,learned());
    }
    @Test public void repeatedEnabledConfigurationDoesNotCancelLearning() throws Exception {
        setupFlow("A102030405", false); contact(); configure(true); configure(true); advance(14000);
        assertEquals(1, learned());
    }
    @Test public void prePauseCaptureCannotCreateAResumedContact() throws Exception {
        setupFlow("A102030405", false); long staleAt = SystemClock.elapsedRealtime();
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1)); configure(false); configure(true);
        set(reader, "checked", -1L); assertTrue(reader.enabled());
        reader.nativeField(true, staleAt); idle();
        assertEquals("A late old RF callback cannot establish a fresh contact", 0L, get(reader, "nativeOn"));
        reader.nativeField(true, SystemClock.elapsedRealtime()); idle(); assertEquals(1L, get(reader, "nativeOn"));
    }
    @Test public void firstReadInNewProcessDoesNotReusePreviousBootClockAsBarrier() throws Exception {
        setupFlow("0102030405", false); configure(false);
        RuntimeEnvironment.getApplication().getSharedPreferences("reader_config", 0).edit()
            .putLong("pausedAt", SystemClock.elapsedRealtime() + 1000000).commit();
        configure(true); long previousStarted = (Long)get(reader, "readerLearningStarted");
        assertTrue(reader.retire()); reader = null;
        // Separate runtime epochs have strictly ordered starts; Robolectric otherwise
        // constructs both processes at the same frozen elapsedRealtimeNanos value.
        ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        startReader(RuntimeEnvironment.getApplication());
        assertTrue((Long)get(reader, "readerLearningStarted") > previousStarted);
        assertTrue(reader.enabled()); assertEquals(-1L, get(reader, "observationFloor"));
        contact(); advance(14000); assertEquals(1, learned());
    }
    @Test public void incompleteControlSnapshotCannotKeepPendingLearningAlive() throws Exception {
        setupFlow("0102030405", false); contact(); Relay.omitPauseFields = true;
        set(reader, "checked", -1L); assertFalse(reader.enabled()); assertNull(get(reader, "pendingTask"));
        advance(14000); assertEquals(0, learned());
    }
}
