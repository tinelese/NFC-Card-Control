package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.*;
import android.os.Process;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.EnvironmentStatus;
import io.github.tinelese.nfccardcontrol.core.*;
import org.json.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.lang.reflect.Method;
import java.util.*;

final class SmartCoordinator {
    private final WalletRuntime runtime;
    private final ClassLoader loader;
    final SimpleSwipeNotifier notices;
    private Context context;
    private HandlerThread thread;
    private volatile Handler worker;
    private volatile boolean closed, available = true;
    private SharedPreferences prefs;
    private final SmartEngine engine = new SmartEngine(this::trialPositive);
    private final TapExplorer explorer = new TapExplorer();
    private final DailyLearning daily = new DailyLearning();
    private final ObservationLedger observations = new ObservationLedger();
    private VisitTracker visits = new VisitTracker();
    private final SelectionCalibration calibration = new SelectionCalibration();
    private volatile String frameMeasurement = "", tapMeasurement = "", readerMeasurement = "";
    private Map<String,String> frameFeatureMeasurements = Map.of(), tapFeatureMeasurements = Map.of();
    private Map<String,Map<String,String>> frameRawDetails = Map.of(), tapRawDetails = Map.of();
    private int frameRawBudgetOmitted, tapRawBudgetOmitted;
    private String frameCollectionTimeline = "未收到采集时序", tapCollectionTimeline = "未收到采集时序";
    private Map<String,String> frameBoundaryMeasurements = Map.of();
    private SmartEngine.Frame frameBoundaryFrame;
    private EvidenceIdentity lastUnknownIdentity = EvidenceIdentity.unknown();
    private long referenceLearning, referenceRejected, associationPresenceUpdates;
    private String referenceLearningReason = "等待已确认读卡器与新无线采样";
    private final Map<String, String> radioAliases = new HashMap<>();
    private String calibrationContext = "", calibrationMessage = "等待可独立核对的目标反馈";
    private volatile String rejectedVisit = "";
    private final Set<String> rejectedTargets = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final String observationEpoch = UUID.randomUUID().toString();
    private record ExecutionStamp(long sequence, long at, String aid, String contact, String source) {}
    private final LinkedHashMap<String,ExecutionStamp> executionStamps = new LinkedHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong visitSourceSequence = new java.util.concurrent.atomic.AtomicLong();
    private boolean previousIndependent;
    private final ReaderCandidates readerCandidates = new ReaderCandidates();
    private final ExchangeDeduplicator exchanges = new ExchangeDeduplicator();
    private volatile String nativeSessionKey = "";
    private String lastUnknownReaderSession = "";
    private volatile String preparedAid = "";
    private volatile long preparedAt = -1, preparedAfterTap = -1;
    private long mergedScenes, mergedChoices, duplicateExchanges, nativeHciCount;
    private String lastChoiceKey = "", effectiveChoice = "等待选择";
    private long lastChoiceAt = -1;
    private long candidateRetryAt = -1, candidateRetryTicket;
    private Runnable candidateRetryTask;
    private volatile String tapInitialAid = "", tapSubmittedAid = "", tapActivationAid = "", tapExchangeAid = "";
    private final ArrayDeque<String> learningTrace = new ArrayDeque<>();
    private long nativeHints;
    private volatile long nativeCandidateRevision = -1, nativeCandidateAt = -1;
    /** Diagnostic only; execution authority is always read from ReaderCandidates. */
    private record RequestDiagnostic(String contact, boolean complete, long epoch, String detail,
                                     Set<String> conflicts, long conflictAt) {
        private RequestDiagnostic { conflicts = Set.copyOf(conflicts); }
        private RequestDiagnostic(String contact, boolean complete, long epoch, String detail) {
            this(contact, complete, epoch, detail, Set.of(), -1);
        }
    }
    private volatile RequestDiagnostic requestDiagnostic = new RequestDiagnostic("", false, -1, "尚无原生请求");
    private record ContactConflict(String contact, Set<String> aids, long observedAt) {
        private ContactConflict { aids = Set.copyOf(aids); }
    }
    /** Known ambiguity survives a directory/cache loss; it grants no positive score. */
    private volatile ContactConflict contactConflict = new ContactConflict("", Set.of(), -1);
    private String nativeReason = "尚无读卡器候选";
    private final ArrayDeque<String> decisionTrace = new ArrayDeque<>();
    private long decisionTraceTap = -1;
    private long decisionTraceOmitted;
    private String tapDecisionDetail = "";
    private final Map<Object, Boolean> explicitOutcomes = Collections.synchronizedMap(new WeakHashMap<>());
    private record ParsedProof(String aid, String fingerprint, String contact, long tap, long attempt, long at) {}
    private record ParseTicket(String fingerprint, long at, String contact, long tap, long attempt) {}
    private record ReferenceProof(String aid, String referenceId, long commandAt, String measurement,
                                  long hciAt, String contact, long tap, long attempt) {}
    private final ArrayDeque<ParsedProof> nativeProofs = new ArrayDeque<>();
    private final Map<Object,ParsedProof> parsedProofs = Collections.synchronizedMap(new WeakHashMap<>());
    private volatile Set<String> accessAids = Set.of();
    private volatile long accessCatalogRevision;
    private volatile boolean accessCatalogChanging;
    private boolean accessCatalogInitialized;
    private boolean readerCatalogPublished;
    /** Real RX must postdate every observed catalog boundary, even after S -> S' -> S. */
    private volatile long requestObservedAfter = -1;
    private volatile long tapSerial, tapStarted, touchUntil, correctionSerial;
    private volatile long contactReadySerial = -1;
    private record HeldFallback(long tap,String session,long at,String failedAid,long attempt,boolean repeated,boolean stalled,long epoch) {
        HeldFallback(long tap,String session,long at,String failedAid,long attempt,boolean repeated) {
            this(tap,session,at,failedAid,attempt,repeated,false,-1);
        }
    }
    private final Set<String> stalledAttemptAids = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile HeldFallback heldFallback;
    private long heldCompletedAt = -1, heldCompletedAttempt = -1;
    private long handledTap = -1;
    private volatile long transactionTap = -1, deliveryTap = -1;
    private volatile String deliveryAid = "";
    private volatile long deliverySerial;
    private volatile long rfOnCount, rfOffCount, transactionCount, readerCalls, simpleSwitches;
    private volatile boolean simpleTap;
    private String lastSwitch = "尚未提交自动切卡";
    private String lastAttempt = "尚未进入选卡决策";
    private long acceptedFields, choiceAttempts;
    private volatile long manualAt = -1;
    private volatile String manualRequestId = "";
    private volatile long manualTap = -1, manualConfirmedAt = -1;
    private volatile String manualPrevious = "";
    private volatile SmartEngine.Frame manualScene;
    private volatile long decisionRevision, environmentRevision, cardsRevision;
    private volatile long decisionCardRevision = -1;
    private volatile String deliveryReason = "";
    private long reservationSerial;
    private boolean busyRetryScheduled;
    private volatile long pendingOffAt = -1, lastNativeFieldAt = -1;
    private volatile String lastNativeFieldType = "", lastNativeFieldSession = "";
    private volatile long contactPresenceAt = -1, contactEndedAt = -1, contactNativeOffAt = -1;
    private final Handler fieldHandler = new Handler(Looper.getMainLooper());
    private volatile SwipePage swipePage;
    private volatile long pageTouch = -1;
    private volatile long touchRevision,manualTouchRevision;
    private volatile ManualDisplay manualDisplay;
    private record ManualDisplay(SwipePage page, CardState state, long user, long touches, long tap) {}
    private record PageHold(long tap, CardState state) {}
    private volatile PageHold pageHold;
    private final java.util.concurrent.atomic.AtomicBoolean pageQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable refreshPage = this::refreshVisiblePage;
    private void refreshVisiblePage() {
        pageQueued.set(false);
        if (!runtime.gate.enter()) return;
        try { syncPage(); } finally { runtime.gate.leave(); }
    }
    private Runnable fieldOffTask;
    private volatile long lastFieldOffAt = -1;
    private volatile long suppressedRfPopups;
    private String observedReader = "";
    private long observedReaderAt = -1;
    private ResultReceiver readerReply;
    private PowerManager.WakeLock learningWake;
    private Runnable pendingLearning;
    private Runnable learningTask, causalLearningTask, causalDeadlineTask, pendingCaptureRefresh;
    private long causalCaptureStartAt = -1, causalCaptureDeadline = -1;
    private static final long CAUSAL_DELIVERY_WINDOW_MS = 3000;
    private record LearningCapture(SmartEngine.Frame frame, EvidenceIdentity identity,
                                   Map<String,Map<String,String>> rawDetails, ContactEvidence contact, int rawBudgetOmitted,
                                   String collectionTimeline, String contactStatus, String hciTimeline) {
        private LearningCapture(SmartEngine.Frame frame, EvidenceIdentity identity,
                Map<String,Map<String,String>> rawDetails, ContactEvidence contact, int rawBudgetOmitted,
                String collectionTimeline, String contactStatus) {
            this(frame, identity, rawDetails, contact, rawBudgetOmitted, collectionTimeline, contactStatus, collectionTimeline);
        }
    }
    private static final class PendingCapture {
        LearningCapture value;
        PendingCapture(LearningCapture value) { this.value = value; }
    }
    private PendingCapture pendingLearningCapture;
    private final Object refreshToken = new Object();
    private record RefreshKey(long epoch, long contact, String learnAid) {}
    private static final class QueuedRefresh {
        boolean scan, evaluateCached;
        QueuedRefresh(boolean scan) { this.scan = scan; evaluateCached = !scan; }
    }
    private final Map<RefreshKey, QueuedRefresh> queuedRefreshes = new HashMap<>();
    private ResultReceiver radioReply;
    private volatile String radioSubscription = "";
    private long cardsReadAt = -1, cardsReadContact = -1;
    private boolean radioRefreshQueued;
    private boolean radioCatalogDirty = true;
    private long pendingLearningTicket, learningContinuations;
    private volatile String manualSource = "无", touchAid = "";
    private long explorerTap;
    private final ArrayDeque<String> trace = new ArrayDeque<>();
    private String traceText = "";
    private String lastTrace = "";
    private long lastTraceAt;
    private int traceRepeats;
    private volatile long diagnosticGeneration, diagnosticTapFloor = -1;
    private long diagnosticAppliedGeneration;
    private synchronized void trace(String message) {
        if (message.startsWith("#")) {
            int end = message.indexOf(' ');
            if (end > 1) try {
                if (Long.parseLong(message.substring(1, end)) <= diagnosticTapFloor) return;
            } catch (NumberFormatException ignored) { /* Non-contact diagnostics remain visible. */ }
        }
        long now = SystemClock.elapsedRealtime();
        if (message.equals(lastTrace) && !trace.isEmpty()) { trace.removeLast(); traceRepeats++; }
        else { lastTrace = message; lastTraceAt = now; traceRepeats = 1; }
        trace.addLast(lastTraceAt / 1000 + "s " + message + (traceRepeats > 1 ? "（重复 " + traceRepeats + " 次）" : ""));
        while (trace.size() > 96) trace.removeFirst();
        traceText = null;
    }
    private volatile boolean tapWasPredicted, tapWasExplored;
    private boolean quietRetryScheduled;
    private volatile long attemptRevision;
    private volatile long attemptStarted = -1;
    private volatile String tapSelectedAid = "";
    private String lastUnknownAid = "";
    private SmartEngine.Frame lastUnknownFrame;
    private long lastUnknownTap = -1, unknownExchanges, parsedSuccesses, parsedFailures;
    private String outcome = "尚无刷卡结果";
    private final Set<String> tapCandidates = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private String dailyMessage = "等待日常刷卡证据";
    private volatile DailyLearning.Evidence tapEvidence;
    private volatile SmartEngine.Frame tapFrame;
    private long tapFrameAt;
    private int autoSamples, inferredSamples;
    private long correctedThrough = -1;
    private final java.util.concurrent.atomic.AtomicLong learningEpoch = new java.util.concurrent.atomic.AtomicLong();
    private final Set<Long> resolvedTaps = java.util.concurrent.ConcurrentHashMap.newKeySet(), strongTaps = java.util.concurrent.ConcurrentHashMap.newKeySet();

