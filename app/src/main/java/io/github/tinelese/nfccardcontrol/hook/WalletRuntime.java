package io.github.tinelese.nfccardcontrol.hook;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import io.github.tinelese.nfccardcontrol.BuildConfig;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.ContactlessState;
import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class WalletRuntime {
    static final String STACK = "com.miui.tsmclient.ui.quick.CardStackLayout";
    static final String ADAPTER = "com.miui.tsmclient.ui.quick.CardStackAdapter";
    private static final String CARD = "com.miui.tsmclient.entity.CardInfo";
    final ReloadGate gate = new ReloadGate();
    final String generation = android.os.Process.myPid() + ":" + System.nanoTime();
    final SmartCoordinator smart;
    private ActivationController activationController;
    private final ClassLoader loader;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WeakReference<View> stack = new WeakReference<>(null);
    private long eventSeq;
    private long eventTime;
    private String eventAid = "", eventOperation = "";
    private int eventResult = Integer.MIN_VALUE;

    WalletRuntime(ClassLoader loader) { this.loader = loader; smart = new SmartCoordinator(this, loader); }
    synchronized void capture(View view) { stack = new WeakReference<>(view); }
    synchronized void recordEvent(String operation, String aid, int result) {
        eventSeq++;
        eventTime = SystemClock.elapsedRealtime();
        eventAid = aid == null ? "" : aid.toUpperCase(java.util.Locale.ROOT);
        eventOperation = operation;
        eventResult = result;
        smart.activation(eventAid, result, operation);
    }
    synchronized void clear() {
        smart.close();
        if (activationController != null) activationController.close();
        main.removeCallbacksAndMessages(null);
        stack.clear();
    }
    /**
     * Xiaomi 4230's i5.h.C posts z(card) synchronously onto a regular main-looper Handler.
     * Keep the generation alive until that queue has passed the submission, even if Xiaomi
     * removes its own callback. This marker uses our Handler, so host cancellation cannot
     * discard it. No timeout may release the lease while a host callback can still arrive.
     */
    void submitNativeDelivery(Callable<?> submit, Runnable drained) throws Exception {
        if (!gate.enter()) throw new IllegalStateException("模块正在重载");
        try { submit.call(); }
        finally {
            if (!main.post(() -> { try { drained.run(); } finally { gate.leave(); } }))
                // A quitting main looper cannot prove drainage. Keep reload blocked until exit.
                throw new IllegalStateException("主线程已退出，无法确认切卡回调结束");
        }
    }
    static Bundle error(String code, String message) {
        Bundle b = new Bundle();
        b.putInt("protocol", Contract.PROTOCOL);
        b.putString("code", code);
        b.putString("message", message == null ? code : message);
        return b;
    }
    Bundle dispatch(Context context, String op, Bundle request) throws Exception {
        if (context == null) return error("NOT_READY", "智能卡尚未初始化");
        if (request == null || request.getInt("protocol") != Contract.PROTOCOL)
            return error("PROTOCOL", "通信版本不匹配，请更新验证应用");
        if (("clearLearning".equals(op) || "learnExplicit".equals(op) || "learn".equals(op)
                || "learningRead".equals(op) || "learningAction".equals(op))
                && request.containsKey(Contract.EXPECTED_WALLET)
                && !generation.equals(request.get(Contract.EXPECTED_WALLET)))
            return error("STALE", "钱包已变化，请重新确认学习操作");
        PackageInfo info = context.getPackageManager().getPackageInfo(Contract.WALLET, 0);
        boolean compatible = Contract.compatible(info.versionName, info.getLongVersionCode());
        if (!compatible) return error("UNSUPPORTED_VERSION", "适配版本为 " + Contract.WALLET_VERSION
            + " (4230)，本机为 " + info.versionName + " (" + info.getLongVersionCode() + ")");
        smart.start(context);
        if ("learningRead".equals(op)) return smart.learningRead(request);
        if ("learningAction".equals(op)) return smart.learningAction(request);
        if ("clearDiagnostics".equals(op)) {
            Bundle boundary = context.getContentResolver().call(android.net.Uri.parse("content://"
                + EnvironmentProvider.AUTHORITY), "clearDiagnostics", null, null);
            if (boundary == null || !"OK".equals(boundary.getString("code")))
                return error("SAVE_FAILED", boundary == null ? "诊断清空服务未应答，请重试"
                    : boundary.getString("message", "诊断清空边界未保存，请重试"));
            Bundle control = controller(context).clearDiagnosticHistory();
            if (!"OK".equals(control.getString("code"))) return control;
            long diagnosticGeneration = boundary.getLong("diagnosticGeneration");
            Bundle cleared = smart.clearDiagnosticHistory(diagnosticGeneration);
            if (!"OK".equals(cleared.getString("code"))) return cleared;
            Bundle result = snapshot(context, "");
            result.putLong("diagnosticGeneration", diagnosticGeneration);
            result.putString("message", "诊断历史已清空，后续只显示新记录；学习数据和卡片设置已保留");
            return result;
        }
        if ("controlStatus".equals(op)) return controller(context).status(request.getString("id", ""));
        if ("simpleSwipe".equals(op)) {
            if (!request.containsKey("enabled")) return error("BAD_REQUEST", "缺少简洁刷卡开关值");
            if (!(Boolean) Reflect.call(loader.loadClass("com.miui.tsmclient.util.w0"), "M"))
                return error("UNSUPPORTED", "此设备未提供小米简洁刷卡能力");
            boolean enabled = request.getBoolean("enabled");
            Class<?> island = loader.loadClass("f5.m");
            Reflect.call(island, "d", new Class<?>[]{Context.class, int.class}, context, enabled ? 1 : 0);
            boolean actual = (Boolean) Reflect.call(island, "c", new Class<?>[]{Context.class}, context);
            Bundle result = error(actual == enabled ? "OK" : "NOT_APPLIED", actual == enabled ? (enabled ? "简洁刷卡已开启" : "简洁刷卡已关闭") : "小米简洁刷卡设置未生效");
            result.putBoolean("enabled", actual); return result;
        }
        if ("select".equals(op)) {
            String aid = Contract.normalizeAid(request.getString("aid"));
            if (!XiaomiCardBackend.eligible(findCard(context, aid)))
                return error("NATIVE_REQUIRED", "此卡需要小米原生页面及身份验证");
            String id = request.getString("id", "");
            return activate(context, id, aid, "manual", smart.manualAdmission(aid, id),
                () -> smart.manualPending(aid, id), smart::manualCompleted);
        }
        if (("smartRefresh".equals(op) || "learn".equals(op) || "learnExplicit".equals(op)) && !smart.enabled()) return error("SMART_OFF", "请在小米快捷卡片设置中启用默认卡或智能选卡，或等待引擎初始化");
        if ("smartRefresh".equals(op)) { smart.refresh(false, ""); return error("OK", "已请求环境数据"); }
        if ("learn".equals(op) || "learnExplicit".equals(op)) {
            if (!smart.matchesLearningGeneration(request)) return error("STALE", "学习档案已变化，请重新选择记录");
            String aid = Contract.normalizeAid(request.getString("aid"));
            Object learningCard = findCard(context, aid);
            if ((Boolean) Reflect.call(learningCard, "isSecure") || (Boolean) Reflect.call(learningCard, "isKeepActivated")
                || !(Boolean) Reflect.call(learningCard, "isCanSwipe")) return error("UNAVAILABLE", "此卡不能参与普通自动选卡学习");
            if ("learn".equals(op) && !aid.equalsIgnoreCase(onMain(this::pageState).getString("selectedAid", "")))
                return error("CARD_MISMATCH", "当前卡已变化，请刷新后重新学习");
            if ("learn".equals(op)) smart.manual(aid);
            smart.refresh(true, aid); return error("OK", "正在采集现场，约三秒后刷新");
        }
        if ("clearLearning".equals(op)) return smart.clearLearningResult(request);
        if ("snapshot".equals(op)) return snapshot(context, request.getString("probe", ""));
        if ("selectNative".equals(op)) return select(context, Contract.normalizeAid(request.getString("aid")));
        return error("BAD_OPERATION", "未知操作");
    }

    private Object manager(Context context) throws Exception {
        return Reflect.call(loader.loadClass("com.miui.tsmclient.entity.CardInfoManager"), "getInstance",
            new Class<?>[]{Context.class}, context);
    }
    private List<?> localCards(Context context) throws Exception {
        return (List<?>) Reflect.call(manager(context), "getLocalCards");
    }
    Object findCard(Context context, String aid) throws Exception {
        Object found = null;
        for (Object card : localCards(context)) {
            if (aid.equalsIgnoreCase(text(Reflect.call(card, "getAid")))) {
                if (found != null) throw new IllegalStateException("多个卡片使用相同 AID，请从原页面选择");
                found = card;
            }
        }
        if (found == null) throw new IllegalArgumentException("卡片已不在本机列表中，请刷新");
        return found;
    }
    private Bundle snapshot(Context context, String probe) throws Exception {
        Bundle out = error("OK", "Hook 已连接");
        out.putString("generation", generation);
        out.putString("moduleVersion", BuildConfig.VERSION_NAME);
        out.putString("walletVersion", Contract.WALLET_VERSION);
        out.putBundle("smart", smart.status());
        try {
            out.putBoolean("simpleSwipeEnabled", (Boolean) Reflect.call(loader.loadClass("f5.m"), "c", new Class<?>[]{Context.class}, context));
            out.putBoolean("simpleSwipeKnown", true);
        } catch (ReflectiveOperationException | RuntimeException e) { out.putBoolean("simpleSwipeKnown", false); }
        ArrayList<Bundle> cards = new ArrayList<>();
        for (Object card : localCards(context)) {
            String aid = text(Reflect.call(card, "getAid"));
            Bundle item = new Bundle();
            item.putString("aid", aid);
            item.putString("name", text(Reflect.call(card, "getCardName")));
            item.putString("type", text(Reflect.call(card, "getCardType")));
            item.putBoolean("secure", (Boolean) Reflect.call(card, "isSecure"));
            item.putBoolean("canSwipe", (Boolean) Reflect.call(card, "isCanSwipe"));
            item.putBoolean("keepActivated", (Boolean) Reflect.call(card, "isKeepActivated"));
            item.putBoolean("independent", !item.getBoolean("secure") && !item.getBoolean("keepActivated")
                && item.getBoolean("canSwipe") && XiaomiCardBackend.supportedCardType(card));
            cards.add(item);
        }
        out.putParcelableArrayList("cards", cards);
        Object cache = Reflect.call(loader.loadClass("com.miui.tsmclient.util.w2"), "h",
            new Class<?>[]{Context.class, boolean.class}, context, false);
        out.putString("defaultAid", cache == null ? "" : text(Reflect.call(cache, "getAid")));
        if (!probe.isEmpty()) readChip(context, Contract.normalizeAid(probe), out);
        // Sample UI and events after any chip read so they describe the latest native operation.
        out.putAll(onMain(this::pageState));
        out.putBundle("control", controller(context).snapshot());
        synchronized (this) {
            out.putLong("eventSeq", eventSeq);
            out.putLong("eventTime", eventTime);
            out.putString("eventAid", eventAid);
            out.putString("eventOperation", eventOperation);
            out.putInt("eventResult", eventResult);
        }
        return out;
    }

    void readChip(Context context, String aid, Bundle out) {
        out.putString("probeAid", aid);
        if (smart.rfBusy()) { out.putBoolean("chipReadSkipped", true); out.putString("chipMessage", "正在感应或刚移开，请结束刷卡后再手动核验芯片"); return; }
        try {
            Object card = findCard(context, aid);
            if ((Boolean) Reflect.call(card, "isQrBankCard") || (Boolean) Reflect.call(card, "isBLECarKeyCard")) {
                out.putString("chipMessage", "此卡不使用当前 NFC 安全芯片入口");
                return;
            }
            Object terminal = Reflect.call(card, "getTerminal");
            Object states = Reflect.call(terminal, "getCardActivationState", new Class<?>[]{String.class}, aid);
            Object state = null;
            if (states instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (aid.equalsIgnoreCase(String.valueOf(entry.getKey()))) state = entry.getValue();
                }
            }
            if (state == null) {
                out.putString("chipMessage", "未读到目标卡的芯片状态；不能判定激活");
                return;
            }
            byte[] bytes = (byte[]) Reflect.call(state, "toBytes");
            String raw = Contract.hex(bytes);
            out.putString("chipRaw", raw);
            ContactlessState decoded = ContactlessState.decode(bytes);
            out.putString("chipState", decoded.name());
            out.putString("chipMessage", "芯片状态：" + decoded.label + "（9F70=" + raw + "）");
        } catch (Exception e) {
            out.putString("chipMessage", "芯片回读失败：" + e.getClass().getSimpleName());
        }
    }

    private synchronized ActivationController controller(Context context) {
        if (activationController == null) activationController = new ActivationController(
            context.getSharedPreferences("tinelese_card_controller", Context.MODE_PRIVATE), gate,
            new XiaomiCardBackend(context, loader, this), generation);
        return activationController;
    }
    Bundle activate(Context context, String id, String aid, String source,
                    java.util.function.BooleanSupplier permitted, java.util.function.Consumer<Bundle> completed) {
        return activate(context, id, aid, source, permitted, () -> {}, completed);
    }
    void controlEvidence(String aid, String kind, long at, int result, long contact) {
        ActivationController controller;
        synchronized (this) { controller = activationController; }
        if (controller != null) controller.observe(aid, kind, at, result, contact);
    }
    Bundle activate(Context context, String id, String aid, String source,
                    java.util.function.BooleanSupplier permitted, Runnable accepted, java.util.function.Consumer<Bundle> completed) {
        ActivationController controller = controller(context);
        return controller.submit(id, aid, source, permitted, accepted, result -> {
            try {
                long observedRevision = result.getLong("observedCardRevision", -1);
                SmartCoordinator.PopupStamp popup = new SmartCoordinator.PopupStamp(
                    result.getLong("popupObservationRevision", -1), result.getLong("popupObservationAt", -1));
                if (!result.getBoolean("superseded") && result.getBoolean("observationCurrent", true)) {
                    boolean current = true;
                    if ("VERIFIED".equals(result.getString("stage"))) current = smart.controlActivated(aid, observedRevision, popup);
                    else if (result.getBoolean("backendOk") && result.getBoolean("nativeRecordMatches") && result.getBoolean("walletCacheUpdated")) current = smart.controlReported(aid, observedRevision, popup);
                    if (!current) {
                        result.putBoolean("superseded", true); result.putBoolean("observationCurrent", false);
                        result.putString("stage", "SUPERSEDED");
                        result.putString("message", "完成回调之前已有更新的选卡状态；原请求不覆盖当前卡");
                        controller.superseded(id, result.getString("message"));
                    }
                }
            } finally {
                // Release execution-scoped state even if wallet reconciliation fails.
                completed.accept(result);
            }
        });
    }

    private Bundle select(Context context, String aid) throws Exception {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        if (keyguard != null && keyguard.isKeyguardLocked()) return error("LOCKED", "请先解锁手机");
        Object card = findCard(context, aid);
        if (!(Boolean) Reflect.call(card, "isCanSwipe")) return error("UNAVAILABLE", "小米将此卡标记为不可刷卡");
        return onMain(() -> {
            View view = findStack();
            if (view == null) return error("NEED_PAGE", "请打开小米刷卡页面后重试");
            Object adapter = Reflect.fieldByType(view, ADAPTER);
            if (adapter == null) return error("NEED_PAGE", "小米卡片列表正在加载");
            int position = (Integer) Reflect.call(adapter, "getCardPosition", new Class<?>[]{loader.loadClass(CARD)}, card);
            // Native N() silently falls back to card zero. Never call it without exact membership.
            if (position < 0) return error("NOT_IN_PAGE", "此卡未出现在当前刷卡页，请在小米页面完成必要设置");
            Object pageCard = Reflect.call(Reflect.call(adapter, "getItem", new Class<?>[]{int.class}, position), "a");
            if (!aid.equalsIgnoreCase(text(Reflect.call(pageCard, "getAid"))))
                return error("CARD_MISMATCH", "卡片身份发生变化，请刷新");
            if ((Boolean) Reflect.call(view, "I")) return error("BUSY", "小米页面正在切卡，请稍后再试");
            Bundle out;
            int current = (Integer) Reflect.call(view, "getSelectedCardPosition");
            synchronized (this) {
                out = error("REQUESTED",
                    current == position ? "已请求小米重新激活当前卡" : "已交给小米原生切卡流程");
                out.putLong("baseline", eventSeq);
            }
            out.putString("generation", generation);
            smart.manual(aid);
            if (current != position) Reflect.call(view, "N", new Class<?>[]{loader.loadClass(CARD)}, pageCard);
            else Reflect.call(adapter, "onDefaultCardChanged", new Class<?>[]{int.class}, position);
            return out;
        });
    }

    /** Use the visible Xiaomi page when present so visual selection and activation stay together. */
    boolean autoSelect(Object target, java.util.function.BooleanSupplier permitted) throws Exception {
        return onMain(() -> {
            if (!permitted.getAsBoolean()) return true;
            View view = findStack();
            if (view == null) return false;
            Object adapter = Reflect.fieldByType(view, ADAPTER);
            if (adapter == null || (Boolean) Reflect.call(view, "I")) return true;
            int position = (Integer) Reflect.call(adapter, "getCardPosition", new Class<?>[]{loader.loadClass(CARD)}, target);
            if (position < 0) return true;
            Object pageCard = Reflect.call(Reflect.call(adapter, "getItem", new Class<?>[]{int.class}, position), "a");
            if (!text(Reflect.call(target, "getAid")).equalsIgnoreCase(text(Reflect.call(pageCard, "getAid")))) return true;
            if (!permitted.getAsBoolean()) return true;
            int selected = (Integer) Reflect.call(view, "getSelectedCardPosition");
            if (selected != position) Reflect.call(view, "N", new Class<?>[]{loader.loadClass(CARD)}, pageCard);
            else Reflect.call(adapter, "onDefaultCardChanged", new Class<?>[]{int.class}, position);
            return true;
        });
    }

    private Bundle pageState() throws Exception {
        Bundle b = new Bundle();
        b.putString("selectedAid", "");
        View view = findStack();
        b.putBoolean("pageReady", view != null);
        if (view == null) return b;
        Object adapter = Reflect.fieldByType(view, ADAPTER);
        if (adapter == null) return b;
        int position = (Integer) Reflect.call(view, "getSelectedCardPosition");
        if (position >= 0 && position < (Integer) Reflect.call(adapter, "getCount")) {
            Object card = Reflect.call(Reflect.call(adapter, "getItem", new Class<?>[]{int.class}, position), "a");
            b.putString("selectedAid", text(Reflect.call(card, "getAid")));
        }
        return b;
    }
    private View findStack() {
        View old;
        synchronized (this) { old = stack.get(); }
        if (usable(old)) return old;
        // Hot reload does not replay constructors or setAdapter. Recover from existing window roots.
        try {
            Class<?> wm = Class.forName("android.view.WindowManagerGlobal");
            Object global = Reflect.call(wm, "getInstance");
            Field views = wm.getDeclaredField("mViews");
            views.setAccessible(true);
            for (Object root : new ArrayList<>((List<?>) views.get(global))) {
                View match = walk((View) root);
                if (match != null) { capture(match); return match; }
            }
        } catch (Exception ignored) { /* The UI can close and reopen the card page without reboot. */ }
        return null;
    }
    private View walk(View v) {
        if (STACK.equals(v.getClass().getName()) && usable(v)) return v;
        if (v instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View match = walk(group.getChildAt(i));
            if (match != null) return match;
        }
        return null;
    }
    private static boolean usable(View v) { return v != null && v.isAttachedToWindow() && v.isShown() && v.hasWindowFocus(); }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value); }

    private <T> T onMain(Callable<T> action) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return action.call();
        if (!gate.enter()) throw new IllegalStateException("模块正在重载");
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger state = new AtomicInteger(); // queued, running, cancelled
        Object[] result = new Object[2];
        Runnable job = () -> {
            if (!state.compareAndSet(0, 1)) return;
            try { result[0] = action.call(); } catch (Exception e) { result[1] = e; }
            finally { gate.leave(); done.countDown(); }
        };
        if (!main.post(job)) { gate.leave(); throw new IllegalStateException("主线程已退出"); }
        try {
            if (!done.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("智能卡页面响应超时，请刷新确认结果");
        } finally {
            if (state.compareAndSet(0, 2)) { main.removeCallbacks(job); gate.leave(); }
        }
        if (result[1] instanceof Exception e) throw e;
        @SuppressWarnings("unchecked") T value = (T) result[0];
        return value;
    }
}
