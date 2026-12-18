package io.github.tinelese.nfccardcontrol.hook;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.bluetooth.le.ScanResult;
import android.content.*;
import android.location.*;
import android.net.Uri;
import android.net.wifi.*;
import android.os.*;
import android.os.Process;
import android.telephony.TelephonyManager;
import android.telephony.CellInfo;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import io.github.tinelese.nfccardcontrol.core.ScanPolicy;
import io.github.tinelese.nfccardcontrol.core.RadioCache;
import io.github.tinelese.nfccardcontrol.core.RadioIdentity;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import io.github.tinelese.nfccardcontrol.core.IpcReceivers;
import java.util.*;
import java.util.function.Predicate;

/** Only serves signed module requests. Never changes device-wide radio or location settings. */
@SuppressLint("MissingPermission")
final class SystemEnvironment {
    final ReloadGate gate = new ReloadGate();
    private final Context context;
    private final WifiRequestProbe wifiRequestProbe;
    private final WifiSingleScan wifiSingleScan;
    private long wifiDirectOwner = -1;
    private long wifiDirectWatermarkMicros = -1, wifiDirectWatermarkExpiresAt = -1;
    private long wifiOffMicros = -1;
    private boolean wifiDirectActive, wifiDirectAccepted, wifiDirectHasActiveConsumer;
    private long wifiDirectWindowDeadline = -1;
    private String wifiRequestChannel = "unresolved";
    private String wifiRequestPower = "unknown";
    private List<android.net.wifi.ScanResult> wifiDirectResultsPending;
    private long wifiDirectResultsPendingOwner = -1;
    private Runnable wifiMaintenanceTask;
    private long wifiMaintenanceDeadline = -1;
    private Bundle wifiPlatformState = new Bundle();
    private String wifiPlatformPreviousTrace = "";
    private long wifiPlatformEpoch, wifiPlatformActiveRequestSeq = -1;
    private final Object wifiPlatformQueueLock = new Object();
    private final LinkedHashMap<Long, Bundle> wifiPlatformUpdates = new LinkedHashMap<>();
    private Runnable wifiPlatformFlush;
    private final HandlerThread thread = new HandlerThread("NfcEnvironment", Process.THREAD_PRIORITY_BACKGROUND);
    private final Handler handler;
    private BluetoothLeScanner scanner;
    private volatile boolean scanning;
    private volatile long scanStarted;
    private volatile long scanWindowStarted = -1;
    private PowerManager.WakeLock scanWake;
    private long lastRequest = -1;
    private final RadioCache bleCache = new RadioCache();
    private ResultReceiver budget;
    private int budgetProtocol;
    private volatile boolean budgetPending;
    private long budgetSerial, budgetDeadline = -1;
    private volatile long scanSerial;
    private Runnable budgetTimeout;
    private Runnable wifiTimeout, wifiRetryTask, wifiResumeTask, cellTimeout, scanTimeout, bleFlushTask;
    private Runnable activeCollectionTask;
    private boolean activeCollectionPending;
    private boolean wifiCompletionPending;
    private Boolean bleLegacyOnly;
    // Optional address filters come from normal context reads, never a Binder query
    // on the time-critical scanner startup path. They are not learning observations.
    private List<String> bondedFilterAddresses = List.of();
    private List<ScanFilter> cachedAdvertisementFilters;
    private long passiveReads, sensorCacheHits, bleCacheHits, scanStarts, scanDurationMs, scanFailures;
    private long activeRequests;
    private long activeRequestedAt = -1;
    private volatile long bleFirstResultAt = -1;
    private String lastActiveStatus = "尚未收到主动采集请求";
    private long wifiRequestAt = -1, wifiAttemptAt = -1, wifiRequests, wifiAccepted, wifiTicket;
    private long wifiActiveRequests, wifiActiveAccepted, wifiPrewarmAccepted, wifiRejected;
    private String wifiRequestState = "idle", wifiRequestError = "";
    private int wifiFilteredStale, wifiFilteredInvalid, wifiFilteredWeak;
    private int wifiFilteredExpired, wifiFilteredFuture, wifiFilteredNonpositive;
    private long wifiRawTimestampMin = -1, wifiRawTimestampMax = -1;
    private long wifiReadStartedAt = -1, wifiReadCompletedAt = -1;
    private long wifiClockUptimeAt = -1, wifiClockElapsedAt = -1;
    private static final long WIFI_PREWARM_COOLDOWN_MS = 20000, WIFI_PREWARM_FRESH_MS = 5000;
    private static final long WIFI_REQUEST_WINDOW_MS = 6000, WIFI_ACTIVE_RETRY_DELAY_MS = 750;
    private static final long WIFI_DIRECT_RETRY_DELAY_MS = 300;
    private long wifiPendingDeadline = -1, wifiActiveWindowDeadline = -1, wifiActiveWindowSerial;
    // One allowance per original active window; completion/cancellation never refunds it.
    private boolean wifiActiveRetrySpent;
    private long wifiRetryableFailureAt = -1;
    private String wifiScheduling = "idle";
    private boolean wifiPrewarmAllowed;
    private long wifiPrewarmRevision = -1;
    private long radioCommandRevision = -1;
    private long wifiPrewarmAt = -1, wifiPrewarms, wifiBroadcastAt = -1, wifiReadAt = -1;
    private boolean wifiResultsUpdated;
    private String wifiRequestReason = "";
    private boolean wifiPending;
    private String wifiScanStatus = "尚未请求Wi-Fi更新";
    private String wifiObservationState = "idle", bleObservationState = "idle";
    private List<WifiObservation> cachedWifi = List.of();
    private String cachedWifiPriority = "";
    private long oldestCachedWifiAt = Long.MAX_VALUE, newestCachedWifiAt = -1;
    private final Map<String, Integer> ble = new HashMap<>();
    private final Map<String, Long> bleTimes = new HashMap<>();
    private final Set<String> bleWindowKeys = new HashSet<>();
    private final Map<String, BleDetail> bleDetails = new HashMap<>();
    private final Map<String, BleDetail> cachedBleDetails = new HashMap<>();
    /** Owns a completed row; new measurements replace the object and no mutable row escapes. */
    private static final class BleDetail {
        private final Bundle values;
        private BleDetail(Bundle completed) { values = completed; }
        private boolean matches(long at, String measurement) {
            return RawEnvironmentDetails.matches(values, at, measurement);
        }
        private Bundle copy() { return RawEnvironmentDetails.copyRow(values); }
    }
    private final Map<String, String> bleAliases = new HashMap<>();
    private Map<String, String> cachedBleAliases = Map.of();
    private static final ParcelUuid EDDYSTONE_UUID = ParcelUuid.fromString("0000feaa-0000-1000-8000-00805f9b34fb");
    private final String measurementSession = UUID.randomUUID().toString();
    private final long collectorStartedAt = SystemClock.elapsedRealtime();
    private volatile long wifiScanGeneration, bleScanGeneration, wifiConnectionGeneration;
    private long cachedBleGeneration;
    private long newestWifiTimestamp = -1, measuredBleSerial = -1;
    private String connectedWifi = "";
    private boolean bleFlushScheduled;
    private Bundle packet = new Bundle();
    private ResultReceiver reply;
    private boolean retired;
    private final CellSubscriptions cellSubscriptions;
    private record CellUpdate(CellSubscriptions.Owner owner, long serial, long deadline) {}
    private final Map<CellSubscriptions.Owner, CellUpdate> cellUpdates = new LinkedHashMap<>();
    private long cellUpdateAt = -1, cellUpdateSerial, cellCallbacks, cellTimeoutDeadline = -1;
    private boolean cellUpdatePending;
    private String cellUpdateStatus = "尚未请求";
    private boolean passiveRegistered;
    private Runnable passiveRetry;
    private String passiveError = "";
    private long passiveGeneration;
    private final BroadcastReceiver passiveReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            long generation = passiveGeneration;
            if (reply != null) post(() -> handlePassive(intent, generation), 0);
        }
    };
    private void handlePassive(Intent intent, long generation) {
        if (reply == null || generation != passiveGeneration) return;
        if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
            pauseWifiPreparation(); return;
        }
        if (PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED.equals(intent.getAction())) {
            if (!wifiPreparationPowerAllowed()) pauseWifiPreparation();
            else scheduleWifiMaintenance(1000);
            return;
        }
        if (Intent.ACTION_SCREEN_ON.equals(intent.getAction()) || Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
            prewarmWifi(Intent.ACTION_SCREEN_ON.equals(intent.getAction()) ? "screen-on" : "user-present");
            return;
        }
        if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())) {
            boolean updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false);
            wifiBroadcastAt = SystemClock.elapsedRealtime(); wifiResultsUpdated = updated;
            expireWifiRequest(wifiBroadcastAt);
            // Device-wide broadcasts have no request ID. In particular, a delayed
            // failure must not cancel a newer accepted request or release another scan.
            wifiScanStatus = updated
                ? "Wi-Fi结果已更新" : "Wi-Fi未更新，保留原始数据年龄";
            if (!updated) wifiObservationState = wifiPending ? "pending" : "unavailable";
            if (activeCollectionPending && budgetPending) {
                wifiCompletionPending |= updated;
                push(packet); return;
            }
            Bundle signals = packet.getBundle("signals"), times = packet.getBundle("signalTimes");
            signals = signals == null ? new Bundle() : new Bundle(signals);
            times = times == null ? new Bundle() : new Bundle(times);
            long now = SystemClock.elapsedRealtime();
            readWifi(packet, signals, times, now, updated);
            packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
            // Refresh the envelope only; each signal still carries its own observation timestamp.
            packet.putLong("at", SystemClock.elapsedRealtime());
            push(packet);
        } else {
            // Actual state changes must bypass the unchanged-read cache.
            String previousWifi = connectedWifi;
            boolean wasWifiEnabled = packet.getBoolean("wifiEnabled");
            lastRequest = -1;
            int wifiState = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN);
            if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(intent.getAction())
                    && (wifiState == WifiManager.WIFI_STATE_DISABLED || wifiState == WifiManager.WIFI_STATE_DISABLING)) {
                invalidateWifi();
            }
            int bluetoothState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())
                    && (bluetoothState == BluetoothAdapter.STATE_OFF || bluetoothState == BluetoothAdapter.STATE_TURNING_OFF)) {
                invalidateBluetooth();
            }
            if (activeCollectionPending && budgetPending) invalidateDeferredState(intent);
            collect(false, true);
            if (WifiManager.NETWORK_STATE_CHANGED_ACTION.equals(intent.getAction()) && !previousWifi.equals(connectedWifi))
                prewarmWifi("wifi-network");
            else if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(intent.getAction()) && packet.getBoolean("wifiEnabled")
                    && (!wasWifiEnabled || wifiState == WifiManager.WIFI_STATE_ENABLED
                        && intent.getIntExtra(WifiManager.EXTRA_PREVIOUS_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN)
                            == WifiManager.WIFI_STATE_ENABLING))
                prewarmWifi("wifi-enabled");
        }
    }
    private void invalidateDeferredState(Intent intent) {
        String action = intent.getAction();
        if (LocationManager.MODE_CHANGED_ACTION.equals(action)) {
            // The state broadcast is enough to invalidate the old position. Do not
            // block the pending grant with a LocationManager/cache query.
            packet.remove("location"); packet.remove("locationReceivedAt"); packet.remove("locationError");
            if (intent.hasExtra(LocationManager.EXTRA_LOCATION_ENABLED))
                packet.putBoolean("locationEnabled", intent.getBooleanExtra(LocationManager.EXTRA_LOCATION_ENABLED, false));
            else packet.remove("locationEnabled");
        } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
            BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
            String address = device == null ? "" : RadioIdentity.mac(device.getAddress());
            dropSignals(key -> key.startsWith("c:") && (address.isEmpty() || key.equals("c:" + address)));
        } else if (WifiManager.NETWORK_STATE_CHANGED_ACTION.equals(action)) {
            Bundle signals = packet.getBundle("signals"), sampled = packet.getBundle("sampledSignals");
            Set<String> obsolete = new HashSet<>();
            if (signals != null) for (String key : signals.keySet())
                if (key.startsWith("w:") && (sampled == null || !sampled.getBoolean(key))) obsolete.add(key);
            dropSignals(obsolete::contains);
            Bundle aliases = packet.getBundle("wifiAliases");
            if (aliases != null) {
                aliases = new Bundle(aliases); aliases.keySet().removeAll(obsolete); packet.putBundle("wifiAliases", aliases);
            }
            // Keep the generation anchor: an unqualified state notification alone
            // must not manufacture a new independent Wi-Fi connection measurement.
            packet.remove("wifiConnectionObservedAt");
        } else if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(action)
                && intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN) == WifiManager.WIFI_STATE_ENABLED) {
            packet.putBoolean("wifiEnabled", true);
        }
        packet.putLong("at", SystemClock.elapsedRealtime());
    }
    private void dropSignals(Predicate<String> obsolete) {
        for (String name : List.of("signals", "signalTimes", "signalMeasurements", "sampledSignals", "signalDetails")) {
            Bundle old = packet.getBundle(name);
            if (old == null) continue;
            Bundle filtered = new Bundle(old); filtered.keySet().removeIf(obsolete);
            packet.putBundle(name, filtered);
        }
        Bundle witness = packet.getBundle("wifiScanWitness");
        if (witness != null && witness.get("key") instanceof String key && obsolete.test(key))
            packet.remove("wifiScanWitness");
    }
    private void invalidateWifi() {
        stopWifiPreparation();
        wifiOffMicros = SystemClock.elapsedRealtimeNanos() / 1000;
        setCachedWifi(List.of(), ""); connectedWifi = ""; wifiCompletionPending = false;
        wifiDirectWatermarkMicros = wifiDirectWatermarkExpiresAt = -1;
        resetWifiReadDiagnostics();
        wifiObservationState = "disabled";
        wifiScanStatus = "Wi-Fi关闭或不可用";
        dropSignals(key -> key.startsWith("w:"));
        packet.putBundle("wifiAliases", new Bundle());
        packet.remove("wifiScanWitness");
        packet.putBoolean("wifiEnabled", false);
        packet.putInt("wifiScanReceived", 0); packet.putInt("wifiScanUsable", 0);
        packet.putInt("wifiScanEligible", 0); packet.putInt("wifiScanOmitted", 0);
        for (String name : List.of("wifiConnectionObservedAt", "wifiScanCompletedAt", "wifiError", "wifiConnectionError"))
            packet.remove(name);
        // A state change advances the envelope, never any remaining radio measurement.
        packet.putLong("at", SystemClock.elapsedRealtime());
    }
    private void invalidateBluetooth() {
        stopScan(); scanSerial++; revokeBudget();
        setBondedFilterAddresses(List.of());
        bleCache.clear(); cachedBleAliases = Map.of(); cachedBleDetails.clear();
        synchronized (ble) { ble.clear(); bleTimes.clear(); bleAliases.clear(); bleDetails.clear(); bleWindowKeys.clear(); }
        dropSignals(key -> key.startsWith("b:") || key.startsWith("c:"));
        packet.putBundle("bleAliases", new Bundle()); packet.putBoolean("bluetoothEnabled", false);
        bleObservationState = "disabled";
        resumeActiveCollection();
    }
    private void monitorCells() {
        cellSubscriptions.monitor();
    }
    private void stopCells() {
        cancel(cellTimeout); cellTimeout = null; cellTimeoutDeadline = -1;
        cellUpdates.clear(); cellUpdateSerial++; cellUpdatePending = false; cellUpdateAt = -1;
        cellSubscriptions.stop();
    }
    private void cellsChanged(String source, boolean measurement) {
        if (reply == null) return;
        if (cellUpdates.entrySet().removeIf(entry -> !cellSubscriptions.current(entry.getKey()))) {
            scheduleCellTimeout(); cellUpdateStatus = "部分请求所属订阅已移除或变更";
        }
        long now = SystemClock.elapsedRealtime();
        if (measurement) cellCallbacks++;
        Bundle signals = packet.getBundle("signals"), times = packet.getBundle("signalTimes");
        signals = signals == null ? new Bundle() : new Bundle(signals); times = times == null ? new Bundle() : new Bundle(times);
        Set<String> previousCells = servingCellKeys(signals, packet.getBundle("signalDetails"));
        cellSubscriptions.read(signals, times, packet, now, false);
        packet.putString("cellEvent", source);
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
        // The broker expires envelopes separately from each radio's measurement age.
        packet.putLong("at", SystemClock.elapsedRealtime());
        push(packet);
        // Serving-cell changes are an existing movement opportunity. Neighbor-list churn,
        // repeated RSSI callbacks, initial inventory and empty/error responses are not.
        Set<String> currentCells = servingCellKeys(signals, packet.getBundle("signalDetails"));
        if (measurement && !previousCells.isEmpty() && !currentCells.isEmpty() && !previousCells.equals(currentCells))
            prewarmWifi("cell-change");
    }
    private static Set<String> servingCellKeys(Bundle signals, Bundle details) {
        Set<String> keys = new HashSet<>();
        if (signals != null && details != null) for (String key : signals.keySet()) if (key.startsWith("t:")) {
            Bundle row = details.getBundle(key);
            if (row != null && "true".equals(row.getString("registered"))) keys.add(key);
        }
        return keys;
    }
    private void requestCellsIfMissing() {
        long now = SystemClock.elapsedRealtime();
        List<CellSubscriptions.Owner> requestedOwners = cellSubscriptions.missing(now, cellUpdates.keySet());
        if (requestedOwners.isEmpty()) return;
        cellUpdateStatus = "请求 " + requestedOwners.size() + " 个缺失订阅";
        for (CellSubscriptions.Owner owner : requestedOwners) {
            if (!cellSubscriptions.current(owner) || cellUpdates.containsKey(owner)) continue;
            cellUpdateAt = SystemClock.elapsedRealtime();
            CellUpdate request = new CellUpdate(owner, ++cellUpdateSerial, cellUpdateAt + 4000);
            cellUpdates.put(owner, request); scheduleCellTimeout();
            try {
                owner.phone.requestCellInfoUpdate(command -> handler.post(command), new TelephonyManager.CellInfoCallback() {
                @Override public void onCellInfo(List<CellInfo> cells) {
                    List<CellInfo> copy = cells == null ? null : new ArrayList<>(cells);
                    deliverCellReply(() -> {
                        if (!ownsCellUpdate(request) || reply == null) return;
                        cellUpdates.remove(owner); scheduleCellTimeout();
                        cellUpdateStatus = "订阅 " + owner.subscriptionId() + " 更新已应答";
                        cellSubscriptions.accept(owner, copy, "主动更新回调");
                    });
                }
                @Override public void onError(int code, Throwable detail) {
                    deliverCellReply(() -> {
                        if (!ownsCellUpdate(request)) return;
                        cellUpdates.remove(owner); scheduleCellTimeout();
                        cellUpdateStatus = "订阅 " + owner.subscriptionId() + " 更新错误 " + code
                            + (detail == null ? "" : "：" + error(detail)); push(packet);
                    });
                }
                });
            } catch (RuntimeException e) {
                cellUpdates.remove(owner, request); scheduleCellTimeout();
                cellUpdateStatus = "订阅 " + owner.subscriptionId() + " 更新不可用：" + error(e);
            }
        }
    }
    private boolean ownsCellUpdate(CellUpdate request) {
        return cellUpdates.get(request.owner()) == request && cellSubscriptions.current(request.owner());
    }
    private void deliverCellReply(Runnable task) {
        // Telephony already dispatched onto this handler. Reposting would move an on-time
        // reply behind an overdue timeout when a Binder cache read briefly blocks the looper.
        if (Looper.myLooper() == handler.getLooper()) runGuarded(task);
        else post(task, 0);
    }
    private void scheduleCellTimeout() {
        cellUpdatePending = !cellUpdates.isEmpty();
        if (!cellUpdatePending) {
            cancel(cellTimeout); cellTimeout = null; cellTimeoutDeadline = -1; return;
        }
        long deadline = cellUpdates.values().stream().mapToLong(CellUpdate::deadline).min().orElseThrow();
        // Do not requeue another owner's already-due timeout behind a late callback.
        if (cellTimeout != null && cellTimeoutDeadline == deadline) return;
        cancel(cellTimeout); cellTimeoutDeadline = deadline;
        cellTimeout = post(() -> {
            cellTimeout = null; cellTimeoutDeadline = -1;
            long now = SystemClock.elapsedRealtime();
            boolean expired = cellUpdates.entrySet().removeIf(entry -> entry.getValue().deadline() <= now);
            scheduleCellTimeout();
            if (expired) { cellUpdateStatus = "部分订阅更新4秒未应答"; push(packet); }
        }, Math.max(0, deadline - SystemClock.elapsedRealtime()));
    }
    private static String error(Throwable e) { return e.getClass().getSimpleName(); }
    private Bundle connection() {
        Bundle data = new Bundle();
        data.putBoolean("collectorConnected", true);
        data.putString("collectorVersion", io.github.tinelese.nfccardcontrol.BuildConfig.VERSION_NAME);
        data.putString("collectorSession", measurementSession); data.putLong("collectorStartedAt", collectorStartedAt);
        data.putInt("collectorUid", Process.myUid()); data.putInt("collectorPid", Process.myPid());
        StringBuilder permissions = new StringBuilder();
        for (String name : List.of("ACCESS_WIFI_STATE", "CHANGE_WIFI_STATE", "NETWORK_SETTINGS", "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "ACCESS_FINE_LOCATION", "READ_PHONE_STATE"))
            permissions.append(name).append("=").append(context.checkSelfPermission("android.permission." + name) == android.content.pm.PackageManager.PERMISSION_GRANTED ? "granted" : "denied").append(" ");
        data.putString("collectorPermissions", permissions.toString());
        return data;
    }
    private volatile ScanCallback callback;
    private ScanCallback scanCallback(long owner) { return new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) {
            if (owner != scanSerial || !scanning || !gate.enter()) return;
            try {
                if (owner != scanSerial || !scanning || r == null || r.getRssi() < -90 || r.getRssi() >= 0 || r.getDevice() == null
                    || r.getTimestampNanos() / 1000000 < scanStarted) return;
                long at = r.getTimestampNanos() / 1000000;
                if (at > SystemClock.elapsedRealtime()) return;
                String address = r.getDevice().getAddress(), macKey = RadioIdentity.bluetoothKey(address);
                if (macKey.isEmpty()) return;
                ScanRecord record = r.getScanRecord();
                byte[] apple = record == null ? null : record.getManufacturerSpecificData(0x004c);
                byte[] eddystone = record == null ? null : record.getServiceData(EDDYSTONE_UUID);
                String beacon = RadioIdentity.advertisedBeacon(apple, eddystone);
                String identity = beacon.isEmpty() ? macKey : beacon;
                synchronized (ble) {
                    if (owner != scanSerial || !scanning || at < scanStarted) return;
                    long window = scanWindowStarted;
                    if (window >= 0 && at - window >= ScanPolicy.WINDOW_MS) return;
                    String previous = bleAliases.getOrDefault(macKey, macKey);
                    // A scan response may omit its earlier beacon payload; do not create a second MAC feature.
                    String key = identity.equals(macKey) || previous.startsWith("b:ibeacon:") && identity.startsWith("b:eddystone:")
                        ? previous : identity;
                    if (at < bleTimes.getOrDefault(previous, -1L) || at < bleTimes.getOrDefault(key, -1L)) return;
                    if (key.equals(previous) && at == bleTimes.getOrDefault(key, -1L)
                            && Integer.valueOf(r.getRssi()).equals(ble.get(key))) return;
                    if (!key.equals(macKey) && !bleAliases.containsKey(macKey) && bleAliases.size() >= 128) return;
                    // A rotating address can later advertise a different beacon. Other addresses
                    // may still represent the old identity and its original measurement.
                    if (!key.equals(previous) && (previous.equals(macKey) || bleAliases.entrySet().stream()
                            .noneMatch(entry -> !entry.getKey().equals(macKey) && entry.getValue().equals(previous)))) {
                        ble.remove(previous); bleTimes.remove(previous); bleDetails.remove(previous); bleWindowKeys.remove(previous);
                    }
                    if (ble.size() >= 32 && !ble.containsKey(key)) {
                        // Old cache entries must not consume every slot of a new measurement window.
                        String victim = bleTimes.entrySet().stream().filter(entry -> !bleWindowKeys.contains(entry.getKey()))
                            .min(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
                        if (victim == null) {
                            victim = ble.entrySet().stream().min(Map.Entry.<String,Integer>comparingByValue()
                                .thenComparing(Map.Entry.comparingByKey())).orElseThrow().getKey();
                            if (ble.get(victim) >= r.getRssi()) return;
                        }
                        ble.remove(victim); bleTimes.remove(victim); bleDetails.remove(victim); bleWindowKeys.remove(victim);
                        bleAliases.values().removeAll(java.util.Collections.singleton(victim));
                    }
                    if (!key.equals(macKey)) bleAliases.put(macKey, key);
                    ble.put(key, r.getRssi()); bleTimes.put(key, at);
                    if (bleFirstResultAt < 0) bleFirstResultAt = at;
                    bleWindowKeys.add(key);
                    Bundle detail = bluetoothDetails(r.getDevice(), address, record, key, at, measurementSession + ":ble:" + at);
                    if (!beacon.isEmpty()) putBeaconDetails(detail, beacon, apple, eddystone);
                    bleDetails.put(key, new BleDetail(detail));
                    if (measuredBleSerial != scanSerial) {
                        measuredBleSerial = scanSerial; bleScanGeneration++;
                    }
                    if (!bleFlushScheduled) {
                        bleFlushScheduled = true; long ticket = scanSerial;
                        bleFlushTask = post(() -> { if (ticket != scanSerial || !scanning) return;
                            synchronized (ble) { bleFlushTask = null; bleFlushScheduled = false; }
                            mergeBle(); push(packet);
                        }, 75);
                    }
                }
            } catch (RuntimeException ignored) {} finally { gate.leave(); }
        }
        @Override public void onBatchScanResults(List<ScanResult> results) {
            if (results != null) for (ScanResult result : results) onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, result);
        }
        @Override public void onScanFailed(int errorCode) {
            if (owner != scanSerial || !scanning) return;
            post(() -> {
                if (owner != scanSerial || !scanning) return;
                scanFailures++; stopScan(); scanSerial++; mergeBle(); bleObservationState = "failed";
                packet.putString("bleError", "SCAN_FAILED_" + errorCode); push(packet);
            }, 0);
        }
    }; }
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (intent.getBooleanExtra("prewarmConfig", false)) {
                post(() -> {
                    if (applyPrewarmConfig(intent) && wifiPrewarmAllowed)
                        scheduleWifiMaintenance(WIFI_PREWARM_COOLDOWN_MS);
                }, 0);
                return;
            }
            if (intent.getBooleanExtra("clear", false)) {
                post(() -> {
                    if (!acceptRadioCommand(intent)) return;
                    applyPrewarmConfig(intent);
                    clearWifiPlatformProbe(false);
                    stopScan(); scanSerial++; revokeBudget();
                    cancel(activeCollectionTask); activeCollectionTask = null; activeCollectionPending = false; wifiCompletionPending = false;
                    stopWifiPreparation(); wifiRequestAt = wifiAttemptAt = -1;
                    wifiPrewarmAt = wifiBroadcastAt = wifiReadAt = -1;
                    wifiResultsUpdated = false; wifiRequestReason = "";
                    wifiRequestState = "idle"; wifiRequestError = ""; wifiScheduling = "idle";
                    wifiRequestChannel = "unresolved"; wifiRequestPower = "unknown";
                    wifiDirectWatermarkMicros = wifiDirectWatermarkExpiresAt = -1;
                    resetWifiReadDiagnostics();
                    cancel(wifiTimeout); wifiTimeout = null;
                    packet = new Bundle(); lastRequest = -1; bleCache.clear(); cachedBleAliases = Map.of(); cachedBleDetails.clear(); setCachedWifi(List.of(), "");
                    wifiObservationState = bleObservationState = "idle"; bleLegacyOnly = null; setBondedFilterAddresses(List.of());
                    synchronized (ble) { ble.clear(); bleTimes.clear(); bleAliases.clear(); bleDetails.clear(); bleWindowKeys.clear(); bleFlushScheduled = false; }
                    reply = null; budget = null;
                    stopPassiveListening();
                    stopCells();
                }, 0);
                return;
            }
            post(() -> {
                ResultReceiver requested = intent.getParcelableExtra("reply", ResultReceiver.class);
                if (requested == null || !acceptRadioCommand(intent)) return;
                reply = requested;
                startPassiveListening(true);
                applyPrewarmConfig(intent);
                scheduleWifiMaintenance(WIFI_PREWARM_COOLDOWN_MS);
                budget = intent.getParcelableExtra("budget", ResultReceiver.class);
                budgetProtocol = intent.getIntExtra("budgetProtocol", 0);
                Bundle acknowledgement = new Bundle();
                acknowledgement.putBoolean("collectorConnected", true);
                acknowledgement.putString("collectorVersion", io.github.tinelese.nfccardcontrol.BuildConfig.VERSION_NAME);
                acknowledgement.putInt("collectorUid", Process.myUid()); acknowledgement.putInt("collectorPid", Process.myPid());
                push(acknowledgement);
                boolean active = intent.getBooleanExtra("scan", false);
                if (!active && !activeCollectionPending && !budgetPending) monitorCells();
                collect(active);
            }, 0);
        }
    };
    private boolean acceptRadioCommand(Intent intent) {
        long revision = intent.getLongExtra("wifiPrewarmRevision", -1);
        if (revision >= 0) {
            if (revision <= radioCommandRevision) return false;
            radioCommandRevision = revision;
        }
        return true;
    }
    private boolean applyPrewarmConfig(Intent intent) {
        long revision = intent.getLongExtra("wifiPrewarmRevision", -1);
        boolean allowed = intent.getBooleanExtra("wifiPrewarmAllowed", false);
        if (revision > wifiPrewarmRevision) {
            wifiPrewarmRevision = revision; wifiPrewarmAllowed = allowed;
            if (!allowed) stopWifiPreparation();
            return true;
        }
        return false;
    }
    SystemEnvironment(Context context) { this(context, WifiRequestProbe.disabled()); }
    SystemEnvironment(Context context, WifiRequestProbe wifiRequestProbe) {
        this(context, wifiRequestProbe, owner -> new WifiSingleScan(context, owner));
    }
    SystemEnvironment(Context context, WifiRequestProbe wifiRequestProbe,
            java.util.function.Function<Handler, WifiSingleScan> singleScanFactory) {
        this.context = context;
        this.wifiRequestProbe = wifiRequestProbe == null ? WifiRequestProbe.disabled() : wifiRequestProbe;
        thread.start(); handler = new Handler(thread.getLooper());
        wifiSingleScan = singleScanFactory.apply(handler);
        cellSubscriptions = new CellSubscriptions(context, command -> post(command, 0), this::cellsChanged);
        try {
            context.registerReceiver(receiver, new IntentFilter(EnvironmentProvider.REQUEST), EnvironmentProvider.PERMISSION,
                handler, Context.RECEIVER_EXPORTED);

        } catch (RuntimeException e) {
            try { context.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
            thread.quitSafely(); throw e;
        }
    }
    private void startPassiveListening(boolean allowRetry) {
        if (passiveRegistered) return;
        IntentFilter passive = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        passive.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION); passive.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        passive.addAction(BluetoothAdapter.ACTION_STATE_CHANGED); passive.addAction(LocationManager.MODE_CHANGED_ACTION);
        passive.addAction(BluetoothDevice.ACTION_ACL_CONNECTED); passive.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        passive.addAction(Intent.ACTION_SCREEN_ON); passive.addAction(Intent.ACTION_USER_PRESENT);
        passive.addAction(Intent.ACTION_SCREEN_OFF); passive.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        try {
            context.registerReceiver(passiveReceiver, passive, null, handler, Context.RECEIVER_EXPORTED);
            passiveRegistered = true;
            passiveError = "";
            cancel(passiveRetry);
            passiveRetry = null;
        } catch (RuntimeException failure) {
            passiveError = "被动监听注册失败：" + error(failure);
            if (allowRetry && passiveRetry == null) passiveRetry = post(() -> {
                passiveRetry = null;
                if (reply == null) return;
                startPassiveListening(false);
                if (passiveRegistered) push(packet);
            }, 1000);
        }
    }
    private void stopPassiveListening() {
        cancel(passiveRetry);
        passiveRetry = null;
        passiveError = "";
        if (!passiveRegistered) return;
        passiveGeneration++;
        try { context.unregisterReceiver(passiveReceiver); } catch (IllegalArgumentException ignored) {}
        passiveRegistered = false;
    }
    Looper looper() { return handler.getLooper(); }
    private void cancel(Runnable task) { if (task != null) handler.removeCallbacks(task); }
    private Runnable post(Runnable task, long delay) {
        Runnable guarded = () -> runGuarded(task);
        return handler.postDelayed(guarded, delay) ? guarded : null;
    }
    private void runGuarded(Runnable task) {
        if (!gate.enter()) return;
        try { task.run(); } catch (RuntimeException e) {
            Bundle failed = connection(); failed.putString("collectorError", error(e)); push(failed);
        } finally { gate.leave(); }
    }
    private void revokeBudget() {
        budgetPending = false;
        budgetSerial++;
        budgetDeadline = -1;
        cancel(budgetTimeout);
        budgetTimeout = null;
    }
    private void collect(boolean active) {
        collect(active, false);
    }
    private void collect(boolean active, boolean stateChanged) {
        long now = SystemClock.elapsedRealtime();
        expireWifiRequest(now);
        if (budgetPending && budgetDeadline >= 0 && now >= budgetDeadline) {
            // A new real contact must not merge into a grant that expired while
            // Handler uptime was suspended. Retain copied Wi-Fi results for the
            // next context read, but release the old BLE continuation and owner.
            revokeBudget();
            cancel(activeCollectionTask); activeCollectionTask = null;
            activeCollectionPending = false;
            bleObservationState = "timeout";
            packet.putString("scanStatus", "扫描许可应答超时");
            if (!active) {
                // Finish the existing contact without asking for another scan.
                completeActiveCollection();
                return;
            }
        }
        if (!active && activeCollectionPending && budgetPending) { sensorCacheHits++; push(packet); return; }
        if (active) {
            activeRequests++; activeRequestedAt = now;
            if (activeCollectionPending) {
                if (wifiRetryableFailureAt >= 0 && now < wifiActiveWindowDeadline) requestWifi();
                sensorCacheHits++; push(packet); return;
            }
            // Request Wi-Fi promptly too; only its synchronous result/cache read is deferred.
            requestWifi();
            // The grant comes back on this handler. Reading Wi-Fi, bonded devices, location
            // or SIM caches now would prevent the permitted scan from starting during RF.
            if (!scanning && !budgetPending) {
                activeCollectionPending = true;
                try { prepareScan(); }
                catch (RuntimeException e) {
                    if (budgetPending) revokeBudget();
                    bleObservationState = e instanceof SecurityException ? "denied" : "failed";
                    packet.putString("bleError", error(e));
                }
                if (budgetPending) return;
                // No BLE capability/permission protocol: keep the other radios available.
                completeActiveCollection();
                return;
            }
        }
        if (!stateChanged && (scanning || budgetPending)) {
            sensorCacheHits++; if (active) requestCellsIfMissing(); push(packet); return;
        }
        if (!stateChanged && lastRequest >= 0 && now >= lastRequest && now - lastRequest < 1000) {
            sensorCacheHits++;
            if (active) requestCellsIfMissing();
            push(packet);
            return;
        }
        readContext(active, now);
    }
    private void resumeActiveCollection() {
        if (!activeCollectionPending || activeCollectionTask != null) return;
        activeCollectionTask = post(() -> {
            activeCollectionTask = null;
            if (activeCollectionPending) completeActiveCollection();
        }, 0);
    }
    private void completeActiveCollection() {
        activeCollectionPending = false;
        monitorCells();
        requestCellsIfMissing();
        long now = SystemClock.elapsedRealtime();
        if (!wifiCompletionPending && lastRequest >= 0 && now >= lastRequest && now - lastRequest < 1000) {
            sensorCacheHits++; push(packet); return;
        }
        // This is the continuation of the original request, not another scanner start.
        readContext(true, now);
    }
    private void readContext(boolean active, long now) {
        String activeStatus = packet.getString("scanStatus");
        String activeError = packet.getString("bleError");
        lastRequest = now; passiveReads++;
        Bundle out = connection(), signals = new Bundle(), times = new Bundle();
        out.putLong("at", now); out.putLong("capturedAt", now);
        out.putString("source", "system");
        boolean wifiCompleted = wifiCompletionPending; wifiCompletionPending = false;
        List<android.net.wifi.ScanResult> directResults = wifiDirectResultsPending; wifiDirectResultsPending = null;
        long directOwner = wifiDirectResultsPendingOwner; wifiDirectResultsPendingOwner = -1;
        readWifi(out, signals, times, now, wifiCompleted, directResults);
        if (directResults != null) directWifiResultDiagnostic(directOwner, directResults, out, times);
        BluetoothAdapter adapter = null;
        try {
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null) out.putString("btError", "服务不可用");
            int state = adapter == null ? BluetoothAdapter.ERROR : adapter.getState();
            if (state == BluetoothAdapter.STATE_ON) out.putBoolean("bluetoothEnabled", true);
            else if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF)
                out.putBoolean("bluetoothEnabled", false);
            else if (adapter != null) out.putString("btError", "状态未知：" + state);
            if (adapter != null && state == BluetoothAdapter.STATE_ON) {
                int connectedCount = 0;
                Set<BluetoothDevice> bondedDevices = adapter.getBondedDevices();
                LinkedHashSet<String> addresses = new LinkedHashSet<>();
                for (BluetoothDevice device : bondedDevices) {
                    String address = RadioIdentity.mac(device.getAddress());
                    if (!address.isEmpty()) addresses.add(address);
                    if (addresses.size() == 14) break;
                }
                setBondedFilterAddresses(List.copyOf(addresses));
                for (BluetoothDevice device : bondedDevices) {
                    String address = RadioIdentity.mac(device.getAddress());
                    if (!address.isEmpty() && (Boolean) Reflect.call(device, "isConnected")) {
                        if (connectedCount++ >= 32) break;
                        String key = "c:" + address, measurement = measurementSession + ":bluetooth-connection:" + address;
                        long connectedAt = SystemClock.elapsedRealtime();
                        signals.putInt(key, -45); times.putLong(key, connectedAt);
                        out.getBundle("signalMeasurements").putString(key, measurement);
                        out.getBundle("signalDetails").putBundle(key,
                            bluetoothDetails(device, device.getAddress(), null, key, connectedAt, measurement));
                    }
                }
            } else setBondedFilterAddresses(List.of());
        } catch (Exception e) { out.putString("btError", e.getClass().getSimpleName()); }
        try {
            LocationManager lm = context.getSystemService(LocationManager.class);
            boolean enabled = lm != null && lm.isLocationEnabled();
            if (lm != null) out.putBoolean("locationEnabled", enabled);
            else out.putString("locationError", "服务不可用");
            if (enabled) {
                Location best = null;
                for (String provider : List.of(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                    Location l;
                    try { l = lm.getLastKnownLocation(provider); }
                    catch (IllegalArgumentException unavailable) {
                        out.putString("locationError", error(unavailable));
                        continue;
                    }
                    long readAt = SystemClock.elapsedRealtime();
                    if (usableNearbyFix(l, readAt)
                        && (best == null || l.getElapsedRealtimeNanos() > best.getElapsedRealtimeNanos())) best = l;
                }
                if (best != null) {
                    out.remove("locationError");
                    out.putParcelable("location", best);
                }
            }
        } catch (RuntimeException e) { out.putString("locationError", e.getClass().getSimpleName()); }
        cellSubscriptions.read(signals, times, out, now, true);
        // Missing service/state data is unknown, not an observed radio-off transition.
        // Keep only existing native measurements until their ordinary TTL expires.
        boolean bluetoothOff = out.containsKey("bluetoothEnabled") && !out.getBoolean("bluetoothEnabled");
        if (bluetoothOff) invalidateBluetooth();
        Map<String, Integer> recentBle = bleCache.get(SystemClock.elapsedRealtime(), !bluetoothOff);
        Bundle measurements = out.getBundle("signalMeasurements");
        Bundle sampled = out.getBundle("sampledSignals");
        Bundle details = out.getBundle("signalDetails");
        // Expiry and radio-off remove the metadata with the same cached observations.
        cachedBleDetails.keySet().retainAll(recentBle.keySet());
        if (!recentBle.isEmpty()) {
            recentBle.forEach(signals::putInt); bleCacheHits++;
            bleCache.observedTimes().forEach((key, at) -> {
                times.putLong(key, at); measurements.putString(key, measurementSession + ":ble:" + at);
                sampled.putBoolean(key, true);
                BleDetail row = cachedBleDetails.get(key);
                if (row != null && row.matches(at, measurements.getString(key)))
                    details.putBundle(key, row.copy());
            });
        }
        Bundle aliases = new Bundle();
        cachedBleAliases.forEach((from, to) -> { if (recentBle.containsKey(to)) aliases.putString(from, to); });
        out.putBundle("bleAliases", aliases);
        out.putLong("bleScanGeneration", cachedBleGeneration);
        for (String key : signals.keySet()) if (!times.containsKey(key)) times.putLong(key, now);
        out.putBundle("signalTimes", times);
        out.putBundle("signals", signals); out.putLong("at", SystemClock.elapsedRealtime()); packet = out;
        if (active) {
            if (activeStatus != null) out.putString("scanStatus", activeStatus);
            if (activeError != null) out.putString("bleError", activeError);
        } else out.putString("scanStatus", "仅被动缓存");
        // Native callbacks can arrive while a service cache read blocks. Publish their
        // actual timestamps in this packet too; never replace them with collection time.
        if (scanning) mergeBle();
        push(packet);
    }
    private record WifiObservation(String key, String ssid, int level, long micros,
        String bssid, String rawSsid, int frequency, String capabilities) {}
    static boolean usableNearbyFix(Location fix, long now) {
        if (fix == null || fix.isMock() || !fix.hasAccuracy() || fix.getElapsedRealtimeNanos() <= 0) return false;
        long age = now - fix.getElapsedRealtimeNanos() / 1000000L;
        return age >= 0 && age < 90000 && fix.getAccuracy() >= 0 && fix.getAccuracy() <= 200
                && Math.abs(fix.getLatitude()) <= 90 && Math.abs(fix.getLongitude()) <= 180;
    }
    private void readWifi(Bundle out, Bundle signals, Bundle times, long now) {
        readWifi(out, signals, times, now, false);
    }
    private void resetWifiReadDiagnostics() {
        wifiFilteredStale = wifiFilteredInvalid = wifiFilteredWeak = 0;
        wifiFilteredExpired = wifiFilteredFuture = wifiFilteredNonpositive = 0;
        wifiRawTimestampMin = wifiRawTimestampMax = -1;
        wifiReadStartedAt = wifiReadCompletedAt = -1;
        wifiClockUptimeAt = wifiClockElapsedAt = -1;
    }
    private void readWifi(Bundle out, Bundle signals, Bundle times, long now, boolean completed) {
        readWifi(out, signals, times, now, completed, null);
    }
    private void readWifi(Bundle out, Bundle signals, Bundle times, long now, boolean completed,
            List<android.net.wifi.ScanResult> directResults) {
        signals.keySet().removeIf(k -> k.startsWith("w:")); times.keySet().removeIf(k -> k.startsWith("w:"));
        Bundle previousMeasurements = out.getBundle("signalMeasurements");
        Bundle measurements = previousMeasurements == null ? new Bundle() : new Bundle(previousMeasurements);
        measurements.keySet().removeIf(k -> k.startsWith("w:")); out.putBundle("signalMeasurements", measurements);
        Bundle previousSampled = out.getBundle("sampledSignals");
        Bundle sampled = previousSampled == null ? new Bundle() : new Bundle(previousSampled);
        sampled.keySet().removeIf(k -> k.startsWith("w:")); out.putBundle("sampledSignals", sampled);
        Bundle details = RawEnvironmentDetails.copyRowsExcept(out.getBundle("signalDetails"), "w:");
        out.putBundle("signalDetails", details);
        Bundle aliases = new Bundle(); out.putBundle("wifiAliases", aliases);
        out.remove("wifiScanWitness");
        out.remove("wifiConnectionObservedAt");
        out.remove("wifiEnabled");
        out.remove("wifiError");
        out.remove("wifiConnectionError");
        resetWifiReadDiagnostics();
        out.putInt("wifiScanReceived", -1); out.putInt("wifiScanUsable", 0);
        out.putInt("wifiScanEligible", 0); out.putInt("wifiScanOmitted", 0);
        try {
            WifiManager wifi = context.getSystemService(WifiManager.class);
            if (wifi == null) {
                out.putString("wifiError", "服务不可用"); wifiObservationState = "unavailable";
                publishCachedWifi(out, signals, times); return;
            }
            int state = wifi.getWifiState();
            if (state == WifiManager.WIFI_STATE_DISABLED || state == WifiManager.WIFI_STATE_DISABLING) {
                invalidateWifi();
                out.putBoolean("wifiEnabled", false);
                out.putInt("wifiScanReceived", 0);
                out.remove("wifiScanCompletedAt");
                return;
            }
            if (state != WifiManager.WIFI_STATE_ENABLED) {
                out.putString("wifiError", "状态未知：" + state); wifiObservationState = "unavailable";
                publishCachedWifi(out, signals, times); return;
            }
            out.putBoolean("wifiEnabled", true);
            WifiInfo info = null;
            try { info = wifi.getConnectionInfo(); }
            catch (RuntimeException e) { out.putString("wifiConnectionError", error(e)); }
            long connectionAt = SystemClock.elapsedRealtime();
            boolean associated = info != null && info.getSupplicantState() == SupplicantState.COMPLETED;
            String connected = associated
                ? RadioIdentity.wifiKey(info.getBSSID()) : "";
            // A failed read or redacted BSSID supplies no heartbeat and no evidence of a disconnect.
            if (info != null && (!associated || !connected.isEmpty()) && !connected.equals(connectedWifi)) {
                connectedWifi = connected;
                if (!connected.isEmpty()) wifiConnectionGeneration++;
            }
            if (!connected.isEmpty() && info.getRssi() >= -95 && info.getRssi() < 0) {
                // Current connection state is observable now even if RSSI is unchanged. This does
                // not advance per-feature measurement identities, so polling cannot manufacture independent visits.
                signals.putInt(connected, info.getRssi()); times.putLong(connected, connectionAt);
                measurements.putString(connected, measurementSession + ":connection:" + wifiConnectionGeneration);
                sampled.putBoolean(connected, false);
                Bundle row = RawEnvironmentDetails.wifi(connectionAt, measurements.getString(connected),
                    info.getSSID(), info.getBSSID(), info.getFrequency(), "connection", null);
                details.putBundle(connected, row);
                out.putLong("wifiConnectionObservedAt", connectionAt);
                String ssid = RadioIdentity.ssid(info.getSSID());
                if (!ssid.isEmpty()) aliases.putString(connected, ssid);
            }
            List<android.net.wifi.ScanResult> results = null;
            wifiReadStartedAt = SystemClock.elapsedRealtime();
            try { results = directResults == null ? wifi.getScanResults() : directResults; }
            catch (RuntimeException e) {
                out.putString("wifiError", error(e));
                wifiObservationState = e instanceof SecurityException ? "denied" : "failed";
            }
            long readAt = SystemClock.elapsedRealtime();
            wifiReadAt = readAt;
            wifiReadCompletedAt = wifiClockElapsedAt = readAt;
            wifiClockUptimeAt = SystemClock.uptimeMillis();
            // A failed/cache-only read is not an authoritative empty scan. Keep only genuine
            // previously observed APs, with their own clocks, until the same 30s expiry.
            // A supplied nonempty platform list still owns membership and validation; an
            // invalid replacement row must not be repaired with an unrelated older RSSI.
            pruneCachedWifi(readAt);
            // Even an empty direct completion supersedes a pre-request platform list.
            // This bounded ordering watermark never supplies an AP time or extends TTL.
            if (wifiDirectWatermarkExpiresAt >= 0 && readAt >= wifiDirectWatermarkExpiresAt)
                wifiDirectWatermarkMicros = wifiDirectWatermarkExpiresAt = -1;
            // A platform batch measured entirely before radio-off cannot replace the
            // membership or completion time of a newer scan, even after re-enabling Wi-Fi.
            boolean beforeRadioOff = directResults == null && wifiOffMicros >= 0 && results != null && !results.isEmpty()
                && results.stream().allMatch(row -> row != null && row.timestamp > 0 && row.timestamp < wifiOffMicros);
            boolean olderPlatformCache = beforeRadioOff || directResults == null && wifiDirectWatermarkMicros >= 0
                && (results == null || results.stream().noneMatch(result -> result != null
                    && result.timestamp >= wifiDirectWatermarkMicros && result.timestamp > 0
                    && result.timestamp / 1000 <= readAt && result.level < 0
                    && !RadioIdentity.wifiKey(result.BSSID).isEmpty()));
            boolean authoritative = !olderPlatformCache && results != null && (completed || !results.isEmpty());
            Map<String, WifiObservation> unique = authoritative ? new HashMap<>() : null;
            boolean freshRequestResult = false;
            if (results != null) for (android.net.wifi.ScanResult result : results) {
                if (result == null) { wifiFilteredInvalid++; continue; }
                long at = result.timestamp / 1000;
                // Diagnostic range includes every positive native clock, before identity,
                // signal or age validation. It never supplies an observation timestamp.
                if (result.timestamp > 0) {
                    wifiRawTimestampMin = wifiRawTimestampMin < 0 ? at : Math.min(wifiRawTimestampMin, at);
                    wifiRawTimestampMax = Math.max(wifiRawTimestampMax, at);
                }
                String key = RadioIdentity.wifiKey(result.BSSID);
                if (key.isEmpty() || result.level >= 0) { wifiFilteredInvalid++; continue; }
                // Android can still return its last scan after the radio is enabled again.
                if (result.timestamp > 0 && result.timestamp < wifiOffMicros) {
                    wifiFilteredExpired++; wifiFilteredStale++; continue;
                }
                if (result.timestamp > 0 && at >= wifiRequestAt && at <= readAt) freshRequestResult = true;
                // Within the direct scan's ordering window, an accepted platform batch
                // also supersedes older batches. It does not extend that window.
                if (directResults == null && authoritative && wifiDirectWatermarkMicros >= 0
                        && at <= readAt && result.timestamp > wifiDirectWatermarkMicros)
                    wifiDirectWatermarkMicros = result.timestamp;
                if (at <= 0) { wifiFilteredNonpositive++; wifiFilteredStale++; continue; }
                if (at > readAt) { wifiFilteredFuture++; wifiFilteredStale++; continue; }
                if (readAt - at >= 30000) { wifiFilteredExpired++; wifiFilteredStale++; continue; }
                if (result.level < (key.equals(connected) ? -95 : -85)) { wifiFilteredWeak++; continue; }
                if (unique == null) continue;
                WifiObservation old = unique.get(key);
                if (old == null || result.timestamp > old.micros()
                        || result.timestamp == old.micros() && result.level > old.level())
                    unique.put(key, new WifiObservation(key, RadioIdentity.ssidValue(result.SSID), result.level,
                        result.timestamp, result.BSSID, result.SSID, result.frequency, result.capabilities));
            }
            // Membership and validation belong to the incoming list. For a present valid AP,
            // a delayed platform cache read cannot roll back a newer native measurement.
            // Missing/invalid replacement rows remain absent, including a completed empty scan.
            if (unique != null) {
                boolean unchanged = unique.size() == cachedWifi.size();
                for (WifiObservation retained : cachedWifi) {
                    WifiObservation incoming = unique.get(retained.key());
                    if (incoming != null && retained.micros() > incoming.micros()) unique.put(retained.key(), retained);
                    else if (unchanged && !retained.equals(incoming)) unchanged = false;
                }
                if (!unchanged) setCachedWifi(orderedWifi(unique.values(), connected), connected);
            }
            List<WifiObservation> selected = cachedWifiFor(connected);
            int eligible = unique == null ? selected.size() : unique.size();
            out.putInt("wifiScanReceived", results == null ? -1 : results.size());
            out.putInt("wifiScanUsable", selected.size());
            out.putInt("wifiScanEligible", eligible);
            out.putInt("wifiScanOmitted", eligible - selected.size());
            if ((wifiPending && freshRequestResult) || (directResults == null && !"direct".equals(wifiRequestChannel)
                    && !olderPlatformCache && completed && results != null && results.isEmpty())
                    || (wifiRetryTask != null && freshWifi(readAt))) {
                finishWifiRequest("direct".equals(wifiRequestChannel));
                wifiScheduling = results != null && results.isEmpty() ? "completed-empty" : "observed";
            }
            if (completed && results != null && !olderPlatformCache) {
                wifiObservationState = results.isEmpty() ? "empty" : "observed";
                out.putLong("wifiScanCompletedAt", readAt);
                // This collector caps/filters APs. An updated platform list is a completed
                // request, but not proof that every missing model feature was absent.
            } else if (results != null && !results.isEmpty() && !selected.isEmpty()) {
                // A successful cache read can contain real measurements even after our
                // request or an unrelated broadcast failed. Observation availability is
                // separate from request completion; keep each native timestamp intact.
                wifiObservationState = "observed";
            } else if (beforeRadioOff) wifiObservationState = wifiPending ? "pending" : "unavailable";
            else if (results == null && !out.containsKey("wifiError")) wifiObservationState = "unavailable";
            publishWifiObservations(out, signals, times, selected);
        } catch (RuntimeException e) {
            out.putString("wifiError", error(e));
            wifiObservationState = e instanceof SecurityException ? "denied" : "failed";
            publishCachedWifi(out, signals, times);
        }
        finally {
            out.putLong("wifiScanGeneration", wifiScanGeneration);
            out.putLong("wifiConnectionGeneration", wifiConnectionGeneration);
        }
    }
    private void publishCachedWifi(Bundle out, Bundle signals, Bundle times) {
        long now = SystemClock.elapsedRealtime();
        pruneCachedWifi(now);
        List<WifiObservation> retained = cachedWifiFor("");
        // Service failure cannot create a connection heartbeat or a completed scan.
        out.putInt("wifiScanUsable", retained.size());
        out.putInt("wifiScanEligible", retained.size());
        out.putInt("wifiScanOmitted", 0);
        publishWifiObservations(out, signals, times, retained);
    }
    private void publishWifiObservations(Bundle out, Bundle signals, Bundle times, List<WifiObservation> observations) {
        Bundle measurements = out.getBundle("signalMeasurements"), sampled = out.getBundle("sampledSignals");
        Bundle details = out.getBundle("signalDetails"), aliases = out.getBundle("wifiAliases");
        long latest = newestWifiTimestamp;
        int count = (int) signals.keySet().stream().filter(key -> key.startsWith("w:")).count();
        int retained = 0;
        for (WifiObservation value : observations) {
            String key = value.key(); long at = value.micros() / 1000;
            if (!signals.containsKey(key)) { if (count >= 32) continue; count++; }
            retained++;
            latest = Math.max(latest, at);
            String measurement = measurementSession + ":wifi:" + value.micros();
            Bundle row = RawEnvironmentDetails.wifi(at, measurement, value.rawSsid(), value.bssid(),
                value.frequency(), "scan", value.capabilities());
            if (signals.containsKey(key) && times.getLong(key, -1) > at && !sampled.getBoolean(key)) {
                // The connection was really observed more recently. Keep that current
                // context without relabelling its heartbeat as a scan. The one covered
                // native measurement remains available to causal learning/visit grouping.
                Bundle witness = new Bundle(); witness.putString("key", key); witness.putInt("level", value.level());
                witness.putLong("observedAt", at); witness.putString("measurement", measurement);
                witness.putBundle("details", row); witness.putString("ssid", value.ssid());
                out.putBundle("wifiScanWitness", witness);
                continue;
            }
            signals.putInt(key, value.level()); times.putLong(key, at);
            measurements.putString(key, measurement);
            details.putBundle(key, row); sampled.putBoolean(key, true);
            aliases.remove(key); if (!value.ssid().isEmpty()) aliases.putString(key, value.ssid());
        }
        out.putInt("wifiScanUsable", retained);
        out.putInt("wifiScanOmitted", Math.max(0, out.getInt("wifiScanEligible", retained) - retained));
        if (latest > newestWifiTimestamp) { newestWifiTimestamp = latest; wifiScanGeneration++; }
    }
    private static Bundle bluetoothDetails(BluetoothDevice device, String address, ScanRecord record,
            String key, long at, String measurement) {
        Bundle row = RawEnvironmentDetails.create(at, measurement);
        RawEnvironmentDetails.put(row, "type", key.startsWith("c:") ? "Bluetooth" : "BLE");
        RawEnvironmentDetails.put(row, "address", address);
        RawEnvironmentDetails.put(row, "source", key.startsWith("c:") ? "connection" : "advertisement");
        String name = null;
        if (record != null) try { name = record.getDeviceName(); } catch (RuntimeException ignored) {}
        // A missing CONNECT permission or a failed cached-name lookup must not drop the scan result.
        if (name == null || name.isEmpty()) try { name = device.getName(); } catch (RuntimeException ignored) {}
        RawEnvironmentDetails.put(row, "name", name);
        try {
            String type = switch (device.getType()) {
                case BluetoothDevice.DEVICE_TYPE_CLASSIC -> "Classic";
                case BluetoothDevice.DEVICE_TYPE_LE -> "LE";
                case BluetoothDevice.DEVICE_TYPE_DUAL -> "Dual";
                default -> "";
            };
            RawEnvironmentDetails.put(row, "deviceType", type);
        } catch (RuntimeException ignored) {}
        Set<String> uuids = new LinkedHashSet<>();
        if (record != null) {
            try {
                addUuids(uuids, record.getServiceUuids());
                Map<ParcelUuid, byte[]> serviceData = record.getServiceData();
                if (serviceData != null) addUuids(uuids, serviceData.keySet());
            } catch (RuntimeException ignored) {}
        } else if (key.startsWith("c:")) try {
            // getUuids reads the existing device cache; it does not issue an SDP request.
            ParcelUuid[] cached = device.getUuids();
            if (cached != null) addUuids(uuids, Arrays.asList(cached));
        } catch (RuntimeException ignored) {}
        RawEnvironmentDetails.put(row, "uuid", String.join(", ", uuids));
        return row;
    }
    private static void putBeaconDetails(Bundle row, String beacon, byte[] apple, byte[] eddystone) {
        if (beacon.startsWith("b:ibeacon:")) {
            java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(apple, 2, 16);
            RawEnvironmentDetails.put(row, "beaconUuid", new UUID(bytes.getLong(), bytes.getLong()).toString());
            RawEnvironmentDetails.put(row, "major", Integer.toString((apple[18] & 255) * 256 + (apple[19] & 255)));
            RawEnvironmentDetails.put(row, "minor", Integer.toString((apple[20] & 255) * 256 + (apple[21] & 255)));
        } else if (beacon.startsWith("b:eddystone:")) {
            RawEnvironmentDetails.put(row, "namespace", hex(eddystone, 2, 10));
            RawEnvironmentDetails.put(row, "instance", hex(eddystone, 12, 6));
        }
    }
    private static void addUuids(Set<String> values, Collection<ParcelUuid> uuids) {
        if (uuids != null) for (ParcelUuid uuid : uuids) {
            // 28 complete UUIDs already exceed the field budget. Keep enough to reject
            // the whole list, instead of presenting a shorter list as the original.
            if (values.size() >= 28) break;
            if (uuid != null) values.add(uuid.toString());
        }
    }
    private static String hex(byte[] data, int offset, int length) {
        StringBuilder value = new StringBuilder(length * 2);
        for (int i = offset; i < offset + length; i++)
            value.append(Character.forDigit((data[i] >>> 4) & 15, 16)).append(Character.forDigit(data[i] & 15, 16));
        return value.toString();
    }
    private String wifiPowerDiagnostic() {
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            return power == null ? "unknown" : "interactive=" + power.isInteractive() + ";deviceIdle=" + power.isDeviceIdleMode();
        } catch (RuntimeException ignored) { return "unknown"; }
    }
    private boolean wifiPreparationPowerAllowed() {
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            return power != null && power.isInteractive() && !power.isDeviceIdleMode();
        } catch (RuntimeException ignored) { return false; }
    }
    private boolean wifiPreparationAllowed() {
        if (retired || reply == null || !wifiPrewarmAllowed || !wifiPreparationPowerAllowed()) return false;
        try {
            WifiManager wifi = context.getSystemService(WifiManager.class);
            return wifi != null && wifi.getWifiState() == WifiManager.WIFI_STATE_ENABLED;
        } catch (RuntimeException ignored) { return false; }
    }
    private void scheduleWifiMaintenance(long delay) {
        if (!wifiPreparationAllowed()) {
            cancel(wifiMaintenanceTask); wifiMaintenanceTask = null; wifiMaintenanceDeadline = -1; return;
        }
        queueWifiMaintenance(delay);
    }
    private void queueWifiMaintenance(long delay) {
        long now = SystemClock.elapsedRealtime();
        long deadline = now + Math.max(0, delay);
        if (wifiAttemptAt >= 0) deadline = Math.max(deadline, wifiAttemptAt + WIFI_PREWARM_COOLDOWN_MS);
        if (wifiMaintenanceTask != null && wifiMaintenanceDeadline <= deadline) return;
        cancel(wifiMaintenanceTask); wifiMaintenanceDeadline = deadline;
        wifiMaintenanceTask = post(() -> {
            wifiMaintenanceTask = null; wifiMaintenanceDeadline = -1;
            prewarmWifi("interactive-maintenance");
        }, Math.max(0, deadline - now));
    }
    private void stopWifiPreparation() {
        cancel(wifiMaintenanceTask); wifiMaintenanceTask = null; wifiMaintenanceDeadline = -1;
        cancel(wifiResumeTask); wifiResumeTask = null;
        long owner = wifiDirectOwner; wifiDirectOwner = -1; wifiDirectResultsPending = null;
        wifiDirectResultsPendingOwner = -1; wifiDirectHasActiveConsumer = false;
        wifiCompletionPending = false;
        if (owner >= 0) {
            wifiSingleScan.cancel(owner); wifiObservationState = "cancelled";
            wifiScheduling = "direct-cancelled"; wifiScanStatus = "Wi-Fi单次请求已按生命周期取消";
        }
        finishWifiRequest();
    }
    private void pauseWifiPreparation() {
        cancel(wifiMaintenanceTask); wifiMaintenanceTask = null; wifiMaintenanceDeadline = -1;
        // Power transitions stop optional preparation, but cannot discard an active
        // consumer's owned request or copied results waiting for its BLE budget reply.
        if (wifiDirectOwner >= 0 && !wifiDirectHasActiveConsumer) {
            stopWifiPreparation();
        } else if (wifiRetryTask != null) {
            cancelWifiRetry();
            wifiScheduling = "retry-cancelled-power";
        } else {
            // The maintenance timer is private. Cancelling it alone changes no
            // observation, deadline or progress visible to the data subscriber.
            return;
        }
        push(packet);
    }
    private void prewarmWifi(String reason) {
        long eventAt = SystemClock.elapsedRealtime();
        // Scene collection has its own immediate path. A redundant unlock notification
        // inside the already scheduled cooldown cannot start or advance preparation.
        boolean pendingWithinDeadline = wifiPending && eventAt < wifiPendingDeadline;
        if (wifiMaintenanceTask != null && (pendingWithinDeadline || wifiDirectOwner < 0 && !wifiPending) && wifiAttemptAt >= 0
                && eventAt >= wifiAttemptAt && eventAt-wifiAttemptAt < WIFI_PREWARM_COOLDOWN_MS
                && wifiMaintenanceDeadline <= wifiAttemptAt+WIFI_PREWARM_COOLDOWN_MS) return;
        if (!wifiPreparationAllowed()) return;
        try { prewarmWifiNow(reason); }
        finally {
            long now = SystemClock.elapsedRealtime();
            // An event inside the cooldown postpones its opportunity instead of losing it.
            long remaining = wifiAttemptAt < 0 || wifiAttemptAt + WIFI_PREWARM_COOLDOWN_MS <= now
                ? WIFI_PREWARM_COOLDOWN_MS : wifiAttemptAt + WIFI_PREWARM_COOLDOWN_MS - now;
            // This handler already admitted this preparation. State broadcasts cancel
            // the timer, and the next prewarm rechecks eligibility before touching Wi-Fi.
            queueWifiMaintenance(remaining);
        }
    }
    private void prewarmWifiNow(String reason) {
        long now = SystemClock.elapsedRealtime();
        expireWifiRequest(now);
        if (wifiDirectOwner >= 0 && !wifiSingleScan.isInFlight()) {
            long owner = wifiDirectOwner, epoch = wifiPlatformEpoch;
            // Deep sleep advances the native elapsed lease without advancing Handler
            // uptime. Let its queued terminal event reconcile ownership, then retain
            // this preparation opportunity. An already queued result gets priority too.
            post(() -> { if (epoch == wifiPlatformEpoch && wifiDirectOwner != owner) prewarmWifi(reason); }, 0);
            return;
        }
        if (!wifiPrewarmAllowed || reply == null || wifiPending || wifiDirectOwner >= 0 || wifiSingleScan.isInFlight() || scanning || budgetPending || activeCollectionPending
                || wifiPrewarmAt >= 0 && now >= wifiPrewarmAt && now - wifiPrewarmAt < WIFI_PREWARM_COOLDOWN_MS
                || wifiAttemptAt >= 0 && now >= wifiAttemptAt && now - wifiAttemptAt < WIFI_PREWARM_COOLDOWN_MS) return;
        // Active work also spends the optional prewarm cooldown. Reading a fresh
        // platform cache spends no request opportunity and never renews a measurement.
        if (freshWifi(now)) return;
        Bundle signals = packet.getBundle("signals"), times = packet.getBundle("signalTimes");
        signals = signals == null ? new Bundle() : new Bundle(signals);
        times = times == null ? new Bundle() : new Bundle(times);
        readWifi(packet, signals, times, now);
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
        packet.putLong("at", SystemClock.elapsedRealtime());
        if (!freshWifi(SystemClock.elapsedRealtime())) {
            long attempts = wifiRequests;
            requestWifi("prewarm:" + reason);
            if (wifiRequests > attempts) { wifiPrewarms++; wifiPrewarmAt = wifiAttemptAt; }
        }
        push(packet);
    }
    private static List<WifiObservation> orderedWifi(Collection<WifiObservation> rows, String connected) {
        if (rows.isEmpty()) return List.of();
        return rows.stream().sorted(Comparator.comparingInt((WifiObservation row) -> row.key().equals(connected) ? 0 : 1)
            .thenComparing(Comparator.comparingInt(WifiObservation::level).reversed()).thenComparing(WifiObservation::key))
            .limit(32).collect(java.util.stream.Collectors.toList());
    }

    private void setCachedWifi(List<WifiObservation> rows, String connected) {
        cachedWifi = rows;
        cachedWifiPriority = connected;
        oldestCachedWifiAt = Long.MAX_VALUE;
        newestCachedWifiAt = -1;
        for (WifiObservation row : rows) {
            long at = row.micros() / 1000;
            oldestCachedWifiAt = Math.min(oldestCachedWifiAt, at);
            newestCachedWifiAt = Math.max(newestCachedWifiAt, at);
        }
    }

    private List<WifiObservation> cachedWifiFor(String connected) {
        if (!connected.equals(cachedWifiPriority)) {
            cachedWifi = orderedWifi(cachedWifi, connected);
            cachedWifiPriority = connected;
        }
        return cachedWifi;
    }

    private void pruneCachedWifi(long now) {
        if (cachedWifi.isEmpty() || now >= newestCachedWifiAt && now - oldestCachedWifiAt < 30000) return;
        if (now < oldestCachedWifiAt || now >= newestCachedWifiAt && now - newestCachedWifiAt >= 30000) {
            setCachedWifi(List.of(), "");
            return;
        }
        List<WifiObservation> valid = new ArrayList<>();
        for (WifiObservation row : cachedWifi) {
            long at = row.micros() / 1000;
            if (now >= at && now - at < 30000) valid.add(row);
        }
        setCachedWifi(valid, cachedWifiPriority);
    }

    private boolean freshWifi(long now) {
        if (now >= newestCachedWifiAt) return newestCachedWifiAt >= 0 && now - newestCachedWifiAt < WIFI_PREWARM_FRESH_MS;
        if (now < oldestCachedWifiAt) return false;
        // A clock rollback can put only part of the batch in the future.
        for (WifiObservation row : cachedWifi) {
            long at = row.micros() / 1000;
            if (at <= now && now - at < WIFI_PREWARM_FRESH_MS) return true;
        }
        return false;
    }

    private void requestWifi() { requestWifi("active"); }
    private void requestWifi(String reason) {
        long now = SystemClock.elapsedRealtime();
        expireWifiRequest(now);
        boolean active = "active".equals(reason);
        if (active && wifiDirectOwner >= 0 && !wifiSingleScan.isInFlight()) {
            // A native elapsed lease may expire during deep sleep, before its uptime
            // timer runs. Let the queued terminal/result publish first, then continue
            // this active request rather than consuming it as an in-flight merge.
            if (wifiResumeTask == null) {
                long previousOwner = wifiDirectOwner, epoch = wifiPlatformEpoch;
                wifiResumeTask = post(() -> {
                    wifiResumeTask = null;
                    if (epoch == wifiPlatformEpoch && reply != null && !retired
                            && wifiDirectOwner != previousOwner) {
                        requestWifi(reason); push(packet);
                    }
                }, 0);
            }
            return;
        }
        if (wifiDirectOwner >= 0 || wifiSingleScan.isInFlight()) {
            if (active && wifiDirectOwner >= 0 && !wifiDirectHasActiveConsumer) {
                wifiDirectHasActiveConsumer = true;
                // Adopting prewarm work keeps its original deadline and statistics.
                if (wifiDirectWindowDeadline > now) {
                    cancelWifiRetry(); wifiActiveWindowDeadline = wifiDirectWindowDeadline;
                    wifiActiveRetrySpent = false;
                }
            }
            wifiScheduling = "merged-native-inflight"; return;
        }
        if (wifiPending) { wifiScheduling = "merged-pending"; return; }
        // Only cached native scan rows qualify. A connected AP heartbeat never fills
        // this cache and cannot consume an active scan opportunity.
        if (freshWifi(now)) { wifiScheduling = "reused-fresh-scan"; return; }
        if (active && wifiActiveWindowDeadline > now) {
            // A fresh active command may use the original retry if optional
            // preparation was suspended when the native failure arrived.
            if (wifiRetryTask == null && !wifiActiveRetrySpent && wifiPrewarmAllowed
                    && wifiRetryableFailureAt >= 0 && now - wifiRetryableFailureAt >= WIFI_DIRECT_RETRY_DELAY_MS) {
                wifiActiveRetrySpent = true;
                performWifiRequest("active-demand-retry", true, true, true);
                return;
            }
            if (wifiRetryableFailureAt >= 0 && wifiRetryTask == null) {
                wifiScheduling = wifiActiveRetrySpent ? "retry-spent" : "awaiting-active-retry";
                return;
            }
            wifiScheduling = wifiRetryTask == null ? "merged-rejected-window" : "merged-retry";
            return;
        }
        if (active) {
            cancelWifiRetry();
            wifiActiveWindowDeadline = now + WIFI_REQUEST_WINDOW_MS;
            wifiActiveRetrySpent = false;
            wifiRetryableFailureAt = -1;
        }
        performWifiRequest(reason, active, false, false);
    }
    private void performWifiRequest(String reason, boolean active, boolean retry, boolean directOnly) {
        long now = SystemClock.elapsedRealtime();
        wifiRequestAt = now; wifiRequestReason = reason;
        wifiRequestPower = wifiPowerDiagnostic();
        long probeEpoch = wifiPlatformEpoch;
        wifiPlatformState = new Bundle(); wifiPlatformActiveRequestSeq = -1;
        wifiRequestError = ""; wifiScheduling = retry ? "retry-requested" : "requested";
        try {
            WifiManager wifi = context.getSystemService(WifiManager.class);
            if (wifi == null) {
                wifiScanStatus = "Wi-Fi服务不可用"; wifiRequestState = wifiObservationState = "unavailable"; return;
            }
            int state = wifi.getWifiState();
            if (state != WifiManager.WIFI_STATE_ENABLED) {
                boolean off = state == WifiManager.WIFI_STATE_DISABLED || state == WifiManager.WIFI_STATE_DISABLING;
                if (off) invalidateWifi();
                wifiScanStatus = off ? "Wi-Fi关闭或不可用" : "Wi-Fi状态未知";
                wifiRequestState = wifiObservationState = off ? "disabled" : "unavailable"; return;
            }
            wifiRequests++;
            wifiAttemptAt = SystemClock.elapsedRealtime();
            if (active) wifiActiveRequests++;
            long requestSeq = wifiRequests;
            wifiPlatformActiveRequestSeq = requestSeq;
            wifiDirectOwner = requestSeq; wifiDirectActive = active; wifiDirectAccepted = false;
            wifiDirectHasActiveConsumer = active;
            wifiDirectWindowDeadline = active ? wifiActiveWindowDeadline : now + WIFI_REQUEST_WINDOW_MS;
            WifiSingleScan.Start direct = wifiSingleScan.start(requestSeq, event -> runGuarded(() -> directWifiEvent(event)));
            if (direct == WifiSingleScan.Start.SUBMITTED) {
                wifiRequestChannel = "direct";
                wifiPending = true; wifiRequestState = "submitted"; wifiObservationState = "pending";
                wifiScanStatus = "Wi-Fi低延迟单次请求已提交，等待接受或真实结果";
                directWifiDiagnostic(requestSeq, "submitted", -1);
                scheduleWifiObservationTimeout(active, now);
                return;
            }
            wifiDirectOwner = -1;
            if (directOnly || direct != WifiSingleScan.Start.UNSUPPORTED) {
                if (directOnly) wifiRequestChannel = "direct";
                wifiRequestState = direct == WifiSingleScan.Start.BUSY ? "busy" : "unavailable";
                wifiScheduling = "direct-" + direct.name().toLowerCase(Locale.ROOT);
                wifiScanStatus = "Wi-Fi单次请求未提交：" + direct;
                return;
            }
            wifiRequestChannel = "manager-fallback";
            // The observer must invoke the original scan exactly once. Diagnostics
            // have no authority to change its return value, deadline or retry policy.
            wifiPending = wifiRequestProbe.around(wifi, requestSeq, event -> {
                enqueueWifiPlatformDiagnostic(probeEpoch, requestSeq, event);
            }, wifi::startScan);
            if (!wifiPending) {
                wifiRejected++; wifiRequestState = "rejected";
                wifiScanStatus = "系统未接受Wi-Fi扫描请求（未提供原因，不代表附近无AP）";
                wifiObservationState = "unavailable";
                if (active && !retry) scheduleWifiRetry(false);
                return;
            }
            wifiRequestState = "accepted";
            if (active) wifiActiveAccepted++; else wifiPrewarmAccepted++;
            wifiObservationState = "pending";
            wifiAccepted++; wifiScanStatus = "Wi-Fi更新已请求，等待真实扫描时间戳";
            scheduleWifiObservationTimeout(active, now);
        } catch (RuntimeException e) {
            wifiPending = false; wifiRequestState = wifiObservationState = e instanceof SecurityException ? "denied" : "failed";
            wifiRequestError = error(e); wifiScanStatus = "Wi-Fi请求失败：" + wifiRequestError;
        }
    }
    private void scheduleWifiObservationTimeout(boolean active, long now) {
        wifiPendingDeadline = active ? wifiActiveWindowDeadline : now + WIFI_REQUEST_WINDOW_MS;
        long ticket = ++wifiTicket; cancel(wifiTimeout);
        wifiTimeout = post(() -> { if (ticket != wifiTicket || !wifiPending) return; wifiTimeout = null;
            expireWifiRequest(SystemClock.elapsedRealtime()); push(packet);
        }, Math.max(0, wifiPendingDeadline - SystemClock.elapsedRealtime()));
    }
    private void directWifiDiagnostic(long owner, String state, int reason) {
        directWifiDiagnostic(owner, state, reason, SystemClock.elapsedRealtime());
    }
    private void directWifiDiagnostic(long owner, String state, int reason, long observedAt) {
        Bundle diagnostic = new Bundle();
        diagnostic.putLong("wifiPlatformRequestSeq", owner);
        diagnostic.putLong("wifiPlatformObservedAt", observedAt);
        diagnostic.putString("wifiPlatformStatus", "supported");
        diagnostic.putString("wifiPlatformTrace", "#" + owner + " direct=" + state
            + ("failure".equals(state) ? ";reason=" + reason : "")
            + ";at=" + observedAt + ";owner=" + owner + ";settings=low-latency/all-bands");
        wifiPlatformState = diagnostic;
    }
    private void directWifiResultDiagnostic(long owner, List<android.net.wifi.ScanResult> ownerRows,
            Bundle out, Bundle times) {
        if (wifiPlatformState.getLong("wifiPlatformRequestSeq", -1) != owner
                || !out.getBoolean("wifiEnabled") || out.containsKey("wifiError")) return;
        String trace = wifiPlatformState.getString("wifiPlatformTrace", "");
        if (!trace.startsWith("#" + owner + " direct=results;")) return;
        // readWifi correctly preserves a newer cache measurement for the same AP.
        // Such a row is not this owner's result, including sub-millisecond updates.
        Map<String, Set<String>> ownedMeasurements = new HashMap<>();
        for (android.net.wifi.ScanResult row : ownerRows) {
            if (row == null || row.timestamp <= 0) continue;
            String key = RadioIdentity.wifiKey(row.BSSID);
            if (!key.isEmpty()) ownedMeasurements.computeIfAbsent(key, ignored -> new HashSet<>())
                .add(measurementSession + ":wifi:" + row.timestamp);
        }
        Bundle sampled = out.getBundle("sampledSignals"), measurements = out.getBundle("signalMeasurements");
        long min = Long.MAX_VALUE, max = -1; int count = 0;
        if (sampled != null && measurements != null) for (String key : sampled.keySet()) {
            Set<String> owned = ownedMeasurements.get(key);
            if (!sampled.getBoolean(key) || !times.containsKey(key)
                    || owned == null || !owned.contains(measurements.getString(key))) continue;
            long at = times.getLong(key); min = Math.min(min, at); max = Math.max(max, at); count++;
        }
        Bundle witness = out.getBundle("wifiScanWitness");
        Set<String> ownedWitness = witness == null ? null : ownedMeasurements.get(witness.getString("key"));
        if (ownedWitness != null && ownedWitness.contains(witness.getString("measurement"))) {
            long at = witness.getLong("observedAt", -1);
            if (at >= 0) { min = Math.min(min, at); max = Math.max(max, at); count++; }
        }
        wifiPlatformState.putString("wifiPlatformTrace", trace + ";retainedCount=" + count
            + ";retainedMin=" + (count == 0 ? -1 : min) + ";retainedMax=" + max);
    }
    private void directWifiEvent(WifiSingleScan.Event event) {
        if (event == null || event.owner() != wifiDirectOwner || reply == null || retired) return;
        // Six seconds is our observation window. Only the helper owns the independent
        // native lease; expiration here neither cancels it nor authorizes a second scan.
        directWifiDiagnostic(event.owner(), event.kind().name().toLowerCase(Locale.ROOT), event.reason(), event.observedAt());
        if (event.kind() == WifiSingleScan.Kind.FAILURE || event.kind() == WifiSingleScan.Kind.TIMEOUT
                || event.kind() == WifiSingleScan.Kind.CANCELLED) {
            String detail = event.description() == null ? "" : event.description().replaceAll("[\\r\\n\\t]+", " ");
            String trace = wifiPlatformState.getString("wifiPlatformTrace", "")
                + (event.error() == null ? "" : ";error=" + error(event.error()))
                + ";detail=" + detail.substring(0, Math.min(80, detail.length()));
            trace = trace.substring(0, Math.min(256, trace.length()));
            wifiPlatformState.putString("wifiPlatformTrace", trace);
            wifiPlatformPreviousTrace = trace;
        }
        switch (event.kind()) {
            case ACCEPTED -> {
                acceptDirectWifi();
                wifiScanStatus = "Wi-Fi单次请求已接受，等待真实结果（不代表硬件已启动）";
            }
            case RESULTS -> {
                acceptDirectWifi();
                // Membership ordering belongs to the completed owner, including empty,
                // filtered and capacity-omitted rows. It is independent of published APs.
                wifiDirectWatermarkMicros = Math.max(event.submittedAt() * 1000L, event.results().stream()
                    .filter(row -> row != null && row.timestamp > 0 && row.timestamp / 1000 <= event.observedAt())
                    .mapToLong(row -> row.timestamp).max().orElse(-1));
                wifiDirectWatermarkExpiresAt = event.observedAt() + 30000;
                wifiDirectOwner = -1; finishWifiRequest(true);
                // Empty/filtered completion must not let repeated RF events replenish
                // the same active window. A later window still requires a new request.
                wifiScheduling = "direct-results"; wifiScanStatus = "Wi-Fi单次结果已返回";
                if (activeCollectionPending && budgetPending) {
                    wifiCompletionPending = true; wifiDirectResultsPending = event.results();
                    wifiDirectResultsPendingOwner = event.owner();
                } else {
                    Bundle signals = packet.getBundle("signals"), times = packet.getBundle("signalTimes");
                    signals = signals == null ? new Bundle() : new Bundle(signals);
                    times = times == null ? new Bundle() : new Bundle(times);
                    readWifi(packet, signals, times, SystemClock.elapsedRealtime(), true, event.results());
                    directWifiResultDiagnostic(event.owner(), event.results(), packet, times);
                    packet.putBundle("signals", signals); packet.putBundle("signalTimes", times);
                    packet.putLong("at", SystemClock.elapsedRealtime());
                }
            }
            case FAILURE, TIMEOUT, CANCELLED -> {
                wifiDirectOwner = -1; finishWifiRequest(true);
                // A terminal failure cannot replenish the original RF attempt budget.
                String state = event.kind() == WifiSingleScan.Kind.TIMEOUT ? "timeout"
                    : event.kind() == WifiSingleScan.Kind.CANCELLED ? "cancelled" : "failed";
                wifiObservationState = state; wifiScheduling = "direct-" + state;
                wifiRequestError = event.error() == null ? "" : error(event.error());
                if (event.kind() == WifiSingleScan.Kind.FAILURE) wifiRequestState = "failed";
                String detail = event.description() == null ? "" : event.description();
                wifiScanStatus = "Wi-Fi单次请求" + state + "：" + event.reason() + "/"
                    + detail.substring(0, Math.min(100, detail.length()));
                // AOSP WifiScanner REASON_ABORT=-7 and REASON_BUSY=-6 explicitly end
                // this owner. Exceptions/cleanup failures, other reasons and timeouts
                // provide no permission to submit another scan.
                if (wifiDirectHasActiveConsumer && event.kind() == WifiSingleScan.Kind.FAILURE
                        && event.error() == null && (event.reason() == -7 || event.reason() == -6)) {
                    wifiRetryableFailureAt = event.observedAt();
                    scheduleWifiRetry(true);
                }
            }
        }
        push(packet);
    }
    private void acceptDirectWifi() {
        if (!wifiDirectAccepted) {
            wifiDirectAccepted = true; wifiAccepted++;
            if (wifiDirectActive) wifiActiveAccepted++; else wifiPrewarmAccepted++;
        }
        wifiRequestState = "accepted";
    }
    private static boolean wifiPlatformFailure(String trace) {
        return trace.contains("!=") || trace.contains("direct=failure;") || trace.contains("direct=timeout;");
    }
    private void enqueueWifiPlatformDiagnostic(long epoch, long requestSeq, Bundle diagnostic) {
        if (diagnostic == null
                || !(diagnostic.get("wifiPlatformRequestSeq") instanceof Long sequence) || sequence != requestSeq
                || !(diagnostic.get("wifiPlatformObservedAt") instanceof Long at) || at < 0 || at > SystemClock.elapsedRealtime()
                || !(diagnostic.get("wifiPlatformTrace") instanceof String trace)
                || !(diagnostic.get("wifiPlatformStatus") instanceof String status)
                || !Set.of("supported", "partial", "unsupported").contains(status)) return;
        synchronized (wifiPlatformQueueLock) {
            if (epoch != wifiPlatformEpoch) return;
            Bundle previous = wifiPlatformUpdates.get(sequence);
            if (previous != null && (at < previous.getLong("wifiPlatformObservedAt")
                    || wifiPlatformFailure(previous.getString("wifiPlatformTrace", "")) && !wifiPlatformFailure(trace))) return;
            Bundle state = new Bundle();
            state.putLong("wifiPlatformRequestSeq", sequence); state.putLong("wifiPlatformObservedAt", at);
            state.putString("wifiPlatformTrace", trace.substring(0, Math.min(256, trace.length())));
            state.putString("wifiPlatformStatus", status); wifiPlatformUpdates.put(sequence, state);
            if (wifiPlatformUpdates.size() > 8) {
                Long obsolete = wifiPlatformUpdates.entrySet().stream()
                    .filter(entry -> entry.getKey() != requestSeq && !wifiPlatformFailure(entry.getValue().getString("wifiPlatformTrace", "")))
                    .map(Map.Entry::getKey).findFirst().orElse(wifiPlatformUpdates.keySet().iterator().next());
                wifiPlatformUpdates.remove(obsolete);
            }
            if (wifiPlatformFlush == null) wifiPlatformFlush = post(() -> flushWifiPlatformDiagnostics(epoch), 0);
        }
    }
    private void flushWifiPlatformDiagnostics(long epoch) {
        List<Bundle> updates;
        synchronized (wifiPlatformQueueLock) {
            if (epoch != wifiPlatformEpoch) return;
            wifiPlatformFlush = null;
            updates = new ArrayList<>(wifiPlatformUpdates.values()); wifiPlatformUpdates.clear();
        }
        boolean changed = false;
        for (Bundle diagnostic : updates) changed |= acceptWifiPlatformDiagnostic(diagnostic);
        if (changed) push(packet);
    }
    private boolean acceptWifiPlatformDiagnostic(Bundle diagnostic) {
        long requestSeq = diagnostic.getLong("wifiPlatformRequestSeq"), at = diagnostic.getLong("wifiPlatformObservedAt");
        String trace = diagnostic.getString("wifiPlatformTrace", "");
        if (requestSeq != wifiPlatformActiveRequestSeq) {
            if (wifiPlatformFailure(wifiPlatformPreviousTrace) && !wifiPlatformFailure(trace)) return false;
            wifiPlatformPreviousTrace = trace; return true;
        }
        if (at < wifiPlatformState.getLong("wifiPlatformObservedAt", -1)) return false;
        wifiPlatformState = diagnostic; return true;
    }
    private void clearWifiPlatformProbe(boolean close) {
        synchronized (wifiPlatformQueueLock) {
            wifiPlatformEpoch++; cancel(wifiPlatformFlush); wifiPlatformFlush = null; wifiPlatformUpdates.clear();
        }
        wifiPlatformActiveRequestSeq = -1;
        wifiPlatformState = new Bundle(); wifiPlatformPreviousTrace = "";
        try { if (close) wifiRequestProbe.close(); else wifiRequestProbe.clear(); }
        catch (RuntimeException | LinkageError ignored) { /* Optional diagnostics cannot block collector cleanup. */ }
    }
    private void scheduleWifiRetry(boolean direct) {
        long now = SystemClock.elapsedRealtime();
        long delay = direct ? WIFI_DIRECT_RETRY_DELAY_MS : WIFI_ACTIVE_RETRY_DELAY_MS;
        if (reply == null || retired || wifiActiveRetrySpent || wifiRetryTask != null || wifiPending
                || wifiDirectOwner >= 0 || wifiSingleScan.isInFlight()
                || now + delay >= wifiActiveWindowDeadline || direct && !wifiPreparationAllowed()) return;
        long owner = wifiActiveWindowSerial;
        wifiScheduling = direct ? "direct-retry-scheduled" : "retry-scheduled";
        wifiRetryTask = post(() -> {
            if (owner != wifiActiveWindowSerial) return;
            wifiRetryTask = null;
            long retryAt = SystemClock.elapsedRealtime();
            if (reply == null || retired || wifiPending || wifiDirectOwner >= 0 || wifiSingleScan.isInFlight()
                    || retryAt >= wifiActiveWindowDeadline || direct && !wifiPreparationAllowed()) return;
            if (freshWifi(retryAt)) { finishWifiRequest(direct); wifiScheduling = "reused-fresh-scan"; push(packet); return; }
            wifiActiveRetrySpent = true;
            // One retry belongs to the original active window. Repeated RF events
            // cannot reset its allowance, deadline, or create a repeating timer.
            performWifiRequest(direct ? "active-terminal-retry" : "active-retry", true, true, direct); push(packet);
        }, delay);
    }
    private void cancelWifiRetry() {
        cancel(wifiRetryTask); wifiRetryTask = null;
        wifiActiveWindowSerial++;
    }
    private void finishWifiRequest() { finishWifiRequest(false); }
    private void finishWifiRequest(boolean preserveWindow) {
        wifiRetryableFailureAt = -1;
        wifiPending = false; wifiPendingDeadline = -1; wifiTicket++;
        cancel(wifiTimeout); wifiTimeout = null;
        cancelWifiRetry();
        if (!preserveWindow) wifiActiveWindowDeadline = -1;
    }
    private void expireWifiRequest(long now) {
        if (!wifiPending || wifiPendingDeadline < 0 || now < wifiPendingDeadline) return;
        finishWifiRequest(wifiDirectOwner >= 0); wifiObservationState = "timeout";
        wifiScheduling = "timeout"; wifiScanStatus = "Wi-Fi扫描未在原6秒观察窗口内返回"
            + (wifiSingleScan.isInFlight() ? "，原生单次请求仍在15秒期限内" : "");
    }
    private void prepareScan() {
        lastActiveStatus = "检查扫描条件";
        if (scanning || budgetPending) { push(packet); return; }
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        int state = adapter == null ? BluetoothAdapter.ERROR : adapter.getState();
        if (state != BluetoothAdapter.STATE_ON) {
            if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) invalidateBluetooth();
            else bleObservationState = "unavailable";
            packet.putString("scanStatus", "蓝牙未开启或不可用");
            push(packet); return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { bleObservationState = "unavailable"; packet.putString("bleError", "BLE 扫描服务不可用"); push(packet); return; }
        if (budgetProtocol == 2) {
            if (budget == null) { packet.putString("scanStatus", "当前请求仅允许被动读取"); push(packet); return; }
            budgetPending = true;
            bleObservationState = "pending";
            long serial = ++budgetSerial;
            budgetDeadline = SystemClock.elapsedRealtime() + 1500;
            packet.putString("scanStatus", "申请实际扫描许可"); push(packet);
            budgetTimeout = () -> {
                if (!gate.enter()) return;
                try {
                    if (budgetPending && serial == budgetSerial) {
                        budgetTimeout = null;
                        revokeBudget();
                        bleObservationState = "timeout";
                        packet.putString("scanStatus", "扫描许可应答超时"); push(packet);
                        resumeActiveCollection();
                    }
                } finally { gate.leave(); }
            };
            handler.postDelayed(budgetTimeout, 1500);
            Bundle request = new Bundle();
            request.putParcelable("reply", IpcReceivers.transport(new ResultReceiver(handler) {
                @Override protected void onReceiveResult(int code, Bundle grant) {
                    if (!gate.enter()) return;
                    boolean ownsRequest = budgetPending && serial == budgetSerial;
                    try {
                        if (!ownsRequest) return;
                        boolean expired = SystemClock.elapsedRealtime() >= budgetDeadline;
                        revokeBudget();
                        if (expired) {
                            bleObservationState = "timeout";
                            packet.putString("scanStatus", "扫描许可应答超时"); push(packet);
                            return;
                        }
                        startGrantedScan(adapter, grant);
                    } catch (RuntimeException e) {
                        bleObservationState = e instanceof SecurityException ? "denied" : "failed";
                        packet.putString("bleError", error(e)); push(packet);
                    } finally { if (ownsRequest) resumeActiveCollection(); gate.leave(); }
                }
            }));
            budget.send(0, request);
            return;
        }
        packet.putString("scanStatus", "采集请求协议不匹配，请更新所有作用域"); push(packet);
    }
    private void startGrantedScan(BluetoothAdapter adapter, Bundle claim) {
        if (claim == null || !claim.getBoolean("allowed")) {
            bleObservationState = "unavailable";
            packet.putString("scanStatus", "扫描请求已过期或失效"); push(packet); return;
        }
        int state = adapter.getState();
        if (state != BluetoothAdapter.STATE_ON) {
            boolean off = state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF;
            if (off) invalidateBluetooth();
            else bleObservationState = "unavailable";
            packet.putString("scanStatus", off ? "蓝牙已关闭，取消扫描" : "蓝牙状态未知，取消扫描"); push(packet); return;
        }
        try {
            scanStarted = SystemClock.elapsedRealtime(); scanWindowStarted = -1; bleFirstResultAt = -1;
            seedBleWindow(scanStarted);
            long serial = ++scanSerial; callback = scanCallback(serial); scanning = true;
            bleObservationState = "pending"; packet.remove("bleError");
            packet.putString("scanStatus", "短时扫描中");
            // Handler deadlines use uptime. Keep only this short scan window awake so
            // locking the phone cannot turn a 2.5s scan into a screen-off background scan.
            if (scanWake == null) {
                PowerManager power = context.getSystemService(PowerManager.class);
                if (power != null) {
                    scanWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NfcSmart:Scan");
                    scanWake.setReferenceCounted(false);
                }
            }
            if (scanWake != null) scanWake.acquire(ScanPolicy.WINDOW_MS + 2000);
            // HyperOS ScanUtil suspends unfiltered scans with Location off. Use real advertisement filters.
            List<ScanFilter> filters = currentAdvertisementFilters();
            // A short on-demand window needs prompt results, including while locked.
            // Stop at the same deadline; passive reads never start this scan.
            ScanSettings settings = scanSettings(adapter);
            bleLegacyOnly = settings.getLegacy();
            scanner.startScan(filters, settings, callback);
            // Registration can block before results can arrive. Keep the ingress cutoff
            // above, but do not subtract registration time from the collection window.
            scanWindowStarted = SystemClock.elapsedRealtime();
            if (scanWake != null) scanWake.acquire(ScanPolicy.WINDOW_MS + 2000);
            scanStarts++; push(packet);
            scanTimeout = post(() -> {
                if (serial != scanSerial || !scanning) return;
                scanTimeout = null;
                stopScan();
                mergeBle();
                int observed = currentBleCount();
                bleObservationState = observed > 0 ? "observed" : "empty";
                packet.putString("scanStatus", "扫描完成，本窗口 BLE " + observed + " · 有效缓存 " + ble.size());
                // Wi-Fi/location ages are not renewed by finishing a BLE scan.
                push(packet);
            }, Math.max(0, scanWindowStarted + ScanPolicy.WINDOW_MS - SystemClock.elapsedRealtime()));
        } catch (RuntimeException e) { scanFailures++; stopScan(); bleObservationState = e instanceof SecurityException ? "denied" : "failed"; packet.putString("bleError", error(e)); push(packet); }
    }
    static ScanSettings scanSettings(BluetoothAdapter adapter) {
        boolean extended = false;
        try { extended = adapter != null && adapter.isLeExtendedAdvertisingSupported(); }
        catch (RuntimeException ignored) { /* Keep a working legacy scan if capability lookup fails. */ }
        return new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0).setLegacy(!extended).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED).build();
    }
    private void setBondedFilterAddresses(List<String> addresses) {
        if (bondedFilterAddresses.equals(addresses)) return;
        bondedFilterAddresses = addresses;
        cachedAdvertisementFilters = null;
    }
    private List<ScanFilter> currentAdvertisementFilters() {
        if (cachedAdvertisementFilters == null)
            cachedAdvertisementFilters = List.copyOf(advertisementFilters(bondedFilterAddresses));
        return cachedAdvertisementFilters;
    }
    /** Every entry is a real non-empty OR filter, so locked scans retain filtered-scan semantics. */
    static List<ScanFilter> advertisementFilters(List<String> bondedAddresses) {
        List<ScanFilter> filters = new ArrayList<>();
        ParcelUuid anyService = new ParcelUuid(new UUID(0, 0));
        filters.add(new ScanFilter.Builder().setServiceUuid(anyService, anyService).build());
        // Android 13+ supports AD-type presence matching. Manufacturer data includes iBeacon
        // and ordinary vendor advertisements even when there is no Service UUID AD field.
        for (int type : new int[]{ScanRecord.DATA_TYPE_FLAGS, ScanRecord.DATA_TYPE_MANUFACTURER_SPECIFIC_DATA,
                ScanRecord.DATA_TYPE_SERVICE_DATA_16_BIT, ScanRecord.DATA_TYPE_SERVICE_DATA_32_BIT,
                ScanRecord.DATA_TYPE_SERVICE_DATA_128_BIT, ScanRecord.DATA_TYPE_LOCAL_NAME_SHORT,
                ScanRecord.DATA_TYPE_LOCAL_NAME_COMPLETE})
            filters.add(new ScanFilter.Builder().setAdvertisingDataTypeWithData(type, new byte[0], new byte[0]).build());
        Set<String> unique = new LinkedHashSet<>();
        for (String value : bondedAddresses) {
            String address = RadioIdentity.mac(value);
            if (!address.isEmpty() && unique.add(address)) {
                filters.add(new ScanFilter.Builder().setDeviceAddress(address).build());
                if (unique.size() == 14) break;
            }
        }
        return filters;
    }
    private void seedBleWindow(long now) {
        Map<String,Integer> retained = bleCache.get(now, true);
        Map<String,Long> retainedTimes = bleCache.observedTimes();
        synchronized (ble) {
            ble.clear(); ble.putAll(retained); bleTimes.clear(); bleTimes.putAll(retainedTimes);
            bleAliases.clear(); cachedBleAliases.forEach((from, to) -> { if (retained.containsKey(to)) bleAliases.put(from, to); });
            bleDetails.clear(); cachedBleDetails.forEach((key, row) -> { if (retained.containsKey(key)) bleDetails.put(key, row); });
            bleWindowKeys.clear();
            bleFlushScheduled = false;
        }
    }
    private int currentBleCount() {
        synchronized (ble) { return bleWindowKeys.size(); }
    }
    private void mergeBle() {
        Bundle original = packet.getBundle("signals"), stamps = packet.getBundle("signalTimes");
        Bundle merged = original == null ? new Bundle() : new Bundle(original);
        Bundle times = stamps == null ? new Bundle() : new Bundle(stamps);
        Bundle previousMeasurements = packet.getBundle("signalMeasurements");
        Bundle measurements = previousMeasurements == null ? new Bundle() : new Bundle(previousMeasurements);
        Bundle previousSampled = packet.getBundle("sampledSignals");
        Bundle sampled = previousSampled == null ? new Bundle() : new Bundle(previousSampled);
        Bundle details = RawEnvironmentDetails.copyRowsExcept(packet.getBundle("signalDetails"), "b:");
        merged.keySet().removeIf(key -> key.startsWith("b:")); times.keySet().removeIf(key -> key.startsWith("b:"));
        measurements.keySet().removeIf(key -> key.startsWith("b:"));
        sampled.keySet().removeIf(key -> key.startsWith("b:"));
        Bundle aliases = new Bundle();
        synchronized (ble) {
            long now = SystemClock.elapsedRealtime();
            bleTimes.entrySet().removeIf(entry -> now < entry.getValue() || now - entry.getValue() >= RadioCache.TTL_MS);
            ble.keySet().retainAll(bleTimes.keySet()); bleDetails.keySet().retainAll(bleTimes.keySet());
            bleWindowKeys.retainAll(bleTimes.keySet());
            bleAliases.entrySet().removeIf(entry -> !ble.containsKey(entry.getValue()));
            ble.forEach(merged::putInt); bleTimes.forEach(times::putLong);
            bleTimes.forEach((key, at) -> { if (ble.containsKey(key)) {
                measurements.putString(key, measurementSession + ":ble:" + at); sampled.putBoolean(key, true);
                BleDetail row = bleDetails.get(key);
                if (row != null && row.matches(at, measurements.getString(key)))
                    details.putBundle(key, row.copy());
            } });
            bleAliases.forEach((from, to) -> { if (ble.containsKey(to)) aliases.putString(from, to); });
            // Keep already published partial results if the scanner subsequently fails. Their
            // native timestamps and generation remain unchanged when the cache is later read.
            bleCache.put(ble, bleTimes); cachedBleAliases = Map.copyOf(bleAliases); cachedBleGeneration = bleScanGeneration;
            cachedBleDetails.keySet().removeIf(key -> !ble.containsKey(key) || !bleDetails.containsKey(key));
            bleDetails.forEach((key, row) -> { if (ble.containsKey(key)) cachedBleDetails.put(key, row); });
        }
        packet.putBundle("bleAliases", aliases);
        packet.putLong("bleScanGeneration", bleScanGeneration);
        packet.putBundle("signalMeasurements", measurements);
        packet.putBundle("sampledSignals", sampled);
        packet.putBundle("signalDetails", details);
        packet.putBundle("signals", merged); packet.putBundle("signalTimes", times);
        // Only the envelope advances. Cached observations keep their native clocks and identity.
        packet.putLong("at", SystemClock.elapsedRealtime());
    }
    private void push(Bundle data) {
        // Startup and post-clear status packets can precede the first context read.
        data.putString("collectorSession", measurementSession);
        data.putLong("collectorStartedAt", collectorStartedAt);
        long newestScan = newestCachedWifiAt;
        for (String key : List.of("wifiPlatformRequestSeq", "wifiPlatformObservedAt", "wifiPlatformTrace", "wifiPlatformStatus"))
            data.remove(key);
        data.putAll(wifiPlatformState);
        data.putString("wifiPlatformPreviousTrace", wifiPlatformPreviousTrace);
        data.putString("wifiScanStatus", wifiScanStatus + " · 请求/接受 " + wifiRequests + "/" + wifiAccepted
            + " · 预热 " + wifiPrewarms + (wifiRequestReason.isEmpty() ? "" : " · " + wifiRequestReason)
            + " · 最近请求结果=" + wifiRequestState + (wifiRequestError.isEmpty() ? "" : "/" + wifiRequestError)
            + " · 调度=" + wifiScheduling
            + " · 通道=" + wifiRequestChannel + "/" + wifiSingleScan.capabilityDetail()
            + " · 原生owner=" + wifiDirectOwner + " · 请求时电源=" + wifiRequestPower
            + " · 主动请求/接受=" + wifiActiveRequests + "/" + wifiActiveAccepted
            + " · 预热接受=" + wifiPrewarmAccepted + " · 未接受=" + wifiRejected
            + (wifiBroadcastAt < 0 ? " · 尚无结果广播" : " · 广播=" + wifiBroadcastAt + "ms/更新=" + wifiResultsUpdated)
            + (wifiReadAt < 0 ? "" : " · 读取=" + wifiReadAt + "ms")
            + " · 读取/保留=" + data.getInt("wifiScanReceived", -1) + "/" + data.getInt("wifiScanUsable", 0)
            + " · 去重有效/容量省略=" + data.getInt("wifiScanEligible", 0) + "/" + data.getInt("wifiScanOmitted", 0)
            + " · 过滤旧时/无效/弱=" + wifiFilteredStale + "/" + wifiFilteredInvalid + "/" + wifiFilteredWeak
            + " · 时间过滤过期/未来/非正=" + wifiFilteredExpired + "/" + wifiFilteredFuture + "/" + wifiFilteredNonpositive
            + " · 过滤前时间范围=" + wifiRawTimestampMin + "～" + wifiRawTimestampMax + "ms"
            + " · 保留最新=" + newestScan + "ms"
            + (data.containsKey("wifiError") ? " · " + data.getString("wifiError") : "")
            + (data.containsKey("wifiConnectionError") ? " · 连接资料读取：" + data.getString("wifiConnectionError") : ""));
        data.putString("cellListener", cellSubscriptions.status() + " · 回调 " + cellCallbacks + " · " + cellUpdateStatus);
        data.putString("bleCoverage", "Service UUID、厂商数据/服务数据/标志/名称广播、最多14个配对地址；短窗口空结果不代表附近没有蓝牙设备");
        if (bleLegacyOnly != null) data.putBoolean("bleLegacyOnly", bleLegacyOnly);
        else data.remove("bleLegacyOnly");
        data.putString("wifiObservationState", wifiObservationState); data.putString("bleObservationState", bleObservationState);
        data.putString("wifiRequestState", wifiRequestState); data.putString("wifiRequestError", wifiRequestError);
        data.putString("wifiScheduling", wifiScheduling);
        data.putInt("wifiFilteredStale", wifiFilteredStale); data.putInt("wifiFilteredInvalid", wifiFilteredInvalid);
        data.putInt("wifiFilteredWeak", wifiFilteredWeak);
        data.putInt("wifiFilteredExpired", wifiFilteredExpired); data.putInt("wifiFilteredFuture", wifiFilteredFuture);
        data.putInt("wifiFilteredNonpositive", wifiFilteredNonpositive);
        data.putLong("wifiRawTimestampMin", wifiRawTimestampMin); data.putLong("wifiRawTimestampMax", wifiRawTimestampMax);
        data.putLong("wifiReadStartedAt", wifiReadStartedAt); data.putLong("wifiReadCompletedAt", wifiReadCompletedAt);
        data.putLong("wifiClockUptimeAt", wifiClockUptimeAt); data.putLong("wifiClockElapsedAt", wifiClockElapsedAt);
        data.putInt("bleWindowCount", currentBleCount());
        if (data.containsKey("scanStatus") && !"仅被动缓存".equals(data.getString("scanStatus")))
            lastActiveStatus = data.getString("scanStatus");
        if (data.containsKey("bleError")) lastActiveStatus = data.getString("bleError");
        data.putLong("activeRequests", activeRequests); data.putString("lastActiveStatus", lastActiveStatus);
        data.putLong("activeRequestedAt", activeRequestedAt); data.putLong("wifiRequestedAt", wifiRequestAt);
        data.putLong("wifiBroadcastAt", wifiBroadcastAt); data.putLong("wifiReadAt", wifiReadAt);
        data.putBoolean("wifiResultsUpdated", wifiResultsUpdated); data.putBoolean("wifiPrewarmAllowed", wifiPrewarmAllowed);
        data.putLong("wifiPrewarmAt", wifiPrewarmAt); data.putLong("wifiPrewarms", wifiPrewarms);
        data.putString("wifiRequestReason", wifiRequestReason);
        data.putLong("wifiNativeNewestAt",newestScan);
        data.putLong("bleStartedAt", scanStarts > 0 ? scanStarted : -1); data.putLong("bleFirstResultAt", bleFirstResultAt);
        data.putLong("cellRequestedAt", cellUpdateAt);
        data.putLong("passiveReads", passiveReads); data.putLong("sensorCacheHits", sensorCacheHits);
        data.putLong("bleCacheHits", bleCacheHits); data.putLong("scanStarts", scanStarts);
        data.putLong("scanDurationMs", scanDurationMs); data.putLong("scanFailures", scanFailures);
        data.putBoolean("deferredBudget", budgetProtocol == 2);
        data.putBoolean("scanInProgress", scanning || budgetPending);
        data.putBoolean("wifiInProgress", wifiPending || wifiRetryTask != null || wifiSingleScan.isInFlight()); data.putBoolean("cellInProgress", cellUpdatePending);
        data.putInt("cellPendingCount", cellUpdates.size());
        data.putBoolean("radioInProgress", scanning || budgetPending || activeCollectionPending || wifiPending || wifiRetryTask != null || wifiSingleScan.isInFlight() || cellUpdatePending);
        if (reply != null) {
            Bundle delivered = data.deepCopy();
            if (!passiveError.isEmpty() && !delivered.containsKey("collectorError"))
                delivered.putString("collectorError", passiveError);
            reply.send(0, delivered);
        }
    }

    private void stopScan() {
        boolean wasScanning;
        synchronized (ble) { wasScanning = scanning; scanning = false; }
        cancel(scanTimeout); scanTimeout = null;
        cancel(bleFlushTask); bleFlushTask = null;
        synchronized (ble) { bleFlushScheduled = false; }
        if (wasScanning && scanWindowStarted >= 0) scanDurationMs += Math.max(0, SystemClock.elapsedRealtime() - scanWindowStarted);
        scanWindowStarted = -1;
        if (wasScanning && scanner != null) try { scanner.stopScan(callback); } catch (RuntimeException ignored) {}
        if (scanWake != null && scanWake.isHeld()) scanWake.release();
    }
    synchronized boolean retire() {
        if (retired) return true;
        if (!gate.retireWhen(() -> !scanning && !budgetPending)) return false;
        retired = true;
        wifiPrewarmAllowed = false;
        stopWifiPreparation(); wifiSingleScan.close();
        clearWifiPlatformProbe(true);
        stopScan();
        // A receiver already removed by the host must not abort the rest of retirement
        // after the gate has irreversibly closed, leaving listeners and a looper alive.
        try { context.unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) {}
        finishWifiRequest();
        stopPassiveListening();
        stopCells();
        handler.removeCallbacksAndMessages(null); reply = null; budget = null; bleCache.clear(); cachedBleDetails.clear(); setCachedWifi(List.of(), "");
        synchronized (ble) { bleDetails.clear(); }
        thread.quitSafely();
        try { thread.join(1500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        // Retirement is irreversible; the emptied looper cannot accept any further gated work.
        return true;
    }
}
