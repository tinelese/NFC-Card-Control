package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.net.wifi.ScanResult;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.os.WorkSource;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One owned system-API scan. Never changes radio settings or starts a fallback scan. */
final class WifiSingleScan implements AutoCloseable {
    static final long LEASE_MS = 15_000;
    enum Start { SUBMITTED, BUSY, UNSUPPORTED, CLOSED }
    enum Kind { ACCEPTED, RESULTS, FAILURE, TIMEOUT, CANCELLED }
    record Event(long owner, Kind kind, long submittedAt, long observedAt,
                 List<ScanResult> results, int reason, String description, Throwable error) {}
    interface Resolver { Binding resolve() throws Exception; }

    private final Handler handler;
    private final LongSupplier clock;
    private final Resolver resolver;
    private final Supplier<WorkSource> workSource;
    private final Executor executor;
    private Attempt active, deliveryOwner;
    private boolean closed;
    private String capabilityDetail = "not-resolved";

    private static final class Attempt {
        final long owner;
        long submittedAt;
        final Binding binding;
        final Consumer<Event> observer;
        Object listener;
        Runnable timeout;
        boolean accepted, cancelled, terminalDelivered;
        Kind terminalKind;
        Attempt(long owner, Binding binding, Consumer<Event> observer) {
            this.owner = owner; this.binding = binding; this.observer = observer;
        }
    }

    WifiSingleScan(Context context, Handler handler) {
        this(handler, SystemClock::elapsedRealtime, new PlatformResolver(context),
                () -> ownWorkSource(context));
    }

    static class PlatformResolver implements Resolver {
        private final Context context;
        private Binding current;

        PlatformResolver(Context context) { this.context = context; }

        // Context.WIFI_SCANNING_SERVICE is a system API and absent from the public SDK stubs.
        @android.annotation.SuppressLint("WrongConstant")
        @Override public Binding resolve() throws ReflectiveOperationException {
            Object scanner = context.getSystemService("wifiscanner");
            if (current != null && current.scanner == scanner) return current;
            current = null;
            if (scanner != null) current = bind(scanner);
            return current;
        }

        Binding bind(Object scanner) throws ReflectiveOperationException { return Binding.resolve(scanner); }
    }

    // The same reflection contract is exercised by fake system APIs in focused tests.
    WifiSingleScan(Handler handler, LongSupplier clock, Resolver resolver, Supplier<WorkSource> workSource) {
        this.handler = Objects.requireNonNull(handler);
        this.clock = Objects.requireNonNull(clock);
        this.resolver = Objects.requireNonNull(resolver);
        this.workSource = Objects.requireNonNull(workSource);
        executor = command -> {
            if (!handler.post(command)) throw new java.util.concurrent.RejectedExecutionException("Scan callback handler stopped");
        };
    }

