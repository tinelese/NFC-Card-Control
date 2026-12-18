package io.github.tinelese.nfccardcontrol;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.SelectionEvidence;

import io.github.libxposed.service.HookedTarget;
import io.github.libxposed.service.XposedService;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class ProbeController {
    private final ProbeApp app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AsyncLane walletLane, snapshotLane, rootLane, frameworkLane, statusLane, configLane,
            uiReadLane, copyLane, environmentLane, learningReadLane, learningActionLane;
    final UiTasks tasks = new UiTasks(main, this::feedbackChanged, false);
    private final DiagnosticExport diagnosticExport;
    private long commandFeedback;
    private String commandKey = "";
    private String frameworkSummary = "LSPosed 状态尚未读取", targetSummary = "进程注入状态：尚未读取";
    private Bundle injectionCache = new Bundle();
    private XposedService statusService;
    private long statusGeneration;
    private boolean statusRefreshPending;
    private record SnapshotWaiter(long epoch, Consumer<Bundle> completion) {}
    private record FrameworkStatus(String framework, String targets, Bundle injection,
            boolean scoped, List<HookedTarget> running) {}

    private static final int MAX_SNAPSHOT_WAITERS = 8;
    private final List<SnapshotWaiter> snapshotWaiters = new ArrayList<>();
    private boolean snapshotInFlight, restartInFlight;
    private boolean reloadInFlight, scopeInFlight;
    private long reloadFeedback;
    private Runnable reloadTimeout;
    private java.util.Set<String> reloadWaiting = java.util.Set.of();
    private XposedService reloadService;
    private XposedService scopeService;
    private Runnable scopeTimeout;
    private String outstandingControl = "";
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Runnable> feedbackListeners = new CopyOnWriteArrayList<>();
    private boolean changeScheduled, feedbackPending;
    private final Runnable dispatchChanges = this::dispatchChanges;
    private long snapshotEpoch;
    private static final long LEARNING_READ_TIMEOUT = 15000;
    private static final long LEARNING_ACTION_TIMEOUT = 20000;
    private static final int MAX_LEARNING_ACTIONS = 8;
    /** The physical call retains only this ticket after its page detaches. */
    static final class LearningRead {
        final String kind, id;
        private Consumer<Bundle> completion;
        private volatile boolean cancelled;
        private long storeEpoch, generation;

        LearningRead(String kind, String id, Consumer<Bundle> completion) {
            this.kind = kind;
            this.id = id;
            this.completion = completion;
        }

        private void complete(Bundle response) {
            Consumer<Bundle> callback = completion;
            completion = null;
            if (callback != null) callback.accept(response);
        }
    }
    private LearningRead pendingLearningRead;
    private Runnable pendingLearningReadTimeout;
    private long learningEpoch, learningStoreEpoch;
    private final ArrayDeque<LearningAction> learningActionQueue = new ArrayDeque<>();
    private final Map<String, LearningAction> learningActions = new LinkedHashMap<>();
    record LearningUpdate(long sequence, long storeEpoch, Bundle metadata) {}
    private final Map<String, LearningUpdate> learningUpdates = new LinkedHashMap<>();
    private long learningUpdateSequence;

    private static final class LearningAction {
        final String id, action, key;
        final long revision, feedback, storeEpoch, generation;
        Consumer<Bundle> completion;
        Runnable waitingTimeout;
        boolean delivered;

        LearningAction(String id, String action, long revision, String key, long feedback,
                long storeEpoch, long generation,
                Consumer<Bundle> completion) {
            this.id = id;
            this.action = action;
            this.revision = revision;
            this.key = key;
            this.feedback = feedback;
            this.storeEpoch = storeEpoch;
            this.generation = generation;
            this.completion = completion;
        }
    }
    private final List<Consumer<Boolean>> overlayWaiters = new ArrayList<>();
    private boolean overlayChecking;
    private long overlayFeedback;
    Bundle snapshot = new Bundle();
    long diagnosticClearRevision;
    private boolean awaitingClearedSnapshot;
    private static final String INITIAL_MESSAGE = "请在 LSPosed 启用模块并允许静态作用域，然后刷新卡片。";
    String message = INITIAL_MESSAGE;
    private long walletEpoch;
    private long pendingClearGeneration = Long.MIN_VALUE;
    private String pendingClearMessage = "";
    boolean busy;
    boolean connected;
    Boolean pendingSimpleSwipe;
    Boolean pendingPowerEntry;
    Boolean overlayAllowed;
    long snapshotAt = -1;
    private boolean observing;
    private final Runnable pollVisible = this::pollVisible;
    private final Runnable snapshotSettled = this::snapshotSettled;
    private boolean waitingForSnapshotLane;
    private boolean scopeRequested;
    private long scopeEpoch, scopeFeedback;
    private long operation;
    private static final long FRAMEWORK_STATUS_INTERVAL = 10000;
    private long lastFrameworkStatus = -FRAMEWORK_STATUS_INTERVAL;
    private long baseline, deadline;
    private String target = "", generation = "";

    ProbeController(ProbeApp app) {
        this(
                app,
                Executors.newSingleThreadExecutor(),
                Executors.newSingleThreadExecutor(),
                Executors.newSingleThreadExecutor(),
                Executors.newSingleThreadExecutor(),
                Executors.newSingleThreadExecutor());
    }

    ProbeController(
            ProbeApp app,
            java.util.concurrent.Executor wallet,
            java.util.concurrent.Executor root,
            java.util.concurrent.Executor framework,
            java.util.concurrent.Executor status) {
        this(app, wallet, wallet, root, framework, status);
    }

    ProbeController(
            ProbeApp app,
            java.util.concurrent.Executor wallet,
            java.util.concurrent.Executor snapshots,
            java.util.concurrent.Executor root,
            java.util.concurrent.Executor framework,
            java.util.concurrent.Executor status) {
        this(app, wallet, snapshots, root, framework, status, Executors.newSingleThreadExecutor());
    }

    ProbeController(
            ProbeApp app,
            java.util.concurrent.Executor wallet,
            java.util.concurrent.Executor snapshots,
            java.util.concurrent.Executor root,
            java.util.concurrent.Executor framework,
            java.util.concurrent.Executor status,
            java.util.concurrent.Executor config) {
        this(app, wallet, snapshots, root, framework, status, config,
                Executors.newSingleThreadExecutor(), Executors.newSingleThreadExecutor());
    }

    ProbeController(
            ProbeApp app,
            java.util.concurrent.Executor wallet,
            java.util.concurrent.Executor snapshots,
            java.util.concurrent.Executor root,
            java.util.concurrent.Executor framework,
            java.util.concurrent.Executor status,
            java.util.concurrent.Executor config,
            java.util.concurrent.Executor uiRead,
            java.util.concurrent.Executor copy) {
        this(app, wallet, snapshots, root, framework, status, config, uiRead, copy,
                Executors.newSingleThreadExecutor());
    }

    ProbeController(
            ProbeApp app,
            java.util.concurrent.Executor wallet,
            java.util.concurrent.Executor snapshots,
            java.util.concurrent.Executor root,
            java.util.concurrent.Executor framework,
            java.util.concurrent.Executor status,
            java.util.concurrent.Executor config,
            java.util.concurrent.Executor uiRead,
            java.util.concurrent.Executor copy,
            java.util.concurrent.Executor environment) {
        this(app, wallet, snapshots, root, framework, status, config, uiRead, copy, environment,
                Executors.newSingleThreadExecutor(), Executors.newSingleThreadExecutor());
    }

    ProbeController(
            ProbeApp app,
            java.util.concurrent.Executor wallet,
            java.util.concurrent.Executor snapshots,
            java.util.concurrent.Executor root,
            java.util.concurrent.Executor framework,
            java.util.concurrent.Executor status,
            java.util.concurrent.Executor config,
            java.util.concurrent.Executor uiRead,
            java.util.concurrent.Executor copy,
            java.util.concurrent.Executor environment,
            java.util.concurrent.Executor learningRead,
            java.util.concurrent.Executor learningAction) {
        this.app = app;
        walletLane = new AsyncLane(wallet, main);
        snapshotLane = new AsyncLane(snapshots, main);
        rootLane = new AsyncLane(root, main);
        frameworkLane = new AsyncLane(framework, main);
        statusLane = new AsyncLane(status, main);
        configLane = new AsyncLane(config, main);
        uiReadLane = new AsyncLane(uiRead, main);
        copyLane = new AsyncLane(copy, main);
        environmentLane = new AsyncLane(environment, main);
        learningReadLane = new AsyncLane(learningRead, main);
        learningActionLane = new AsyncLane(learningAction, main);
        diagnosticExport = new DiagnosticExport(app, tasks, main, Executors.newSingleThreadExecutor());
    }

    void subscribe(Runnable listener) {
        if (!listeners.addIfAbsent(listener)) return;
        if (listeners.size() == 1) {
            tasks.setObserved(true);
            main.removeCallbacks(pollVisible);
            main.post(pollVisible);
        }
    }

    void unsubscribe(Runnable listener) {
        listeners.remove(listener);
        if (listeners.isEmpty()) {
            if (waitingForSnapshotLane) snapshotLane.whenReleased(null);
            waitingForSnapshotLane = false;
            tasks.setObserved(!feedbackListeners.isEmpty());
            main.removeCallbacks(pollVisible);
            cancelUnobservedDispatch();
        }
    }

    void observeFeedback(Runnable listener, boolean visible) {
        if (visible) feedbackListeners.addIfAbsent(listener);
        else feedbackListeners.remove(listener);
        tasks.setObserved(!listeners.isEmpty() || !feedbackListeners.isEmpty());
        if (!visible) cancelUnobservedDispatch();
    }

    private void cancelUnobservedDispatch() {
        if (feedbackListeners.isEmpty()) feedbackPending = false;
        if (!changeScheduled || !listeners.isEmpty() || feedbackPending) return;
        main.removeCallbacks(dispatchChanges);
        changeScheduled = false;
    }

    private void snapshotSettled() {
        if (!waitingForSnapshotLane) return;
        waitingForSnapshotLane = false;
        scheduleVisibleRefresh(0);
    }

    private void scheduleVisibleRefresh(long delay) {
        main.removeCallbacks(pollVisible);
        if (!listeners.isEmpty()) main.postDelayed(pollVisible, delay);
    }

    /**
     * Observe only while a UI is visible; never scan, probe the chip or replace an in-flight
     * command.
     */
    private void pollVisible() {
        if (listeners.isEmpty()) return;
        if (SystemClock.elapsedRealtime() - lastFrameworkStatus >= FRAMEWORK_STATUS_INTERVAL) refreshFrameworkStatus();
        if (observing) return;
        if (snapshotLane.occupied()) {
            // The physical snapshot completion resumes observation, even after a UI timeout.
            // Only the independent framework status check needs a timer while the lane is busy.
            waitingForSnapshotLane = true;
            snapshotLane.whenReleased(snapshotSettled);
            if (app.framework != null) {
                long remaining = FRAMEWORK_STATUS_INTERVAL - (SystemClock.elapsedRealtime() - lastFrameworkStatus);
                if (remaining > 0) main.postDelayed(pollVisible, remaining);
            }
            return;
        }
        observing = true;
        long token = operation;
        rpc(
                "snapshot",
                new Bundle(),
                response -> {
                    observing = false;
                    if (token == operation && !"STALE".equals(response.getString("code"))) {
                        connected = "OK".equals(response.getString("code"));
                        if (connected) acceptSnapshot(response);
                        changed();
                    }
                    main.removeCallbacks(pollVisible);
                    if (!listeners.isEmpty()) main.postDelayed(pollVisible, 750);
                });
    }

    private void finishPendingClear(String result) {
        if (pendingClearGeneration == Long.MIN_VALUE) return;
        if (pendingClearMessage.equals(message)) {
            message = result;
            if ("clearLearning".equals(tasks.selected) && !tasks.pending && pendingClearMessage.equals(tasks.text))
                tasks.notice(result);
        }
        pendingClearGeneration = Long.MIN_VALUE;
        pendingClearMessage = "";
    }

    private boolean acceptSnapshot(Bundle response) {
        // An unrelated card read can finish after a learning mutation on its own lane.
        // Preserve newer revisions of rows also present in that response.
        Bundle previousSmart = snapshot.getBundle("smart");
        Bundle incomingSmart = response.getBundle("smart");
        boolean sameWallet = snapshot.getString("generation", "")
                .equals(response.getString("generation", ""));
        long previousGeneration = learningGeneration(previousSmart);
        long incomingGeneration = learningGeneration(incomingSmart);
        if (sameWallet && previousGeneration != Long.MIN_VALUE
                && incomingGeneration != Long.MIN_VALUE && incomingGeneration < previousGeneration)
            return false;
        if (!sameWallet) {
            ++walletEpoch;
            finishPendingClear("钱包已变化，原清空结果待确认");
        }
        boolean sameLearningStore = sameWallet && previousGeneration == incomingGeneration;
        if (!sameLearningStore) {
            ++learningStoreEpoch;
            ++learningEpoch;
            learningUpdates.clear();
        }
        if (sameLearningStore && previousSmart != null && incomingSmart != null)
            mergeLearningSnapshot(previousSmart, incomingSmart, incomingGeneration);
        if (pendingClearGeneration != Long.MIN_VALUE && incomingGeneration == pendingClearGeneration
                && incomingSmart != null && Boolean.FALSE.equals(incomingSmart.get("learningClearPending"))) {
            finishPendingClear("已清空本模块学习，保留小米位置配置");
        } else if (pendingClearGeneration != Long.MIN_VALUE && incomingGeneration > pendingClearGeneration) {
            finishPendingClear("学习档案已更新，原清空结果待确认");
        }
        response.putBundle("injectionUi", injectionCache);
        snapshot = response;
        if (awaitingClearedSnapshot) {
            awaitingClearedSnapshot = false;
            diagnosticClearRevision++;
        }
        connected = true;
        snapshotAt = SystemClock.elapsedRealtime();
        if (INITIAL_MESSAGE.equals(message)) message = "独立控制器已连接，可直接选择普通卡。";

        Bundle control = UiState.child(response, "control");
        Bundle last = UiState.child(control, "last");
        if (!busy
                && !walletLane.occupied()
                && !control.isEmpty()
                && control.getString("activeId", "").isEmpty()) outstandingControl = "";
        if (outstandingControl.equals(last.getString("id")) && last.getBoolean("terminal"))
            outstandingControl = "";
        return true;
    }

    void changed() {
        if (!listeners.isEmpty()) scheduleChange();
    }

    private void feedbackChanged() {
        feedbackPending = !feedbackListeners.isEmpty();
        if (feedbackPending || !listeners.isEmpty()) scheduleChange();
    }

    private void scheduleChange() {
        if (changeScheduled) return;
        changeScheduled = true;
        main.post(dispatchChanges);
    }

    private void dispatchChanges() {
        boolean notifyFeedback = feedbackPending;
        feedbackPending = false;
        changeScheduled = false;
        for (Runnable listener : listeners) listener.run();
        if (notifyFeedback)
            for (Runnable listener : feedbackListeners) listener.run();
    }

    void say(String text) {
        message = text;
        if (!commandKey.isEmpty()) {
            if (busy) tasks.progress(commandKey, text);
            else {
                // Reads begun before a mutation finishes cannot roll back its confirmed result.
                snapshotEpoch++;
                String key = commandKey;
                commandKey = "";
                tasks.finish(key, commandFeedback, text);
            }
        } else tasks.notice(text);
        changed();
    }

    private boolean beginCommand(String key, String label) {
        if (busy) {
            tasks.notice("卡片操作进行中，请稍候");
            return false;
        }
        if (restartInFlight) {
            tasks.notice("智能卡进程正在重启，请稍候");
            return false;
        }
        if (reloadInFlight) {
            tasks.notice("模块正在热重载，完成后可操作卡片");
            return false;
        }
        if (walletLane.occupied()) {
            tasks.notice("智能卡服务仍在应答中，尚未重复提交");
            return false;
        }
        if (!outstandingControl.isEmpty()) {
            tasks.notice("上次切卡结果仍待确认，请先刷新卡片与连接");
            return false;
        }
        commandKey = key;
        busy = true;
        snapshotEpoch++;
        commandFeedback = tasks.begin(key, label);
        return true;
    }

    void notice(String text) {
        message = text;
        tasks.notice(text);
        changed();
    }

    private void finishTask(String key, long id, String text) {
        if (!tasks.current(key, id)) return;
        message = text;
        tasks.finish(key, id, text);
        changed();
    }

    List<Bundle> cards() {
        ArrayList<Bundle> cards = snapshot.getParcelableArrayList("cards");
        return cards == null ? List.of() : cards;
    }

    String name(String aid) {
        for (Bundle b : cards())
            if (aid.equalsIgnoreCase(b.getString("aid", ""))) return b.getString("name", "未命名卡片");
        return aid.isEmpty() || "none".equals(aid) ? "未指定" : "列表外卡片";
    }

    private String readFrameworkText(XposedService service, List<String> scopes) {
        try {
            return service.getFrameworkName()
                    + " · API "
                    + service.getApiVersion()
                    + " · 已授权 "
                    + String.join(", ", scopes)
                    + (Contract.hasRequiredScopes(scopes)
                            ? " · 智能卡 + system + NFC服务已授权"
                            : " · 缺少智能卡、system或NFC服务授权");
        } catch (RuntimeException e) {
            return "LSPosed 服务已断开";
        }
    }

    String frameworkText() {
        return app.framework == null ? "LSPosed 服务尚未连接" : frameworkSummary;
    }

    String targetStatus() {
        return app.framework == null ? "进程注入状态：框架未连接" : targetSummary;
    }

    void frameworkConnectionChanged() {
        refreshFrameworkStatus();
        if (waitingForSnapshotLane) scheduleVisibleRefresh(0);
        changed();
    }

    private void frameworkStatusSettled() {
        if (statusRefreshPending) {
            statusRefreshPending = false;
            main.post(this::refreshFrameworkStatus);
        }
        if (waitingForSnapshotLane && app.framework != null
                && SystemClock.elapsedRealtime() - lastFrameworkStatus >= FRAMEWORK_STATUS_INTERVAL)
            scheduleVisibleRefresh(0);
    }

    void refreshFrameworkStatus() {
        XposedService expected = app.framework;
        reconcileScopeService(expected);
        if (statusService != expected) {
            statusService = expected;
            ++statusGeneration;
            clearFrameworkStatus("尚未读取");
            statusRefreshPending = expected != null && statusLane.occupied();
        }
        if (expected == null || statusLane.occupied()) return;
        long sampleGeneration = statusGeneration;
        long reloadAtRead = reloadFeedback, scopeAtRead = scopeEpoch;
        boolean mutationsSettledAtRead = !frameworkLane.occupied();
        lastFrameworkStatus = SystemClock.elapsedRealtime();
        statusLane.submit(
                10000,
                () -> {
                    // A status sample belongs to one service and one target-list read.
                    List<HookedTarget> running = expected.getRunningTargets();
                    List<String> scopes = expected.getScope();
                    return new FrameworkStatus(readFrameworkText(expected, scopes),
                            readTargetStatus(running), injectionUi(running),
                            scopes.containsAll(Contract.requiredScopes()), running);
                },
                value -> {
                    if (app.framework != expected || statusGeneration != sampleGeneration) return;
                    frameworkSummary = value.framework();
                    targetSummary = value.targets();
                    injectionCache = value.injection();
                    snapshot.putBundle("injectionUi", injectionCache);
                    if (mutationsSettledAtRead && scopeInFlight && scopeAtRead == scopeEpoch
                            && (value.scoped() || scopeService != expected)
                            && !frameworkLane.occupied()) {
                        scopeInFlight = false;
                        scopeRequested = value.scoped();
                        scopeEpoch++;
                        clearScopeTimeout();
                        finishTask("scope", scopeFeedback, value.scoped()
                                ? "所需作用域均已授权" : "框架已重新连接，可重新申请缺失的作用域");
                    }
                    if (mutationsSettledAtRead && reloadInFlight && reloadAtRead == reloadFeedback
                            && !frameworkLane.occupied())
                        reconcileReloadStatus(expected, value.running());
                    changed();
                },
                error -> {
                    if (app.framework == expected && statusGeneration == sampleGeneration)
                        clearFrameworkStatus("读取失败，请稍后刷新");
                },
                () -> {
                    if (app.framework == expected && statusGeneration == sampleGeneration)
                        clearFrameworkStatus("读取超时，请稍后刷新");
                },
                this::frameworkStatusSettled);
    }

    private void clearFrameworkStatus(String reason) {
        frameworkSummary = "LSPosed 状态" + reason;
        targetSummary = "进程注入状态：" + reason;
        injectionCache = new Bundle();
        snapshot.putBundle("injectionUi", injectionCache);
        changed();
    }

    private static boolean managedTarget(HookedTarget target) {
        return target.getProcessName().startsWith(Contract.WALLET)
                || Contract.NFC.equals(target.getProcessName())
                || Contract.isSystemTarget(target.getUid(), target.getProcessName());
    }

    private void reconcileReloadStatus(XposedService service, List<HookedTarget> running) {
        List<HookedTarget> managed = running.stream().filter(ProbeController::managedTarget)
                .collect(java.util.stream.Collectors.toList());
        if (reloadService != service) {
            // Old handles cannot be reused after rebinding. The new service is authoritative;
            // retain the gate if any managed process is still reloading, regardless of its PID.
            if (managed.stream().anyMatch(t -> t.getState() == HookedTarget.State.RELOADING)) return;
            boolean updated = !managed.isEmpty() && managed.stream().allMatch(
                    t -> t.getState() == HookedTarget.State.UP_TO_DATE
                            && t.getLoadedVersionCode() == BuildConfig.VERSION_CODE);
            reloadWaiting.clear();
            finishReloadIfSettled(updated ? "重连后已确认进程更新完成"
                    : "框架已重新连接，当前没有热重载在执行；可重新检查待更新进程");
            return;
        }
        for (String name : List.copyOf(reloadWaiting)) {
            List<HookedTarget> matches = running.stream()
                    .filter(t -> name.equals(t.getProcessName()))
                    .collect(java.util.stream.Collectors.toList());
            if (matches.isEmpty() || matches.stream().allMatch(t ->
                    t.getState() == HookedTarget.State.UP_TO_DATE
                            || t.getState() == HookedTarget.State.FAILED))
                reloadWaiting.remove(name);
        }
        boolean updated = !managed.isEmpty() && managed.stream().allMatch(
                t -> t.getState() == HookedTarget.State.UP_TO_DATE
                        && t.getLoadedVersionCode() == BuildConfig.VERSION_CODE);
        finishReloadIfSettled(updated ? "进程状态已确认更新完成"
                : "已确认热重载结束，仍有进程待更新；可重新检查");
    }

    private void clearScopeTimeout() {
        if (scopeTimeout != null) main.removeCallbacks(scopeTimeout);
        scopeTimeout = null;
    }

    private void reconcileScopeService(XposedService service) {
        if (scopeService == service) return;
        clearScopeTimeout();
        // A new service cannot release an entered call on the shared framework lane.
        if (scopeInFlight && frameworkLane.occupied()) return;
        boolean waiting = scopeInFlight;
        scopeInFlight = false;
        scopeRequested = false;
        scopeService = service;
        ++scopeEpoch;
        if (waiting) finishTask("scope", scopeFeedback, service == null
                ? "框架连接已断开，可重连后检查作用域"
                : "框架已重新连接，可重新检查作用域");
    }

    void requestScope(boolean explicit) {
        XposedService service = app.framework;
        reconcileScopeService(service);
        if (service == null) {
            if (explicit) notice("LSPosed 尚未连接，请先启用模块");
            return;
        }
        if (!explicit && scopeRequested) return;
        if (scopeInFlight) {
            if (explicit) tasks.notice("作用域申请正在等待框架或授权回复");
            return;
        }
        scopeRequested = true;
        scopeService = service;
        scopeInFlight=true;long ticket=++scopeEpoch;
        long id = explicit ? tasks.begin("scope", "正在检查作用域") : 0;
        scopeFeedback = id;
        java.util.concurrent.atomic.AtomicBoolean requested = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean checked = new java.util.concurrent.atomic.AtomicBoolean();
        clearScopeTimeout();
        scopeTimeout = () -> {
            if (scopeInFlight && ticket == scopeEpoch) {
                scopeTimeout = null;
                finishTask("scope", id, "作用域申请仍待框架回复，可继续使用其他功能");
            }
        };
        main.postDelayed(scopeTimeout, 45000);
        boolean submitted =
                frameworkLane.submit(
                        12000,
                        () -> {
                            if (service.getApiVersion() < 102) {
                                checked.set(true);
                                return "框架未提供 API 102";
                            }
                            if (service.getScope().containsAll(Contract.requiredScopes())) {
                                checked.set(true);
                                return "所需作用域均已授权";
                            }
                            service.requestScope(
                                    Contract.requiredScopes(),
                                    new XposedService.OnScopeEventListener() {
                                        @Override
                                        public void onScopeRequestApproved(List<String> approved) {
                                            main.post(
                                                    () -> {
                                                        if(ticket!=scopeEpoch || app.framework != service)return;
                                                        scopeInFlight = false;
                                                        clearScopeTimeout();
                                                        finishTask(
                                                                "scope", id, "作用域授权已收到；新增作用域需首次注入");
                                                    });
                                        }

                                        @Override
                                        public void onScopeRequestFailed(String error) {
                                            main.post(
                                                    () -> {
                                                        if(ticket!=scopeEpoch || app.framework != service)return;
                                                        scopeInFlight = false;
                                                        clearScopeTimeout();
                                                        finishTask(
                                                                "scope", id, "作用域申请未完成：" + error);
                                                    });
                                        }
                                    });
                            requested.set(true);
                            return "";
                        },
                        result -> {
                            if (ticket != scopeEpoch || app.framework != service) return;
                            if (!result.isEmpty()) {
                                scopeInFlight = false;
                                finishTask("scope", id, result);
                            } else tasks.progress("scope", "等待 LSPosed 授权回复");
                        },
                        error -> {
                            if (ticket != scopeEpoch || app.framework != service) return;
                            scopeInFlight = false;
                            finishTask("scope", id, "作用域检查失败：" + error.getClass().getSimpleName());
                        },
                        () -> {
                            finishTask("scope", id, "框架应答超时，申请结果待确认；可继续使用其他功能");
                        },
                        () -> {
                            if (ticket == scopeEpoch && (!requested.get() || app.framework != service)) {
                                scopeInFlight = false;
                                scopeRequested = app.framework == service && checked.get();
                                clearScopeTimeout();
                                if (app.framework != service) {
                                    reconcileScopeService(app.framework);
                                    finishTask("scope", id, "框架连接已变化，可重新检查作用域");
                                }
                            }
                        });
        if (!submitted) {
            scopeInFlight = false;
            scopeRequested = false;
            clearScopeTimeout();
            finishTask("scope", id, "框架仍在处理上次请求，未重复提交");
        }
    }

    void refresh() {
        long id = tasks.begin("refresh", "正在刷新卡片与连接");
        if (id < 0) return;
        refreshFrameworkStatus();
        long version = operation;
        rpc(
                "snapshot",
                new Bundle(),
                response -> {
                    String result = response.getString("message", "连接未完成");
                    if ("OK".equals(response.getString("code"))) {
                        result = version == operation && acceptSnapshot(response)
                                ? "卡片与连接已刷新" : "状态已有更新，已忽略过期刷新结果";
                    }
                    finishTask("refresh", id, result);
                });
    }

    private void accept(Bundle response) {
        if ("OK".equals(response.getString("code"))) {
            acceptSnapshot(response);
            message = "独立控制器已连接，可直接选择普通卡。";
        } else {
            connected = false;
            message = response.getString("message", "通信失败");
        }
        say(message);
    }

    void select(String aid) {
        if (busy) {
            tasks.notice("正在切换卡片，请稍候");
            return;
        }
        Bundle card =
                cards().stream()
                        .filter(c -> aid.equalsIgnoreCase(c.getString("aid", "")))
                        .findFirst()
                        .orElse(null);
        if (card == null) {
            say("请先刷新卡片列表");
            return;
        }
        if (!card.getBoolean("independent")) {
            selectNative(aid);
            return;
        }
        try {
            target = Contract.normalizeAid(aid);
        } catch (IllegalArgumentException e) {
            say(e.getMessage());
            return;
        }
        if (!beginCommand("select", "正在切换到「" + name(target) + "」")) return;
        long token = ++operation;
        String id = java.util.UUID.randomUUID().toString();
        Bundle request = new Bundle();
        request.putString("aid", target);
        request.putString("id", id);
        outstandingControl = id;
        deadline = SystemClock.elapsedRealtime() + 30000;
        say("正在切换到「" + name(target) + "」");
        rpc(
                "select",
                request,
                response -> {
                    if (token != operation) return;
                    if (!"REQUESTED".equals(response.getString("code"))) {
                        busy = false;
                        String code = response.getString("code", "");
                        if (!code.equals("TIMEOUT") && !code.equals("CONNECTION"))
                            outstandingControl = "";
                        say(response.getString("message", "请求失败"));
                        return;
                    }
                    outstandingControl = id;
                    pollControl(token, id);
                });
    }

    private void pollControl(long token, String id) {
        Bundle request = new Bundle();
        request.putString("id", id);
        rpc(
                "controlStatus",
                request,
                response -> {
                    if (token != operation) return;
                    if (!"OK".equals(response.getString("code"))) {
                        busy = false;
                        say(response.getString("message", "状态读取失败"));
                        return;
                    }
                    say(response.getString("message", "等待执行结果"));
                    if (response.getBoolean("terminal")) {
                        outstandingControl = "";
                        // A read started during activation can still contain the previous card.
                        snapshotEpoch++;
                        String outcome = response.getString("message", "执行结束");
                        rpc(
                                "snapshot",
                                new Bundle(),
                                state -> {
                                    if (token != operation) return;
                                    busy = false;
                                    if ("OK".equals(state.getString("code"))) acceptSnapshot(state);
                                    say(outcome);
                                });
                    } else if (SystemClock.elapsedRealtime() >= deadline) {
                        busy = false;
                        say("请求仍在执行，不能判为失败或自动重试。编号：" + id + "；刷新可查看进度。");
                    } else main.postDelayed(() -> pollControl(token, id), 350);
                });
    }

    void openController() {
        app.startActivity(
                new Intent(app, CardActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    String confirmedAid() {
        Bundle control = snapshot.getBundle("control");
        return control == null ? "" : control.getString("confirmedAid", "");
    }

    static String walletEventText(Bundle snapshot) {
        String operation = snapshot.getString("eventOperation", "");
        if (operation.isBlank()) return "尚未观察到";
        int result = snapshot.getInt("eventResult", Integer.MIN_VALUE);
        return result == Integer.MIN_VALUE ? operation + " / 结果未知" : operation + " / " + result;
    }

    String controlText() {
        Bundle control = snapshot.getBundle("control");
        if (control == null) return "独立控制器：未连接";
        Bundle last = control.getBundle("last");
        if (last == null) return "独立控制器：等待首次切卡";
        return "独立控制器："
                + controlStage(last.getString("stage", "未知"))
                + " · "
                + name(last.getString("aid", ""))
                + "\n请求 "
                + last.getString("id", "")
                + " · 来源 "
                + last.getString("source", "")
                + "\n"
                + last.getString("message", "")
                + "\n"
                + last.getString("chipMessage", "芯片未回读")
                + "\n原生激活记录："
                + name(last.getString("activationRecordAid", ""))
                + " · 默认卡同步 "
                + last.getBoolean("walletCacheUpdated")
                + "\n选择依据："
                + last.getString("decisionSource", "未提供选择依据")
                + "\n"
                + controlTimeline(last);
    }

    private static String controlTimeline(Bundle row) {
        StringBuilder out = new StringBuilder("请求时间线（相对接收）：");
        String[] keys = {
            "executeAt",
            "serviceReturnedAt",
            "nativeActivationAt",
            "hciAt",
            "nativeDeactivationAt",
            "chipReadStartedAt",
            "chipReadAt"
        };
        String[] labels = {"执行", "服务返回", "原生激活事件", "交易观察", "原生停用事件", "回读开始", "回读完成"};
        for (int i = 0; i < keys.length; i++) {
            out.append(i == 0 ? "" : " / ").append(labels[i]).append(" ");
            out.append(
                    row.containsKey(keys[i])
                            ? (row.getLong(keys[i]) - row.getLong("startedElapsed")) + "ms"
                            : "未观察到");
        }
        if (row.containsKey("nativeActivationResult"))
            out.append(" · 激活事件码 ").append(row.getLong("nativeActivationResult"));
        return out.toString();
    }

    private static String controlStage(String stage) {
        return switch (stage) {
            case "VERIFIED" -> "激活已确认（VERIFIED）";
            case "SERVICE_ACCEPTED" -> "服务已接受（SERVICE_ACCEPTED，未做芯片回读）";
            case "SUPERSEDED" -> "已有更新选卡（SUPERSEDED）";
            case "CANCELLED" -> "激活前取消（CANCELLED）";
            case "REJECTED" -> "卡片服务拒绝激活（REJECTED）";
            case "UNVERIFIED" -> "激活尚未核验（UNVERIFIED）";
            default -> stage;
        };
    }

    String shortcutText() {
        Bundle entry = snapshot.getBundle("shortcut");
        if (entry == null || entry.isEmpty()) return "电源入口：尚未收到 system 状态";
        return "电源入口："
                + (entry.getBoolean("enabled") ? "已开启" : "已关闭")
                + " · 匹配/改写 "
                + entry.getLong("matches")
                + "/"
                + entry.getLong("redirects")
                + " · 调用/智能卡请求 "
                + entry.getLong("calls")
                + "/"
                + entry.getLong("related")
                + "\n"
                + entry.getString("contract", "未匹配")
                + " · "
                + entry.getString("version", "")
                + "\n入口可用 "
                + entry.getBoolean("available")
                + " · 错误 "
                + entry.getString("error", "")
                + "\n"
                + entry.getString("routes", "");
    }

    private void selectNative(String aid) {
        if (busy) {
            tasks.notice("正在处理卡片操作，请稍候");
            return;
        }
        try {
            target = Contract.normalizeAid(aid);
        } catch (IllegalArgumentException e) {
            say(e.getMessage());
            return;
        }
        if (!beginCommand("select", "正在请求小米选卡")) return;
        deadline = SystemClock.elapsedRealtime() + 25000;
        long token = ++operation;
        say("正在请求切换到「" + name(target) + "」…");
        attemptSelect(token, 0);
    }

    private void attemptSelect(long token, int attempt) {
        Bundle b = new Bundle();
        b.putString("aid", target);
        rpc(
                "selectNative",
                b,
                response -> {
                    if (token != operation) return;
                    String code = response.getString("code", "ERROR");
                    if ("NEED_PAGE".equals(code) && attempt < 8) {
                        if (attempt == 0 && !openWallet()) {
                            busy = false;
                            say("无法打开小米刷卡页面，请手动打开后重试");
                            return;
                        }
                        main.postDelayed(() -> attemptSelect(token, attempt + 1), 700);
                        return;
                    }
                    if (!"REQUESTED".equals(code) && !"ALREADY_SELECTED".equals(code)) {
                        busy = false;
                        say(response.getString("message", code));
                        return;
                    }
                    baseline = response.getLong("baseline");
                    generation = response.getString("generation", "");
                    say(response.getString("message") + "。如出现指纹提示，请在小米页面完成验证。");
                    if ("ALREADY_SELECTED".equals(code))
                        main.postDelayed(() -> verify(token, false), 600);
                    else main.postDelayed(() -> poll(token), 650);
                });
    }

    private void poll(long token) {
        if (token != operation) return;
        rpc(
                "snapshot",
                new Bundle(),
                response -> {
                    if (token != operation) return;
                    if (!"OK".equals(response.getString("code"))) {
                        busy = false;
                        accept(response);
                        return;
                    }
                    if (!acceptSnapshot(response)) {
                        if (SystemClock.elapsedRealtime() < deadline) main.postDelayed(() -> poll(token), 1000);
                        else {
                            busy = false;
                            say("回读结果已过期，本次状态未确认，请重新核验。");
                        }
                        return;
                    }
                    if (!generation.equals(response.getString("generation"))) {
                        busy = false;
                        say("模块代次已变化，本次结果作废，请重新验证。");
                        return;
                    }
                    if (SelectionEvidence.nativeConfirmed(
                            target,
                            response.getString("selectedAid", ""),
                            response.getString("eventAid", ""),
                            response.getString("eventOperation", ""),
                            response.getInt("eventResult"),
                            response.getLong("eventSeq"),
                            baseline)) {
                        verify(token, true);
                    } else if (response.getLong("eventSeq") > baseline
                            && target.equalsIgnoreCase(response.getString("eventAid"))
                            && "ENABLE_PAY".equals(response.getString("eventOperation"))
                            && response.getInt("eventResult") != 0) {
                        busy = false;
                        say("小米激活失败，返回码 " + response.getInt("eventResult") + "。请查看小米页面提示。");
                    } else if (SystemClock.elapsedRealtime() >= deadline) {
                        busy = false;
                        say("未收到与本次目标匹配的激活成功回调。页面选中不等于已激活，请完成指纹或使用“核验当前卡”。");
                    } else {
                        changed();
                        main.postDelayed(() -> poll(token), 1000);
                    }
                });
    }

    void verifyCurrent() {
        if (busy) {
            tasks.notice("正在处理卡片操作，请稍候");
            return;
        }
        target = UiState.current(snapshot).aid();
        if (target.isEmpty()) {
            say("请先打开小米刷卡页面并刷新。");
            return;
        }
        generation = snapshot.getString("generation", "");
        if (!beginCommand("verify", "正在核验当前卡")) return;
        say("正在从安全芯片读取当前卡状态…");
        verify(++operation, false);
    }

    private void verify(long token, boolean nativeSuccess) {
        Bundle b = new Bundle();
        b.putString("probe", target);
        rpc(
                "snapshot",
                b,
                response -> {
                    if (token != operation) return;
                    busy = false;
                    if (!"OK".equals(response.getString("code"))) {
                        accept(response);
                        return;
                    }
                    if (!acceptSnapshot(response) || !generation.equals(response.getString("generation"))
                            || !target.equalsIgnoreCase(response.getString("selectedAid"))
                                    && !target.equalsIgnoreCase(confirmedAid())) {
                        say("回读期间页面或模块发生变化，本次结果不作成功判定。");
                        return;
                    }
                    boolean stillConfirmed =
                            nativeSuccess
                                    && SelectionEvidence.nativeConfirmed(
                                            target,
                                            response.getString("selectedAid", ""),
                                            response.getString("eventAid", ""),
                                            response.getString("eventOperation", ""),
                                            response.getInt("eventResult"),
                                            response.getLong("eventSeq"),
                                            baseline);
                    String prefix = stillConfirmed ? "小米返回激活成功。" : "核验卡片「" + name(target) + "」。";
                    if (nativeSuccess && !stillConfirmed) prefix += "原生状态已变化，请重新核验。";
                    say(prefix + response.getString("chipMessage", "芯片状态未知") + "。实际刷卡仍需用读卡器验证。");
                });
    }

    boolean openWallet() {
        try {
            Intent i =
                    new Intent()
                            .setClassName(
                                    Contract.WALLET,
                                    Contract.WALLET + ".ui.quick.DoubleClickActivity")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            .putExtra("auto_finish", false)
                            .putExtra("tsm_channel", "nfc_probe");
            app.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            say("无法打开小米刷卡页面，请手动打开：" + e.getClass().getSimpleName());
            return false;
        }
    }

    void openWalletHome() {
        openWallet();
    }

    private String readTargetStatus(List<HookedTarget> running) {
        try {
            StringBuilder out = new StringBuilder("进程注入状态：");
            boolean systemFound = false, readerFound = false;
            for (HookedTarget target : running) {
                String name = target.getProcessName();
                if (Contract.isSystemTarget(target.getUid(), name)) systemFound = true;
                if (Contract.NFC.equals(name)) readerFound = true;
                out.append(name)
                        .append("=")
                        .append(target.getState())
                        .append("(UID ")
                        .append(target.getUid())
                        .append(", v")
                        .append(target.getLoadedVersionCode())
                        .append("); ");
            }
            if (!systemFound)
                out.append("未发现系统进程（system/system_server）注入记录；需 system 作用域，android 不能替代");
            if (!readerFound) out.append("未发现com.android.nfc注入记录；新增NFC服务作用域需首次注入；");
            return out.toString();
        } catch (RuntimeException e) {
            return "读取进程注入状态失败：" + e.getClass().getSimpleName();
        }
    }

    void hotReload() {
        if (reloadInFlight) {
            tasks.notice("热重载仍在进行，未重复提交");
            return;
        }
        if (busy || walletLane.occupied() || restartInFlight || !outstandingControl.isEmpty()) {
            notice("请先等待本次卡片操作结束，再热重载");
            return;
        }
        XposedService service = app.framework;
        if (service == null) {
            notice("LSPosed 服务未连接");
            return;
        }
        long id = tasks.begin("reload", "正在检查可更新进程");
        if (id < 0) return;
        reloadInFlight = true;
        reloadFeedback = id;
        reloadService = service;
        snapshotEpoch++;
        java.util.Set<String> waiting = new java.util.HashSet<>();
        reloadWaiting = waiting;
        java.util.ArrayList<String> results = new java.util.ArrayList<>();
        reloadTimeout = () -> {
            if (reloadInFlight && tasks.current("reload", id)) {
                reloadTimeout = null;
                finishReloadFeedback(id, "热重载回调超时，结果待确认；请刷新查看进程状态");
                refreshFrameworkStatus();
            }
        };
        main.postDelayed(reloadTimeout, 45000);
        boolean accepted =
                frameworkLane.submit(
                        12000,
                        () -> {
                            if (service.getApiVersion() < 102)
                                throw new IllegalStateException("框架未提供 API 102");
                            List<HookedTarget> stale = new ArrayList<>();
                            for (HookedTarget t : service.getRunningTargets())
                                if (managedTarget(t)
                                        && (t.getState() == HookedTarget.State.STALE
                                                || t.getState() == HookedTarget.State.FAILED))
                                    stale.add(t);
                            return stale;
                        },
                        stale -> {
                            if (app.framework != service) {
                                finishReloadIfSettled("框架连接已变化，请重新检查待更新进程");
                                return;
                            }
                            if (stale.isEmpty()) {
                                finishReloadIfSettled("未发现待更新进程，当前无需热重载");
                                return;
                            }
                            for (HookedTarget t : stale) waiting.add(t.getProcessName());
                            tasks.progress("reload", "正在热重载 " + waiting.size() + " 个进程");
                            boolean sent =
                                    frameworkLane.submit(
                                            12000,
                                            () -> {
                                                for (HookedTarget t : stale) {
                                                    String name = t.getProcessName();
                                                    try {
                                                        service.hotReloadModule(
                                                                t,
                                                                null,
                                                                (process, result) ->
                                                                        main.post(
                                                                                () -> {
                                                                                    if (!reloadInFlight || reloadFeedback != id
                                                                                            || app.framework != service) return;
                                                                                    if (result.status() == io.github.libxposed.service.HotReloadResult.Status.IN_PROGRESS) {
                                                                                        tasks.progress("reload", "目标进程仍在热重载，等待状态确认");
                                                                                        return;
                                                                                    }
                                                                                    if (!waiting
                                                                                            .remove(
                                                                                                    name))
                                                                                        return;
                                                                                    results.add(
                                                                                            name
                                                                                                    + "："
                                                                                                    + result
                                                                                                            .status());
                                                                                    if (waiting
                                                                                            .isEmpty()) {
                                                                                        finishReloadIfSettled(
                                                                                                "热重载结束"
                                                                                                    + " · "
                                                                                                        + String
                                                                                                                .join(
                                                                                                                        "；",
                                                                                                                        results));
                                                                                        pollVisible();
                                                                                    } else
                                                                                        tasks
                                                                                                .progress(
                                                                                                        "reload",
                                                                                                        "热重载已返回"
                                                                                                            + " "
                                                                                                                + results
                                                                                                                        .size()
                                                                                                                + " / "
                                                                                                                + stale
                                                                                                                        .size());
                                                                                }));
                                                    } catch (RuntimeException | LinkageError e) {
                                                        main.post(
                                                                () -> {
                                                                    if (!reloadInFlight || reloadFeedback != id
                                                                            || app.framework != service) return;
                                                                    if (!waiting.remove(name))
                                                                        return;
                                                                    results.add(name + "：提交失败");
                                                                    if (waiting.isEmpty()) {
                                                                        finishReloadIfSettled(
                                                                                String.join(
                                                                                        "；",
                                                                                        results));
                                                                    }
                                                                });
                                                    }
                                                }
                                                return true;
                                            },
                                            ignored -> {},
                                            error -> {
                                                finishReloadFeedback(id,
                                                        "热重载调用异常："
                                                                + error.getClass().getSimpleName());
                                            },
                                            () -> finishReloadFeedback(id, "框架调用仍未返回，热重载结果未知"),
                                            () -> finishReloadIfSettled("热重载结束 · " + String.join("；", results)));
                            if (!sent) {
                                reloadInFlight = false;
                                finishReloadFeedback(id, "框架正在处理授权请求，请稍后热重载");
                            }
                        },
                        error -> {
                            reloadInFlight = false;
                            finishReloadFeedback(id, "热重载检查失败：" + error.getClass().getSimpleName());
                        },
                        () -> {
                            reloadInFlight = false;
                            finishReloadFeedback(id, "框架查询超时，可继续使用其他功能");
                        });
        if (!accepted) {
            reloadInFlight = false;
            finishReloadFeedback(id, "框架仍在处理上次请求，未重复提交");
        }
    }

    private void finishReloadFeedback(long id, String text) {
        if (id == reloadFeedback && reloadTimeout != null) {
            main.removeCallbacks(reloadTimeout);
            reloadTimeout = null;
        }
        finishTask("reload", id, text);
    }

    private void finishReloadIfSettled(String text) {
        if (!reloadInFlight || !reloadWaiting.isEmpty() || frameworkLane.occupied()) return;
        reloadInFlight = false;
        snapshotEpoch++;
        finishReloadFeedback(reloadFeedback, text);
        changed();
    }

    void rootAction(boolean restart) {
        if (restart
                && (busy
                        || walletLane.occupied()
                        || reloadInFlight
                        || !outstandingControl.isEmpty())) {
            notice("请先结束卡片操作或热重载，再重启智能卡");
            return;
        }
        String key = restart ? "restart" : "root";
        long id = tasks.begin(key, restart ? "正在停止智能卡进程" : "正在检查 Root 权限");
        if (id < 0) return;
        if (rootLane.occupied()) {
            finishTask(key, id, "已有 Root 请求等待授权，未重复执行");
            return;
        }
        if (restart) {
            restartInFlight = true;
            snapshotEpoch++;
        }
        boolean submitted =
                rootLane.submit(
                        35000,
                        () -> {
                            java.io.File output =
                                    java.io.File.createTempFile(
                                            "root-result-", ".txt", app.getCacheDir());
                            Process process = null;
                            try {
                                process =
                                        new ProcessBuilder(
                                                        "su",
                                                        "-c",
                                                        restart
                                                                ? "am force-stop --user current"
                                                                        + " com.miui.tsmclient"
                                                                : "id -u")
                                                .redirectErrorStream(true)
                                                .redirectOutput(output)
                                                .start();
                                if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                                    process.destroyForcibly();
                                    return "Root 授权超时，请检查 KernelSU";
                                }
                                String result =
                                        new String(java.nio.file.Files.readAllBytes(output.toPath()),
                                            java.nio.charset.StandardCharsets.UTF_8).trim();
                                return process.exitValue() == 0 && (restart || "0".equals(result))
                                        ? (restart ? "智能卡进程已停止，请重新打开刷卡页" : "Root 权限可用")
                                        : "Root 操作未完成，请检查授权";
                            } finally {
                                if (process != null && process.isAlive()) {
                                    process.destroyForcibly();
                                    process.waitFor();
                                }
                                output.delete();
                            }
                        },
                        result -> {
                            if (restart) restartInFlight = false;
                            finishTask(key, id, result);
                        },
                        error -> {
                            if (restart) restartInFlight = false;
                            finishTask(key, id, "Root 不可用：" + error.getClass().getSimpleName());
                        },
                        () -> finishTask(key, id, "Root 操作仍未结束，可继续使用其他功能"),
                        () -> {
                            if (restart) {
                                restartInFlight = false;
                                snapshotEpoch++;
                                changed();
                            }
                        });
        if (!submitted) {
            if (restart) restartInFlight = false;
            finishTask(key, id, "已有 Root 请求等待授权，未重复执行");
        }
    }

    /** Passive archive reads have their own lane and never produce global feedback. */
    LearningRead learningRead(String kind, String id, Consumer<Bundle> completion) {
        LearningRead read = new LearningRead(kind, id, completion);
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> enqueueLearningRead(read));
        } else enqueueLearningRead(read);
        return read;
    }

    /** Cancel a page's delivery and any unsent work, without releasing a physical Binder call. */
    void cancelLearningRead(LearningRead read) {
        if (read == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> cancelLearningRead(read));
            return;
        }
        read.cancelled = true;
        read.completion = null;
        if (pendingLearningRead != read) return;
        pendingLearningRead = null;
        if (pendingLearningReadTimeout != null) main.removeCallbacks(pendingLearningReadTimeout);
        pendingLearningReadTimeout = null;
    }

    private void enqueueLearningRead(LearningRead next) {
        if (next.completion == null) return;
        String kind = next.kind, id = next.id;
        boolean valid = "record".equals(kind) && validLearningId(id)
                || "group".equals(kind)
                        && ("radio".equals(id) || "protocol".equals(id) || "pending".equals(id));
        if (!valid) {
            next.complete(failure("INVALID_REQUEST", "学习记录地址无效，请重新打开记录"));
            return;
        }
        next.storeEpoch = learningStoreEpoch;
        next.generation = learningGeneration(snapshot.getBundle("smart"));
        LearningRead replaced = pendingLearningRead;
        if (pendingLearningReadTimeout != null) main.removeCallbacks(pendingLearningReadTimeout);
        pendingLearningRead = next;
        pendingLearningReadTimeout = null;
        if (learningReadLane.occupied() || replaced != null) {
            pendingLearningReadTimeout = () -> {
                if (pendingLearningRead != next) return;
                pendingLearningRead = null;
                pendingLearningReadTimeout = null;
                next.complete(failure("TIMEOUT", "学习记录读取仍在等待，可稍后重试"));
            };
            main.postDelayed(pendingLearningReadTimeout, LEARNING_READ_TIMEOUT);
        }
        if (replaced != null)
            replaced.complete(failure("SUPERSEDED", "已转到新的学习记录，旧读取未提交"));
        drainLearningRead();
    }

    private void drainLearningRead() {
        if (learningReadLane.occupied() || pendingLearningRead == null) return;
        LearningRead read = pendingLearningRead;
        pendingLearningRead = null;
        if (pendingLearningReadTimeout != null) main.removeCallbacks(pendingLearningReadTimeout);
        pendingLearningReadTimeout = null;
        if (!learningReplyCurrent(read.storeEpoch, read.generation, null)) {
            read.complete(failure("STALE", "学习档案已变化，请重新读取"));
            return;
        }
        long epoch = learningEpoch;
        Bundle request = new Bundle();
        bindLearningStore(request);
        request.putString("kind", read.kind);
        request.putString("id", read.id);
        boolean submitted = learningReadLane.submit(
                LEARNING_READ_TIMEOUT,
                () -> read.cancelled ? failure("CANCELLED", "") : learningRpc("learningRead", request),
                response -> read.complete(epoch == learningEpoch
                        && learningReplyCurrent(read.storeEpoch, read.generation, response) ? response
                        : failure("STALE", "学习记录已变化，请重新读取")),
                error -> read.complete(failure("CONNECTION", "学习记录暂时无法读取")),
                () -> read.complete(failure("TIMEOUT", "学习记录读取超时，可稍后重试")),
                () -> {
                    if (pendingLearningRead != null) main.post(this::drainLearningRead);
                });
        if (!submitted)
            read.complete(failure("IN_FLIGHT", "学习记录仍在读取，请稍后重试"));
    }

    /** Per-record mutations are serialized independently of card, snapshot and environment work. */
    void learningAction(String recordId, String action, long expectedRevision,
            Consumer<Bundle> completion) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> learningAction(recordId, action, expectedRevision, completion));
            return;
        }
        if (!validLearningId(recordId)
                || !(recordId.startsWith("observation:") || recordId.startsWith("protocol:"))
                || expectedRevision < 0
                || !("revoke".equals(action) || "restore".equals(action))) {
            Bundle result = failure("INVALID_REQUEST", "学习操作无效，请重新打开记录");
            tasks.notice(result.getString("message"));
            completion.accept(result);
            return;
        }
        if (learningActions.containsKey(recordId)) {
            Bundle result = failure("IN_FLIGHT", "这条记录仍在处理，结果待确认；未重复提交");
            if (!tasks.active(learningActions.get(recordId).key))
                tasks.notice(result.getString("message"));
            completion.accept(result);
            return;
        }
        if (learningActions.size() >= MAX_LEARNING_ACTIONS) {
            Bundle result = failure("QUEUE_FULL", "等待处理的学习操作较多，请稍后重试");
            tasks.notice(result.getString("message"));
            completion.accept(result);
            return;
        }
        // Keep feedback keys bounded even if a provider supplied a large record identifier.
        String key = "learning:" + java.util.UUID.nameUUIDFromBytes(
                recordId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String label = "revoke".equals(action) ? "正在撤销这条学习记录" : "正在恢复这条学习记录";
        long feedback = tasks.begin(key, label);
        if (feedback < 0) {
            completion.accept(failure("IN_FLIGHT", "这条记录仍在处理，未重复提交"));
            return;
        }
        LearningAction job = new LearningAction(recordId, action, expectedRevision, key, feedback,
                learningStoreEpoch, learningGeneration(snapshot.getBundle("smart")),
                completion);
        learningActions.put(recordId, job);
        learningActionQueue.addLast(job);
        if (learningActionLane.occupied() || learningActionQueue.size() > 1) {
            job.waitingTimeout = () -> {
                if (!learningActionQueue.remove(job)) return;
                learningActions.remove(job.id);
                finishLearningAction(job, failure("NOT_SENT", "学习操作等待超时，尚未提交，可稍后重试"));
            };
            main.postDelayed(job.waitingTimeout, LEARNING_ACTION_TIMEOUT);
        }
        drainLearningActions();
    }

    private void scheduleNextLearningAction() {
        if (!learningActionQueue.isEmpty()) main.post(this::drainLearningActions);
    }

    private void drainLearningActions() {
        if (learningActionLane.occupied() || learningActionQueue.isEmpty()) return;
        LearningAction job = learningActionQueue.removeFirst();
        if (job.waitingTimeout != null) main.removeCallbacks(job.waitingTimeout);
        if (!learningReplyCurrent(job.storeEpoch, job.generation, null)) {
            learningActions.remove(job.id);
            finishLearningAction(job, failure("STALE", "学习记录已清空或重新载入，本次操作未提交"));
            scheduleNextLearningAction();
            return;
        }
        ++learningEpoch;
        ++snapshotEpoch;
        Bundle request = new Bundle();
        bindLearningStore(request);
        request.putString("id", job.id);
        request.putString("action", job.action);
        request.putLong("revision", job.revision);
        java.util.concurrent.atomic.AtomicReference<Bundle> actual =
                new java.util.concurrent.atomic.AtomicReference<>();
        boolean submitted = learningActionLane.submit(
                LEARNING_ACTION_TIMEOUT,
                () -> {
                    Bundle response = learningRpc("learningAction", request);
                    Bundle returned = response.getBundle("row");
                    if (returned != null && !job.id.equals(returned.getString("id")))
                        response = failure("INVALID_RESPONSE", "学习操作返回了其他记录，请重新读取确认");
                    actual.set(response);
                    return response;
                },
                response -> finishLearningAction(job, response),
                error -> finishLearningAction(job,
                        failure("CONNECTION", "学习操作连接中断，结果未知；请刷新记录确认")),
                () -> finishLearningAction(job,
                        failure("TIMEOUT", "学习操作应答超时，结果未知；未重复执行，请稍后刷新确认")),
                () -> {
                    // UI deadlines do not release this record or the physical lane.
                    learningActions.remove(job.id);
                    ++learningEpoch;
                    ++snapshotEpoch;
                    Bundle result = actual.get();
                    if (result != null && learningReplyCurrent(job.storeEpoch, job.generation, result)) {
                        String code = result.getString("code", "");
                        if (hasLearningResult(code)) {
                            Bundle smart = snapshot.getBundle("smart");
                            Bundle row = result.getBundle("row");
                            if (row != null) {
                                if (smart != null) replaceLearningRow(smart, row);
                                rememberLearningUpdate(row);
                            }
                            for (Bundle conflict : UiState.rows(result, "conflicts")) {
                                if (smart != null) replaceLearningRow(smart, conflict);
                                rememberLearningUpdate(conflict);
                            }
                        }
                    }
                    // Refresh even after an uncertain connection result: the mutation may have run.
                    scheduleVisibleRefresh(0);
                    changed();
                    scheduleNextLearningAction();
                });
        if (!submitted) {
            learningActions.remove(job.id);
            finishLearningAction(job, failure("IN_FLIGHT", "学习服务仍在应答，未重复提交"));
            scheduleNextLearningAction();
        }
    }

    static boolean hasLearningResult(String code) {
        return "OK".equals(code) || "CONFLICT".equals(code) || "STALE".equals(code);
    }

    private void finishLearningAction(LearningAction job, Bundle result) {
        if (job.delivered) return;
        job.delivered = true;
        // A timed-out physical call may remain occupied; its page callback must not.
        Consumer<Bundle> completion = job.completion;
        job.completion = null;
        if (!learningReplyCurrent(job.storeEpoch, job.generation, result))
            result = failure("STALE", "学习记录已清空或重新载入，旧操作结果已忽略；请刷新确认");
        String code = result.getString("code", "");
        String fallback = "OK".equals(code)
                ? ("revoke".equals(job.action) ? "这条学习记录已撤销" : "这条学习记录已恢复")
                : "CONFLICT".equals(code) ? "发现学习冲突，请检查关联的记录" : "学习操作未完成";
        finishTask(job.key, job.feedback, result.getString("message", fallback));
        if (completion != null) completion.accept(result);
    }

    private void bindLearningStore(Bundle request) {
        String wallet = snapshot.getString("generation", "");
        long archive = learningGeneration(snapshot.getBundle("smart"));
        if (!wallet.isEmpty()) request.putString(Contract.EXPECTED_WALLET, wallet);
        if (archive != Long.MIN_VALUE) request.putLong(Contract.EXPECTED_ARCHIVE, archive);
    }

    private Bundle learningRpc(String op, Bundle request) {
        Bundle input = new Bundle(request);
        input.putInt("protocol", Contract.PROTOCOL);
        Bundle result = app.getContentResolver().call(
                Uri.parse("content://" + Contract.AUTHORITY), Contract.RPC, op, input);
        if (result == null || result.getInt("protocol") != Contract.PROTOCOL)
            return failure("MODULE_OFF", "Hook 尚未注入，请检查模块与作用域");
        return result;
    }

    private static boolean validLearningId(String id) {
        if (id == null || id.length() > 512) return false;
        int split = id.indexOf(':');
        return split > 0 && split < id.length() - 1
                && (id.startsWith("observation:") || id.startsWith("sample:") || id.startsWith("pending:")
                        || id.startsWith("protocol:"));
    }

    private static void mergeLearningSnapshot(Bundle previous, Bundle incoming, long generation) {
        List<Bundle> before = UiState.rows(previous, "learningRows"), after = UiState.rows(incoming, "learningRows");
        if (before.isEmpty() || after.isEmpty()) return;
        Map<String, Bundle> byId = new HashMap<>();
        for (Bundle row : before) {
            String id = row.getString("id", "");
            long rowGeneration = learningGeneration(row);
            if (id.isEmpty() || generation != Long.MIN_VALUE && rowGeneration != Long.MIN_VALUE && rowGeneration != generation)
                continue;
            Bundle existing = byId.get(id);
            if (existing == null || row.getLong("revision") > existing.getLong("revision")) byId.put(id, row);
        }
        ArrayList<Bundle> revised = null;
        for (int i = 0; i < after.size(); i++) {
            Bundle current = after.get(i), previousRow = byId.get(current.getString("id", ""));
            if (previousRow == null) continue;
            Bundle merged = mergeLearningRow(current, previousRow);
            if (merged == current) continue;
            if (revised == null) revised = new ArrayList<>(after);
            revised.set(i, snapshotLearningMetadata(merged, generation));
        }
        if (revised != null) incoming.putParcelableArrayList("learningRows", revised);
    }

    private static Bundle mergeLearningRow(Bundle preferred, Bundle other) {
        return preferred.getLong("revision") >= other.getLong("revision")
                ? UiState.currentMetadata(preferred, other) : UiState.currentMetadata(other, preferred);
    }

    private static Bundle snapshotLearningMetadata(Bundle row, long generation) {
        Bundle metadata = learningMetadata(row);
        if (generation != Long.MIN_VALUE) metadata.putLong("learningGeneration", generation);
        return metadata;
    }

    private static void replaceLearningRow(Bundle smart, Bundle updated) {
        String id = updated.getString("id", "");
        if (id.isEmpty()) return;
        ArrayList<Bundle> rows = smart.getParcelableArrayList("learningRows");
        if (rows == null) return;
        long generation = learningGeneration(smart), rowGeneration = learningGeneration(updated);
        if (generation != Long.MIN_VALUE && rowGeneration != Long.MIN_VALUE
                && generation != rowGeneration) return;
        for (int i = 0; i < rows.size(); i++) {
            Bundle existing = rows.get(i);
            if (!id.equals(existing.getString("id", ""))) continue;
            Bundle merged = mergeLearningRow(existing, updated);
            if (merged == existing) return;
            ArrayList<Bundle> revised = new ArrayList<>(rows);
            revised.set(i, snapshotLearningMetadata(merged, generation));
            smart.putParcelableArrayList("learningRows", revised);
            return;
        }
    }

    long walletEpoch() {
        return walletEpoch;
    }

    long learningStoreEpoch() {
        return learningStoreEpoch;
    }

    private static long learningGeneration(Bundle value) {
        return value != null && value.containsKey("learningGeneration")
                ? value.getLong("learningGeneration") : Long.MIN_VALUE;
    }

    /** Bounded process-local notifications also reach records outside the recent snapshot. */
    private void rememberLearningUpdate(Bundle row) {
        String id = row.getString("id", "");
        if (id.isBlank() || !(row.get("revision") instanceof Long)) return;
        Bundle metadata = learningMetadata(row);
        learningUpdates.remove(id);
        learningUpdates.put(id, new LearningUpdate(++learningUpdateSequence, learningStoreEpoch, metadata));
        while (learningUpdates.size() > MAX_LEARNING_ACTIONS)
            learningUpdates.remove(learningUpdates.keySet().iterator().next());
    }

    List<LearningUpdate> learningUpdatesAfter(long sequence) {
        if (sequence >= learningUpdateSequence || learningUpdates.isEmpty()) return List.of();
        ArrayList<LearningUpdate> result = new ArrayList<>();
        for (LearningUpdate update : learningUpdates.values())
            if (update.sequence() > sequence && update.storeEpoch() == learningStoreEpoch) result.add(update);
        return result;
    }

    private boolean learningReplyCurrent(long storeEpoch, long requestedGeneration, Bundle response) {
        if (storeEpoch != learningStoreEpoch) return false;
        long currentGeneration = learningGeneration(snapshot.getBundle("smart"));
        long responseGeneration = learningGeneration(response);
        return (requestedGeneration == Long.MIN_VALUE || currentGeneration == Long.MIN_VALUE
                        || requestedGeneration == currentGeneration)
                && (responseGeneration == Long.MIN_VALUE || currentGeneration == Long.MIN_VALUE
                        || responseGeneration == currentGeneration)
                && (requestedGeneration == Long.MIN_VALUE || responseGeneration == Long.MIN_VALUE
                        || requestedGeneration == responseGeneration);
    }

    /** Full frozen clues remain in the browser response, never in the frequently observed snapshot. */
    private static Bundle learningMetadata(Bundle row) {
        Bundle metadata = new Bundle();
        for (String key : List.of("id", "kind", "aid", "name", "source", "status", "state",
                "reason", "summary", "radioSummary", "protocolSummary", "detail", "contact", "protocolRefId")) {
            Object value = row.get(key);
            if (value instanceof String text) metadata.putString(key, text);
        }
        for (String key : List.of("wall", "revision", "learningGeneration", "protocolRefRevision",
                "protocolHistoryGeneration", "protocolHistoryRevision")) {
            Object value = row.get(key);
            if (value instanceof Long number) metadata.putLong(key, number);
        }
        for (String key : List.of("participates", "canRevoke", "canRestore")) {
            Object value = row.get(key);
            if (value instanceof Boolean enabled) metadata.putBoolean(key, enabled);
        }
        return metadata;
    }

    private void rpc(String op, Bundle request, Consumer<Bundle> completion) {
        boolean passive = op.equals("snapshot") && !request.containsKey("probe");
        if (!passive) {
            rpcOnLane(walletLane, op, request, completion);
            return;
        }

        // Coalesce passive observations, but never attach a post-mutation request to an old read.
        if (snapshotWaiters.size() >= MAX_SNAPSHOT_WAITERS) {
            completion.accept(failure("IN_FLIGHT", "已有状态刷新等待应答，请稍候"));
            return;
        }
        snapshotWaiters.add(new SnapshotWaiter(snapshotEpoch, completion));
        if (!snapshotInFlight) readSnapshot();
    }

    private void readSnapshot() {
        snapshotInFlight = true;
        long epoch = snapshotEpoch;
        rpcOnLane(
                snapshotLane,
                "snapshot",
                new Bundle(),
                response -> {
                    snapshotInFlight = false;
                    List<SnapshotWaiter> ready = new ArrayList<>();
                    for (SnapshotWaiter waiter : snapshotWaiters)
                        if (waiter.epoch() <= epoch) ready.add(waiter);
                    snapshotWaiters.removeAll(ready);
                    for (SnapshotWaiter waiter : ready)
                        waiter.completion().accept(
                                waiter.epoch() == epoch && epoch == snapshotEpoch
                                        ? response
                                        : failure("STALE", "卡片状态已变化，旧刷新结果已忽略"));
                    if (!snapshotInFlight && !snapshotWaiters.isEmpty()) readSnapshot();
                });
    }

    private static boolean validSnapshotRows(Bundle owner, String key) {
        if (owner == null || !owner.containsKey(key)) return true;
        if (!(owner.get(key) instanceof ArrayList<?> rows)) return false;
        for (Object row : rows) if (!(row instanceof Bundle)) return false;
        return true;
    }

    private static boolean validSnapshot(Bundle response) {
        return validSnapshotRows(response, "cards")
                && validSnapshotRows(response.getBundle("smart"), "learningRows")
                && validSnapshotRows(response.getBundle("control"), "history");
    }

    private void rpcOnLane(
            AsyncLane lane, String op, Bundle request, Consumer<Bundle> completion) {
        Bundle input = new Bundle(request);
        input.putInt("protocol", Contract.PROTOCOL);
        boolean accepted =
                lane.submit(
                        input.containsKey("probe") ? 12000 : 15000,
                        () -> {
                            Bundle result =
                                    app.getContentResolver()
                                            .call(
                                                    Uri.parse("content://" + Contract.AUTHORITY),
                                                    Contract.RPC,
                                                    op,
                                                    input);
                            if (result == null || result.getInt("protocol") != Contract.PROTOCOL)
                                return failure("MODULE_OFF", "Hook 尚未注入，请检查模块与作用域");
                            if ("snapshot".equals(op) && "OK".equals(result.getString("code")) && !validSnapshot(result))
                                return failure("INVALID_RESPONSE", "卡片状态资料不完整，请重新刷新");
                            if ("snapshot".equals(op) || "clearDiagnostics".equals(op)) {
                                try {
                                    result.putBundle(
                                            "shortcut",
                                            app.getContentResolver()
                                                    .call(
                                                            Uri.parse(
                                                                    "content://"
                                                                            + EnvironmentProvider
                                                                                    .AUTHORITY),
                                                            "shortcutStatus",
                                                            null,
                                                            null));
                                } catch (RuntimeException ignored) {
                                }
                            }
                            return result;
                        },
                        completion,
                        error ->
                                completion.accept(
                                        failure(
                                                "CONNECTION",
                                                "智能卡连接异常：" + error.getClass().getSimpleName())),
                        () -> completion.accept(failure("TIMEOUT", "智能卡应答超时，结果待确认；未重复执行，可使用其他诊断功能")));
        if (!accepted) completion.accept(failure("IN_FLIGHT", "智能卡服务正在应答，未重复提交；请稍后刷新"));
    }

    void smartAction(String action) {
        smartAction(action, "");
    }

    void clearDiagnostics() {
        if (!beginCommand("clearDiagnostics", "正在清空诊断历史")) return;
        long token = ++operation;
        changed();
        rpc("clearDiagnostics", new Bundle(), response -> {
            if (token != operation) return;
            boolean cleared = "OK".equals(response.getString("code"));
            if (cleared) {
                // Clearing succeeded even if the accompanying snapshot predates newer learning data.
                awaitingClearedSnapshot = !validSnapshot(response) || !acceptSnapshot(response);
                diagnosticClearRevision++;
                if (awaitingClearedSnapshot) scheduleVisibleRefresh(0);
            }
            busy = false;
            say(response.getString("message", cleared ? "诊断历史已清空" : "诊断历史未能完整清空，请重试"));
        });
    }

    void refreshOverlayPermission() {
        checkOverlayPermission(null);
    }

    // A read already in progress may have sampled the permission before the Activity resumed.
    void checkOverlayAfterResume(Consumer<Boolean> completion) {
        if (overlayChecking && overlayWaiters.size() < MAX_SNAPSHOT_WAITERS)
            checkOverlayPermission(ignored -> checkOverlayPermission(completion));
        else checkOverlayPermission(completion);
    }

    void checkOverlayPermission(Consumer<Boolean> completion) {
        if (completion != null) {
            if (overlayWaiters.size() >= MAX_SNAPSHOT_WAITERS) {
                completion.accept(null);
                return;
            }
            overlayWaiters.add(completion);
            if (!tasks.active("overlayPermission"))
                overlayFeedback = tasks.begin("overlayPermission", "正在检查悬浮窗权限");
        }
        if (overlayChecking) return;
        overlayChecking = true;
        boolean accepted = uiReadLane.submit(
                10000,
                () -> Settings.canDrawOverlays(app),
                this::finishOverlayPermission,
                error -> finishOverlayPermission(null),
                () -> finishOverlayPermission(null));
        if (!accepted) finishOverlayPermission(null);
    }

    private void finishOverlayPermission(Boolean allowed) {
        overlayChecking = false;
        overlayAllowed = allowed;
        List<Consumer<Boolean>> waiting = new ArrayList<>(overlayWaiters);
        overlayWaiters.clear();
        finishTask("overlayPermission", overlayFeedback,
                allowed == null ? "悬浮窗权限暂时无法读取，请稍后重试"
                        : allowed ? "悬浮窗权限已允许" : "请先允许悬浮窗权限");
        changed();
        for (Consumer<Boolean> completion : waiting) completion.accept(allowed);
    }

    void copyDiagnostics() {
        copyDiagnostics(report());
    }

    void copyDiagnostics(String report) {
        long id = tasks.begin("copy", "正在复制诊断结果");
        if (id < 0) return;
        if (copyLane.occupied()) {
            finishTask("copy", id, "系统仍在处理上次复制，未重复提交");
            return;
        }
        // The caller freezes the displayed UI model before leaving its main-thread owner.
        copyLane.submit(
                10000,
                () -> {
                    app.getSystemService(ClipboardManager.class)
                            .setPrimaryClip(ClipData.newPlainText("NFC 诊断", report));
                    return true;
                },
                copied -> finishTask("copy", id, "诊断结果已复制"),
                error -> finishTask("copy", id, "诊断结果复制失败，请重试"),
                () -> finishTask("copy", id, "系统复制应答超时，结果待确认；未重复提交"));
    }

    void exportDiagnostics(android.app.Activity owner, String frozenText) {
        diagnosticExport.start(owner, frozenText);
    }

    boolean completeDiagnosticExport(android.app.Activity owner, int requestCode, int resultCode, Intent data) {
        return diagnosticExport.complete(owner, requestCode, resultCode, data);
    }

    void saveDiagnosticExport(android.app.Activity owner, Bundle out) {
        diagnosticExport.save(owner, out);
    }

    void restoreDiagnosticExport(android.app.Activity owner, Bundle saved) {
        diagnosticExport.restore(owner, saved, false);
    }

    void setDiagnosticExportForeground(android.app.Activity owner, boolean foreground) {
        diagnosticExport.setForeground(owner, foreground);
    }

    void detachDiagnosticExport(android.app.Activity owner) {
        diagnosticExport.detach(owner);
    }

    void setPowerEntry(boolean enabled) {
        long id = tasks.begin("powerEntry", "正在保存电源快捷入口设置");
        if (id < 0) return;
        if (configLane.occupied()) {
            finishTask("powerEntry", id, "快捷入口设置仍在保存，未重复提交");
            return;
        }
        pendingPowerEntry = enabled;
        changed();
        configLane.submit(
                10000,
                () -> {
                    Bundle request = new Bundle();
                    request.putBoolean("enabled", enabled);
                    Bundle result = app.getContentResolver().call(
                            Uri.parse("content://" + EnvironmentProvider.AUTHORITY),
                            "shortcutWrite", null, request);
                    return result != null && result.containsKey("enabled")
                            && result.getBoolean("enabled") == enabled
                            && ControllerPreferences.flag(app.getSharedPreferences("controller_ui", 0), "powerEntry", true) == enabled;
                },
                applied -> finishTask("powerEntry", id,
                        applied ? (enabled ? "电源快捷入口已开启" : "电源快捷入口已关闭")
                                : "快捷入口设置未保存，请刷新确认后重试"),
                error -> finishTask("powerEntry", id, "快捷入口设置未保存，请重试"),
                () -> {
                    pendingPowerEntry = null;
                    finishTask("powerEntry", id, "快捷入口保存超时，结果待确认；未重复提交");
                },
                () -> {
                    pendingPowerEntry = null;
                    changed();
                });
    }

    void setSimpleSwipe(boolean enabled) {
        if (!beginCommand("simpleSwipe", "正在保存简洁刷卡设置")) return;
        pendingSimpleSwipe = enabled;
        ++operation;
        changed();
        Bundle request = new Bundle();
        request.putBoolean("enabled", enabled);
        rpc(
                "simpleSwipe",
                request,
                response -> {
                    busy = false;
                    pendingSimpleSwipe = null;
                    if ("OK".equals(response.getString("code"))) {
                        snapshot.putBoolean("simpleSwipeKnown", true);
                        snapshot.putBoolean("simpleSwipeEnabled", response.getBoolean("enabled"));
                    }
                    say(response.getString("message", "简洁刷卡设置未完成"));
                });
    }

    private Bundle injectionUi(List<HookedTarget> running) {
        Bundle state = new Bundle();
        for (String key :
                List.of("system", Contract.NFC, Contract.WALLET, Contract.WALLET + ":daemon"))
            state.putString(key, "未发现注入记录");
        try {
            for (HookedTarget target : running) {
                String process = target.getProcessName();
                String key = Contract.isSystemTarget(target.getUid(), process) ? "system" : process;
                if (!state.containsKey(key)) continue;
                boolean current =
                        target.getState() == HookedTarget.State.UP_TO_DATE
                                && target.getLoadedVersionCode() == BuildConfig.VERSION_CODE;
                state.putString(
                        key,
                        current
                                ? "已加载"
                                : "待更新 · "
                                        + target.getState()
                                        + " / v"
                                        + target.getLoadedVersionCode());
            }
        } catch (RuntimeException e) {
            for (String key : state.keySet()) state.putString(key, "暂时无法读取");
        }
        return state;
    }

    void learnCard(String aid) {
        smartAction("learnExplicit", aid);
    }

    private void smartAction(String action, String explicitAid) {
        if ("smartRefresh".equals(action)) {
            refreshEnvironment();
            return;
        }
        if (busy) {
            tasks.notice("正在处理卡片操作，请稍候");
            return;
        }
        Bundle b = new Bundle();
        long requestedWallet = walletEpoch;
        bindLearningStore(b);
        if ("learnExplicit".equals(action)) b.putString("aid", explicitAid);
        if ("learn".equals(action)) {
            String aid = snapshot.getString("selectedAid", "");
            if (aid.isEmpty()) {
                say("先在小米页面选中当前入口应该使用的卡，再学习。");
                return;
            }
            b.putString("aid", aid);
        }
        if (!beginCommand(
                action,
                action.equals("clearLearning") ? "正在清空学习数据" : "正在补充现场学习")) return;
        if ("clearLearning".equals(action)) {
            ++learningStoreEpoch;
            ++learningEpoch;
            learningUpdates.clear();
        }
        long token = ++operation;
        changed();
        rpc(
                action,
                b,
                response -> {
                    if (token != operation) return;
                    String code = response.getString("code", "");
                    if (requestedWallet != walletEpoch) {
                        busy = false;
                        say("钱包已变化，原学习操作的结果待确认");
                        return;
                    }
                    boolean refreshLearning = "clearLearning".equals(action) && "PENDING".equals(code);
                    if (!"OK".equals(code) && !refreshLearning) {
                        busy = false;
                        say(response.getString("message", "操作未完成"));
                        return;
                    }
                    busy = false;
                    say(response.getString("message", "请求已提交"));
                    if (refreshLearning) {
                        pendingClearGeneration = learningGeneration(response);
                        pendingClearMessage = message;
                    }
                    scheduleVisibleRefresh(600);
                });
    }

    private void refreshEnvironment() {
        long id = tasks.begin("smartRefresh", "正在刷新现场环境");
        if (id < 0) return;
        if (environmentLane.occupied()) {
            finishTask("smartRefresh", id, "现场环境刷新仍在等待服务应答，未重复提交");
            return;
        }
        // This only requests sensor collection; it neither selects a card nor probes its chip.
        rpcOnLane(environmentLane, "smartRefresh", new Bundle(), response -> {
            boolean accepted = "OK".equals(response.getString("code"));
            finishTask("smartRefresh", id, response.getString("message",
                    accepted ? "已请求环境数据" : "环境刷新未完成"));
            if (accepted) {
                scheduleVisibleRefresh(600);
            }
        });
    }

    String smartText() {
        Bundle b = snapshot.getBundle("smart");
        if (b == null) return "连接后显示智能选卡状态。总开关位于小米快捷卡片设置。";
        return (b.getBoolean("enabled") ? "智能选卡：已接管" : "智能选卡：未接管")
                + "\n小米快捷模式："
                + switch (b.getString("quickCardMode", "")) {
                    case "DEFAULT" -> "默认卡（自动选卡，不使用定位）";
                    case "SMART" -> "智能选卡（定位遵循系统开关）";
                    case "OFF" -> "未启用默认卡或智能选卡";
                    default -> "等待同步";
                }
                + "\n"
                + b.getString("source", "等待系统采集器")
                + " · 无线线索 "
                + b.getInt("signals")
                + " · 数据年龄 "
                + (b.getLong("age", -1) < 0 ? "未知" : b.getLong("age") / 1000 + " 秒")
                + "\n可自动选择 "
                + b.getInt("eligible")
                + " · 小米位置 "
                + b.getInt("fences")
                + " · 保存样本 "
                + b.getInt("samples")
                + "（已晋升 "
                + b.getInt("settledSamples")
                + " / 弱观察 "
                + b.getInt("unsettledSamples")
                + "） · 顺序样本 "
                + b.getInt("trips")
                + "\n结果分类："
                + b.getString("outcome", "尚无结果")
                + " · 未知交易 "
                + b.getLong("unknownExchanges")
                + " · 明确成功/失败 "
                + b.getLong("parsedSuccesses")
                + "/"
                + b.getLong("parsedFailures")
                + "\n安静结束观察 "
                + b.getInt("observedVisits")
                + " · 预测观察 "
                + b.getLong("predictedVisits")
                + " · 后续独立佐证 "
                + b.getLong("corroboratedVisits")
                + "（不重复增加训练次数）"
                + "\n日常学习："
                + b.getString("learning", "等待证据")
                + " · 待独立佐证 "
                + b.getInt("pendingGroups")
                + " 组 / "
                + b.getInt("tentative")
                + " 条观察"
                + " · 其中缺少现场特征 "
                + b.getLong("missingLearningContext")
                + " 条（不计独立现场）"
                + "\n待佐证观察来源："
                + b.getString("pendingSources", "待同步")
                + "\n待人工复核：现场 " + UiState.count(b, "browserRadioReviewCount")
                + " · 协议 " + UiState.count(b, "browserProtocolReviewCount")
                + "\n可试用现场样本 " + b.getInt("associationSamples") + "（可用于严格匹配，不计门控成功）"
                + "\n现场/协议出现时间更新 " + b.getLong("associationPresenceUpdates") + "/" + b.getLong("readerPresenceUpdates") + "（仅保持可用，不增加确认）"
                + "\n原生结果样本累计 "
                + b.getInt("autoSamples")
                + " · 推断样本累计 "
                + b.getInt("inferredSamples")
                + " · 当前换卡关联样本 "
                + b.getInt("directedSamples")
                + "\n读卡器辅助学习："
                + b.getString("refLearningReason", "等待已标记读卡器与新无线采样")
                + " · 引用观察/拒绝或撤回 "
                + b.getLong("refLearning")
                + "/"
                + b.getLong("refRejected")
                + "\n长期场景摘要 "
                + b.getInt("matureScenes")
                + " · 较久未使用的成熟样本 "
                + b.getInt("dormantSamples")
                + " · 容量回收场景 "
                + b.getLong("sceneEvictions")
                + "\n在线校准："
                + b.getString("calibrationStatus", "等待独立目标反馈")
                + " · "
                + ("ACTIVE".equals(b.getString("calibrationMode")) ? "有界排序已启用" : "观察中")
                + " · 动作核对/改善/退步 "
                + b.getInt("calibrationEvaluations")
                + "/"
                + b.getInt("calibrationWins")
                + "/"
                + b.getInt("calibrationHarms")
                + "（不是门控成功率）"
                + "\n学习存储："
                + b.getString("persistenceStatus", "等待引擎恢复")
                + "\n再次靠近："
                + b.getString("exploration", "等待靠近")
                + " · 本轮卡数 "
                + b.getInt("attempts")
                + "\nRF 入场/离场/交易 "
                + b.getLong("rfOnCount")
                + "/"
                + b.getLong("rfOffCount")
                + "/"
                + b.getLong("transactionCount")
                + " · 选卡入口 "
                + b.getLong("readerCalls")
                + " · 小米简洁入口当前可用 "
                + b.getBoolean("simpleTap")
                + "\n自动切卡请求 "
                + b.getLong("simpleSwitches")
                + " · "
                + b.getString("lastSwitch", "等待切卡")
                + "\n后台目标卡："
                + name(b.getString("actualAid", ""))
                + " · 重试判定："
                + b.getString("retryReason", "等待靠近")
                + "\n保持后台简洁刷卡 "
                + b.getLong("suppressedRfPopups")
                + " 次 · 保留原生 " + b.getLong("keptAutomaticPopups") + " 次"
                + "\n自动刷卡页：" + b.getString("popupDecision", "尚无请求")
                + "\n简洁通知发布/补发请求/合并 "
                + b.getLong("islandPublished")
                + "/"
                + b.getLong("islandFallback")
                + "/"
                + b.getLong("islandSuppressed")
                + " · "
                + b.getString("islandState", "等待通知观察")
                + "\n最近通知调用："
                + name(b.getString("islandAid", ""))
                + " · 感应#"
                + b.getLong("islandContact", -1)
                + "\n有效入场 "
                + b.getLong("acceptedFields")
                + " · 决策调用 "
                + b.getLong("choiceAttempts")
                + " · "
                + b.getString("lastAttempt", "等待决策")
                + "\n最近候选决策（不等于激活卡）："
                + b.getString("effectiveChoice", "等待选择")
                + "\n合并场景/决策 "
                + (b.getLong("sceneEventsMerged") + b.getLong("mergedScenes"))
                + "/"
                + b.getLong("mergedChoices")
                + " · 原生/钱包交易回调 "
                + b.getLong("nativeHciCount")
                + "/"
                + b.getLong("transactionCount")
                + " · 重复交换 "
                + b.getLong("duplicateExchanges")
                + "\n手动优先剩余 "
                + b.getLong("manualRemainingMs") / 1000
                + " 秒 · 来源 "
                + b.getString("manualSource", "无")
                + "\n读卡器候选上报 "
                + b.getLong("nativeHints")
                + " · "
                + b.getString("nativeReason", "无")
                + "\n协议HCI事件 "
                + b.getLong("readerHciEvents")
                + "\n协议采集器 "
                + b.getString("readerVersion", "未连接")
                + " · 关联 "
                + b.getInt("readerProfiles")
                + " · 匹配 "
                + b.getLong("readerMatches")
                + " · 围栏跳过解除 "
                + b.getLong("readerFenceBypasses")
                + " · 协议未确认观察 "
                + b.getInt("readerUnconfirmed")
                + "\n探索试用关联 "
                + (b.containsKey("readerTrialProfiles") ? b.getInt("readerTrialProfiles") : "待同步")
                + " · 本进程试用匹配 "
                + (b.containsKey("readerTrialMatches") ? b.getLong("readerTrialMatches") : "待同步")
                + "（不计成功或成熟支持）"
                + "\n协议状态："
                + b.getString("readerResult", "未连接")
                + (b.getBoolean("learningClearPending") ? "\n协议清空待确认 · 目标代次 "
                    + b.getLong("readerClearTarget", -1) + " · 服务代次 " + b.getLong("readerClearGeneration", -1)
                    + " · " + b.getString("readerClearCode", "待同步")
                    + (b.getString("readerClearReason", "").isEmpty() ? "" : " · " + b.getString("readerClearReason"))
                    : "")
                + "\n完整请求判定："
                + b.getString("readerRequestReason", "待同步")
                + " · "
                + b.getString("readerRequestDecision", "尚未取得本次判定")
                + " · 判定时刻（开机后毫秒） "
                + (b.containsKey("readerRequestDecisionAt") && b.getLong("readerRequestDecisionAt", -1) >= 0
                    ? b.getLong("readerRequestDecisionAt") : "未观察到")
                + "\n协议记忆："
                + b.getString("readerStorage", "待同步")
                + " · 格式 "
                + (b.containsKey("readerMemorySchema") ? b.getInt("readerMemorySchema") : "待同步")
                + " · 丢弃无效行 "
                + (b.containsKey("readerDiscardedRows") ? b.getLong("readerDiscardedRows") : "待同步")
                + "\n原生观察："
                + b.getString("readerInit", "未连接")
                + " · 小米选卡分支 "
                + b.getString("readerFeature", "未知")
                + "\n"
                + b.getString("readerHooks", "等待原生入口")
                + "\n原生RF开/关 "
                + b.getLong("nativeOn")
                + "/"
                + b.getLong("nativeOff")
                + " · 厂商包/特征/异常 "
                + b.getLong("nativeVendor")
                + "/"
                + b.getLong("nativeLx")
                + "/"
                + b.getLong("nativeMalformed")
                + "\n无关厂商包跳过 " + b.getLong("nativeUnrelatedVendor")
                + " · RF重复/乱序 " + b.getLong("mergedFieldEvents") + "/" + b.getLong("staleFieldEvents")
                + "\n附加只读入口："
                + b.getString("readerExtraHooks", "等待连接")
                + "\nEE动作/SE选择/轮询帧 "
                + b.getLong("nativeEeActions") + "/" + b.getLong("nativeEeSelections") + "/" + b.getLong("nativePollingFrames")
                + " · 重合/异常 " + b.getLong("nativeExtraDuplicates") + "/" + b.getLong("nativeExtraMalformed")
                + "\n附加观察：" + b.getString("readerExtraStatus", "尚未收到回调；不是门控结果")
                + "\n基站 "
                + b.getInt("cellCount")
                + " · 年龄 "
                + (b.getLong("cellAge", -1) < 0 ? "未知" : b.getLong("cellAge") / 1000 + " 秒")
                + " · "
                + b.getString("cellStatus", "等待采集")
                + "\n基站监听："
                + b.getString("cellListener", "等待诊断")
                + "\nBLE 范围："
                + b.getString("bleCoverage", "等待诊断")
                + "\nWi-Fi更新："
                + b.getString("wifiScanStatus", "等待诊断")
                + "\n采集时序（最近累计值，非本阶段独占）："
                + b.getString("collectionTimeline", "尚未收到采集时序")
                + "\n今日 BLE 许可 "
                + b.getInt("scanCount")
                + " · "
                + EnvironmentStatus.location(b)
                + "\n节能计数（进程内）：请求 "
                + b.getLong("requestsSent")
                + " · 合并 "
                + b.getLong("requestsMerged")
                + "\n实际启动 BLE "
                + b.getLong("scanStarts")
                + " 次 · 扫描窗口累计 "
                + b.getLong("scanDurationMs")
                + "ms · 失败 "
                + b.getLong("scanFailures")
                + "\n主动请求 "
                + b.getLong("activeRequests")
                + " · 最近主动结果："
                + b.getString("lastActiveStatus", "未知")
                + "\n许可回调/回复 "
                + b.getLong("budgetCallbacks")
                + "/"
                + b.getLong("budgetReplies")
                + "\n缓存复用 "
                + b.getLong("sensorCacheHits")
                + " · BLE 复用 "
                + b.getLong("bleCacheHits")
                + "\n模型提交 "
                + b.getLong("modelWrites")
                + " · 跳过相同写入 "
                + b.getLong("modelWriteSkips")
                + " · 校准序列化/复用 " + b.getLong("calibrationSerializations") + "/" + b.getLong("calibrationWriteSkips")
                + " · 协议序列化/复用 " + b.getLong("protocolEncodingBuilds") + "/" + b.getLong("protocolEncodingHits")
                + "\n采集器 "
                + b.getString("collectorVersion", "未知")
                + " · PID "
                + b.getInt("collectorPid", -1)
                + "\n"
                + b.getString("collectorPermissions", "等待权限诊断")
                + "\n"
                + b.getString("sensorErrors", "")
                + "\n"
                + b.getString("message", "")
                + "\n"
                + b.getString("reason", "")
                + "\n"
                + b.getString("ranking", "")
                + "\n逐次协议特征摘要\n"
                + b.getString("readerTrace", "等待事件")
                + "\n感应时冻结决策\n"
                + b.getString("decisionTrace", "等待事件")
                + "\n逐次学习记录\n"
                + b.getString("learningTrace", "等待事件")
                + "\n最近刷卡过程（开机后秒数）\n"
                + b.getString("eventTrace", "等待事件");
    }

    private static Bundle failure(String code, String text) {
        Bundle b = new Bundle();
        b.putString("code", code);
        b.putString("message", text);
        return b;
    }

    Bundle diagnosticControl() {
        return awaitingClearedSnapshot ? Bundle.EMPTY : UiState.child(snapshot, "control");
    }

    String report() {
        if (awaitingClearedSnapshot) return "诊断历史已清空，正在等待最新状态";
        return "NFC 卡片控制 "
                + BuildConfig.VERSION_NAME
                + "\n"
                + android.os.Build.MANUFACTURER
                + " "
                + android.os.Build.MODEL
                + " / Android "
                + android.os.Build.VERSION.RELEASE
                + "\n"
                + frameworkText()
                + "\n"
                + HyperMaterial.diagnostic(app)
                + "\n智能卡："
                + snapshot.getString("walletVersion", "未知")
                + "\nHook 代次："
                + snapshot.getString("generation", "未连接")
                + "\n"
                + targetStatus()
                + "\n本地卡数量："
                + cards().size()
                + "\n刷卡页可用："
                + snapshot.getBoolean("pageReady")
                + "\n事件："
                + walletEventText(snapshot)
                + "\n手动探针 9F70（独立于控制器回读）："
                + snapshot.getString("chipRaw", "未读取")
                + "\n结果："
                + message
                + "\n"
                + controlText()
                + "\n"
                + shortcutText()
                + "\n"
                + controlHistory()
                + "\n"
                + smartText();
    }

    private String controlHistory() {
        Bundle control = snapshot.getBundle("control");
        ArrayList<Bundle> history =
                control == null ? null : control.getParcelableArrayList("history");
        if (history == null) return "暂无控制记录";
        StringBuilder out = new StringBuilder("最近控制记录（跨进程重建保留）");
        out.append("\n执行日志编码/提交/复用 ").append(control.getLong("journalSerializations"))
            .append('/').append(control.getLong("journalWrites")).append('/').append(control.getLong("journalWriteSkips"));
        for (Bundle row : history.subList(Math.max(0, history.size() - 10), history.size()))
            out.append("\n")
                    .append(row.getString("id"))
                    .append(" ")
                    .append(row.getString("source"))
                    .append(" v")
                    .append(row.getString("version", "未知"))
                    .append(" ")
                    .append(
                            row.containsKey("startedWall")
                                    ? new java.text.SimpleDateFormat(
                                                    "MM-dd HH:mm:ss", java.util.Locale.ROOT)
                                            .format(new java.util.Date(row.getLong("startedWall")))
                                    : "时间未知")
                    .append(" ")
                    .append(name(row.getString("aid", "")))
                    .append(" ")
                    .append(controlStage(row.getString("stage", "未知")))
                    .append(" ")
                    .append(row.getString("message"))
                    .append(" · ")
                    .append(row.getString("decisionSource", "未提供选择依据"));
        return out.toString();
    }
}
