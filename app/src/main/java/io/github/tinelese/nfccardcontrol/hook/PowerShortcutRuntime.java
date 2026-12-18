package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.BuildConfig;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.WalletShortcut;
import java.util.concurrent.atomic.AtomicLong;

/** All IPC is on a worker, never inside the system activity-start lock. */
final class PowerShortcutRuntime {
    private final Context context;
    private final HandlerThread thread;
    private final Handler worker;
    private final ContentObserver observer;
    private volatile boolean enabled, available, closed;
    private final String contract;
    private int refreshFailures;
    // Never hold this lock across Binder calls: redirect runs under the host's activity-start lock.
    private final Object queueLock = new Object();
    private boolean refreshQueued, publishQueued;
    private boolean watching;
    private boolean watchingUnlock;
    private final BroadcastReceiver unlocked = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) { refreshFailures = 0; requestRefresh(); }
    };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (intent.getData() == null || !"io.github.tinelese.nfccardcontrol".equals(intent.getData().getSchemeSpecificPart())) return;
            available = false; refreshFailures = 0; requestRefresh();
        }
    };
    private final AtomicLong matches = new AtomicLong(), redirects = new AtomicLong();
    private final AtomicLong calls = new AtomicLong(), related = new AtomicLong();
    private final java.util.ArrayDeque<String> routes = new java.util.ArrayDeque<>();
    private long diagnosticGeneration, diagnosticClearedAt = -1;
    private volatile String refreshError = "";
    private final Uri uri = Uri.parse("content://" + EnvironmentProvider.AUTHORITY + "/shortcut");
    PowerShortcutRuntime(Context context, String contract) {
        this(context, contract, null);
    }
    PowerShortcutRuntime(Context context, String contract, Looper sharedLooper) {
        this.context = context; this.contract = contract;
        if (sharedLooper == null) {
            thread = new HandlerThread("NfcPowerEntry"); thread.start(); sharedLooper = thread.getLooper();
        } else thread = null;
        worker = new Handler(sharedLooper);
        observer = new ContentObserver(worker) { @Override public void onChange(boolean selfChange) { requestRefresh(); } };
        worker.post(() -> {
            synchronized (PowerShortcutRuntime.this) {
            if (closed) return;
            try { context.getContentResolver().registerContentObserver(uri, false, observer); }
            catch (RuntimeException ignored) {}
            IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
            filter.addAction(Intent.ACTION_PACKAGE_REMOVED); filter.addAction(Intent.ACTION_PACKAGE_CHANGED); filter.addDataScheme("package");
            try { context.registerReceiver(packages, filter, null, worker, Context.RECEIVER_NOT_EXPORTED); watching = true; }
            catch (RuntimeException ignored) {}
            try { context.registerReceiver(unlocked, new IntentFilter(Intent.ACTION_USER_UNLOCKED), null, worker, Context.RECEIVER_NOT_EXPORTED); watchingUnlock = true; }
            catch (RuntimeException ignored) {}
            }
            refresh();
        });
    }
    private void requestRefresh() { synchronized (queueLock) {
        if (closed || refreshQueued) return;
        // A real change supersedes a delayed reconnect. Several notifications already
        // waiting on this looper share one read of the latest configuration.
        worker.removeCallbacks(refreshTask);
        refreshQueued = worker.post(refreshTask);
    } }
    private void refresh() {
        synchronized (queueLock) {
            refreshQueued = false;
            if (closed) return;
            worker.removeCallbacks(refreshTask);
        }
        try {
            Bundle config = context.getContentResolver().call(uri, "shortcutConfig", null, null);
            if (closed) return;
            if (config != null) synchronized (routes) {
                long next = config.getLong("diagnosticGeneration", 0);
                if (next > diagnosticGeneration) {
                    diagnosticGeneration = next; diagnosticClearedAt = SystemClock.elapsedRealtime(); routes.clear();
                }
            }
            boolean activityAvailable = context.getPackageManager().getActivityInfo(new ComponentName("io.github.tinelese.nfccardcontrol", WalletShortcut.ACTIVITY), 0).enabled;
            synchronized (queueLock) {
                if (closed) return;
                enabled = config != null && config.getBoolean("enabled"); available = activityAvailable;
                refreshFailures = 0; refreshError = "";
            }
            publish();
        } catch (Exception e) {
            synchronized (queueLock) {
                if (closed) return;
                enabled = false; available = false; refreshError = e.getClass().getSimpleName();
                if (++refreshFailures <= 12 && !refreshQueued) worker.postDelayed(refreshTask, 5000);
            }
            publish();
        }
    }
    Intent redirect(Intent original) {
        return redirect(original, "obtainStarter");
    }
    Intent redirect(Intent original, String entry) {
        if (closed) return original;
        long observedAt = SystemClock.elapsedRealtime();
        calls.incrementAndGet();
        // Unrelated activity starts need neither IPC nor a worker wakeup. The cheap
        // call counter is included in the next actual NFC/configuration report.
        if (!WalletShortcut.related(original)) return original;
        related.incrementAndGet();
        boolean matched = WalletShortcut.matches(original);
        synchronized (routes) {
            if (observedAt > diagnosticClearedAt)
                routes.addLast(entry + " · " + WalletShortcut.describe(original) + " · match=" + matched);
            while (routes.size() > 8) routes.removeFirst();
        }
        if (matched) matches.incrementAndGet();
        boolean replace = matched && enabled && available && !contract.isEmpty();
        if (replace) redirects.incrementAndGet();
        synchronized (queueLock) {
            if (closed) return original;
            if (!publishQueued) publishQueued = worker.post(publishTask);
        }
        return replace ? WalletShortcut.redirect(original) : original;
    }
    private final Runnable publishTask = () -> {
        synchronized (queueLock) { publishQueued = false; }
        publish();
    };
    private final Runnable refreshTask = this::refresh;
    private void publish() {
        if (closed) return;
        Bundle status = new Bundle(); status.putString("version", BuildConfig.VERSION_NAME);
        status.putBoolean("enabled", enabled); status.putBoolean("available", available);
        status.putString("contract", contract.isEmpty() ? "系统启动入口未匹配，保留原入口" : contract);
        status.putLong("matches", matches.get()); status.putLong("redirects", redirects.get());
        status.putLong("calls", calls.get()); status.putLong("related", related.get()); status.putString("error", refreshError);
        synchronized (routes) {
            status.putString("routes", String.join("\n", routes));
            status.putLong("diagnosticGeneration", diagnosticGeneration);
        }
        try { context.getContentResolver().call(uri, "shortcutStatus", null, status); } catch (RuntimeException ignored) {}
    }
    synchronized void close() {
        synchronized (queueLock) {
            closed = true; enabled = false; available = false; refreshQueued = publishQueued = false;
            worker.removeCallbacksAndMessages(null);
        }
        try { context.getContentResolver().unregisterContentObserver(observer); } catch (RuntimeException ignored) {}
        if (watching) try { context.unregisterReceiver(packages); } catch (RuntimeException ignored) {}
        if (watchingUnlock) try { context.unregisterReceiver(unlocked); } catch (RuntimeException ignored) {}
        if (thread != null) thread.quitSafely();
    }
}