    synchronized Start start(long owner, Consumer<Event> observer) {
        Objects.requireNonNull(observer);
        if (closed) return Start.CLOSED;
        if (active != null && expired(active, clock.getAsLong()))
            finish(active, Kind.TIMEOUT, List.of(), 0, "single-scan lease expired", null);
        if (active != null) return Start.BUSY;
        final Binding binding;
        final Object settings;
        final WorkSource source;
        final Attempt attempt;
        try {
            binding = resolver.resolve();
            if (binding == null) throw new IllegalStateException("wifiscanner unavailable");
            settings = binding.settings();
            source = workSource.get();
            attempt = new Attempt(owner, binding, observer);
            attempt.listener = Proxy.newProxyInstance(binding.listenerType.getClassLoader(),
                    new Class<?>[]{binding.listenerType}, (proxy, method, args) -> {
                        if (method.equals(Binding.OBJECT_EQUALS)) return proxy == args[0];
                        if (method.equals(Binding.OBJECT_HASH)) return System.identityHashCode(proxy);
                        if (method.equals(Binding.OBJECT_STRING)) return "NfcWifiScan[" + owner + "]";
                        try { callback(attempt, method, args); }
                        catch (Throwable failure) {
                            // An observer or cleanup problem must never escape into the
                            // system's listener dispatch, including its synchronous variant.
                            try { callbackFailed(attempt, failure); } catch (Throwable ignored) {}
                        }
                        return null;
                    });
        } catch (Exception | LinkageError unavailable) {
            capabilityDetail = "unsupported:" + describe(unavailable);
            return Start.UNSUPPORTED; // No startScan invocation has occurred.
        }
        capabilityDetail = binding.executorApi ? "ready:executor-api" : "ready:listener-api";
        attempt.submittedAt = clock.getAsLong();
        active = deliveryOwner = attempt;
        attempt.timeout = () -> timeout(attempt);
        if (!handler.postDelayed(attempt.timeout, LEASE_MS)) {
            active = deliveryOwner = null; closed = true; capabilityDetail = "callback-handler-stopped";
            return Start.CLOSED;
        }
        // Crossing this boundary consumes the request even if invocation throws: the service
        // may have already registered its listener or submitted work before the exception.
        try {
            if (binding.executorApi) binding.start.invoke(binding.scanner, settings, executor, attempt.listener, source);
            else binding.start.invoke(binding.scanner, settings, attempt.listener, source);
        } catch (Throwable failure) {
            Throwable original = unwrap(failure);
            finish(attempt, Kind.FAILURE, List.of(), 0, "submission failed: " + describe(original), original);
        }
        return Start.SUBMITTED;
    }

    private synchronized void callback(Attempt attempt, Method method, Object[] args) {
        if (active != attempt) return;
        long at = clock.getAsLong();
        if (expired(attempt, at)) {
            finish(attempt, Kind.TIMEOUT, List.of(), 0, "single-scan lease expired", null);
            return;
        }
        Binding binding = attempt.binding;
        if (method.equals(binding.success)) {
            if (!attempt.accepted) {
                attempt.accepted = true;
                publish(attempt, new Event(attempt.owner, Kind.ACCEPTED, attempt.submittedAt, at,
                        List.of(), 0, "request accepted; results pending", null), false);
            }
        } else if (method.equals(binding.failure)) {
            finish(attempt, Kind.FAILURE, List.of(), (Integer) args[0], (String) args[1], null);
        } else if (method.equals(binding.results)) {
            try {
                List<ScanResult> rows = new ArrayList<>();
                if (args == null || args[0] == null) throw new IllegalArgumentException("null scan data");
                for (int i = 0; i < Array.getLength(args[0]); i++) {
                    Object batch = Array.get(args[0], i);
                    ScanResult[] batchRows = (ScanResult[]) binding.getResults.invoke(batch);
                    if (batchRows == null) throw new IllegalArgumentException("null scan results");
                    for (ScanResult row : batchRows) if (row != null) rows.add(new ScanResult(row));
                }
                // ScanResult.timestamp is copied unchanged; callbacks do not refresh measurements.
                finish(attempt, Kind.RESULTS, List.copyOf(rows), 0, "owned scan results", null);
            } catch (Throwable failure) {
                Throwable original = unwrap(failure);
                finish(attempt, Kind.FAILURE, List.of(), 0, "result decoding failed: " + describe(original), original);
            }
        }
        // Full-result / period notifications are not requested or used as completion.
    }

