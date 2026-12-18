package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Calls actual observer interceptors around a faithful local-service/runner/listener chain. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class WifiRequestProbe0928Test {
    private Hooks hooks;
    private Service service;
    private WifiRequestProbe probe;
    private final List<Bundle> events = new ArrayList<>();
    private long time = 100;
    @Before public void setup() {
        hooks = new Hooks(); service = new Service(hooks);
        probe = new WifiRequestProbe(hooks::install, () -> time, ignored -> service);
    }
    private boolean scan(long seq) { return probe.around(null, seq, value -> events.add(new Bundle(value)),
        () -> service.startScan("android", null)); }
    private Bundle latest(long seq) {
        for (int i = events.size() - 1; i >= 0; i--)
            if (events.get(i).getLong("wifiPlatformRequestSeq") == seq) return events.get(i);
        throw new AssertionError("No request " + seq);
    }
    private String trace(long seq) { return latest(seq).getString("wifiPlatformTrace"); }
    private interface Native { Object run(Object[] args) throws Throwable; }
    private static final class Hooks {
        final Map<Executable, WifiRequestProbe.Interceptor> interceptors = new HashMap<>();
        int installed, removed;
        boolean reject;
        Runnable install(Executable member, WifiRequestProbe.Interceptor interceptor) {
            if (reject) throw new UnsupportedOperationException("ROM contract unavailable");
            installed++; interceptors.put(member, interceptor);
            return () -> { removed++; interceptors.remove(member, interceptor); };
        }
        Object call(Object target, String name, Class<?>[] types, Object[] args, Native nativeCall) {
            try { return dispatch(target.getClass().getDeclaredMethod(name, types), target, args, nativeCall); }
            catch (RuntimeException | Error failure) { throw failure; }
            catch (Throwable failure) { throw new AssertionError(failure); }
        }
        void constructed(Object listener, Object outer) {
            try {
                Constructor<?> member = listener.getClass().getDeclaredConstructor(outer.getClass());
                dispatch(member, listener, new Object[]{outer}, ignored -> null);
            } catch (RuntimeException | Error failure) { throw failure; }
            catch (Throwable failure) { throw new AssertionError(failure); }
        }
        private Object dispatch(Executable member, Object receiver, Object[] args, Native nativeCall) throws Throwable {
            WifiRequestProbe.Interceptor interceptor = interceptors.get(member);
            if (interceptor == null) return nativeCall.run(args);
            return interceptor.invoke(new WifiRequestProbe.Call() {
                @Override public Object receiver() { return receiver; }
                @Override public Object arg(int index) { return args[index]; }
                @Override public Object proceed() throws Throwable { return nativeCall.run(args); }
                @Override public Object proceed(Object[] changed) throws Throwable { return nativeCall.run(changed); }
            });
        }
    }
    public static final class Service {
        final Hooks hooks;
        final Runner mWifiThreadRunner;
        final ScanProxy mScanRequestProxy;
        final Permissions mWifiPermissionsUtil;
        int calls, changeMode, failedBroadcasts;
        boolean mInIdleMode;
        SecurityException changeFailure;
        Service(Hooks hooks) {
            this.hooks = hooks; mWifiThreadRunner = new Runner(hooks);
            mScanRequestProxy = new ScanProxy(hooks); mWifiPermissionsUtil = new Permissions(hooks);
        }
        public boolean startScan(String pkg, String tag) {
            return (Boolean) hooks.call(this, "startScan", new Class<?>[]{String.class, String.class},
                new Object[]{pkg, tag}, args -> {
                    calls++;
                    if (enforceChangePermission(pkg) != 0) return false;
                    synchronized (this) {
                        if (mInIdleMode) { sendFailedScanBroadcast(); return false; }
                    }
                    try {
                        mWifiPermissionsUtil.enforceCanAccessScanResults(pkg, tag, 1000, null);
                        Boolean result = (Boolean) mWifiThreadRunner.call(() -> mScanRequestProxy.startScan(1000, pkg), null, "WifiService#startScan");
                        if (result == null) { sendFailedScanBroadcast(); return false; }
                        return Boolean.TRUE.equals(result);
                    } catch (SecurityException ignored) { return false; }
                });
        }
        private int enforceChangePermission(String pkg) {
            return (Integer) hooks.call(this, "enforceChangePermission", new Class<?>[]{String.class},
                new Object[]{pkg}, ignored -> { if (changeFailure != null) throw changeFailure; return changeMode; });
        }
        private void sendFailedScanBroadcast() {
            hooks.call(this, "sendFailedScanBroadcast", new Class<?>[0], new Object[0], ignored -> { failedBroadcasts++; return null; });
        }
    }
    public static final class Permissions {
        final Hooks hooks;
        SecurityException denied;
        Permissions(Hooks hooks) { this.hooks = hooks; }
        public void enforceCanAccessScanResults(String pkg, String tag, int uid, String reason) {
            hooks.call(this, "enforceCanAccessScanResults", new Class<?>[]{String.class, String.class, int.class, String.class},
                new Object[]{pkg, tag, uid, reason}, ignored -> { if (denied != null) throw denied; return null; });
        }
    }
    public static final class Runner {
        final Hooks hooks;
        boolean defer, newThread;
        final List<Supplier<?>> queued = new ArrayList<>();
        Runner(Hooks hooks) { this.hooks = hooks; }
        public Object call(Supplier<?> supplier, Object timeout, String label) {
            return hooks.call(this, "call", new Class<?>[]{Supplier.class, Object.class, String.class},
                new Object[]{supplier, timeout, label}, args -> {
                    Supplier<?> actual = (Supplier<?>) args[0];
                    if (defer) { queued.add(actual); return args[1]; }
                    if (!newThread) return actual.get();
                    AtomicReference<Object> result = new AtomicReference<>();
                    AtomicReference<Throwable> failure = new AtomicReference<>();
                    Thread worker = new Thread(() -> {
                        try { result.set(actual.get()); } catch (Throwable error) { failure.set(error); }
                    }, "fake-wifi-thread");
                    worker.start(); worker.join(); if (failure.get() != null) throw failure.get(); return result.get();
                });
        }
    }
    public static final class ScanProxy {
        final Hooks hooks;
        boolean mScanningEnabled = true;
        Object mWifiScanner = new Object();
        int calls;
        String nativeThread;
        final List<ScanRequestProxyScanListener> listeners = new ArrayList<>();
        ScanProxy(Hooks hooks) { this.hooks = hooks; }
        public boolean startScan(int uid, String pkg) {
            return (Boolean) hooks.call(this, "startScan", new Class<?>[]{int.class, String.class}, new Object[]{uid, pkg}, args -> {
                calls++; nativeThread = Thread.currentThread().getName();
                if (!mScanningEnabled || !retrieveWifiScannerIfNecessary()) return false;
                listeners.add(new ScanRequestProxyScanListener()); return true;
            });
        }
        private boolean retrieveWifiScannerIfNecessary() {
            return (Boolean) hooks.call(this, "retrieveWifiScannerIfNecessary", new Class<?>[0], new Object[0], ignored -> mWifiScanner != null);
        }
        public final class ScanRequestProxyScanListener {
            int nativeCallbacks;
            ScanRequestProxyScanListener() { hooks.constructed(this, ScanProxy.this); }
            public void onSuccess() {
                hooks.call(this, "onSuccess", new Class<?>[0], new Object[0], ignored -> { nativeCallbacks++; return null; });
            }
            public void onFailure(int reason, String description) {
                hooks.call(this, "onFailure", new Class<?>[]{int.class, String.class}, new Object[]{reason, description}, ignored -> {
                    nativeCallbacks++; return null;
                });
            }
        }
    }

    @Test public void localServicePipelineCrossesWifiThreadAndPreservesSingleNativeScan() {
        service.mWifiThreadRunner.newThread = true;
        assertTrue(scan(1));
        assertEquals(1, service.calls); assertEquals(1, service.mScanRequestProxy.calls);
        assertEquals("fake-wifi-thread", service.mScanRequestProxy.nativeThread);
        assertEquals("supported", latest(1).getString("wifiPlatformStatus"));
        assertTrue(trace(1), trace(1).contains("api=true"));
        assertTrue(trace(1), trace(1).contains("proxy=true"));
        assertTrue(trace(1), trace(1).contains("worker=returned"));
        service.mScanRequestProxy.listeners.get(0).onSuccess();
        assertEquals(1, service.mScanRequestProxy.listeners.get(0).nativeCallbacks);
        for (Bundle event : events) assertTrue(event.getString("wifiPlatformTrace").length() <= 256);
    }
    @Test public void permissionExceptionRemainsCaughtByServiceButItsActualStageIsRecorded() {
        service.mWifiPermissionsUtil.denied = new SecurityException("scan-result access denied");
        assertFalse(scan(2));
        assertEquals(1, service.calls); assertEquals(0, service.mScanRequestProxy.calls);
        assertTrue(trace(2), trace(2).contains("access!=SecurityException:scan-result access denied"));
        assertTrue(trace(2), trace(2).contains("api=false"));
    }
    @Test public void changeAppOpLazyScannerAndIdleBroadcastRemainDistinctObservedPaths() {
        service.changeMode = 1;
        assertFalse(scan(3)); assertTrue(trace(3), trace(3).contains("change=1"));
        assertFalse(trace(3).contains("proxy="));
        service.changeMode = 0; service.mScanRequestProxy.mWifiScanner = null;
        assertFalse(scan(4)); assertTrue(trace(4), trace(4).contains("scanner=false"));
        assertTrue(trace(4), trace(4).contains("proxy=false"));
        service.mInIdleMode = true;
        assertFalse(scan(31));
        assertTrue(trace(31), trace(31).contains("failedBroadcast=idleSnapshot=true,locked=true"));
        assertEquals(1, service.failedBroadcasts);
    }
    @Test public void timedOutSupplierAndLateFailureStayWithOriginalRequestAfterNewRequest() {
        service.mWifiThreadRunner.defer = true;
        assertFalse(scan(5));
        assertTrue(trace(5).contains("runner=null/void"));
        assertTrue(trace(5), trace(5).contains("failedBroadcast=idleSnapshot=false,locked=false"));
        service.mWifiThreadRunner.defer = false;
        assertTrue(scan(6)); String current = trace(6);
        time += 19_000; // Includes platform's 15s scan timeout, beyond the old 15s probe proposal.
        assertEquals(Boolean.TRUE, service.mWifiThreadRunner.queued.get(0).get());
        service.mScanRequestProxy.listeners.get(1).onFailure(-1, "scan timeout");
        assertTrue(trace(5), trace(5).contains("failure!=-1:scan timeout"));
        assertEquals(current, trace(6));
        assertEquals(5, events.get(events.size() - 1).getLong("wifiPlatformRequestSeq"));
    }
    @Test public void unrelatedServiceProxyAndListenerCallsNeverAcquireRequestOwnership() {
        assertTrue(scan(7)); int count = events.size();
        assertTrue(service.startScan("other.system.client", null));
        service.mScanRequestProxy.listeners.get(1).onFailure(9, "unrelated failure");
        assertEquals(count, events.size());
        ScanProxy other = new ScanProxy(hooks);
        assertTrue(probe.around(null, 8, events::add, () -> other.startScan(1000, "other")));
        assertFalse(trace(8).contains("proxy="));
    }
    @Test public void clearUnhooksInvalidatesQueuedOwnersAndAllowsFreshInstallation() {
        service.mWifiThreadRunner.defer = true; assertFalse(scan(9));
        int installed = hooks.installed; probe.clear(); assertEquals(installed, hooks.removed);
        int count = events.size();
        service.mWifiThreadRunner.queued.get(0).get();
        service.mScanRequestProxy.listeners.get(0).onFailure(1, "retired");
        assertEquals(count, events.size());
        service.mWifiThreadRunner.defer = false; assertTrue(scan(10));
        assertEquals(installed * 2, hooks.installed);
        probe.close(); count = events.size(); assertTrue(scan(11)); assertEquals(count, events.size());
        assertEquals(hooks.installed, hooks.removed);
    }
    @Test public void unsupportedInstallNeverPreventsScanAndNextRequestCanRecover() {
        hooks.reject = true;
        assertTrue(scan(12)); assertEquals("unsupported", latest(12).getString("wifiPlatformStatus"));
        assertEquals(1, service.calls);
        hooks.reject = false; time += 30_001;
        assertTrue(scan(13)); assertEquals("supported", latest(13).getString("wifiPlatformStatus"));
        assertEquals(2, service.calls); assertEquals(2, service.mScanRequestProxy.calls);
    }
    @Test public void observerFailureCannotAlterNativeReturnOrOriginalExceptionIdentity() {
        assertTrue(probe.around(null, 14, event -> { throw new AssertionError("observer failed"); },
            () -> service.startScan("android", null)));
        assertEquals(1, service.calls);
        SecurityException original = new SecurityException("native failure"); int[] calls = {0};
        service.changeFailure = original;
        try {
            probe.around(null, 16, event -> { throw new RuntimeException("observer failed"); },
                () -> service.startScan("android", null));
            fail();
        } catch (SecurityException actual) { assertSame(original, actual); }
        assertEquals(2, service.calls); service.changeFailure = null;
        try {
            probe.around(null, 15, event -> { throw new RuntimeException("observer failed"); }, () -> { calls[0]++; throw original; });
            fail();
        } catch (SecurityException actual) { assertSame(original, actual); }
        assertEquals(1, calls[0]);
        // The finally-restored scope must not record a later ordinary system request.
        int count = events.size(); service.startScan("unowned", null); assertEquals(count, events.size());
    }
    @Test public void listenerTrackingIsBoundedAndFailureCodeSurvivesLongDescription() {
        for (int i = 20; i < 29; i++) assertTrue(scan(i));
        int count = events.size(); service.mScanRequestProxy.listeners.get(0).onFailure(-7, "evicted");
        assertEquals(count, events.size());
        service.mScanRequestProxy.listeners.get(8).onFailure(-9, "timeout \u0001\t😀 ".repeat(100));
        assertTrue(trace(28), trace(28).startsWith("#28 +0ms failure!=-9:timeout"));
        assertTrue(trace(28).length() <= 256);
        assertFalse(trace(28).chars().anyMatch(Character::isISOControl));
        assertFalse(Character.isHighSurrogate(trace(28).charAt(trace(28).length() - 1)));
        time += 30_001; count = events.size();
        service.mScanRequestProxy.listeners.get(8).onFailure(-2, "expired"); assertEquals(count, events.size());
    }
    @Test public void unresolvableActualServiceReportsUnsupportedAndRunsOriginalExactlyOnce() {
        WifiRequestProbe unresolved = new WifiRequestProbe(hooks::install);
        int[] calls = {0};
        assertFalse(unresolved.around(null, 30, events::add, () -> { calls[0]++; return false; }));
        assertEquals(1, calls[0]); assertEquals(0, hooks.installed);
        assertEquals("unsupported", latest(30).getString("wifiPlatformStatus"));
        assertTrue(trace(30), trace(30).contains("local-service"));
    }
}
