package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Field;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class PowerShortcutFlowTest {
    public static class Broker extends ContentProvider {
        static boolean enabled; static Bundle status; static int writes;
        public boolean onCreate() { return true; }
        public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("shortcutStatus")) { writes++; status = new Bundle(extras); return new Bundle(); }
            Bundle result = new Bundle(); result.putBoolean("enabled", enabled); return result;
        }
        public Cursor query(Uri u,String[] p,String s,String[] a,String o) { return null; }
        public String getType(Uri u) { return null; }
        public Uri insert(Uri u, ContentValues v) { return null; }
        public int delete(Uri u,String s,String[] a) { return 0; }
        public int update(Uri u,ContentValues v,String s,String[] a) { return 0; }
    }
    private PowerShortcutRuntime runtime;
    private Context context;
    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication(); Broker.enabled = true; Broker.status = new Bundle();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, Robolectric.buildContentProvider(Broker.class).create().get());
        ActivityInfo activity = new ActivityInfo(); activity.packageName = Contract.APP; activity.name = WalletShortcut.ACTIVITY;
        activity.enabled = true; activity.applicationInfo = context.getApplicationInfo();
        shadowOf(context.getPackageManager()).addOrUpdateActivity(activity);
        runtime = new PowerShortcutRuntime(context, "dispatch"); drain();
        assertTrue(Broker.status.getBoolean("available")); assertTrue(Broker.status.getBoolean("enabled"));
    }
    private void drain() throws Exception {
        Field field = PowerShortcutRuntime.class.getDeclaredField("worker"); field.setAccessible(true);
        shadowOf(((Handler) field.get(runtime)).getLooper()).idle();
    }
    @After public void cleanup() { if (runtime != null) runtime.close(); }
    @Test public void relatedBurstPublishesOnceInItsFirstQueueSlotWithLatestCounters() throws Exception {
        runtime.close();
        var looper = Looper.getMainLooper();
        runtime = new PowerShortcutRuntime(context, "dispatch", looper);
        drain();
        int before = Broker.writes;
        Intent wallet = new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET);
        runtime.redirect(wallet);
        int[] atMarker = {-1};
        new Handler(looper).post(() -> atMarker[0] = Broker.writes - before);
        for (int i = 1; i < 100; i++) runtime.redirect(wallet);
        drain();
        assertEquals(1, atMarker[0]);
        assertEquals(before + 1, Broker.writes);
        assertEquals(100, Broker.status.getLong("related"));
        runtime.redirect(wallet); drain();
        assertEquals(before + 2, Broker.writes);
        assertEquals(101, Broker.status.getLong("redirects"));
    }

    @Test public void unrelatedApplicationLaunchesDoNotScheduleDiagnosticIpc() throws Exception {
        int before = Broker.writes;
        for (int i=0;i<500;i++) {
            Intent other = new Intent(Intent.ACTION_MAIN).setPackage("com.example.other");
            assertSame(other, runtime.redirect(other));
        }
        Field field = PowerShortcutRuntime.class.getDeclaredField("worker"); field.setAccessible(true);
        shadowOf(((Handler)field.get(runtime)).getLooper()).idleFor(java.time.Duration.ofSeconds(10));
        assertEquals(before, Broker.writes);
        runtime.redirect(new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET)); drain();
        assertEquals(501, Broker.status.getLong("calls"));
    }
    @Test public void closingShortcutDoesNotQuitSharedCollectorLooperOrCancelItsTasks() throws Exception {
        runtime.close();
        HandlerThread shared = new HandlerThread("test-collector"); shared.start();
        try {
            runtime = new PowerShortcutRuntime(context,"dispatch",shared.getLooper()); drain();
            Handler collector = new Handler(shared.getLooper()); int[] ran = {0};
            collector.postDelayed(() -> ran[0]++,100);
            runtime.close();
            shadowOf(shared.getLooper()).idleFor(java.time.Duration.ofMillis(100));
            assertEquals(1,ran[0]); assertTrue(collector.post(() -> ran[0]++));
            shadowOf(shared.getLooper()).idle(); assertEquals(2,ran[0]);
        } finally { shared.quitSafely(); }
    }
    @Test public void implicitPowerLaunchIsRewrittenOnlyOnceAcrossDispatchLayers() throws Exception {
        Intent nativeIntent = new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET);
        Intent redirected = runtime.redirect(nativeIntent, "startActivityAsUser");
        assertEquals(WalletShortcut.ACTIVITY, redirected.getComponent().getClassName());
        assertSame(redirected, runtime.redirect(redirected, "obtainStarter"));
        Field reporting = PowerShortcutRuntime.class.getDeclaredField("worker"); reporting.setAccessible(true);
        shadowOf(((Handler)reporting.get(runtime)).getLooper()).idleFor(java.time.Duration.ofSeconds(2));
        drain(); assertEquals(1, Broker.status.getLong("matches")); assertEquals(1, Broker.status.getLong("redirects"));
        Field count = PowerShortcutRuntime.class.getDeclaredField("calls"); count.setAccessible(true);
        assertEquals(2, ((java.util.concurrent.atomic.AtomicLong)count.get(runtime)).get());
        // The redirected second dispatch is unrelated to Xiaomi. It increments only
        // the local counter, without waking a worker to refresh diagnostics.
        assertTrue(Broker.status.getLong("calls") >= 1 && Broker.status.getLong("calls") <= 2);
        assertEquals(1, Broker.status.getLong("related"));
        assertTrue(Broker.status.getString("routes").contains("implicit"));
    }
    @Test public void unmatchedSmartCardRequestIsVisibleWithoutRedirectingIt() throws Exception {
        Intent rf = new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET).putExtra("event_source", "key_rf_on");
        assertSame(rf, runtime.redirect(rf)); drain();
        assertEquals(1, Broker.status.getLong("related")); assertEquals(0, Broker.status.getLong("matches"));
        assertTrue(Broker.status.getString("routes").contains("match=false"));
    }
    @Test public void disablingPreferenceRestoresNativeLaunchAndCloseStopsRedirection() throws Exception {
        Broker.enabled = false;
        context.getContentResolver().notifyChange(Uri.parse("content://" + EnvironmentProvider.AUTHORITY + "/shortcut"), null);
        drain(); Intent nativeIntent = new Intent(WalletShortcut.DOUBLE_CLICK);
        assertSame(nativeIntent, runtime.redirect(nativeIntent)); drain();
        assertEquals(1, Broker.status.getLong("matches")); assertEquals(0, Broker.status.getLong("redirects"));
        runtime.close(); assertSame(nativeIntent, runtime.redirect(nativeIntent));
    }
}