    private synchronized void timeout(Attempt attempt) {
        if (active != attempt) return;
        long at = clock.getAsLong();
        if (expired(attempt, at)) finish(attempt, Kind.TIMEOUT, List.of(), 0, "single-scan lease expired", null);
        else handler.postDelayed(attempt.timeout, LEASE_MS - (at - attempt.submittedAt));
    }
    private static boolean expired(Attempt attempt, long at) {
        return at < attempt.submittedAt || at - attempt.submittedAt >= LEASE_MS;
    }
    synchronized void cancel(long owner) {
        if (active != null && active.owner == owner)
            finish(active, Kind.CANCELLED, List.of(), 0, "scan cancelled", null);
        else if (deliveryOwner != null && deliveryOwner.owner == owner
                && !deliveryOwner.cancelled && !deliveryOwner.terminalDelivered) {
            // The native callback may have finished and released its listener while its
            // copied result is still queued. Cancellation also owns that delivery window.
            Attempt attempt = deliveryOwner;
            attempt.cancelled = true; attempt.terminalKind = Kind.CANCELLED;
            publish(attempt, new Event(owner, Kind.CANCELLED, attempt.submittedAt, clock.getAsLong(),
                    List.of(), 0, "queued scan delivery cancelled", null), true);
        }
    }
    synchronized boolean isInFlight() {
        if (active != null && expired(active, clock.getAsLong()))
            finish(active, Kind.TIMEOUT, List.of(), 0, "single-scan lease expired", null);
        return active != null;
    }
    synchronized String capabilityDetail() { return capabilityDetail; }
    @Override public synchronized void close() {
        closed = true;
        if (active != null) finish(active, Kind.CANCELLED, List.of(), 0, "scanner closed", null);
        else if (deliveryOwner != null) cancel(deliveryOwner.owner);
    }
    private void finish(Attempt attempt, Kind kind, List<ScanResult> rows, int reason, String description, Throwable error) {
        if (active != attempt) return;
        active = null;
        attempt.cancelled = kind == Kind.CANCELLED;
        attempt.terminalKind = kind;
        handler.removeCallbacks(attempt.timeout);
        long observedAt = clock.getAsLong();
        try { attempt.binding.stop.invoke(attempt.binding.scanner, attempt.listener); }
        catch (Throwable failure) {
            Throwable original = unwrap(failure);
            description = (description == null ? "" : description) + "; listener cleanup failed: " + describe(original);
            if (error == null) error = original;
        }
        publish(attempt, new Event(attempt.owner, kind, attempt.submittedAt, observedAt, rows, reason,
                description == null ? "" : description, error), true);
    }
    private void publish(Attempt attempt, Event event, boolean terminal) {
        handler.post(() -> {
            synchronized (WifiSingleScan.this) {
                if (event.kind() != Kind.CANCELLED
                        && (closed || attempt.cancelled || deliveryOwner != attempt)) return;
                if (!terminal && attempt.terminalKind == Kind.TIMEOUT) return;
                if (terminal) {
                    if (attempt.terminalDelivered) return;
                    attempt.terminalDelivered = true;
                    if (deliveryOwner == attempt) deliveryOwner = null;
                }
            }
            try { attempt.observer.accept(event); }
            catch (Throwable ignored) { /* Client diagnostics do not own the platform scan. */ }
        });
    }
    private synchronized void callbackFailed(Attempt attempt, Throwable failure) {
        finish(attempt, Kind.FAILURE, List.of(), 0, "callback failed: " + describe(failure), failure);
    }
    private static Throwable unwrap(Throwable failure) {
        return failure instanceof InvocationTargetException wrapped && wrapped.getCause() != null ? wrapped.getCause() : failure;
    }
    private static WorkSource ownWorkSource(Context context) {
        try {
            // This constructor is system API too; compile against the normal application SDK.
            return WorkSource.class.getConstructor(int.class, String.class)
                    .newInstance(Process.myUid(), context.getOpPackageName());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Own WorkSource unavailable", unwrap(failure));
        }
    }
    private static String describe(Throwable failure) {
        try {
            String message = failure.getMessage();
            return failure.getClass().getSimpleName() + (message == null ? "" : ":" + message);
        } catch (Throwable ignored) { return "Throwable"; }
    }

