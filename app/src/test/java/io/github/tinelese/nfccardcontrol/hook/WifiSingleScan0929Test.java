package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.wifi.ScanResult;
import android.os.Handler;
import android.os.Looper;
import android.os.WorkSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class WifiSingleScan0929Test {
    private Handler handler;
    private long now;
    private FakeScanner scanner;
    private WorkSource source;
    private WifiSingleScan single;
    private final List<WifiSingleScan.Event> events = new ArrayList<>();

    @Before public void setup() {
        handler = new Handler(Looper.getMainLooper()); now = 10_000;
        scanner = new FakeScanner(); source = new WorkSource();
        single = helper(scanner, FakeScanner.class);
    }
    private WifiSingleScan helper(Object value, Class<?> api) {
        return new WifiSingleScan(handler, () -> now,
                () -> WifiSingleScan.Binding.create(value, api, Settings.class, Listener.class, Data.class),
                () -> source);
    }
    private void drain() { shadowOf(Looper.getMainLooper()).idle(); }
    private ScanResult row(long timestamp) {
        ScanResult result = new ScanResult(); result.BSSID = "12:34:56:78:90:12";
        result.level = -51; result.frequency = 2412; result.timestamp = timestamp; return result;
    }
    public interface Listener {
        void onSuccess();
        void onFailure(int reason, String description);
        void onResults(Data[] results);
        void onFullResult(ScanResult result);
        void onPeriodChanged(int period);
    }
    public static final class Settings {
        public int type = 82, band = 83, reportEvents = 84;
        public boolean ignoreLocationSettings = true, hideFromAppOps = true;
        public final List<String> hiddenNetworks = new ArrayList<>();
    }
    public static final class Data {
        private final ScanResult[] rows;
        Data(ScanResult... rows) { this.rows = rows; }
        public ScanResult[] getResults() { return rows; }
    }
    // Non-AOSP constant values prove settings are resolved from the actual API contract.
    public static class BaseScanner {
        public static final int SCAN_TYPE_LOW_LATENCY = 73;
        public static final int WIFI_BAND_ALL = 91;
        public static final int REPORT_EVENT_AFTER_EACH_SCAN = 113;
        int starts, stops, globalCalls;
        RuntimeException stopFailure;
        boolean callbackDuringStop;
        Settings settings; WorkSource workSource; Listener listener;
        final List<Listener> stopped = new ArrayList<>();
        public void stopScan(Listener listener) {
            stops++; stopped.add(listener);
            if (callbackDuringStop) listener.onFailure(-7, "synchronous callback from stop");
            if (stopFailure != null) throw stopFailure;
        }
        public void stopScan(Object unrelatedOverload) { throw new AssertionError("wrong stop overload"); }
        public void setScanningEnabled(boolean value) { globalCalls++; }
        public void setScanThrottleEnabled(boolean value) { globalCalls++; }
        void submitted(Settings settings, Listener listener, WorkSource source) {
            starts++; this.settings = settings; this.listener = listener; workSource = source;
        }
    }
    public static final class FakeScanner extends BaseScanner {
        Executor executor; RuntimeException startFailure;
        java.util.function.Consumer<Listener> inlineCallback;
        public void startScan(Settings settings, Executor executor, Listener listener, WorkSource source) {
            submitted(settings, listener, source); this.executor = executor;
            if (inlineCallback != null) inlineCallback.accept(listener);
            if (startFailure != null) throw startFailure;
        }
        public void startScan(Settings settings, Listener listener, WorkSource source) {
            throw new AssertionError("four-argument API must take priority");
        }
    }
    public static final class ThreeArgumentScanner extends BaseScanner {
        public void startScan(Settings settings, Listener listener, WorkSource source) { submitted(settings, listener, source); }
    }

    @Test public void sameServiceReusesContractAndFailedReplacementCanRecover() throws Exception {
        Object[] service = {scanner};
        ContextWrapper context = new ContextWrapper(RuntimeEnvironment.getApplication()) {
            @Override public Object getSystemService(String name) { return service[0]; }
        };
        int[] bindings = {0};
        var resolver = new WifiSingleScan.PlatformResolver(context) {
            @Override WifiSingleScan.Binding bind(Object scanner) throws ReflectiveOperationException {
                bindings[0]++;
                return WifiSingleScan.Binding.create(scanner, FakeScanner.class, Settings.class, Listener.class, Data.class);
            }
        };
        var first = resolver.resolve();
        for (int i = 0; i < 10; i++) assertSame(first, resolver.resolve());
        assertEquals(1, bindings[0]);
        service[0] = new Object(); assertThrows(IllegalArgumentException.class, resolver::resolve);
        service[0] = null; assertNull(resolver.resolve());
        service[0] = new FakeScanner(); var next = resolver.resolve();
        assertNotSame(first, next); assertSame(service[0], next.scanner); assertEquals(3, bindings[0]);
        assertNotSame(next.settings(), next.settings());
    }
    @Test public void ownedAcceptanceAndResultsPreserveMeasurementAndUseResolvedSettings() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        java.lang.reflect.Method ownSource = WifiSingleScan.class.getDeclaredMethod("ownWorkSource", Context.class);
        ownSource.setAccessible(true); source = (WorkSource) ownSource.invoke(null, context);
        assertEquals(android.os.Process.myUid(), WorkSource.class.getMethod("getUid", int.class).invoke(source, 0));
        assertEquals(context.getOpPackageName(), WorkSource.class.getMethod("getPackageName", int.class).invoke(source, 0));
        assertEquals(WifiSingleScan.Start.SUBMITTED, single.start(41, events::add));
        assertEquals(1, scanner.starts); assertTrue(single.isInFlight());
        assertEquals(BaseScanner.SCAN_TYPE_LOW_LATENCY, scanner.settings.type);
        assertEquals(BaseScanner.WIFI_BAND_ALL, scanner.settings.band);
        assertEquals(BaseScanner.REPORT_EVENT_AFTER_EACH_SCAN, scanner.settings.reportEvents);
        assertFalse(scanner.settings.ignoreLocationSettings); assertFalse(scanner.settings.hideFromAppOps);
        assertTrue(scanner.settings.hiddenNetworks.isEmpty()); assertSame(source, scanner.workSource);
        assertEquals(0, scanner.globalCalls);
        assertTrue(scanner.listener.equals(scanner.listener)); assertFalse(scanner.listener.equals(new Object()));
        assertEquals(System.identityHashCode(scanner.listener), scanner.listener.hashCode());
        scanner.listener.onSuccess();
        assertTrue(events.isEmpty());
        ScanResult original = row(9_900_123); now += 200;
        scanner.listener.onResults(new Data[]{new Data(original)});
        original.timestamp = 1; original.level = -90;
        assertTrue(events.isEmpty()); drain();
        assertEquals(WifiSingleScan.Kind.ACCEPTED, events.get(0).kind());
        WifiSingleScan.Event result = events.get(1);
        assertEquals(41, result.owner()); assertEquals(WifiSingleScan.Kind.RESULTS, result.kind());
        assertEquals(10_000, result.submittedAt()); assertEquals(10_200, result.observedAt());
        assertNotSame(original, result.results().get(0)); assertEquals(9_900_123, result.results().get(0).timestamp);
        assertEquals(-51, result.results().get(0).level);
        assertThrows(UnsupportedOperationException.class, () -> result.results().clear());
        assertFalse(single.isInFlight()); assertEquals(1, scanner.stops);
        assertSame(scanner.listener, scanner.stopped.get(0));
    }

    @Test public void ownedFailureAndCancellationNeverConsumeOrStopAnotherOwner() {
        single.start(1, events::add); Listener first = scanner.listener;
        assertEquals(WifiSingleScan.Start.BUSY, single.start(2, events::add)); assertEquals(1, scanner.starts);
        single.cancel(2); assertEquals(0, scanner.stops);
        single.cancel(1); assertTrue(events.isEmpty());
        single.start(2, events::add); Listener second = scanner.listener;
        first.onResults(new Data[]{new Data(row(10_000_000))}); first.onFailure(7, "late");
        second.onFailure(-6, "busy from native scanner"); drain();
        assertEquals(2, events.size());
        assertEquals(WifiSingleScan.Kind.CANCELLED, events.get(0).kind()); assertEquals(1, events.get(0).owner());
        assertEquals(WifiSingleScan.Kind.FAILURE, events.get(1).kind()); assertEquals(2, events.get(1).owner());
        assertEquals(-6, events.get(1).reason()); assertEquals("busy from native scanner", events.get(1).description());
        assertEquals(List.of(first, second), scanner.stopped); assertEquals(2, scanner.starts);
    }

    @Test public void submissionExceptionRemainsSubmittedWithOriginalThrowableAndNoSecondInvocation() {
        SecurityException nativeFailure = new SecurityException("native denied"); scanner.startFailure = nativeFailure;
        assertEquals(WifiSingleScan.Start.SUBMITTED, single.start(10, events::add));
        assertTrue(events.isEmpty()); drain();
        assertEquals(1, scanner.starts); assertEquals(1, scanner.stops); assertFalse(single.isInFlight());
        assertEquals(1, events.size()); assertEquals(WifiSingleScan.Kind.FAILURE, events.get(0).kind());
        assertSame(nativeFailure, events.get(0).error());
        scanner.listener.onSuccess(); scanner.listener.onResults(new Data[]{new Data()}); drain();
        assertEquals(1, events.size());
    }

    @Test public void unsupportedIsBeforeSubmissionAndMissingFourArgumentUsesOnlyStandardThreeArgument() {
        Context missing = new ContextWrapper(RuntimeEnvironment.getApplication()) {
            @Override public Object getSystemService(String name) {
                if ("wifiscanner".equals(name)) return null; return super.getSystemService(name);
            }
        };
        WifiSingleScan unavailable = new WifiSingleScan(missing, handler);
        assertEquals(WifiSingleScan.Start.UNSUPPORTED, unavailable.start(1, events::add));
        assertTrue(unavailable.capabilityDetail().contains("unavailable")); assertEquals(0, scanner.starts);
        ThreeArgumentScanner three = new ThreeArgumentScanner(); WifiSingleScan compatible = helper(three, ThreeArgumentScanner.class);
        assertEquals(WifiSingleScan.Start.SUBMITTED, compatible.start(2, events::add));
        assertEquals(1, three.starts); assertEquals("ready:listener-api", compatible.capabilityDetail());
        three.listener.onResults(new Data[]{new Data()}); assertTrue(events.isEmpty()); drain();
        assertEquals(WifiSingleScan.Kind.RESULTS, events.get(0).kind()); assertTrue(events.get(0).results().isEmpty());
        assertEquals(1, three.stops);
    }

    @Test public void elapsedLeaseExpiresAtFifteenSecondsAndLateCallbackCannotRefreshIt() {
        single.start(20, events::add); Listener expired = scanner.listener;
        now += 14_999; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(14_999));
        assertTrue(single.isInFlight()); assertTrue(events.isEmpty());
        now++; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));
        assertFalse(single.isInFlight()); assertEquals(WifiSingleScan.Kind.TIMEOUT, events.get(0).kind());
        assertEquals(25_000, events.get(0).observedAt()); assertEquals(1, scanner.stops);
        single.start(21, events::add);
        expired.onResults(new Data[]{new Data(row(25_000_000))}); drain(); assertEquals(1, events.size());
        // A delayed Handler alarm must not admit a callback after the elapsed-realtime deadline.
        now += 15_000; scanner.listener.onResults(new Data[]{new Data(row(40_000_000))}); drain();
        assertEquals(2, events.size()); assertEquals(WifiSingleScan.Kind.TIMEOUT, events.get(1).kind());
        assertEquals(21, events.get(1).owner()); assertEquals(2, scanner.stops);
    }

    @Test public void closeReleasesOnlyOwnedListenerAndObserverFailureCannotRepeatNativeWork() {
        single.start(30, event -> { events.add(event); throw new AssertionError("consumer failed"); });
        Listener old = scanner.listener;
        single.close(); single.close();
        assertEquals(WifiSingleScan.Start.CLOSED, single.start(31, events::add));
        old.onSuccess(); old.onFailure(-1, "late"); drain();
        assertEquals(1, scanner.starts); assertEquals(1, scanner.stops); assertEquals(1, events.size());
        assertEquals(WifiSingleScan.Kind.CANCELLED, events.get(0).kind()); assertEquals(30, events.get(0).owner());
    }

    @Test public void synchronousPlatformCallbacksWaitForCallerSubmissionStateBeforeDelivery() {
        scanner.inlineCallback = listener -> {
            listener.onSuccess(); listener.onResults(new Data[]{new Data(row(10_000_000))});
            assertTrue(events.isEmpty());
        };
        long[] owner = {42}; String[] callerState = {"preparing"};
        assertEquals(WifiSingleScan.Start.SUBMITTED, single.start(owner[0], event -> {
            assertEquals(owner[0], event.owner()); assertEquals("submitted", callerState[0]);
            events.add(event);
        }));
        callerState[0] = "submitted"; assertTrue(events.isEmpty()); drain();
        assertEquals(List.of(WifiSingleScan.Kind.ACCEPTED, WifiSingleScan.Kind.RESULTS),
                events.stream().map(WifiSingleScan.Event::kind).toList());
        assertEquals(1, scanner.starts); assertEquals(1, scanner.stops);
    }

    @Test public void cancellationCloseAndNewOwnerSuppressAlreadyQueuedOldResults() {
        single.start(1, events::add);
        scanner.listener.onSuccess(); scanner.listener.onResults(new Data[]{new Data(row(10_000_000))});
        assertFalse(single.isInFlight()); single.cancel(1); drain();
        assertEquals(1, events.size()); assertEquals(WifiSingleScan.Kind.CANCELLED, events.get(0).kind());
        assertEquals(1, scanner.stops); events.clear();
        single.start(2, events::add); scanner.listener.onResults(new Data[]{new Data()});
        single.start(3, events::add); drain(); assertTrue(events.isEmpty());
        scanner.listener.onResults(new Data[]{new Data()}); single.close(); drain();
        assertEquals(1, events.size()); assertEquals(3, events.get(0).owner());
        assertEquals(WifiSingleScan.Kind.CANCELLED, events.get(0).kind()); assertEquals(3, scanner.stops);
    }

    @Test public void cleanupExceptionAndReentrantStopCallbackNeverEscapeOrReplaceOriginalOutcome() {
        scanner.callbackDuringStop = true;
        scanner.stopFailure = new IllegalStateException("stop failed") {
            @Override public String getMessage() { throw new AssertionError("bad exception message"); }
        };
        single.start(1, events::add);
        scanner.listener.onResults(new Data[]{new Data(row(10_000_000))}); drain();
        assertEquals(1, events.size()); assertEquals(WifiSingleScan.Kind.RESULTS, events.get(0).kind());
        assertSame(scanner.stopFailure, events.get(0).error());
        assertTrue(events.get(0).description().contains("listener cleanup failed"));
        SecurityException submissionFailure = new SecurityException("submission denied");
        scanner.startFailure = submissionFailure;
        assertEquals(WifiSingleScan.Start.SUBMITTED, single.start(2, events::add)); drain();
        assertEquals(2, events.size()); assertEquals(WifiSingleScan.Kind.FAILURE, events.get(1).kind());
        assertSame(submissionFailure, events.get(1).error());
        assertEquals(2, scanner.starts); assertEquals(2, scanner.stops);
    }
}
