package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.ActivityInfo;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.telephony.CellInfo;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.WalletShortcut;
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

/** Native observation ordering and lifecycle failures; no Activity or radio throttling. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class BackgroundLifecycle0813Test {
    public static class Broker extends ContentProvider {
        static int reads, writes;
        static boolean enabled, fail;
        static Runnable duringRead;
        public boolean onCreate() { return true; }
        public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("shortcutStatus")) { writes++; return new Bundle(); }
            reads++;
            Runnable action = duringRead; duringRead = null;
            if (action != null) action.run();
            if (fail) throw new IllegalStateException("Provider temporarily unavailable");
            Bundle out = new Bundle(); out.putBoolean("enabled", enabled); return out;
        }
        public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        public String getType(Uri u) { return null; }
        public Uri insert(Uri u, ContentValues v) { return null; }
        public int delete(Uri u, String s, String[] a) { return 0; }
        public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }
    private PowerShortcutRuntime shortcut;
    private HandlerThread shared;
    private SystemEnvironment collector;
    private Context context;
    private static Object get(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    @Before public void setup() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300)); context = RuntimeEnvironment.getApplication();
        Broker.reads = Broker.writes = 0; Broker.enabled = true; Broker.fail = false; Broker.duringRead = null;
    }
    @After public void cleanup() throws Exception {
        if (shortcut != null) shortcut.close();
        if (shared != null) shared.quitSafely();
        if (collector != null) {
            try { collector.retire(); } catch (IllegalArgumentException ignored) {}
            // A baseline failure must not leave the test's old worker alive.
            ((Handler) get(collector, "handler")).removeCallbacksAndMessages(null);
            ((HandlerThread) get(collector, "thread")).quitSafely();
        }
    }
    private Bundle cells(List<CellInfo> cells) {
        Bundle signals = new Bundle(), times = new Bundle(), out = new Bundle();
        CellEnvironment.read(cells, signals, times, out, SystemClock.elapsedRealtime(), "callback");
        out.putBundle("signals", signals); out.putBundle("times", times); return out;
    }
    @Test public void duplicateCellsCannotEvictAnotherIdentityOrInflateCount() {
        long now = SystemClock.elapsedRealtime(); List<CellInfo> values = new ArrayList<>();
        for (int i = 0; i < 40; i++) values.add(CellCallbackFlowTest.cell(now - 2000, 1, -80));
        values.add(CellCallbackFlowTest.cell(now - 100, 2, -100));
        Bundle out = cells(values);
        assertEquals(2, out.getInt("cellCount"));
        assertEquals(Set.of("t:lte:460:00:1:1", "t:lte:460:00:1:2"), out.getBundle("signals").keySet());
    }
    @Test public void olderStrongRowCannotOverwriteNewerWeakMeasurement() {
        long now = SystemClock.elapsedRealtime();
        CellInfo recent = CellCallbackFlowTest.cell(now - 100, 1, -110), old = CellCallbackFlowTest.cell(now - 2000, 1, -70);
        for (List<CellInfo> input : List.of(List.of(recent, old), List.of(old, recent))) {
            Bundle out = cells(input);
            assertEquals(-110, out.getBundle("signals").getInt("t:lte:460:00:1:1"));
            assertEquals(now - 100, out.getBundle("times").getLong("t:lte:460:00:1:1"));
            assertEquals(1, out.getInt("cellCount"));
        }
    }
    @Test public void capacityKeepsFreshMeasurementsRegardlessOfInputOrder() {
        long now = SystemClock.elapsedRealtime(); List<CellInfo> values = new ArrayList<>();
        for (int i = 1; i <= 20; i++) values.add(CellCallbackFlowTest.cell(now - 20000 + i * 100, i, -80));
        Bundle out = cells(values); assertEquals(16, out.getInt("cellCount"));
        assertTrue(out.getBundle("signals").containsKey("t:lte:460:00:1:20"));
        assertFalse(out.getBundle("signals").containsKey("t:lte:460:00:1:1"));
        Collections.reverse(values); Bundle reversed = cells(values);
        assertEquals(out.getBundle("signals").keySet(), reversed.getBundle("signals").keySet());
    }
    private void startShortcut() {
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        ActivityInfo activity = new ActivityInfo(); activity.packageName = Contract.APP; activity.name = WalletShortcut.ACTIVITY;
        activity.enabled = true; activity.applicationInfo = context.getApplicationInfo();
        shadowOf(context.getPackageManager()).addOrUpdateActivity(activity);
        shared = new HandlerThread("test-shared-background"); shared.start();
        shortcut = new PowerShortcutRuntime(context, "dispatch", shared.getLooper());
        shadowOf(shared.getLooper()).idle(); assertEquals(1, Broker.reads);
    }
    private void notifyConfig() throws Exception { ((ContentObserver) get(shortcut, "observer")).onChange(false); }
    @Test public void configurationBurstReadsLatestStateOnceAndKeepsNextChangeResponsive() throws Exception {
        startShortcut(); int before = Broker.reads;
        // This scenario is a burst already queued before a refresh starts. Background
        // loopers otherwise run concurrently even in Robolectric's PAUSED mode.
        shadowOf(shared.getLooper()).pause();
        for (int i = 0; i < 80; i++) { Broker.enabled = i % 2 == 0; notifyConfig(); }
        shadowOf(shared.getLooper()).idle(); assertEquals(before + 1, Broker.reads);
        Intent intent = new Intent(WalletShortcut.DOUBLE_CLICK).setPackage(Contract.WALLET);
        assertSame(intent, shortcut.redirect(intent));
        Broker.enabled = true; notifyConfig(); shadowOf(shared.getLooper()).idle();
        assertEquals(WalletShortcut.ACTIVITY, shortcut.redirect(intent).getComponent().getClassName());
        assertEquals(before + 2, Broker.reads);
    }
    @Test public void successfulQueryReturningAfterCloseCannotReactivateRetiredState() throws Exception {
        startShortcut(); int before = Broker.writes;
        Broker.duringRead = () -> shortcut.close(); notifyConfig(); shadowOf(shared.getLooper()).idle();
        assertFalse((boolean) get(shortcut, "enabled")); assertFalse((boolean) get(shortcut, "available"));
        assertEquals(before, Broker.writes);
    }
    @Test public void failedQueryReturningAfterCloseCannotScheduleReconnectOnSharedLooper() throws Exception {
        startShortcut(); Broker.fail = true;
        Broker.duringRead = () -> shortcut.close(); notifyConfig(); shadowOf(shared.getLooper()).idle();
        Handler worker = (Handler) get(shortcut, "worker");
        assertFalse(worker.hasCallbacks((Runnable) get(shortcut, "refreshTask")));
        int[] other = {0}; new Handler(shared.getLooper()).post(() -> other[0]++);
        shadowOf(shared.getLooper()).idle(); assertEquals(1, other[0]);
    }
    @Test public void actualChangeSupersedesDelayedReconnectWithoutWaitingFiveSeconds() throws Exception {
        startShortcut(); Broker.fail = true; notifyConfig(); shadowOf(shared.getLooper()).idle();
        Handler worker = (Handler) get(shortcut, "worker");
        assertTrue(worker.hasCallbacks((Runnable) get(shortcut, "refreshTask")));
        Broker.fail = false; notifyConfig(); shadowOf(shared.getLooper()).idle();
        assertTrue((boolean) get(shortcut, "available"));
        int before = Broker.reads; shadowOf(shared.getLooper()).idleFor(Duration.ofSeconds(6));
        assertEquals(before, Broker.reads);
    }
    private void requestCollection(boolean clear) throws Exception {
        Intent intent = new Intent(EnvironmentProvider.REQUEST);
        if (clear) intent.putExtra("clear", true);
        else intent.putExtra("reply", new ResultReceiver(new Handler(Looper.getMainLooper())));
        ((BroadcastReceiver)get(collector, "receiver")).onReceive(context, intent);
        shadowOf(collector.looper()).idle();
    }
    @Test public void registrationFailureDoesNotAbortActiveAcquisitionAndRetriesOnlyOnce() throws Exception {
        int[] attempts = {0};
        collector = new SystemEnvironment(new ContextWrapper(context) {
            @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter,
                    String permission, Handler handler, int flags) {
                if (filter.hasAction(Intent.ACTION_SCREEN_OFF) && ++attempts[0] <= 2)
                    throw new IllegalStateException("listener temporarily unavailable");
                return super.registerReceiver(receiver, filter, permission, handler, flags);
            }
        });
        Intent request = new Intent(EnvironmentProvider.REQUEST).putExtra("scan",true);
        request.putExtra("reply", new ResultReceiver(new Handler(Looper.getMainLooper())));
        ((BroadcastReceiver)get(collector, "receiver")).onReceive(context, request);
        shadowOf(collector.looper()).idle();
        assertEquals(1L, get(collector,"activeRequests"));
        assertEquals(1, attempts[0]);
        shadowOf(collector.looper()).idleFor(Duration.ofMillis(3000));
        assertEquals(2, attempts[0]);
        requestCollection(false);
        assertEquals(3, attempts[0]);
        assertTrue((boolean)get(collector,"passiveRegistered"));
    }
    @Test public void passiveListeningFollowsTheSubscriptionAcrossClearAndResume() throws Exception {
        int[] registered = {0}, removed = {0};
        Context wrapper = new ContextWrapper(context) {
            @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter,
                    String permission, Handler handler, int flags) {
                if (filter.hasAction(Intent.ACTION_SCREEN_OFF)) registered[0]++;
                return super.registerReceiver(receiver, filter, permission, handler, flags);
            }
            @Override public void unregisterReceiver(BroadcastReceiver receiver) {
                super.unregisterReceiver(receiver);
                removed[0]++;
            }
        };
        collector = new SystemEnvironment(wrapper);
        assertEquals(0, registered[0]);
        requestCollection(false); requestCollection(false);
        assertEquals(1, registered[0]);
        requestCollection(true); requestCollection(true);
        assertEquals(1, removed[0]);
        requestCollection(false);
        assertEquals(2, registered[0]);
        assertTrue(collector.retire()); assertEquals(3, removed[0]);
    }
    private void retireWithRemovedReceiver(int failure) throws Exception {
        int[] unregistered = {0};
        Context wrapper = new ContextWrapper(context) {
            @Override public void unregisterReceiver(BroadcastReceiver receiver) {
                super.unregisterReceiver(receiver);
                if (++unregistered[0] == failure) throw new IllegalArgumentException("Receiver already removed");
            }
        };
        collector = new SystemEnvironment(wrapper);
        requestCollection(false);
        Handler worker = (Handler) get(collector, "handler"); Runnable stale = () -> fail("Retired task ran");
        worker.postDelayed(stale, 5000);
        try { assertTrue(collector.retire()); }
        catch (IllegalArgumentException e) { fail("Retirement aborted before the remaining cleanup"); }
        assertEquals(2, unregistered[0]); assertFalse(worker.hasCallbacks(stale));
        assertNull(get(collector, "reply")); assertFalse(collector.gate.enter());
        assertTrue(collector.retire()); assertEquals(2, unregistered[0]);
    }
    @Test public void missingRequestReceiverCannotAbortCollectorRetirement() throws Exception { retireWithRemovedReceiver(1); }
    @Test public void missingPassiveReceiverCannotAbortCollectorRetirement() throws Exception { retireWithRemovedReceiver(2); }
}