    /** A resolved, exact API contract. No guessed signatures or changes to service fields. */
    static final class Binding {
        static final Method OBJECT_EQUALS, OBJECT_HASH, OBJECT_STRING;
        static {
            try {
                OBJECT_EQUALS = Object.class.getMethod("equals", Object.class);
                OBJECT_HASH = Object.class.getMethod("hashCode");
                OBJECT_STRING = Object.class.getMethod("toString");
            } catch (NoSuchMethodException impossible) { throw new ExceptionInInitializerError(impossible); }
        }
        final Object scanner;
        final Class<?> listenerType;
        final Method start, stop, success, failure, results, getResults;
        final Constructor<?> settingsConstructor;
        final Field type, band, report, ignoreLocation, hideAppOps;
        final int lowLatency, allBands, afterEachScan;
        final boolean executorApi;
        private Binding(Object scanner, Class<?> api, Class<?> settings, Class<?> listener, Class<?> data) throws ReflectiveOperationException {
            if (!api.isInstance(scanner) || !listener.isInterface() || !Modifier.isPublic(listener.getModifiers()))
                throw new IllegalArgumentException("invalid WifiScanner API objects");
            this.scanner = scanner; listenerType = listener;
            settingsConstructor = settings.getConstructor();
            Method chosen;
            boolean withExecutor;
            try { chosen = exact(api, "startScan", void.class, settings, Executor.class, listener, WorkSource.class); withExecutor = true; }
            catch (NoSuchMethodException absent) { chosen = exact(api, "startScan", void.class, settings, listener, WorkSource.class); withExecutor = false; }
            start = chosen; executorApi = withExecutor;
            stop = exact(api, "stopScan", void.class, listener);
            success = exact(listener, "onSuccess", void.class);
            failure = exact(listener, "onFailure", void.class, int.class, String.class);
            results = exact(listener, "onResults", void.class, Array.newInstance(data, 0).getClass());
            exact(listener, "onFullResult", void.class, ScanResult.class);
            exact(listener, "onPeriodChanged", void.class, int.class);
            getResults = exact(data, "getResults", ScanResult[].class);
            type = field(settings, "type", int.class); band = field(settings, "band", int.class);
            report = field(settings, "reportEvents", int.class);
            ignoreLocation = field(settings, "ignoreLocationSettings", boolean.class);
            hideAppOps = field(settings, "hideFromAppOps", boolean.class);
            lowLatency = constant(api, "SCAN_TYPE_LOW_LATENCY");
            allBands = constant(api, "WIFI_BAND_ALL");
            afterEachScan = constant(api, "REPORT_EVENT_AFTER_EACH_SCAN");
        }
        static Binding create(Object scanner, Class<?> api, Class<?> settings, Class<?> listener, Class<?> data) throws ReflectiveOperationException {
            return new Binding(scanner, api, settings, listener, data);
        }
        private static Binding resolve(Object scanner) throws ReflectiveOperationException {
            ClassLoader loader = scanner.getClass().getClassLoader();
            Class<?> api = Class.forName("android.net.wifi.WifiScanner", false, loader);
            return create(scanner, api, Class.forName(api.getName() + "$ScanSettings", false, loader),
                    Class.forName(api.getName() + "$ScanListener", false, loader),
                    Class.forName(api.getName() + "$ScanData", false, loader));
        }
        Object settings() throws ReflectiveOperationException {
            Object value = settingsConstructor.newInstance();
            type.setInt(value, lowLatency); band.setInt(value, allBands); report.setInt(value, afterEachScan);
            ignoreLocation.setBoolean(value, false); hideAppOps.setBoolean(value, false);
            return value;
        }
        private static Method exact(Class<?> owner, String name, Class<?> result, Class<?>... args) throws NoSuchMethodException {
            Method method = owner.getMethod(name, args);
            if (method.getReturnType() != result) throw new NoSuchMethodException(name + " return type");
            return method;
        }
        private static Field field(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
            Field field = owner.getField(name);
            if (field.getType() != type) throw new NoSuchFieldException(name + " field type");
            return field;
        }
        private static int constant(Class<?> owner, String name) throws ReflectiveOperationException {
            Field field = field(owner, name, int.class);
            if (!Modifier.isStatic(field.getModifiers())) throw new NoSuchFieldException(name + " is not static");
            return field.getInt(null);
        }
    }
}
