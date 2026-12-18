package io.github.tinelese.nfccardcontrol.hook;

import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Binder;
import android.os.IInterface;
import android.os.SystemClock;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Observes only this collector's calls through the actual local Wi-Fi service. */
final class WifiRequestProbe implements AutoCloseable {
    interface Call {
        Object receiver();
        Object arg(int index);
        Object proceed() throws Throwable;
        Object proceed(Object[] args) throws Throwable;
    }
    interface Interceptor { Object invoke(Call call) throws Throwable; }
    interface HookFactory { Runnable install(Executable method, Interceptor observer) throws Throwable; }
    // wificond itself allows 15s, after the runner's possible 4s wait.
    private static final long TTL = 30_000;
    private static final int LIMIT = 8;
    private final HookFactory factory;
    private final LongSupplier clock;
    private final Function<WifiManager, Object> resolver;
    private final List<Runnable> removers = new ArrayList<>();
    private final List<Attempt> attempts = new ArrayList<>();
    private final IdentityHashMap<Object, Attempt> listeners = new IdentityHashMap<>();
    private final ThreadLocal<Frame> current = new ThreadLocal<>();
    private Object boundService;
    private boolean closed;
    private long generation;
    private long bindAttemptAt;
    private String support = "unsupported", missing = "local-service";
    private record Frame(Attempt attempt, boolean service, boolean proxy) {}
    private static final class Attempt {
        final long sequence, started, generation;
        final Consumer<Bundle> observer;
        final LinkedHashMap<String, String> events = new LinkedHashMap<>();
        final String support;
        long workerStarted = -1;
        Attempt(long sequence, long started, long generation, Consumer<Bundle> observer, String support) {
            this.sequence = sequence; this.started = started; this.generation = generation;
            this.observer = observer; this.support = support;
        }
    }
    WifiRequestProbe(HookFactory factory) { this(factory, SystemClock::elapsedRealtime, WifiRequestProbe::localService); }
    // Explicit dependencies also let the contract be checked without instrumenting system_server.
    WifiRequestProbe(HookFactory factory, LongSupplier clock, Function<WifiManager, Object> resolver) {
        this.factory = factory; this.clock = clock; this.resolver = resolver;
    }
    static WifiRequestProbe disabled() { return new WifiRequestProbe(null); }

    boolean around(WifiManager wifi, long requestSeq, Consumer<Bundle> observer, BooleanSupplier scan) {
        Attempt attempt = null;
        Frame previous = current.get();
        try {
            synchronized (this) {
                if (!closed) {
                    bind(wifi);
                    prune(now());
                    if (attempts.size() == LIMIT) forget(attempts.get(0));
                    attempt = new Attempt(requestSeq, now(), generation, observer, support);
                    attempts.add(attempt);
                }
            }
            if (attempt != null) {
                current.set(new Frame(attempt, false, false));
                record(attempt, "probe", support.equals("supported") ? "ready" : support + ":" + missing);
            }
        } catch (Throwable ignored) { /* Diagnostics must never prevent the one real request. */ }
        try {
            boolean result = scan.getAsBoolean();
            record(attempt, "api", String.valueOf(result));
            return result;
        } catch (RuntimeException | Error failure) {
            record(attempt, "api!", failure(failure));
            throw failure;
        } finally { restore(previous); }
    }

