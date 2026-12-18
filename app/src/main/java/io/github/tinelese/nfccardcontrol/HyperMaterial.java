package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * HyperOS View material calls observed in Xiaomi's own miuix implementation; no system setting
 * writes.
 */
final class HyperMaterial {
    interface Backend {
        void enable(View view, int radius, boolean dark) throws Exception;

        void clear(View view) throws Exception;
    }

    record SystemState(boolean enabled, int style) {}

    interface SettingsReader {
        SystemState read(Context context) throws Exception;
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final int UPDATES_PER_FRAME = 6;
    private static final long READ_RETRY_DELAY_MS = 1000;
    private static final Executor settingsWorker =
            Executors.newSingleThreadExecutor(
                    task -> {
                        Thread thread = new Thread(task, "NfcMaterialSettings");
                        thread.setDaemon(true);
                        return thread;
                    });
    private static final SettingsReader secureSettings =
            context ->
                    new SystemState(
                            Settings.Secure.getInt(
                                            context.getContentResolver(),
                                            "background_blur_enable",
                                            0)
                                    == 1,
                            Settings.Secure.getInt(
                                    context.getContentResolver(), "material_style", 0));
    private static Executor readerExecutor = settingsWorker;
    private static SettingsReader settingsReader = secureSettings;
    private static Backend backend;
    private static boolean resolved;
    private static Monitor monitor;
    private static volatile SystemState systemState;
    private static volatile boolean systemPending;
    private static volatile String systemFailure = "";
    private static volatile String failure = "尚未调用";
    private static volatile int applied, cleared, active;
    private static final Map<View, Boolean> attached = new WeakHashMap<>();
    private static final Map<View, Boolean> dirty = new WeakHashMap<>();
    private static boolean refreshQueued;

    private record Appearance(
            boolean requested, boolean enabled, boolean dark, int radius, int style, boolean banner, float density) {}

    private static final class Binding {
        int radius;
        Drawable fallback;
        Drawable nativeBackground;
        Appearance state;
        boolean nativeActive;
        boolean nativeTouched;

        Binding(int radius) {
            this.radius = radius;
        }
    }