    enum QuickMode { OFF, DEFAULT, SMART }
    private volatile QuickMode quickMode = QuickMode.OFF;
    private volatile boolean modeChangePending, modeDecisionReady;
    private volatile long modeRevision;
    private volatile boolean systemLocationEnabled, locationEnabled;
    private Runnable modeReadTask;
    private volatile boolean enabled, rfActive, selectionLocked;
    private volatile long manualUntil;
    private volatile String manualAid = "", expectedAuto = "", actual = "";
    private final Object cardStateLock = new Object();
    private long cardStateRevision;
    private volatile long activationSequence;
    private record InterruptedSwitch(long tap, long ticket, long user, long mode, long catalog,
            long attempt, CardState original, ReaderCandidates.CompleteRequestLease request,
            long rejectedAt, SwipePage page) {}
    private volatile InterruptedSwitch interruptedSwitch;
    private volatile long recoveredTap = -1;
    // Volatile page callbacks may outlive a tap. Evidence belongs to a physical card revision,
    // never to the default-card cache or a submitted model prediction.
    private static final long POPUP_EVIDENCE_MS = 12_000;
    private static final long POPUP_SWITCH_HOLD_MS = 3_000;
    private record PopupEvidence(CardState card, long at) {}
    private record PopupHold(CardState previous, String target, String request, String contact,
                             long tap, long attempt, long correction, long at) {}
    private PopupEvidence popupEvidence;
    private PopupHold popupHold;
    // Unlike physical evidence, a canceled execution hold must not revive after confirmed departure.
    private long popupBoundaryAt = -1, popupRevision, popupHoldRevision;
    private volatile String popupDecision = "尚无自动刷卡页请求";
    private volatile long keptAutomaticPopups;
    record CardState(String aid, long revision) {}
    record PopupStamp(long revision, long at) {}
    CardState cardState() { synchronized (cardStateLock) { return new CardState(actual, cardStateRevision); } }
    PopupStamp popupStamp() { synchronized (cardStateLock) { return new PopupStamp(popupRevision, SystemClock.elapsedRealtime()); } }
    interface CacheUpdate { void run() throws Exception; }
    boolean observationCurrent(String aid, long observedRevision, long executionRevision) {
        synchronized (cardStateLock) {
            return cardStateRevision == observedRevision && (observedRevision <= executionRevision || actual.equalsIgnoreCase(aid));
        }
    }
    boolean updateCacheIfCurrent(String aid, long observedRevision, long executionRevision, CacheUpdate update) throws Exception {
        synchronized (cardStateLock) {
            if (cardStateRevision != observedRevision || observedRevision > executionRevision && !actual.equalsIgnoreCase(aid)) return false;
            update.run(); return true;
        }
    }
    private volatile String expectedRequest = "";
    private volatile Map<String, Object> cardObjects = Map.of();
    private List<SmartEngine.Card> cards = List.of();
    private List<Point> points = List.of();
    private volatile SmartEngine.Decision decision = new SmartEngine.Decision("", false, "等待环境数据", List.of());
    private volatile Bundle status = new Bundle();
    private volatile SmartEngine.Frame frame = new SmartEngine.Frame(Map.of(), Set.of(), -90001, 0);
    private final Map<String, Integer> hints = new HashMap<>();
    private String previousSwipe = "";
    private long previousTime, lastRadioRequest, lastActivation;
    // Separate persisted wall time from elapsed RF time; tests advance both clocks explicitly.
    private java.util.function.LongSupplier wallClock = System::currentTimeMillis;
    private volatile long lastHint;
    private boolean previousTrusted;
    private final RfSession rfSession = new RfSession();
    private volatile boolean selectionScheduled;
    private volatile Object readerHelper;
    private byte[] salt;
    private Mac identifierMac;
    private String lastFenceRaw;
    private final Map<String, String> sites = new HashMap<>();
    private long modelWrites, modelWriteSkips;
    private LearningPersistence.Data persisted;
    private String persistedCalibration = "", persistenceStatus = "";
    private String persistenceSaveStatus = "", persistenceSourceStatus = "";
    private boolean persistenceSaveFailed;
    private SelectionCalibration.Snapshot persistedCalibrationState;
    private long calibrationSerializations, calibrationWriteSkips;
    private boolean modelReadBlocked, calibrationReadBlocked;
    private volatile long learningDataGeneration;
    private volatile long pendingReaderClear = -1;
    private long minimumReaderGeneration = -1, readerClearRetryAt = -1, clearedTap = -1;
    private final Set<String> reconciledProtocolWithdrawals = new HashSet<>();
    private boolean referenceReconciliationDirty;
    private volatile Map<String,Set<String>> readerReferenceAuthority = Map.of();
    private long readerReferenceGeneration = -1, readerReferenceRevision = -1;
    private String readerReferencePublisher = "";
    private long readerReferencePublisherStarted = -1;
    private EvidenceIdentity previousSwipeIdentity = EvidenceIdentity.unknown();
    private SmartEngine.Sample trialPositive(SmartEngine.Sample sample) {
        return TrialHistoryProjection.positive(sample, observations.visits);
    }
    private LearningPersistence.Data modelSnapshot() {
        captureLearningSamples();
        return new LearningPersistence.Data(List.copyOf(engine.samples), List.copyOf(engine.trips),
            List.copyOf(daily.tentative), List.copyOf(observations.visits), autoSamples, inferredSamples,
            visits.snapshot(), engine.sceneMemory.snapshot());
    }
    private LearningBrowserModel.State browserState() {
        return new LearningBrowserModel.State(observations, engine, daily, cards, wallClock.getAsLong());
    }
    private void captureLearningSamples() {
        observations.captureSamples(LearningBrowserModel.allSamples(browserState()));
    }
    private void synchronizeDaily(long wall) {
        daily.setEligibleAids(accessAids);
        LearningBrowserModel.synchronizeDaily(new LearningBrowserModel.State(observations, engine, daily, cards, wall));
    }
    private record Point(String aid, double lat, double lon, int radius) {}
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if ("com.android.nfc_extras.action.RF_FIELD_OFF_DETECTED".equals(i.getAction())) {
                if (!runtime.gate.enter()) return;
                try {
                    long now = SystemClock.elapsedRealtime();
                    boolean nativeOwnsContact = !nativeSessionKey.isEmpty()
                        && nativeSessionKey.equals(lastNativeFieldSession) && lastNativeFieldAt >= 0
                        && now >= lastNativeFieldAt && now - lastNativeFieldAt <= 5000;
                    if (!nativeOwnsContact) fieldOff(now);
                } finally { runtime.gate.leave(); }
            }
            else if (Intent.ACTION_SCREEN_ON.equals(i.getAction()) && enabled) refresh(previousTime > 0 && SystemClock.elapsedRealtime() - previousTime < 180000, "");
        }
    };
    private void fieldOff(long at) {
        rfOffCount++;
        lastFieldOffAt = at;
        if (pendingOffAt >= 0 || !rfActive) return;
        pendingOffAt = at; rfSession.suspend(at);
        fieldOffTask = () -> {
            fieldOffTask = null;
            if (!runtime.gate.enter()) return;
            try { if (pendingOffAt == at) finishFieldOff(at); } finally { runtime.gate.leave(); }
        };
        fieldHandler.postDelayed(fieldOffTask, TapExplorer.MIN_OFF_MS);
    }
    private void cancelFieldOff() {
        if (fieldOffTask != null) fieldHandler.removeCallbacks(fieldOffTask);
        fieldOffTask = null; pendingOffAt = -1;
    }
    private void finishFieldOff(long at) {
        SwipePage leavingPage = swipePage;
        if (leavingPage != null) leavingPage.cancel();
        cancelPopupHold();
        cancelFieldOff(); rfActive = false; selectionLocked = false; heldFallback = null; rfSession.finish();
        if (at == contactNativeOffAt && at >= attemptStarted) contactEndedAt = at;
        long serial = tapSerial;
        if (manualTap == serial && manualConfirmedAt >= manualAt && actual.equals(manualAid)) {
            manualUntil = 0; trace("移开后释放本次手动优先");
        }
        String summary = "进入=" + cardName(tapInitialAid) + "、已下发=" + cardName(tapSubmittedAid)
            + "、激活回调=" + cardName(tapActivationAid) + "、最近HCI=" + cardName(tapExchangeAid)
            + "、最近决策=" + effectiveChoice;
        post(() -> { if (explorerTap == serial) { explorer.off(at); visits.off(at, SystemClock.elapsedRealtime(), wallClock.getAsLong()); persistVisitSource(); }
            refreshPendingCapture(); scheduleLearning(); trace("#" + serial + " 已移开感应区 · " + summary); }, 0);
        synchronized (hints) { hints.clear(); }
    }
    private void subscribeReader() {
        if (readerReply == null) readerReply = IpcReceivers.transport(new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle event) {
                if (!runtime.gate.enter()) return;
                try { nativeEvent(event); } finally { runtime.gate.leave(); }
            }
        });
        Bundle request = new Bundle(); request.putParcelable("reply", readerReply);
        request.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        try {
            Bundle state = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerSubscribe", null, request);
            if (state == null || !(state.get("candidateSchema") instanceof Integer schema)
                    || schema != EnvironmentProvider.CANDIDATE_SCHEMA || !(state.get("rfState") instanceof Bundle field)) return;
            String type = field.getString("type", "");
            if (!type.equals("RF_ON") && !type.equals("RF_OFF")) return;
            Bundle originalField = field.deepCopy(), originalCandidate = null;
            // Only an authenticated RF edge can establish a contact. The independent
            // candidate snapshot retains its original request/epoch and may already
            // have been replaced when it reaches the ordinary admission path below.
            if (type.equals("RF_ON")) {
                try {
                    Bundle candidate = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY),
                        "readerCandidateState", null, candidateContract());
                    if (candidate != null && candidate.get("candidateSchema") instanceof Integer candidateSchema
                            && candidateSchema == EnvironmentProvider.CANDIDATE_SCHEMA
                            && "CANDIDATE".equals(candidate.getString("type"))
                            && field.getString("session", "").equals(candidate.getString("session", "")))
                        originalCandidate = candidate.deepCopy();
                } catch (RuntimeException unavailable) {
                    // A failed optional candidate read cannot discard the real RF edge.
                }
            }
            Bundle replayCandidate = originalCandidate;
            // Keep live callbacks and subscription recovery on the same RF handler.
            // A newer OFF delivered while the Binder reads were in flight wins by
            // source time; neither replay acquires a new observation timestamp.
            fieldHandler.post(() -> {
                if (!runtime.gate.enter()) return;
                try { nativeEvent(originalField); if (replayCandidate != null) nativeEvent(replayCandidate); }
                finally { runtime.gate.leave(); }
            });
        }
        catch (RuntimeException e) { nativeReason = "原生事件订阅失败：" + e.getClass().getSimpleName(); }
    }
    void nativeEvent(Bundle event) {
        if (!enabled || event == null) return;
        long at = event.getLong("at", -1), now = SystemClock.elapsedRealtime();
        if (at < 0 || now < at || now - at > 3000) return;
        String type = event.getString("type", ""), value = event.getString("value", "");
        if (type.equals("RF_ON") || type.equals("RF_OFF")) {
            String contact = event.getString("session", "");
            // A retained OFF can precede a new generic tap while its native ON is
            // still in flight. The 250ms ON binding tolerance supplies no identity
            // for that older OFF; it must not suspend the newer unbound contact.
            // Equality remains admissible at millisecond resolution, as does an
            // OFF observed after this tap began (including a pending same-tap OFF).
            if (type.equals("RF_OFF") && rfActive && nativeSessionKey.isEmpty() && at < tapStarted) return;
            // Re-subscribing must not repeat a field edge or renew the OFF debounce.
            // An equal-millisecond OFF is the conservative final boundary.
            if (at < lastNativeFieldAt || at == lastNativeFieldAt
                    && (lastNativeFieldType.equals("RF_OFF")
                        || type.equals(lastNativeFieldType) && contact.equals(lastNativeFieldSession))) return;
            if (type.equals("RF_OFF") && rfActive && !nativeSessionKey.isEmpty() && !contact.isEmpty()
                    && !nativeSessionKey.equals(contact)) return;
            lastNativeFieldAt = at; lastNativeFieldType = type; lastNativeFieldSession = contact;
        }
        if (type.equals("RF_OFF")) {
            if (!nativeSessionKey.isEmpty() && nativeSessionKey.equals(event.getString("session", "")) && at >= attemptStarted)
                contactNativeOffAt = at;
            fieldOff(at); return;
        }
        if (type.equals("RF_ON")) {
            if (!nativeSessionKey.isEmpty() && nativeSessionKey.equals(event.getString("session", "")) && at >= attemptStarted) {
                contactPresenceAt = Math.max(contactPresenceAt, at); contactEndedAt = -1;
            }
            nfcIntent(context, new Intent("com.miui.nfc.action.RF_ON").putExtra("native", true)
                .putExtra("observedAt", at).putExtra("nativeSession", event.getString("session", ""))); return;
        }
        long serial = tapSerial;
        if (type.equals("STALLED")) {
            if (!nativeSessionKey.equals(event.getString("session","")) || at<attemptStarted || !accessAids.contains(value)
                    || !value.equals(actual) || evidenceResolvedStrong(serial)) return;
            stalledAttemptAids.add(value);
            long stalledRevision=attemptRevision;
            post(() -> {
                if (serial!=tapSerial || stalledRevision!=attemptRevision || !value.equals(actual)
                        || !stalledAttemptAids.contains(value)) return;
                cancelLearning();
                if (value.equals(lastUnknownAid) && lastUnknownTap==serial) retractUnknown(value,lastUnknownFrame);
                dailyMessage="本次交换后持续寻卡未进展，未将当前卡学习为现场目标";
                save(); publish(dailyMessage);
            },0);
            return;
        }
        if (type.equals("DISCOVERY")) {
            if (!rfActive || nativeSessionKey.isEmpty() || !nativeSessionKey.equals(event.getString("session",""))
                    || at < tapStarted || at < lastNativeFieldAt || now-at > 1500) return;
            if (!"open".equals(value) && !"repeat".equals(value) && !"stalled".equals(value)) { heldFallback = null; return; }
            long epoch = event.getLong("discoveryEpoch",-1);
            if (epoch < 1) return;
            boolean stalled = "stalled".equals(value);
            boolean repeated = "repeat".equals(value) || stalled;
            if (transactionTap == serial && !repeated || pendingOffAt >= 0 || now-tapStarted > 30000) return;
            if (selectionLocked) {
                // Only a finished request with its current card observed may be
                // advanced. A queued/binding/unknown activation remains locked.
                if (!repeated || !expectedRequest.isEmpty() || heldCompletedAttempt != attemptRevision
                        || heldCompletedAt < tapStarted || at-heldCompletedAt < 600
                        || !actual.equals(tapSubmittedAid)) return;
                HeldFallback next = new HeldFallback(serial,nativeSessionKey,at,"",attemptRevision,true,stalled,epoch);
                if (!heldFallbackCurrent(next) || !rfSession.retryEvidence(at)) return;
                selectionLocked = false; selectionScheduled = false;
            }
            heldFallback = new HeldFallback(serial,nativeSessionKey,at,"",attemptRevision,repeated,stalled,epoch);
            post(() -> {
                if (serial == tapSerial && heldFallback != null && !selectionLocked) {
                    lastChoiceKey = ""; evaluate(false); forwardChoice(simpleTap ? null : readerHelper);
                }
            },0);
        } else if (type.equals("SCENE")) {
            post(() -> {
                if (pendingReaderClear >= 0 || serial != tapSerial || at < tapStarted - 250 || value.length() > 80) return;
                boolean changed = !observedReader.equals(value);
                observedReader = value; observedReaderAt = at;
                if (!changed) { mergedScenes++; return; }
                if (value.isEmpty()) frame = withoutReader(frame);
                frame = withReader(frame, now);
                if (rfActive && !selectionLocked) { evaluate(false); forwardChoice(simpleTap ? null : readerHelper); }
            }, 0);
        } else if (type.equals("HCI")) {
            if (!accessAids.contains(value) || at < tapStarted - 250
                || !event.getString("session", "").equals(nativeSessionKey)) return;
            heldFallback = null;
            synchronized (cardStateLock) {
                if (at > popupBoundaryAt && actual.equalsIgnoreCase(value))
                    rememberPopupEvidenceLocked(at);
            }
            rfSession.exchange(at); transactionTap = serial;
            String fingerprint = event.getString("fingerprint", "");
            if (at > attemptStarted && HciFingerprint.valid(fingerprint)) synchronized (nativeProofs) {
                nativeProofs.addLast(new ParsedProof(value, fingerprint, nativeSessionKey, serial, attemptRevision, at));
                while (nativeProofs.size() > 32) nativeProofs.removeFirst();
            }
            ReferenceProof reference = referenceProof(event, value, at, serial);
            nativeHciCount++; recordExchange(value, "native", at, reference);
        } else if (type.equals("CANDIDATE")) {
            // A catalog boundary and candidate replacement are one short local
            // transaction. No Provider call occurs while holding this monitor.
            synchronized (this) {
            if (pendingReaderClear >= 0 || minimumReaderGeneration >= 0
                    && event.getLong("readerLearningGeneration", -1) < minimumReaderGeneration) return;
            String contact = event.getString("session", "");
            if (serial != tapSerial || !rfActive || at < tapStarted - 250 || !contact.equals(nativeSessionKey)) return;
            long revision = event.getLong("revision", -1);
            if (revision < 0 || revision < nativeCandidateRevision || revision == nativeCandidateRevision && at < nativeCandidateAt) return;
            nativeCandidateRevision = revision; nativeCandidateAt = at;
            Bundle rawMatches = event.getBundle("matches");
            boolean requestComplete = event.getBoolean("requestComplete", false);
            Set<String> requestEligible = requestEligible(event);
            Set<String> requestConflicts = requestAids(event, "requestConflicts");
            long conflictAt = event.getLong("requestConflictAt", -1);
            long qualifiedAt = event.getLong("requestQualifiedAt", -1), requestAt = event.getLong("requestObservedAt", -1);
            long requestEpoch = event.getLong("requestEpoch", -1);
            if (!value.isEmpty() && !accessAids.contains(value) || rawMatches == null || rawMatches.size() > 16 || requestEligible == null
                    || requestConflicts == null || !(event.get("requestConflictAt") instanceof Long)
                    || (!requestConflicts.isEmpty() ? requestConflicts.size() < 2 || !requestEligible.equals(accessAids)
                        || !requestEligible.containsAll(requestConflicts) || !value.isEmpty() || requestComplete || event.getBoolean("evidenceReady", false)
                        || conflictAt < 0 || conflictAt > at || conflictAt <= requestObservedAfter : conflictAt != -1)
                    || (requestComplete ? !requestEligible.equals(accessAids) || rawMatches.size() != 1
                        || value.isEmpty() || !rawMatches.containsKey(value) || qualifiedAt < 0 || requestAt < qualifiedAt
                        || requestAt > at || at - requestAt > 1500 || requestAt <= requestObservedAfter || requestEpoch < 0
                        : requestConflicts.isEmpty() && !requestEligible.isEmpty() || qualifiedAt != -1 || requestAt != -1 || requestEpoch != -1)) {
                invalidateNativeCandidate(contact, "原生请求资格或全卡集合异常，旧资格已撤回"); return;
            }
            // Invalidate admission immediately, before queued decision work can run.
            Map<String,Integer> matches = new TreeMap<>();
            for (String aid : rawMatches.keySet()) {
                if (!(rawMatches.get(aid) instanceof Integer score) || score < 0 || score > 100) {
                    invalidateNativeCandidate(contact, "原生候选分数异常，旧资格已撤回"); return;
                }
                if (accessAids.contains(aid)) matches.put(aid, score);
            }
            if (requestComplete && (matches.size() != 1 || matches.getOrDefault(value, 0) < 95)) {
                // Filtering an anomalous batch must never turn it into single-card authority,
                // or leave the previous complete capability live while decision work is queued.
                invalidateNativeCandidate(contact, "完整请求候选集合异常，旧资格已撤回"); return;
            }
            boolean changed = readerCandidates.replace(matches, contact, revision, at,
                event.getBoolean("evidenceReady", false), requestComplete, qualifiedAt, requestAt, requestEpoch, requestEligible,
                requestConflicts, conflictAt);
            if (readerCandidates.lease(accessAids, at).snapshotRevision() != revision) {
                invalidateNativeCandidate(contact, "原生快照未通过当前竞争约束，旧正资格已撤回"); return;
            }
            if (requestComplete) {
                var accepted = readerCandidates.completeRequestLease(value, contact, accessAids, at);
                if (accepted == null || accepted.snapshotRevision() != revision || accepted.requestEpoch() != requestEpoch
                        || accepted.qualifiedAt() != qualifiedAt || accepted.requestObservedAt() != requestAt) {
                    invalidateNativeCandidate(contact, "完整请求版本或时序异常，旧资格已撤回"); return;
                }
            } else if (!requestConflicts.isEmpty() && (!requestConflicts.equals(readerCandidates.requestConflicts(contact, accessAids))
                    || conflictAt != readerCandidates.requestConflictAt()
                    || revision != readerCandidates.lease(accessAids, at).snapshotRevision())) {
                invalidateNativeCandidate(contact, "协议竞争版本或时序异常，旧资格已撤回"); return;
            }
            requestDiagnostic = new RequestDiagnostic(contact, requestComplete, requestEpoch,
                requestDiagnosticDetail(event.getString("detail", "")),
                readerCandidates.requestConflicts(contact, accessAids), readerCandidates.requestConflictAt());
            if (!requestDiagnostic.conflicts().isEmpty())
                rememberContactConflict(contact, requestDiagnostic.conflicts(), requestDiagnostic.conflictAt());
            else if (requestComplete && contact.equals(contactConflict.contact()) && requestAt > contactConflict.observedAt())
                contactConflict = new ContactConflict("", Set.of(), -1);
            long candidateCatalog = accessCatalogRevision;
            post(() -> {
                if (pendingReaderClear >= 0 || serial != tapSerial || !rfActive || candidateCatalog != accessCatalogRevision
                        || revision != nativeCandidateRevision || at != nativeCandidateAt) return;
                readerMeasurement = event.getString("measurement", "");
                nativeHints++;
                boolean sceneChanged = false;
                if (event.containsKey("scene")) {
                    String scene = event.getString("scene", "");
                    if (scene.length() <= 80) {
                        sceneChanged = !observedReader.equals(scene);
                        if (scene.isEmpty()) frame = withoutReader(frame);
                        observedReader = scene; observedReaderAt = at;
                        frame = withReader(frame, now);
                    }
                }
                nativeReason = event.getString("detail", value.isEmpty() ? "原生候选已撤回" : "原生协议独立匹配");
                if (changed || sceneChanged || interruptedSwitch != null && requestComplete) {
                    evaluate(false); forwardChoice(simpleTap ? null : readerHelper);
                }
                publish(nativeReason);
            }, 0);
            }
        }
    }
    private void recordExchange(String aid, String source, long at) {
        recordExchange(aid, source, at, null);
    }
    private ReferenceProof referenceProof(Bundle event, String aid, long at, long serial) {
        if (pendingReaderClear >= 0 || minimumReaderGeneration >= 0
                && event.getLong("readerLearningGeneration", -1) < minimumReaderGeneration) return null;
        if (!event.containsKey("readerReference") && !event.containsKey("readerReferenceAt") && !event.containsKey("readerMeasurement")) return null;
        if (!(event.get("readerReference") instanceof String id) || id.isEmpty() || id.length() > 120
                || !(event.get("readerMeasurement") instanceof String measurement) || measurement.isEmpty() || measurement.length() > 120
                || !(event.get("readerReferenceAt") instanceof Long observed)) return rejectReference("协议引用字段不完整");
        if (!readerReferenceAuthority.getOrDefault(aid, Set.of()).contains(id))
            return rejectReference("引用父模板尚未取得当前协议格式授权");
        if (nativeSessionKey.isEmpty() || id.equals(nativeSessionKey) || observed < tapStarted || observed < attemptStarted
                || observed > at || at - observed > 3000) return rejectReference("协议引用不属于当前交换时间或引用了本次接触");
        // RF_ON has queued visits.begin, but its worker may not have run yet. Bind the
        // target against that ordered state in evidence(), after the RF task executes.
        return new ReferenceProof(aid, id, observed, measurement, at, nativeSessionKey, serial, attemptRevision);
    }
    private ReferenceProof rejectReference(String reason) {
        referenceRejected++; referenceLearningReason = reason; return null;
    }
    private void recordExchange(String aid, String source, long at, ReferenceProof reference) {
        if (source.equals("native") && !nativeSessionKey.isEmpty() && at >= attemptStarted && at >= tapStarted
                && aid.equals(tapSelectedAid.isEmpty() ? actual : tapSelectedAid)) contactPresenceAt = Math.max(contactPresenceAt, at);
        runtime.controlEvidence(aid, "hci", at, -1, tapSerial);
        if (!exchanges.accept(tapSerial, aid, source, at)) {
            duplicateExchanges++;
            // Wallet delivery can precede the native proof for this exact exchange.
            // Upgrade its pending source without counting the exchange a second time.
            if (reference != null) evidence(aid, DailyLearning.Evidence.PROTOCOL_REFERENCE, at, reference.tap(), reference.attempt(), reference);
            return;
        }
        if (at >= tapStarted - 250) tapExchangeAid = aid;
        // A host list refresh can restore position zero after the activation
        // callback. Reconcile on the target exchange without treating it as proof.
        if (swipePage != null && aid.equals(tapSubmittedAid) && aid.equals(actual) && at >= attemptStarted)
            requestPageSync();
        unknownExchanges++; outcome = "协议交换：门控结果未知（跨来源已去重）";
        trace("#" + tapSerial + " HCI " + cardName(aid) + " · " + source + "（非放行确认）");
        notices.exchange(aid, at);
        if (reference == null) evidence(aid, DailyLearning.Evidence.REPORTED, at);
        else evidence(aid, DailyLearning.Evidence.PROTOCOL_REFERENCE, at, reference.tap(), reference.attempt(), reference);
    }
    private SmartEngine.Frame withReader(SmartEngine.Frame original, long cutoff) {
        if (observedReader.isEmpty() || observedReaderAt < tapStarted - 250 || observedReaderAt > cutoff || cutoff - observedReaderAt > 30000) return original;
        try {
            Map<String, Integer> signals = new HashMap<>(original.signals()); Map<String, Long> times = new HashMap<>(original.observed());
            signals.keySet().removeIf(k -> k.startsWith("r:")); times.keySet().removeIf(k -> k.startsWith("r:"));
            String key = "r:" + hash(observedReader); signals.put(key, -40); times.put(key, observedReaderAt);
            return new SmartEngine.Frame(signals, original.near(), original.elapsed(), original.hour(), times, original.completeScans());
        } catch (Exception e) { return original; }
    }
    SmartCoordinator(WalletRuntime runtime, ClassLoader loader) {
        this.runtime = runtime; this.loader = loader;
        observations.suspendReferencePermissions(); daily.suspendReferencePermissions();
        notices = new SimpleSwipeNotifier(loader, runtime.gate, new SimpleSwipeNotifier.Host() {
            public boolean enabled() { return enabled && !closed; }
            public Context context() { return context; }
            public long contact() { return tapSerial; }
            public long started() { return tapStarted; }
            public String current() { return actual; }
            public String pending() { return expectedAuto; }
            public boolean eligible(String aid) { return accessAids.contains(aid); }
            public Object card(String aid) { return cardObjects.get(aid); }
        });
    }
    synchronized void start(Context c) {
        if (closed || !available || worker != null || !Contract.WALLET.equals(android.app.Application.getProcessName()) || !compatible(c)) return;
        context = c.getApplicationContext();
        prefs = context.getSharedPreferences("nfc_probe_learning_v2", 0);
        int boot = android.provider.Settings.Global.getInt(context.getContentResolver(), "boot_count", -1);
        visits = new VisitTracker(boot < 0 ? "" : "boot:" + boot);
        quickMode = readMode(context);
        enabled = quickMode != QuickMode.OFF;
        thread = new HandlerThread("NfcSmartLearning", Process.THREAD_PRIORITY_BACKGROUND); thread.start();
        worker = new Handler(thread.getLooper());
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction("com.android.nfc_extras.action.RF_FIELD_OFF_DETECTED");
        // RF_ON is a main-thread service callback: receive RF_OFF there too, then order explorer work on its worker.
        try { context.registerReceiver(receiver, filter, null, new Handler(Looper.getMainLooper()), Context.RECEIVER_NOT_EXPORTED); }
        catch (RuntimeException e) { thread.quitSafely(); worker = null; available = false; return; }
        post(() -> { load(); updateSwitch(); }, 0);
    }
    private synchronized void subscribeRadio() {
        if (context == null || closed || worker == null) return;
        if (radioReply == null) {
            String subscription = UUID.randomUUID().toString();
            radioSubscription = subscription;
            radioReply = IpcReceivers.transport(new ResultReceiver(null) {
                @Override protected void onReceiveResult(int code, Bundle event) {
                    if (event == null || !subscription.equals(radioSubscription)
                            || !subscription.equals(event.getString("subscription"))) return;
                    radioChanged();
                }
            });
        }
        Bundle request = new Bundle(); request.putParcelable("reply", radioReply);
        request.putString("subscription", radioSubscription);
        try {
            context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY),
                "radioSubscribe", null, request);
        } catch (RuntimeException ignored) { /* Next explicit refresh renews the subscription. */ }
    }
    private synchronized void unsubscribeRadio() {
        String subscription = radioSubscription;
        radioSubscription = ""; radioReply = null;
        if (subscription.isEmpty() || context == null) return;
        Bundle request = new Bundle(); request.putString("subscription", subscription);
        try {
            context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY),
                "radioUnsubscribe", null, request);
        } catch (RuntimeException ignored) {}
    }
    private synchronized void radioChanged() {
        if (!enabled || modeChangePending || closed || worker == null || radioRefreshQueued) return;
        long epoch = learningEpoch.get(), mode = modeRevision;
        radioRefreshQueued = true;
        Runnable task = postRefresh(() -> {
            synchronized (this) { radioRefreshQueued = false; }
            if (!refreshCurrent(epoch, mode)) return;
            // A delivered sample is already collected. Never turn its notification
            // into another scan, or assign it to an earlier HCI observation.
            Bundle data = broker("peek", false);
            long now = SystemClock.elapsedRealtime();
            boolean readCards = cardsReadAt < 0 || cardsReadContact != tapSerial
                || now < cardsReadAt || now - cardsReadAt > 6500;
            if (!refreshCurrent(epoch, mode) || !rebuild(data, readCards)) return;
            if (!refreshCurrent(epoch, mode)) return;
            captureTapFrame();
            refreshPendingCapture();
            explorer.observe(frame, SystemClock.elapsedRealtime());
            evaluate(!rfActive);
            if (rfActive && !selectionLocked) forwardChoice(simpleTap ? null : readerHelper);
            publishRadio(environmentMessage(data, 0));
        }, 0, epoch, mode);
        if (task == null) radioRefreshQueued = false;
    }
    private Runnable post(Runnable r, long delay) { return post(r, delay, null); }
    private synchronized Runnable post(Runnable r, long delay, Object token) {
        Handler h = worker;
        if (h == null || closed) return null;
        // Pending timers are cancellable. Only executing work prevents a reload.
        Runnable guarded = () -> {
            if (!runtime.gate.enter()) return;
            try { r.run(); } catch (Exception e) { publish("智能引擎异常：" + e.getClass().getSimpleName()); }
            finally { runtime.gate.leave(); }
        };
        return h.postAtTime(guarded, token, SystemClock.uptimeMillis() + delay) ? guarded : null;
    }
    private boolean refreshCurrent(long epoch, long mode) {
        return enabled && !modeChangePending && mode == modeRevision && epoch == learningEpoch.get();
    }
    private synchronized Runnable postRefresh(Runnable r, long delay, long epoch, long mode) {
        if (!refreshCurrent(epoch, mode)) return null;
        return post(() -> { if (refreshCurrent(epoch, mode)) r.run(); }, delay, refreshToken);
    }
    private synchronized void invalidateRefresh() {
        learningEpoch.incrementAndGet(); cancelRefresh();
    }
    private void cancelRefresh() {
        queuedRefreshes.clear();
        radioRefreshQueued = false;
        Handler h = worker;
        if (h != null) h.removeCallbacksAndMessages(refreshToken);
    }
    void disable() { available = false; enabled = false; invalidatePopupEvidence(); }
    private boolean compatible(Context c) {
        try {
            android.content.pm.PackageInfo info = c.getPackageManager().getPackageInfo(Contract.WALLET, 0);
            return Contract.compatible(info.versionName, info.getLongVersionCode());
        } catch (Exception e) { return false; }
    }
    private QuickMode readMode(Context c) {
        if (c == null || !available || closed || !compatible(c)) return QuickMode.OFF;
        try {
            Class<?> settings = loader.loadClass("i5.c");
            // Xiaomi briefly keeps both preferences true when entering default-card mode.
            if (Boolean.TRUE.equals(Reflect.call(settings, "a", new Class<?>[]{Context.class}, c)))
                return QuickMode.DEFAULT;
            return Boolean.TRUE.equals(Reflect.call(settings, "b", new Class<?>[]{Context.class}, c))
                ? QuickMode.SMART : QuickMode.OFF;
        } catch (Exception e) { return QuickMode.OFF; }
    }
    boolean switchOn(Context c) { return readMode(c) != QuickMode.OFF; }
    synchronized void toggle(Context c) {
        start(c);
        // Revoke execution and queued live refreshes before the setting writer returns.
        // Do not stop RF/radios for the transient a=false,b=false between Xiaomi's two writes.
        long revision = ++modeRevision;
        modeChangePending = true; modeDecisionReady = false; locationEnabled = false;
        cancelRefresh(); cancelPopupHold(); notices.cancelPending();
        expectedAuto = ""; expectedRequest = ""; preparedAid = ""; preparedAt = preparedAfterTap = -1;
        decisionRevision++; environmentRevision++; decisionCardRevision = -1;
        decision = new SmartEngine.Decision(actual, false, "快捷卡模式更新中，等待当前证据", List.of());
        if (modeReadTask != null) fieldHandler.removeCallbacks(modeReadTask);
        Context app = c.getApplicationContext();
        modeReadTask = () -> {
            synchronized (SmartCoordinator.this) {
                if (revision != modeRevision || closed) return;
                modeReadTask = null;
            }
            QuickMode mode = readMode(app);
            post(() -> applyMode(mode, revision), 0);
        };
        fieldHandler.post(modeReadTask);
    }
    private void writeReaderSwitch(boolean value) {
        Bundle config = new Bundle(); config.putBoolean("enabled", value);
        try { context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerConfigWrite", null, config); }
        catch (RuntimeException ignored) {}
    }
    private void updateSwitch() {
        if (modeChangePending) return;
        applyMode(readMode(context), modeRevision);
    }
    private void applyMode(QuickMode mode, long revision) {
        if (revision != modeRevision || closed) return;
        modeDecisionReady = false;
        // Keep the pending wireless observation and its original clocks/identity. Only its
        // old-mode geographic projection is retired; the quiet timer still commits once.
        cancelCandidateRetry();
        stripCurrentLocation();
        if (pendingLearningCapture != null) pendingLearningCapture.value = withoutLocation(pendingLearningCapture.value);
        lastChoiceKey = ""; selectionScheduled = false;
        quickMode = mode;
        enabled = available && mode != QuickMode.OFF;
        writeReaderSwitch(enabled);
        if (revision != modeRevision || closed) return;
        if (!enabled) {
            invalidatePopupEvidence();
            invalidateRefresh(); cancelFieldOff(); notices.cancelPending(); cancelCandidateRetry();
            cancelLearning();
            rfActive = false; rfSession.finish(); explorer.reset(); correctionSerial++; selectionLocked = false; selectionScheduled = false; manualUntil = 0; expectedAuto = ""; synchronized (hints) { hints.clear(); }
            unsubscribeRadio();
            broker("clear", false);
            frame = new SmartEngine.Frame(Map.of(), Set.of(), -90001, 0);
            frameBoundaryFrame = null; frameBoundaryMeasurements = Map.of();
            decision = new SmartEngine.Decision(actual, false, "快捷卡已关闭，未接管", List.of());
        }
        synchronized (this) {
            if (revision != modeRevision || closed) return;
            modeChangePending = false;
        }
        locationAllowed();
        publish(enabled ? mode == QuickMode.DEFAULT ? "默认卡模式已接管，不使用定位线索" : "智能选卡已接管"
            : "已停止接管和采集");
        if (enabled) refresh(false, "");
    }
    /** The current system switch owns permission; a historical packet cannot turn it back on. */
    private boolean locationAllowed() {
        boolean system = false;
        try {
            LocationManager manager = context == null ? null : context.getSystemService(LocationManager.class);
            system = manager != null && manager.isLocationEnabled();
        } catch (RuntimeException unavailable) { /* Unknown permission is not permission. */ }
        systemLocationEnabled = system;
        boolean allowed = !modeChangePending && quickMode == QuickMode.SMART && system;
        locationEnabled = allowed;
        return allowed;
    }
    private static SmartEngine.Frame withoutLocation(SmartEngine.Frame original) {
        return original == null || original.near().isEmpty() ? original
            : new SmartEngine.Frame(original.signals(), Set.of(), original.elapsed(), original.hour(),
                original.observed(), original.completeScans());
    }
    private static Map<String,Map<String,String>> withoutLocationDetails(Map<String,Map<String,String>> original) {
        if (!original.containsKey(ObservationLedger.LOCATION_RAW_KEY)) return original;
        Map<String,Map<String,String>> clean = new HashMap<>(original);
        clean.remove(ObservationLedger.LOCATION_RAW_KEY); return Map.copyOf(clean);
    }
    private static LearningCapture withoutLocation(LearningCapture original) {
        return new LearningCapture(withoutLocation(original.frame()), original.identity(),
            withoutLocationDetails(original.rawDetails()), original.contact(), original.rawBudgetOmitted(),
            original.collectionTimeline(), original.contactStatus(), original.hciTimeline());
    }
    private void stripCurrentLocation() {
        frame = withoutLocation(frame); frameBoundaryFrame = withoutLocation(frameBoundaryFrame);
        tapFrame = withoutLocation(tapFrame); manualScene = withoutLocation(manualScene);
        lastUnknownFrame = withoutLocation(lastUnknownFrame);
        frameRawDetails = withoutLocationDetails(frameRawDetails); tapRawDetails = withoutLocationDetails(tapRawDetails);
    }
    private boolean automaticReady() {
        return enabled && !modeChangePending && modeDecisionReady && (!rfActive || contactReadySerial == tapSerial);
    }
    private void enforceLocationPolicy() {
        if (locationAllowed()) return;
        boolean hadNear = !frame.near().isEmpty();
        stripCurrentLocation();
        if (hadNear) { environmentRevision++; decisionRevision++; decisionCardRevision = -1; }
    }
    synchronized void refresh(boolean scan, String learnAid) {
        if (!enabled || modeChangePending || closed || worker == null) return;
        long epoch = learningEpoch.get(), mode = modeRevision;
        RefreshKey key = new RefreshKey(epoch, tapSerial, learnAid);
        QueuedRefresh previous = queuedRefreshes.get(key);
        if (previous != null) { previous.scan |= scan; previous.evaluateCached |= !scan; return; }
        QueuedRefresh queued = new QueuedRefresh(scan);
        queuedRefreshes.put(key, queued);
        Runnable task = postRefresh(() -> {
            boolean active, evaluateCached;
            synchronized (this) {
                if (queuedRefreshes.get(key) != queued) return;
                queuedRefreshes.remove(key); active = queued.scan; evaluateCached = queued.evaluateCached;
            }
            // Only combine work that has not started. A new physical contact or a
            // later request must retain its own collection opportunity and deadline.
            runRefresh(active, evaluateCached, learnAid, epoch, mode);
        }, 0, epoch, mode);
        if (task == null) queuedRefreshes.remove(key);
    }
    private void runRefresh(boolean scan, boolean evaluateCached, String learnAid, long epoch, long mode) {
        if (!refreshCurrent(epoch, mode)) return;
        subscribeRadio();
        subscribeReader();
        long now = SystemClock.elapsedRealtime();
        boolean request = scan || now - lastRadioRequest >= 15000 || !status.getBoolean("collectorConnected");
        Bundle data = broker(request ? "request" : "peek", scan);
        if (!refreshCurrent(epoch, mode)) return;
        if (request) lastRadioRequest = now;
        boolean ready = rebuild(data);
        if (!refreshCurrent(epoch, mode)) return;
        captureTapFrame();
        if (ready && evaluateCached) evaluate(true);
        if (ready) publish(request ? "已请求环境；等待采集器应答" : environmentMessage(data, 0));
        if (request) postRefresh(() -> finishRefresh(now, learnAid, true, epoch, mode), scan ? 3000 : 350, epoch, mode);
        if (request && scan) {
            long serial = tapSerial;
            postRefresh(() -> {
                if (!refreshCurrent(epoch, mode) || serial != tapSerial) return;
                Bundle early = broker("peek", false);
                if (!refreshCurrent(epoch, mode) || serial != tapSerial) return;
                if (rebuild(early) && refreshCurrent(epoch, mode) && serial == tapSerial) {
                    captureTapFrame(); explorer.observe(frame, SystemClock.elapsedRealtime());
                    publish("已读取本次早期无线环境");
                }
            }, 100, epoch, mode);
        }
    }
    private void finishRefresh(long requestedAt, String learnAid, boolean mayWait, long epoch) {
        finishRefresh(requestedAt, learnAid, mayWait, epoch, modeRevision);
    }
    private void finishRefresh(long requestedAt, String learnAid, boolean mayWait, long epoch, long mode) {
        if (!refreshCurrent(epoch, mode)) return;
        Bundle observedData = broker("peek", false);
        if (!refreshCurrent(epoch, mode)) return;
        if (!rebuild(observedData)) return;
        if (!refreshCurrent(epoch, mode)) return;
        captureTapFrame();
        // Keep the normal latency. Only a still-running collection gets one bounded completion read.
        if (mayWait && observedData.getBoolean("radioInProgress")) {
            long remaining = Math.max(0, requestedAt + 6500 - SystemClock.elapsedRealtime());
            postRefresh(() -> finishRefresh(requestedAt, learnAid, false, epoch, mode), remaining, epoch, mode);
            return;
        }
        if (!learnAid.isEmpty()) {
            if (!cardObjects.containsKey(learnAid)) { publish("目标卡已不存在"); return; }
            String failure = EnvironmentStatus.failure(observedData, SystemClock.elapsedRealtime(), requestedAt);
            if (!failure.isEmpty()) { publish("学习未添加：" + failure); return; }
            if (cards.stream().noneMatch(card -> card.aid().equals(learnAid) && card.eligible())) { publish("此卡不在自动选卡范围"); return; }
            if (!SceneFingerprint.informative(frame.signals())) { publish("学习未添加：只有区域线索，缺少现场无线/协议特征"); return; }
            // Explicit environment teaching is a user label; freeze the actual collection,
            // never turn button repeat/IPC receipt into independent measurements.
            long now = SystemClock.elapsedRealtime(), wall = wallClock.getAsLong();
            SmartEngine.Frame teachingFrame = atObservation(frame.current(now), now);
            String teaching = "teach:" + UUID.randomUUID();
            // Teaching labels this frozen scene, not the currently activated card or its source.
            EvidenceIdentity identity = new EvidenceIdentity(teaching, visits.visitId().isEmpty() ? teaching : visits.visitId(),
                frameMeasurement, "", EvidenceIdentity.Origin.MANUAL).withMeasurements(measurementMap(frameFeatureMeasurements, frame, now));
            // Invalidation may arrive while Binder/card queries above are running.
            // Only the in-memory acceptance boundary shares the invalidation lock;
            // never hold it across Provider calls or durable writes.
            synchronized (this) {
                if (!refreshCurrent(epoch, mode)) return;
                ObservationLedger.Visit record = observations.record(teaching, learnAid, teachingFrame, wall,
                    false, false, identity, detailsFor(frameRawDetails, teachingFrame));
                if (record == null || !record.isActive()) return;
                engine.learn(learnAid, teachingFrame, wall, false, true, true, identity);
            }
            synchronizeDaily(wall);
            save();
        }
        if (learnAid.isEmpty()) evaluate(!rfActive);
        publish(learnAid.isEmpty() ? environmentMessage(observedData, requestedAt) : "现场学习完成，已有样本 " + engine.samples.size());
    }
    private String environmentMessage(Bundle data, long requestedAt) {
        String failure = EnvironmentStatus.failure(data, SystemClock.elapsedRealtime(), requestedAt);
        return failure.isEmpty() ? "已收到新鲜无线环境" : failure;
    }
    private Bundle broker(String method, boolean scan) {
        Bundle request = new Bundle(); request.putBoolean("scan", scan);
        try {
            Bundle b = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), method, null, request);
            if (b != null) return b;
            Bundle error = new Bundle(); error.putString("brokerError", "Provider 返回空结果"); return error;
        } catch (RuntimeException e) {
            Bundle error = new Bundle(); error.putString("brokerError", e.getClass().getSimpleName()); return error;
        }
    }
    void nfcIntent(Context c, Intent intent) {
        start(c);
        if (!enabled || intent == null) return;
        String action = intent.getAction();
        if ("com.miui.nfc.action.RF_ON".equals(action)) {
            long deliveredAt = SystemClock.elapsedRealtime();
            boolean nativeIngress = intent.getBooleanExtra("native", false);
            long onAt = nativeIngress ? intent.getLongExtra("observedAt", deliveredAt) : deliveredAt;
            if (onAt < 0 || onAt > deliveredAt || deliveredAt - onAt > 3000) return;
            if (!nativeIngress && lastNativeFieldAt >= 0 && deliveredAt - lastNativeFieldAt <= 5000) return;
            rfOnCount++;
            String nextSession = nativeIngress ? intent.getStringExtra("nativeSession") : "";
            boolean sameNative = nativeIngress && nextSession != null && !nextSession.isEmpty() && nextSession.equals(nativeSessionKey);
            if (nativeIngress && nextSession != null && !nextSession.isEmpty() && nativeSessionKey.isEmpty() && rfActive) {
                // Xiaomi's generic broadcast may win the race with the authenticated
                // native RF event. Bind its real contact before begin() rejects the duplicate.
                if (onAt < tapStarted - 250) return;
                if (Math.abs(onAt - tapStarted) <= 250) {
                    String generic = contactIdentity(tapSerial), nativeContact = nextSession;
                    long boundTap = tapSerial;
                    nativeSessionKey = nativeContact; contactPresenceAt = Math.max(contactPresenceAt, onAt);
                    post(() -> {
                        if (tapSerial != boundTap || !nativeSessionKey.equals(nativeContact) || !rfActive) return;
                        visits.bindContact(generic, nativeContact); persistVisitSource();
                        trace("#" + boundTap + " 已关联本次原生感应会话");
                    }, 0);
                    return;
                }
                // A delayed ON cannot override an already observed later OFF.
                if (pendingOffAt >= onAt || contactNativeOffAt >= onAt) return;
                // An unbound generic contact with no close physical-time proof cannot
                // consume a later real native contact or manufacture a retry vote.
                finishFieldOff(onAt);
                post(() -> { explorer.reset(); cancelLearning(); }, 0);
            }
            // The OFF timer may have run before a delayed ON reaches this process. Restore
            // the original contact and reservation; never create a new tap from IPC latency.
            if (sameNative && lastFieldOffAt >= 0 && onAt >= lastFieldOffAt && onAt - lastFieldOffAt < TapExplorer.MIN_OFF_MS) {
                cancelFieldOff(); rfActive = true; rfSession.resumeContact(onAt);
                requestPageSync();
                long resumedSerial = tapSerial; String resumedContact = nativeSessionKey;
                post(() -> { if (resumedSerial != tapSerial || !resumedContact.equals(nativeSessionKey)) return;
                    explorer.resumeContact(onAt); pauseLearning();
                    if (!selectionLocked) { evaluate(false); forwardChoice(simpleTap ? null : readerHelper); } }, 0);
                return;
            }
            if (nativeIngress && nextSession != null && !nextSession.isEmpty() && !nativeSessionKey.isEmpty()
                    && !nextSession.equals(nativeSessionKey) && rfActive) {
                // A lost OFF or a restarted native ingress cannot pin us to the old session.
                // Its unknown gap grants no retry vote; fresh protocol evidence may still choose.
                finishFieldOff(onAt);
                post(() -> { explorer.reset(); cancelLearning(); }, 0);
                trace("原生会话已变化，隔离旧接触；未知间隔不视为再次尝试");
            }
            if (pendingOffAt >= 0) {
                if (onAt - pendingOffAt >= TapExplorer.MIN_OFF_MS) finishFieldOff(pendingOffAt);
                else { cancelFieldOff(); rfSession.resume();
                    requestPageSync();
                    post(() -> { if (!selectionLocked && rfActive) { evaluate(false); forwardChoice(simpleTap ? null : readerHelper); } }, 0); }
            }
            if (!rfSession.begin(onAt)) return;
            heldFallback = null;
            interruptedSwitch = null;
            contactReadySerial = -1;
            cancelPopupHold();
            nativeSessionKey = nextSession == null ? "" : nextSession;
            nativeCandidateRevision = nativeCandidateAt = -1;
            requestDiagnostic = new RequestDiagnostic("", false, -1, "新接触尚无原生请求");
            contactConflict = new ContactConflict("", Set.of(), -1);
            acceptedFields++;
            readerCandidates.clear(); quietRetryScheduled = false; lastChoiceKey = "";
            try { simpleTap = (Boolean) Reflect.call(loader.loadClass("f5.m"), "a", new Class<?>[]{Context.class}, c); }
            catch (Exception e) { simpleTap = false; }
            rfActive = true; selectionLocked = false; selectionScheduled = false; readerHelper = null;
            heldCompletedAt = heldCompletedAttempt = -1; stalledAttemptAids.clear();
            long serial = ++tapSerial; tapStarted = onAt;
            attemptStarted = onAt - 1;
            contactPresenceAt = onAt; contactEndedAt = contactNativeOffAt = -1;
            effectiveChoice = "本次尚未决策";
            tapInitialAid = actual; tapSubmittedAid = tapActivationAid = tapExchangeAid = "";
            cancelCandidateRetry();
            observedReader = ""; observedReaderAt = -1; readerMeasurement = "";
            frame = withoutReader(frame);
            if (tapStarted < manualUntil) manualTap = serial;
            busyRetryScheduled = false;
            long started = tapStarted;
            String enteredAid = actual;
            SmartEngine.Frame enteredScene = frame;
            boolean enteredManual = started < manualUntil;
            trace("#" + serial + " 靠近" + (enteredManual ? "，手动优先" : ""));
            post(() -> {
                if (!enabled) return;
                explorerTap = serial;
                // Keep ordered scene boundaries even if another ingress arrived before this worker ran.
                if (serial != tapSerial) { explorer.begin(started, enteredAid, enteredScene, enteredManual); return; }
                handledTap = serial; tapEvidence = null; tapFrame = null; tapMeasurement = ""; tapFeatureMeasurements = Map.of(); tapRawDetails = Map.of(); tapRawBudgetOmitted = 0;
                tapCollectionTimeline = "未收到采集时序";
                if (pendingLearning != null) { learningContinuations++; dailyMessage = "再次靠近，前次未知交换并入重试过程；等待本次结束"; }
                cancelLearning();
                tapWasPredicted = preparedAt >= 0 && started >= preparedAt && started - preparedAt <= 30000
                    && preparedAfterTap == serial - 1 && preparedAid.equals(actual);
                preparedAid = ""; preparedAt = -1;
                tapWasExplored = false; tapSelectedAid = "";
                tapCandidates.clear(); if (!actual.isEmpty()) tapCandidates.add(actual);
                // A warm retry must not wait for a provider Binder roundtrip before card submission.
                if (cards.isEmpty() || !TapExplorer.fresh(frame, started)) rebuild(broker("peek", false));
                String observedAid = cardState().aid();
                // Pending manual priority blocks automatic execution, but does not label
                // the old card's exchange as a confirmed user choice.
                boolean manualEvidence = confirmedManualChoice(observedAid);
                visits.begin(contactIdentity(serial), observedAid, (frameBoundaryFrame == null ? frame : frameBoundaryFrame).current(started), frameBoundaryMeasurements, started,
                    SystemClock.elapsedRealtime(), wallClock.getAsLong(), manualEvidence);
                boolean sourceReady = persistVisitSource();
                captureTapFrame();
                tapCandidates.add(actual);
                explorer.begin(tapStarted, actual, frame, SystemClock.elapsedRealtime() < manualUntil);
                trace("#" + serial + " 重试判定：" + explorer.continuityReason());
                if (transactionTap == serial) explorer.transaction();
                if (serial != tapSerial) return;
                if (!sourceReady) { publish("接触选择来源未能保存，暂停本次自动选卡"); return; }
                contactReadySerial = serial;
                // Card execution is headless even if Xiaomi's foreground/notification predicate is false.
                evaluate(false); forwardChoice(null);
            }, 0);
            synchronized (hints) { hints.clear(); }
            refresh(true, "");
        } else if ("com.miui.nfc.action.SMART_SELECT_CARD".equals(action)) {
            String rawAid = intent.getStringExtra("aid"); int score=intent.getIntExtra("score",0);
            boolean more=intent.getBooleanExtra("more",false);long serial=tapSerial;
            post(() -> {
                if(serial!=tapSerial||!enabled||!rfActive||pendingReaderClear>=0)return;
                nativeHints++;Map<String,Integer> exact=new HashMap<>(), prefix=new HashMap<>();
                if(rawAid!=null&&!rawAid.isEmpty()) for(var entry:cardObjects.entrySet()) {
                    if(!accessAids.contains(entry.getKey()))continue;
                    try { int match=(Integer)Reflect.call(entry.getValue(),"matchAid",new Class<?>[]{String.class},rawAid.toUpperCase(Locale.ROOT));
                        if(match==1)exact.put(entry.getKey(),score);else if(match==2)prefix.put(entry.getKey(),score);
                    } catch(Exception ignored){}
                }
                readerCandidates.offer(exact.isEmpty()?prefix:exact,more,SystemClock.elapsedRealtime());
                nativeReason=readerCandidates.status();
                evaluate(false);
                forwardChoice(readerHelper);
                publish(nativeReason);
            },0);
        } else if ("com.miui.nfc.action.TRANSACTION".equals(action)) {
            transactionCount++;
            long serial = tapSerial;
            transactionTap = serial;
            String eventAid = "";
            byte[] bytes = intent.getByteArrayExtra("com.miui.nfc.extras.AID");
            if (bytes != null && bytes.length <= 32) {
                eventAid = Contract.hex(bytes);
            }
            if (accessAids.contains(eventAid)) synchronized (cardStateLock) {
                if (actual.isEmpty()) { actual = eventAid; cardStateRevision++; }
            }
            // An HCI envelope is an exchange, not a gate's acceptance. Keep payment/protected-card traffic isolated.
            if (accessAids.contains(actual) && (eventAid.isEmpty() || accessAids.contains(eventAid))) {
                long at = SystemClock.elapsedRealtime(); rfSession.exchange(at);
                if (!eventAid.isEmpty()) recordExchange(eventAid, "wallet", at);
                else trace("#" + serial + " 交易通知缺少目标AID，仅观察交换；未用默认卡补标签");
            } else rfSession.transaction();
            post(() -> { if (explorerTap == serial) explorer.transaction(); trace("#" + serial + " 交易上报（非放行确认）"); }, 0);
        }
    }
    Integer chooseForReader(Object helper, Intent intent) {
        readerCalls++;
        if (context == null || !enabled || !switchOn(context)) return null;
        if (!automaticReady()) return 1;
        readerHelper = helper;
        if (selectionLocked) return 1;
        if (SystemClock.elapsedRealtime() < manualUntil) return 2;
        if (!selectionScheduled) {
            selectionScheduled = true;
            long serial = tapSerial;
            post(() -> { if (serial == tapSerial) { evaluate(false); forwardChoice(helper); } }, simpleTap ? 0 : 150);
        }
        return 1;
    }
    private void forwardChoice(Object helper) {
        long chosenMode = modeRevision;
        if (!automaticReady()) { selectionScheduled = false; return; }
        enforceLocationPolicy();
        if (tapSerial == clearedTap) { selectionScheduled = false; lastAttempt = "本次感应已清空，等待下一次靠近"; return; }
        long clearAtDecision = pendingReaderClear;
        long now = SystemClock.elapsedRealtime();
        long catalogAtDecision = accessCatalogRevision;
        CardState cardAtDecision = cardState();
        String choiceKey = tapSerial + ":" + actual + ":" + decisionRevision + ":" + readerCandidates.revision()
            + ":" + correctionSerial + ":" + catalogAtDecision + ":" + rfActive + ":" + pendingOffAt + ":" + selectionLocked + ":" + explorer.retrying();
        if (interruptedSwitch == null && choiceKey.equals(lastChoiceKey) && now - lastChoiceAt < 500) { mergedChoices++; return; }
        lastChoiceKey = choiceKey; lastChoiceAt = now;
        choiceAttempts++;
        HeldFallback held = heldFallback;
        boolean manualPriority = now < manualUntil;
        if (!enabled || manualPriority && !preselectedCardStalled(held)) {
            lastAttempt = !enabled ? "智能开关关闭" : "手动优先：" + manualSource;
            effectiveChoice = lastAttempt + " · " + cardName(actual);
            trace("#" + tapSerial + " " + lastAttempt); return;
        }
        if (decisionCardRevision != cardAtDecision.revision()) evaluate(false);
        if (decisionCardRevision != cardAtDecision.revision() || cardState().revision() != cardAtDecision.revision()) {
            lastChoiceKey = ""; lastAttempt = "当前卡已变化，旧决策不提交"; return;
        }
        SmartEngine.Decision chosen = decision;
        boolean exploratoryChoice = false;
        if(readerCandidates.waiting(SystemClock.elapsedRealtime())) {lastAttempt="等待读卡器候选批次完成";return;}
        if (!rejectedVisit.equals(visits.visitId())) { rejectedVisit = visits.visitId(); rejectedTargets.clear(); }
        String rawUniqueReader = readerCandidates.choose(accessAids, now);
        String uniqueReader = rejectedTargets.contains(rawUniqueReader) ? "" : rawUniqueReader;
        Map<String,Integer> protocolScores = new TreeMap<>(readerCandidates.snapshot(accessAids, now));
        rejectedTargets.forEach(protocolScores::remove);
        SmartEngine.Frame radioFrame = withoutReader(frame);
        SmartEngine.Evaluation radioEvaluation = engine.evaluate(cards, radioFrame, cardAtDecision.aid(), previousSwipe,
            now - previousTime, Map.of(), wallClock.getAsLong(), now);
        SmartEngine.Decision radio = calibrate(radioEvaluation, radioFrame, now, true, cardAtDecision.aid());
        if (!radioEvaluation.radioCounterexamples().getOrDefault(chosen.aid(),Set.of()).isEmpty()
                && chosen.readiness() != SmartEngine.Readiness.PROTOCOL)
            chosen = radio;
        if (rejectedTargets.contains(radio.aid())) radio = new SmartEngine.Decision(actual, false,
            "本次到访已有明确纠正，撤回旧目标", radio.ranks(), SmartEngine.Readiness.NONE);
        if (rejectedTargets.contains(chosen.aid())) chosen = new SmartEngine.Decision(actual, false,
            "本次到访已有明确纠正，撤回旧目标", chosen.ranks(), SmartEngine.Readiness.NONE);
        if (!confident(chosen) && confident(radio)) chosen = radio;
        boolean protocolReady = readerCandidates.ready(uniqueReader, accessAids, now);
        ReaderCandidates.CompleteRequestLease completeRequest = readerCandidates.completeRequestLease(
            uniqueReader, nativeSessionKey, accessAids, now);
        Set<String> requestConflicts = readerCandidates.requestConflicts(nativeSessionKey, accessAids);
        long conflictAt = readerCandidates.requestConflictAt();
        Set<String> retainedConflict = currentContactConflict();
        if (requestConflicts.isEmpty() && !retainedConflict.isEmpty()) {
            requestConflicts = retainedConflict; conflictAt = contactConflict.observedAt();
        }
        SmartEngine.RadioDisambiguation radioProof = requestConflicts.isEmpty() ? null
            : engine.disambiguateRadio(cards, radioFrame, radioEvaluation, radio, requestConflicts, wallClock.getAsLong(), now);
        SmartEngine.Decision fallback = chosen;
        SelectionFusion.Choice fusion = SelectionFusion.choose(actual, uniqueReader, protocolScores,
            protocolReady, completeRequest, requestConflicts, conflictAt, radioProof, now, radio, chosen);
        chosen = fusion.decision();
        String readerAid = fusion.readerAid();
        if (!readerAid.isEmpty()) rfSession.readerCandidate(now);
        freezeDecision(now, radio, protocolScores, protocolReady, completeRequest, fallback, fusion);
        // Reusing a nearby radio scene is not fresh evidence of this reader. Only
        // this contact's concrete request can keep the current card through a retry.
        // A complete trial request stays a trial: holding it creates no success label.
        long supportDelay = actual.equals(readerAid) ? readerCandidates.currentSupportDelay(actual,
            nativeSessionKey, accessAids, now, explorer.retryObservationDeadline()) : -1;
        boolean keepSupported = explorer.protectCurrent(now, actual, readerAid, supportDelay == 0);
        if (keepSupported) chosen = new SmartEngine.Decision(actual, false, explorer.reason(), chosen.ranks(), chosen.readiness());
        boolean supportedChoice = !readerAid.isEmpty() || confident(chosen);
        boolean heldChoice = false;
        if (!supportedChoice && held != null && held.tap() == tapSerial && held.session().equals(nativeSessionKey)
                && held.attempt() == attemptRevision && now >= held.at() && now-held.at() <= 1500
                && !selectionLocked && pendingOffAt < 0 && rfActive
                && !fusion.conflict() && requestConflicts.isEmpty() && protocolScores.isEmpty()
                && accessAids.contains(actual) && (held.failedAid().isEmpty() ? held.repeated() || transactionTap != tapSerial : actual.equals(held.failedAid()))) {
            List<String> ordered = new ArrayList<>();
            for (SmartEngine.Rank rank : radio.ranks()) if (accessAids.contains(rank.aid())) ordered.add(rank.aid());
            for (String aid : new TreeSet<>(accessAids)) if (!ordered.contains(aid)) ordered.add(aid);
            Set<String> excluded = new HashSet<>(rejectedTargets);
            for (String aid : ordered) if (targetRejected(aid)
                    || !radioEvaluation.radioCounterexamples().getOrDefault(aid,Set.of()).isEmpty()) excluded.add(aid);
            // Pure polling cannot distinguish multiple alternatives. Full repeated
            // requests authorize an ordered, explicitly unconfirmed trial.
            String next = held.repeated() || !held.failedAid().isEmpty() || ordered.size()==2
                ? explorer.nextHeld(actual,ordered,excluded,preselectedCardStalled(held)) : "";
            if (!next.isEmpty()) {
                String why = held.stalled() ? "交换后持续寻卡未进展，原地试用下一张普通卡" : held.repeated() ? "持续贴卡，新完整重试周期，按现场排序试用尚未尝试的普通卡"
                    : held.failedAid().isEmpty() ? "持续贴卡，读卡器仍在寻卡，试用唯一另一张普通卡"
                    : "本次原生解析报告当前卡失败，原地试用下一张普通卡";
                chosen = new SmartEngine.Decision(next,true,why,radio.ranks(),SmartEngine.Readiness.TRIAL);
                heldChoice = exploratoryChoice = supportedChoice = true;
            }
        }
        if (manualPriority && !heldChoice) {
            effectiveChoice = "手动优先 · " + cardName(actual);
            return;
        }
        if (!keepSupported && (!supportedChoice || explorer.retrying() && chosen.aid().equals(actual))) {
            // Observe once per physical re-tap before exploring. Source RF time
            // owns the deadline, so repeated candidates and worker lag cannot
            // buy another contact. An early complete request may finish its
            // existing stability window; late/incomplete requests cannot renew it.
            long observation = Math.max(explorer.retryObservationDelay(now), supportDelay);
            if (observation > 0) {
                rfSession.readerCandidate(now);
                scheduleCandidateRetry(now + observation);
                lastAttempt = supportDelay > explorer.retryObservationDelay(now)
                    ? "等待本次完整请求稳定：" + observation + "ms"
                    : "再次感应，观察本次读卡器：" + observation + "ms";
                trace("#" + tapSerial + " " + lastAttempt); publish(lastAttempt); return;
            }
            List<String> ordered = new ArrayList<>();
            for (SmartEngine.Rank rank : chosen.ranks()) if (accessAids.contains(rank.aid())) ordered.add(rank.aid());
            for (String aid : new TreeSet<>(accessAids)) if (!ordered.contains(aid)) ordered.add(aid);
            Set<String> excluded = new HashSet<>(rejectedTargets);
            if (!requestConflicts.isEmpty()) for (String aid : ordered) if (!requestConflicts.contains(aid)) excluded.add(aid);
            String next = explorer.next(SystemClock.elapsedRealtime(), actual, ordered, frame, false, false,excluded);
            if (!next.isEmpty()) {
                rfSession.readerCandidate(SystemClock.elapsedRealtime());
                chosen = new SmartEngine.Decision(next, !next.equals(actual), "再次感应：尝试下一张普通门禁卡", chosen.ranks(), SmartEngine.Readiness.TRIAL);
                exploratoryChoice = true;
            }
        }
        Object card = cardObjects.get(chosen.aid());
        String chosenAid = chosen.aid();
        effectiveChoice = chosen.reason() + " · " + cards.stream().filter(c -> c.aid().equals(chosenAid)).map(SmartEngine.Card::name).findFirst().orElse("无目标");
        // Either a confident decision or a bounded re-tap attempt; never timer-based cycling.
        if (!chosen.change() || card == null) {
            boolean hold = card != null && chosen.aid().equals(actual);
            lastAttempt = hold ? "保持当前卡：" + chosen.reason() : "无可执行候选：" + explorer.reason() + "；" + chosen.reason();
            PageHold previous = pageHold;
            if (hold && !simpleTap && !selectionLocked && (previous == null || previous.tap() != tapSerial
                    || !previous.state().equals(cardAtDecision))) {
                pageHold = new PageHold(tapSerial,cardAtDecision);
                requestPageSync();
            }
            trace("#" + tapSerial + " " + lastAttempt);
            return;
        }
        if (simpleTap && !accessAids.contains(chosen.aid())) return;
        if (!exploratoryChoice && !readerAid.isEmpty()) {
            long settle = readerCandidates.activationDelay(readerAid, accessAids, now);
            if (settle != 0) {
                if (settle > 0) scheduleCandidateRetry(now + settle);
                lastAttempt = "等待协议候选稳定：" + cardName(readerAid) + (settle > 0 ? " · " + settle + "ms" : " · 已过期");
                trace("#" + tapSerial + " " + lastAttempt); publish(lastAttempt); return;
            }
        }
        InterruptedSwitch interrupted = interruptedSwitch;
        boolean recovery = selectionLocked && interrupted != null && recoverable(interrupted,
            fusion.completeRequest(),chosen.aid(),now);
        if (heldChoice && !selectionLocked && !rfSession.retryEvidence(now)) return;
        rfSession.readerCandidate(SystemClock.elapsedRealtime());
        long quiet = rfSession.retryDelay(SystemClock.elapsedRealtime());
        if (quiet > 0 && !quietRetryScheduled) {
            quietRetryScheduled = true; long serial = tapSerial;
            post(() -> {
                if (serial != tapSerial) return;
                quietRetryScheduled = false; lastChoiceKey = ""; forwardChoice(simpleTap ? null : readerHelper);
            }, quiet);
        }
        if (!automaticReady() || chosenMode != modeRevision) { selectionScheduled = false; return; }
        String blocked = rfSession.blocked(SystemClock.elapsedRealtime());
        if (catalogAtDecision != accessCatalogRevision) { lastChoiceKey = ""; lastAttempt = "可选卡目录已变化，旧决策不提交"; return; }
        if (recovery && rfSession.canDeliver(now) && interrupted == interruptedSwitch) {
            // The initial claim remains owned. Only a later complete reader request
            // may use its one recovery, with the normal final admission below.
            interruptedSwitch = null; recoveredTap = tapSerial;
            trace("#" + tapSerial + " 旧卡激活冲突后收到新完整请求，复核同一目标");
        } else if (!blocked.isEmpty() || !rfSession.claim(SystemClock.elapsedRealtime())) {
            lastAttempt = "候选被阻止：" + blocked; trace("#" + tapSerial + " " + lastAttempt); publish(lastAttempt); return;
        }
        lastAttempt = "候选已通过RF校验";
        long ticket = ++reservationSerial, submittedTap = tapSerial;
        try {
            String targetAid = chosen.aid();
            // A physical re-tap remains an exploration even when a stored trial
            // proposes its next card before the round-robin fallback does.
            boolean wasRetry = explorer.retrying();
            HeldFallback sameContact = heldChoice ? held : null;
            boolean explored = wasRetry || sameContact != null;
            long userRevision = correctionSerial;
            long observedCardRevision = cardAtDecision.revision();
            ReaderCandidates.Lease candidateLease = !readerAid.isEmpty() && readerAid.equals(targetAid)
                ? fusion.fused() ? readerCandidates.fusedLease(targetAid, accessAids, now) : readerCandidates.lease(accessAids, now) : null;
            ReaderCandidates.CompleteRequestLease requestLease = !exploratoryChoice && targetAid.equals(readerAid)
                ? fusion.completeRequest() : null;
            Set<String> fusedConflicts = !exploratoryChoice && fusion.fused() ? requestConflicts : Set.of();
            SmartEngine.RadioDisambiguation fusedProof = fusedConflicts.isEmpty() ? null : radioProof;
            long fusedConflictAt = fusedConflicts.isEmpty() ? -1 : conflictAt;
            boolean boundedExploration = exploratoryChoice;
            boolean learnedTrial = !boundedExploration && chosen.readiness() == SmartEngine.Readiness.TRIAL;
            long trialThrough = learnedTrial ? ContinuationLearning.validThrough(radioFrame,now) : Long.MAX_VALUE;
            ReaderAuthorityLease referenceLease = !boundedExploration && (candidateLease == null || candidateLease.fused())
                ? readerAuthorityLease(fusedConflicts.isEmpty() ? Set.of(targetAid) : fusedConflicts) : null;
            long chosenRevision = decisionRevision, candidateState = readerCandidates.revision(), chosenEnvironment = environmentRevision;
            boolean usedLocation = !frame.near().isEmpty();
            String reason = chosen.reason(), contact = nativeSessionKey;
            String requestId = UUID.randomUUID().toString();
            long sequenceAtSubmit = activationSequence, attemptAtSubmit = attemptRevision;
            synchronized (this) {
                if (!automaticReady() || chosenMode != modeRevision) { releaseReservation(submittedTap, ticket); return; }
                expectedAuto = targetAid; expectedRequest = requestId; selectionLocked = true;
            }
            Bundle submitted = runtime.activate(context, requestId, targetAid, "automatic",
                new ActivationController.Admission() {
                    private final long heldDeadline = System.nanoTime() + 1_500_000_000L;
                    private long executedAt = -1;
                    private long ownedAttempt = -1;
                    private long beforeActivation;
                    private VisitTracker.State previousOrigin;
                    public boolean getAsBoolean() {
                      while (true) {
                        if (recovery && (interrupted.page() != swipePage || !interrupted.page().live()
                                || pageTouch == submittedTap || simpleTap || targetAid.equals(tapExchangeAid)
                                || attemptRevision != (ownedAttempt < 0 ? attemptAtSubmit : ownedAttempt))) return false;
                        if (!contact.isEmpty() && System.nanoTime() >= heldDeadline) {
                            deliveryReason = "原地试用等待已到期"; return false;
                        }
                        if (cardState().revision() != observedCardRevision || !awaitDelivery(submittedTap, userRevision, sameContact)) return false;
                        if (!readerAuthorityCurrent(referenceLease)) {
                            deliveryReason = "引用父模板的当前授权已失效，等待当前证据重算"; return false;
                        }
                        if (sameContact != null) {
                            Bundle heldState = heldFallbackState();
                            if (!heldFallbackCurrent(sameContact,heldState)) {
                                deliveryReason = "原地试用依据已失效"; return false;
                            }
                            // Provider may observe OFF before its wallet callback arrives.
                            // Wait on this worker without replacing the reservation or deadline.
                            if (!heldState.getBoolean("fieldOn")) {
                                if (!pauseDelivery(10)) return false;
                                continue;
                            }
                        }
                        boolean authorityCurrent = candidateLease == null ? chosenRevision == decisionRevision && candidateState == readerCandidates.revision()
                                && (boundedExploration || authoritativeConflictFree(contact))
                            : (!candidateLease.fused() || chosenRevision == decisionRevision && chosenEnvironment == environmentRevision)
                                && candidateCurrent(candidateLease, requestLease, fusedConflicts, fusedConflictAt);
                        // candidateCurrent may perform Provider IPC. Finish every external read
                        // before this final, purely local boundary: that IPC can reenter wallet
                        // callbacks and change the user choice, current card, RF or pause state.
                        long boundaryAt = SystemClock.elapsedRealtime();
                        boolean valid = authorityCurrent && (candidateLease == null
                            ? chosenRevision == decisionRevision && candidateState == readerCandidates.revision()
                            : (!candidateLease.fused() || chosenRevision == decisionRevision && chosenEnvironment == environmentRevision)
                                && readerCandidates.valid(candidateLease, accessAids, boundaryAt)
                                && readerCandidates.activationDelay(targetAid, accessAids, boundaryAt) == 0
                                && (fusedConflicts.isEmpty() || fusedConflicts.equals(readerCandidates.requestConflicts(contact, accessAids))
                                    && fusedConflictAt == readerCandidates.requestConflictAt() && fusedConflictAt > requestObservedAfter
                                    && boundaryAt >= fusedConflictAt && boundaryAt - fusedConflictAt <= 1500
                                    && engine.validDisambiguation(fusedProof, cards, withoutReader(frame), wallClock.getAsLong(), boundaryAt))
                                && (requestLease == null || requestLease.requestObservedAt() > requestObservedAfter && requestLease.contact().equals(nativeSessionKey)
                                    && readerCandidates.validCompleteRequest(requestLease, accessAids, boundaryAt)));
                        if (!valid) deliveryReason = "协议候选已撤回、更新、过期，或决策已变化";
                        if (!valid) return false;
                        long finalAt = SystemClock.elapsedRealtime();
                        valid = candidateLease == null ? chosenRevision == decisionRevision && candidateState == readerCandidates.revision()
                            : (!candidateLease.fused() || chosenRevision == decisionRevision && chosenEnvironment == environmentRevision)
                            && readerCandidates.valid(candidateLease, accessAids, finalAt)
                            && (requestLease == null || readerCandidates.validCompleteRequest(requestLease, accessAids, finalAt))
                            && (fusedConflicts.isEmpty() || finalAt >= fusedConflictAt && finalAt - fusedConflictAt <= 1500
                                && engine.validDisambiguation(fusedProof, cards, withoutReader(frame), wallClock.getAsLong(), finalAt));
                        boolean locationStillAllowed = !usedLocation || locationAllowed();
                        valid &= (sameContact == null || heldFallback == sameContact && finalAt >= sameContact.at()
                            && finalAt - sameContact.at() <= 1500
                            && attemptRevision == (ownedAttempt < 0 ? sameContact.attempt() : ownedAttempt)
                            && (sameContact.repeated() || !sameContact.failedAid().isEmpty() || transactionTap != submittedTap)
                            && chosenEnvironment == environmentRevision)
                            && finalAt <= trialThrough && (!learnedTrial || chosenEnvironment == environmentRevision)
                            && automaticReady() && chosenMode == modeRevision && locationStillAllowed
                            && available && !closed && pendingReaderClear == clearAtDecision
                            && (clearAtDecision < 0 || candidateLease == null && requestLease == null)
                            && (finalAt >= manualUntil || preselectedCardStalled(sameContact))
                            && userRevision == correctionSerial && submittedTap == tapSerial && contact.equals(nativeSessionKey)
                            && !targetRejected(targetAid) && cardState().revision() == observedCardRevision
                            && !accessCatalogChanging && catalogAtDecision == accessCatalogRevision;
                        if (recovery) valid &= interrupted.page() == swipePage && interrupted.page().live()
                            && pageTouch != submittedTap && !simpleTap && !targetAid.equals(tapExchangeAid)
                            && !strongTaps.contains(submittedTap) && !resolvedTaps.contains(submittedTap);
                        boolean fieldReady = rfActive && pendingOffAt < 0 && rfSession.canDeliver(finalAt);
                        if (valid && !fieldReady && !contact.isEmpty()) continue;
                        if (!valid || !fieldReady) deliveryReason = "最终下发前用户选择、目标、暂停状态、当前卡或感应会话已变化";
                        return valid && fieldReady;
                      }
                    }
                    public String reason() { return deliveryReason; }
                    public String decisionSource() { return reason; }
                    public long contact() { return submittedTap; }
                    public boolean retryCollision() {
                        SwipePage page = swipePage;
                        long now = SystemClock.elapsedRealtime();
                        return recoveredTap != submittedTap && page != null && page.automatic() && page.live() && !simpleTap && !closed && automaticReady()
                            && ownedAttempt == attemptRevision && submittedTap == tapSerial && rfActive && pendingOffAt < 0
                            && pageTouch != submittedTap && correctionSerial == userRevision && now >= manualUntil
                            && now >= executedAt && now - executedAt <= 1500 && System.nanoTime() < heldDeadline
                            && expectedRequest.equals(requestId) && expectedAuto.equals(targetAid)
                            && targetAid.equals(tapSelectedAid) && !targetAid.equals(tapExchangeAid)
                            && activationSequence != beforeActivation && cardAtDecision.aid().equals(tapActivationAid)
                            && !targetAid.equals(tapActivationAid) && accessAids.contains(tapActivationAid)
                            && accessAids.contains(targetAid) && cardAtDecision.equals(cardState())
                            && !strongTaps.contains(submittedTap) && !resolvedTaps.contains(submittedTap);
                    }
                    public void executing() throws ActivationController.NotExecuted {
                        beforeActivation = activationSequence;
                        executedAt = SystemClock.elapsedRealtime(); previousOrigin = visits.snapshot();
                        visits.selected(targetAid, requestId, explored ? EvidenceIdentity.Origin.EXPLORATION : EvidenceIdentity.Origin.MODEL,
                            executedAt, wallClock.getAsLong());
                        if (!persistVisitSource()) throw new ActivationController.NotExecuted();
                        tapCandidates.add(targetAid); tapWasPredicted = true; tapWasExplored = explored;
                        tapSubmittedAid = targetAid;
                        trace("#" + submittedTap + " 下发切卡：" + cardName(targetAid) + " · " + reason);
                        lastActivation = SystemClock.elapsedRealtime();
                        long selectedAttempt = beginSelectedAttempt(targetAid);
                        ownedAttempt = selectedAttempt;
                        long holdRevision = reportExecution(targetAid, contact, requestId, executedAt,
                            explored ? "exploration" : "prediction", "started");
                        holdAutomaticPopup(cardAtDecision, targetAid, requestId, contact, submittedTap, selectedAttempt,
                            userRevision, executedAt, holdRevision);
                        post(SmartCoordinator.this::save, 0);
                    }
                    public void revoked() {
                        cancelPopupHold(requestId);
                        reportExecution(targetAid, contact, requestId, executedAt, explored ? "exploration" : "prediction", "revoked");
                        if (userRevision == correctionSerial && submittedTap == tapSerial && previousOrigin != null)
                            visits.rollbackSelection(requestId, previousOrigin, SystemClock.elapsedRealtime(), wallClock.getAsLong());
                        persistVisitSource(contact);
                        post(SmartCoordinator.this::save, 0);
                    }
                },
                () -> {},
                result -> {
                    // Clear on the controller thread, before a delayed coordinator completion.
                    cancelPopupHold(requestId);
                    post(() -> {
                        if (result.getBoolean("backendOk") && !result.getBoolean("superseded")) {
                            simpleSwitches++;
                            if (manualPriority) synchronized (SmartCoordinator.this) {
                                if (userRevision == correctionSerial && manualTap == submittedTap) { manualUntil = 0; explorer.releasePreselection(); }
                            }
                            if (submittedTap == tapSerial) {
                                explorer.attempted(targetAid);
                                heldCompletedAt = SystemClock.elapsedRealtime(); heldCompletedAttempt = attemptRevision;
                            }
                            invalidateRetriedObservation(submittedTap, wasRetry);
                        }
                        if (requestId.equals(expectedRequest)) { expectedAuto = ""; expectedRequest = ""; }
                        if (submittedTap == tapSerial && ticket == reservationSerial && !result.getBoolean("backendOk")) {
                            long rejectedAt = result.getLong("serviceReturnedAt",-1);
                            if (!recovery && recoveredTap != submittedTap && "REJECTED".equals(result.getString("stage"))
                                    && !result.getBoolean("collisionRetried") && requestLease != null && rejectedAt >= 0
                                    && !simpleTap && swipePage != null && pageTouch != submittedTap
                                    && activationSequence != sequenceAtSubmit && cardAtDecision.aid().equals(tapActivationAid)
                                    && attemptRevision == attemptAtSubmit+1 && targetAid.equals(tapSelectedAid)
                                    && !targetAid.equals(tapExchangeAid) && cardAtDecision.equals(cardState())) {
                                interruptedSwitch = new InterruptedSwitch(submittedTap,ticket,userRevision,chosenMode,
                                    catalogAtDecision,attemptRevision,cardAtDecision,requestLease,rejectedAt,swipePage);
                                trace("#" + submittedTap + " 旧卡激活冲突，等待本次感应内新的完整请求");
                            }
                            expectedAuto = ""; tapSelectedAid = "";
                            if (!result.getBoolean("activationStarted")) { tapWasPredicted = false; tapWasExplored = false; releaseReservation(submittedTap, ticket); retryBusy(submittedTap); }
                        }
                        lastSwitch = result.getString("stage") + "：" + result.getString("message");
                        if (result.getBoolean("collisionRetried")) lastSwitch += "（旧卡同时激活，原目标复核后重试一次）";
                        trace("#" + submittedTap + " " + cardName(targetAid) + " · " + lastSwitch); publish(lastSwitch);
                    }, 0);
                });
            if (!"REQUESTED".equals(submitted.getString("code"))) {
                expectedAuto = ""; tapSelectedAid = "";
                releaseReservation(submittedTap, ticket);
                lastSwitch = submitted.getString("message", "控制器拒绝本次请求");
                if ("BUSY".equals(submitted.getString("code"))) retryBusy(submittedTap);
            } else lastSwitch = "控制器请求 " + submitted.getString("id");
            publish(lastSwitch);
        } catch (Exception e) { deliveryTap = -1; expectedAuto = ""; tapSelectedAid = "";
            releaseReservation(submittedTap, ticket); publish("独立选卡失败：" + ActivationController.describe(e)); }
    }
    private boolean recoverable(InterruptedSwitch old, ReaderCandidates.CompleteRequestLease fresh,String target,long now) {
        var prior = old.request();
        return fresh != null && old.tap() == tapSerial && old.ticket() == reservationSerial
            && old.user() == correctionSerial && old.mode() == modeRevision && old.catalog() == accessCatalogRevision
            && old.attempt() == attemptRevision && old.original().equals(cardState()) && old.page() != null
            && old.page() == swipePage && old.page().automatic() && old.page().live() && pageTouch != tapSerial && !simpleTap
            && recoveredTap != tapSerial && !strongTaps.contains(tapSerial) && !resolvedTaps.contains(tapSerial)
            && !target.equals(tapExchangeAid) && fresh.aid().equals(target) && target.equals(prior.aid())
            && fresh.contact().equals(prior.contact()) && fresh.contact().equals(nativeSessionKey)
            && fresh.requestEpoch() == prior.requestEpoch() && fresh.snapshotRevision() == prior.snapshotRevision()
            && fresh.qualifiedAt() == prior.qualifiedAt() && fresh.requestObservedAt() > old.rejectedAt()
            && fresh.requestObservedAt() > prior.requestObservedAt() && rfActive && pendingOffAt < 0
            && now >= manualUntil && now >= tapStarted && now-tapStarted <= 5000
            && readerCandidates.validCompleteRequest(fresh,accessAids,now);
    }
    private String cardName(String aid) {
        return aid == null || aid.isEmpty() ? "未记录" : cards.stream().filter(c -> c.aid().equals(aid)).map(SmartEngine.Card::name).findFirst().orElse(aid);
    }
    private synchronized void scheduleCandidateRetry(long at) {
        if (at == candidateRetryAt) return;
        cancelCandidateRetry();
        candidateRetryAt = at; long ticket = ++candidateRetryTicket, serial = tapSerial;
        candidateRetryTask = post(() -> {
            if (ticket == candidateRetryTicket) candidateRetryTask = null;
            if (ticket != candidateRetryTicket || serial != tapSerial || !rfActive) return;
            candidateRetryAt = -1; lastChoiceKey = "";
            forwardChoice(simpleTap ? null : readerHelper);
        }, Math.max(1, at - SystemClock.elapsedRealtime()));
    }
    private synchronized void cancelCandidateRetry() {
        Handler h = worker;
        if (h != null && candidateRetryTask != null) h.removeCallbacks(candidateRetryTask);
        candidateRetryTask = null; candidateRetryAt = -1; candidateRetryTicket++;
    }
    private void freezeDecision(long now, SmartEngine.Decision radio, Map<String,Integer> protocol,
                                boolean protocolReady, ReaderCandidates.CompleteRequestLease completeRequest,
                                SmartEngine.Decision fallback, SelectionFusion.Choice fusion) {
        if (!rfActive || tapSerial <= diagnosticTapFloor) return;
        if (decisionTraceTap != tapSerial) { decisionTraceTap = tapSerial; tapDecisionDetail = ""; }
        String scores = radio.ranks().stream().limit(16).map(r -> boundedDiagnostic(cardName(r.aid()), 40) + "=" + Math.round(r.score()))
            .collect(java.util.stream.Collectors.joining(","));
        String radioDetails = radio.ranks().stream().limit(2).map(r -> boundedDiagnostic(cardName(r.aid()), 40)
            + ":" + boundedDiagnostic(r.reason(), 180)).collect(java.util.stream.Collectors.joining("；"));
        String match = protocol.entrySet().stream().limit(16).map(e -> boundedDiagnostic(cardName(e.getKey()), 40) + "=" + e.getValue())
            .sorted().collect(java.util.stream.Collectors.joining(","));
        RequestDiagnostic request = requestDiagnostic;
        String detail = "当前=" + boundedDiagnostic(cardName(actual), 40) + " 现场排序分[" + scores + "] 无线依据[" + radioDetails + "] radio="
            + boundedDiagnostic(cardName(radio.aid()), 40) + "/" + radio.readiness() + " 协议[" + match + "] ready=" + protocolReady
            + " complete=" + request.complete() + "/usable=" + (completeRequest != null) + "/epoch=" + request.epoch()
            + "/revision=" + nativeCandidateRevision
            + "/qualifiedAt=" + (completeRequest == null ? -1 : completeRequest.qualifiedAt())
            + "/requestObservedAt=" + (completeRequest == null ? -1 : completeRequest.requestObservedAt())
            + "/contact=" + boundedDiagnostic(request.contact(), 80) + "/current=" + boundedDiagnostic(nativeSessionKey, 80)
            + "/conflicts=" + new TreeSet<>(request.conflicts()) + "/conflictAt=" + request.conflictAt()
            + " fallback=" + boundedDiagnostic(cardName(fallback.aid()), 40) + "/" + fallback.readiness()
            + " fusion[fused=" + fusion.fused() + ",conflict=" + fusion.conflict() + ",complete=" + (fusion.completeRequest() != null) + "]"
            + " final=" + boundedDiagnostic(cardName(fusion.decision().aid()), 40) + "/change=" + fusion.decision().change()
            + " " + boundedDiagnostic(fusion.decision().reason(), 180) + "；原生=" + request.detail();
        if (detail.equals(tapDecisionDetail)) return;
        tapDecisionDetail = detail;
        decisionTrace.addLast(tapStarted / 1000 + "s #" + tapSerial + " +" + (now - tapStarted) + "ms " + detail);
        while (decisionTrace.size() > 48) { decisionTrace.removeFirst(); decisionTraceOmitted++; }
    }
    private static String boundedDiagnostic(String value, int limit) {
        return value.length() <= limit ? value : value.substring(0, limit) + "…";
    }
    private static String requestDiagnosticDetail(String detail) {
        // Native counters can change with every poll while the request authority stays
        // identical. Keep its decision/coverage reason, not the growing traffic totals.
        int counts = detail.indexOf(" · 事件 ");
        return boundedDiagnostic(counts < 0 ? detail : detail.substring(0, counts), 400);
    }
    private static Set<String> requestEligible(Bundle event) {
        return requestAids(event, "requestEligible");
    }
    private static Set<String> requestAids(Bundle event, String key) {
        if (!(event.get(key) instanceof ArrayList<?> values) || values.size() > 16) return null;
        Set<String> result = new HashSet<>();
        try {
            for (Object value : values) if (!(value instanceof String aid)
                    || !aid.equals(Contract.normalizeAid(aid)) || !result.add(aid)) return null;
        } catch (IllegalArgumentException invalid) { return null; }
        return result;
    }
    private synchronized void rememberContactConflict(String contact, Set<String> aids, long at) {
        ContactConflict previous = contactConflict;
        if (contact.equals(previous.contact()) && at < previous.observedAt()) return;
        contactConflict = new ContactConflict(contact, aids, at);
    }
    private Set<String> currentContactConflict() {
        ContactConflict remembered = contactConflict;
        if (!nativeSessionKey.equals(remembered.contact())) return Set.of();
        Set<String> remaining = new HashSet<>(remembered.aids()); remaining.retainAll(accessAids);
        return remaining.size() >= 2 ? Set.copyOf(remaining) : Set.of();
    }
    /** A quiet old negative is still authoritative after a wallet restart. Positive
     * TTL and this wallet's catalog cutoff cannot erase that known contact fact. */
    private boolean authoritativeConflictFree(String contact) {
        try {
            Bundle state = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerCandidateState", null, candidateContract());
            if (state == null) { deliveryReason = "无法复核原生协议约束"; return false; }
            if (!(state.get("candidateSchema") instanceof Integer schema)
                    || schema != EnvironmentProvider.CANDIDATE_SCHEMA) {
                deliveryReason = "原生候选通道版本不兼容"; return false;
            }
            // Provider schema 2 marks a valid empty authoritative snapshot with its
            // header. Treat only that header-only shape as empty; a response carrying
            // any unrecognised payload must fail closed rather than bypassing a known
            // protocol conflict.
            if (state.keySet().equals(Set.of("candidateSchema"))) {
                contactConflict = new ContactConflict("", Set.of(), -1); return true;
            }
            Set<String> conflicts = requestAids(state, "requestConflicts");
            Set<String> eligible = requestEligible(state);
            // Validate a nonempty envelope before treating another contact or an
            // empty conflict group as absence. Bundle defaults must not turn a
            // missing flag, timestamp or catalog into permission to execute.
            if (conflicts == null || eligible == null || !"CANDIDATE".equals(state.get("type"))
                    || !(state.get("session") instanceof String session) || session.isEmpty()
                    || !(state.get("value") instanceof String value) || !(state.get("matches") instanceof Bundle matches)
                    || !(state.get("at") instanceof Long stateAt) || stateAt < 0 || stateAt > SystemClock.elapsedRealtime()
                    || !(state.get("revision") instanceof Long revision) || revision < 0
                    || !(state.get("readerLearningGeneration") instanceof Long generation) || generation < 0
                    || minimumReaderGeneration >= 0 && generation < minimumReaderGeneration
                    || !(state.get("requestComplete") instanceof Boolean complete)
                    || !(state.get("evidenceReady") instanceof Boolean ready)
                    || !(state.get("requestQualifiedAt") instanceof Long qualified)
                    || !(state.get("requestObservedAt") instanceof Long observed)
                    || !(state.get("requestEpoch") instanceof Long epoch)
                    || !(state.get("requestConflictAt") instanceof Long at)) return false;
            if (matches.size() > 16) return false;
            for (String aid : matches.keySet()) {
                if (!aid.equals(Contract.normalizeAid(aid)) || !(matches.get(aid) instanceof Integer score)
                        || score < 0 || score > 100) return false;
            }
            if (conflicts.isEmpty() && at != -1) return false;
            if (complete) {
                if (!conflicts.isEmpty() || qualified < 0 || observed < qualified || observed > stateAt
                        || stateAt - observed > 1500 || epoch < 0 || matches.size() != 1
                        || !eligible.contains(value) || matches.getInt(value, -1) < 95) return false;
            } else if (qualified != -1 || observed != -1 || epoch != -1
                    || conflicts.isEmpty() && !eligible.isEmpty()) return false;
            if (!conflicts.isEmpty() && (conflicts.size() < 2 || !eligible.containsAll(conflicts)
                    || at < 0 || at > stateAt || !value.isEmpty() || ready)) return false;
            if (!contact.equals(session)) return currentContactConflict().isEmpty();
            if (conflicts.isEmpty()) { contactConflict = new ContactConflict("", Set.of(), -1); return true; }
            // Provider can retain the original group across a catalog boundary. Only
            // removing enough competing cards can make that old group inapplicable.
            rememberContactConflict(contact, conflicts, at);
            if (currentContactConflict().isEmpty()) return true;
            deliveryReason = "本次原生协议仍有已知竞争，普通无线回退不可绕过"; return false;
        } catch (RuntimeException unavailable) { deliveryReason = "无法复核原生协议约束"; return false; }
    }
    private Bundle heldFallbackState() {
        try { return context.getContentResolver().call(Uri.parse("content://"+EnvironmentProvider.AUTHORITY),
            "readerHeldFallback",null,candidateContract()); }
        catch (RuntimeException unavailable) { return null; }
    }
    private boolean heldFallbackCurrent(HeldFallback held) {
        Bundle state = heldFallbackState();
        return heldFallbackCurrent(held,state) && state.getBoolean("fieldOn");
    }
    private boolean heldFallbackCurrent(HeldFallback held, Bundle state) {
        long now = SystemClock.elapsedRealtime();
        return state != null && state.getInt("candidateSchema",-1) == EnvironmentProvider.CANDIDATE_SCHEMA
            && held.session().equals(state.getString("session")) && state.getBoolean("unmatched")
            && now >= held.at() && now-held.at() <= 1500
            && (state.getBoolean("fieldOn") || state.getLong("fieldAt",-1) >= 0
                && now >= state.getLong("fieldAt") && now-state.getLong("fieldAt") < TapExplorer.MIN_OFF_MS)
            && (!held.stalled() || state.getLong("stalledAt",-1)>=0
                && state.getLong("stalledAt")<=held.at() && actual.equals(state.getString("stalledAid")))
            && (held.failedAid().isEmpty() ? held.epoch() > 0 && state.getLong("discoveryEpoch",-1) == held.epoch()
                && state.getLong("discoveryAt",-1) >= held.at() && state.getLong("discoveryAt") <= now
                : state.getLong("hciAt",-1) == held.at() && held.failedAid().equals(state.getString("hciAid")));
    }
    private void invalidateNativeCandidate(String contact, String reason) {
        readerCandidates.invalidatePositive(); cancelCandidateRetry(); lastChoiceKey = "";
        RequestDiagnostic invalid = new RequestDiagnostic(contact, false, -1, reason,
            readerCandidates.requestConflicts(contact, accessAids), readerCandidates.requestConflictAt());
        boolean changed = !invalid.equals(requestDiagnostic); requestDiagnostic = invalid;
        nativeReason = reason;
        if (changed) post(() -> { trace("#" + tapSerial + " " + reason); publish(reason); }, 0);
    }
    private boolean candidateCurrent(ReaderCandidates.Lease lease) {
        return candidateCurrent(lease, null, Set.of(), -1);
    }
    private static Bundle candidateContract() {
        Bundle request = new Bundle(); request.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA); return request;
    }
    private boolean candidateCurrent(ReaderCandidates.Lease lease, ReaderCandidates.CompleteRequestLease requestLease,
                                     Set<String> conflicts, long conflictAt) {
        if (pendingReaderClear >= 0) return false;
        long now = SystemClock.elapsedRealtime();
        if (!readerCandidates.valid(lease, accessAids, now)) return false;
        if (requestLease != null) return completeRequestCurrent(requestLease);
        if (!conflicts.isEmpty()) return conflictCurrent(lease, conflicts, conflictAt);
        if (lease.session().isEmpty()) return authoritativeConflictFree(nativeSessionKey);
        try {
            Bundle state = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerCandidateState", null, candidateContract());
            now = SystemClock.elapsedRealtime();
            return state != null && state.get("candidateSchema") instanceof Integer schema
                && schema == EnvironmentProvider.CANDIDATE_SCHEMA
                && (minimumReaderGeneration < 0 || state.getLong("readerLearningGeneration", -1) >= minimumReaderGeneration)
                && Set.of().equals(requestAids(state, "requestConflicts")) && state.getLong("requestConflictAt", -1) == -1
                && lease.session().equals(state.getString("session")) && lease.snapshotRevision() == state.getLong("revision", -1)
                && (lease.fused() ? state.getBundle("matches") != null && state.getBundle("matches").getInt(lease.aid()) >= 80
                    : lease.aid().equals(state.getString("value"))) && now >= state.getLong("at", -1) && now - state.getLong("at", -1) <= 1500;
        } catch (RuntimeException e) { return false; }
    }
    private boolean conflictCurrent(ReaderCandidates.Lease lease, Set<String> conflicts, long conflictAt) {
        long now = SystemClock.elapsedRealtime();
        if (!lease.fused() || conflictAt <= requestObservedAfter || now < conflictAt || now - conflictAt > 1500
                || !lease.session().equals(nativeSessionKey) || !conflicts.equals(readerCandidates.requestConflicts(nativeSessionKey, accessAids))
                || conflictAt != readerCandidates.requestConflictAt()) return false;
        try {
            Bundle state = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerCandidateState", null, candidateContract());
            now = SystemClock.elapsedRealtime(); Bundle matches = state == null ? null : state.getBundle("matches");
            return state != null && state.get("candidateSchema") instanceof Integer schema
                && schema == EnvironmentProvider.CANDIDATE_SCHEMA
                && !state.getBoolean("requestComplete", false) && !state.getBoolean("evidenceReady", false)
                && state.getString("value", "").isEmpty() && accessAids.equals(requestEligible(state))
                && conflicts.equals(requestAids(state, "requestConflicts")) && conflictAt == state.getLong("requestConflictAt", -1)
                && state.getLong("requestQualifiedAt", -1) == -1 && state.getLong("requestObservedAt", -1) == -1
                && state.getLong("requestEpoch", -1) == -1
                && (minimumReaderGeneration < 0 || state.getLong("readerLearningGeneration", -1) >= minimumReaderGeneration)
                && lease.session().equals(state.getString("session")) && lease.snapshotRevision() == state.getLong("revision", -1)
                && matches != null && matches.getInt(lease.aid(), -1) >= 80 && matches.getInt(lease.aid(), -1) <= 100
                && now >= conflictAt && now - conflictAt <= 1500
                && now >= state.getLong("at", -1) && now - state.getLong("at", -1) <= 1500;
        } catch (RuntimeException unavailable) { return false; }
    }
    private boolean completeRequestCurrent(ReaderCandidates.CompleteRequestLease lease) {
        long now = SystemClock.elapsedRealtime();
        if (pendingReaderClear >= 0 || !lease.contact().equals(nativeSessionKey)
                || lease.requestObservedAt() <= requestObservedAfter
                || !readerCandidates.validCompleteRequest(lease, accessAids, now)) return false;
        try {
            Bundle state = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerCandidateState", null, candidateContract());
            now = SystemClock.elapsedRealtime();
            Bundle matches = state == null ? null : state.getBundle("matches");
            long observed = state == null ? -1 : state.getLong("requestObservedAt", -1);
            return state != null && state.get("candidateSchema") instanceof Integer schema
                && schema == EnvironmentProvider.CANDIDATE_SCHEMA
                && state.getBoolean("requestComplete", false)
                && Set.of().equals(requestAids(state, "requestConflicts")) && state.getLong("requestConflictAt", -1) == -1
                && accessAids.equals(requestEligible(state))
                && (minimumReaderGeneration < 0 || state.getLong("readerLearningGeneration", -1) >= minimumReaderGeneration)
                && lease.contact().equals(state.getString("session")) && lease.snapshotRevision() == state.getLong("revision", -1)
                && lease.aid().equals(state.getString("value")) && matches != null && matches.size() == 1
                && matches.getInt(lease.aid(), -1) >= 95 && matches.getInt(lease.aid(), -1) <= 100
                && lease.requestEpoch() == state.getLong("requestEpoch", -1) && lease.qualifiedAt() == state.getLong("requestQualifiedAt", -1)
                && observed >= lease.requestObservedAt() && observed > requestObservedAfter && now >= observed && now - observed <= 1500
                && now >= state.getLong("at", -1) && now - state.getLong("at", -1) <= 1500
                && readerCandidates.validCompleteRequest(lease, accessAids, now);
        } catch (RuntimeException e) { return false; }
    }
    private void releaseReservation(long serial, long ticket) {
        if (serial != tapSerial || ticket != reservationSerial) return;
        rfSession.releaseUnexecuted(); selectionLocked = false; selectionScheduled = false;
        lastChoiceKey = "";
        trace("#" + serial + " 未进入硬件，释放切卡机会");
    }
    private void retryBusy(long serial) {
        if (busyRetryScheduled) return;
        busyRetryScheduled = true;
        post(() -> {
            if (serial != tapSerial) return;
            busyRetryScheduled = false;
            if (rfActive && rfSession.blocked(SystemClock.elapsedRealtime()).isEmpty()) {
                evaluate(false); forwardChoice(simpleTap ? null : readerHelper);
            }
        }, 150);
    }
    private synchronized boolean preselectedCardStalled(HeldFallback held) {
        return held != null && heldFallback == held && held.repeated() && held.tap() == tapSerial
            && manualTap == tapSerial && manualAt >= 0 && manualConfirmedAt >= manualAt
            && manualConfirmedAt < tapStarted && actual.equals(manualAid) && actual.equals(tapInitialAid);
    }
    private boolean awaitDelivery(long submittedTap) {
        return awaitDelivery(submittedTap, correctionSerial, null);
    }
    private boolean awaitDelivery(long submittedTap, long userRevision, HeldFallback held) {
        // Only the activation worker waits. A transaction during service binding is a short deferral,
        // not a permanent cancellation of the already-claimed attempt.
        long deadline = System.nanoTime() + 600_000_000L;
        while (automaticReady() && submittedTap == tapSerial && userRevision == correctionSerial
                && (SystemClock.elapsedRealtime() >= manualUntil || preselectedCardStalled(held))) {
            long now = SystemClock.elapsedRealtime();
            if (held != null && (heldFallback != held || now < held.at() || now-held.at() > 1500)) {
                deliveryReason = "原地试用依据已撤回或到期"; return false;
            }
            synchronized (rfSession) {
                long delay = nativeSessionKey.isEmpty() ? rfSession.deliveryWait(now)
                    : rfSession.heldDeliveryWait(now, TapExplorer.MIN_OFF_MS);
                if (delay == 0 && rfActive && pendingOffAt < 0) return true;
                if (delay < 0 || System.nanoTime() >= deadline) {
                    deliveryReason = rfSession.deliveryBlock(now);
                    if (deliveryReason.isEmpty()) deliveryReason = "等待本次感应状态恢复已到期";
                    return false;
                }
                // RF publication and an in-flight Provider reply can cross. Wait here
                // until the local state agrees before issuing another authority read.
                try { rfSession.wait(delay == 0 ? 20 : Math.min(20, delay)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); deliveryReason = "执行线程已中断"; return false;
                }
            }
        }
        deliveryReason = !enabled ? "智能开关已关闭" : submittedTap != tapSerial ? "感应会话已变化"
            : userRevision != correctionSerial ? "用户已重新选卡" : "手动优先尚未结束";
        return false;
    }
    private boolean pauseDelivery(long millis) {
        try { Thread.sleep(millis); return true; }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); deliveryReason = "执行线程已中断"; return false; }
    }
    private long beginSelectedAttempt(String aid) {
        synchronized (cardStateLock) {
            attemptRevision++; attemptStarted = SystemClock.elapsedRealtime(); tapSelectedAid = aid; tapEvidence = null;
            contactPresenceAt = contactEndedAt = contactNativeOffAt = -1;
            resolvedTaps.remove(tapSerial); strongTaps.remove(tapSerial);
            return attemptRevision;
        }
    }
    private void invalidateRetriedObservation(long serial, boolean wasRetry) {
        // A mere re-tap is not a correction. Only retract the immediately preceding weak event after a real retry submission.
        if (wasRetry) {
            correctedThrough = Math.max(correctedThrough, serial - 1);
            if (lastUnknownTap == serial - 1 && !lastUnknownAid.isEmpty()) {
                retractUnknown(lastUnknownAid, lastUnknownFrame);
                rejectReaderAssociation(lastUnknownAid, lastUnknownReaderSession, "retry");
            }
        }
    }
    private void retractUnknown(String aid, SmartEngine.Frame scene) {
        long wall = wallClock.getAsLong();
        EvidenceIdentity identity = aid.equals(lastUnknownAid) ? lastUnknownIdentity : EvidenceIdentity.unknown();
        captureLearningSamples();
        daily.correctRecent(aid, scene, wall, identity);
        observations.correct(aid, scene, wall, identity);
        engine.correctRecent(aid, scene, wall, identity);
        for (var visit : observations.visits) if (!visit.isActive() && visit.aid().equals(aid))
            engine.revokeObservation(aid, visit.learningIdentity());
        synchronizeDaily(wall);
        if (aid.equals(previousSwipe) && !previousTrusted) { previousSwipe = ""; previousTime = 0; previousIndependent = false; }
        save();
    }
    private void rejectReaderAssociation(String aid) {
        rejectReaderAssociation(aid, nativeSessionKey);
    }
    private void correctedTarget(String aid, String contact) {
        correctedTarget(aid, contact, true);
    }
    private void correctedTarget(String aid, String contact, boolean revokeCalibration) {
        rejectedVisit = visits.visitId(); rejectedTargets.add(aid);
        if (revokeCalibration && calibration.revoke(contact, wallClock.getAsLong())) calibrationMessage = "已撤回错误目标，重放保留反馈并重新观察校准效果";
    }
    private boolean targetRejected(String aid) {
        return rejectedVisit.equals(visits.visitId()) && rejectedTargets.contains(aid);
    }
    private void rejectReaderAssociation(String aid, String contact) {
        rejectReaderAssociation(aid, contact, "correction");
    }
    private void rejectReaderAssociation(String aid, String contact, String cause) {
        if (aid == null || aid.isEmpty()) return;
        Bundle b = new Bundle(); b.putString("aid", aid);
        b.putString("session", contact);
        b.putString("cause", cause);
        EvidenceIdentity rejected = lastUnknownIdentity;
        if ("correction".equals(cause) && aid.equals(lastUnknownAid)
                && rejected.origin() == EvidenceIdentity.Origin.READER_REFERENCE
                && !rejected.referenceId().isEmpty() && Objects.equals(contact, rejected.contactId())) {
            String referenceId = rejected.referenceId(); b.putString("referenceId", referenceId);
            post(() -> {
                if (lastUnknownIdentity.origin() == EvidenceIdentity.Origin.READER_REFERENCE
                        && referenceId.equals(lastUnknownIdentity.referenceId()) && aid.equals(lastUnknownAid)) cancelLearning();
                captureLearningSamples();
                engine.revokeReference(aid, referenceId); daily.revokeReference(aid, referenceId);
                observations.revokeReference(aid, referenceId, wallClock.getAsLong());
                synchronizeDaily(wallClock.getAsLong());
                referenceRejected++; referenceLearningReason = "明确纠正已撤回该读卡器引用及派生无线观察";
                save(); publish(referenceLearningReason);
            }, 0);
        }
        if (context == null) return;
        try { context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerReject", null, b); }
        catch (RuntimeException ignored) {}
    }
    private long reportExecution(String aid, String contact, String id, long at, String source, String stage) {
        long holdRevision = "started".equals(stage) ? invalidatePopupEvidence() : -1;
        ExecutionStamp stamp;
        synchronized (executionStamps) {
            if (stage.equals("started") && !executionStamps.containsKey(id)) {
                stamp = new ExecutionStamp(visitSourceSequence.incrementAndGet(), at, aid, contact, source);
                executionStamps.put(id, stamp);
                while (executionStamps.size() > 32) executionStamps.remove(executionStamps.keySet().iterator().next());
            } else stamp = executionStamps.get(id);
        }
        if (stamp == null) return holdRevision;
        Bundle b = new Bundle(); b.putString("aid", stamp.aid());
        b.putString("session", stamp.contact());
        b.putString("id", id); b.putLong("at", stamp.at()); b.putString("source", stamp.source()); b.putString("stage", stage);
        b.putLong("sequence", stamp.sequence()); b.putString("epoch", observationEpoch);
        try { context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerExecution", null, b); }
        catch (RuntimeException ignored) {}
        return holdRevision;
    }
    private String contactIdentity(long serial) {
        return nativeSessionKey.isEmpty() ? observationEpoch + ":" + serial : nativeSessionKey;
    }
    /** A tiny independent durable record survives cancellation of queued model writes on reload. */
    private boolean persistVisitSource() {
        return persistVisitSource(rfActive ? contactIdentity(tapSerial) : "");
    }
    private boolean persistVisitSource(String contact) {
        boolean durable; Bundle packet = null;
        synchronized (visits) {
            VisitTracker.State state = visits.snapshot();
            durable = prefs != null && SelectionSourceStore.save(prefs, state);
            // Global next-card preparation must not rewrite the completed reader's
            // target. Corrections use their separate, explicitly scoped rejection path.
            if (!contact.isEmpty() && contact.equals(state.contact()) && !state.selectedAid().isEmpty()) {
                packet = new Bundle(); packet.putString("contact", state.contact()); packet.putString("aid", state.selectedAid());
                packet.putString("origin", durable ? state.origin().name() : EvidenceIdentity.Origin.UNATTRIBUTED.name());
                packet.putString("episode", state.episode()); packet.putLong("at", SystemClock.elapsedRealtime());
                packet.putString("epoch", observationEpoch); packet.putLong("sequence", visitSourceSequence.incrementAndGet());
            }
        }
        persistenceSourceStatus = durable ? "" : "选择来源无法保存，本次来源未获持久确认";
        if (context != null && packet != null) {
            try { context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerVisit", null, packet); }
            catch (RuntimeException ignored) { /* The reader retains unknown provenance and cannot promote it. */ }
        }
        return durable;
    }
    private synchronized long beginDelivery(String aid, long tap) {
        deliveryTap = tap; deliveryAid = aid;
        return ++deliverySerial;
    }
    private synchronized void deliveryDrained(long serial) {
        // An older completion marker must not clear a more recently submitted request.
        if (serial != deliverySerial || deliveryAid.isEmpty()) return;
        if (expectedAuto.equals(deliveryAid)) expectedAuto = "";
        deliveryAid = "";
    }
    boolean canReload() { return deliveryAid.isEmpty(); }
    synchronized boolean deliverChoice(Object card) {
        if (deliveryAid.isEmpty()) return true;
        String aid;
        try { aid = String.valueOf(Reflect.call(card, "getAid")).toUpperCase(Locale.ROOT); }
        catch (Exception e) { return false; }
        if (!deliveryAid.equals(aid)) return true;
        boolean allowed = automaticReady() && deliveryTap == tapSerial && rfSession.canDeliver(SystemClock.elapsedRealtime())
            && SystemClock.elapsedRealtime() >= manualUntil;
        deliveryAid = "";
        if (!allowed) expectedAuto = "";
        else {
            long submittedTap = deliveryTap; boolean wasRetry = explorer.retrying();
            explorer.attempted(aid); post(() -> invalidateRetriedObservation(submittedTap, wasRetry), 0);
        }
        return allowed;
    }
    Object replacement(Context c) {
        if (!automaticReady() || !switchOn(c)) return null;
        String aid = SystemClock.elapsedRealtime() < manualUntil ? manualAid : expectedAuto.isEmpty() ? actual : expectedAuto;
        return cardObjects.get(aid);
    }
    void manual(String aid) {
        manual(aid, "模块明确选卡");
    }
    private void manual(String aid, String source) {
        String id = UUID.randomUUID().toString();
        manualPending(aid, id); manualSource = source;
        long at = SystemClock.elapsedRealtime();
        reportExecution(aid, rfActive ? nativeSessionKey : "", id, at, "manual", "started");
        confirmManual(aid);
    }
    void manualPending(String aid) {
        manualPending(aid, UUID.randomUUID().toString());
    }
    synchronized void manualPending(String aid, String requestId) {
        cancelPopupHold();
        manualDisplay = null; manualTouchRevision = touchRevision;
        correctionSerial++;
        manualRequestId = requestId;
        manualPrevious = actual; manualScene = tapFrame;
        manualAid = aid.toUpperCase(Locale.ROOT); manualAt = SystemClock.elapsedRealtime(); manualUntil = manualAt + 90000;
        manualTap = rfActive ? tapSerial : -1; manualConfirmedAt = -1;
        manualSource = "模块明确选卡"; expectedAuto = ""; expectedRequest = "";
        preparedAid = ""; preparedAt = -1;
        trace("手动请求已接收，等待卡片激活");
    }
    ActivationController.Admission manualAdmission(String aid, String requestId) {
        return new ActivationController.Admission() {
            private long executedAt = -1;
            private String contact = "";
            private VisitTracker.State previousOrigin;
            public boolean getAsBoolean() { return !closed && requestId.equals(manualRequestId) && aid.equalsIgnoreCase(manualAid); }
            public String reason() { return "手动请求已被更新或控制器已退役"; }
            public String decisionSource() { return "用户明确选择"; }
            public long contact() { return tapSerial; }
            public void executing() throws ActivationController.NotExecuted {
                executedAt = SystemClock.elapsedRealtime(); contact = rfActive ? nativeSessionKey : "";
                previousOrigin = visits.snapshot();
                if (rfActive) { tapCandidates.add(aid); beginSelectedAttempt(aid); }
                visits.selected(aid, requestId, EvidenceIdentity.Origin.MANUAL, executedAt, wallClock.getAsLong());
                if (!persistVisitSource()) throw new ActivationController.NotExecuted();
                reportExecution(aid, contact, requestId, executedAt, "manual", "started");
                post(SmartCoordinator.this::save, 0);
            }
            public void revoked() {
                reportExecution(aid, contact, requestId, executedAt, "manual", "revoked");
                if (requestId.equals(manualRequestId) && previousOrigin != null)
                    visits.rollbackSelection(requestId, previousOrigin, SystemClock.elapsedRealtime(), wallClock.getAsLong());
                persistVisitSource(contact);
                post(SmartCoordinator.this::save, 0);
            }
        };
    }
    synchronized void manualCompleted(Bundle result) {
        if (!result.getString("aid", "").equals(manualAid) || !result.getString("id", "").equals(manualRequestId)) return;
        if (!result.getBoolean("superseded") && result.getBoolean("observationCurrent", true)
                && cardState().aid().equalsIgnoreCase(manualAid)
                && ("VERIFIED".equals(result.getString("stage")) || result.getBoolean("backendOk")
                    && result.getBoolean("nativeRecordMatches") && result.getBoolean("walletCacheUpdated"))) {
            SwipePage page = swipePage;
            if (page != null && manualTouchRevision == touchRevision && confirmedManualChoice(manualAid)) {
                manualDisplay = new ManualDisplay(page,cardState(),correctionSerial,touchRevision,tapSerial);
                requestPageSync();
            }
            return;
        }
        manualUntil = 0; manualTap = -1; manualConfirmedAt = -1;
        trace("手动激活未确认，释放手动优先；未修改学习");
    }
    private synchronized boolean confirmedManualChoice(String aid) {
        return manualAt >= 0 && manualConfirmedAt >= manualAt && aid.equalsIgnoreCase(manualAid)
            && SystemClock.elapsedRealtime() < manualUntil;
    }
    private synchronized void confirmManual(String aid) {
        if (!aid.equalsIgnoreCase(manualAid) || manualConfirmedAt >= manualAt
                || manualAt < 0 || SystemClock.elapsedRealtime() >= manualUntil) return;
        manualConfirmedAt = SystemClock.elapsedRealtime();
        visits.selected(aid, manualRequestId, EvidenceIdentity.Origin.MANUAL, manualConfirmedAt, wallClock.getAsLong());
        persistVisitSource();
        if (manualTap == tapSerial && !rfActive) manualUntil = 0;
        if (!aid.equals(tapSelectedAid)) beginSelectedAttempt(aid);
        String previous = manualPrevious;
        long correctedTap = tapSerial;
        long confirmedAttempt = attemptRevision, confirmedCorrection = correctionSerial;
        String confirmedRequest = manualRequestId;
        String correctedContact = contactIdentity(correctedTap);
        SmartEngine.Frame scene = manualScene;
        post(() -> {
            if (!enabled || correctedTap != tapSerial || confirmedAttempt != attemptRevision
                    || confirmedCorrection != correctionSerial || !confirmedRequest.equals(manualRequestId)
                    || !aid.equalsIgnoreCase(manualAid) || !aid.equalsIgnoreCase(tapSelectedAid)
                    || !aid.equalsIgnoreCase(cardState().aid())) return;
            explorer.reset();
            cancelLearning();
            if (rfActive) { explorer.begin(tapStarted, aid, frame, true); explorerTap = tapSerial; }
            correctedThrough = Math.max(correctedThrough, correctedTap - 1);
            tapSelectedAid = aid; tapEvidence = null; resolvedTaps.remove(tapSerial); strongTaps.remove(tapSerial);
            tapCandidates.add(aid); tapWasPredicted = false; tapWasExplored = false;
            if (!previous.equalsIgnoreCase(aid) && scene != null) {
                correctedTarget(previous, correctedContact, false);
                retractUnknown(previous, scene);
                long now = SystemClock.elapsedRealtime();
                if (rfActive || lastFieldOffAt >= 0 && now >= lastFieldOffAt && now - lastFieldOffAt <= TapExplorer.RETAP_MS)
                    calibrationTarget(aid, SelectionCalibration.FeedbackSource.MANUAL_CORRECTION,
                        correctedContact, wallClock.getAsLong());
            }
            save();
        }, 0);
        if (!previous.equalsIgnoreCase(aid)) rejectReaderAssociation(previous);
        trace("明确选卡已激活：" + manualSource);
    }
    void activation(String aid, int result, String operation) {
        if (operation != null && operation.startsWith("DISABLE_PAY")) {
            synchronized (cardStateLock) {
                PopupHold hold = currentPopupHoldLocked(SystemClock.elapsedRealtime());
                invalidatePopupEvidenceLocked();
                // A successful stop of this request's old card does not stop its execution.
                if (hold == null || result != 0 || !"DISABLE_PAY".equals(operation)
                        || !hold.previous().aid().equalsIgnoreCase(aid)) { popupHold = null; popupHoldRevision++; }
            }
            runtime.controlEvidence(aid, "deactivation", SystemClock.elapsedRealtime(), result, tapSerial);
            trace("#" + tapSerial + " 原生停用事件 " + operation + " / " + result); return;
        }
        if (!"ENABLE_PAY".equals(operation)) return;
        runtime.controlEvidence(aid, "activation", SystemClock.elapsedRealtime(), result, tapSerial);
        if (result != 0) { invalidatePopupEvidence(); if (aid.equals(expectedAuto)) expectedAuto = ""; return; }
        if (enabled && !touchAid.isEmpty() && !aid.equalsIgnoreCase(touchAid)
                && SystemClock.elapsedRealtime() < touchUntil && !aid.equalsIgnoreCase(expectedAuto)) {
            touchUntil = 0; manual(aid, "小米页面触摸后换卡");
        }
        long stateVersion, evidenceRevision, evidenceAt; boolean changed;
        synchronized (cardStateLock) {
            popupHold = null; popupHoldRevision++;
            changed = !actual.equalsIgnoreCase(aid);
            activationSequence++;
            if (changed) { actual = aid.toUpperCase(Locale.ROOT); cardStateRevision++; }
            stateVersion = cardStateRevision;
            evidenceRevision = popupRevision; evidenceAt = SystemClock.elapsedRealtime();
        }
        if (changed && enabled) nativeSelectionBoundary(actual);
        synchronized (cardStateLock) {
            if (cardStateRevision == stateVersion && popupRevision == evidenceRevision && actual.equalsIgnoreCase(aid))
                rememberPopupEvidenceLocked(evidenceAt);
        }
        if (rfActive) tapActivationAid = actual;
        requestPageSync();
        trace("#" + tapSerial + " 原生激活回调：" + cardName(actual));
        if (enabled && accessAids.contains(actual))
            post(() -> {
                if (!enabled || !aid.equalsIgnoreCase(actual)) return;
                Object card = cardObjects.get(aid);
                if (card != null) try { updateCacheIfCurrent(aid, stateVersion, stateVersion, () ->
                    Reflect.call(loader.loadClass("com.miui.tsmclient.util.w2"), "v",
                        new Class<?>[]{Context.class, loader.loadClass("com.miui.tsmclient.entity.CardInfo"), boolean.class}, context, card, false)); }
                catch (Exception ignored) {}
                publish("目标卡收到原生激活成功回调");
            }, 0);
    }
    private void nativeSelectionBoundary(String aid) {
        if (manualAt >= 0 && manualConfirmedAt >= manualAt && !aid.equalsIgnoreCase(manualAid)) {
            manualUntil = 0; manualTap = -1; manualConfirmedAt = -1;
        }
        if (!rfActive) return;
        VisitTracker.State source = visits.snapshot();
        // Our execution path has already opened this target's attempt before Binder.
        // A duplicate activation must not discard its matching HCI or manual provenance.
        if (aid.equalsIgnoreCase(tapSelectedAid) && aid.equalsIgnoreCase(source.selectedAid())) {
            long serial = tapSerial, revision = attemptRevision;
            post(() -> { if (serial == tapSerial && revision == attemptRevision && aid.equalsIgnoreCase(cardState().aid()))
                tapCandidates.add(aid); }, 0);
            return;
        }
        beginSelectedAttempt(aid);
        long serial = tapSerial, revision = attemptRevision, now = SystemClock.elapsedRealtime();
        visits.selected(aid, "native:" + UUID.randomUUID(), EvidenceIdentity.Origin.UNATTRIBUTED,
            now, wallClock.getAsLong());
        persistVisitSource();
        post(() -> {
            if (serial != tapSerial || revision != attemptRevision) return;
            cancelLearning(); tapCandidates.add(aid);
            tapWasPredicted = false; tapWasExplored = false;
            save();
            trace("#" + serial + " 外部激活改变当前卡，开始新的交换观察：" + cardName(aid));
        }, 0);
    }
    boolean controlActivated(String aid) {
        return controlActivated(aid, cardState().revision());
    }
    boolean controlActivated(String aid, long observedRevision) {
        return controlActivated(aid, observedRevision, popupStamp());
    }
    boolean controlActivated(String aid, long observedRevision, PopupStamp observation) {
        long acceptedRevision, evidenceRevision, evidenceAt;
        synchronized (cardStateLock) {
            if (observedRevision != cardStateRevision) return false;
            popupHold = null; popupHoldRevision++;
            if (!actual.equalsIgnoreCase(aid)) { actual = aid.toUpperCase(Locale.ROOT); cardStateRevision++; }
            acceptedRevision = cardStateRevision;
            evidenceRevision = observation.revision(); evidenceAt = observation.at();
        }
        confirmManual(aid);
        rememberPopupEvidence(aid, acceptedRevision, evidenceRevision, evidenceAt);
        requestPageSync();
        // Physical card activation is not a successful reader transaction or a learning label.
        post(() -> publish("独立控制器已回读目标卡激活状态"), 0);
        return true;
    }
    boolean controlReported(String aid) {
        return controlReported(aid, cardState().revision());
    }
    boolean controlReported(String aid, long observedRevision) {
        return controlReported(aid, observedRevision, popupStamp());
    }
    boolean controlReported(String aid, long observedRevision, PopupStamp observation) {
        long acceptedRevision, evidenceRevision, evidenceAt;
        synchronized (cardStateLock) {
            if (observedRevision != cardStateRevision) return false;
            popupHold = null; popupHoldRevision++;
            if (!actual.equalsIgnoreCase(aid)) { actual = aid.toUpperCase(Locale.ROOT); cardStateRevision++; }
            acceptedRevision = cardStateRevision;
            evidenceRevision = observation.revision(); evidenceAt = observation.at();
        }
        confirmManual(aid);
        rememberPopupEvidence(aid, acceptedRevision, evidenceRevision, evidenceAt);
        requestPageSync();
        post(() -> publish("原生激活记录与目标一致，默认卡缓存已同步；门控结果仍未知"), 0);
        return true;
    }
    boolean rfBusy() {
        long now = SystemClock.elapsedRealtime();
        return rfActive || lastFieldOffAt >= 0 && now >= lastFieldOffAt && now - lastFieldOffAt < 1000;
    }
    boolean suppressRfPopup(String kind, Intent intent) {
        if (closed) return popupResult(false, kind, "closed");
        if (!available) return popupResult(false, kind, "hooks_unavailable");
        if (context == null) return popupResult(false, kind, "not_initialized");
        if (!enabled) return popupResult(false, kind, "smart_off");
        PopupHold hold = null;
        try {
            if (android.provider.Settings.Secure.getInt(context.getContentResolver(), "key_simple_card_swipe_switch", 0) != 1) {
                cancelPopupHold();
                return popupResult(false, kind, "simple_off");
            }
            CardState current; long revision; boolean recent;
            long manualRevision = correctionSerial;
            long now = SystemClock.elapsedRealtime();
            synchronized (cardStateLock) {
                current = new CardState(actual, cardStateRevision); revision = popupRevision;
                hold = currentPopupHoldLocked(now);
                recent = popupEvidence != null && popupEvidence.card().equals(current)
                    && now >= popupEvidence.at() && now - popupEvidence.at() <= POPUP_EVIDENCE_MS;
            }
            // A routine rebuild replaces these containers even when the relevant cards
            // are unchanged. Re-read them once, retaining the original physical-card,
            // execution and manual revisions across both eligibility checks.
            for (int registryRead = 0; registryRead < 2; registryRead++) {
                Map<String, Object> objects = cardObjects;
                Set<String> access = accessAids;
                if (!ordinaryPopupCard(current.aid(), objects, access)) {
                    cancelPopupHold(hold);
                    return popupResult(false, kind, "current_not_access");
                }
                if (now < manualUntil && !manualAid.isEmpty() && !ordinaryPopupCard(manualAid, objects, access))
                    return popupResult(false, kind, "manual_protected");
                boolean switching = hold != null && ordinaryPopupCard(hold.target(), objects, access);
                if (hold != null && !switching) cancelPopupHold(hold);
                AutomaticSwipePopup.Decision result = AutomaticSwipePopup.decide(loader, kind, intent, current.aid(), access, recent, switching);
                if (result.suppress() && android.provider.Settings.Secure.getInt(context.getContentResolver(), "key_simple_card_swipe_switch", 0) != 1) {
                    cancelPopupHold();
                    result = new AutomaticSwipePopup.Decision(false, "simple_off");
                }
                boolean rereadRegistry = false;
                synchronized (cardStateLock) {
                    long finishedAt = SystemClock.elapsedRealtime();
                    boolean held = "rf_timeout_switching".equals(result.reason());
                    if (held && (hold == null || currentPopupHoldLocked(finishedAt) != hold))
                        result = new AutomaticSwipePopup.Decision(false, "switch_finished");
                    if (result.suppress() && ("UNKNOWN".equals(kind) || "SMART_SELECT_CARD".equals(kind))
                            && !held
                            && (popupEvidence == null || !popupEvidence.card().equals(current)
                                || finishedAt < popupEvidence.at() || finishedAt - popupEvidence.at() > POPUP_EVIDENCE_MS))
                        result = new AutomaticSwipePopup.Decision(false, "no_current_evidence");
                    if (!enabled || !available || closed || cardStateRevision != current.revision()
                            || !actual.equals(current.aid()) || popupRevision != revision
                            || correctionSerial != manualRevision
                            || now < manualUntil && !manualAid.isEmpty() && !access.contains(manualAid))
                        result = new AutomaticSwipePopup.Decision(false, "state_changed");
                    if (cardObjects != objects || accessAids != access) {
                        if (result.suppress() && registryRead == 0) rereadRegistry = true;
                        else result = new AutomaticSwipePopup.Decision(false, "state_changed");
                    }
                }
                if (rereadRegistry) continue;
                // trace takes the coordinator lock; never call it while owning cardStateLock.
                return popupResult(result.suppress(), kind, result.reason());
            }
            return popupResult(false, kind, "state_changed");
        } catch (Exception | LinkageError ignored) {
            cancelPopupHold(hold);
            return popupResult(false, kind, "parse_failed");
        }
    }
    private boolean ordinaryPopupCard(String aid, Map<String, Object> objects, Set<String> access) throws Exception {
        Object card = objects.get(aid);
        return access.contains(aid) && card != null
            && loader.loadClass("com.miui.tsmclient.entity.CardInfo").isInstance(card)
            && aid.equals(Reflect.call(card, "getAid"))
            && Boolean.TRUE.equals(Reflect.call(card, "isMiFareCard"))
            && Boolean.FALSE.equals(Reflect.call(card, "isTransCard"))
            && Boolean.FALSE.equals(Reflect.call(card, "isSecure"))
            && Boolean.FALSE.equals(Reflect.call(card, "isKeepActivated"))
            && Boolean.TRUE.equals(Reflect.call(card, "isCanSwipe"));
    }
    private long invalidatePopupEvidence() {
        synchronized (cardStateLock) {
            invalidatePopupEvidenceLocked(); popupHold = null;
            return ++popupHoldRevision;
        }
    }
    private void invalidatePopupEvidenceLocked() {
        popupEvidence = null; popupBoundaryAt = SystemClock.elapsedRealtime(); popupRevision++;
    }
    private void holdAutomaticPopup(CardState previous, String target, String request, String contact,
            long tap, long attempt, long correction, long at, long holdRevision) {
        try {
            long revision;
            synchronized (cardStateLock) { revision = popupRevision; }
            Map<String, Object> objects = cardObjects; Set<String> access = accessAids;
            if (previous.aid().equals(target) || contact.isEmpty()
                    || android.provider.Settings.Secure.getInt(context.getContentResolver(), "key_simple_card_swipe_switch", 0) != 1
                    || !ordinaryPopupCard(previous.aid(), objects, access) || !ordinaryPopupCard(target, objects, access)) return;
            if (android.provider.Settings.Secure.getInt(context.getContentResolver(), "key_simple_card_swipe_switch", 0) != 1) return;
            synchronized (cardStateLock) {
                if (cardObjects != objects || accessAids != access || popupRevision != revision
                        || popupHoldRevision != holdRevision) return;
                popupHold = new PopupHold(previous, target, request, contact, tap, attempt, correction, at);
                currentPopupHoldLocked(SystemClock.elapsedRealtime());
            }
        } catch (Exception | LinkageError ignored) { /* Optional page hold cannot fail card execution. */ }
    }
    /** Only execution identity can keep a timeout page waiting; no activation/HCI proof is restored. */
    private PopupHold currentPopupHoldLocked(long now) {
        PopupHold hold = popupHold;
        // Native RF edges can flicker during one contact. Honor the same departure
        // threshold even if the debounce Handler has not run, without renewing at.
        if (hold != null && (!enabled || !available || closed || !rfActive
                || pendingOffAt >= 0 && (now < pendingOffAt || now - pendingOffAt >= TapExplorer.MIN_OFF_MS)
                || hold.tap() != tapSerial || !hold.contact().equals(nativeSessionKey)
                || hold.attempt() != attemptRevision || hold.correction() != correctionSerial
                || !hold.request().equals(expectedRequest) || !hold.target().equals(expectedAuto)
                || !hold.target().equals(tapSelectedAid) || now < manualUntil
                || !hold.previous().equals(new CardState(actual, cardStateRevision))
                || now < hold.at() || now - hold.at() > POPUP_SWITCH_HOLD_MS)) popupHold = null;
        return popupHold;
    }
    private void cancelPopupHold() { synchronized (cardStateLock) { popupHold = null; popupHoldRevision++; } }
    private void cancelPopupHold(PopupHold hold) {
        synchronized (cardStateLock) {
            if (hold != null && popupHold == hold) { popupHold = null; popupHoldRevision++; }
        }
    }
    private void cancelPopupHold(String request) {
        synchronized (cardStateLock) {
            if (popupHold != null && popupHold.request().equals(request)) { popupHold = null; popupHoldRevision++; }
        }
    }
    private void rememberPopupEvidence(String aid, long revision, long evidenceRevision, long at) {
        synchronized (cardStateLock) {
            if (cardStateRevision == revision && popupRevision == evidenceRevision && actual.equalsIgnoreCase(aid))
                rememberPopupEvidenceLocked(at);
        }
    }
    private void rememberPopupEvidenceLocked(long at) {
        CardState current = new CardState(actual, cardStateRevision);
        if (enabled && available && !closed && accessAids.contains(actual) && at >= 0 && at <= SystemClock.elapsedRealtime()
                && (popupEvidence == null || !popupEvidence.card().equals(current) || at > popupEvidence.at()))
            popupEvidence = new PopupEvidence(current, at);
    }
    private synchronized boolean popupResult(boolean suppress, String kind, String reason) {
        // Fixed event names/reasons only; no extras, card payload or unbounded event collection.
        String event = switch (kind == null ? "" : kind) {
            case "RF_ON", "UNKNOWN", "SMART_SELECT_CARD", "TRANSACTION" -> kind;
            default -> "OTHER";
        };
        popupDecision = event + " · " + (suppress ? "保持简洁" : "保留原生") + " · " + reason;
        if (suppress) suppressedRfPopups++; else keptAutomaticPopups++;
        trace("#" + tapSerial + " 自动刷卡页：" + popupDecision);
        return suppress;
    }
    void pageIntent(Object owner, Intent intent) {
        SwipePage previous = swipePage;
        try {
            if (enabled && !closed && context != null && previous != null && previous.owns(owner)
                    && intent != null && !intent.hasExtra("aid") && !intent.hasExtra("card_group_id")
                    && !intent.getBooleanExtra("com.miui.nfc.extras.FLAG_QR_PAY",false)
                    && "com.miui.nfc.action.TRANSACTION".equals(intent.getStringExtra("event_source_type"))) {
                // f4 forwards ordinary transactions to the very same fragment.
                // A transaction may retain an RF page, but can never acquire one.
                String current = actual, entered = tapInitialAid;
                if (AutomaticSwipePopup.decide(loader,"TRANSACTION",intent,current,accessAids,false).suppress()
                        || !entered.equals(current) && AutomaticSwipePopup.decide(loader,"TRANSACTION",intent,entered,accessAids,false).suppress()) return;
            }
            if (previous != null) previous.release();
            swipePage = null;
            manualDisplay = null;
            if (closed || context == null || owner == null) return;
            SwipePage page = SwipePage.open(loader,owner,intent,this::requestPageSync);
            if (page == null) {
                if (previous != null) trace("#" + tapSerial + " 刷卡页入口变化，结束自动同步");
                return;
            }
            swipePage = page;
            if (page.automatic() && android.provider.Settings.Secure.getInt(context.getContentResolver(),
                    "key_simple_card_swipe_switch",0) == 1) { page.release(); swipePage = null; return; }
            trace("#" + tapSerial + (page.automatic() ? " 已关联原生感应页" : " 已关联手动选卡页"));
            requestPageSync();
        } catch (Exception | LinkageError ignored) {
            if (swipePage != null) swipePage.release();
            swipePage = null;
            trace("刷卡页未能关联，保留原生显示");
        }
    }
    void pageListed(Object owner) {
        SwipePage page = swipePage;
        if (page != null && page.owns(owner)) { page.listChanged(); requestPageSync(); }
    }
    private void requestPageSync() {
        SwipePage page = swipePage;
        if (page == null || closed || pendingOffAt >= 0 || manualDisplay == null
                && (!page.automatic() || !rfActive || simpleTap || pageTouch == tapSerial)) return;
        if (pageQueued.compareAndSet(false,true) && !fieldHandler.post(refreshPage)) pageQueued.set(false);
    }
    private boolean pageCurrent(SwipePage page,long tap,CardState state,long attempt,long user) {
        PageHold hold = pageHold;
        return page == swipePage && page.automatic() && tap == tapSerial && rfActive && !simpleTap && automaticReady()
            && !closed && available && pendingOffAt < 0 && clearedTap != tap && pageTouch != tap
            && correctionSerial == user && SystemClock.elapsedRealtime() >= manualUntil
            && attempt == attemptRevision && !accessCatalogChanging && state.equals(cardState())
            && (tapSubmittedAid.isEmpty() ? !selectionLocked && hold != null && hold.tap() == tap
                && hold.state().equals(state) : state.aid().equals(tapSubmittedAid)
                && state.aid().equals(tapSelectedAid));
    }
    private boolean manualDisplayCurrent(ManualDisplay display) {
        return display == manualDisplay && !closed && display.page() == swipePage && display.tap() == tapSerial
            && display.user() == correctionSerial && display.touches() == touchRevision && pendingOffAt < 0
            && display.state().equals(cardState()) && confirmedManualChoice(display.state().aid());
    }
    private void syncPage() {
        SwipePage page = swipePage;
        if (page == null) return;
        ManualDisplay display = manualDisplay;
        if (display != null && manualDisplayCurrent(display)) {
            try {
                if (page.display(loader,display.state().aid(),display.tap(),false,
                        () -> manualDisplayCurrent(display),this::requestPageSync))
                    trace("手动选择已同步到原生刷卡页");
            } catch (Exception | LinkageError failure) { trace("手动页面同步未完成：" + failure.getClass().getSimpleName()); }
            return;
        }
        long tap=tapSerial, attempt=attemptRevision, user=correctionSerial;
        CardState state=cardState();
        if (!pageCurrent(page,tap,state,attempt,user) || state.aid().isEmpty()) return;
        try {
            Object card=cardObjects.get(state.aid());
            if (card == null || !XiaomiCardBackend.eligible(card)) return;
            if (page.display(loader,state.aid(),tap,!tapSubmittedAid.isEmpty(),() -> pageCurrent(page,tap,state,attempt,user)
                    && cardObjects.get(state.aid()) == card, this::requestPageSync))
                trace("#" + tap + " 原生刷卡页已同步当前卡");
        } catch (Exception | LinkageError failure) { trace("刷卡页同步未完成：" + failure.getClass().getSimpleName()); }
    }
    void touched() {
        touchRevision++; manualDisplay = null;
        pageTouch = tapSerial;
        touchUntil = SystemClock.elapsedRealtime() + 5000;
        touchAid = actual;
        // Touching the page or reactivating the same card is not a manual card selection.
    }
    void hciSwipe(Object card, Object event) {
        if (!enabled || closed || event == null || card == null) return;
        try {
            String aid = String.valueOf(Reflect.call(card, "getAid")).toUpperCase(Locale.ROOT);
            // NfcEventMonitorService.A calls SwipeCardEventHelper.a(true, card) even with a NULL HCI event.
            // Inspect the event itself, never that unconditional boolean or HciEventInfo's default success flag.
            if (aid.equalsIgnoreCase(String.valueOf(Reflect.call(event, "e")))) parsed(event);
        } catch (Exception ignored) { /* Missing or mismatched HCI is not evidence. */ }
    }
    void explicitResult(Object event, boolean success) { if (enabled && !closed) explicitOutcomes.put(event, success); }
    Object parseToken(byte[] aid, byte[] payload) {
        if (!enabled || closed) return null;
        String fingerprint = HciFingerprint.of(aid, payload);
        return fingerprint.isEmpty() ? null : new ParseTicket(fingerprint, SystemClock.elapsedRealtime(), nativeSessionKey, tapSerial, attemptRevision);
    }
    void parsed(Object event, Object token) {
        if (!enabled || closed || event == null || !(token instanceof ParseTicket ticket)) { if (event != null) explicitOutcomes.remove(event); return; }
        if (ticket.tap() != tapSerial || ticket.attempt() != attemptRevision || !ticket.contact().equals(nativeSessionKey)) {
            explicitOutcomes.remove(event); return;
        }
        ParsedProof matched = null;
        synchronized (nativeProofs) {
            for (ParsedProof proof : nativeProofs) {
                if (!proof.fingerprint().equals(ticket.fingerprint()) || proof.at() > ticket.at() || ticket.at() - proof.at() > 3000) continue;
                if (matched != null && (matched.tap() != proof.tap() || matched.attempt() != proof.attempt()
                        || !matched.contact().equals(proof.contact()))) { explicitOutcomes.remove(event); return; }
                matched = proof;
            }
        }
        if (matched == null || matched.tap() != ticket.tap() || matched.attempt() != ticket.attempt()
                || !matched.contact().equals(ticket.contact())) { explicitOutcomes.remove(event); return; }
        parsedProofs.put(event, matched); parsed(event);
    }
    void parsed(Object event) {
        if (!enabled || event == null) return;
        try {
            ParsedProof proof = parsedProofs.get(event);
            if (proof == null || proof.tap() != tapSerial || proof.attempt() != attemptRevision || !proof.contact().equals(nativeSessionKey)) return;
            Object kind = Reflect.fieldByType(event, loader.loadClass("com.miui.tsmclient.hcievent.HciEventInfo$b").getName());
            String type = String.valueOf(kind);
            if (!type.equals("NonTransaction") && !type.equals("TransCard")) return;
            String aid = String.valueOf(Reflect.call(event, "e")).toUpperCase(Locale.ROOT);
            if (!proof.aid().equals(aid)) return;
            Boolean explicit = explicitOutcomes.remove(event);
            if (explicit == null) { evidence(aid, DailyLearning.Evidence.PARSED_OBSERVATION, proof.at(), proof.tap(), proof.attempt()); return; }
            evidence(aid, explicit ? DailyLearning.Evidence.PARSED_SUCCESS : DailyLearning.Evidence.PARSED_FAILURE,
                proof.at(), proof.tap(), proof.attempt());
        } catch (Exception ignored) { /* Unknown parser contract cannot manufacture success. */ }
    }
    void reportedSwipe(Object card) {
        if (!enabled || closed || card == null) return;
        try {
            Object value = Reflect.call(card, "getAid");
            if (value instanceof String aid) swipe(Contract.normalizeAid(aid));
        } catch (Exception ignored) { /* An optional observation must not fail the wallet's completed call. */ }
    }
    void swipe(String aid) { evidence(aid, DailyLearning.Evidence.REPORTED); }
    private void captureTapFrame() {
        enforceLocationPolicy();
        long now = SystemClock.elapsedRealtime();
        if (!rfActive || handledTap != tapSerial || tapFrame != null || now - tapStarted > 3000) return;
        if (TapExplorer.fresh(frame, now) || frameRawDetails.containsKey(ObservationLedger.LOCATION_RAW_KEY)) {
            tapFrame = frame; tapFrameAt = now; tapMeasurement = frameMeasurement;
            tapFeatureMeasurements = measurementMap(frameFeatureMeasurements, tapFrame, now);
            tapRawDetails = detailsFor(frameRawDetails, atObservation(tapFrame, now));
            tapRawBudgetOmitted = frameRawBudgetOmitted;
            tapCollectionTimeline = frameCollectionTimeline;
        }
    }
    private void captureBeforeEvidence(long cutoff) {
        // Only use packets already received by the broker when the event happened, never a new scan.
        Bundle query = new Bundle(); query.putLong("cutoff", cutoff);
        try {
            Bundle data = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "before", null, query);
            if (data == null || !data.getBoolean("collectorConnected") || !data.containsKey("receivedAt")) return;
            long received = data.getLong("receivedAt"), at = data.getLong("at", -1);
            if (received < 0 || received > cutoff || at < 0 || cutoff < at || cutoff - at > 90000) return;
            CapturedFrame captured = capturePacket(data, Set.of(), cutoff);
            SmartEngine.Frame scene = captured.frame();
            // The initial frame is a preview, not the frozen HCI scene. A newer causal
            // packet may also be empty: do not resurrect radios absent from that packet.
            tapFrame = scene; tapFrameAt = received;
            tapMeasurement = captured.measurement(); tapFeatureMeasurements = captured.measurements(); tapRawDetails = captured.rawDetails();
            tapRawBudgetOmitted = captured.rawBudgetOmitted();
            tapCollectionTimeline = captured.collectionTimeline();
        } catch (Exception ignored) { /* Missing historical data remains unknown. */ }
    }
    private void evidence(String aid, DailyLearning.Evidence source) {
        evidence(aid, source, SystemClock.elapsedRealtime());
    }
    private void evidence(String aid, DailyLearning.Evidence source, long eventElapsed) {
        evidence(aid, source, eventElapsed, tapSerial, attemptRevision);
    }
    private void evidence(String aid, DailyLearning.Evidence source, long eventElapsed, long serial, long revision) {
        evidence(aid, source, eventElapsed, serial, revision, null);
    }
    private void evidence(String aid, DailyLearning.Evidence source, long eventElapsed, long serial, long revision, ReferenceProof reference) {
        if (source == DailyLearning.Evidence.PROTOCOL_REFERENCE && reference == null) return;
        long receivedAt = SystemClock.elapsedRealtime();
        if (eventElapsed < 0 || eventElapsed > receivedAt || receivedAt - eventElapsed > 3000) return;
        long wall = wallClock.getAsLong() - (receivedAt - eventElapsed);
        long correction = correctionSerial, epoch = learningEpoch.get(), capturedMode = modeRevision;
        if (!enabled || serial == 0 || serial == clearedTap) return;
        post(() -> {
            if (!enabled || epoch != learningEpoch.get() || revision != attemptRevision || serial != tapSerial || handledTap != serial || eventElapsed - tapStarted > 30000
                    || cards.stream().noneMatch(c -> c.aid().equals(aid) && c.eligible())) return;
            if (!tapCandidates.contains(aid) || !tapSelectedAid.isEmpty() && !tapSelectedAid.equals(aid)) return;
            boolean referenced = reference != null;
            if (referenced && (reference.tap() != serial || reference.attempt() != revision || reference.hciAt() != eventElapsed
                    || !reference.aid().equals(aid) || !reference.contact().equals(nativeSessionKey)
                    || reference.referenceId().equals(nativeSessionKey) || reference.commandAt() < tapStarted
                    || reference.commandAt() < attemptStarted || !aid.equals(visits.snapshot().selectedAid()))) {
                rejectReference("协议引用的接触、目标或执行阶段已变化"); return;
            }
            boolean strong = source == DailyLearning.Evidence.PARSED_SUCCESS || source == DailyLearning.Evidence.PARSED_FAILURE;
            if (source != DailyLearning.Evidence.REPORTED) {
                transactionTap = serial;
                if (source == DailyLearning.Evidence.PARSED_SUCCESS) rfSession.transaction();
                else rfSession.exchange(eventElapsed);
                explorer.transaction();
            }
            if (strong) {
                if (resolvedTaps.size() >= 64) { resolvedTaps.clear(); strongTaps.clear(); }
                resolvedTaps.add(serial); strongTaps.add(serial);
            }
            if (tapEvidence == DailyLearning.Evidence.PARSED_FAILURE || tapEvidence == DailyLearning.Evidence.PARSED_SUCCESS) return;
            if (!strong && tapEvidence != null && !(source == DailyLearning.Evidence.PARSED_OBSERVATION
                    && tapEvidence == DailyLearning.Evidence.REPORTED)
                    && !(referenced && (tapEvidence == DailyLearning.Evidence.REPORTED || tapEvidence == DailyLearning.Evidence.PARSED_OBSERVATION))) return;
            if (source == DailyLearning.Evidence.PARSED_OBSERVATION && tapEvidence == DailyLearning.Evidence.REPORTED)
                resolvedTaps.add(serial);
            captureBeforeEvidence(eventElapsed);
            if (tapFrame != null && tapFrameAt <= eventElapsed) explorer.observe(tapFrame, eventElapsed);
            // Freeze only data observed by the time of the evidence, never a later callback.
            boolean beforeEvent = tapFrame != null && tapFrameAt <= eventElapsed;
            SmartEngine.Frame available = atObservation(withReader(beforeEvent ? tapFrame
                : new SmartEngine.Frame(Map.of(), Set.of(), eventElapsed, 0), eventElapsed).current(eventElapsed), eventElapsed);
            String measured = beforeEvent ? tapMeasurement : "";
            Map<String,String> measuredFeatures = new HashMap<>(measurementMap(beforeEvent ? tapFeatureMeasurements : Map.of(), available, eventElapsed));
            SmartEngine.Frame initialFrozen = referenced ? referenceWirelessFrame(available, measuredFeatures, eventElapsed) : available;
            Map<String,Map<String,String>> initialDetails = detailsFor(beforeEvent ? tapRawDetails : Map.of(), initialFrozen);
            if (capturedMode != modeRevision || !locationAllowed()) {
                initialFrozen = withoutLocation(initialFrozen);
                initialDetails = withoutLocationDetails(initialDetails);
            }
            measuredFeatures.keySet().retainAll(initialFrozen.signals().keySet());
            if (referenced && measuredFeatures.isEmpty()) {
                rejectReference("已识别读卡器，但没有带采样身份的新无线现场");
                // Keep an existing ordinary pending observation; an unusable teacher
                // must neither erase it nor create an invalid empty reference identity.
                if (tapEvidence == null) evidence(aid, DailyLearning.Evidence.REPORTED, eventElapsed, serial, revision);
                return;
            }
            if (referenced && tapEvidence != null) cancelLearning();
            tapEvidence = source;
            if (referenced) measured = "";
            if (!measuredFeatures.isEmpty()) measured = measurementToken(measuredFeatures);
            final EvidenceIdentity baseIdentity;
            final boolean associationEligible;
            synchronized (visits) {
                EvidenceIdentity captured = visits.identity(measured,
                    source == DailyLearning.Evidence.PARSED_SUCCESS ? EvidenceIdentity.Origin.NATIVE_RESULT : null).withMeasurements(measuredFeatures);
                // A target's pending/confirmed source is never inherited by a different
                // AID merely because its delayed HCI is processed in the same contact.
                boolean explicitManual = captured.origin() == EvidenceIdentity.Origin.MANUAL && aid.equals(manualAid)
                    && manualTap == serial && manualConfirmedAt >= manualAt && manualAt >= 0;
                // Enrol a locally observed association after the same quiet/correction
                // window as other learning. The target is the real HCI card, not a guess
                // taken from the current UI. Its unknown outcome stays explicit.
                associationEligible = !strong && !referenced && !explicitManual
                    && (captured.origin() == EvidenceIdentity.Origin.EXPLORATION
                        || captured.origin() == EvidenceIdentity.Origin.MODEL || captured.origin() == EvidenceIdentity.Origin.UNATTRIBUTED)
                    && aid.equals(visits.snapshot().selectedAid())
                    && tapWasExplored && aid.equals(tapSubmittedAid) && !stalledAttemptAids.contains(aid);
                if (!strong && !referenced && !explicitManual && !associationEligible && captured.origin()==EvidenceIdentity.Origin.PASSIVE)
                    captured = captured.withOrigin(EvidenceIdentity.Origin.UNATTRIBUTED);
                baseIdentity = referenced && !explicitManual ? captured.withReaderReference(reference.referenceId())
                    : !strong && !aid.equalsIgnoreCase(visits.snapshot().selectedAid())
                        ? captured.withOrigin(EvidenceIdentity.Origin.UNATTRIBUTED)
                        : captured;
            }
            EvidenceIdentity initialIdentity = associationIdentity(baseIdentity, initialFrozen, associationEligible);
            PendingCapture pendingCapture = new PendingCapture(new LearningCapture(initialFrozen, initialIdentity, initialDetails, null,
                beforeEvent ? tapRawBudgetOmitted : 0, beforeEvent ? tapCollectionTimeline : "未收到HCI前采集时序", "尚未补查"));
            long stageStarted = Math.max(tapStarted, attemptStarted);
            // A recommendation that leaves the card untouched is not an execution.
            // Preserve a genuine PASSIVE source; actual and inherited MODEL still stay isolated.
            if (initialIdentity.origin() == EvidenceIdentity.Origin.READER_REFERENCE) {
                referenceLearning++; referenceLearningReason = "已绑定历史读卡器；无线观察等待独立到访复核，非放行确认";
            }
            long observedAt = beforeEvent ? tapFrameAt : eventElapsed;
            if (source == DailyLearning.Evidence.PARSED_FAILURE) {
                cancelLearning(); explorer.failure(); retractUnknown(aid, initialFrozen);
                correctedTarget(aid, initialIdentity.contactId());
                parsedFailures++; outcome = "原生规则明确报告失败"; rejectReaderAssociation(aid);
                dailyMessage = "原生解析报告当前卡失败，已撤回推断关联";
                if (rfActive && pendingOffAt < 0 && !selectionLocked && !nativeSessionKey.isEmpty() && aid.equals(actual)) {
                    heldFallback = new HeldFallback(serial,nativeSessionKey,eventElapsed,aid,revision,false);
                    lastChoiceKey = ""; evaluate(false); forwardChoice(simpleTap ? null : readerHelper);
                }
                save(); publish(dailyMessage); return;
            }
            if (source == DailyLearning.Evidence.PARSED_SUCCESS) {
                cancelLearning();
                calibrationTarget(aid, SelectionCalibration.FeedbackSource.TRUSTED_NATIVE_TARGET, initialIdentity.contactId(), wall);
                parsedSuccesses++; outcome = "原生规则明确报告成功（不等同外部门控反馈）"; explorer.success();
            } else { lastUnknownAid = aid; lastUnknownFrame = initialFrozen; lastUnknownTap = serial;
                lastUnknownReaderSession = nativeSessionKey; lastUnknownIdentity = initialIdentity; }
            boolean trusted = source == DailyLearning.Evidence.PARSED_SUCCESS;
            boolean directed = !trusted && initialIdentity.origin() == EvidenceIdentity.Origin.MANUAL
                && aid.equals(manualAid) && manualTap == serial && manualConfirmedAt >= manualAt && manualAt >= 0;
            if (!trusted && (serial <= correctedThrough || correction != correctionSerial)) return;
            Runnable commit = () -> {
                if (!trusted && stalledAttemptAids.contains(aid)) return;
                if (!enabled || epoch != learningEpoch.get() || (!trusted && (serial != tapSerial || revision != attemptRevision || serial <= correctedThrough || correction != correctionSerial
                    || resolvedTaps.contains(serial) && source == DailyLearning.Evidence.REPORTED
                    || evidenceResolvedStrong(serial)))) return;
                LearningCapture completed = pendingCapture.value;
                boolean keepLocation = capturedMode == modeRevision && locationAllowed();
                SmartEngine.Frame frozen = keepLocation ? completed.frame() : withoutLocation(completed.frame());
                EvidenceIdentity identity = completed.identity();
                Map<String,Map<String,String>> frozenDetails = keepLocation ? completed.rawDetails()
                    : withoutLocationDetails(completed.rawDetails());
                ContactEvidence contact = completed.contact();
                boolean contactLearning = contact != null && contact.usedForLearning();
                SmartEngine.Frame learningFrame = contactLearning ? contact.frame() : frozen;
                EvidenceIdentity learningIdentity = contactLearning ? contact.identity() : identity;
                long learningElapsed = contactLearning ? contact.frame().elapsed() : eventElapsed;
                long learningWall = contactLearning ? contact.wall() : wall;
                boolean predictedObservation = !strong && !referenced && identity.origin() == EvidenceIdentity.Origin.MODEL;
                if (!trusted) { lastUnknownFrame = learningFrame; lastUnknownIdentity = learningIdentity; }
                SmartEngine.Frame observed = frozen == null
                    ? new SmartEngine.Frame(Map.of(), Set.of(), eventElapsed, 0) : frozen.current(eventElapsed);
                if ((referenced && pendingReaderClear >= 0) || !observations.allows(aid, initialIdentity) || !observations.allows(aid, identity)
                        || !observations.allows(aid, learningIdentity)
                        || cards.stream().noneMatch(c -> c.aid().equals(aid) && c.eligible())) return;
                if (trusted || directed) confirmObservedTarget(aid, identity, wall);
                ObservationLedger.Visit history;
                synchronized (SmartCoordinator.this) {
                    // A preference callback can arrive after the system permission read.
                    // Freeze the final projection and archive it at the same mode boundary.
                    if (!enabled || epoch != learningEpoch.get()) return;
                    if (capturedMode != modeRevision || modeChangePending || !locationEnabled) {
                        completed = withoutLocation(completed);
                        frozen = withoutLocation(frozen); frozenDetails = withoutLocationDetails(frozenDetails);
                        observed = withoutLocation(observed);
                        if (!contactLearning) learningFrame = frozen;
                        if (!trusted) lastUnknownFrame = learningFrame;
                    }
                    history = observations.record(observationEpoch + ":" + serial + ":" + revision,
                        aid, observed, wall, predictedObservation, trusted, identity, frozenDetails, contact, completed.rawBudgetOmitted());
                }
                if (history == null || !history.isActive()) return;
                int refreshedPresence=0;
                if(learningFrame!=null && (contactLearning || observedAt<=eventElapsed) && TapExplorer.fresh(learningFrame,learningElapsed))
                    refreshedPresence=engine.observeAssociations(aid,learningFrame.current(learningElapsed),learningIdentity,cards,learningWall);
                associationPresenceUpdates+=refreshedPresence;
                if (predictedObservation) {
                    // Preserve the actual trajectory without increasing samples/support from our own decision.
                    previousSwipe = aid; previousTime = eventElapsed; previousTrusted = false; previousIndependent = false;
                    dailyMessage = refreshedPresence>0 ? "已更新关联的现场出现时间；确认权重不变"
                        : "已保存预测后的未确认观察；不增加训练置信度，等待独立佐证";
                    recordLearningTrace(serial, aid, source, observed, eventElapsed, 0, identity, history, completed);
                    save(); publish(dailyMessage); return;
                }
                if (learningFrame == null || !contactLearning && observedAt > eventElapsed || !TapExplorer.fresh(learningFrame, learningElapsed)) {
                    previousSwipe = ""; previousIndependent = false;
                    dailyMessage = frozenDetails.containsKey(ObservationLedger.LOCATION_RAW_KEY)
                        ? "刷卡与当时定位已保存；缺少新鲜无线/协议，未建立训练样本"
                        : "刷卡已观察，但当时缺少新鲜现场；未补用事后数据";
                    recordLearningTrace(serial, aid, source, observed, eventElapsed, 0, identity, history, completed); save(); publish(dailyMessage); return;
                }
                synchronizeDaily(learningWall);
                DailyLearning.Result learned = daily.accept(aid, learningFrame.current(learningElapsed), directed ? DailyLearning.Evidence.DIRECTED_OBSERVATION : source,
                    learningWall, learningElapsed, contactIdentity(serial), learningIdentity);
                int inserted = 0;
                for (DailyLearning.Observation sample : learned.samples()) {
                    boolean known = engine.samples.stream().anyMatch(s -> s.aid().equals(sample.aid()) && s.time() == sample.wall()
                        && s.signals().equals(sample.frame().signals()));
                    engine.learn(sample.aid(), sample.frame(), sample.wall(), !learned.trusted(), learned.directed(), sample.settled(), sample.identity());
                    if (!known) inserted++;
                }
                // A directed/trusted visit also corroborates older independent quiet observations.
                // Preserve their original times and weak provenance; never relabel them as native success.
                synchronizeDaily(learningWall);
                List<DailyLearning.Observation> reconciled = daily.reconcile(learningWall);
                for (DailyLearning.Observation sample : reconciled) {
                    boolean known = engine.samples.stream().anyMatch(s -> s.aid().equals(sample.aid()) && s.time() == sample.wall()
                        && s.signals().equals(sample.frame().signals()));
                    engine.learn(sample.aid(), sample.frame(), sample.wall(), true, false, true, sample.identity());
                    if (!known) inferredSamples++;
                }
                if (!reconciled.isEmpty()) synchronizeDaily(learningWall);
                // A quiet independent visit may establish a weak trajectory before fingerprint promotion.
                // Predicted visits break training continuity, so A -> predicted B -> C cannot invent A -> C.
                if (!referenced && learningIdentity.supportsMatureSupport() && previousIndependent
                        && observations.allows(previousSwipe, previousSwipeIdentity)
                        && !learned.samples().isEmpty() && !previousSwipe.isEmpty() && learningElapsed > previousTime)
                    engine.transition(previousSwipe, aid, learningFrame, learningWall, learningElapsed - previousTime,
                        !previousTrusted || !learned.trusted(), previousSwipeIdentity, learningIdentity);
                previousSwipe = aid; previousTime = eventElapsed; previousTrusted = learned.trusted();
                previousSwipeIdentity = learningIdentity;
                previousIndependent = !referenced && learningIdentity.supportsMatureSupport() && !learned.samples().isEmpty();
                if (learned.trusted() && !learned.samples().isEmpty()) {
                    autoSamples += inserted;
                    if (aid.equals(manualAid)) manualUntil = Math.min(manualUntil, eventElapsed + 4000);
                    long delay = engine.nextObservationDelay(aid, wall), recorded = previousTime;
                    if (delay > 0) post(() -> {
                        PowerManager power = context.getSystemService(PowerManager.class);
                        if (enabled && previousTime == recorded && power != null && power.isInteractive()) refresh(true, "");
                    }, delay);
                } else inferredSamples += inserted;
                dailyMessage = learned.reason() + (reconciled.isEmpty() ? "" : "；历史独立观察复核 " + reconciled.size() + " 条");
                recordLearningTrace(serial, aid, source, learningFrame, eventElapsed, inserted, learningIdentity, history, completed);
                save(); publish(dailyMessage);
            };
            if (!trusted && stalledAttemptAids.contains(aid)) {
                dailyMessage="本次目标已有停滞证据，交换仅记诊断，不新增学习关联"; cancelLearning(); return;
            }
            if (trusted) commit.run();
            else {
                holdLearningWindow();
                pendingLearning = commit;
                pendingLearningCapture = pendingCapture;
                cancelCausalLearningTask();
                causalCaptureStartAt = eventElapsed + CAUSAL_DELIVERY_WINDOW_MS;
                causalCaptureDeadline = eventElapsed + ContactEvidence.MAX_READ_MS;
                pendingCaptureRefresh = () -> {
                    if (pendingLearning != commit) return;
                    if (!enabled || epoch != learningEpoch.get() || serial != tapSerial
                            || revision != attemptRevision || serial <= correctedThrough || correction != correctionSerial
                            || (referenced && pendingReaderClear >= 0) || !observations.allows(aid, pendingCapture.value.identity())
                            || cards.stream().noneMatch(c -> c.aid().equals(aid) && c.eligible())) return;
                    long reliableThrough = contactEndedAt >= eventElapsed ? contactEndedAt : contactPresenceAt;
                    long through = Math.min(eventElapsed + ContactEvidence.MAX_AFTER_HCI_MS, reliableThrough);
                    LearningCapture refreshed = captureLearningEvidence(stageStarted, eventElapsed, through, wall,
                        pendingCapture.value, baseIdentity, associationEligible, referenced);
                    if (capturedMode != modeRevision || !locationAllowed()) refreshed = withoutLocation(refreshed);
                    // The read may reenter lifecycle/user callbacks. Never attach its
                    // result to a later attempt or a cancelled acquisition.
                    if (pendingLearning == commit && enabled && epoch == learningEpoch.get() && serial == tapSerial
                            && revision == attemptRevision && serial > correctedThrough && correction == correctionSerial
                            && (!referenced || pendingReaderClear < 0) && observations.allows(aid, refreshed.identity()))
                        pendingCapture.value = refreshed;
                };
                causalLearningTask = post(() -> {
                    causalLearningTask = null; refreshPendingCapture();
                }, Math.max(0, eventElapsed + CAUSAL_DELIVERY_WINDOW_MS - SystemClock.elapsedRealtime()));
                causalDeadlineTask = post(() -> {
                    causalDeadlineTask = null; refreshPendingCapture();
                    // A notification processed just after this read may still own
                    // a receipt at/before the delivery cutoff. Keep only the bounded
                    // read permission through its processing grace; never rescan.
                }, Math.max(0, eventElapsed + ContactEvidence.MAX_DELIVERY_MS - SystemClock.elapsedRealtime()));
                dailyMessage = "未知交换等待移开后的安静窗口；再次靠近会合并，非成功确认";
                scheduleLearning(); publish(dailyMessage);
            }
        }, 0);
    }
    private static EvidenceIdentity associationIdentity(EvidenceIdentity source, SmartEngine.Frame scene, boolean eligible) {
        return eligible && ContinuationLearning.measured(scene, source)
            ? source.withOrigin(EvidenceIdentity.Origin.ASSOCIATION) : source;
    }
    /** Resolve only measurements already taken by this HCI. The provider retains actual delivery clocks;
     * its projection replaces the radio snapshot, so an authoritative empty scan is never unioned away.
     * No source, contact, visit, selection episode or reader feature is read from current mutable state.
     */
    private LearningCapture captureLearningEvidence(long from, long hci, long through, long wall, LearningCapture original,
                                                     EvidenceIdentity source, boolean associationEligible, boolean referenced) {
        if (through <= hci || from > hci || nativeSessionKey.isEmpty()) {
            LearningCapture before = captureCausalEvidence(hci, original, source, associationEligible, referenced, null);
            return captureStatus(before, "无HCI后可靠在场时刻，仅补查HCI前测量");
        }
        long now = SystemClock.elapsedRealtime();
        if (hci < 0 || now < hci || now - hci > ContactEvidence.MAX_READ_MS) return captureStatus(original, "已超过有界补查时限");
        Bundle query = new Bundle(); query.putLong("from", from); query.putLong("hci", hci); query.putLong("through", through);
        try {
            Bundle data = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "contactWindow", null, query);
            long finished = SystemClock.elapsedRealtime();
            if (data == null || !data.getBoolean("collectorConnected") || !data.getBoolean("contactProjection")
                    || finished - hci > ContactEvidence.MAX_READ_MS
                    || data.getLong("contactFrom", -1) != from || data.getLong("contactHci", -1) != hci
                    || data.getLong("contactThrough", -1) != through || data.getLong("contactReadAt", -1) < through
                    || data.getLong("contactReadAt", -1) > finished || data.getLong("contactReadAt", -1) - hci > ContactEvidence.MAX_READ_MS
                    || data.getLong("at", -1) < 0 || data.getLong("receivedAt", -1) < data.getLong("at", -1)
                    || data.getLong("receivedAt", -1) > data.getLong("contactReadAt", -1)
                    || data.getString("collectorSession", "").isBlank()) return captureStatus(original, "感应期投影不可用或时序凭据不符");
            LearningCapture before = captureCausalEvidence(hci, original, source, associationEligible, referenced,
                data.getBundle("preHci") == null ? new Bundle() : data.getBundle("preHci"));
            ContactEvidence contact = captureContactEvidence(data, from, hci, through, wall, source,
                associationEligible && !referenced && !ContinuationLearning.measured(before.frame(), before.identity()));
            String outcome = contact == null ? "窗口内无合格的新测量" : contact.usedForLearning() ? "感应期补充用于一次弱学习" : "感应期补充仅存档";
            long requestedAt = data.getLong("wifiRequestedAt", -1);
            long earliest = data.getLong("wifiRawTimestampMin", -1);
            if (contact == null && requestedAt >= from && requestedAt <= through
                    && data.getInt("wifiScanUsable", 0) > 0 && earliest > through
                    && earliest <= data.getLong("wifiReadCompletedAt", -1)
                    && data.getLong("wifiReadCompletedAt") <= finished) {
                outcome += "；补查这批 Wi-Fi 最早测于在场截止后 " + (earliest - through) + "ms";
            }
            return new LearningCapture(before.frame(), before.identity(), before.rawDetails(), contact, before.rawBudgetOmitted(),
                "HCI快照{" + original.hciTimeline() + "} 补查{" + collectionTimeline(data) + "}",
                "阶段 " + elapsedClock(from) + " / HCI " + elapsedClock(hci) + " / 可靠截止 " + elapsedClock(through) + "：" + outcome,
                original.hciTimeline());
        } catch (Exception unavailable) { return captureStatus(original, "感应期补查未完成，保留原HCI证据"); }
    }
    private static LearningCapture captureStatus(LearningCapture capture, String status) {
        return new LearningCapture(capture.frame(), capture.identity(), capture.rawDetails(), capture.contact(), capture.rawBudgetOmitted(),
            capture.collectionTimeline(), status, capture.hciTimeline());
    }
    private ContactEvidence captureContactEvidence(Bundle data, long from, long hci, long through, long wall,
                                                    EvidenceIdentity source, boolean associationEligible) throws Exception {
        Bundle signals = data.getBundle("signals"), times = data.getBundle("signalTimes");
        Bundle ids = data.getBundle("signalMeasurements"), receipts = data.getBundle("signalReceivedTimes");
        if (signals == null || times == null || ids == null || receipts == null || signals.size() > 128) return null;
        Bundle selected = new Bundle(); Map<String,Long> actualReceipts = new HashMap<>();
        for (String key : signals.keySet()) {
            if (!validRadioKey(key) || !(key.startsWith("w:") || key.startsWith("b:") || key.startsWith("t:") || key.startsWith("c:"))
                    || source.origin() == EvidenceIdentity.Origin.READER_REFERENCE && !(key.startsWith("w:") || key.startsWith("b:"))
                    || !(times.get(key) instanceof Long sampled) || sampled <= hci || sampled > through
                    || !(ids.get(key) instanceof String measurement) || measurement.isBlank() || measurement.length() > 256
                    || !(receipts.get(key) instanceof Long received) || received < sampled || received > data.getLong("contactReadAt")
                    || received > hci + ContactEvidence.MAX_DELIVERY_MS
                    || !(signals.get(key) instanceof Integer level)) continue;
            selected.putInt(key, level); actualReceipts.put(radioKey(key), received);
        }
        if (selected.isEmpty()) return null;
        Bundle packet = data.deepCopy(); packet.putBundle("signals", selected);
        packet.putBundle("wifiAliases", new Bundle()); packet.putBundle("bleAliases", new Bundle());
        packet.putBundle("completeScans", new Bundle()); packet.remove("location"); packet.remove("locationReceivedAt");
        packet.putLong("causalReadAt", data.getLong("contactReadAt"));
        CapturedFrame captured = capturePacket(packet, Set.of(), through, true);
        if (captured.frame().signals().isEmpty()) return null;
        Calendar contactClock = Calendar.getInstance(); contactClock.setTimeInMillis(wall + through - hci);
        SmartEngine.Frame contactFrame = new SmartEngine.Frame(captured.frame().signals(), Set.of(), through,
            contactClock.get(Calendar.HOUR_OF_DAY), captured.frame().observed());
        actualReceipts.keySet().retainAll(contactFrame.signals().keySet());
        EvidenceIdentity identity = new EvidenceIdentity(source.contactId(), source.visitId(), captured.measurement(),
            source.selectionEpisodeId(), source.origin(), captured.measurements(), source.referenceId());
        boolean use = associationEligible && source.origin() != EvidenceIdentity.Origin.MODEL && ContinuationLearning.measured(contactFrame, identity);
        if (use) identity = identity.withOrigin(EvidenceIdentity.Origin.ASSOCIATION);
        Map<String,Map<String,String>> details = new HashMap<>();
        captured.rawDetails().forEach((key, value) -> {
            Map<String,String> row = new HashMap<>(value); row.remove("hciElapsed"); row.remove("brokerReceivedElapsed");
            details.put(key, Map.copyOf(row));
        });
        return new ContactEvidence(from, hci, wall + through - hci, data.getString("collectorSession"), data.getLong("contactReadAt"),
            actualReceipts, contactFrame, identity, details, use, captured.rawBudgetOmitted());
    }
    private LearningCapture captureCausalEvidence(long cutoff, LearningCapture original, EvidenceIdentity source,
                                                 boolean associationEligible, boolean referenced, Bundle supplied) {
        long now = SystemClock.elapsedRealtime();
        if (cutoff < 0 || cutoff > now || now - cutoff > ContactEvidence.MAX_READ_MS) return original;
        Bundle query = new Bundle(); query.putLong("cutoff", cutoff);
        try {
            Bundle data = supplied == null ? context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "causalBefore", null, query) : supplied;
            long readFinishedAt = SystemClock.elapsedRealtime();
            if (data == null || !data.getBoolean("collectorConnected") || !data.getBoolean("causalProjection")
                    || readFinishedAt - cutoff > ContactEvidence.MAX_READ_MS
                    || data.getLong("causalCutoff", -1) != cutoff || data.getLong("causalReadAt", -1) < cutoff
                    || data.getLong("causalReadAt", -1) > readFinishedAt || data.getLong("receivedAt", -1) < 0
                    || data.getLong("receivedAt", -1) > readFinishedAt || data.getLong("at", -1) < 0
                    || data.getLong("at", -1) > readFinishedAt || cutoff - data.getLong("at", -1) > 120000) return original;
            CapturedFrame captured = capturePacket(data, Set.of(), cutoff, true);
            Map<String,Integer> values = new HashMap<>(captured.frame().signals());
            Map<String,Long> times = new HashMap<>(captured.frame().observed());
            Map<String,String> measurements = new HashMap<>(captured.measurements());
            Map<String,Map<String,String>> details = new HashMap<>(captured.rawDetails());
            // Late measurement delivery can enrich the original scene, but the
            // collector's later live status is not the status at the original HCI.
            details.remove(RadioAcquisition.RAW_KEY);
            if (original.rawDetails().containsKey(RadioAcquisition.RAW_KEY))
                details.put(RadioAcquisition.RAW_KEY, original.rawDetails().get(RadioAcquisition.RAW_KEY));
            // Reader evidence belongs to the original HCI stage, never to the later live reader.
            if (!referenced) original.frame().signals().forEach((key,value) -> {
                if (!key.startsWith("r:")) return;
                values.put(key, value); times.put(key, original.frame().observed().get(key));
                measurements.put(key, original.identity().featureMeasurements().getOrDefault(key, ""));
                if (original.rawDetails().containsKey(key)) details.put(key, original.rawDetails().get(key));
            });
            SmartEngine.Frame scene = new SmartEngine.Frame(values, locationAllowed() ? original.frame().near() : Set.of(), cutoff,
                original.frame().hour(), times, captured.frame().completeScans()).current(cutoff);
            if (referenced) scene = referenceWirelessFrame(scene, measurements, cutoff);
            measurements.keySet().retainAll(scene.signals().keySet());
            String measurement = measurements.values().stream().allMatch(String::isEmpty) ? "" : measurementToken(measurements);
            EvidenceIdentity identity = new EvidenceIdentity(source.contactId(), source.visitId(), measurement,
                source.selectionEpisodeId(), source.origin(), measurements, source.referenceId());
            // A reference with no real measured wireless scene cannot gain an empty acquisition identity.
            if (referenced && measurements.values().stream().allMatch(String::isEmpty)) return original;
            return new LearningCapture(scene, associationIdentity(identity, scene, associationEligible), detailsFor(details, scene), null,
                captured.rawBudgetOmitted(), "HCI快照{" + original.hciTimeline() + "} 因果补查{" + captured.collectionTimeline() + "}",
                original.contactStatus(), original.hciTimeline());
        } catch (Exception ignored) { return original; }
    }
    private static SmartEngine.Frame referenceWirelessFrame(SmartEngine.Frame available, Map<String,String> measurements, long cutoff) {
        Map<String,Integer> radios = new HashMap<>(); Map<String,Long> observed = new HashMap<>();
        for (var entry : available.signals().entrySet()) {
            String key = entry.getKey(); long at = available.observed().getOrDefault(key, -1L);
            if (!(key.startsWith("w:") || key.startsWith("b:")) || measurements.getOrDefault(key, "").isEmpty()
                    || at < 0 || at > cutoff) continue;
            radios.put(key, entry.getValue()); observed.put(key, at);
        }
        return new SmartEngine.Frame(radios, Set.of(), available.elapsed(), available.hour(), observed);
    }
    private static SmartEngine.Frame atObservation(SmartEngine.Frame frame, long elapsed) {
        // Persist wall/elapsed as one observation-time pair; retain every radio's
        // original sampling time, including samples newer than their packet header.
        Map<String,Long> observed = frame.observed();
        for (String key : frame.signals().keySet()) {
            if (observed.containsKey(key)) continue;
            if (observed == frame.observed()) observed = new HashMap<>(observed);
            observed.put(key, frame.elapsed());
        }
        if (elapsed == frame.elapsed() && observed == frame.observed()) return frame;
        return new SmartEngine.Frame(frame.signals(), frame.near(), elapsed, frame.hour(), observed, frame.completeScans());
    }
    private void confirmObservedTarget(String aid, EvidenceIdentity feedback, long wall) {
        List<DailyLearning.Observation> originals = observations.confirmTarget(aid, feedback, wall);
        for (DailyLearning.Observation original : originals) {
            DailyLearning.Observation confirmed = new DailyLearning.Observation(original.aid(),
                MemoryPolicy.remapFrame(original.frame(), radioAliases), original.wall(), original.settled(),
                MemoryPolicy.remapIdentity(original.identity(), original.frame(), radioAliases));
            boolean known = engine.samples.stream().anyMatch(sample -> sample.aid().equals(aid) && sample.time() == confirmed.wall()
                && sample.signals().equals(confirmed.frame().signals()) && sample.identity().origin() == confirmed.identity().origin());
            boolean nativeTarget = confirmed.identity().origin() == EvidenceIdentity.Origin.NATIVE_RESULT;
            engine.learn(aid, confirmed.frame(), confirmed.wall(), !nativeTarget, !nativeTarget, true, confirmed.identity());
            if (!known) { if (nativeTarget) autoSamples++; else inferredSamples++; }
        }
        // The current delivery may have no fresh scene and return before daily.accept().
        // Already frozen observations still received a real label and must leave pending now.
        if (!originals.isEmpty()) synchronizeDaily(wall);
    }
    private boolean evidenceResolvedStrong(long serial) { return strongTaps.contains(serial); }
    private void recordLearningTrace(long serial, String aid, DailyLearning.Evidence source, SmartEngine.Frame frozen, long at, int inserted,
                                     EvidenceIdentity identity, ObservationLedger.Visit history, LearningCapture capture) {
        if (serial <= diagnosticTapFloor) return;
        long entities = frozen.signals().keySet().stream().filter(key -> !key.startsWith("s:")).count();
        ContactEvidence contact = history.contactEvidence();
        int rawSaved = history.rawDetails().size() + (contact == null ? 0 : contact.rawDetails().size());
        long originalEntities = history.frame().signals().keySet().stream().filter(key -> !key.startsWith("s:")).count();
        learningTrace.addLast(at / 1000 + "s #" + serial + " " + cardName(aid) + " · " + source
            + " · 归档现场特征 " + frozen.signals().size()
            + "（Wi-Fi " + frozen.signals().keySet().stream().filter(k -> k.startsWith("w:")).count()
            + " / BLE " + frozen.signals().keySet().stream().filter(k -> k.startsWith("b:")).count()
            + " / 基站 " + frozen.signals().keySet().stream().filter(k -> k.startsWith("t:")).count()
            + " / 协议 " + frozen.signals().keySet().stream().filter(k -> k.startsWith("r:")).count() + "）"
            + " · 带身份强无线 " + frozen.signals().entrySet().stream().filter(e ->
                (e.getKey().startsWith("w:") || e.getKey().startsWith("b:")) && e.getValue() >= -75
                    && !identity.measurementFor(e.getKey()).isEmpty()).count()
            + " · 实体特征 " + entities + " / 派生SSID " + (frozen.signals().size() - entities)
            + " · HCI前 " + originalEntities + " / 感应期新增 " + (contact == null ? 0 : contact.frame().signals().size())
            + " · " + wifiSampleAge(history.frame())
            + " · " + RadioClueSummary.wifi(history.frame(), history.rawDetails())
            + " · 原始详情 " + rawSaved + " / 单条容量省略 " + (history.rawBudgetOmitted() + (contact == null ? 0 : contact.rawBudgetOmitted()))
            + " / 历史容量省略 " + history.rawHistoryOmitted()
            + " · " + capture.contactStatus() + " · 采集时序（累计最近值，非本阶段独占）" + capture.collectionTimeline()
            + " · 来源 " + identity.origin() + " · 新增 " + inserted + " · " + dailyMessage);
        while (learningTrace.size() > 32) learningTrace.removeFirst();
    }
    /** UI requests run on a Binder caller, while all model reads/mutations stay on its owner. */
    private Bundle onLearningWorker(java.util.concurrent.Callable<Bundle> action) {
        Handler owner = worker;
        if (owner == null || closed) return WalletRuntime.error("NOT_READY", "学习服务尚未就绪");
        if (Looper.myLooper() == owner.getLooper()) {
            try { return action.call(); }
            catch (Exception error) { return WalletRuntime.error("UNAVAILABLE", "暂时无法读取学习记录"); }
        }
        var result = new java.util.concurrent.CompletableFuture<Bundle>();
        Runnable pending = post(() -> {
            if (result.isCancelled()) return;
            try { result.complete(action.call()); }
            catch (Exception error) { result.complete(WalletRuntime.error("UNAVAILABLE", "学习记录处理未完成")); }
        }, 0);
        if (pending == null) return WalletRuntime.error("NOT_READY", "学习服务已退出，请重新连接");
        try { return result.get(4, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); result.cancel(false); owner.removeCallbacks(pending);
            return WalletRuntime.error("INTERRUPTED", "学习请求已中断，请重新读取状态");
        } catch (java.util.concurrent.TimeoutException timeout) {
            result.cancel(false); owner.removeCallbacks(pending);
            return WalletRuntime.error("TIMEOUT", "学习服务仍在处理，请稍后重读状态");
        } catch (java.util.concurrent.ExecutionException unavailable) {
            return WalletRuntime.error("UNAVAILABLE", "暂时无法读取学习记录");
        }
    }
    private void refreshProtocolHistory() {
        Bundle fresh = broker("peek", false);
        if (fresh.containsKey("brokerError")) { suspendReaderReferenceAuthority(); return; }
        continueReaderClear(fresh, false);
        long previousGeneration = status.getLong("readerLearningGeneration", -1);
        long previousRevision = status.getLong("readerLearningRevision", -1);
        boolean previouslyKnown = status.containsKey("readerLearningRows");
        Bundle next = new Bundle(status);
        if (acceptProtocolGeneration(fresh) && fresh.containsKey("readerLearningRows"))
            next.putParcelableArrayList("readerLearningRows", fresh.getParcelableArrayList("readerLearningRows"));
        else next.remove("readerLearningRows");
        for (String key : List.of("readerLearningRevision", "readerLearningGeneration")) {
            next.remove(key);
            if (fresh.get(key) instanceof Long value) next.putLong(key, value);
        }
        next.remove("readerMemorySchema");
        if (fresh.get("readerMemorySchema") instanceof Integer schema) next.putInt("readerMemorySchema", schema);
        status = next;
        reconcileProtocolWithdrawals(fresh);
        if (previousGeneration != next.getLong("readerLearningGeneration", -1)
                || previousRevision != next.getLong("readerLearningRevision", -1)
                || previouslyKnown != next.containsKey("readerLearningRows"))
            publish(status.getString("message", "学习记录已同步"));
    }
    private record ReaderReference(String aid, String contact) {}
    private record ReaderAuthorityLease(Map<String,Set<String>> references, String publisher, long started,
                                        long generation, long revision) {}
    private record ReaderAuthoritySnapshot(String publisher, long started, long generation, long revision, List<Bundle> rows) {}
    private ReaderAuthorityLease readerAuthorityLease(Set<String> relevant) {
        Map<String,Set<String>> references = new TreeMap<>();
        for (String aid : relevant) if (engine.hasReaderReferenceEvidence(aid, wallClock.getAsLong()))
            references.put(aid, readerReferenceAuthority.getOrDefault(aid, Set.of()));
        return references.isEmpty() ? null : new ReaderAuthorityLease(Map.copyOf(references), readerReferencePublisher,
            readerReferencePublisherStarted, readerReferenceGeneration, readerReferenceRevision);
    }
    private ReaderAuthoritySnapshot readerAuthoritySnapshot(Bundle snapshot) {
        if (!acceptProtocolGeneration(snapshot)
                || !(snapshot.get("readerMemorySchema") instanceof Integer schema) || schema != ReaderRuntime.MEMORY_SCHEMA
                || !(snapshot.get("readerLearningEpoch") instanceof String publisher) || publisher.isEmpty() || publisher.length() > 80
                || !(snapshot.get("readerLearningStarted") instanceof Long started) || started < 0 || started > SystemClock.elapsedRealtimeNanos()
                || !(snapshot.get("readerLearningGeneration") instanceof Long generation) || generation < 0
                || !(snapshot.get("readerLearningRevision") instanceof Long revision) || revision < 0
                || !(snapshot.get("readerLearningRows") instanceof ArrayList<?> rows) || rows.size() > ReaderLearningHistory.MAX_ROWS) return null;
        List<Bundle> accepted = new ArrayList<>(); Set<String> ids = new HashSet<>();
        for (Object row : rows) {
            if (!(row instanceof Bundle data) || !LearningProtocolBrowser.validRow(data)
                    || data.getLong("revision") > revision || !ids.add(data.getString("id"))) return null;
            accepted.add(data);
        }
        return new ReaderAuthoritySnapshot(publisher, started, generation, revision, List.copyOf(accepted));
    }
    /** Re-read the publisher after service binding and immediately before hardware.
     * A changed authority cancels this old action; a new decision can use the
     * remaining independent evidence through the normal local admission path. */
    private boolean readerAuthorityCurrent(ReaderAuthorityLease lease) {
        if (lease == null) return true;
        Bundle fresh = broker("peek", false);
        ReaderAuthoritySnapshot authority = readerAuthoritySnapshot(fresh);
        boolean current = authority != null && lease.publisher().equals(authority.publisher())
            && lease.started() == authority.started() && lease.generation() == authority.generation()
            && lease.revision() == authority.revision();
        if (current) for (var entry : lease.references().entrySet()) {
            Set<String> allowed = new HashSet<>();
            for (Bundle row : authority.rows()) if (entry.getKey().equals(row.getString("aid"))
                    && "active".equals(LearningProtocolBrowser.status(row, cards))
                    && row.getLong("lastSeen") <= wallClock.getAsLong()) allowed.add(row.getString("contact"));
            if (entry.getValue().isEmpty() || !entry.getValue().equals(allowed)) { current = false; break; }
        }
        // Admission runs on the controller executor. Keep this path read-only;
        // model retirement and persistence belong to the learning worker.
        if (!current) post(() -> reconcileProtocolWithdrawals(fresh), 0);
        return current;
    }
    private static void addReference(Set<ReaderReference> references, String aid, EvidenceIdentity identity) {
        if (identity != null && identity.origin() == EvidenceIdentity.Origin.READER_REFERENCE && !identity.referenceId().isEmpty())
            references.add(new ReaderReference(aid, identity.referenceId()));
    }
    /** Runtime authority is separate from durable learning. Unavailable native
     * history suspends derived decisions without deleting any saved acquisition. */
    private void applyReaderReferenceAuthority(Map<String,Set<String>> allowed) {
        applyReaderReferenceAuthority(allowed, true);
    }
    private void suspendReaderReferenceAuthority() { applyReaderReferenceAuthority(Map.of(), false); }
    private void applyReaderReferenceAuthority(Map<String,Set<String>> allowed, boolean known) {
        Map<String,Set<String>> frozen = new TreeMap<>();
        allowed.forEach((aid, contacts) -> frozen.put(aid, Set.copyOf(contacts)));
        Map<String,Set<String>> next = Map.copyOf(frozen);
        engine.setReaderReferenceAuthority(next);
        if (known) { observations.clearReferencePermissions(); daily.clearReferencePermissions(); }
        else { observations.suspendReferencePermissions(); daily.suspendReferencePermissions(); }
        next.forEach((aid, contacts) -> contacts.forEach(contact -> {
            observations.allowReference(aid, contact); daily.allowReference(aid, contact);
        }));
        if (readerReferenceAuthority.equals(next)) return;
        readerReferenceAuthority = next;
        discardRevokedPrevious(); cancelCandidateRetry(); lastChoiceKey = ""; decisionRevision++;
        decisionCardRevision = -1;
        decision = new SmartEngine.Decision(actual, false, "协议引用授权已变化，等待当前证据重算", List.of());
    }
    /** Reapply durable native withdrawals after a lost action reply or wallet restart. */
    private boolean reconcileProtocolWithdrawals(Bundle snapshot) {
        ReaderAuthoritySnapshot authority = readerAuthoritySnapshot(snapshot);
        if (authority == null) {
            suspendReaderReferenceAuthority(); return true;
        }
        long generation = authority.generation(), revision = authority.revision();
        boolean samePublisher = readerReferencePublisher.equals(authority.publisher())
            && readerReferencePublisherStarted == authority.started();
        // A delayed old authority reply cannot restore a parent removed by a
        // newer complete snapshot, even after an intervening unavailable reply.
        if (generation < readerReferenceGeneration || samePublisher && generation == readerReferenceGeneration && revision < readerReferenceRevision
                || !samePublisher && readerReferencePublisherStarted >= 0 && authority.started() <= readerReferencePublisherStarted)
            return true;
        List<Bundle> rows = authority.rows();
        // Absence proves retirement only in a complete, valid authority snapshot.
        // An interrupted/malformed reply must never retire otherwise valid learning.
        readerReferencePublisher = authority.publisher(); readerReferencePublisherStarted = authority.started();
        readerReferenceGeneration = generation; readerReferenceRevision = revision;
        Set<ReaderReference> live = new HashSet<>(), represented = new HashSet<>();
        Map<String,Set<String>> allowed = new TreeMap<>();
        for (Bundle row : rows) {
            ReaderReference reference = new ReaderReference(row.getString("aid"), row.getString("contact"));
            boolean teacher = row.getBoolean("settled")
                && Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT").contains(row.getString("source"));
            if (teacher) represented.add(reference);
            if (!"active".equals(row.getString("status"))) continue;
            // An unconfirmed row in observedProfiles can share the teacher's
            // contact, but cannot stand in for a retired profiles parent.
            if (!teacher) continue;
            live.add(reference);
            // A trial or passive unconfirmed row is not an independent teacher.
            if ("active".equals(LearningProtocolBrowser.status(row, cards))
                    && row.getLong("lastSeen") <= wallClock.getAsLong())
                allowed.computeIfAbsent(reference.aid(), ignored -> new HashSet<>()).add(reference.contact());
        }
        applyReaderReferenceAuthority(allowed);
        Set<ReaderReference> dependent = new LinkedHashSet<>();
        for (SmartEngine.Sample sample : LearningBrowserModel.allSamples(browserState())) addReference(dependent, sample.aid(), sample.identity());
        for (DailyLearning.Observation observation : daily.tentative) addReference(dependent, observation.aid(), observation.identity());
        for (ObservationLedger.Visit visit : observations.visits) if (visit.isActive()) addReference(dependent, visit.aid(), visit.evidenceIdentity());
        dependent.removeAll(represented);
        Set<String> applied = new HashSet<>();
        boolean retired = false;
        if (!dependent.isEmpty()) captureLearningSamples();
        for (ReaderReference missing : dependent) {
            engine.revokeReference(missing.aid(), missing.contact()); daily.revokeReference(missing.aid(), missing.contact());
            observations.quarantineReference(missing.aid(), missing.contact(), wallClock.getAsLong());
            calibration.revoke(missing.contact(), wallClock.getAsLong()); retired = true;
        }
        for (Bundle row : rows) {
            if (!("withdrawn".equals(row.getString("status")) || "quarantined".equals(row.getString("status")))) continue;
            String aid = row.getString("aid", ""), contact = row.getString("contact", "");
            if (live.contains(new ReaderReference(aid, contact))) continue;
            String stamp = snapshot.getLong("readerLearningGeneration", -1) + ":" + row.getString("id", "") + ":" + row.getLong("revision");
            if (reconciledProtocolWithdrawals.contains(stamp)) continue;
            captureLearningSamples();
            engine.revokeReference(aid, contact); daily.revokeReference(aid, contact);
            observations.revokeReference(aid, contact, wallClock.getAsLong());
            calibration.revoke(contact, wallClock.getAsLong());
            discardRevokedPrevious(); applied.add(stamp);
        }
        if (applied.isEmpty() && !retired && !referenceReconciliationDirty) return true;
        if (!applied.isEmpty() || retired) {
            synchronizeDaily(wallClock.getAsLong());
            discardRevokedPrevious();
            cancelCandidateRetry(); lastChoiceKey = ""; decisionRevision++;
            // This cache records applied in-memory state. Disk failure is retried
            // below without cancelling a newly prepared independent choice again.
            if (reconciledProtocolWithdrawals.size() + applied.size() > 480) reconciledProtocolWithdrawals.clear();
            reconciledProtocolWithdrawals.addAll(applied);
        }
        referenceReconciliationDirty = true;
        if (!save()) return false;
        referenceReconciliationDirty = false;
        return true;
    }
    private boolean acceptProtocolGeneration(Bundle snapshot) {
        return pendingReaderClear < 0 && (minimumReaderGeneration < 0
            || snapshot.getLong("readerLearningGeneration", -1) >= minimumReaderGeneration);
    }
    private void discardRevokedPrevious() {
        if (!previousSwipe.isEmpty() && !observations.allows(previousSwipe, previousSwipeIdentity)) {
            previousSwipe = ""; previousTime = 0; previousTrusted = previousIndependent = false;
            previousSwipeIdentity = EvidenceIdentity.unknown();
        }
    }
    private ArrayList<Bundle> rawProtocolHistory() {
        if (!acceptProtocolGeneration(status)) return new ArrayList<>();
        ArrayList<Bundle> rows = status.getParcelableArrayList("readerLearningRows");
        return rows == null ? new ArrayList<>() : new ArrayList<>(rows);
    }
    private Bundle protocolRecord(String id) {
        for (Bundle raw : rawProtocolHistory()) {
            String key = raw.getString("id", "");
            if (id.equals(key) || id.equals("protocol:" + key)) return new Bundle(raw);
        }
        return null;
    }
    private Map<String,Bundle> indexedProtocols() {
        Map<String,Bundle> byContact = new HashMap<>();
        for (Bundle raw : rawProtocolHistory()) {
            if (!LearningProtocolBrowser.validRow(raw)) continue;
            String key = raw.getString("aid") + ":" + raw.getString("contact");
            indexProtocol(byContact, key, raw);
        }
        return byContact;
    }
    private static void indexProtocol(Map<String,Bundle> byContact, String key, Bundle raw) {
        Bundle best = byContact.get(key);
        if (best == null || raw.getLong("revision") > best.getLong("revision")) byContact.put(key, raw);
    }
    private Bundle relatedProtocol(Bundle row, Map<String,Bundle> byContact) {
        String id = row.getString("id", "");
        if (!id.startsWith("observation:")) return null;
        ObservationLedger.Visit visit = observations.find(id.substring("observation:".length()));
        if (visit == null) return null;
        return byContact.get(visit.aid() + ":" + visit.identity().contactId());
    }
    private Bundle attachProtocol(Bundle row, boolean includeClue) {
        return attachProtocol(row, includeClue, indexedProtocols());
    }
    private Bundle attachProtocol(Bundle row, boolean includeClue, Map<String,Bundle> byContact) {
        if (!row.getString("id", "").startsWith("observation:")) return row;
        row.putString("radioSummary", row.getString("summary", ""));
        if (status.containsKey("readerLearningRows")
                && status.get("readerLearningGeneration") instanceof Long generation && generation >= 0
                && status.get("readerLearningRevision") instanceof Long revision && revision >= 0) {
            row.putLong("protocolHistoryGeneration", generation); row.putLong("protocolHistoryRevision", revision);
        }
        Bundle raw = relatedProtocol(row, byContact);
        if (raw == null) return row;
        row.putString("protocolRefId", raw.getString("id")); row.putLong("protocolRefRevision", raw.getLong("revision"));
        String summary = row.getString("summary", "");
        String protocolSummary = switch (LearningProtocolBrowser.status(raw, cards)) {
            case "active" -> "已保存协议关联";
            case "trial" -> "协议可试用关联";
            case "conflict" -> "协议关联待复核";
            case "revoked" -> "协议关联已撤销";
            case "expired" -> "协议试用已过期";
            default -> "协议观察待佐证";
        };
        row.putString("protocolSummary", protocolSummary);
        row.putString("summary", summary.equals("未保存可展示的现场线索") ? protocolSummary : summary + " · " + protocolSummary);
        if (includeClue) {
            ArrayList<Bundle> clues = row.getParcelableArrayList("clues");
            clues = clues == null ? new ArrayList<>() : new ArrayList<>(clues);
            clues.removeIf(clue -> "reader".equals(clue.getString("kind")));
            Bundle clue = new Bundle(); clue.putString("id", "reader"); clue.putString("kind", "reader");
            clue.putString("title", "读卡器"); clue.putString("summary", protocolSummary);
            clue.putInt("count", raw.getInt("eventCount"));
            clue.putInt("eventCount", raw.getInt("eventCount"));
            clue.putString("recordId", raw.getString("id").startsWith("protocol:") ? raw.getString("id") : "protocol:" + raw.getString("id"));
            clues.add(clue); row.putParcelableArrayList("clues", clues);
        }
        return row;
    }
    private ArrayList<Bundle> browserGroup(String kind) {
        ArrayList<Bundle> rows = "protocol".equals(kind) ? new ArrayList<>()
            : kind.equals("radio") ? LearningBrowserModel.historyRows(browserState())
                : LearningBrowserModel.groupRows(browserState(), kind);
        if ("protocol".equals(kind) || "pending".equals(kind)) for (Bundle raw : rawProtocolHistory()) {
            Bundle row = LearningProtocolBrowser.metadata(raw, cards);
            String state = row.getString("status", "");
            if (!row.isEmpty() && ("protocol".equals(kind) || LearningBrowserModel.needsReview(state))) rows.add(row);
        }
        Map<String,Bundle> byContact = indexedProtocols();
        rows.forEach(row -> attachProtocol(row, false, byContact));
        rows.sort(Comparator.comparingLong((Bundle row) -> row.getLong("wall")).reversed()
            .thenComparing(row -> row.getString("id", "")));
        return rows;
    }
    Bundle learningRead(Bundle request) {
        Object type = request.get("kind"), value = request.get("id");
        if (!(type instanceof String kind) || !(value instanceof String id) || id.isBlank() || id.length() > 180
                || !Set.of("record", "group").contains(kind)) return WalletRuntime.error("INVALID", "学习记录请求无效");
        Bundle base = onLearningWorker(() -> {
            if (!matchesLearningGeneration(request)) return WalletRuntime.error("STALE", "学习档案已变化，请重新读取记录");
            refreshProtocolHistory();
            if (kind.equals("group")) {
                if (!Set.of("radio", "protocol", "pending").contains(id)) return WalletRuntime.error("INVALID", "未知的学习分类");
                Bundle response = WalletRuntime.error("OK", "");
                ArrayList<Bundle> rows = browserGroup(id);
                response.putParcelableArrayList("rows", rows); response.putInt("total", rows.size());
                response.putInt("activeCount", id.equals("pending") ? rows.size() : (int) rows.stream().filter(row -> row.getBoolean("participates")).count());
                response.putLong("learningGeneration", learningDataGeneration); return response;
            }
            Bundle response = WalletRuntime.error("OK", "");
            if (id.startsWith("protocol:")) {
                Bundle raw = protocolRecord(id);
                if (raw == null) return WalletRuntime.error("NOT_FOUND", "这条协议记录已清空或不在保留范围内");
                response.putBundle("raw", raw); response.putLong("learningGeneration", learningDataGeneration); return response;
            }
            Bundle row = LearningBrowserModel.record(browserState(), id);
            if (row == null) return WalletRuntime.error("NOT_FOUND", "这条学习记录已清空或不在保留范围内");
            attachProtocol(row, true);
            response.putBundle("row", row);
            response.putParcelableArrayList("conflicts", row.getParcelableArrayList("conflicts"));
            response.putLong("learningGeneration", learningDataGeneration); return response;
        });
        Bundle raw = base.getBundle("raw");
        if (!"OK".equals(base.getString("code")) || raw == null) return base;
        // The native query can wait for its ResultReceiver; never park the NFC learning worker.
        Bundle row = LearningProtocolBrowser.detail(context, raw, cards, raw.getLong("revision"));
        if (base.getLong("learningGeneration", -1) != learningDataGeneration)
            return WalletRuntime.error("NOT_FOUND", "学习记录已清空，请返回列表");
        if (Set.of("NOT_FOUND", "MISSING").contains(row.getString("detailCode", "")))
            return WalletRuntime.error("NOT_FOUND", "这条协议记录已不存在，请返回列表");
        base.remove("raw"); base.putBundle("row", row);
        base.putParcelableArrayList("conflicts", row.getParcelableArrayList("conflicts"));
        return base;
    }
    Bundle learningAction(Bundle request) {
        Object value = request.get("id"), operation = request.get("action"), version = request.get("revision");
        if (!(value instanceof String id) || id.length() > 180 || !(operation instanceof String action)
                || !Set.of("revoke", "restore").contains(action) || !(version instanceof Long revision) || revision < 0)
            return WalletRuntime.error("INVALID", "学习记录操作无效");
        Bundle result = onLearningWorker(() -> {
            if (!matchesLearningGeneration(request)) return WalletRuntime.error("STALE", "学习档案已变化，请重新读取记录");
            if (modelReadBlocked || pendingReaderClear >= 0) return WalletRuntime.error("STORAGE_BLOCKED", "学习存储尚未就绪，暂不能修改记录");
            if (rfActive || !deliveryAid.isEmpty()) return WalletRuntime.error("BUSY", "正在刷卡，请移开后再修改学习记录");
            refreshProtocolHistory();
            if (id.startsWith("protocol:")) {
                Bundle raw = protocolRecord(id);
                if (raw == null) return WalletRuntime.error("NOT_FOUND", "这条协议记录已不存在");
                Bundle response = WalletRuntime.error("OK", ""); response.putBundle("raw", raw);
                response.putLong("learningGeneration", learningDataGeneration); return response;
            }
            Bundle response = LearningBrowserModel.action(browserState(), id, action, revision);
            if (response.getBundle("row") != null) attachProtocol(response.getBundle("row"), true);
            response.putInt("protocol", Contract.PROTOCOL);
            if (Set.of("OK", "CONFLICT").contains(response.getString("code", ""))) {
                cancelLearning(); correctionSerial++; cancelCandidateRetry(); selectionScheduled = false;
                lastChoiceKey = ""; decisionRevision++;
                Bundle row = response.getBundle("row");
                if (row != null) {
                    var visit = observations.find(id.substring("observation:".length()));
                    if (visit != null && !visit.isActive()) {
                        calibration.revoke(visit.identity().contactId(), wallClock.getAsLong());
                        discardRevokedPrevious();
                    }
                }
            }
            boolean saved = save();
            if (Set.of("OK", "CONFLICT").contains(response.getString("code", "")) && !saved) {
                response.putString("code", "SAVE_FAILED"); response.putString("message", "本次状态保存未完成，请重读确认后重试");
            }
            publish(response.getString("message", "学习记录已更新"));
            response.putLong("learningGeneration", learningDataGeneration); return response;
        });
        Bundle raw = result.getBundle("raw");
        if (raw == null || !"OK".equals(result.getString("code"))) return result;
        Bundle applied = LearningProtocolBrowser.request(context, raw, action, revision);
        if (result.getLong("learningGeneration", -1) != learningDataGeneration)
            return WalletRuntime.error("NOT_FOUND", "学习记录已清空，本次结果不再适用");
        String outcome = applied.getString("outcome", "unavailable");
        String code = outcome.equals("conflict") ? "CONFLICT" : applied.getBoolean("success") ? "OK"
            : outcome.equals("stale") ? "STALE" : outcome.equals("missing") ? "NOT_FOUND" : "UNAVAILABLE";
        Bundle response = WalletRuntime.error(code, applied.getString("reason", "协议操作未完成，请重新读取状态"));
        response.putLong("learningGeneration", result.getLong("learningGeneration"));
        Bundle updated = new Bundle(raw);
        if (applied.getLong("revision", -1) >= raw.getLong("revision")) updated.putAll(applied);
        Bundle mapped = LearningProtocolBrowser.record(updated, cards);
        response.putBundle("row", mapped); response.putParcelableArrayList("conflicts", mapped.getParcelableArrayList("conflicts"));
        if (code.equals("OK") || code.equals("CONFLICT")) return onLearningWorker(() -> {
            if (result.getLong("learningGeneration", -1) != learningDataGeneration)
                return WalletRuntime.error("NOT_FOUND", "学习记录已清空，本次结果不再适用");
            refreshProtocolHistory();
            if (!"active".equals(updated.getString("status"))) {
                captureLearningSamples();
                String aid = raw.getString("aid", ""), contact = raw.getString("contact", "");
                engine.revokeReference(aid, contact); daily.revokeReference(aid, contact);
                observations.revokeReference(aid, contact, wallClock.getAsLong());
                synchronizeDaily(wallClock.getAsLong());
                calibration.revoke(contact, wallClock.getAsLong());
                discardRevokedPrevious();
            }
            cancelCandidateRetry(); lastChoiceKey = ""; decisionRevision++;
            if (!save()) {
                response.putString("code", "SAVE_FAILED");
                response.putString("message", "协议状态已提交，派生学习状态尚未保存；请重新读取后重试");
            }
            publish(response.getString("message")); return response;
        });
        return response;
    }
    private void putLearningOverview(Bundle target) {
        var overview = LearningBrowserModel.overview(browserState());
        ArrayList<Bundle> rows = overview.history();
        Map<String,Bundle> byContact = new HashMap<>();
        Set<String> observed = new HashSet<>(), associations = new HashSet<>();
        for (var visit : observations.visits) observed.add(visit.aid() + ":" + visit.identity().contactId());
        int active = 0, pending = overview.pendingCount();
        for (Bundle raw : rawProtocolHistory()) {
            String key = raw.getString("aid", "") + ":" + raw.getString("contact", "");
            if ("active".equals(raw.getString("status")) && (raw.getBoolean("settled") || raw.getBoolean("trialEligible")))
                associations.add(key);
            Bundle row = LearningProtocolBrowser.metadata(raw, cards);
            if (row.isEmpty()) continue;
            String state = row.getString("status", "");
            if (state.equals("active") || state.equals("trial")) active++;
            if (LearningBrowserModel.needsReview(state)) pending++;
            indexProtocol(byContact, key, raw);
            if (!observed.contains(key)) rows.add(row);
        }
        rows.sort(Comparator.comparingLong((Bundle row) -> row.getLong("wall"))
            .thenComparing(row -> row.getString("id", "")));
        ArrayList<Bundle> recent = new ArrayList<>(rows.subList(Math.max(0, rows.size() - 32), rows.size()));
        recent.forEach(row -> attachProtocol(row, false, byContact));
        target.putParcelableArrayList("learningRows", recent);
        target.putInt("browserRadioCount", overview.radioCount());
        target.putInt("browserProtocolCount", active);
        target.putInt("browserPendingCount", pending);
        target.putInt("browserRadioReviewCount", overview.pendingCount());
        target.putInt("browserProtocolReviewCount", pending - overview.pendingCount());
        target.putInt("protocolAssociations", associations.size());
    }
    private void cancelLearning() {
        cancelLearningTask(); cancelCausalLearningTask();
        pendingLearning = null; pendingLearningCapture = null; pendingLearningTicket++;
        if (learningWake != null && learningWake.isHeld()) learningWake.release();
    }
    private void pauseLearning() {
        // A late ON can resume the SAME physical contact after the OFF debounce ran.
        // Invalidate the quiet timer, not the already frozen HCI observation: tapEvidence
        // suppresses duplicate HCI, so deleting it here would lose the contact forever.
        cancelLearningTask(); pendingLearningTicket++;
        if (pendingLearning != null) holdLearningWindow();
    }
    private void scheduleLearning() {
        if (pendingLearning == null || rfActive) return;
        cancelLearningTask();
        long ticket = ++pendingLearningTicket;
        holdLearningWindow();
        learningTask = post(() -> {
            if (ticket == pendingLearningTicket) learningTask = null;
            if (ticket != pendingLearningTicket || pendingLearning == null || rfActive) return;
            refreshPendingCapture();
            if (ticket != pendingLearningTicket || pendingLearning == null || rfActive) return;
            Runnable commit = pendingLearning; pendingLearning = null; pendingLearningCapture = null;
            cancelCausalLearningTask();
            try { commit.run(); } finally { if (learningWake != null && learningWake.isHeld()) learningWake.release(); }
        }, DailyLearning.QUIET_MS);
    }
    private void cancelCausalLearningTask() {
        Handler h = worker;
        if (h != null && causalLearningTask != null) h.removeCallbacks(causalLearningTask);
        if (h != null && causalDeadlineTask != null) h.removeCallbacks(causalDeadlineTask);
        causalLearningTask = causalDeadlineTask = pendingCaptureRefresh = null;
        causalCaptureStartAt = causalCaptureDeadline = -1;
    }
    private void refreshPendingCapture() {
        long now = SystemClock.elapsedRealtime(); Runnable refresh = pendingCaptureRefresh;
        if (now > causalCaptureDeadline) { pendingCaptureRefresh = null; return; }
        if (refresh != null && pendingLearning != null && now >= causalCaptureStartAt && now <= causalCaptureDeadline)
            refresh.run();
    }
    private void cancelLearningTask() {
        Handler h = worker;
        if (h != null && learningTask != null) h.removeCallbacks(learningTask);
        learningTask = null;
    }
    private void holdLearningWindow() {
        try {
            if (learningWake == null) {
                PowerManager power = context.getSystemService(PowerManager.class);
                if (power == null) return;
                learningWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NfcSmart:Evidence"); learningWake.setReferenceCounted(false);
            }
            learningWake.acquire(DailyLearning.QUIET_MS + 2000);
        } catch (RuntimeException ignored) {}
    }
    private static SmartEngine.Frame withoutReader(SmartEngine.Frame frame) {
        Map<String, Integer> signals = new HashMap<>(frame.signals()); Map<String, Long> times = new HashMap<>(frame.observed());
        signals.keySet().removeIf(k -> k.startsWith("r:")); times.keySet().removeIf(k -> k.startsWith("r:"));
        return new SmartEngine.Frame(signals, frame.near(), frame.elapsed(), frame.hour(), times, frame.completeScans());
    }
    private static boolean confident(SmartEngine.Decision d) {
        return SelectionFusion.confident(d);
    }
    Bundle clearDiagnosticHistory(long generation) { return onLearningWorker(() -> {
        if (generation <= 0) return WalletRuntime.error("INVALID", "诊断清空代次无效");
        if (generation < diagnosticGeneration) return WalletRuntime.error("STALE", "诊断清空边界已更新，请刷新后重试");
        if (generation > diagnosticAppliedGeneration) {
            synchronized (this) {
                diagnosticGeneration = generation; diagnosticTapFloor = tapSerial;
                diagnosticAppliedGeneration = generation;
                trace.clear(); traceText = ""; lastTrace = ""; lastTraceAt = 0; traceRepeats = 0;
            }
            decisionTrace.clear(); learningTrace.clear(); decisionTraceOmitted = 0;
            decisionTraceTap = -1; tapDecisionDetail = "";
            // These are presentation buffers only. Pending learning, candidate leases,
            // card execution and their source identities keep their original lifetime.
            Bundle clean = new Bundle(status);
            clean.putString("eventTrace", ""); clean.putString("decisionTrace", ""); clean.putString("learningTrace", "");
            clean.putString("readerTrace", "");
            clean.putLong("diagnosticGeneration", generation); status = clean;
        }
        Bundle reply = WalletRuntime.error("OK", "诊断历史已清空");
        reply.putLong("diagnosticGeneration", diagnosticGeneration); return reply;
    }); }
    boolean matchesLearningGeneration(Bundle request) {
        return request == null || !request.containsKey(Contract.EXPECTED_ARCHIVE)
                || request.get(Contract.EXPECTED_ARCHIVE) instanceof Long expected && expected == learningDataGeneration;
    }

    Bundle clearLearningResult() { return clearLearningResult(null); }

    Bundle clearLearningResult(Bundle request) { return onLearningWorker(() -> {
        if (!matchesLearningGeneration(request)) return WalletRuntime.error("STALE", "学习档案已变化，请重新确认清空");
        if (!deliveryAid.isEmpty()) return WalletRuntime.error("BUSY", "正在切换卡片，请完成后再清空学习记录");
        if (pendingReaderClear >= 0) {
            Bundle reply = continueReaderClear(broker("peek",false),true);
            reply.putLong("learningGeneration",learningDataGeneration); return reply;
        }
        Bundle nativeState = broker("peek", false);
        Object generation = nativeState.get("readerGeneration");
        if (!(generation instanceof Long oldGeneration) || oldGeneration < 0 || oldGeneration == Long.MAX_VALUE)
            return WalletRuntime.error("UNAVAILABLE", "协议服务尚未连接，学习数据尚未清空，请连接后重试");
        long target = oldGeneration + 1, nextGeneration = learningDataGeneration + 1;
        Map<String,Object> beforeClear = new HashMap<>();
        for (String key : List.of("model", "calibration_v2", "learning_generation", "reader_clear_target",
                "reader_min_generation", "salt", SelectionSourceStore.KEY)) beforeClear.put(key, prefs.getAll().get(key));
        try {
            String empty = LearningPersistence.write(new LearningPersistence.Data(List.of(), List.of(), List.of(), List.of(), 0, 0));
            String emptyPolicy = CalibrationPersistence.encode(new SelectionCalibration().snapshot());
            SharedPreferences.Editor edit = prefs.edit().putString("model", empty).putString("calibration_v2", emptyPolicy)
                .putLong("learning_generation", nextGeneration).putLong("reader_clear_target", target)
                .putLong("reader_min_generation", target).remove(SelectionSourceStore.KEY);
            byte[] nextSalt = salt;
            if (modelReadBlocked || nextSalt == null) {
                nextSalt = new byte[32]; new SecureRandom().nextBytes(nextSalt);
                edit.putString("salt", android.util.Base64.encodeToString(nextSalt, 2));
            }
            if (!edit.commit()) {
                restoreClearPreferenceCache(beforeClear);
                return WalletRuntime.error("SAVE_FAILED", "清空状态未能保存，尚未完成清空，请重试");
            }
            salt = nextSalt; identifierMac = null;
        } catch (JSONException | RuntimeException failed) {
            restoreClearPreferenceCache(beforeClear);
            return WalletRuntime.error("SAVE_FAILED", "清空状态未能保存，尚未完成清空，请重试");
        }
        cancelPopupHold();
        invalidateRefresh(); learningDataGeneration = nextGeneration;
        pendingReaderClear = minimumReaderGeneration = target; reconciledProtocolWithdrawals.clear(); referenceReconciliationDirty = false;
        applyReaderReferenceAuthority(Map.of());
        readerCandidates.clear(); cancelCandidateRetry(); lastChoiceKey = ""; decisionRevision++;
        contactConflict = new ContactConflict("", Set.of(), -1);
        heldFallback = null;
        synchronized (hints) { hints.clear(); }
        observedReader = readerMeasurement = ""; observedReaderAt = -1; frame = withoutReader(frame);
        Bundle withoutProtocol = new Bundle(status); withoutProtocol.remove("readerLearningRows"); status = withoutProtocol;
        cancelLearning();
        correctionSerial++; tapSerial++; resolvedTaps.clear(); strongTaps.clear(); daily.clear(); observations.clear(); previousIndependent = false; explorer.reset(); autoSamples = inferredSamples = 0;
        clearedTap = rfActive ? tapSerial : -1;
        observations.suspendReferencePermissions(); daily.suspendReferencePermissions();
        learningTrace.clear();
        engine.samples.clear(); engine.trips.clear(); previousSwipe = ""; previousTime = 0; previousTrusted = false;
        previousSwipeIdentity = EvidenceIdentity.unknown();
        engine.sceneMemory.clear(); visits.clear(); calibration.clear();
        if (!actual.isEmpty()) visits.selected(actual, UUID.randomUUID().toString(), EvidenceIdentity.Origin.UNATTRIBUTED,
            SystemClock.elapsedRealtime(), wallClock.getAsLong());
        persisted = null; persistedCalibration = ""; persistedCalibrationState = null; radioAliases.clear();
        calibrationContext = ""; calibrationMessage = "等待可独立核对的目标反馈";
        rejectedTargets.clear(); rejectedVisit = "";
        modelReadBlocked = calibrationReadBlocked = false;
        persistVisitSource();
        decision = new SmartEngine.Decision(actual, false, "学习已清空，等待可信样本", List.of());
        save();
        Bundle reply = continueReaderClear(nativeState, true);
        reply.putLong("learningGeneration",learningDataGeneration);
        publish(reply.getString("message")); return reply;
    }); }
    private void restoreClearPreferenceCache(Map<String,Object> previous) {
        // SharedPreferences updates its in-process map even when disk commit fails.
        // Restore the transaction keys so a later unrelated edit cannot persist a
        // clear target beside the old model. Respect a concurrent new card source.
        try {
            SharedPreferences.Editor rollback = prefs.edit();
            for (var entry : previous.entrySet()) {
                String key = entry.getKey(); Object value = entry.getValue();
                if (key.equals(SelectionSourceStore.KEY) && prefs.contains(key)) continue;
                if (value == null) rollback.remove(key);
                else if (value instanceof String text) rollback.putString(key, text);
                else if (value instanceof Long number) rollback.putLong(key, number);
            }
            rollback.commit();
        } catch (RuntimeException unavailable) {
            modelReadBlocked = calibrationReadBlocked = true;
            persistenceStatus = "清空事务回退未完成，暂缓持久化，请重新连接后重试";
        }
    }
    /** Event-driven, idempotent completion; no persistent polling or radio work. */
    private Bundle continueReaderClear(Bundle nativeState, boolean retryNow) {
        if (pendingReaderClear < 0) return WalletRuntime.error("OK", "已清空学习记录");
        long target = pendingReaderClear;
        if (!nativeState.getBoolean("readerClearPending", true)
                && "OK".equals(nativeState.getString("readerClearCode"))
                && nativeState.getLong("readerClearGeneration", -1) >= target) {
            long confirmed = Math.max(minimumReaderGeneration, nativeState.getLong("readerClearGeneration"));
            if (!prefs.edit().remove("reader_clear_target").putLong("reader_min_generation", confirmed).commit())
                return WalletRuntime.error("SAVE_FAILED", "协议已清空，完成状态尚未保存，请重试");
            minimumReaderGeneration = confirmed;
            pendingReaderClear = -1;
            lastChoiceKey = ""; decisionRevision++;
            long tap = tapSerial;
            post(() -> {
                if (tap == tapSerial && tap != clearedTap && rfActive && !selectionLocked && automaticReady()) {
                    evaluate(false); forwardChoice(simpleTap ? null : readerHelper);
                }
            }, 0);
            return WalletRuntime.error("OK", "已清空本模块学习，保留小米位置配置");
        }
        long now = SystemClock.elapsedRealtime();
        if (retryNow || readerClearRetryAt < 0 || now - readerClearRetryAt >= 3000) {
            readerClearRetryAt = now;
            Bundle request = new Bundle(); request.putLong("generation", target);
            try {
                Bundle ack = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerClear", null, request);
                if (ack == null || !"OK".equals(ack.getString("code")))
                    return WalletRuntime.error("PENDING", "现场学习已清空，协议清空尚未完成；连接恢复后将继续");
                if (!ack.getBoolean("readerClearPending", true) && "OK".equals(ack.getString("readerClearCode"))
                        && ack.getLong("readerClearGeneration", -1) >= target) return continueReaderClear(ack, false);
            } catch (RuntimeException unavailable) {
                return WalletRuntime.error("PENDING", "现场学习已清空，协议清空尚未完成；连接恢复后将继续");
            }
        }
        return WalletRuntime.error("PENDING", "现场学习已清空，正在等待协议服务确认");
    }
    Bundle status() {
        Bundle b = new Bundle(status); long at = frame.elapsed();
        long target = pendingReaderClear;
        b.putBoolean("learningClearPending", target >= 0);
        b.putLong("readerClearTarget", target);
        b.putLong("diagnosticGeneration", diagnosticGeneration);
        // Ordinary UI refreshes need only the bounded recent metadata. Full native
        // history is owned here and fetched explicitly by the learning browser.
        b.remove("readerLearningRows");
        b.putAll(notices.status());
        b.putLong("manualRemainingMs", Math.max(0, manualUntil - SystemClock.elapsedRealtime()));
        b.putString("manualSource", manualSource);
        b.putString("outcome",outcome); b.putLong("unknownExchanges",unknownExchanges); b.putLong("parsedSuccesses",parsedSuccesses); b.putLong("parsedFailures",parsedFailures);
        b.putLong("nativeHints",nativeHints); b.putString("nativeReason",nativeReason);
        synchronized (this) {
            if (traceText == null) traceText = String.join("\n", trace);
            b.putString("eventTrace", traceText);
            b.putLong("suppressedRfPopups", suppressedRfPopups); b.putLong("keptAutomaticPopups", keptAutomaticPopups);
            b.putString("popupDecision", popupDecision);
        }
        b.putString("decisionTrace", status.getString("decisionTrace", ""));
        b.putLong("decisionTraceOmitted", decisionTraceOmitted); b.putInt("decisionTraceLimit", 48);
        b.putLong("age", at < 0 ? -1 : SystemClock.elapsedRealtime() - at); return b;
    }
    boolean enabled() { return enabled; }
    private SmartEngine.Decision calibrate(SmartEngine.Evaluation evaluation, SmartEngine.Frame captured, long now, boolean freeze, String current) {
        SmartEngine.Decision baseline = evaluation.decision();
        List<SmartEngine.CandidateEvidence> admitted = evaluation.candidates().stream()
            .filter(SmartEngine.CandidateEvidence::evidenceQualified).collect(java.util.stream.Collectors.toList());
        if (baseline.readiness() != SmartEngine.Readiness.NONE || admitted.size() < 2 || admitted.size() > SelectionCalibration.MAX_CANDIDATES
                || admitted.stream().anyMatch(c -> c.readiness() != SmartEngine.Readiness.SCENE || c.sceneId().isEmpty())
                || admitted.stream().anyMatch(c -> targetRejected(c.aid()))) { calibrationContext = ""; return baseline; }
        List<SelectionCalibration.Candidate> candidates = admitted.stream()
            .map(SmartEngine.CandidateEvidence::calibrationCandidate).collect(java.util.stream.Collectors.toList());
        long wall = wallClock.getAsLong();
        try {
            String domain = admitted.stream().map(c -> c.aid() + "=" + c.sceneId()).sorted()
                .collect(java.util.stream.Collectors.joining("|"));
            String sceneContext = "ranking-v2:" + hash(domain); calibrationContext = sceneContext;
            if (freeze && rfActive && !frameMeasurement.isEmpty()) {
                EvidenceIdentity identity = visits.identity(frameMeasurement, null);
                long oldest = captured.signals().keySet().stream()
                    .filter(k -> k.startsWith("w:") || k.startsWith("b:"))
                    .mapToLong(k -> captured.observed().getOrDefault(k, captured.elapsed())).min().orElse(-1);
                if (identity.hasIndependentIdentity() && oldest >= 0 && now >= oldest && now - oldest <= 90000) {
                    SelectionCalibration.FrozenExample example = new SelectionCalibration.FrozenExample(
                        identity.contactId(), sceneContext, identity.visitKey(), identity.measurementId(), current,
                        SelectionCalibration.Action.hold(current), 15, wall, wall - (now - oldest), true, candidates,
                        new SelectionCalibration.ActionConstraints(65, evaluation.radioCounterexamples().entrySet().stream()
                            .filter(entry -> !entry.getValue().isEmpty()).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet())));
                    if (calibration.offer(example)) { calibrationMessage = "已冻结未决场景，等待独立目标核对"; save(); }
                }
            }
            Map<String,Double> adjustment = calibration.adjust(sceneContext, candidates, wall, 15);
            boolean validated = calibration.status(sceneContext, SelectionCalibration.commonMask(candidates), wall).mode()
                == SelectionCalibration.Mode.ACTIVE;
            return validated ? engine.applyCalibration(evaluation, adjustment, current,
                SelectionCalibration.CALIBRATED_MINIMUM_MARGIN) : baseline;
        } catch (Exception invalid) {
            calibrationMessage = "本次校准上下文不完整，保持基础决策"; return baseline;
        }
    }
    private void calibrationTarget(String aid, SelectionCalibration.FeedbackSource source, String contact, long wall) {
        if (contact == null || contact.isEmpty() || !source.independentTarget()) return;
        SelectionCalibration.Snapshot snapshot = calibration.snapshot();
        SelectionCalibration.PendingSnapshot pending = snapshot.pending().stream()
            .filter(p -> p.example().id().equals(contact)).findFirst().orElse(null);
        if (pending != null) {
            SelectionCalibration.FeedbackResult result = calibration.feedback(contact, aid, source, wall, pending.example().visitId());
            if (result.accepted()) calibrationMessage = "已用明确目标核对冻结排名，校准仍须通过独立效果门槛";
            return;
        }
        // A later explicit correction replaces the earlier gradient using its original features.
        for (SelectionCalibration.ContextSnapshot model : snapshot.contexts()) for (SelectionCalibration.StrongFeedback prior : model.feedbacks()) {
            if (!prior.prediction().example().id().equals(contact) || prior.target().equals(aid)) continue;
            if (prior.prediction().example().candidates().stream().noneMatch(c -> c.executable() && c.id().equals(aid))) {
                if (calibration.revoke(contact, wall)) calibrationMessage = "纠正目标不在原冻结候选中，已撤回旧反馈";
                return;
            }
            SelectionCalibration.FeedbackResult changed = calibration.replaceFeedback(contact, UUID.randomUUID().toString(), aid,
                source, wall, prior.prediction().example().visitId());
            if (changed.accepted()) calibrationMessage = "已替换纠正目标并重放校准，重新积累效果证据";
            return;
        }
    }
    private void evaluate(boolean prepare) {
        long chosenMode = modeRevision;
        if (!automaticReady()) return;
        enforceLocationPolicy();
        if (!rfActive) frame = withoutReader(frame);
        long now = SystemClock.elapsedRealtime();
        CardState cardAtDecision = cardState();
        if (now < manualUntil && !preselectedCardStalled(heldFallback)) { publish("尊重最近的手动选卡"); return; }
        Map<String, Integer> copy; synchronized (hints) { copy = rfActive && now >= lastHint && now - lastHint <= 600 ? Map.copyOf(hints) : Map.of(); }
        SmartEngine.Evaluation evaluated = engine.evaluate(cards, frame, cardAtDecision.aid(), previousSwipe, now - previousTime, copy, wallClock.getAsLong(), now);
        SmartEngine.Decision next = calibrate(evaluated, frame, now, false, cardAtDecision.aid());
        if (targetRejected(next.aid())) next = new SmartEngine.Decision(actual, false,
            "本次到访已有明确纠正，保持当前卡", next.ranks(), SmartEngine.Readiness.NONE);
        synchronized (this) {
            if (!automaticReady() || chosenMode != modeRevision || cardState().revision() != cardAtDecision.revision()) {
                decisionCardRevision = -1; return;
            }
            if (!SelectionFusion.sameAction(next, decision)) decisionRevision++;
            decision = next; decisionCardRevision = cardAtDecision.revision();
        }
        if (prepare && !rfActive && !explorer.holding(now) && decision.change() && now - lastActivation > 10000) {
            Object target = cardObjects.get(decision.aid());
            if (target == null) return;
            try {
                if (chosenMode != modeRevision || !canPrepare()) return;
                String aid = next.aid();
                String requestId = UUID.randomUUID().toString();
                synchronized (this) {
                    if (chosenMode != modeRevision || !canPrepare()) return;
                    lastActivation = now; expectedAuto = aid; expectedRequest = requestId;
                }
                long observed = environmentRevision, chosen = decisionRevision, cardSet = cardsRevision, user = correctionSerial, tap = tapSerial;
                boolean usedLocation = !frame.near().isEmpty();
                long observedCardRevision = cardAtDecision.revision();
                long trialThrough = next.readiness() == SmartEngine.Readiness.TRIAL
                    ? ContinuationLearning.validThrough(frame,now) : Long.MAX_VALUE;
                ReaderAuthorityLease referenceLease = readerAuthorityLease(Set.of(aid));
                Bundle result = runtime.activate(context, requestId, aid, "prepare", new ActivationController.Admission() {
                    private long executedAt = -1;
                    private VisitTracker.State previousOrigin;
                    public boolean getAsBoolean() { return (!usedLocation || locationAllowed())
                        && readerAuthorityCurrent(referenceLease) && chosenMode == modeRevision
                        && SystemClock.elapsedRealtime() <= trialThrough
                        && canPrepare() && !targetRejected(aid) && cardState().revision() == observedCardRevision
                        && observed == environmentRevision && chosen == decisionRevision
                        && cardSet == cardsRevision && user == correctionSerial && tap == tapSerial
                        && decision.change() && aid.equals(decision.aid()) && (TapExplorer.fresh(frame, SystemClock.elapsedRealtime())
                            || !frame.current(SystemClock.elapsedRealtime()).near().isEmpty()); }
                    public String reason() { return "预选失效：环境、候选、卡包、手动选择或感应状态已变化"; }
                    public String decisionSource() { return "后台预选：" + decision.reason(); }
                    public long contact() { return tap; }
                    public void executing() throws ActivationController.NotExecuted {
                        preparedAid = aid; preparedAt = SystemClock.elapsedRealtime(); preparedAfterTap = tap;
                        executedAt = preparedAt; previousOrigin = visits.snapshot();
                        visits.selected(aid, requestId, EvidenceIdentity.Origin.MODEL, executedAt, wallClock.getAsLong());
                        if (!persistVisitSource()) throw new ActivationController.NotExecuted();
                        reportExecution(aid, "", requestId, executedAt, "prediction", "started");
                        post(SmartCoordinator.this::save, 0);
                    }
                    public void revoked() {
                        reportExecution(aid, "", requestId, executedAt, "prediction", "revoked");
                        if (user == correctionSerial && tap == tapSerial && previousOrigin != null)
                            visits.rollbackSelection(requestId, previousOrigin, SystemClock.elapsedRealtime(), wallClock.getAsLong());
                        persistVisitSource();
                        post(SmartCoordinator.this::save, 0);
                    }
                }, done -> post(() -> { if ((!done.getBoolean("backendOk") || done.getBoolean("superseded")) && preparedAfterTap == tap) { preparedAid = ""; preparedAt = -1; }
                    if (requestId.equals(expectedRequest)) { expectedAuto = ""; expectedRequest = ""; } publish("后台预选：" + done.getString("message")); }, 0));
                if (!"REQUESTED".equals(result.getString("code"))) { expectedAuto = ""; publish(result.getString("message")); }
            } catch (Exception e) { publish("后台预选未完成：" + e.getClass().getSimpleName()); }
        }
    }
    private boolean canPrepare() { return automaticReady() && !rfActive && !explorer.holding(SystemClock.elapsedRealtime()) && SystemClock.elapsedRealtime() >= manualUntil; }
    private synchronized boolean replaceAccessCatalog(Set<String> next, boolean failedRead) {
        Set<String> immutable = Set.copyOf(next);
        // An empty first inventory and a failed read also consume initialization.
        // Neither may later be mistaken for an unobserved cold-start cache.
        accessCatalogInitialized = true;
        if (!failedRead && accessAids.equals(immutable)) return false;
        // Invalidate local admission before publishing the new catalog through IPC.
        // A transient directory and a failed read are boundaries even if native only
        // observes the later restored set. Updating event.at cannot renew old RX.
        accessCatalogChanging = true;
        accessCatalogRevision++;
        requestObservedAfter = Math.max(requestObservedAfter, SystemClock.elapsedRealtime());
        accessAids = immutable;
        readerCandidates.clear(); cancelCandidateRetry(); lastChoiceKey = ""; decisionRevision++;
        requestDiagnostic = new RequestDiagnostic(nativeSessionKey, false, -1,
            failedRead ? "卡目录读取失败，旧请求资格已撤回" : "可选卡目录已变化，等待更新后的完整请求");
        accessCatalogChanging = false;
        return true;
    }
    private void recoverInitialCatalogRequest(Set<String> inventory, long revision, long cutoff) {
        try {
            // Called only after writing this inventory. The Provider removes positive
            // candidates on real changes, including S -> S' -> S; an unchanged write
            // preserves only requests already admitted under its original boundaries.
            Bundle state = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY),
                "readerCandidateState", null, candidateContract());
            long now = SystemClock.elapsedRealtime();
            if (state == null || !(state.get("candidateSchema") instanceof Integer schema)
                    || schema != EnvironmentProvider.CANDIDATE_SCHEMA || !"CANDIDATE".equals(state.get("type"))
                    || !(state.get("session") instanceof String contact) || contact.isEmpty()
                    || !(state.get("value") instanceof String aid) || !inventory.contains(aid)
                    || !(state.get("at") instanceof Long at) || at < 0 || at > now || now - at > 1500
                    || !(state.get("readerLearningGeneration") instanceof Long generation) || generation < 0
                    || pendingReaderClear >= 0 || minimumReaderGeneration >= 0 && generation < minimumReaderGeneration
                    || !(state.get("revision") instanceof Long candidateRevision)
                    || !Boolean.TRUE.equals(state.get("requestComplete"))
                    || !(state.get("evidenceReady") instanceof Boolean ready)
                    || !(state.get("requestQualifiedAt") instanceof Long qualified)
                    || !(state.get("requestObservedAt") instanceof Long observed) || observed > cutoff
                    || !(state.get("requestEpoch") instanceof Long epoch)
                    || !(state.get("requestConflictAt") instanceof Long conflictAt) || conflictAt != -1
                    || !Set.of().equals(requestAids(state, "requestConflicts")) || !inventory.equals(requestEligible(state))
                    || !(state.get("matches") instanceof Bundle matches) || matches.size() != 1
                    || !(matches.get(aid) instanceof Integer score) || score < 95 || score > 100) return;
            ReaderCandidates verified = new ReaderCandidates();
            verified.replace(Map.of(aid, score), contact, candidateRevision, at, ready, true,
                qualified, observed, epoch, inventory, Set.of(), -1);
            if (verified.completeRequestLease(aid, contact, inventory, now) == null) return;
            synchronized (this) {
                if (!enabled || modeChangePending || revision != accessCatalogRevision
                        || !inventory.equals(accessAids) || requestObservedAfter != cutoff) return;
                // Recover only this original request and newer measurements, not the
                // entire old cache. RF ownership and execution-time revalidation remain
                // mandatory; no candidate is installed and no event clock is rewritten.
                requestObservedAfter = observed - 1;
            }
        } catch (RuntimeException unavailable) { /* Keep the conservative first-read boundary. */ }
    }
    private boolean rebuild(Bundle data) { return rebuild(data, true); }
    private boolean rebuild(Bundle data, boolean readCards) {
        if (modeChangePending) return false;
        long mode = modeRevision;
        try {
            if (readCards) {
            Object manager = Reflect.call(loader.loadClass("com.miui.tsmclient.entity.CardInfoManager"), "getInstance", new Class<?>[]{Context.class}, context);
            List<?> local = (List<?>) Reflect.call(manager, "getLocalCards");
            String raw = (String) Reflect.call(loader.loadClass("com.miui.tsmclient.util.w2"), "j",
                new Class<?>[]{Context.class, String.class, String.class}, context, "key_fences", "{}");
            if (!Objects.equals(lastFenceRaw, raw)) {
                points = parsePoints(raw); lastFenceRaw = raw; sites.clear();
            }
            Map<String, Object> objects = new HashMap<>(); List<SmartEngine.Card> list = new ArrayList<>(); Set<String> access = new HashSet<>();
            for (Object card : local) {
                String aid = String.valueOf(Reflect.call(card, "getAid")).toUpperCase(Locale.ROOT);
                if (aid.isEmpty() || "NULL".equals(aid)) continue;
                boolean eligible = !(Boolean) Reflect.call(card, "isSecure") && !(Boolean) Reflect.call(card, "isKeepActivated")
                    && ((Boolean) Reflect.call(card, "isMiFareCard") || (Boolean) Reflect.call(card, "isTransCard"))
                    && (Boolean) Reflect.call(card, "isCanSwipe");
                if (eligible && (Boolean) Reflect.call(card, "isMiFareCard") && !(Boolean) Reflect.call(card, "isTransCard")) access.add(aid);
                objects.put(aid, card);
                list.add(new SmartEngine.Card(aid, String.valueOf(Reflect.call(card, "getCardName")), eligible, sites.computeIfAbsent(aid, this::site)));
            }
            boolean initialCatalog = !accessCatalogInitialized && accessAids.isEmpty() && requestObservedAfter < 0;
            boolean accessChanged = replaceAccessCatalog(access, false);
            long catalogRevision = accessCatalogRevision, catalogCutoff = requestObservedAfter;
            cardObjects = Map.copyOf(objects);
            if (!cards.equals(list)) { cardsRevision++; radioCatalogDirty = true; }
            cards = List.copyOf(list);
            if (accessChanged || !readerCatalogPublished) {
                Bundle config = new Bundle(); config.putBoolean("enabled", enabled);
                config.putStringArrayList("accessAids", new ArrayList<>(access));
                Bundle reply = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerConfigWrite", null, config);
                if (reply == null || reply.containsKey("code") && !"OK".equals(reply.get("code")))
                    throw new IllegalStateException("读卡目录未同步");
                readerCatalogPublished = true;
                if (initialCatalog && !access.isEmpty()) recoverInitialCatalogRequest(Set.copyOf(access), catalogRevision, catalogCutoff);
            }
            if (actual.isEmpty()) {
                Object cache = Reflect.call(loader.loadClass("com.miui.tsmclient.util.w2"), "h", new Class<?>[]{Context.class, boolean.class}, context, false);
                Object cachedAid = cache == null ? null : Reflect.call(cache, "getAid");
                synchronized (cardStateLock) {
                    if (actual.isEmpty() && cachedAid != null) { actual = String.valueOf(cachedAid).toUpperCase(Locale.ROOT); cardStateRevision++; }
                }
            }
            cardsReadAt = SystemClock.elapsedRealtime(); cardsReadContact = tapSerial;
            }
            long at = data.getLong("at", -90001), now = SystemClock.elapsedRealtime();
            boolean allowLocation = locationAllowed();
            Set<String> near = near(data, allowLocation);
            CapturedFrame captured = capturePacket(data, near, now, false, allowLocation);
            if (modeChangePending || mode != modeRevision) return false;
            Map<String,Integer> signals = captured.frame().signals();
            if (!signals.equals(frame.signals()) || !near.equals(frame.near())) environmentRevision++;
            frame = withReader(captured.frame(), now); frameMeasurement = captured.measurement();
            frameFeatureMeasurements = captured.measurements();
            frameRawDetails = captured.rawDetails(); frameRawBudgetOmitted = captured.rawBudgetOmitted(); frameCollectionTimeline = captured.collectionTimeline();
            frameBoundaryMeasurements = captured.boundaryMeasurements();
            frameBoundaryFrame = captured.boundaryFrame();
            if (!captured.aliases().isEmpty()) {
                Map<String,String> changed = new HashMap<>();
                captured.aliases().forEach((from,to) -> { if (!to.equals(radioAliases.get(from))) changed.put(from,to); });
                if (!changed.isEmpty()) {
                    radioCatalogDirty = true;
                    radioAliases.putAll(changed); engine.remapSignals(changed);
                    remapLearningSignals(changed);
                }
            }
            visits.observe(frameBoundaryFrame, frameBoundaryMeasurements, now, wallClock.getAsLong());
            Bundle info = new Bundle(status); info.putBoolean("enabled", enabled); info.putInt("fences", points.size());
            info.putInt("signals", signals.size());
            info.putInt("wifiSignals", (int) frame.signals().keySet().stream().filter(k -> k.startsWith("w:")).count());
            info.putInt("bluetoothSignals", (int) frame.signals().keySet().stream().filter(k -> k.startsWith("b:") || k.startsWith("c:") || k.startsWith("d:")).count());
            info.putInt("cellCount", data.getInt("cellCount")); info.putLong("cellAge", data.getLong("cellAge", -1));
            info.putString("cellStatus", data.getString("cellStatus", "等待基站采集"));
            info.putString("cellListener", data.getString("cellListener", "等待监听诊断"));
            info.putString("bleCoverage", data.getString("bleCoverage", "等待扫描范围诊断"));
            info.putString("wifiScanStatus", data.getString("wifiScanStatus", "等待Wi-Fi更新诊断"));
            for (String key : List.of("activeRequestedAt", "wifiRequestedAt", "bleStartedAt", "bleFirstResultAt", "cellRequestedAt"))
                info.putLong(key, data.getLong(key, -1));
            if (data.containsKey("bleLegacyOnly")) info.putBoolean("bleLegacyOnly", data.getBoolean("bleLegacyOnly"));
            else info.remove("bleLegacyOnly");
            info.putString("collectionTimeline", collectionTimeline(data));
            for (String key : List.of("wifiEnabled", "bluetoothEnabled", "collectorConnected"))
                if (data.containsKey(key)) info.putBoolean(key, data.getBoolean(key));
            info.putString("collectorVersion", data.getString("collectorVersion", "未知"));
            info.putString("collectorPermissions", data.getString("collectorPermissions", "尚未收到系统权限状态"));
            info.putInt("collectorUid", data.getInt("collectorUid", -1));
            info.putInt("collectorPid", data.getInt("collectorPid", -1));
            info.putLong("age", at < 0 ? -1 : now - at); info.putString("source", data.getString("source", "系统采集器未连接"));
            info.putInt("scanCount", data.getInt("scanCount"));
            for (String key : List.of("requestsSent", "requestsMerged", "passiveReads", "sensorCacheHits", "bleCacheHits", "scanStarts", "scanDurationMs", "scanFailures", "activeRequests", "budgetCallbacks", "budgetReplies"))
                info.putLong(key, data.getLong(key));
            info.putString("lastActiveStatus", data.getString("lastActiveStatus", "等待主动采集诊断"));
            info.putBoolean("deferredBudget", data.getBoolean("deferredBudget"));
            info.putInt("eligible", (int) cards.stream().filter(SmartEngine.Card::eligible).count());
            // A new wallet process has only new local buffers. Adopt the durable
            // diagnostic boundary without discarding records created after startup.
            diagnosticGeneration = Math.max(diagnosticGeneration, data.getLong("diagnosticGeneration", 0));
            info.putString("readerTrace", data.getLong("diagnosticGeneration", 0) >= diagnosticGeneration
                ? data.getString("readerTrace", "") : "");
            for(String key:List.of("readerVersion","readerResult","readerInit","readerFeature","readerHooks","readerStorage",
                    "readerExtraHooks","readerExtraStatus")) info.putString(key,data.getString(key,"未连接"));
            for (String key : List.of("readerRequestReason", "readerRequestDecision")) {
                if (data.get(key) instanceof String value) info.putString(key, value);
                else info.remove(key);
            }
            if (data.get("readerRequestDecisionAt") instanceof Long value) info.putLong("readerRequestDecisionAt", value);
            else info.remove("readerRequestDecisionAt");
            for(String key:List.of("readerMatches","readerObservations","readerFenceBypasses","readerAt","readerHciEvents","nativeOn","nativeOff","nativeVendor","nativeLx","nativeMalformed","sceneEventsMerged","pairingRejected",
                    "nativeEeActions","nativeEeSelections","nativePollingFrames","nativeExtraMalformed","nativeExtraDuplicates",
                    "nativeUnrelatedVendor","mergedFieldEvents","staleFieldEvents",
                    "protocolEncodingBuilds","protocolEncodingHits"))info.putLong(key,data.getLong(key));
            info.putInt("readerProfiles",data.getInt("readerProfiles"));
            info.putInt("readerUnconfirmed",data.getInt("readerUnconfirmed"));
            for (String key : List.of("readerTrialProfiles", "readerMemorySchema")) {
                info.remove(key);
                if (data.get(key) instanceof Integer value) info.putInt(key, value);
            }
            for (String key : List.of("readerTrialMatches", "readerDiscardedRows", "readerPresenceUpdates"))
                if (data.containsKey(key)) info.putLong(key, data.getLong(key));
            info.putBoolean("readerPending",data.getBoolean("readerPending"));
            long previousReaderGeneration = info.getLong("readerLearningGeneration", -1);
            long previousReaderRevision = info.getLong("readerLearningRevision", -1);
            boolean previousReaderRows = info.containsKey("readerLearningRows");
            // Presentation reuse must never turn old authority rows into a new snapshot.
            info.remove("readerLearningRows");
            info.remove("readerLearningGeneration"); info.remove("readerLearningRevision");
            ArrayList<Bundle> readerRows=data.getParcelableArrayList("readerLearningRows");
            continueReaderClear(data, false);
            info.putString("readerClearCode", data.getString("readerClearCode", "待同步"));
            info.putString("readerClearReason", data.getString("readerClearReason", ""));
            info.putLong("readerClearGeneration", data.getLong("readerClearGeneration", -1));
            if(readerRows!=null && acceptProtocolGeneration(data)) info.putParcelableArrayList("readerLearningRows",readerRows);
            for (String key : List.of("readerLearningRevision", "readerLearningGeneration"))
                if (data.containsKey(key)) info.putLong(key, data.getLong(key));
            if (previousReaderGeneration != info.getLong("readerLearningGeneration", -1)
                    || previousReaderRevision != info.getLong("readerLearningRevision", -1)
                    || previousReaderRows != info.containsKey("readerLearningRows")) radioCatalogDirty = true;
            info.putString("sensorErrors", EnvironmentStatus.errors(data)); status = info;
            reconcileProtocolWithdrawals(data);
            synchronized (this) {
                if (modeChangePending || mode != modeRevision) return false;
                modeDecisionReady = enabled;
            }
            return true;
        } catch (Exception e) {
            readerCatalogPublished = false;
            replaceAccessCatalog(Set.of(), true);
            cardObjects = Map.of(); cards = List.of(); cardsReadAt = cardsReadContact = -1;
            frame = new SmartEngine.Frame(Map.of(), Set.of(), -90001, 0);
            frameBoundaryFrame = null; frameBoundaryMeasurements = Map.of();
            decision = new SmartEngine.Decision(actual, false, "小米卡片数据暂不可用，暂停自动选择", List.of());
            publish("读取小米配置失败：" + e.getClass().getSimpleName()); return false;
        }
    }
    private List<Point> parsePoints(String raw) throws JSONException {
        List<Point> result = new ArrayList<>(); JSONObject map = new JSONObject(raw == null ? "{}" : raw).optJSONObject("m");
        if (map != null) for (Iterator<String> it = map.keys(); it.hasNext();) {
            String key = it.next(); String aid = key.toUpperCase(Locale.ROOT); JSONArray rows = map.optJSONArray(key);
            if (rows == null) continue;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject f = rows.getJSONObject(i).optJSONObject("f"); if (f == null) continue;
                double lat = f.optDouble("la", Double.NaN), lon = f.optDouble("lo", Double.NaN);
                if (Double.isFinite(lat) && Double.isFinite(lon)) result.add(new Point(aid, lat, lon, Math.max(30, f.optInt("r", 200))));
            }
        }
        return List.copyOf(result);
    }
    private String site(String aid) {
        Set<String> cluster = new TreeSet<>(); cluster.add(aid);
        boolean changed;
        do {
            changed = false;
            for (Point p : points) if (cluster.contains(p.aid())) for (Point other : points)
                if (distance(p.lat(), p.lon(), other.lat(), other.lon()) <= Math.max(100, Math.max(p.radius(), other.radius()))
                    && cluster.add(other.aid())) changed = true;
        } while (changed);
        return points.stream().anyMatch(p -> p.aid().equals(aid)) ? cluster.iterator().next() : "";
    }
    private Set<String> near(Bundle data) {
        return near(data, locationAllowed());
    }
    private Set<String> near(Bundle data, boolean allowed) {
        Set<String> result = new HashSet<>();
        if (!allowed) return result;
        Location location = data.getParcelable("location");
        if (!data.getBoolean("locationEnabled") || !SystemEnvironment.usableNearbyFix(location, SystemClock.elapsedRealtime())) return result;
        try {
            Class<?> latLng = loader.loadClass("com.amap.api.maps2d.model.LatLng");
            Class<?> converter = loader.loadClass("com.amap.api.maps2d.CoordinateConverter");
            Class<?> type = loader.loadClass(converter.getName() + "$CoordType");
            Object gps = type.getField("GPS").get(null);
            Object instance = converter.getConstructor().newInstance();
            Reflect.call(instance, "from", new Class<?>[]{type}, gps);
            Reflect.call(instance, "coord", new Class<?>[]{latLng}, latLng.getConstructor(double.class, double.class).newInstance(location.getLatitude(), location.getLongitude()));
            Object mapped = Reflect.call(instance, "convert");
            double lat = latLng.getField("latitude").getDouble(mapped), lon = latLng.getField("longitude").getDouble(mapped);
            for (Point p : points) if (distance(lat, lon, p.lat(), p.lon()) <= p.radius() + location.getAccuracy()) result.add(p.aid());
        } catch (Exception ignored) { /* No guessed coordinate conversion or stale geographic fallback. */ }
        return result;
    }
    private static double distance(double a, double b, double c, double d) {
        double x = Math.toRadians(c - a), y = Math.toRadians(d - b);
        double h = Math.sin(x / 2) * Math.sin(x / 2) + Math.cos(Math.toRadians(a)) * Math.cos(Math.toRadians(c)) * Math.sin(y / 2) * Math.sin(y / 2);
        return 12742000 * Math.asin(Math.sqrt(Math.min(1, h)));
    }
    private String hash(String value) throws Exception {
        if (identifierMac == null) { identifierMac = Mac.getInstance("HmacSHA256"); identifierMac.init(new SecretKeySpec(salt, "HmacSHA256")); }
        byte[] bytes = identifierMac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        return android.util.Base64.encodeToString(bytes, 0, 16, android.util.Base64.NO_WRAP);
    }
    private record CapturedFrame(SmartEngine.Frame frame, String measurement, Map<String,String> aliases,
                                 Map<String,String> measurements, Map<String,String> boundaryMeasurements,
                                 Map<String,Map<String,String>> rawDetails, int rawBudgetOmitted, String collectionTimeline,
                                 SmartEngine.Frame boundaryFrame) {}
    private static String elapsedClock(long at) {
        if (at < 0) return "未观察到";
        long millis = at % 1000;
        String padding = millis < 10 ? "00" : millis < 100 ? "0" : "";
        return at / 1000 + "." + padding + millis + "s";
    }
    private static String collectionTimeline(Bundle data) {
        return "请求=" + elapsedClock(data.getLong("activeRequestedAt", -1))
            + " / Wi-Fi请求=" + elapsedClock(data.getLong("wifiRequestedAt", -1))
            + " / Wi-Fi广播=" + elapsedClock(data.getLong("wifiBroadcastAt", -1))
            + " / Wi-Fi读取=" + elapsedClock(data.getLong("wifiReadAt", -1))
            + " / Wi-Fi可用扫描最新=" + elapsedClock(data.getLong("wifiNativeNewestAt", -1))
            + " / 过滤前时间范围=" + elapsedClock(data.getLong("wifiRawTimestampMin", -1))
                + "～" + elapsedClock(data.getLong("wifiRawTimestampMax", -1))
            + " / 读取起止=" + elapsedClock(data.getLong("wifiReadStartedAt", -1))
                + "～" + elapsedClock(data.getLong("wifiReadCompletedAt", -1))
            + " / 读取时钟elapsed/uptime=" + data.getLong("wifiClockElapsedAt", -1) + "/" + data.getLong("wifiClockUptimeAt", -1)
            + " / Wi-Fi采集{" + wifiCollectionState(data) + "}"
            + " / Wi-Fi系统路径=" + boundedDiagnostic(data.getString("wifiPlatformTrace", "未记录"), 256)
            + (data.getString("wifiPlatformPreviousTrace", "").isEmpty() ? ""
                : " / 先前请求回执=" + boundedDiagnostic(data.getString("wifiPlatformPreviousTrace"), 256))
            + " / BLE开始=" + elapsedClock(data.getLong("bleStartedAt", -1))
            + " / BLE首结果=" + elapsedClock(data.getLong("bleFirstResultAt", -1))
            + " / 基站请求=" + elapsedClock(data.getLong("cellRequestedAt", -1))
            + " / BLE范围=" + (!data.containsKey("bleLegacyOnly") ? "未观察到" : data.getBoolean("bleLegacyOnly") ? "legacy" : "含扩展广播");
    }
    private static String wifiSampleAge(SmartEngine.Frame captured) {
        java.util.LongSummaryStatistics stamps = captured.signals().keySet().stream().filter(key -> key.startsWith("w:"))
            .mapToLong(key -> captured.observed().getOrDefault(key, -1L)).filter(at -> at >= 0 && at <= captured.elapsed()).summaryStatistics();
        return stamps.getCount() == 0 ? "Wi-Fi记录时间=无" : "Wi-Fi记录时间=" + elapsedClock(stamps.getMin()) + "～" + elapsedClock(stamps.getMax())
            + " / HCI时最旧年龄=" + (captured.elapsed() - stamps.getMin()) + "ms";
    }
    private static String wifiCollectionState(Bundle data) {
        List<String> fields = new ArrayList<>();
        for (String key : List.of("wifiRequestState", "wifiObservationState")) {
            String label = key.equals("wifiRequestState") ? "请求结果" : "观察结果";
            fields.add(label + "=" + (data.get(key) instanceof String value ? boundedDiagnostic(value, 40) : "未记录"));
        }
        fields.add("调度=" + boundedDiagnostic(data.getString("wifiScheduling", "未记录"), 40));
        fields.add("广播更新=" + (data.get("wifiResultsUpdated") instanceof Boolean value ? value : "未记录"));
        Map<String,String> names = Map.of("wifiScanReceived", "读取", "wifiScanUsable", "保留", "wifiScanEligible", "有效",
            "wifiScanOmitted", "容量省略", "wifiFilteredStale", "时间过滤", "wifiFilteredInvalid", "无效过滤", "wifiFilteredWeak", "弱信号过滤");
        for (String key : List.of("wifiScanReceived", "wifiScanUsable", "wifiScanEligible", "wifiScanOmitted",
                "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak"))
            fields.add(names.get(key) + "=" + (data.get(key) instanceof Integer value ? value : "未记录"));
        for (String key : List.of("wifiFilteredExpired", "wifiFilteredFuture", "wifiFilteredNonpositive"))
            fields.add(RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.get(key) + "="
                + (data.get(key) instanceof Integer value ? value : "未记录"));
        return String.join("，", fields);
    }
    private static Set<String> sortedKeys(Bundle bundle) {
        Set<String> keys = new TreeSet<>();
        for (String key : bundle.keySet()) if (key != null) keys.add(key);
        return keys;
    }

    private static boolean validRadioKey(String raw) {
        return raw != null && raw.length() >= 3 && raw.length() <= 160 && raw.charAt(1) == ':'
            && "wbctrds".indexOf(raw.charAt(0)) >= 0;
    }
    private String radioKey(String raw) throws Exception {
        if (!validRadioKey(raw)) return "";
        // Addresses are case-insensitive; SSID spelling has its own case-sensitive hash domain.
        return raw.substring(0,2) + hash(raw.charAt(0) == 's' ? "ssid:" + raw.substring(2) : raw.substring(2).toLowerCase(Locale.ROOT));
    }
    private CapturedFrame capturePacket(Bundle data, Set<String> near, long cutoff) throws Exception {
        return capturePacket(data, near, cutoff, false);
    }
    private CapturedFrame capturePacket(Bundle data, Set<String> near, long cutoff, boolean causal) throws Exception {
        return capturePacket(data, near, cutoff, causal, locationAllowed());
    }
    private CapturedFrame capturePacket(Bundle data, Set<String> near, long cutoff, boolean causal, boolean allowLocation) throws Exception {
        if (!allowLocation) near = Set.of();
        Map<String,Integer> values = new HashMap<>(); Map<String,Long> times = new HashMap<>();
        Map<String,String> aliases = new HashMap<>();
        Map<String,String> measurements = new HashMap<>();
        Map<String,String> boundaryMeasurements = new HashMap<>();
        Map<String,Integer> expiredRadios = new HashMap<>();
        Map<String,Map<String,String>> originalDetails = new HashMap<>();
        Bundle suppliedDetails = data.getBundle("signalDetails");
        long at = data.getLong("at", -1);
        Bundle raw = data.getBundle("signals"), rawTimes = data.getBundle("signalTimes");
        Bundle batches = data.getBundle("signalMeasurements");
        Bundle sampled = data.getBundle("sampledSignals");
        boolean validPacketTime = at >= 0 && (causal ? at <= SystemClock.elapsedRealtime() : at <= cutoff)
            && cutoff - at <= 120000;
        if (raw != null && raw.size() <= 256 && validPacketTime) {
            for (String key : raw.keySet()) {
                if (!validRadioKey(key)) continue;
                int level = raw.getInt(key, 0);
                Object observedValue = rawTimes == null ? null : rawTimes.get(key);
                if (!(observedValue instanceof Long)) continue;
                long observed = (Long) observedValue;
                boolean validLevel = key.startsWith("t:") ? RadioIdentity.validCellDbm(level) : level >= -127 && level < 0;
                if (!validLevel || observed < 0 || observed > cutoff) continue;
                // Match Frame.current's existing radio TTL exactly. Missing clocks,
                // future/invalid signals and weak RSSI are not an expiry diagnosis.
                if (!SmartEngine.Frame.signalCurrent(key, observed, cutoff)) {
                    if (key.startsWith("w:") || key.startsWith("b:"))
                        expiredRadios.merge(key.startsWith("w:") ? "wifiExpiredCount" : "bleExpiredCount", 1, Integer::sum);
                    continue;
                }
                if (causal) {
                    Bundle receipts = data.getBundle("signalReceivedTimes");
                    Object receipt = receipts == null ? null : receipts.get(key);
                    if (!(receipt instanceof Long delivered) || delivered < observed
                            || delivered > data.getLong("causalReadAt", -1)
                            || delivered > data.getLong("contactHci", cutoff) + ContactEvidence.MAX_DELIVERY_MS) continue;
                }
                String hashed = radioKey(key);
                values.put(hashed, level); times.put(hashed, observed);
                String measurement = batches == null ? "" : batches.getString(key, "");
                measurements.put(hashed, !measurement.isEmpty() && measurement.length() <= 256 ? "m:" + hash(measurement) : "");
                Bundle detail = suppliedDetails == null ? null : suppliedDetails.getBundle(key);
                if (RawEnvironmentDetails.matches(detail, observed, measurement)) {
                    Map<String,String> fields = new LinkedHashMap<>(); int characters = 0;
                    for (String name : sortedKeys(detail)) {
                        if (name.equals("measurementId") || name.equals("sampledElapsed") || name.isBlank()
                                || name.length() > ObservationLedger.MAX_RAW_FIELD_NAME_CHARS) continue;
                        Object item = detail.get(name);
                        if (!(item instanceof String text) || text.length() > ObservationLedger.MAX_RAW_VALUE_CHARS
                                || fields.size() >= ObservationLedger.MAX_RAW_FIELDS
                                || characters + name.length() + text.length() > ObservationLedger.MAX_RAW_FEATURE_CHARS) continue;
                        fields.put(name, text); characters += name.length() + text.length();
                    }
                    if (!fields.isEmpty()) originalDetails.put(hashed, Map.copyOf(fields));
                }
                if (causal) {
                    Bundle receivedTimes = data.getBundle("signalReceivedTimes");
                    long delivered = receivedTimes == null ? -1 : receivedTimes.getLong(key, -1);
                    if (delivered > cutoff && delivered <= data.getLong("causalReadAt", -1)) {
                        Map<String,String> fields = new LinkedHashMap<>(originalDetails.getOrDefault(hashed, Map.of()));
                        fields.put("brokerReceivedElapsed", Long.toString(delivered));
                        fields.put("hciElapsed", Long.toString(cutoff));
                        originalDetails.put(hashed, Map.copyOf(fields));
                    }
                }
                // A connected-Wi-Fi heartbeat is useful context, but never an independent
                // radio sample for visit segmentation. Older collectors omit this proof.
                if (sampled != null && sampled.getBoolean(key) && !measurements.get(hashed).isEmpty()
                        && (key.startsWith("w:") || key.startsWith("b:")))
                    boundaryMeasurements.put(hashed, measurements.get(hashed));
            }
            Bundle wifi = data.getBundle("wifiAliases"), ble = data.getBundle("bleAliases");
            if (wifi != null && wifi.size() <= 64) for (String key : sortedKeys(wifi)) {
                String ssid = RadioIdentity.ssidValue(wifi.getString(key, ""));
                if (ssid.isEmpty() || ssid.length() > 64) continue;
                String ap = radioKey(key), shared = radioKey("s:" + ssid);
                if (!values.containsKey(ap)) continue;
                // A derived SSID remains one real observation: do not splice a stronger
                // old AP's RSSI onto another AP's newer time and measurement identity.
                boolean replace=!values.containsKey(shared) || times.get(ap)>times.get(shared)
                    || times.get(ap).equals(times.get(shared)) && values.get(ap)>values.get(shared);
                if(replace) {
                    values.put(shared,values.get(ap));times.put(shared,times.get(ap));
                    measurements.put(shared,measurements.getOrDefault(ap,""));
                }
            }
            if (ble != null && ble.size() <= 128) for (String rawMac : ble.keySet()) {
                String stable = ble.getString(rawMac, "");
                if (rawMac == null || !rawMac.startsWith("b:") || !(stable.startsWith("b:ibeacon:") || stable.startsWith("b:eddystone:"))) continue;
                String from = radioKey(rawMac), to = radioKey(stable);
                if (!from.isEmpty() && !to.isEmpty() && values.containsKey(to)) aliases.put(from,to);
            }
        }
        Map<String,Long> completeScans = new HashMap<>();
        Bundle completed = data.getBundle("completeScans");
        if (completed != null) for (String modality : List.of("w:", "b:")) {
            long finished = completed.getLong(modality, -1);
            if (finished >= 0 && cutoff >= finished && cutoff - finished <= 90000) completeScans.put(modality, finished);
        }
        if (values.size() > 127) {
            Set<String> retained = values.entrySet().stream().sorted(Comparator.<Map.Entry<String,Integer>>comparingInt(e ->
                e.getKey().startsWith("w:") || e.getKey().startsWith("b:") ? 0 : e.getKey().startsWith("s:") ? 2 : 1)
                .thenComparing(Comparator.comparingInt((Map.Entry<String,Integer> e) -> e.getValue()).reversed())
                .thenComparing(Map.Entry::getKey)).limit(127).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
            values.keySet().retainAll(retained); times.keySet().retainAll(retained); measurements.keySet().retainAll(retained);
        }
        SmartEngine.Frame captured = new SmartEngine.Frame(values, near, at,
            Calendar.getInstance().get(Calendar.HOUR_OF_DAY), times, completeScans).current(cutoff);
        if (validPacketTime) {
            Map<String,String> fix = captureLocation(data, cutoff, causal, allowLocation);
            if (!fix.isEmpty()) originalDetails.put(ObservationLedger.LOCATION_RAW_KEY, fix);
            if (!causal) {
                Map<String,String> collection = captureAcquisition(data, cutoff, expiredRadios);
                if (!collection.isEmpty()) originalDetails.put(RadioAcquisition.RAW_KEY, collection);
            }
        }
        // A cached reply is the same measurement regardless of Binder receipt/refresh count.
        measurements.keySet().retainAll(captured.signals().keySet());
        boundaryMeasurements.keySet().retainAll(captured.signals().keySet());
        ObservationLedger.RawDetailsFit fitted = ObservationLedger.fitRawDetailsDetailed(atObservation(captured, cutoff), originalDetails);
        SmartEngine.Frame boundaryFrame = captureBoundaryFrame(data, captured, boundaryMeasurements, cutoff);
        return new CapturedFrame(captured, measurements.values().stream().noneMatch(id -> !id.isEmpty()) ? ""
            : measurementToken(measurements), Map.copyOf(aliases), Map.copyOf(measurements), Map.copyOf(boundaryMeasurements),
                fitted.details(), fitted.omittedRows(), collectionTimeline(data), boundaryFrame);
    }
    /** Visit boundaries may use the native scan covered by a newer connection row.
     * Copy the whole acquisition so a heartbeat cannot supply its RSSI or time. */
    private SmartEngine.Frame captureBoundaryFrame(Bundle data, SmartEngine.Frame current,
            Map<String,String> boundaryMeasurements, long cutoff) throws Exception {
        Bundle witness = data.getBundle("wifiScanWitness");
        if (witness == null || witness.size() != 6 || !(witness.get("key") instanceof String key)
                || !key.startsWith("w:") || !RadioIdentity.wifiKey(key.substring(2)).equals(key)
                || !(witness.get("level") instanceof Integer level) || level < -95 || level >= 0
                || !(witness.get("observedAt") instanceof Long at) || at <= 0 || at > cutoff || cutoff - at > 90000
                || !(witness.get("measurement") instanceof String id) || id.isBlank() || id.length() > 256
                || !(witness.get("details") instanceof Bundle row) || !(witness.get("ssid") instanceof String)) return current;
        Bundle sampled = data.getBundle("sampledSignals");
        String hashed = radioKey(key);
        if (sampled == null || sampled.getBoolean(key) || !current.signals().containsKey(hashed)
                || current.observed().getOrDefault(hashed, -1L) <= at
                || !RawEnvironmentDetails.matches(row, at, id) || !"scan".equals(row.getString("source"))) return current;
        Map<String,Integer> values = new HashMap<>(current.signals()); Map<String,Long> times = new HashMap<>(current.observed());
        values.put(hashed, level); times.put(hashed, at); boundaryMeasurements.put(hashed, "m:" + hash(id));
        return new SmartEngine.Frame(values, current.near(), current.elapsed(), current.hour(), times, current.completeScans());
    }
    private static Map<String,String> captureAcquisition(Bundle data, long cutoff) {
        return captureAcquisition(data, cutoff, Map.of());
    }
    private static Map<String,String> captureAcquisition(Bundle data, long cutoff, Map<String,Integer> expiredRadios) {
        if (!(data.get("receivedAt") instanceof Long received) || received < 0 || received > cutoff) return Map.of();
        Map<String,String> row = new HashMap<>(); row.put("snapshotAt", Long.toString(received));
        for (String key : List.of("wifiObservationState", "bleObservationState"))
            if (data.get(key) instanceof String value) row.put(key.equals("wifiObservationState") ? "wifiState" : "bleState", value);
        // The latest request outcome is independent of the platform observation.
        // Initial idle carries no request outcome and must not invalidate the snapshot.
        if (data.get("wifiRequestState") instanceof String request
                && Set.of("accepted", "rejected", "denied", "failed", "unavailable", "disabled").contains(request))
            row.put("wifiRequestState", request);
        if (Boolean.TRUE.equals(data.get("cellInProgress"))) row.put("cellState", "pending");
        expiredRadios.forEach((key,value) -> row.put(key, Integer.toString(value)));
        for (String key : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) {
            Object value = data.get(key);
            if (value instanceof Integer || value instanceof Long) row.put(key, value.toString());
            else if (value instanceof String text && !text.isBlank() && text.length() <= RadioAcquisition.MAX_TEXT_CHARS
                    && text.codePoints().noneMatch(Character::isISOControl)) row.put(key, text);
        }
        for (String key : List.of("wifiScanReceived", "wifiScanUsable", "bleWindowCount", "cellReceived", "cellCount",
                "cellStale", "cellInvalid", "cellWeak", "cellUnsupported", "wifiScanEligible", "wifiScanOmitted",
                "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak"))
            if (data.get(key) instanceof Integer value) row.put(key, Integer.toString(value));
        for (String key : List.of("wifiError", "wifiConnectionError", "wifiRequestError", "bleError", "cellStatus", "cellListener", "collectorSession"))
            if (data.get(key) instanceof String value && !value.isBlank() && value.length() <= 256
                    && value.codePoints().noneMatch(Character::isISOControl)) row.put(key, value);
        try { return RadioAcquisition.validate(new SmartEngine.Frame(Map.of(), Set.of(), cutoff, 0), row); }
        catch (IllegalArgumentException malformed) { return Map.of(); }
    }
    /** Archive the actual acquisition independently of nearby-card matching. No fix becomes a model signal. */
    private Map<String,String> captureLocation(Bundle data, long cutoff, boolean causal) {
        return captureLocation(data, cutoff, causal, locationAllowed());
    }
    private Map<String,String> captureLocation(Bundle data, long cutoff, boolean causal, boolean allowed) {
        if (!allowed || !data.getBoolean("locationEnabled")) return Map.of();
        try {
            Location fix = data.getParcelable("location", Location.class);
            long readAt = SystemClock.elapsedRealtime();
            if (fix == null || !fix.hasAccuracy() || fix.isMock()) return Map.of();
            long received = data.getLong(causal ? "locationReceivedAt" : "receivedAt", -1);
            long upper = causal ? data.getLong("causalReadAt", -1) : cutoff;
            if (received < 0 || received > upper || upper > readAt) return Map.of();
            Map<String,String> fields = new LinkedHashMap<>();
            fields.put("latitude", Double.toString(fix.getLatitude())); fields.put("longitude", Double.toString(fix.getLongitude()));
            fields.put("accuracy", Float.toString(fix.getAccuracy())); fields.put("provider", fix.getProvider());
            fields.put("sampledElapsedNanos", Long.toString(fix.getElapsedRealtimeNanos()));
            fields.put("receivedElapsed", Long.toString(received)); fields.put("isMock", "false");
            // The ledger owns the exact same strict schema during capture, restoration and disk reads.
            SmartEngine.Frame boundary = new SmartEngine.Frame(Map.of(), Set.of(), cutoff, 0);
            return ObservationLedger.fitRawDetails(boundary, Map.of(ObservationLedger.LOCATION_RAW_KEY, fields))
                .getOrDefault(ObservationLedger.LOCATION_RAW_KEY, Map.of());
        } catch (RuntimeException invalid) { return Map.of(); }
    }
    /** Keep matching scalar facts and the independently timed location fix; neither creates a model feature. */
    private static Map<String,Map<String,String>> detailsFor(Map<String,Map<String,String>> details, SmartEngine.Frame captured) {
        return ObservationLedger.fitRawDetails(captured, details);
    }
    private String measurementToken(Map<String,String> measurements) {
        try { return "m:" + hash(new TreeMap<>(measurements).toString()); }
        catch (Exception invalid) { return ""; }
    }
    private Map<String,String> measurementMap(Map<String,String> saved, SmartEngine.Frame captured, long cutoff) {
        Map<String,String> result = new HashMap<>(saved); result.keySet().retainAll(captured.signals().keySet());
        if (!readerMeasurement.isEmpty() && observedReaderAt >= 0 && observedReaderAt <= cutoff) try {
            String key = "r:" + hash(observedReader);
            if (captured.signals().containsKey(key)) result.put(key, "r:" + hash(readerMeasurement));
        } catch (Exception ignored) { /* Missing identity never becomes a fresh measurement. */ }
        // Every real feature has an explicit entry, including unknown IDs. A new packet
        // without per-feature provenance supplies explicitly unknown acquisition IDs.
        for (String key : captured.signals().keySet()) result.putIfAbsent(key, "");
        return Map.copyOf(result);
    }
    private void remapLearningSignals(Map<String,String> aliases) {
        daily.remapSignals(aliases); observations.remapSignals(aliases); visits.remapSignals(aliases);
    }
    private Bundle decisionStatus(String message) {
        Bundle b = new Bundle(status); b.putBoolean("enabled", enabled); b.putString("message", message);
        b.putString("quickCardMode", quickMode.name());
        b.putBoolean("systemLocationEnabled", systemLocationEnabled);
        b.putBoolean("locationEnabled", locationEnabled && !modeChangePending);
        b.putString("reason", decision.reason()); b.putInt("samples", engine.samples.size()); b.putInt("trips", engine.trips.size());
        StringBuilder ranking = new StringBuilder();
        for (SmartEngine.Rank rank : decision.ranks()) {
            String name = cards.stream().filter(c -> c.aid().equals(rank.aid())).map(SmartEngine.Card::name).findFirst().orElse("卡片");
            ranking.append(name).append(" ").append(Math.round(rank.score())).append("：");
            if (!rank.reason().isBlank()) ranking.append(rank.reason()).append("；");
            ranking.append(daily.describe(rank.aid(), frame, wallClock.getAsLong())).append("\n");
        }
        b.putString("ranking", ranking.toString());
        return b;
    }
    private void publishRadio(String message) {
        // Radio freshness changes do not change the saved learning catalog.
        if (radioCatalogDirty) publish(message);
        else status = decisionStatus(message);
    }
    private void publish(String message) {
        Bundle b = decisionStatus(message);
        b.putString("decisionTrace", String.join("\n", decisionTrace));
        b.putString("learningTrace", String.join("\n", learningTrace));
        putLearningOverview(b);
        b.putLong("learningGeneration", learningDataGeneration);
        b.putBoolean("learningClearPending", pendingReaderClear >= 0);
        b.putBoolean("learningPending", pendingLearning != null);
        MemoryPolicy.Counts memory = MemoryPolicy.counts(engine.samples, wallClock.getAsLong());
        b.putInt("unsettledSamples", (int) memory.weak());
        b.putLong("associationPresenceUpdates",associationPresenceUpdates);
        b.putInt("associationSamples", (int)engine.samples.stream().filter(s -> MemoryPolicy.trialEvidence(s)
            && MemoryPolicy.usable(s,wallClock.getAsLong())).count());
        b.putInt("settledSamples", (int) (memory.active() + memory.dormant()));
        b.putInt("radioAssociations",(int)engine.samples.stream().filter(s -> MemoryPolicy.usable(s,wallClock.getAsLong())
            && s.signals().keySet().stream().anyMatch(k -> k.startsWith("w:") || k.startsWith("b:")))
            .map(s -> s.aid()+":"+s.identity().contactId()).distinct().count());
        b.putInt("dormantSamples", (int) memory.dormant());
        long pendingWall = wallClock.getAsLong();
        b.putInt("pendingGroups", daily.sceneGroups(pendingWall));
        b.putLong("missingLearningContext", daily.missingContext(pendingWall));
        b.putInt("observedVisits", observations.visits.size());
        b.putLong("predictedVisits", observations.visits.stream().filter(ObservationLedger.Visit::predicted).count());
        b.putLong("corroboratedVisits", observations.corroborated(pendingWall));
        b.putInt("autoSamples", autoSamples); b.putInt("inferredSamples", inferredSamples); b.putInt("tentative", (int) daily.activePending(pendingWall));
        Map<String, Integer> pendingSources = new TreeMap<>();
        for (DailyLearning.Observation pending : daily.tentative)
            if (MemoryPolicy.observationActive(pending.wall(), pendingWall))
                pendingSources.merge(pending.identity().origin().name(), 1, Integer::sum);
        b.putString("pendingSources", pendingSources.toString());
        b.putString("persistenceStatus", persistenceReport());
        b.putString("calibrationStatus", calibrationMessage);
        b.putString("calibrationMode", "NOT_APPLICABLE"); b.putInt("calibrationEvaluations", 0);
        b.putInt("calibrationWins", 0); b.putInt("calibrationHarms", 0);
        if (!calibrationContext.isEmpty()) {
            SelectionCalibration.Status calibrationState = calibration.status(calibrationContext, wallClock.getAsLong());
            b.putString("calibrationMode", calibrationState.mode().name());
            b.putInt("calibrationEvaluations", calibrationState.evaluations());
            b.putInt("calibrationWins", calibrationState.wins()); b.putInt("calibrationHarms", calibrationState.harms());
        }
        var sceneSnapshot = engine.sceneMemory.snapshot();
        b.putInt("matureScenes",sceneSnapshot.entries().size());
        b.putLong("sceneEvictions",sceneSnapshot.evictions());
        b.putInt("directedSamples", (int)engine.samples.stream().filter(SmartEngine.Sample::directed).count());
        b.putLong("modelWrites", modelWrites); b.putLong("modelWriteSkips", modelWriteSkips);
        b.putLong("calibrationSerializations", calibrationSerializations); b.putLong("calibrationWriteSkips", calibrationWriteSkips);
        b.putLong("rfOnCount", rfOnCount); b.putLong("rfOffCount", rfOffCount); b.putLong("transactionCount", transactionCount);
        b.putLong("readerCalls", readerCalls); b.putLong("simpleSwitches", simpleSwitches);
        b.putBoolean("simpleTap", simpleTap); b.putString("lastSwitch", lastSwitch);
        b.putLong("acceptedFields", acceptedFields); b.putLong("choiceAttempts", choiceAttempts); b.putString("lastAttempt", lastAttempt);
        b.putLong("mergedScenes", mergedScenes); b.putLong("mergedChoices", mergedChoices);
        b.putLong("duplicateExchanges", duplicateExchanges); b.putLong("nativeHciCount", nativeHciCount);
        b.putLong("refLearning", referenceLearning); b.putLong("refRejected", referenceRejected);
        b.putString("refLearningReason", referenceLearningReason);
        b.putString("effectiveChoice", effectiveChoice);
        b.putLong("suppressedRfPopups", suppressedRfPopups);
        b.putLong("keptAutomaticPopups", keptAutomaticPopups); b.putString("popupDecision", popupDecision);
        b.putString("actualAid", actual); b.putString("retryReason", explorer.continuityReason());
        b.putString("learning", dailyMessage + " · 重试合并 " + learningContinuations);
        b.putString("exploration", explorer.reason() + " · 恢复轮 " + explorer.recoveryRounds()); b.putInt("attempts", explorer.attempts()); status = b;
        radioCatalogDirty = false;
    }
    private boolean resetPriorLearningFormat(JSONObject model) throws JSONException {
        if (model != null) {
            Object version = model.opt("version");
            if (!(version instanceof Integer n) || n <= 0 || n > LearningPersistence.VERSION)
                throw new JSONException("Unrecognized model version");
            if (n == LearningPersistence.VERSION) return false;
        }
        String empty = LearningPersistence.write(new LearningPersistence.Data(List.of(),List.of(),List.of(),List.of(),0,0));
        // SelectionSourceStore can publish a live selection on the activation worker during startup.
        synchronized (SelectionSourceStore.class) {
            Map<String,?> stored = prefs.getAll();
            Map<String,Object> previous = new HashMap<>();
            for (String name : List.of("model", "calibration_v2", "learning_generation", "salt", SelectionSourceStore.KEY))
                previous.put(name, stored.get(name));
            long generation = prefs.getLong("learning_generation", 0);
            if (generation < 0 || generation == Long.MAX_VALUE) throw new JSONException("Invalid learning generation");
            SharedPreferences.Editor update=prefs.edit().putString("model",empty).remove("calibration_v2")
                .putLong("learning_generation", generation + 1);
            if(prefs.getString("salt","").isEmpty()) {
                byte[] initialSalt=new byte[32]; new SecureRandom().nextBytes(initialSalt);
                update.putString("salt",android.util.Base64.encodeToString(initialSalt,2));
            }
            String source=prefs.getString(SelectionSourceStore.KEY,"");
            // Do not remove an already-written current execution during asynchronous startup.
            if(!source.isEmpty()) {
                try {
                    Object version=LearningPersistence.parseModelObject(source).opt("version");
                    if(version instanceof Integer n && n > 0 && n < LearningPersistence.VERSION) update.remove(SelectionSourceStore.KEY);
                } catch(JSONException invalidSource) { /* Unknown damage is CORRUPT, never an absent PASSIVE source. */ }
            }
            try {
                if (update.commit()) return true;
            } catch (RuntimeException failed) {
                restoreClearPreferenceCache(previous); throw failed;
            }
            restoreClearPreferenceCache(previous);
            throw new JSONException("Failed to initialize learning storage");
        }
    }
    private void load() {
        readerReferenceGeneration = readerReferenceRevision = -1;
        readerReferencePublisher = ""; readerReferencePublisherStarted = -1;
        suspendReaderReferenceAuthority();
        JSONObject model;
        boolean resetFormat;
        String key;
        String encodedCalibration;
        try {
            key = prefs.getString("salt", "");
            encodedCalibration = prefs.getString("calibration_v2", "");
            learningDataGeneration = prefs.getLong("learning_generation", 0);
            pendingReaderClear = prefs.getLong("reader_clear_target", -1);
            minimumReaderGeneration = prefs.getLong("reader_min_generation", -1);
            String encoded = prefs.getString("model", null);
            if (encoded == null && (learningDataGeneration != 0 || !encodedCalibration.isEmpty()))
                throw new JSONException("Missing model for existing learning data");
            model = encoded == null ? null : LearningPersistence.parseModelObject(encoded);
            boolean previous = model != null;
            boolean initialized = resetPriorLearningFormat(model);
            resetFormat = initialized && previous;
            if (initialized) {
                model = LearningPersistence.parseModelObject(prefs.getString("model", ""));
                learningDataGeneration = prefs.getLong("learning_generation", 0);
                key = prefs.getString("salt", "");
                encodedCalibration = "";
            }
        } catch (JSONException | RuntimeException invalid) {
            modelReadBlocked = calibrationReadBlocked = true;
            persistenceStatus = "学习存储格式无法确认，已暂停写入";
            loadSelectionSource(); return;
        }
        reconciledProtocolWithdrawals.clear(); referenceReconciliationDirty = false;
        if (key.isEmpty()) {
            salt = new byte[32]; new SecureRandom().nextBytes(salt);
            if (!prefs.getString("model", "{}").equals("{}") || !prefs.getString("calibration_v2", "").isEmpty()) {
                modelReadBlocked = calibrationReadBlocked = true;
                persistenceStatus = "历史标识盐缺失，保留原模型；未把新标识混入旧学习"; loadSelectionSource(); return;
            }
            if (!prefs.edit().putString("salt", android.util.Base64.encodeToString(salt, 2)).commit()) {
                modelReadBlocked = calibrationReadBlocked = true; persistenceStatus = "标识盐无法保存，暂停持久化以免产生不可复用特征";
            }
        } else {
            try { salt = android.util.Base64.decode(key, 2); if (salt.length != 32) throw new IllegalArgumentException(); }
            catch (IllegalArgumentException broken) {
                modelReadBlocked = calibrationReadBlocked = true; persistenceStatus = "历史标识盐损坏，保留原始学习数据"; loadSelectionSource(); return;
            }
        }
        identifierMac = null;
        try {
            LearningPersistence.ReadResult decoded = LearningPersistence.decodeModel(model);
            LearningPersistence.Data data = decoded.data();
            for (SmartEngine.Sample sample : data.samples()) if (!engine.samples.contains(sample)) engine.samples.add(sample);
            for (SmartEngine.Trip trip : data.trips()) if (!engine.trips.contains(trip)) engine.trips.add(trip);
            for (DailyLearning.Observation observation : data.pending()) if (!daily.tentative.contains(observation)) daily.tentative.add(observation);
            for (ObservationLedger.Visit visit : data.visits()) {
                if (!observations.visits.contains(visit)) observations.visits.add(visit);
                if (!visit.isActive()) daily.revokeObservation(visit.aid(), visit.learningIdentity());
            }
            autoSamples = data.automatic(); inferredSamples = data.inferred();
            engine.sceneMemory.restore(data.scenes()); engine.rebuildSceneMemory();
            // Live execution may beat asynchronous disk loading. Never overwrite its source.
            VisitTracker.State live = visits.snapshot();
            if (live.contact().isEmpty() && live.episode().isEmpty())
                visits.restore(data.tracker(), SystemClock.elapsedRealtime(), wallClock.getAsLong());
            persistenceStatus = (resetFormat ? "旧学习及派生记忆已删除，使用新格式 " : "学习存储已恢复 · 格式 ") + LearningPersistence.VERSION
                + (decoded.rejectedRows() == 0 && decoded.overflowRows() == 0 ? ""
                : "；隔离损坏行 " + decoded.rejectedRows() + "，超额行 " + decoded.overflowRows());
        } catch (JSONException invalid) {
            // Leave the original payload intact. Malformed current envelopes cannot supply learning evidence.
            modelReadBlocked = true; persistenceStatus = "历史模型格式异常，原文已保留；本次不覆盖该存储";
        }
        if (!encodedCalibration.isEmpty()) try {
            CalibrationPersistence.restore(calibration, encodedCalibration); persistedCalibration = encodedCalibration;
            persistedCalibrationState = calibration.snapshot();
        } catch (JSONException invalid) {
            // A rejected policy has no reusable weights. Do not let an old/incomplete
            // calibration keep all future current-format feedback from being saved.
            try { calibrationReadBlocked = !prefs.edit().remove("calibration_v2").commit(); }
            catch (RuntimeException failed) { calibrationReadBlocked = true; }
            if (!calibrationReadBlocked) { persistedCalibration = ""; persistedCalibrationState = null; }
            persistenceStatus += calibrationReadBlocked ? "；无效校准记录清理失败" : "；不符合当前格式的校准已丢弃重建";
        }
        loadSelectionSource();
        quarantineLegacyAssociations();
        persisted = modelSnapshot();
        if (!modelReadBlocked && !currentAssociationPolicy()) save();
        refreshProtocolHistory();
        long wall = wallClock.getAsLong();
        synchronizeDaily(wall);
        List<DailyLearning.Observation> promoted = daily.reconcile(wall);
        for (DailyLearning.Observation observation : promoted) {
            engine.learn(observation.aid(), observation.frame(), observation.wall(), true, false, true, observation.identity());
        }
        if (!promoted.isEmpty()) {
            synchronizeDaily(wall);
            dailyMessage = "当前格式独立观察复核 " + promoted.size() + " 条（非门控成功）"; save();
        }
    }
    private void loadSelectionSource() {
        SelectionSourceStore.LoadResult loaded = SelectionSourceStore.load(prefs);
        if (loaded.status() == SelectionSourceStore.Status.ABSENT) return;
        long elapsed = SystemClock.elapsedRealtime(), wall = wallClock.getAsLong();
        if (loaded.status() == SelectionSourceStore.Status.CORRUPT) {
            visits.selected(visits.snapshot().selectedAid(), UUID.randomUUID().toString(), EvidenceIdentity.Origin.UNATTRIBUTED, elapsed, wall);
            persistenceSourceStatus = "选择来源损坏，保留未归因状态"; return;
        }
        VisitTracker.State durable = loaded.state(), current = visits.snapshot();
        boolean comparable = !current.clock().bootId().isEmpty() && current.clock().bootId().equals(durable.clock().bootId())
            && clockComparable(current.clock(), elapsed, wall) && clockComparable(durable.clock(), elapsed, wall);
        if (comparable && current.clock().elapsed() > durable.clock().elapsed()) return;
        if (current.selectedAid().isEmpty() || comparable && durable.clock().elapsed() > current.clock().elapsed()
                || current.equals(durable)) { visits.restore(durable, elapsed, wall); return; }
        // No reliable ordering: retain the stronger restriction, never invent a clean passive origin.
        if (durable.origin() == EvidenceIdentity.Origin.MODEL || durable.origin() == EvidenceIdentity.Origin.EXPLORATION
                || durable.origin() == EvidenceIdentity.Origin.UNATTRIBUTED) visits.restore(durable, elapsed, wall);
        else if (!current.origin().equals(durable.origin()) || !current.selectedAid().equals(durable.selectedAid()))
            visits.selected(current.selectedAid(), UUID.randomUUID().toString(), EvidenceIdentity.Origin.UNATTRIBUTED, elapsed, wall);
    }
    private static boolean clockComparable(VisitTracker.ClockStamp clock, long elapsed, long wall) {
        if (clock.elapsed() < 0 || clock.elapsed() > elapsed || clock.wall() < 0 || wall < 0) return false;
        double drift = ((double) wall - clock.wall()) - ((double) elapsed - clock.elapsed());
        return Math.abs(drift) <= 5000;
    }
    private void quarantineLegacyAssociations() {
        if (currentAssociationPolicy()) return;
        captureLearningSamples();
        for (var row : List.copyOf(observations.visits)) if (row.isActive() && !row.trusted()
                && row.learningIdentity().origin()==EvidenceIdentity.Origin.ASSOCIATION) {
            engine.revokeObservation(row.aid(),row.learningIdentity()); daily.revokeObservation(row.aid(),row.learningIdentity());
            observations.revoke(row.recordId(),row.revision(),"旧版未知交换关联缺少停滞复核，已停用并保留原记录",wallClock.getAsLong());
        }
        for (var sample : List.copyOf(engine.samples)) if (sample.identity().origin()==EvidenceIdentity.Origin.ASSOCIATION) {
            engine.revokeObservation(sample.aid(),sample.identity()); daily.revokeObservation(sample.aid(),sample.identity());
        }
        daily.tentative.removeIf(row -> row.identity().origin()==EvidenceIdentity.Origin.ASSOCIATION);
    }
    private String persistenceReport() {
        List<String> states = new ArrayList<>();
        for (String state : List.of(persistenceStatus, persistenceSaveStatus, persistenceSourceStatus))
            if (!state.isEmpty()) states.add(state);
        return String.join("；", states);
    }
    private boolean save() {
        if (modelReadBlocked || calibrationReadBlocked || prefs == null) return false;
        String stage = "快照生成";
        try {
            LearningPersistence.Data state = modelSnapshot();
            SelectionCalibration.Snapshot policy = calibration.snapshot();
            boolean modelChanged = !state.equals(persisted) || prefs.getLong("learning_generation", 0) != learningDataGeneration
                || !currentAssociationPolicy();
            boolean policyChanged = !policy.equals(persistedCalibrationState);
            if (!modelChanged) modelWriteSkips++;
            if (!policyChanged) calibrationWriteSkips++;
            if (!modelChanged && !policyChanged) {
                if (persistenceSaveFailed) persistenceSaveStatus = "学习及校准与已保存状态一致";
                persistenceSaveFailed = false; return true;
            }
            // Validate both payloads before a single durable transaction. A revoked
            // sample and its calibration feedback must never commit separately.
            stage = "学习序列化";
            String encoded = modelChanged ? LearningPersistence.write(state) : null;
            stage = "校准序列化";
            String encodedPolicy = policyChanged ? CalibrationPersistence.encode(policy) : persistedCalibration;
            if (policyChanged) calibrationSerializations++;
            stage = "持久化提交";
            android.content.SharedPreferences.Editor edit = prefs.edit();
            if (modelChanged) edit.putString("model", encoded).putLong("learning_generation", learningDataGeneration).putInt("association_policy",1);
            if (policyChanged) edit.putString("calibration_v2", encodedPolicy);
            if (!edit.commit()) {
                persistenceSaveFailed = true; persistenceSaveStatus = "学习及校准写入未完成，稍后重试 · 持久化提交"; return false;
            }
            if (modelChanged) { persisted = state; modelWrites++; }
            if (policyChanged) { persistedCalibration = encodedPolicy; persistedCalibrationState = policy; }
            persistenceSaveFailed = false;
            persistenceSaveStatus = "学习及校准已保存 · 格式 " + LearningPersistence.VERSION;
            return true;
        } catch (JSONException | RuntimeException invalid) {
            persistenceSaveFailed = true;
            String detail = invalid instanceof LearningPersistence.WriteException failure
                ? failure.code() + " @ " + failure.path() : invalid.getClass().getSimpleName();
            persistenceSaveStatus = "学习及校准保存失败 · " + stage + " · " + detail
                + (stage.equals("持久化提交") ? "；提交结果未确认" : "；原存储未覆盖"); return false;
        }
    }
    private boolean currentAssociationPolicy() {
        try { return prefs.getInt("association_policy", 0) == 1; }
        catch (ClassCastException invalid) { return false; }
    }
    void close() {
        HandlerThread ending;
        synchronized (this) {
            SwipePage oldPage = swipePage;
            swipePage = null; fieldHandler.removeCallbacks(refreshPage);
            if (oldPage != null) {
                if (Looper.myLooper() == Looper.getMainLooper()) oldPage.release();
                else fieldHandler.post(oldPage::release);
            }
            if (modeReadTask != null) fieldHandler.removeCallbacks(modeReadTask);
            modeReadTask = null; modeChangePending = true; modeDecisionReady = false;
            cancelFieldOff();
            cancelCandidateRetry();
            cancelRefresh();
            notices.close();
            // Reload retires the gate before closing; queued work will not run after this point.
            if (prefs != null && salt != null) { save(); persistVisitSource(); }
            closed = true; enabled = false; readerHelper = null; deliveryAid = ""; explicitOutcomes.clear(); parsedProofs.clear();
            invalidatePopupEvidence();
            synchronized (nativeProofs) { nativeProofs.clear(); }
            explorer.reset(); identifierMac = null; sites.clear();
            if (learningWake != null && learningWake.isHeld()) learningWake.release(); learningWake = null;
            if (worker == null) return;
            try { context.unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) {}
            unsubscribeRadio();
            worker.removeCallbacksAndMessages(null); ending = thread; worker = null;
            if (ending != null) ending.quitSafely();
        }
        try { if (ending != null) ending.join(1500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