    private synchronized void bind(WifiManager wifi) {
        if (factory == null) return;
        Object service;
        try { service = resolver.apply(wifi); } catch (Throwable ignored) { service = null; }
        if (service == null) {
            if (boundService != null) {
                generation++; attempts.clear(); listeners.clear(); unhook(); boundService = null;
            }
            support = "unsupported"; missing = "local-service"; return;
        }
        // Keep partial hooks stable while listeners are in flight. A wholly unsupported
        // contract can be retried later, without re-hooking on each scan retry.
        if (service == boundService && (!removers.isEmpty() || now() - bindAttemptAt < TTL)) return;
        if (service != boundService) { generation++; attempts.clear(); listeners.clear(); }
        unhook(); boundService = service; bindAttemptAt = now();
        List<String> absent = new ArrayList<>();
        final Object server = service;
        Object runner = field(server, "mWifiThreadRunner"), proxy = field(server, "mScanRequestProxy");
        Object permissions = field(server, "mWifiPermissionsUtil");
        install(server, "startScan", boolean.class, new Class<?>[]{String.class, String.class}, call -> {
            Frame frame = owned();
            if (frame == null || frame.service || call.receiver() != server) return call.proceed();
            return scoped(new Frame(frame.attempt, true, false), () -> {
                record(frame.attempt, "caller", Binder.getCallingUid() + ":" + clean((String) call.arg(0), 45));
                String idle;
                synchronized (server) { idle = fieldText(server, "mInIdleMode"); }
                record(frame.attempt, "idleSnapshot", idle);
                record(frame.attempt, "service", "entered");
                return observe(call, frame.attempt, "service");
            });
        }, absent);
        install(server, "enforceChangePermission", int.class, new Class<?>[]{String.class}, call ->
            observeOwned(call, server, "change", false), absent);
        install(server, "sendFailedScanBroadcast", void.class, new Class<?>[0], call -> {
            Frame frame = owned();
            if (frame == null || !frame.service || call.receiver() != server) return call.proceed();
            boolean held = Thread.holdsLock(server);
            String idle;
            synchronized (server) { idle = fieldText(server, "mInIdleMode"); }
            // This is the actual failure-broadcast path. The field remains a snapshot;
            // an OEM may use the same helper from more than one rejection branch.
            record(frame.attempt, "failedBroadcast", "idleSnapshot=" + idle + ",locked=" + held);
            return call.proceed();
        }, absent);
        install(permissions, "enforceCanAccessScanResults", void.class,
            new Class<?>[]{String.class, String.class, int.class, String.class}, call ->
                observeOwned(call, permissions, "access", false), absent);
        install(runner, "call", Object.class, new Class<?>[]{Supplier.class, Object.class, String.class}, call -> {
            Frame frame = owned();
            if (frame == null || !frame.service || frame.proxy || call.receiver() != runner
                || !(call.arg(0) instanceof Supplier<?> original)) return call.proceed();
            Supplier<?> wrapped = () -> {
                Frame before = current.get();
                // Even an expired attempt must mask any unrelated scope on this thread.
                current.set(new Frame(frame.attempt, true, false));
                try {
                    record(frame.attempt, "worker", "entered");
                    Object result = original.get(); record(frame.attempt, "worker", "returned"); return result;
                } catch (RuntimeException | Error failure) {
                    record(frame.attempt, "worker!", failure(failure)); throw failure;
                } finally { restore(before); }
            };
            // Only this Supplier is replaced. The timeout value and task label are untouched.
            record(frame.attempt, "runner", "entered");
            return observe(() -> call.proceed(new Object[]{wrapped, call.arg(1), call.arg(2)}), frame.attempt, "runner");
        }, absent);
        install(proxy, "startScan", boolean.class, new Class<?>[]{int.class, String.class}, call -> {
            Frame frame = owned();
            if (frame == null || !frame.service || call.receiver() != proxy) return call.proceed();
            return scoped(new Frame(frame.attempt, true, true), () -> {
                record(frame.attempt, "uid", String.valueOf(call.arg(0)));
                // These are observations on the actual Wi-Fi thread, not inferred rejection branches.
                record(frame.attempt, "state", "enabled=" + fieldText(proxy, "mScanningEnabled")
                    + ",scanner=" + (field(proxy, "mWifiScanner") == null ? "absent/unknown" : "present"));
                return observe(call, frame.attempt, "proxy");
            });
        }, absent);
        install(proxy, "retrieveWifiScannerIfNecessary", boolean.class, new Class<?>[0], call ->
            observeOwned(call, proxy, "scanner", true), absent);
        try {
            if (proxy == null) throw new ClassNotFoundException();
            Class<?> listener = Class.forName(proxy.getClass().getName() + "$ScanRequestProxyScanListener", false,
                proxy.getClass().getClassLoader());
            Constructor<?> constructor = listener.getDeclaredConstructor(proxy.getClass());
            add(constructor, call -> {
                Object result = call.proceed();
                Frame frame = owned();
                if (frame != null && frame.proxy && call.arg(0) == proxy) associate(call.receiver(), frame.attempt);
                return result;
            });
            add(method(listener, "onSuccess", void.class), call -> {
                Attempt attempt = listenerAttempt(call.receiver());
                record(attempt, "listener", "accepted");
                return call.proceed();
            });
            add(method(listener, "onFailure", void.class, int.class, String.class), call -> {
                Attempt attempt = listenerAttempt(call.receiver());
                record(attempt, "failure!", call.arg(0) + ":" + clean(String.valueOf(call.arg(1)), 90));
                return call.proceed();
            });
        } catch (Throwable ignored) { absent.add("listener"); }
        support = absent.isEmpty() ? "supported" : removers.isEmpty() ? "unsupported" : "partial";
        missing = String.join(",", absent);
    }
    private interface Action { Object run() throws Throwable; }
    private Object scoped(Frame frame, Action action) throws Throwable {
        Frame previous = current.get(); current.set(frame);
        try { return action.run(); } finally { restore(previous); }
    }
    private Object observeOwned(Call call, Object receiver, String stage, boolean proxyScope) throws Throwable {
        Frame frame = owned();
        if (frame == null || !frame.service || (proxyScope && !frame.proxy) || call.receiver() != receiver)
            return call.proceed();
        return observe(call, frame.attempt, stage);
    }
    private Object observe(Call call, Attempt attempt, String stage) throws Throwable {
        return observe(call::proceed, attempt, stage);
    }
    private Object observe(Action action, Attempt attempt, String stage) throws Throwable {
        try {
            Object result = action.run(); record(attempt, stage, resultText(result));
            return result;
        } catch (Throwable failure) { record(attempt, stage + "!", failure(failure)); throw failure; }
    }
    private void install(Object target, String name, Class<?> result, Class<?>[] parameters,
                         Interceptor callback, List<String> absent) {
        try {
            if (target == null) throw new NoSuchMethodException();
            add(method(target.getClass(), name, result, parameters), callback);
        } catch (Throwable ignored) { absent.add(name); }
    }
    private void add(Executable member, Interceptor observer) throws Throwable {
        member.setAccessible(true);
        Runnable remove = factory.install(member, call -> {
            OnceCall once = new OnceCall(call);
            try { return observer.invoke(once); }
            catch (Throwable diagnosticOrNativeFailure) {
                // An observer failure must neither skip nor repeat native execution. If native
                // execution already happened, return/rethrow that exact original outcome.
                if (!once.called) return once.proceed();
                if (once.failure != null) throw once.failure;
                return once.result;
            }
        });
        if (remove == null) throw new IllegalStateException("No hook handle");
        removers.add(remove);
    }
    private static final class OnceCall implements Call {
        private final Call call;
        boolean called;
        Object result;
        Throwable failure;
        OnceCall(Call call) { this.call = call; }
        @Override public Object receiver() { return call.receiver(); }
        @Override public Object arg(int index) { return call.arg(index); }
        @Override public Object proceed() throws Throwable { return proceedOnce(null); }
        @Override public Object proceed(Object[] args) throws Throwable { return proceedOnce(args); }
        private Object proceedOnce(Object[] args) throws Throwable {
            if (!called) {
                called = true;
                try { result = args == null ? call.proceed() : call.proceed(args); }
                catch (Throwable original) { failure = original; }
            }
            if (failure != null) throw failure;
            return result;
        }
    }
    private static Method method(Class<?> type, String name, Class<?> result, Class<?>... parameters) throws Exception {
        for (Class<?> cursor = type; cursor != null; cursor = cursor.getSuperclass()) try {
            Method method = cursor.getDeclaredMethod(name, parameters);
            if (method.getReturnType() != result) throw new NoSuchMethodException("return type");
            return method;
        } catch (NoSuchMethodException ignored) {}
        throw new NoSuchMethodException(name);
    }
    private static Object localService(WifiManager manager) {
        Object service = field(manager, "mService");
        if (isWifiService(service)) return service;
        try {
            if (service instanceof IInterface local && local.asBinder() != null) {
                Object implementation = local.asBinder().queryLocalInterface("android.net.wifi.IWifiManager");
                if (isWifiService(implementation)) return implementation;
            }
        } catch (Throwable ignored) {}
        return null;
    }
    private static boolean isWifiService(Object service) {
        for (Class<?> type = service == null ? null : service.getClass(); type != null; type = type.getSuperclass())
            if (type.getName().equals("com.android.server.wifi.WifiServiceImpl")) return true;
        return false;
    }
    private static Object field(Object target, String name) {
        if (target == null) return null;
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) try {
            Field field = type.getDeclaredField(name); field.setAccessible(true); return field.get(target);
        } catch (Throwable ignored) {}
        return null;
    }
    private static String fieldText(Object target, String name) {
        Object value = field(target, name); return value == null ? "unknown" : String.valueOf(value);
    }
    private long now() {
        try { return clock.getAsLong(); } catch (Throwable ignored) { return SystemClock.elapsedRealtime(); }
    }
    private Frame owned() { Frame frame = current.get(); return frame != null && active(frame.attempt) ? frame : null; }
    private synchronized boolean active(Attempt attempt) {
        if (attempt == null || closed || attempt.generation != generation) return false;
        prune(now()); return attempts.contains(attempt);
    }
    private void restore(Frame previous) { if (previous == null) current.remove(); else current.set(previous); }
    private synchronized void associate(Object listener, Attempt attempt) {
        try {
            if (listener == null || !active(attempt)) return;
            if (listeners.size() >= LIMIT) listeners.entrySet().removeIf(entry -> entry.getValue() == attempts.get(0));
            if (listeners.size() < LIMIT) listeners.put(listener, attempt);
        } catch (Throwable ignored) {}
    }
    private synchronized Attempt listenerAttempt(Object listener) {
        prune(now()); return listeners.get(listener);
    }
    private void prune(long now) {
        for (Attempt attempt : new ArrayList<>(attempts))
            if (now - attempt.started > TTL || now < attempt.started) forget(attempt);
    }
    private void forget(Attempt attempt) {
        attempts.remove(attempt); listeners.entrySet().removeIf(entry -> entry.getValue() == attempt);
    }
    private void record(Attempt attempt, String stage, String detail) {
        try {
            synchronized (this) {
                if (!active(attempt)) return;
                long time = now();
                long elapsed = Math.max(0, time - attempt.started);
                if (stage.equals("worker")) {
                    if (detail.equals("entered")) attempt.workerStarted = elapsed;
                    detail += "@" + elapsed + "ms";
                    if (attempt.workerStarted >= 0 && !detail.startsWith("entered")) detail += "(start@" + attempt.workerStarted + ")";
                } else if (stage.equals("api") || stage.equals("runner")) detail += "@" + elapsed + "ms";
                attempt.events.put(stage, clean(detail, 110));
                String prefix = "#" + attempt.sequence + " +" + elapsed + "ms ";
                StringBuilder important = new StringBuilder(), rest = new StringBuilder();
                attempt.events.forEach((key, value) -> {
                    if (key.endsWith("!")) append(important, key, value);
                });
                for (String key : List.of("api", "service", "failedBroadcast", "change", "access", "proxy", "runner", "worker",
                    "scanner", "caller", "idleSnapshot", "state", "listener", "probe"))
                    if (attempt.events.containsKey(key)) append(rest, key, attempt.events.get(key));
                String trace = prefix + important + (important.length() > 0 ? ";" : "") + rest;
                Bundle update = new Bundle(); update.putLong("wifiPlatformRequestSeq", attempt.sequence);
                update.putLong("wifiPlatformObservedAt", time); update.putString("wifiPlatformStatus", attempt.support);
                update.putString("wifiPlatformTrace", clean(trace, 256));
                // The collector only enqueues here. Serialize submission, including equal-ms
                // events, so an older snapshot cannot erase a newer failure on its Handler.
                if (attempt.observer != null) attempt.observer.accept(update);
            }
        } catch (Throwable ignored) { /* Observer, clock or allocation failure cannot affect native execution. */ }
    }
    private static void append(StringBuilder text, String key, String value) {
        if (text.length() > 0) text.append(';'); text.append(key).append('=').append(value);
    }
    private static String resultText(Object result) {
        if (result == null) return "null/void";
        if (result instanceof Boolean || result instanceof Integer) return result.toString();
        return result.getClass().getSimpleName();
    }
    private static String failure(Throwable error) {
        try { return error.getClass().getSimpleName() + ":" + clean(error.getMessage(), 85); }
        catch (Throwable ignored) { return "Throwable"; }
    }
    private static String clean(String value, int limit) {
        if (value == null) return "";
        StringBuilder text = new StringBuilder(Math.min(value.length(), limit));
        for (int index = 0; index < value.length() && text.length() < limit;) {
            int point = value.codePointAt(index); index += Character.charCount(point);
            if (Character.isISOControl(point) || (point >= 0xd800 && point <= 0xdfff)) point = ' ';
            if (text.length() + Character.charCount(point) > limit) break;
            text.appendCodePoint(point);
        }
        return text.toString();
    }
    synchronized void clear() {
        generation++; attempts.clear(); listeners.clear(); unhook();
        boundService = null; support = "unsupported"; missing = "local-service";
    }
    @Override public synchronized void close() { closed = true; clear(); }
    private void unhook() {
        for (Runnable remove : removers) try { remove.run(); } catch (Throwable ignored) {}
        removers.clear();
    }
}
