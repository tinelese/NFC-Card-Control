package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Optional native metadata must remain separate from RF, candidates and learning. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class NativeReaderObservationFlowTest {
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config, status;
        static int reports, fullReads, switchReads;
        static boolean failConfig;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerConfig".equals(method)) fullReads++;
            if ("readerEnabled".equals(method)) switchReads++;
            if (("readerConfig".equals(method) || "readerEnabled".equals(method)) && failConfig) throw new IllegalStateException("diagnostic broker unavailable");
            if ("readerStatus".equals(method)) { status = new Bundle(extras); reports++; }
            if ("readerEnabled".equals(method)) { Bundle b=new Bundle(); b.putBoolean("enabled",config.getBoolean("enabled")); return b; }
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    private Context context;
    private static Object get(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
    private void publish() throws Exception {
        set(reader, "publishedAt", -1L); Method method = ReaderRuntime.class.getDeclaredMethod("publish"); method.setAccessible(true); method.invoke(reader);
    }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void flush() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1100)); }
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context = RuntimeEnvironment.getApplication(); context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.config.putBoolean("enabled", true);
        Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of("0102030405")));
        Broker.status = new Bundle(); Broker.reports = 0; Broker.fullReads=0; Broker.switchReads=0; Broker.failConfig = false;
        var provider = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context); set(reader, "initState", "初始化完成");
        set(reader, "nativeWorker", new Handler(Looper.getMainLooper())); assertTrue(reader.enabled());
        reader.extraHooks("已安装=EEAction,SE-AID,SE-Tech,SE-Protocol,PollingFrame · 缺失=无"); publish();
    }
    @After public void cleanup() { if (reader != null) assertTrue(reader.retire()); }
    @Test public void installedHooksWithoutHardwareCallbacksKeepAllCountsZero() {
        assertTrue(Broker.status.getString("readerExtraHooks").contains("已安装=EEAction"));
        assertTrue(Broker.status.getString("readerExtraStatus").contains("尚未收到"));
        assertEquals(0, Broker.status.getLong("nativeEeActions")); assertEquals(0, Broker.status.getLong("nativePollingFrames"));
    }
    @Test public void optionalMetadataNeverFetchesFullLearningConfiguration() {
        int before=Broker.fullReads;
        reader.nativeEeAction(134,0,new byte[]{1,2,3,4,5},null,SystemClock.elapsedRealtime());
        idle(); flush();
        assertEquals(before,Broker.fullReads); assertTrue(Broker.switchReads>0);
    }
    @Test public void briefCallbackBurstFlushesOnceWithoutRequiringAnotherTap() throws Exception {
        String result = (String)get(reader, "result"); int before = Broker.reports;
        for (int i = 0; i < 8; i++) reader.nativeEeAction(134, 0, new byte[]{1,2,3,4,5}, null, SystemClock.elapsedRealtime());
        idle(); assertEquals(before, Broker.reports); assertNotNull(get(reader, "extraFlushTask"));
        flush(); assertEquals(before + 1, Broker.reports); assertEquals(8, Broker.status.getLong("nativeEeActions"));
        assertNull(get(reader, "extraFlushTask")); assertEquals(result, get(reader, "result"));
        flush(); assertEquals(before + 1, Broker.reports);
    }
    @Test public void fullPublicationCancelsTheNowRedundantFlushWithoutLosingTheNextBurst() throws Exception {
        reader.nativeEeAction(134,0,new byte[]{1,2,3,4,5},null,SystemClock.elapsedRealtime());
        idle();
        Runnable pending = (Runnable)get(reader,"extraFlushTask");
        Handler handler = (Handler)get(reader,"nativeWorker");
        assertNotNull(pending);
        publish();
        assertFalse(handler.hasCallbacks(pending));
        assertEquals(1, Broker.status.getLong("nativeEeActions"));
        reader.nativeEeAction(134,0,new byte[]{1,2,3,4,5},null,SystemClock.elapsedRealtime());
        idle(); flush();
        assertEquals(2, Broker.status.getLong("nativeEeActions"));
    }
    @Test public void callbackArraysAreFrozenAndOnlyScalarMetadataLeavesTheProcess() {
        byte[] aid = {1,2,3,4,5}, data = {(byte)0xde,(byte)0xad,(byte)0xbe,(byte)0xef};
        reader.nativeEeAction(134, 240, aid, data, SystemClock.elapsedRealtime()); Arrays.fill(aid, (byte)0); Arrays.fill(data, (byte)0);
        idle(); flush();
        assertTrue(Broker.status.getString("readerExtraStatus").contains("访问集匹配=1"));
        for (String key : Broker.status.keySet()) if (key.startsWith("nativeExtra") || key.startsWith("nativeEe") || key.startsWith("readerExtra")) {
            Object value = Broker.status.get(key); assertTrue(value instanceof String || value instanceof Long);
            assertFalse(String.valueOf(value).contains("0102030405")); assertFalse(String.valueOf(value).contains("DEADBEEF"));
        }
    }
    @Test public void pollingRfMetadataCannotBeginAContactOrProvideALabel() throws Exception {
        String result = (String)get(reader, "result");
        byte[] packet = NativeReaderObservationsTest.packet(0, 0xffffffffL, 255, new byte[]{1});
        reader.nativePollingFrames(packet.length, packet, SystemClock.elapsedRealtime()); packet[6] = 0;
        reader.nativeSeSelected(1, -1, new byte[]{1,2,3,4,5}, SystemClock.elapsedRealtime()); idle(); flush();
        assertEquals(1, Broker.status.getLong("nativePollingFrames")); assertEquals(1, Broker.status.getLong("nativeEeSelections"));
        assertFalse((Boolean)get(reader, "rawFieldOn")); assertEquals(0L, get(reader, "physicalSession"));
        assertEquals(0L, get(reader, "hciEvents")); assertEquals(0L, get(reader, "observations")); assertEquals(0L, get(reader, "matches"));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty()); assertTrue(((List<?>)get(reader, "observedProfiles")).isEmpty());
        assertTrue(((ProtocolTrace)get(reader, "protocolTrace")).snapshot().isEmpty());
        assertTrue(((Map<?,?>)get(reader, "candidateScores")).isEmpty()); assertEquals("", get(reader, "nativeScene"));
        assertEquals(result, get(reader, "result"));
        assertTrue(context.getSharedPreferences("nfc_probe_reader_v1", 0).getAll().isEmpty());
    }
    @Test public void disabledModuleDoesNotCollectOptionalCallbacks() throws Exception {
        Broker.config.putBoolean("enabled", false); set(reader, "checked", -1L); assertFalse(reader.enabled());
        reader.nativeEeAction(134, 0, new byte[]{1,2,3,4,5}, null, SystemClock.elapsedRealtime());
        byte[] packet = NativeReaderObservationsTest.packet(1, 10, 2, new byte[]{0x26});
        reader.nativePollingFrames(packet.length, packet, SystemClock.elapsedRealtime()); idle(); flush();
        assertEquals(0, Broker.status.getLong("nativeEeActions")); assertEquals(0, Broker.status.getLong("nativePollingFrames"));
        assertNull(get(reader, "extraFlushTask"));
    }
    @Test public void optionalQueueAndPayloadsAreBoundedWithoutBlockingCoreIngress() throws Exception {
        for (int i = 0; i < 40; i++) reader.nativeEeAction(134, 1, null, null, SystemClock.elapsedRealtime());
        idle(); flush(); assertEquals(32, Broker.status.getLong("nativeEeActions"));
        assertTrue(Broker.status.getString("readerExtraStatus").contains("队列略过=8"));
        reader.nativeEeAction(134, 0, new byte[33], new byte[513], SystemClock.elapsedRealtime());
        reader.nativePollingFrames(4097, new byte[4097], SystemClock.elapsedRealtime()); idle(); flush();
        assertEquals(2, Broker.status.getLong("nativeExtraMalformed")); assertEquals(0L, get(reader, "nativeMalformed"));
    }
    @Test public void retirementCancelsPendingDiagnosticFlush() {
        int before = Broker.reports;
        reader.nativeSeSelected(2, 1, null, SystemClock.elapsedRealtime()); idle();
        assertTrue(reader.retire()); reader = null; flush(); assertEquals(before, Broker.reports);
    }
    @Test public void optionalConfigFailureCannotCancelPendingLearningOrResetAssociationTrace() throws Exception {
        reader.nativeField(true, SystemClock.elapsedRealtime()); idle();
        byte[] first = Repair065Test.packet(9, 3, new byte[]{0x52}, 1000);
        byte[] second = Repair065Test.packet(9, 3, new byte[]{0x60, 0}, 21000);
        reader.nativeVendor(first.length, first, SystemClock.elapsedRealtime());
        reader.nativeVendor(second.length, second, SystemClock.elapsedRealtime());
        reader.nativeTransaction(new byte[]{1,2,3,4,5}, SystemClock.elapsedRealtime()); idle();
        Object pending = get(reader, "pendingTask"); assertNotNull(pending);
        var trace = ((ReaderRuntime.RequestTrace)get(reader, "associationTrace")).snapshot(); assertFalse(trace.isEmpty());
        Object session = get(reader, "physicalSession"), result = get(reader, "result");
        // Expire the old core configuration cache without running queued handlers;
        // otherwise the pre-fix enabled() path would never read the failing provider.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1001));
        Broker.failConfig = true;
        reader.nativeEeAction(134, 0, new byte[]{1,2,3,4,5}, null, SystemClock.elapsedRealtime()); idle(); flush();
        assertSame(pending, get(reader, "pendingTask")); assertEquals("0102030405", get(reader, "pendingAid"));
        assertEquals(trace, ((ReaderRuntime.RequestTrace)get(reader, "associationTrace")).snapshot());
        assertEquals(session, get(reader, "physicalSession")); assertTrue((Boolean)get(reader, "rawFieldOn"));
        assertEquals(result, get(reader, "result")); assertNull(get(reader, "extraFlushTask"));
        Broker.failConfig = false;
    }
    @Test public void disablingBeforeTheDelayedFlushDoesNotPublishUsingCachedPermission() throws Exception {
        int before = Broker.reports;
        reader.nativeSeSelected(2, 1, null, SystemClock.elapsedRealtime()); idle(); assertNotNull(get(reader, "extraFlushTask"));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(100)); Broker.config.putBoolean("enabled", false);
        flush(); assertEquals(before, Broker.reports); assertFalse((Boolean)get(reader, "extraDirty"));
        // The diagnostics-only check must not change the core's cached switch state.
        assertTrue((Boolean)get(reader, "enabled")); assertNull(get(reader, "extraFlushTask"));
    }
}
