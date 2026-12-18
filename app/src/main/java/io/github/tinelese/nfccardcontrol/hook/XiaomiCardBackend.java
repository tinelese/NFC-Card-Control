package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.Contract;
import java.util.concurrent.*;

/** Uses the same service and AIDL interface as Xiaomi's f2 connection; no private constructor. */
final class XiaomiCardBackend implements ActivationController.Backend {
    private final Context context;
    private final ClassLoader loader;
    private final WalletRuntime runtime;
    XiaomiCardBackend(Context context, ClassLoader loader, WalletRuntime runtime) {
        this.context = context.getApplicationContext(); this.loader = loader; this.runtime = runtime;
    }
    @Override public ActivationController.Session connect(String aid) throws Exception {
        Object card = runtime.findCard(context, aid);
        if (!eligible(card)) throw new SecurityException("此卡需使用小米原生验证流程");
        Connection connection = new Connection();
        Intent intent = new Intent().setClassName(Contract.WALLET, Contract.WALLET + ".service.InternalDaemonService");
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            if (power != null) {
                connection.wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NfcCardControl:Activation");
                connection.wake.acquire(30000);
            }
            connection.bound = context.bindService(intent, Context.BIND_AUTO_CREATE, Runnable::run, connection);
            if (!connection.bound) throw new IllegalStateException("bindService 返回 false");
            if (!connection.ready.await(5, TimeUnit.SECONDS)) throw new TimeoutException("卡片服务连接超时");
            IBinder binder = connection.binder;
            if (binder == null || !binder.isBinderAlive()) throw new IllegalStateException("卡片服务 Binder 不可用");
            Class<?> stub = loader.loadClass("com.miui.tsmclient.service.a2$a");
            Class<?> api = loader.loadClass("com.miui.tsmclient.service.a2");
            Object service = Reflect.call(stub, "d4", new Class<?>[]{IBinder.class}, binder);
            return new ActivationController.Session() {
                private long executionRevision = -1;
                private boolean syncWallet(Bundle result, long observedRevision) throws Exception {
                    Object card = runtime.findCard(context, aid);
                    if (!eligible(card)) return false;
                    Class<?> prefs = loader.loadClass("com.miui.tsmclient.util.w2");
                    return runtime.smart.updateCacheIfCurrent(aid, observedRevision, executionRevision, () -> {
                        Reflect.call(prefs, "v",new Class<?>[]{Context.class,
                            loader.loadClass("com.miui.tsmclient.entity.CardInfo"),boolean.class},context,card,false);
                        // SwipingCardList and the daemon use the presenter's last-used
                        // entries even when the RF default is already correct.
                        try {
                            String id = (String)Reflect.call(card,"getCardId");
                            if (id == null || id.isBlank()) return;
                            String category = (Boolean)Reflect.call(card,"isTransCard")
                                ? "key_last_transit_card" : "key_last_mifare_card";
                            updateRecent(prefs,category,aid);
                            updateRecent(prefs,"key_last_card",id);
                            result.putBoolean("recentCardSynced",true);
                        } catch (Exception | LinkageError unsupported) {
                            result.putString("recentCardWarning",unsupported.getClass().getSimpleName());
                        }
                    });
                }
                private void updateRecent(Class<?> prefs,String key,String value) throws Exception {
                    Class<?>[] signature = {Context.class,String.class,String.class};
                    if (!value.equals(Reflect.call(prefs,"j",signature,context,key,"")))
                        Reflect.call(prefs,"r",signature,context,key,value);
                }
                @Override public boolean activate() throws Exception {
                    return activate(() -> true);
                }
                @Override public boolean activate(java.util.function.BooleanSupplier permitted) throws Exception {
                    if (!binder.isBinderAlive()) throw new DeadObjectException();
                    // Revalidate the native card object at execution time, including secure-card flags.
                    Object latest = runtime.findCard(context, aid);
                    if (!eligible(latest)) throw new SecurityException("卡片已变为不可独立激活");
                    Intent request = new Intent().putExtra("card_info", (Parcelable) latest)
                        .putExtra("guardRF", true).putExtra("extra_time", System.currentTimeMillis());
                    java.lang.reflect.Method method = api.getMethod("o3", Intent.class);
                    executionRevision = runtime.smart.cardState().revision();
                    if (!permitted.getAsBoolean()) throw new ActivationController.NotExecuted();
                    return (Boolean) method.invoke(service, request);
                }
                @Override public Bundle verify() {
                    SmartCoordinator.PopupStamp popup = runtime.smart.popupStamp();
                    long observedRevision = runtime.smart.cardState().revision();
                    Bundle result = new Bundle(); runtime.readChip(context, aid, result);
                    result.putLong("popupObservationRevision", popup.revision()); result.putLong("popupObservationAt", popup.at());
                    result.putLong("observedCardRevision", observedRevision);
                    result.putBoolean("observationCurrent", runtime.smart.observationCurrent(aid, observedRevision, executionRevision));
                    if ("ACTIVATED".equals(result.getString("chipState"))) try {
                        boolean synced = syncWallet(result,observedRevision);
                        result.putBoolean("walletCacheUpdated", synced);
                        if (!synced) result.putBoolean("observationCurrent", false);
                    } catch (Exception e) { result.putString("cacheWarning", ActivationController.describe(e)); }
                    return result;
                }
                @Override public boolean avoidChipRead() { return runtime.smart.rfBusy(); }
                @Override public Bundle observe() throws Exception {
                    Bundle result = new Bundle();
                    SmartCoordinator.PopupStamp popup = runtime.smart.popupStamp();
                    result.putLong("popupObservationRevision", popup.revision()); result.putLong("popupObservationAt", popup.at());
                    long observedRevision = runtime.smart.cardState().revision();
                    result.putLong("observedCardRevision", observedRevision);
                    // This is the daemon's cross-process Settings record, not a second SE session.
                    String record = android.provider.Settings.Secure.getString(context.getContentResolver(), "TSM_CARD_ACTIVATE_RECORD");
                    String recordedAid = record == null ? "" : record.split(",", -1)[0];
                    result.putString("activationRecordAid", recordedAid);
                    result.putBoolean("nativeRecordMatches", aid.equalsIgnoreCase(recordedAid));
                    result.putLong("nativeRecordAt", SystemClock.elapsedRealtime());
                    result.putBoolean("observationCurrent", runtime.smart.observationCurrent(aid, observedRevision, executionRevision));
                    if (aid.equalsIgnoreCase(recordedAid)) {
                        boolean synced = syncWallet(result,observedRevision);
                        result.putBoolean("walletCacheUpdated", synced);
                        if (!synced) result.putBoolean("observationCurrent", false);
                    }
                    return result;
                }
                @Override public void close() { connection.close(); }
            };
        } catch (Exception | LinkageError e) { connection.close(); throw e; }
    }
    static boolean eligible(Object card) throws Exception {
        return !(Boolean) Reflect.call(card, "isSecure") && !(Boolean) Reflect.call(card, "isKeepActivated")
            && (Boolean) Reflect.call(card, "isCanSwipe")
            && supportedCardType(card);
    }
    static boolean supportedCardType(Object card) throws Exception {
        return (Boolean) Reflect.call(card, "isMiFareCard") || (Boolean) Reflect.call(card, "isTransCard");
    }
    private final class Connection implements ServiceConnection {
        final CountDownLatch ready = new CountDownLatch(1);
        volatile IBinder binder;
        boolean bound;
        PowerManager.WakeLock wake;
        @Override public void onServiceConnected(ComponentName name, IBinder value) { binder = value; ready.countDown(); }
        @Override public void onServiceDisconnected(ComponentName name) { binder = null; ready.countDown(); }
        @Override public void onBindingDied(ComponentName name) { binder = null; ready.countDown(); }
        @Override public void onNullBinding(ComponentName name) { ready.countDown(); }
        void close() {
            if (bound) { bound = false; try { context.unbindService(this); } catch (RuntimeException ignored) {} }
            if (wake != null && wake.isHeld()) wake.release();
        }
    }
}
