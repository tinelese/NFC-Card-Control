package io.github.tinelese.nfccardcontrol.hook;

import android.content.ContentProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.BuildConfig;
import io.github.libxposed.api.XposedModule;
import java.util.ArrayList;
import java.util.List;

public final class NfcModule extends XposedModule {
    private final List<HookHandle> handles = new ArrayList<>();
    private final List<HookHandle> startupHandles = new ArrayList<>();
    private volatile PowerShortcutRuntime powerShortcut;
    private String powerContract = "";
    private WalletRuntime runtime;
    private final ThreadLocal<Integer> defaultCardSettingDepth = ThreadLocal.withInitial(() -> 0);
    private SystemEnvironment systemEnvironment;
    private WifiRequestProbe wifiRequestProbe;
    private boolean systemRole;
    private boolean walletRole;
    private boolean daemonRole;
    private boolean readerRole;
    private ReaderRuntime readerRuntime;
    private boolean systemRetired;
    private android.os.Handler bootstrap;
    private int bootstrapAttempts;
    private final Runnable bootstrapTask = () -> retrySystemCollector();
    private void selectProcess(ModuleLoadedParam param) {
        systemRole = param.isSystemServer();
        walletRole = !systemRole && Contract.WALLET.equals(param.getProcessName());
        daemonRole = !systemRole && (Contract.WALLET + ":daemon").equals(param.getProcessName());
        readerRole = !systemRole && Contract.NFC.equals(param.getProcessName());
        if (!systemRole && !walletRole && !daemonRole && !readerRole) detach();
    }
    @Override public void onModuleLoaded(ModuleLoadedParam param) { selectProcess(param); }
    private void retrySystemCollector() {
        synchronized (this) {
            if (systemRetired || systemEnvironment != null) return;
            bootstrapAttempts++;
            startSystemCollector();
            if (systemEnvironment == null && bootstrapAttempts < 12 && bootstrap != null)
                bootstrap.postDelayed(bootstrapTask, 5000);
        }
    }
    private ClassLoader systemServiceLoader(ClassLoader fallback) {
        // Hot reload retires bootstrap handles. Recover the actual services.jar loader
        // from a local system Binder instead of assuming the zygote/system classloader knows it.
        for (String serviceName : List.of("activity_task", "activity")) try {
            Object service = Reflect.call(Class.forName("android.os.ServiceManager"), "getService",
                new Class<?>[]{String.class}, serviceName);
            if (service == null) continue;
            ClassLoader candidate = service.getClass().getClassLoader();
            if (candidate != null) {
                candidate.loadClass("com.android.server.wm.ActivityStartController");
                return candidate;
            }
        } catch (Exception | LinkageError ignored) {}
        return fallback;
    }

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        systemRole = true;
        installSystem(param.getClassLoader(), false);
    }
    private synchronized void installSystem(ClassLoader loader, boolean ready) {
        if (systemRetired || systemEnvironment != null) return;
        try {
            Class<?> starts = loader.loadClass("com.android.server.wm.ActivityStartController");
            java.lang.reflect.Method entry = starts.getDeclaredMethod("obtainStarter", Intent.class, String.class);
            if (!entry.getReturnType().getName().equals("com.android.server.wm.ActivityStarter"))
                throw new NoSuchMethodException("ActivityStarter return type");
            handles.add(hook(entry).intercept(chain -> {
                PowerShortcutRuntime current = powerShortcut;
                Intent original = (Intent) chain.getArg(0);
                Intent replacement = current == null ? original : current.redirect(original);
                return replacement == original ? chain.proceed() : chain.proceed(new Object[]{replacement, chain.getArg(1)});
            }));
            powerContract = "ActivityStartController.obtainStarter(Intent,String)";
        } catch (Exception | LinkageError e) { log(Log.WARN, "NfcProbe", "Power entry contract unavailable", e); }
        // Cover the public Binder and system-local paths before Intent resolution too.
        // Some system builds compile/in-line obtainStarter call sites; the dispatch entries
        // are independent, and an already-rewritten explicit CardActivity cannot match again.
        for (String owner : List.of("com.android.server.wm.ActivityTaskManagerService", "com.android.server.wm.ActivityTaskManagerService$LocalService")) try {
            for (java.lang.reflect.Method method : loader.loadClass(owner).getDeclaredMethods()) {
                if (!method.getName().equals("startActivityAsUser") || method.getReturnType() != int.class
                    || !java.lang.reflect.Modifier.isPublic(method.getModifiers())) continue;
                Class<?>[] parameters = method.getParameterTypes(); int index = -1, count = 0;
                for (int i = 0; i < parameters.length; i++) if (parameters[i] == Intent.class) { index = i; count++; }
                if (count != 1) continue;
                int intentIndex = index;
                String entry = owner.endsWith("$LocalService") ? "localStartActivityAsUser" : "startActivityAsUser";
                handles.add(hook(method).intercept(chain -> {
                    PowerShortcutRuntime current = powerShortcut;
                    Intent original = (Intent) chain.getArg(intentIndex);
                    Intent replacement = current == null ? original : current.redirect(original, entry);
                    if (replacement == original) return chain.proceed();
                    Object[] args = new Object[parameters.length];
                    for (int i = 0; i < args.length; i++) args[i] = chain.getArg(i);
                    args[intentIndex] = replacement; return chain.proceed(args);
                }));
                powerContract += (powerContract.isEmpty() ? "" : " + ") + entry;
            }
        } catch (Exception | LinkageError e) { log(Log.WARN, "NfcProbe", "Optional power dispatch unavailable: " + owner, e); }
        // A hot reload occurs after boot: no AMS method needs to be intercepted again.
        if (!ready) try {
            Class<?> ams = loader.loadClass("com.android.server.am.ActivityManagerService");
            for (java.lang.reflect.Method method : ams.getDeclaredMethods()) if (method.getName().equals("systemReady")) {
                HookHandle startup = hook(method).intercept(chain -> { Object result = chain.proceed(); startSystemCollector(); return result; });
                handles.add(startup); startupHandles.add(startup);
            }
            // AMS signatures/lifecycle vary on OEM ROMs. Initialization must not depend on one hook.
            if (BuildConfig.DEBUG) log(Log.INFO, "NfcProbe", "System lifecycle hooks installed: " + handles.size());
        } catch (Exception | LinkageError e) { log(Log.ERROR, "NfcProbe", "System lifecycle hook unavailable; trying bounded initialization", e); }
        synchronized (this) {
            if (systemRetired) return;
            if (android.os.Looper.getMainLooper() != null) {
                bootstrap = new android.os.Handler(android.os.Looper.getMainLooper());
                bootstrap.postDelayed(bootstrapTask, ready ? 0 : 1000);
            }
        }
    }
    private synchronized void startSystemCollector() {
        if (systemRetired || systemEnvironment != null) return;
        try {
            Object activityThread = Reflect.call(Class.forName("android.app.ActivityThread"), "currentActivityThread");
            Context context = (Context) Reflect.call(activityThread, "getSystemContext");
            WifiRequestProbe probe = new WifiRequestProbe(this::installWifiProbeHook);
            try { systemEnvironment = new SystemEnvironment(context, probe); }
            catch (RuntimeException | Error failure) { probe.close(); throw failure; }
            wifiRequestProbe = probe;
            powerShortcut = new PowerShortcutRuntime(context, powerContract, systemEnvironment.looper());
            // The receiver now owns collection; startup interception has no remaining purpose.
            synchronized (handles) {
                startupHandles.forEach(HookHandle::unhook);
                handles.removeIf(handle -> startupHandles.stream().anyMatch(startup -> startup == handle));
                startupHandles.clear();
            }
            if (bootstrap != null) bootstrap.removeCallbacks(bootstrapTask);
            if (BuildConfig.DEBUG) log(Log.INFO, "NfcProbe", "System environment receiver registered; version=" + BuildConfig.VERSION_NAME);
        } catch (Exception e) { log(Log.ERROR, "NfcProbe", "Cannot register system collector", e); }
    }

    private Runnable installWifiProbeHook(java.lang.reflect.Executable member,
                                          WifiRequestProbe.Interceptor interceptor) {
        HookHandle handle = hook(member).intercept(chain -> interceptor.invoke(new WifiRequestProbe.Call() {
            @Override public Object receiver() { return chain.getThisObject(); }
            @Override public Object arg(int index) { return chain.getArg(index); }
            @Override public Object proceed() throws Throwable { return chain.proceed(); }
            @Override public Object proceed(Object[] args) throws Throwable { return chain.proceed(args); }
        }));
        synchronized (handles) { handles.add(handle); }
        return () -> {
            try { handle.unhook(); }
            finally { synchronized (handles) { handles.remove(handle); } }
        };
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (readerRole && Contract.NFC.equals(param.getPackageName()) && readerRuntime == null) installReader(param.getClassLoader());
        if ((walletRole || daemonRole) && Contract.WALLET.equals(param.getPackageName()) && runtime == null)
            install(param.getClassLoader());
    }
    private void installReader(ClassLoader loader) {
        ReaderRuntime r=new ReaderRuntime(loader);
        try {
            Class<?> manager = loader.loadClass("com.android.nfc.dhimpl.NativeNfcManager");
            // JNI-to-Java ingress runs even when ro.vendor.nfc.selectcard disables ReaderDetector.
            for (boolean on : List.of(true, false)) {
                String method = on ? "notifyRfFieldActivated" : "notifyRfFieldDeactivated";
                handles.add(hook(manager.getDeclaredMethod(method)).intercept(chain -> {
                    r.nativeField(on, android.os.SystemClock.elapsedRealtime()); return chain.proceed();
                }));
            }
            handles.add(hook(manager.getDeclaredMethod("notifyTransactionListeners", byte[].class, byte[].class, String.class)).intercept(chain -> {
                r.nativeTransaction((byte[])chain.getArg(0), (byte[])chain.getArg(1), android.os.SystemClock.elapsedRealtime()); return chain.proceed();
            }));
            handles.add(hook(manager.getDeclaredMethod("notifyVendorSpecificEvent", int.class, int.class, byte[].class)).intercept(chain -> {
                r.nativeVendor((Integer)chain.getArg(1), (byte[])chain.getArg(2), android.os.SystemClock.elapsedRealtime()); return chain.proceed();
            }));
            installReaderObservations(manager, r);
            readerRuntime=r;
            r.startNative("NativeNfcManager: RF_ON/OFF + HCI + vendor（4/4）");
        } catch(Exception | LinkageError e) {
            handles.forEach(HookHandle::unhook); handles.clear();
            readerRuntime = r; r.startNative("原生入口安装失败：" + e.getClass().getSimpleName());
            log(Log.ERROR,"NfcProbe","Reader adapter unavailable",e);
        }
    }
    private void installReaderObservations(Class<?> manager, ReaderRuntime reader) {
        List<String> installed = new ArrayList<>(), missing = new ArrayList<>();
        try {
            handles.add(hook(manager.getDeclaredMethod("notifyEEAction", int.class, int.class, byte[].class, byte[].class)).intercept(chain -> {
                reader.nativeEeAction((Integer)chain.getArg(0), (Integer)chain.getArg(1), (byte[])chain.getArg(2), (byte[])chain.getArg(3), android.os.SystemClock.elapsedRealtime());
                return chain.proceed();
            })); installed.add("EEAction");
        } catch (Exception | LinkageError absent) { missing.add("EEAction"); }
        try {
            handles.add(hook(manager.getDeclaredMethod("notifyEeAidSelected", byte[].class, String.class)).intercept(chain -> {
                reader.nativeSeSelected(1, -1, (byte[])chain.getArg(0), android.os.SystemClock.elapsedRealtime()); return chain.proceed();
            })); installed.add("SE-AID");
        } catch (Exception | LinkageError absent) { missing.add("SE-AID"); }
        for (int type : new int[]{2, 4}) {
            String name = type == 2 ? "notifyEeTechSelected" : "notifyEeProtocolSelected", label = type == 2 ? "SE-Tech" : "SE-Protocol";
            try {
                handles.add(hook(manager.getDeclaredMethod(name, int.class, String.class)).intercept(chain -> {
                    reader.nativeSeSelected(type, (Integer)chain.getArg(0), null, android.os.SystemClock.elapsedRealtime()); return chain.proceed();
                })); installed.add(label);
            } catch (Exception | LinkageError absent) { missing.add(label); }
        }
        try {
            handles.add(hook(manager.getDeclaredMethod("notifyPollingLoopFrame", int.class, byte[].class)).intercept(chain -> {
                reader.nativePollingFrames((Integer)chain.getArg(0), (byte[])chain.getArg(1), android.os.SystemClock.elapsedRealtime()); return chain.proceed();
            })); installed.add("PollingFrame");
        } catch (Exception | LinkageError absent) { missing.add("PollingFrame"); }
        reader.extraHooks("已安装=" + String.join(",", installed) + " · 缺失=" + (missing.isEmpty() ? "无" : String.join(",", missing)));
    }

    private void install(ClassLoader loader) {
        WalletRuntime next = new WalletRuntime(loader);
        try {
            if (daemonRole) {
                // This process has no UI or learning worker. Keep only the original auto-pick guard.
                installAutoSelectionGuard(loader, next);
                runtime = next;
                return;
            }
            int ownerUid = getModuleApplicationInfo().uid;
            Class<?> provider = loader.loadClass("com.miui.tsmclient.database.TSMPublicProvider");
            handles.add(hook(provider.getDeclaredMethod("call", String.class, String.class, Bundle.class))
                .setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(chain -> {
                    if (!Contract.RPC.equals(chain.getArg(0))) return chain.proceed();
                    // Untrusted clients see only the original provider contract, never module RPC replies.
                    if (!Contract.authorized(Binder.getCallingUid(), ownerUid)) return chain.proceed();
                    if (!next.gate.enter()) return WalletRuntime.error("RELOADING", "模块正在热重载，请稍后刷新");
                    long token = Binder.clearCallingIdentity();
                    try {
                        return next.dispatch(((ContentProvider) chain.getThisObject()).getContext(),
                            (String) chain.getArg(1), (Bundle) chain.getArg(2));
                    } catch (Exception e) {
                        log(Log.ERROR, "NfcProbe", "RPC failed: " + e.getClass().getSimpleName());
                        return WalletRuntime.error("ERROR", e.getClass().getSimpleName() + ": " + e.getMessage());
                    } finally { Binder.restoreCallingIdentity(token); next.gate.leave(); }
                }));
            // This named method captures the real view. No obfuscated field names are assumed.
            Class<?> layout = loader.loadClass(WalletRuntime.STACK);
            Class<?> adapter = loader.loadClass(WalletRuntime.ADAPTER);
            handles.add(hook(layout.getDeclaredMethod("setAdapter", adapter)).intercept(chain -> {
                Object result = chain.proceed();
                if (next.gate.enter()) {
                    try { next.capture((View) chain.getThisObject()); } finally { next.gate.leave(); }
                }
                return result;
            }));
            Class<?> event = loader.loadClass("com.miui.tsmclient.entity.eventbus.ContactLessPayEvent");
            Class<?> operation = loader.loadClass(event.getName() + "$PayOperType");
            handles.add(hook(event.getConstructor(operation, String.class, int.class)).intercept(chain -> {
                Object result = chain.proceed();
                if (next.gate.enter()) {
                    try { next.recordEvent(String.valueOf((Object) chain.getArg(0)), (String) chain.getArg(1), (Integer) chain.getArg(2)); }
                    finally { next.gate.leave(); }
                }
                return result;
            }));
            runtime = next;
            int baseHooks = handles.size();
            try { installSmart(loader, next); }
            catch (Exception | LinkageError e) {
                next.smart.disable();
                while (handles.size() > baseHooks) handles.remove(handles.size() - 1).unhook();
                log(Log.ERROR, "NfcProbe", "Smart hooks unavailable; manual controls retained", e);
            }
            if (BuildConfig.DEBUG) log(Log.INFO, "NfcProbe", "API 102 hooks ready; generation=" + next.generation);
        } catch (Exception | LinkageError e) {
            handles.forEach(HookHandle::unhook);
            handles.clear();
            next.gate.retire();
            next.clear();
            runtime = null;
            log(Log.ERROR, "NfcProbe", "Unsupported Xiaomi implementation", e);
        }
    }

    private void installSmart(ClassLoader loader, WalletRuntime next) throws Exception {
        Class<?> app = loader.loadClass("com.miui.tsmclient.App");
        handles.add(hook(app.getDeclaredMethod("onCreate")).intercept(chain -> {
            Object result = chain.proceed();
            if (next.gate.enter()) { try { next.smart.start((Context) chain.getThisObject()); } finally { next.gate.leave(); } }
            return result;
        }));
        // Both settings screens write through w2.m; the default-card screen can
        // bypass i5.c.d entirely. Observe the shared writer once for both modes.
        Class<?> prefs = loader.loadClass("com.miui.tsmclient.util.w2");
        handles.add(hook(prefs.getDeclaredMethod("m", Context.class, String.class, boolean.class)).intercept(chain -> {
            Object result = chain.proceed();
            String key = (String) chain.getArg(1);
            if (("key_switch_quick_pick_card".equals(key) || "key_switch_intelligent_pick_card".equals(key))
                    && next.gate.enter()) {
                try { next.smart.toggle((Context) chain.getArg(0)); }
                finally { next.gate.leave(); }
            }
            return result;
        }));
        installDefaultCardSettings(loader, next);
        Class<?> monitor = loader.loadClass("com.miui.tsmclient.service.NfcEventMonitorService");
        handles.add(hook(monitor.getDeclaredMethod("x", loader.loadClass(monitor.getName() + "$c"), Intent.class)).intercept(chain -> {
            if (!next.gate.enter()) return chain.proceed();
            try { return next.smart.suppressRfPopup(String.valueOf(chain.getArg(0)), (Intent) chain.getArg(1)) ? null : chain.proceed(); }
            finally { next.gate.leave(); }
        }));
        handles.add(hook(monitor.getDeclaredMethod("onStartCommand", Intent.class, int.class, int.class)).intercept(chain -> {
            if (next.gate.enter()) { try { next.smart.nfcIntent((Context) chain.getThisObject(), (Intent) chain.getArg(0)); } finally { next.gate.leave(); } }
            return chain.proceed();
        }));
        handles.add(hook(loader.loadClass("i5.h").getDeclaredMethod("w", Intent.class)).intercept(chain -> {
            if (!next.gate.enter()) return chain.proceed();
            try {
                Integer result = next.smart.chooseForReader(chain.getThisObject(), (Intent) chain.getArg(0));
                return result == null ? chain.proceed() : result;
            } finally { next.gate.leave(); }
        }));
        handles.add(hook(loader.loadClass("i5.h").getDeclaredMethod("z", loader.loadClass("com.miui.tsmclient.entity.CardInfo"))).intercept(chain -> {
            if (!next.gate.enter()) return null;
            try { return next.smart.deliverChoice(chain.getArg(0)) ? chain.proceed() : null; }
            finally { next.gate.leave(); }
        }));
        Class<?> hci = loader.loadClass("com.miui.tsmclient.hcievent.HciEventInfo");
        Class<?> notification = loader.loadClass("com.miui.tsmclient.util.l3");
        handles.add(hook(notification.getDeclaredMethod("f", Context.class, loader.loadClass("com.miui.tsmclient.entity.CardInfo"),
                hci, android.graphics.drawable.Icon.class)).intercept(chain -> {
            if (!next.gate.enter()) return chain.proceed();
            try {
                Object card = chain.getArg(1);
                if (!next.smart.notices.allowPublication(card, chain.getArg(2))) return null;
                Object result = chain.proceed(); next.smart.notices.published(card); return result;
            } finally { next.gate.leave(); }
        }));
        handles.add(hook(hci.getDeclaredMethod("C", boolean.class)).intercept(chain -> {
            Object result = chain.proceed();
            if (next.gate.enter()) {
                try { next.smart.explicitResult(chain.getThisObject(), (Boolean) chain.getArg(0)); }
                finally { next.gate.leave(); }
            }
            return result;
        }));
        for (String parser : List.of("com.miui.tsmclient.hcievent.d", "j6.a")) {
            handles.add(hook(loader.loadClass(parser).getDeclaredMethod("b", byte[].class, long.class, byte[].class)).intercept(chain -> {
                Object token = next.smart.parseToken((byte[]) chain.getArg(0), (byte[]) chain.getArg(2));
                Object result = chain.proceed();
                if (next.gate.enter()) {
                    try { next.smart.parsed(result, token); } finally { next.gate.leave(); }
                }
                return result;
            }));
        }
        handles.add(hook(loader.loadClass(WalletRuntime.STACK).getDeclaredMethod("onTouchEvent", android.view.MotionEvent.class)).intercept(chain -> {
            android.view.MotionEvent touch = (android.view.MotionEvent) chain.getArg(0);
            View touchedView = (View) chain.getThisObject();
            if (touch.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && touchedView.isShown()
                    && touchedView.hasWindowFocus() && next.gate.enter()) {
                try { next.smart.touched(); } finally { next.gate.leave(); }
            }
            return chain.proceed();
        }));
        installAutoSelectionGuard(loader, next);
        installSwipePage(loader, next);
        Class<?> card = loader.loadClass("com.miui.tsmclient.entity.CardInfo");
        handles.add(hook(monitor.getDeclaredMethod("A", card, hci)).intercept(chain -> {
            Object result = chain.proceed();
            if (next.gate.enter()) {
                try { next.smart.hciSwipe(chain.getArg(0), chain.getArg(1)); }
                finally { next.gate.leave(); }
            }
            return result;
        }));
        handles.add(hook(loader.loadClass("com.miui.tsmclient.aipick.SmartSelectCardCommunicateUtil").getDeclaredMethod("f", card)).intercept(chain -> {
            Object result = chain.proceed();
            if (next.gate.enter()) {
                try { next.smart.reportedSwipe(chain.getArg(0)); }
                finally { next.gate.leave(); }
            }
            return result;
        }));
    }

    private void installSwipePage(ClassLoader loader, WalletRuntime next) {
        int base = handles.size();
        try {
            Class<?> page = loader.loadClass("l7.l0");
            Class<?> list = loader.loadClass("com.miui.tsmclient.entity.SwipingCardList");
            handles.add(hook(page.getDeclaredMethod("o8",Intent.class)).intercept(chain -> {
                Object result = chain.proceed();
                if (next.gate.enter()) {
                    try { next.smart.pageIntent(chain.getThisObject(),(Intent)chain.getArg(0)); }
                    finally { next.gate.leave(); }
                }
                return result;
            }));
            handles.add(hook(page.getDeclaredMethod("a2",list)).intercept(chain -> {
                Object result = chain.proceed();
                if (next.gate.enter()) {
                    try { next.smart.pageListed(chain.getThisObject()); }
                    finally { next.gate.leave(); }
                }
                return result;
            }));
        } catch (Exception | LinkageError incompatible) {
            while (handles.size() > base) handles.remove(handles.size()-1).unhook();
            log(Log.WARN,"NfcProbe","Wallet page synchronization unavailable",incompatible);
        }
    }

    private void installDefaultCardSettings(ClassLoader loader, WalletRuntime next) throws Exception {
        // Scope only explicit settings actions. d.i()/w() also run during page
        // restoration and cannot distinguish an intentional default-card change.
        handles.add(hook(loader.loadClass("com.miui.tsmclient.ui.settings.d")
                .getDeclaredMethod("s", int.class)).intercept(chain -> {
            if (!Integer.valueOf(1).equals(chain.getArg(0)) || !next.gate.enter()) return chain.proceed();
            int depth = defaultCardSettingDepth.get(); defaultCardSettingDepth.set(depth + 1);
            try { return chain.proceed(); }
            finally {
                if (depth == 0) defaultCardSettingDepth.remove(); else defaultCardSettingDepth.set(depth);
                next.gate.leave();
            }
        }));
        handles.add(hook(loader.loadClass("com.miui.tsmclient.ui.settings.d$d")
                .getDeclaredMethod("onClick", android.content.DialogInterface.class, int.class)).intercept(chain -> {
            if (!next.gate.enter()) return chain.proceed();
            int depth = defaultCardSettingDepth.get(); defaultCardSettingDepth.set(depth + 1);
            try { return chain.proceed(); }
            finally {
                if (depth == 0) defaultCardSettingDepth.remove(); else defaultCardSettingDepth.set(depth);
                next.gate.leave();
            }
        }));
    }

    private void installAutoSelectionGuard(ClassLoader loader, WalletRuntime next) throws Exception {
        Class<?> card = loader.loadClass("com.miui.tsmclient.entity.CardInfo");
        handles.add(hook(loader.loadClass("com.miui.tsmclient.service.DaemonService").getDeclaredMethod("o", Context.class, card, boolean.class, Bundle.class)).intercept(chain -> {
            if (!next.gate.enter()) return chain.proceed();
            try {
            Context context = (Context) chain.getArg(0);
            // Argument 2 selects the landscape cache, not manual provenance.
            if (defaultCardSettingDepth.get() > 0 || !next.smart.switchOn(context)
                    || Boolean.TRUE.equals(chain.getArg(2))) return chain.proceed();
            Object replacement = next.smart.replacement(context);
            if (replacement == null) return null; // no original auto-strategy write when evidence is insufficient
            return chain.proceed(new Object[]{context, replacement, false, chain.getArg(3)});
            } finally { next.gate.leave(); }
        }));
    }

    @Override public boolean onHotReloading(HotReloadingParam param) {
        if(readerRole) {
            if (readerRuntime != null && !readerRuntime.retire()) return false;
            Reflect.clear(); return true;
        }
        if (systemRole) {
            synchronized (this) {
            if (systemEnvironment != null && !systemEnvironment.retire()) return false;
            if (wifiRequestProbe != null) wifiRequestProbe.close();
            wifiRequestProbe = null;
            systemRetired = true;
            if (powerShortcut != null) powerShortcut.close();
            powerShortcut = null;
            if (bootstrap != null) bootstrap.removeCallbacks(bootstrapTask);
            Bundle state = new Bundle(); state.putBoolean("system", true); param.setSavedInstanceState(state);
            systemEnvironment = null; Reflect.clear(); return true;
            }
        }
        WalletRuntime old = runtime;
        if (old != null && !old.gate.retireWhen(old.smart::canReload)) return false;
        if (old != null) old.clear();
        // Pending smart timers are cancelled; receivers and module threads are removed before replacement.
        runtime = null;
        Reflect.clear();
        return true;
    }

    @Override public void onHotReloaded(HotReloadedParam param) {
        selectProcess(param);
        if (!systemRole && !walletRole && !daemonRole && !readerRole) {
            param.getOldHookHandles().forEach(HookHandle::unhook);
            return;
        }
        if(readerRole) {
            ClassLoader loader=null;
            for (HookHandle handle : param.getOldHookHandles()) {
                Class<?> owner = handle.getExecutable().getDeclaringClass();
                if (owner.getName().equals("com.android.nfc.dhimpl.NativeNfcManager")) loader = owner.getClassLoader();
            }
            if (loader == null) try {
                Object app = Reflect.call(Class.forName("android.app.ActivityThread"), "currentApplication");
                if (app instanceof Context context) loader = context.getClassLoader();
            } catch (Exception e) { log(Log.WARN, "NfcProbe", "Cannot resolve NFC application loader", e); }
            param.getOldHookHandles().forEach(HookHandle::unhook);
            if(loader!=null) installReader(loader);return;
        }
        if (param.isSystemServer()) {
            systemRole = true;
            ClassLoader systemLoader = param.getOldHookHandles().isEmpty() ? ClassLoader.getSystemClassLoader()
                : param.getOldHookHandles().get(0).getExecutable().getDeclaringClass().getClassLoader();
            param.getOldHookHandles().forEach(HookHandle::unhook);
            installSystem(systemServiceLoader(systemLoader), true); return;
        }
        ClassLoader loader = null;
        for (HookHandle handle : param.getOldHookHandles()) {
            Class<?> cls = handle.getExecutable().getDeclaringClass();
            if (cls.getName().startsWith(Contract.WALLET + ".")) loader = cls.getClassLoader();
        }
        param.getOldHookHandles().forEach(HookHandle::unhook);
        if (loader != null) {
            install(loader);
            try {
                Object application = Reflect.call(Class.forName("android.app.ActivityThread"), "currentApplication");
                if (walletRole && application instanceof Context c && runtime != null) runtime.smart.start(c);
            } catch (Exception e) { log(Log.WARN, "NfcProbe", "Reopen wallet to initialize smart coordinator"); }
        }
        else log(Log.ERROR, "NfcProbe", "Reload has no host classloader; reopen wallet process");
    }
}