    static void bind(View view, int radius) {
        view.setClipToOutline(true);
        Binding old = (Binding) view.getTag(R.id.native_material_binding);
        if (old != null) {
            old.radius = radius;
            if (view.isAttachedToWindow()) {
                if (view.getBackground() != old.nativeBackground)
                    old.fallback = view.getBackground();
                refresh(view);
            }
            return;
        }
        view.setTag(R.id.native_material_binding, new Binding(radius));
        view.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        Binding b = binding(v);
                        b.fallback = v.getBackground();
                        attached.put(v, true);
                        observe(v.getContext());
                        refresh(v);
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        clear(v);
                        Binding b = binding(v);
                        background(v, b.fallback);
                        attached.remove(v);
                        if (attached.isEmpty() && monitor != null) monitor.cancelQueuedRead();
                        dirty.remove(v);
                        if (dirty.isEmpty() && refreshQueued) {
                            main.removeCallbacks(refreshFrame);
                            refreshQueued = false;
                        }
                        b.state = null;
                    }
                });
        if (view.isAttachedToWindow()) {
            binding(view).fallback = view.getBackground();
            attached.put(view, true);
            observe(view.getContext());
            refresh(view);
        }
    }

    private static void background(View v, Drawable drawable) {
        if (v.getBackground() == drawable) return;
        int left = v.getPaddingLeft(),
                top = v.getPaddingTop(),
                right = v.getPaddingRight(),
                bottom = v.getPaddingBottom();
        v.setBackground(drawable);
        v.setPadding(left, top, right, bottom);
    }

    private static Binding binding(View v) {
        return (Binding) v.getTag(R.id.native_material_binding);
    }

    static boolean adopt(View current, View desired) {
        Binding b = binding(current), fresh = binding(desired);
        if (b == null || fresh == null) return false;
        b.radius = fresh.radius;
        surface(current, fresh.fallback != null ? fresh.fallback : desired.getBackground());
        return true;
    }

    /** Replace an appearance fallback without overwriting or restarting an active native layer. */
    static void surface(View view, Drawable fallback) {
        Binding b = binding(view);
        if (b == null) {
            background(view, fallback);
            return;
        }
        b.fallback = fallback;
        if (!b.nativeActive) background(view, fallback);
        refresh(view);
    }

    static void refresh(View view) {
        if (binding(view) == null || !view.isAttachedToWindow()) return;
        dirty.put(view, true);
        scheduleRefresh();
    }

    private static void observe(Context context) {
        if (monitor != null) {
            if (systemPending && !monitor.readQueued && Ui.material(monitor.preferences)) readSystem(monitor);
            else retrySystem(monitor);
            return;
        }
        monitor = new Monitor(context.getApplicationContext());
        systemPending = true;
        monitor.preferences.registerOnSharedPreferenceChangeListener(preferences);
        if (Ui.material(monitor.preferences)) readSystem(monitor);
    }

    private static final class Monitor {
        final Context app;
        final SharedPreferences preferences;
        final Executor executor = readerExecutor;
        final SettingsReader reader = settingsReader;
        final ContentObserver observer =
                new ContentObserver(new Handler(Looper.getMainLooper())) {
                    @Override
                    public void onChange(boolean self) {
                        if (monitor != Monitor.this || stopped) return;
                        systemPending = true;
                        revision++;
                        if (!attached.isEmpty() && !reading && !readQueued && Ui.material(preferences)) {
                            queueRead(16);
                        }
                    }
                };
        volatile boolean stopped;
        boolean registered;
        boolean reading;
        boolean readQueued;
        long revision;
        long retryAfter;

        private final Runnable queuedRead = () -> {
            readQueued = false;
            readSystem(this);
        };

        void queueRead(long delay) {
            readQueued = main.postDelayed(queuedRead, delay);
        }

        void cancelQueuedRead() {
            if (readQueued) {
                main.removeCallbacks(queuedRead);
                readQueued = false;
            }
        }

        Monitor(Context app) {
            this.app = app;
            preferences = app.getSharedPreferences(Ui.PREFS, 0);
        }
    }

    /** Only the settings worker performs provider reads and observer registration. */
    private static void readSystem(Monitor owner) {
        if (monitor != owner || owner.stopped || owner.reading || attached.isEmpty()) return;
        owner.reading = true;
        systemPending = true;
        long revision = owner.revision;
        Runnable read =
                () -> {
                    if (owner.stopped) return;
                    SystemState state = null;
                    String error = "";
                    try {
                        if (!owner.registered) {
                            owner.app.getContentResolver()
                                    .registerContentObserver(
                                            Settings.Secure.getUriFor("background_blur_enable"),
                                            false,
                                            owner.observer);
                            try {
                                owner.app.getContentResolver().registerContentObserver(
                                        Settings.Secure.getUriFor("material_style"), false, owner.observer);
                            } catch (RuntimeException registrationFailed) {
                                owner.app.getContentResolver().unregisterContentObserver(owner.observer);
                                throw registrationFailed;
                            }
                            owner.registered = true;
                        }
                        state = owner.reader.read(owner.app);
                    } catch (Exception e) {
                        error = "系统材质状态不可读：" + e.getClass().getSimpleName();
                    }
                    SystemState result = state;
                    String resultError = error;
                    main.post(() -> finishRead(owner, revision, result, resultError));
                };
        try {
            owner.executor.execute(read);
        } catch (RejectedExecutionException e) {
            finishRead(owner, revision, null, "系统材质状态不可读：" + e.getClass().getSimpleName());
        }
    }

    private static void finishRead(Monitor owner, long revision, SystemState result, String error) {
        if (monitor != owner || owner.stopped) return;
        owner.reading = false;
        if (owner.revision != revision) {
            // An observer invalidated this read while it was in flight.
            if (Ui.material(owner.preferences)) readSystem(owner);
            return;
        }
        systemState = result;
        systemPending = false;
        systemFailure = error;
        owner.retryAfter = error.isEmpty() ? 0 : SystemClock.uptimeMillis() + READ_RETRY_DELAY_MS;
        // Include new views that waited for this read, even when the value has not changed.
        refreshAll();
    }

    /** A new screen or an explicit enable can retry failure; rendering never starts provider I/O. */
    private static void retrySystem(Monitor owner) {
        if (owner == null || owner.stopped || owner.reading || owner.readQueued || attached.isEmpty()
                || systemFailure.isEmpty() || !Ui.material(owner.preferences))
            return;
        owner.queueRead(Math.max(0, owner.retryAfter - SystemClock.uptimeMillis()));
    }

    private static final SharedPreferences.OnSharedPreferenceChangeListener preferences =
            (p, key) -> {
                if ((key == null || key.equals("material")) && monitor != null) {
                    if (!Ui.material(p)) monitor.cancelQueuedRead();
                    else if (systemPending && !monitor.readQueued) readSystem(monitor);
                    else retrySystem(monitor);
                }
                if (key == null || key.equals("material") || key.equals("theme")) refreshAll();
            };

    private static void refreshAll() {
        dirty.putAll(attached);
        scheduleRefresh();
    }

    private static void scheduleRefresh() {
        if (refreshQueued || dirty.isEmpty()) return;
        refreshQueued = true;
        main.postDelayed(refreshFrame, 16);
    }

    private static final Runnable refreshFrame =
            () -> {
                refreshQueued = false;
                // Remove the bounded batch before invoking native code, which may enqueue
                // another update or detach a view synchronously.
                ArrayList<View> batch = new ArrayList<>(UPDATES_PER_FRAME);
                var iterator = dirty.keySet().iterator();
                while (iterator.hasNext() && batch.size() < UPDATES_PER_FRAME) {
                    View view = iterator.next();
                    iterator.remove();
                    if (view != null) batch.add(view);
                }
                for (View view : batch) if (view.isAttachedToWindow()) apply(view);
                scheduleRefresh();
            };

    /** A cached answer only; an unread system state uses the normal fallback surface. */
    static boolean systemEnabled(Context c) {
        SystemState state = systemState;
        return !systemPending && state != null && state.enabled();
    }

    private static Backend backend() {
        if (!resolved) {
            resolved = true;
            try {
                backend = new NativeBackend();
            } catch (Exception e) {
                failure = "HyperOS View 材质接口不可用：" + e.getClass().getSimpleName();
            }
        }
        return backend;
    }

    private static void apply(View v) {
        Binding b = binding(v);
        if (b == null) return;
        SystemState system = systemState;
        boolean requested = Ui.material(v.getContext()),
                enabled = system != null && system.enabled(),
                dark = Ui.dark(v.getContext());
        // Do not enable a newly bound surface using a cache an observer already invalidated.
        // Existing native surfaces can wait for the result; disabling in the app still clears now.
        if (requested && systemPending) return;
        Appearance state =
                new Appearance(
                        requested,
                        enabled,
                        dark,
                        b.radius,
                        system == null ? 0 : system.style(),
                        b.fallback instanceof Ui.BannerSurface,
                        v.getResources().getDisplayMetrics().density);
        Appearance previous = b.state;
        if (state.equals(previous)) return;
        b.state = state;
        if (!requested || !enabled || !v.isAttachedToWindow() || backend() == null) {
            clear(v);
            background(v, b.fallback);
            return;
        }
        try {
            if (!b.nativeActive
                    || previous == null
                    || previous.dark() != dark
                    || previous.density() != state.density()
                    || previous.style() != state.style()) {
                // An exception may leave only some native properties set; clear that view once.
                b.nativeTouched = true;
                backend.enable(v, Math.min(400, Ui.dp(v.getContext(), 66)), dark);
                if (!b.nativeActive) active++;
                b.nativeActive = true;
                applied++;
                failure = "";
            }
            GradientDrawable tint = new GradientDrawable();
            tint.setColor(dark ? 0xa028484a : 0x38ffffff);
            tint.setCornerRadius(Ui.dp(v.getContext(), b.radius));
            tint.setStroke(Math.max(1, Ui.dp(v.getContext(), .6f)), dark ? 0x3061b5a3 : 0x99ffffff);
            b.nativeBackground =
                    b.fallback instanceof Ui.BannerSurface
                            ? new Ui.BannerSurface(v.getContext(), true)
                            : tint;
            background(v, b.nativeBackground);
        } catch (Exception e) {
            failure = "原生材质调用失败：" + e.getClass().getSimpleName();
            clear(v);
            background(v, b.fallback);
        }
    }

    private static void clear(View v) {
        Binding b = binding(v);
        if (b == null) return;
        if (backend != null && b.nativeTouched)
            try {
                backend.clear(v);
                cleared++;
            } catch (Exception ignored) {
            }
        if (b.nativeActive) active--;
        b.nativeActive = false;
        b.nativeTouched = false;
        b.nativeBackground = null;
    }

    static void prepareDiagnostic() {
        if (monitor != null && systemPending && !monitor.readQueued) readSystem(monitor);
    }

    static String diagnostic(Context c) {
        if (systemPending && !Ui.material(c)) {
            if (Looper.myLooper() == Looper.getMainLooper()) prepareDiagnostic();
            else main.post(HyperMaterial::prepareDiagnostic);
        }
        return "材质：应用 "
                + (Ui.material(c) ? "开启" : "关闭")
                + " · HyperOS 系统 "
                + (systemPending || systemState == null
                        ? "待读取" : systemEnabled(c) ? "开启" : "关闭")
                + " · 原生界面 "
                + active
                + " · 应用/清除 "
                + applied
                + "/"
                + cleared
                + " · "
                + (!systemFailure.isEmpty()
                        ? systemFailure
                        : failure.isEmpty() ? "系统接口调用完成，实际效果以设备为准" : failure);
    }

    static void testBackend(Backend value) {
        Monitor old = monitor;
        monitor = null;
        if (old != null) {
            old.stopped = true;
            old.cancelQueuedRead();
            old.preferences.unregisterOnSharedPreferenceChangeListener(preferences);
            Runnable unregister =
                    () -> old.app.getContentResolver().unregisterContentObserver(old.observer);
            try {
                old.executor.execute(unregister);
            } catch (RejectedExecutionException ignored) {
                settingsWorker.execute(unregister);
            }
        }
        main.removeCallbacks(refreshFrame);
        refreshQueued = false;
        attached.clear();
        dirty.clear();
        systemState = null;
        systemPending = false;
        systemFailure = "";
        readerExecutor = settingsWorker;
        settingsReader = secureSettings;
        backend = value;
        resolved = value != null;
        failure = "";
        applied = cleared = active = 0;
    }

    static void testSystemReader(Executor executor, SettingsReader reader) {
        if (monitor != null) throw new IllegalStateException("Set the reader before attaching views");
        readerExecutor = executor;
        settingsReader = reader;
    }

    private static final class NativeBackend implements Backend {
        final Method mode = View.class.getMethod("setMiBackgroundBlurMode", int.class);
        final Method radius = View.class.getMethod("setMiBackgroundBlurRadius", int.class);
        final Method viewMode = View.class.getMethod("setMiViewBlurMode", int.class);
        final Method blend = View.class.getMethod("setMiBackgroundBlendColors", ArrayList.class);
        final Method clearBlend = View.class.getMethod("clearMiBackgroundBlendColor");

        NativeBackend() throws Exception {}

        private void call(Method method, View view, Object... args) throws Exception {
            Object result = method.invoke(view, args);
            if (Boolean.FALSE.equals(result))
                throw new IllegalStateException(method.getName() + " rejected");
        }

        @Override
        public void enable(View view, int pixels, boolean dark) throws Exception {
            call(mode, view, 1);
            call(radius, view, pixels);
            call(viewMode, view, 1);
            // Xiaomi miuix Heavy light/dark blend token, matched to its two blend modes.
            ArrayList<Point> colors = new ArrayList<>();
            colors.add(new Point(dark ? -2141430692 : -1502909589, dark ? 19 : 18));
            colors.add(new Point(dark ? -1088479457 : -856295947, 3));
            call(blend, view, colors);
        }

        @Override
        public void clear(View view) throws Exception {
            Exception failure = null;
            try {
                call(mode, view, 0);
            } catch (Exception e) {
                failure = e;
            }
            try {
                call(viewMode, view, 0);
            } catch (Exception e) {
                failure = e;
            }
            try {
                call(radius, view, 0);
            } catch (Exception e) {
                failure = e;
            }
            try {
                call(clearBlend, view);
            } catch (Exception e) {
                failure = e;
            }
            if (failure != null) throw failure;
        }
    }
}
