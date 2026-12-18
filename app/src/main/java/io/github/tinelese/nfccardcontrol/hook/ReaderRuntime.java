package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import java.lang.reflect.Field;
import org.json.*;

/** Event-driven NFC-process adapter. Uses protocol events and a bounded correction window; no raw APDU or UID collection. */
final class ReaderRuntime {
    final ReloadGate gate = new ReloadGate();
    private final ClassLoader loader;
    private Context context;
    private boolean enabled;
    private long checked = -1;
    private long predictedAt = -1;
    private String predictedAid = "";
    private long generation;
    private long diagnosticGeneration, diagnosticClearedAt = -1;
    private void clearDiagnosticHistory(Bundle config) {
        long next = config.getLong("diagnosticGeneration", 0);
        if (next <= diagnosticGeneration) return;
        diagnosticGeneration = next; diagnosticClearedAt = SystemClock.elapsedRealtime();
        contactTrace.clear(); requestDecisionTrace.clear(); traceSession = -1;
        // Keep recognition, HCI pairing, active learning and current decisions intact.
        // The contact that straddles this boundary must not rebuild its old summary.
        publishedAt = -1;
    }
    private long pauseRevision = -1, observationFloor = -1;
    private Set<String> accessAids = Set.of();
    private long pendingSerial, hciEvents, pendingAt;
    /** Diagnostics only. These counters never grant a target or a learning lease. */
    private static final class HciCounts {
        long received, accepted, paired, outsideAccess, stale, executionRejected;
        String summary() {
            return "收/接/配=" + received + "/" + accepted + "/" + paired
                + "，拒卡/旧时/执行=" + outsideAccess + "/" + stale + "/" + executionRejected;
        }
    }
    private final HciCounts totalHci = new HciCounts();
    private HciCounts contactHci = new HciCounts();
    private long diagnosticTargetHci = -1, diagnosticPairedHci = -1;
    private long contactLastHciAt = -1, contactAcceptedHciAt = -1;
    private String contactLastHciAid = "", contactLastHciResult = "";
    private String contactAcceptedHciAid = "", hciClearReason = "";
    private final LinkedHashSet<String> handledRejections = new LinkedHashSet<>();
    private String pendingAid = "";
    private List<ReaderProfileMatcher.Event> pendingData = List.of();
    private boolean pendingPredicted, pendingTargetHci;
    private boolean pendingTrialOnly;
    private record Presence(String aid,String contact,long session,long generation,long wall,Set<String> templates) {}
    private Presence pendingPresence;
    private Runnable presenceTask;
    private long presenceUpdates;
    private boolean pendingLocalAssociation, pendingTrialAdvice;
    private String pendingTrialExecutionId = "";
    private String pendingTrialDiagnostic = "";
    private final List<ReaderProfileMatcher.Profile> observedProfiles = new ArrayList<>();
    private Handler pendingHandler;
    private Runnable pendingTask;
    private PowerManager.WakeLock learningWakeLock;
    private boolean rawFieldOn;
    private long rawOffAt = -1, physicalSession, nativeFieldAt = -1;
    private long mergedFieldEvents, staleFieldEvents;
    private record ContactStart(String session, long at) {}
    private final ArrayDeque<ContactStart> contactStarts = new ArrayDeque<>();
    private long contactHistorySince = SystemClock.elapsedRealtime(), contactHistoryEvictedThrough = -1;
    private long learnedPhysicalSession = -1;
    private long pendingPhysicalSession = -1, mergedLearningContacts;
    private final List<ReaderProfileMatcher.Profile> profiles = new ArrayList<>();
    static final int MEMORY_SCHEMA = 8;
    private final ReaderLearningHistory learningHistory = new ReaderLearningHistory();
    private final LinkedHashSet<String> blockedLearningContacts = new LinkedHashSet<>();
    private ContentObserver learningControlObserver;
    private Runnable learningControlTask;
    private final long readerLearningStarted = SystemClock.elapsedRealtimeNanos();
    private long readerLearningKnownRevision = -1;
    private boolean publisherAccepted;
    private long readerClearTarget = -1;
    private int readerClearRetries;
    private Runnable readerClearRetryTask;
    private long learnedRowsRevision = -1;
    private ArrayList<Bundle> learnedRowsCache = new ArrayList<>();
    private record EncodedHistory(List<ReaderLearningHistory.Row> rows, String json) {}
    private final Map<String,EncodedHistory> encodedHistory = new HashMap<>();
    private long discardedProtocolRows;
    private record EncodedProfiles(List<ReaderProfileMatcher.Profile> rows, String json) {}
    private final Map<String,EncodedProfiles> encodedProfiles = new HashMap<>();
    private long protocolEncodingBuilds, protocolEncodingHits;
    private String protocolStorage = "尚未读取协议记忆";
    private long matches, observations, trialMatches;
    private long publishedAt = -1;
    private String publishedResult = "";
    private final NativeReaderObservations extraObservations = new NativeReaderObservations();
    private final java.util.concurrent.atomic.AtomicInteger extraQueued = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicLong extraDropped = new java.util.concurrent.atomic.AtomicLong();
    private String extraHooks = "额外入口尚未检查";
    private Runnable extraFlushTask;
    private boolean extraDirty;
    private long extraChecked = -1;
    private boolean extraEnabled;
    private String result = "等待读卡器特征";
    private HandlerThread nativeThread;
    private Handler nativeWorker;
    private String hookContract = "", featureState = "未知", initState = "等待初始化";
    private long nativeOn, nativeOff, nativeVendor, nativeLx, nativeMalformed;
    private final java.util.concurrent.atomic.AtomicLong unrelatedVendor = new java.util.concurrent.atomic.AtomicLong();
    private long nativeMeasurement;
    private String nativeMeasurementId = "";
    private String associationMeasurementId = "";
    private static final int MEASUREMENT_FINGERPRINT_LIMIT = 4096;
    private final Set<Long> measurementFingerprints = new HashSet<>();
    private boolean measurementAdmissionClosed;
    private record CommandBatch(List<ReaderProfileMatcher.Event> events, long received, String measurement) {}
    private final ArrayDeque<CommandBatch> commandBatches = new ArrayDeque<>();
    private record ClosedReplay(List<ReaderProfileMatcher.Event> data, long firstAt, long measuredAt,
                                String measurement, long session) {}
    private final RequestTrace replayRequestTrace = new RequestTrace();
    private ClosedReplay closedReplay;
    private long replayFirstAt = -1, replayMeasuredAt = -1;
    private String replayMeasurement = "";
    private long nativeStarted = -1, nativeLastAt = -1;
    private long firstPollAt = -1, firstPollMicros = -1;
    private long discoveryFloorAt = -1, discoveryOfferedAt = -1;
    private final PostHciPolling postHciPolling = new PostHciPolling();
    private final Set<String> stalledAids = new HashSet<>();
    private String stalledAid = "";
    private long notifiedStalledHciAt = -1;
    private void stalledExchange(long at) {
        String aid = contactAcceptedHciAid;
        if (aid.isEmpty() || contactAcceptedHciAt < nativeStarted || contactAcceptedHciAt < executionAt) return;
        stalledAid = aid;
        if (stalledAids.add(aid)) {
            List<ReaderProfileMatcher.Event> request = aid.equals(pendingAid) ? pendingData : associationTrace.snapshot();
            boolean changed=false;
            for (var profile : List.copyOf(observedProfiles))
                if (profile.trialEligible() && aid.equals(profile.aid())
                        && !Set.of(EvidenceIdentity.Origin.MANUAL,EvidenceIdentity.Origin.NATIVE_RESULT).contains(profile.origin())
                        && ReaderProfileMatcher.sameTrialProtocol(request,profile.events()))
                    changed |= withdrawProfile("observedProfiles",profile,"本次交换后持续寻卡未进展，撤销相同请求的未确认试用");
            if (changed) {
                try { save(); } catch (JSONException failed) { protocolStorage="停滞关联已停用，持久化待重试"; }
                if (aid.equals(candidateTrialAid)) publishCandidate("",at);
            }
            if (aid.equals(pendingAid)) cancelPending();
            associationStatus = "交换后持续寻卡未进展，撤销本次目标关联";
        }
        // Learning withdrawal belongs to the contact. The Provider's stall proof
        // belongs to a particular HCI and is cleared on every accepted exchange.
        if (notifiedStalledHciAt != contactAcceptedHciAt) {
            event("STALLED", aid, at);
            notifiedStalledHciAt = contactAcceptedHciAt;
        }
    }
    private int repeatedRequest, completedCycles;
    private long firstCycleAt = -1, firstCycleMicros = -1, firstOfferAt = -1;
    private boolean twoCleanCycles;
    // Unknown RX metadata can recur before or after the request. It never opens
    // a trial. Only the same position and kind in two completed cycles can be
    // recognized as part of that contact's already observed retry sequence.
    private long cycleMetadata, previousCycleMetadata, recurringMetadata;
    private boolean sawPoll, waitingForRepoll, purePolling, discoveryBlocked, discoveryOffered;
    private String discoveryStatus = "等待寻卡";
    private void pauseDiscovery(long at) {
        if (discoveryOffered) { discoveryOffered = false; event("DISCOVERY","end",at); }
    }
    private void endDiscovery(long at) { discoveryBlocked = true; postHciPolling.clear(); pauseDiscovery(at); }
    private void restartDiscovery(long at, String reason) { restartDiscovery(at, reason, false); }
    private void restartDiscovery(long at, String reason, boolean consumed) {
        // The execution notice precedes the daemon call. Its own boundary must not
        // revoke that call's final admission. Fresh RX/HCI still withdraws the grant.
        boolean wasPure = purePolling; String stalled = stalledAid;
        long offeredAt = discoveryOfferedAt;
        if (!consumed) pauseDiscovery(at);
        firstPollAt = firstPollMicros = -1; discoveryFloorAt = at; discoveryOfferedAt = -1;
        cycleMetadata = previousCycleMetadata = recurringMetadata = 0;
        repeatedRequest = completedCycles = 0; sawPoll = waitingForRepoll = false;
        firstCycleAt = firstCycleMicros = -1; twoCleanCycles = false;
        purePolling = true; discoveryBlocked = false; discoveryStatus = reason;
        postHciPolling.clear(); stalledAid = "";
        if (consumed) { purePolling = wasPure; stalledAid = stalled; discoveryOfferedAt = offeredAt; }
    }
    private void stopDiscovery(String reason,long at) {
        // Revoke this incomplete sequence. Only a new, independently measured
        // set of full cycles can grant another lease in the same contact.
        restartDiscovery(at, reason + "，重新观察");
    }
    private long observeDiscovery(List<ReaderProfileMatcher.Event> events,long at) {
        // nativeVendor already pairs delayed batches with the current contact.
        // Account for measured RX during a short OFF; offerDiscovery still requires ON.
        if (discoveryBlocked || events.isEmpty() || at < discoveryFloorAt) return -1;
        long last = nativeClockLast;
        long latestPollMicros = -1;
        for (var e : events) {
            if (firstPollAt < 0 && e.kind() == 16) { last = e.micros(); continue; }
            if (e.micros() < last) { stopDiscovery("控制器时钟回退",at); return -1; }
            long previous = last;
            last = e.micros();
            // Controller field markers delimit a retry phase; a short RF gap is
            // not a new physical contact or proof of acceptance.
            if (e.kind() == 16 || e.kind() == 17) continue;
            // TX and activation metadata do not identify the reader request.
            // Require a new reader poll between identical full request shapes.
            if (e.kind() == 8 || e.kind() == 24 || e.kind() == 12) {
                if (discoveryOffered && purePolling) { stopDiscovery("寻卡后出现激活或发送",at); return -1; }
                purePolling = false; continue;
            }
            if (!NativeLx.hasKnownReceivedTechnology(e)) {
                boolean opaqueRx = (e.kind() == 9 || e.kind() == 25) && e.command() == 0
                    && e.technology() >= 100 && e.technology() <= 115;
                if (opaqueRx) {
                    int offset = e.technology() - 100 + (e.kind() == 25 ? 16 : 0) + (waitingForRepoll ? 32 : 0);
                    long shape = 1L << offset;
                    if (!discoveryOffered || !purePolling && (recurringMetadata & shape) != 0) {
                        purePolling = false;
                        if (sawPoll || waitingForRepoll) cycleMetadata |= shape;
                        continue;
                    }
                }
                stopDiscovery("后续协议阶段待判定 kind=" + e.kind() + " tech=" + e.technology(),at);
                return -1;
            }
            int command = e.command();
            if (command == 0x26 || command == 0x52) {
                if (last == previous) continue;
                if (firstPollAt < 0) { firstPollAt = at; firstPollMicros = last; }
                if (waitingForRepoll) {
                    completedCycles++;
                    if (completedCycles == 1) {
                        firstCycleAt = at; firstCycleMicros = last;
                    } else if (completedCycles == 2 && previousCycleMetadata == 0 && cycleMetadata == 0) {
                        twoCleanCycles = at - firstCycleAt >= 600 && last - firstCycleMicros >= 600_000;
                    }
                    recurringMetadata = previousCycleMetadata & cycleMetadata;
                    previousCycleMetadata = cycleMetadata;
                    waitingForRepoll = false;
                }
                cycleMetadata = 0;
                sawPoll = true;
                latestPollMicros = last;
            } else if (ProtocolFeatures.requestShape(command) && (repeatedRequest == 0 || command == repeatedRequest)) {
                if (discoveryOffered && repeatedRequest == 0) { stopDiscovery("寻卡后协议已有进展",at); return -1; }
                purePolling = false;
                repeatedRequest = command;
                if (sawPoll && last > previous) { waitingForRepoll = true; sawPoll = false; }
            } else if (command == 0x50) {
                // Decoded ISO14443-A HALT ends selection of this card. It cannot
                // grant a trial: a fresh poll after a full request still owns it.
                if (purePolling) pauseDiscovery(at);
                purePolling = false;
            } else { stopDiscovery("出现不同的读卡请求",at); return -1; }
        }
        return latestPollMicros;
    }
    private void offerDiscovery(long at, long latestPollMicros) {
        boolean stalled = !stalledAid.isEmpty() && postHciPolling.ready(at);
        long span = purePolling ? 1000 : 600;
        if (stalled) {
            if (!rawFieldOn || at-nativeStarted>30000 || latestPollMicros<0
                    || discoveryOfferedAt>=0 && at-discoveryOfferedAt<200
                    || !candidateScores.isEmpty() || !candidateRequestConflicts.isEmpty()) return;
            discoveryOffered=true; discoveryOfferedAt=at;
            discoveryStatus="HCI后持续寻卡无进展，撤销旧学习并原地试用";
            event("DISCOVERY","stalled",at); return;
        }
        if (discoveryBlocked || !rawFieldOn || firstPollAt < 0 || at-nativeStarted > 30000
                || discoveryOffered && (purePolling || at-discoveryOfferedAt < 600)
                || at-firstPollAt < span || latestPollMicros-firstPollMicros < span * 1000
                || !candidateScores.isEmpty() || !candidateRequestConflicts.isEmpty()) return;
        if (!purePolling && (!sawPoll || completedCycles < 3 && !(accessAids.size() == 2 && twoCleanCycles))) return;
        discoveryOffered = true; discoveryOfferedAt = at;
        discoveryStatus = purePolling ? "持续寻卡已提交" : "同一请求重发后重新寻卡，已提交";
        event("DISCOVERY",purePolling ? "open" : "repeat",at);
    }
    private long nativeHciAt = -1, nativeHciSession = -1, candidateRevision, candidatePublishedAt = -1, publishedRequestEpoch = -1;
    private long publishedRequestObservedAt = -1;
    private long nativeAcceptedHciAt = -1;
    private final String ingressId = UUID.randomUUID().toString();
    private record Use(String aid, List<ReaderProfileMatcher.Event> data, long at, String session) {}
    private final ArrayDeque<Use> recentUses = new ArrayDeque<>();
    private long sceneEventsMerged, pairingRejected;
    private final List<ReaderProfileMatcher.Event> nativeEvents = new ArrayList<>();
    private final ProtocolTrace protocolTrace = new ProtocolTrace();
    private final RequestTrace associationTrace = new RequestTrace();
    /** Exact ingress phases for qualification. Similarity's retained best/tail
     * windows insert synthetic separators and must never certify completeness. */
    static final class RequestTrace {
        private final TraceWindow raw = new TraceWindow(), commands = new TraceWindow();
        private boolean commandsObserved, accessObserved;
        private long lastMicros = -1;
        void clear() { raw.clear(); commands.clear(); commandsObserved = accessObserved = false; lastMicros = -1; }
        boolean add(ReaderProfileMatcher.Event event) {
            boolean reset = lastMicros >= 0 && event.micros() < lastMicros;
            boolean access = ProtocolFeatures.requestShape(event.command()) || ProtocolFeatures.accessCommand(event.command());
            // After an access request, public polling and card responses cannot
            // renew its target-pairing age. Opaque-only contacts retain their own
            // metadata measurement clock until decoded commands become available.
            boolean measured = event.command() != 0 ? access || !accessObserved
                : !commandsObserved && event.kind() != 16 && event.kind() != 17;
            lastMicros = event.micros();
            raw.add(event);
            if (event.command() != 0) commandsObserved = true;
            accessObserved |= access;
            if (event.command() != 0 || event.kind() == 16 || event.kind() == 17) commands.add(event);
            else if (reset) {
                // A clock reset observed only in a response is still a real boundary
                // for the reader commands on either side of that response.
                commands.add(new ReaderProfileMatcher.Event(100, 16, event.micros()));
            }
            return measured;
        }
        List<ReaderProfileMatcher.Event> snapshot() {
            // Response/activation traffic cannot exhaust the budget for a known
            // request. Keep its exact command order and every real phase boundary;
            // opaque-only contacts retain the existing bounded metadata view.
            return commandsObserved ? commands.snapshot() : raw.snapshot();
        }
    }
    private static final class TraceWindow {
        private final List<ReaderProfileMatcher.Event> events = new ArrayList<>();
        private long lastMicros = -1;
        private boolean truncated;
        void clear() { events.clear(); lastMicros = -1; truncated = false; }
        void add(ReaderProfileMatcher.Event event) {
            long gap = lastMicros < 0 ? -1 : event.micros() - lastMicros;
            boolean boundary = event.kind() == 16 || event.kind() == 17
                || lastMicros >= 0 && event.micros() < lastMicros;
            // An over-capacity phase cannot become a shorter, apparently complete
            // request. Only a real ingress boundary starts a certifiable phase again.
            if (boundary && (truncated || events.size() >= 60)) { events.clear(); truncated = false; }
            lastMicros = event.micros();
            if (truncated) return;
            // Keep the real first and last RX of a run of identical public polls.
            // Both adjacent access intervals survive; access requests are never folded.
            int size = events.size();
            if (!boundary && gap > 0 && gap <= 1000000 && size >= 2
                    && samePublicPoll(events.get(size - 1), event)
                    && samePublicPoll(events.get(size - 2), event)
                    && events.get(size - 2).micros() < events.get(size - 1).micros()
                    && events.get(size - 1).micros() < event.micros()
                    && event.micros() - events.get(size - 2).micros() <= 1000000) {
                events.set(size - 1, event); return;
            }
            if (events.size() >= 60) {
                if (!compactPublicPolls()) { truncated = true; return; }
            }
            events.add(event);
        }
        private boolean compactPublicPolls() {
            // Remove only interior packets from an actually repeated public-poll run.
            // Its first and last receive times remain real observations; access frames
            // and the relative order of every retained event remain untouched.
            for (int i = 1; i < events.size() - 1; i++) {
                ReaderProfileMatcher.Event current = events.get(i);
                if (!isPublicPoll(current)) continue;
                int start = i;
                while (start > 0 && samePublicPoll(events.get(start - 1), current)
                        && events.get(start - 1).micros() < events.get(start).micros()
                        && current.micros() - events.get(start - 1).micros() <= 1000000) start--;
                int end = i;
                while (end + 1 < events.size() && samePublicPoll(events.get(end + 1), current)
                        && events.get(end).micros() < events.get(end + 1).micros()
                        && events.get(end + 1).micros() - events.get(start).micros() <= 1000000) end++;
                if (end - start < 2) continue;
                // Keep run endpoints so the surrounding request retains measured time.
                events.subList(start + 1, end).clear();
                return true;
            }
            return false;
        }
        private static boolean isPublicPoll(ReaderProfileMatcher.Event event) {
            return (event.kind() == 9 || event.kind() == 25)
                && (event.command() == 0x26 || event.command() == 0x52);
        }
        private static boolean samePublicPoll(ReaderProfileMatcher.Event a, ReaderProfileMatcher.Event b) {
            return (a.kind() == 9 || a.kind() == 25) && (b.kind() == 9 || b.kind() == 25)
                && publicPollTechnology(a) == publicPollTechnology(b) && a.command() == b.command()
                && (a.command() == 0x26 || a.command() == 0x52);
        }
        private static int publicPollTechnology(ReaderProfileMatcher.Event event) {
            return event.technology() == 101 || event.technology() == 103 ? 1 : event.technology();
        }
        List<ReaderProfileMatcher.Event> snapshot() { return truncated ? List.of() : List.copyOf(events); }
    }
    private final RequestTrace requestTrace = new RequestTrace();
    private List<ReaderProfileMatcher.Event> qualifiedRequest = List.of();
    private String qualifiedRequestAid = "";
    private boolean qualifiedFirstRequestUnit;
    private Set<String> qualifiedRequestEligible = Set.of();
    private String qualifiedRequestExecution = "";
    private Set<String> candidateRequestConflicts = Set.of(), candidateConflictEligible = Set.of();
    private long candidateConflictAt = -1, requestEvidenceAt = -1;
    private List<ReaderProfileMatcher.Event> requestEvidence = List.of();
    private boolean requestPositiveRevoked, conflictPhaseBoundaryPending;
    private long requestEpoch, requestQualifiedAt = -1, requestObservedAt = -1;
    private boolean requestInvalidated;
    private ReaderProfileMatcher.RequestDecision requestDecision;
    private long requestDecisionAt = -1;
    private static final int REQUEST_TRACE_ENTRY_LIMIT = 1800, REQUEST_TRACE_TOTAL_LIMIT = 4096;
    private final ArrayDeque<String> requestDecisionTrace = new ArrayDeque<>();
    private ReaderProfileMatcher.RequestDecision lastTracedRequestDecision;
    private String lastTracedRequestStructure = "";
    /** Diagnostics only: an execution reset does not prove an earlier qualification. */
    private boolean contactRequestQualified;
    private final RequestTrace trialTrace = new RequestTrace();
    private long trialLastAt=-1, trialClockFloor=-1;
    private String trialMeasurementId="", associationStatus="尚无关联请求";
    /** A real RF/clock boundary closes a request; it does not undo its measurement.
     * Keep one complete exploration phase until its asynchronously delivered HCI.
     * This can create only an unconfirmed trial, never an independent label. */
    private record ClosedTrial(List<ReaderProfileMatcher.Event> data, long measuredAt,
                               String measurement, String execution, long session) {}
    private ClosedTrial closedTrial;
    private long associationCutoff = -1, associationLastAt = -1;
    private long nativeClockLast = -1;
    private boolean associationFirstBatch, associationAwaitPhase, associationControlled;
    private String executionId = "", executionAid = "", executionSession = "", executionSource = "";
    private String executionStage = "started";
    private String executionEpoch = "", executionNoticeEpoch = "";
    private long executionSequence = -1, executionNoticeSequence = -1;
    private String boundExecutionSession = "";
    private long executionAt = -1, executionNoticeAt = -1;
    private final Map<String,Long> revokedExecutions = new LinkedHashMap<>();
    private record VisitSource(String aid, String origin, String episode, long at, String epoch, long sequence, long orderAt) {}
    private final Map<String,VisitSource> visitSources = new LinkedHashMap<>();
    private final List<ReaderProfileMatcher.Profile> scenes = new ArrayList<>();
    private String nativeScene = "", nativeHciAid = "";
    private Map<String,Integer> candidateScores = Map.of();
    private boolean candidateEvidenceReady, candidateRequestComplete;
    private String candidateTrialAid = "";
    private String matchDetail = "尚无特征";
    private long contactFeatures, contactRejected, firstCandidateAt = -1;
    private final ArrayDeque<String> contactTrace = new ArrayDeque<>();
    private long traceSession = -1;
    private long nativeSceneAt = -1;
    private Object nativeReader = new Object();
    ReaderRuntime(ClassLoader loader) { this.loader=loader; }
    void startNative(String contract) {
        hookContract = contract;
        nativeThread = new HandlerThread("NfcReaderEvidence"); nativeThread.start();
        nativeWorker = new Handler(nativeThread.getLooper());
        nativePost(() -> bootstrapNative(0));
    }
    private void bootstrapNative(int attempt) {
        enabled(); publish();
        if ((context == null || "初始化完成".equals(initState) && !publisherAccepted)
                && attempt < 12 && nativeWorker != null)
            nativeWorker.postDelayed(() -> nativePost(() -> bootstrapNative(attempt + 1)), 1000);
    }
    private void registerLearningControl() {
        if (learningControlObserver != null || context == null || nativeWorker == null) return;
        ContentObserver observer = new ContentObserver(nativeWorker) {
            @Override public void onChange(boolean selfChange) {
                Handler owner = nativeWorker;
                if (owner == null || learningControlTask != null) return;
                learningControlTask = () -> {
                    learningControlTask = null;
                    if (!gate.enter()) return;
                    try { checked = -1; enabled(); publish(true); }
                    catch (Exception failure) { result = "原生观察异常：" + failure.getClass().getSimpleName(); publish(); }
                    finally { gate.leave(); }
                };
                if (!owner.post(learningControlTask)) learningControlTask = null;
            }
        };
        context.getContentResolver().registerContentObserver(Uri.parse("content://" + EnvironmentProvider.AUTHORITY
            + "/reader-learning"), false, observer);
        learningControlObserver = observer;
    }
    private Bundle learningPublisherIdentity() {
        Bundle identity = new Bundle(); identity.putString("readerLearningEpoch", ingressId);
        identity.putLong("readerLearningStarted", readerLearningStarted);
        identity.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA); return identity;
    }
    private void nativePost(Runnable work) {
        Handler worker = nativeWorker;
        if (worker == null) return;
        worker.post(() -> {
            if (!gate.enter()) return;
            try { work.run(); } catch (Exception e) { result = "原生观察异常：" + e.getClass().getSimpleName(); publish(); }
            finally { gate.leave(); }
        });
    }
    void extraHooks(String contract) { extraHooks = contract; }
    /** Optional diagnostics have a separate bounded queue and cannot change reader results. */
    private void extraPost(Runnable work) {
        Handler worker = nativeWorker; if (worker == null) return;
        if (extraQueued.incrementAndGet() > 32) { extraQueued.decrementAndGet(); extraDropped.incrementAndGet(); return; }
        if (!worker.post(() -> {
            try {
                if (!gate.enter()) return;
                try {
                    if (!extraEnabled(false)) return;
                    try { work.run(); } catch (RuntimeException malformed) { extraObservations.malformed(); }
                    scheduleExtraFlush();
                } finally { gate.leave(); }
            } finally { extraQueued.decrementAndGet(); }
        })) extraQueued.decrementAndGet();
    }
    /** Optional diagnostics never reconcile execution, profiles, rejections or RF state. */
    private boolean extraEnabled(boolean refresh) {
        if (!initState.equals("初始化完成")) return false;
        long now = SystemClock.elapsedRealtime();
        if (!refresh && extraChecked >= 0 && now >= extraChecked && now - extraChecked < 250) return extraEnabled;
        extraChecked = now; extraEnabled = false;
        if (context == null) return false;
        try {
            Bundle config = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerEnabled", null, null);
            extraEnabled = config != null && config.getBoolean("enabled", false);
        } catch (RuntimeException unavailable) { /* Drop optional diagnostics without altering core evidence. */ }
        return extraEnabled;
    }
    void nativeEeAction(int nfcee, int trigger, byte[] aid, byte[] data, long at) {
        boolean invalid = aid != null && aid.length > NativeReaderObservations.MAX_AID
            || data != null && data.length > NativeReaderObservations.MAX_DATA;
        byte[] copiedAid = invalid || aid == null ? null : aid.clone(), copiedData = invalid || data == null ? null : data.clone();
        extraPost(() -> {
            if (invalid) extraObservations.malformed();
            else extraObservations.eeAction(nfcee, trigger, copiedAid, copiedData, physicalSession, at, SystemClock.elapsedRealtime(), accessAids);
        });
    }
    void nativeSeSelected(int type, int value, byte[] aid, long at) {
        boolean invalid = aid != null && aid.length > NativeReaderObservations.MAX_AID;
        byte[] copiedAid = invalid || aid == null ? null : aid.clone();
        extraPost(() -> {
            if (invalid) extraObservations.malformed();
            else extraObservations.selected(type, value, copiedAid, physicalSession, at, SystemClock.elapsedRealtime(), accessAids);
        });
    }
    void nativePollingFrames(int length, byte[] packet, long at) {
        boolean invalid = packet != null && packet.length > NativeReaderObservations.MAX_POLLING_PACKET;
        byte[] copied = invalid || packet == null ? null : packet.clone();
        extraPost(() -> {
            if (invalid) extraObservations.malformed();
            else extraObservations.polling(length, copied, physicalSession, at, SystemClock.elapsedRealtime());
        });
    }
    private void scheduleExtraFlush() {
        extraDirty = true;
        if (extraFlushTask != null || nativeWorker == null) return;
        extraFlushTask = () -> {
            extraFlushTask = null;
            if (!gate.enter()) return;
            try {
                if (extraDirty && extraEnabled(true)) publish(true);
                else extraDirty = false;
            } finally { gate.leave(); }
        };
        long delay = publishedAt < 0 ? 1 : Math.max(1, 1000 - Math.max(0, SystemClock.elapsedRealtime() - publishedAt));
        if (!nativeWorker.postDelayed(extraFlushTask, delay)) extraFlushTask = null;
    }
    void nativeField(boolean on, long at) { nativePost(() -> {
        if (!enabled()) { publish(); return; }
        if (at < observationFloor) return;
        if (on) nativeOn++; else nativeOff++;
        if (at < nativeFieldAt) { staleFieldEvents++; return; }
        boolean duplicate = nativeFieldAt >= 0 && rawFieldOn == on;
        nativeFieldAt = at;
        // Repeated OFF notifications are not a new departure. Moving rawOffAt here
        // would postpone learning forever on readers which keep reporting OFF.
        // ON remains a recovery signal if the wallet resubscribed or its first
        // bridge delivery failed while the device stayed in the same RF contact.
        if (duplicate && !on) { mergedFieldEvents++; return; }
        if (on) {
            if (!rawFieldOn && (rawOffAt < 0 || at - rawOffAt >= TapExplorer.MIN_OFF_MS)) {
                if (pendingTask != null) {
                    mergedLearningContacts++;
                    associationStatus = "重新靠近，已取消上次待存关联；未提交";
                    cancelPending();
                    snapshotContact();
                } else {
                    snapshotContact();
                    cancelPending();
                }
                physicalSession++; contactFeatures = contactRejected = 0; firstCandidateAt = firstOfferAt = -1;
                restartDiscovery(at, "等待寻卡");
                resetHciDiagnostics(); stalledAids.clear();
                candidateScores = Map.of(); candidateEvidenceReady = false; candidateRequestComplete = false; candidateTrialAid = ""; matchDetail = "尚无特征";
                resetRequestQualification(false);
                nativeStarted = at; nativeEvents.clear(); protocolTrace.clear(); nativeReader = new Object();
                associationTrace.clear(); associationCutoff = at; associationLastAt = -1;
                trialTrace.clear(); trialLastAt=-1; trialClockFloor=-1; trialMeasurementId=""; closedTrial=null; associationStatus="等待本次协议与目标交换";
                associationMeasurementId = "";
                nativeClockLast = -1; associationFirstBatch = associationAwaitPhase = associationControlled = false;
                nativeMeasurementId = ""; measurementFingerprints.clear();
                measurementAdmissionClosed = false; commandBatches.clear(); clearReplayRequest();
                nativeScene = ""; nativeHciAid = ""; nativeHciAt = -1; nativeHciSession = -1; nativeAcceptedHciAt = -1;
                candidateRevision = 0; candidatePublishedAt = -1; publishedRequestEpoch = publishedRequestObservedAt = -1;
                predictedAid = ""; predictedAt = -1;
                contactStarts.addLast(new ContactStart(sessionKey(), at));
                while (contactStarts.size() > 96) contactHistoryEvictedThrough = contactStarts.removeFirst().at();
                bindExecutionToContact();
            }
            rawFieldOn = true;
        } else { rawFieldOn = false; rawOffAt = at; scheduleAssociation(); schedulePresence(); }
        event(on ? "RF_ON" : "RF_OFF", "", at); publish();
    }); }
    void nativeTransaction(byte[] aidBytes, long at) {
        nativeTransaction(aidBytes, null, at);
    }
    void nativeTransaction(byte[] aidBytes, byte[] payload, long at) {
        int aidLength = aidBytes == null ? 0 : aidBytes.length;
        byte[] copy = aidBytes == null || aidBytes.length > 32 ? new byte[0] : aidBytes.clone();
        String fingerprint = HciFingerprint.of(copy,payload);
        nativePost(() -> {
            // HCI is a transaction boundary: do not use a one-second cached execution
            // snapshot. Otherwise its later delivery can erase the target we just saw.
            checked = -1;
            if (!enabled()) { publish(); return; }
            if (at < observationFloor) return;
            hciEvents++; String aid = Contract.hex(copy);
            totalHci.received++; contactHci.received++;
            contactLastHciAt = at;
            contactLastHciAid = accessAids.contains(aid) ? aid : "AID长度=" + aidLength;
            if (!accessAids.contains(aid)) {
                totalHci.outsideAccess++; contactHci.outsideAccess++; contactLastHciResult = "不在普通卡集合";
                result = "原生HCI卡片不在普通门禁集合"; publish(); return;
            }
            // A phase can clear its paired HCI while keeping a frozen observation.
            // Keep accepted ordering for the whole RF contact, independent of that phase.
            if (at < nativeStarted || at < nativeAcceptedHciAt) {
                totalHci.stale++; contactHci.stale++;
                contactLastHciResult = at < nativeStarted ? "早于本次接触" : "早于已接收HCI";
                pairingRejected++; result = "迟到HCI早于当前感应或已接收交换，保留当前关联"; publish(); return;
            }
            boolean hadRequest = ProtocolFeatures.hasRequestShape(associationTrace.snapshot())
                || ProtocolFeatures.hasRequestShape(nativeEvents);
            // Unknown HCI withdraws the old lease, but new post-HCI request
            // cycles may qualify again. It never confirms a gate result.
            restartDiscovery(at, "HCI结果未知，等待新的完整重试周期");
            if (executionApplies(sessionKey()) && (at < executionAt || !aid.equals(executionAid))) {
                totalHci.executionRejected++; contactHci.executionRejected++;
                contactLastHciResult = at < executionAt ? "早于执行边界" : "执行目标不符";
                pairingRejected++; event("HCI", aid, at, fingerprint);
                result = "HCI不属于本次执行目标或早于执行边界，仅保留交换观察"; publish(); return;
            }
            if (!nativeHciAid.isEmpty() && !nativeHciAid.equals(aid)) {
                // Preserve only reader command classes across a card change, separated from the new epoch.
                protocolTrace.readerCommandsOnly();
                nativeEvents.clear(); nativeEvents.addAll(protocolTrace.snapshot());
                nativeLastAt = -1; nativeReader = new Object(); cancelPending();
                associationTrace.clear(); associationCutoff = at; associationLastAt = -1;
                associationMeasurementId = "";
                associationFirstBatch = associationAwaitPhase = associationControlled = true;
                resetRequestQualification(true);
                candidateScores = Map.of(); candidateEvidenceReady = false; candidateRequestComplete = false; matchDetail = "换卡后的新协议阶段，保留命令观察"; publishCandidate("", at, true);
            }
            nativeHciAid = aid; nativeHciAt = at; nativeHciSession = physicalSession; nativeAcceptedHciAt = at;
            totalHci.accepted++; contactHci.accepted++; diagnosticTargetHci = hciEvents;
            contactAcceptedHciAid = aid; contactAcceptedHciAt = at; contactLastHciResult = "目标已接收";
            postHciPolling.arm(at,nativeClockLast,hadRequest,accessAids.size() == 2);
            notifiedStalledHciAt = -1;
            String reference = nativeExplicitReference(aid, at);
            event("HCI", aid, at, fingerprint, reference,
                reference.isEmpty() ? -1 : associationLastAt, reference.isEmpty() ? "" : associationMeasurementId);
            nativeAssociate(at); capturePresence(at); publish();
        });
    }
    void nativeVendor(int length, byte[] payload, long at) {
        if (NativeLx.unrelated(length, payload)) { unrelatedVendor.incrementAndGet(); return; }
        byte[] copy = payload == null || payload.length > 4096 ? null : payload.clone();
        nativePost(() -> {
            if (!enabled()) { publish(); return; }
            if (at < observationFloor) return;
            nativeVendor++;
            NativeLx.Batch batch = NativeLx.parse(length, copy);
            if (batch.malformed()) { endDiscovery(at); nativeMalformed++; result = "原生厂商数据长度异常，已丢弃"; publish(); return; }
            if (!batch.recognized()) { publish(); return; }
            if (batch.events().isEmpty()) { publish(); return; }
            if (nativeStarted < 0 || at < nativeStarted || at - nativeStarted > 30000
                    || !rawFieldOn && (rawOffAt < 0 || at - rawOffAt > TapExplorer.MIN_OFF_MS)) {
                pairingRejected++; contactRejected++; result = "厂商特征不在有效感应窗口，未配对"; publish(); return;
            }
            if (measurementAdmissionClosed) { publish(); return; }
            // A repeated controller batch is not a new clock boundary or a lease
            // renewal. Keep the current measurement instead of replaying old data.
            long fingerprint = measurementFingerprint(batch.events());
            if (measurementFingerprints.contains(fingerprint)) { publish(); return; }
            if (measurementFingerprints.size() == MEASUREMENT_FINGERPRINT_LIMIT) {
                endDiscovery(at);
                // Keep the per-contact replay set complete. Once its fixed memory
                // budget is exhausted, stop admitting measurements for this contact.
                measurementAdmissionClosed = true;
                cancelPending(); associationTrace.clear(); trialTrace.clear(); closedTrial=null; clearReplayRequest();
                associationLastAt = trialLastAt = -1;
                result = "本接触测量去重预算已满，后续候选与学习更新已关闭";
                resetRequestQualification(true);
                candidateScores = Map.of(); candidateEvidenceReady = false;
                candidateRequestComplete = false; candidateTrialAid = "";
                matchDetail = result;
                publishCandidate("", at, true, true);
                publish(); return;
            }
            measurementFingerprints.add(fingerprint);
            long latestPollMicros = observeDiscovery(batch.events(),at);
            if (postHciPolling.observe(batch.events(),at)) stalledExchange(at);
            nativeMeasurementId = ingressId + ":" + (++nativeMeasurement);
            List<ReaderProfileMatcher.Event> replay = new ArrayList<>(); long replayClock = nativeClockLast;
            for (var event : batch.events()) {
                boolean marker = event.kind() == 16 || event.kind() == 17;
                // Capture real clock boundaries before omitting response metadata.
                // A rollback visible only in TX must survive delayed execution replay.
                if (!marker && replayClock >= 0 && event.micros() < replayClock)
                    replay.add(new ReaderProfileMatcher.Event(100, 16, event.micros()));
                if (event.command() != 0 || marker) replay.add(event);
                replayClock = event.micros();
            }
            rememberCommandBatch(replay, at, nativeMeasurementId);
            if (!qualifiedRequestAid.isEmpty()) {
                if (at < requestObservedAt || at - requestObservedAt > 1500)
                    revokeQualifiedRequest("原始RX时间失效", at, batch.events());
                else if (qualifiedFirstRequestUnit && !qualifiedRequestExecution.isEmpty()
                        && batch.events().stream().anyMatch(e -> ProtocolFeatures.requestShape(e.command())))
                    // Execution clears the assembly boundary. Do not let quarantined
                    // post-switch requests silently inherit the old first-unit lease.
                    revokeQualifiedRequest("首请求试用已执行，后续RX需重新核对", at, batch.events());
                else {
                    // ST kind 12 is card activation metadata, not a newly received
                    // reader request. Its technology cannot contradict the decoded
                    // RX that owns this capability. Keep the whole batch below for
                    // real clock/phase and learning boundaries. The matcher also
                    // requires a classified RX technology: ST raw value 4 is
                    // unknown, not a reader competing with the preceding A request.
                    // Neither opaque RX, TX nor activation metadata renews time.
                    List<ReaderProfileMatcher.Event> received = batch.events().stream()
                        .filter(e -> e.kind() == 9 || e.kind() == 25).collect(java.util.stream.Collectors.toList());
                    if (!ReaderProfileMatcher.compatibleRequestUpdate(received, qualifiedRequest))
                        revokeQualifiedRequest("新RX技术或请求内容矛盾", at, received);
                }
            }
            boolean quarantine = at >= associationCutoff && associationFirstBatch && !batch.events().isEmpty();
            if (quarantine) associationFirstBatch = false;
            boolean requestAdded = false;
            for (var event : batch.events()) {
                boolean boundary = event.kind() == 16 || event.kind() == 17
                    || nativeClockLast >= 0 && event.micros() < nativeClockLast;
                if (boundary && !candidateRequestConflicts.isEmpty()) conflictPhaseBoundaryPending = true;
                if (conflictPhaseBoundaryPending && event.command() != 0) {
                    requestTrace.clear(); conflictPhaseBoundaryPending = false;
                }
                // Freeze before consuming the boundary. A complete request and its
                // closing marker may share one vendor callback; waiting until the
                // end of the batch would erase the request before it can pair.
                if (boundary && associationControlled && !nativeHciAid.isEmpty()
                        && (pendingTask == null || !pendingData.equals(associationTrace.snapshot()))) nativeAssociate(at);
                if (at >= executionAt && executionApplies(sessionKey()) && "exploration".equals(executionSource)) {
                    if (boundary) closeTrialPhase();
                    if (event.command()!=0 && event.micros()>trialClockFloor) {
                        rejectConflictingClosedTrial(event);
                        if (trialTrace.add(event)) { trialLastAt=at; trialMeasurementId=nativeMeasurementId; }
                        trialClockFloor=event.micros();
                    }
                }
                protocolTrace.add(event); nativeLx++; contactFeatures++;
                nativeClockLast = event.micros();
                if (at < associationCutoff) continue;
                if (associationControlled && boundary) {
                    // A fresh native-clock phase must also obtain its own target HCI.
                    // Callback arrival time cannot prove that buffered commands are new.
                    // A completed previous phase already has its frozen target HCI. Keep
                    // that pending observation across trailing RF/clock markers; only a
                    // new target/execution, correction or real contact cancels it.
                    boolean firstPhase=associationAwaitPhase && pendingTask==null;
                    associationTrace.clear(); if (!firstPhase) associationCutoff = at; associationLastAt = -1;
                    associationMeasurementId = "";
                    if (!firstPhase) {
                        hciClearReason = "协议阶段变化";
                        nativeHciAid = ""; nativeHciAt = -1; nativeHciSession = -1;
                    }
                    associationAwaitPhase = false;
                    quarantine=false;
                }
                if (quarantine) continue;
                if (!associationAwaitPhase) {
                    // The measurement belongs to this phase, not the whole batch.
                    // A trailing boundary must leave the next phase without an age.
                    if (associationTrace.add(event)) { associationLastAt = at; associationMeasurementId = nativeMeasurementId; }
                    requestTrace.add(event);
                    requestAdded |= ProtocolFeatures.requestShape(event.command());
                }
            }
            if (requestAdded) {
                requestEvidence = latestRequestPhase(requestTrace.snapshot());
                requestEvidenceAt = requestEvidence.isEmpty() ? -1 : at;
                requestPositiveRevoked = false;
            }
            nativeEvents.clear(); nativeEvents.addAll(protocolTrace.snapshot());
            nativeLastAt = at;
            if (nativeEvents.size() >= 2) {
                List<ReaderProfileMatcher.Event> observed = List.copyOf(nativeEvents);
                var matchedScene = ReaderProfileMatcher.sceneMatch(observed,scenes);
                String scene = matchedScene.aid();
                if (scene.isEmpty() && !matchedScene.directMatch() && ReaderProfileMatcher.match(observed,observed) >= 4) {
                    scene = UUID.randomUUID().toString(); scenes.add(new ReaderProfileMatcher.Profile(scene, observed));
                    while (scenes.size() > 120) scenes.remove(0); saveScenes();
                }
                boolean sceneChanged = !nativeScene.equals(scene);
                nativeScene = scene; nativeSceneAt = at;
                if (!sceneChanged) sceneEventsMerged++;
                List<ReaderProfileMatcher.Profile> established = settledProfiles();
                List<ReaderProfileMatcher.Profile> activeObserved = observedProfiles.stream()
                    .filter(p -> accessAids.contains(p.aid())).collect(java.util.stream.Collectors.toList());
                ReaderProfileMatcher.Analysis analysis = ReaderProfileMatcher.analyze(observed, established, sessionKey());
                analysis=ReaderProfileMatcher.reconcileAssociations(observed,analysis,activeObserved,System.currentTimeMillis());
                String trial = analysis.aid().isEmpty() ? ReaderProfileMatcher.trialCandidate(observed,
                    activeObserved,
                    established, sessionKey(), System.currentTimeMillis()) : "";
                String analyzedAid=analysis.aid();
                if (!analyzedAid.isEmpty() && !analysis.evidenceReady() && ProtocolFeatures.hasRequestShape(observed)
                        && analysis.hits().stream().anyMatch(h -> h.aid().equals(analyzedAid) && h.support()==1))
                    trial=analysis.aid();
                Map<String,Integer> scores = new TreeMap<>();
                analysis.scores().forEach((aid, score) -> { if (accessAids.contains(aid) && scores.size() < 16) scores.put(aid, score); });
                if (!trial.isEmpty()) scores.put(trial, 95);
                Set<String> previousConflicts = candidateRequestConflicts;
                long previousConflictAt = candidateConflictAt;
                List<ReaderProfileMatcher.Event> currentRequest = requestAdded ? requestTrace.snapshot() : List.of();
                long wall = System.currentTimeMillis();
                String requestContact = sessionKey(); Set<String> requestEligible = accessAids;
                // The latest actual request phase is kept independently of the
                // renewal buffer and similarity's historical windows. Those old
                // windows must not reintroduce a conflict after a newly measured
                // complete request has supplied the distinguishing operand.
                List<ReaderProfileMatcher.Event> recognitionRequest = requestEvidenceAt >= 0 ? requestEvidence : observed;
                ReaderProfileMatcher.RequestDecision recognition = ReaderProfileMatcher.completeRequestDecision(
                    recognitionRequest, activeObserved, profiles, requestContact, wall, requestEligible);
                boolean qualificationConflict = false;
                // Revalidate against all currently usable card relations, even when
                // this update contains only polling. A new rival or withdrawn source
                // must revoke the retained request before any queued activation.
                if (!qualifiedRequestAid.isEmpty()) {
                    List<ReaderProfileMatcher.Event> recheckedRequest = qualifiedRequest;
                    ReaderProfileMatcher.RequestDecision rechecked = ReaderProfileMatcher.completeRequestDecision(recheckedRequest,
                        activeObserved, profiles, requestContact, wall, requestEligible);
                    qualificationConflict = rechecked.conflict();
                    if (!qualifiedRequestAid.equals(rechecked.aid()))
                        revokeQualifiedRequest("历史关系复核=" + rechecked.reason().name(), at, batch.events());
                    if (!requestAdded) recordRequestDecision(rechecked, at, recheckedRequest,
                        activeObserved, profiles, requestContact, wall, requestEligible);
                }
                if (requestAdded) {
                    // A newly invalidated historical qualification cannot erase
                    // the real commands assembled before that source recheck.
                    List<ReaderProfileMatcher.Event> request = currentRequest;
                    ReaderProfileMatcher.RequestDecision checkedRequest = ReaderProfileMatcher.completeRequestDecision(request, activeObserved, profiles,
                        requestContact, wall, requestEligible);
                    String qualified = checkedRequest.aid();
                    if (!qualified.isEmpty()) {
                        // An epoch names one complete request, not merely its card.
                        // A different measured sequence/timing can select the same
                        // AID while invalidating the old queued hardware capability.
                        // Only whole equivalent units may refresh their receive time.
                        boolean sameRequest = qualified.equals(qualifiedRequestAid)
                            && ProtocolFeatures.completeRequestMatch(request, qualifiedRequest)
                            && ProtocolFeatures.completeRequestMatch(qualifiedRequest, request);
                        if (!sameRequest) {
                            requestEpoch++; requestQualifiedAt = at; qualifiedRequestExecution = "";
                        }
                        qualifiedRequestAid = qualified; qualifiedRequest = request;
                        qualifiedFirstRequestUnit = checkedRequest.reason() == ReaderProfileMatcher.RequestReason.FIRST_REQUEST_UNIT_TRIAL;
                        qualifiedRequestEligible = Set.copyOf(accessAids);
                        requestObservedAt = at; requestInvalidated = false;
                        contactRequestQualified = true;
                        // The next renewal must assemble its own complete phase.
                        // An isolated later RX cannot borrow the previous poll/anchor.
                        // Early trial must retain the entire observed phase: the
                        // next request and inter-request gap can invalidate it.
                        if (!qualifiedFirstRequestUnit) requestTrace.clear();
                    } else if (!qualifiedRequestAid.isEmpty()
                            && ProtocolFeatures.completeRequestMatch(request, qualifiedRequest)) {
                        // A known complete replay renews receive freshness even if the
                        // card-history matcher no longer emits the same candidate row.
                        // It does not create a new qualification or lease epoch.
                        qualifiedRequest = request; requestObservedAt = at;
                        requestInvalidated = false; requestTrace.clear();
                    } else if (!qualifiedRequestAid.isEmpty()
                            && !ProtocolFeatures.compatibleRequestPrefix(request, qualifiedRequest)) {
                        revokeQualifiedRequest("新RX不构成原请求的完整重放或有效前缀", at, request);
                    }
                    recordRequestDecision(checkedRequest, at, request,
                        activeObserved, profiles, requestContact, wall, requestEligible);
                } else if (requestDecision == null) {
                    List<ReaderProfileMatcher.Event> initialRequest = requestTrace.snapshot();
                    recordRequestDecision(ReaderProfileMatcher.completeRequestDecision(initialRequest, activeObserved, profiles,
                        requestContact, wall, requestEligible), at, initialRequest,
                        activeObserved, profiles, requestContact, wall, requestEligible);
                }
                if (recognition.conflict() && (requestEvidenceAt >= 0 || previousConflictAt >= 0)
                        && (!requestInvalidated || requestAdded || !previousConflicts.isEmpty() || qualificationConflict)) {
                    if (!qualifiedRequestAid.isEmpty()) revokeQualifiedRequest("当前请求存在已知竞争", at, batch.events());
                    candidateRequestConflicts = recognition.conflictingAids(); candidateConflictEligible = Set.copyOf(accessAids);
                    candidateConflictAt = requestEvidenceAt >= 0 ? requestEvidenceAt : previousConflictAt;
                    recordRequestDecision(recognition, at, recognitionRequest,
                        activeObserved, profiles, requestContact, wall, requestEligible);
                } else if (requestAdded && !qualifiedRequestAid.isEmpty()) {
                    candidateRequestConflicts = candidateConflictEligible = Set.of(); candidateConflictAt = -1;
                    conflictPhaseBoundaryPending = false;
                }
                boolean requestConflict = !candidateRequestConflicts.isEmpty();
                boolean requestComplete = !qualifiedRequestAid.isEmpty();
                if (requestComplete) {
                    // The request's qualified target is independent of an arbitrary
                    // similarity score. Keep its original confidence class explicit.
                    scores.clear(); scores.put(qualifiedRequestAid,
                        !qualifiedFirstRequestUnit && analysis.evidenceReady() && qualifiedRequestAid.equals(analysis.aid())
                            ? analysis.scores().getOrDefault(qualifiedRequestAid, 95) : 95);
                    if (qualifiedFirstRequestUnit || !analysis.evidenceReady()) trial = qualifiedRequestAid;
                } else if (requestInvalidated) {
                    // The old recognition trace is diagnostic across an execution or
                    // conflicting request, but cannot recreate the revoked candidate.
                    scores.clear(); trial = "";
                }
                if (requestConflict) {
                    scores.clear(); trial = "";
                    if (!requestPositiveRevoked && requestEvidenceAt == candidateConflictAt) {
                        ReaderProfileMatcher.analyze(requestEvidence, established, sessionKey()).scores().forEach((aid, score) -> {
                            if (accessAids.contains(aid) && scores.size() < 16) scores.put(aid, score);
                        });
                        // These are actual whole-request matches with valid
                        // provenance, not scores fabricated from rival names.
                        ReaderProfileMatcher.completeRequestDecision(requestEvidence, activeObserved, profiles,
                            sessionKey(), wall, accessAids).completeMatches().forEach(aid -> {
                                if (scores.size() < 16 || scores.containsKey(aid)) scores.merge(aid, 95, Math::max);
                            });
                    }
                }
                boolean evidenceReady = !qualifiedFirstRequestUnit && !requestConflict && !scores.isEmpty() && analysis.evidenceReady()
                    && (!requestComplete || qualifiedRequestAid.equals(analysis.aid()));
                boolean scoresChanged = !candidateScores.equals(scores) || candidateEvidenceReady != evidenceReady
                    || candidateRequestComplete != requestComplete || !previousConflicts.equals(candidateRequestConflicts)
                    || previousConflictAt != candidateConflictAt;
                if (!trial.isEmpty() && (scoresChanged || !trial.equals(candidateTrialAid))) trialMatches++;
                candidateTrialAid = trial;
                candidateScores = Map.copyOf(scores);
                candidateEvidenceReady = evidenceReady; candidateRequestComplete = requestComplete;
                matchDetail = (trial.isEmpty() ? analysis.reason() : "初次协议关联，仅优先试用，未确认") + " · 事件 " + observed.size() + "/命令 "
                    + ReaderProfileMatcher.commands(observed).stream().filter(e -> e.command() != 0).count()
                    + " · 命令类别 " + commandCounts(observed)
                    + " · " + analysis.hits().stream().limit(8).map(h -> h.aid() + " 原始/命令=" + h.rawLength()
                        + "/" + h.commandLength() + " 独立=" + h.support()).collect(java.util.stream.Collectors.joining("; "));
                if (requestComplete) matchDetail += (qualifiedFirstRequestUnit
                    ? " · 已知关系中唯一首请求单元，仅未确认试用 · 首次资格+"
                    : " · 已知关系中唯一完整请求，仅未确认试用 · 首次资格+")
                    + (requestQualifiedAt - nativeStarted) + "ms";
                else if (requestInvalidated) matchDetail += contactRequestQualified
                    ? " · 前次请求资格已失效，等待新的完整请求"
                    : " · 本次尚未取得完整请求资格，执行或撤回后等待新请求";
                if (protocolTrace.retainedPhase()) matchDetail += " · 已保留前段有效命令，未被轮询尾部覆盖";
                if (requestDecision != null) matchDetail = "请求诊断：" + bounded(requestDecision.summary(), 360) + " · " + matchDetail;
                String candidate = requestConflict ? "" : requestComplete ? qualifiedRequestAid : requestInvalidated ? ""
                    : !trial.isEmpty() ? trial : accessAids.contains(analysis.aid()) ? analysis.aid() : "";
                if (!candidate.isEmpty() && firstCandidateAt < 0) firstCandidateAt = at;
                publishCandidate(candidate, at, scoresChanged, sceneChanged);
                nativeAssociate(at); capturePresence(at);
            }
            offerDiscovery(at, latestPollMicros); publish();
        });
    }
    private void nativeAssociate(long at) {
        if (measurementAdmissionClosed) return;
        List<ReaderProfileMatcher.Event> association = associationTrace.snapshot();
        if (nativeHciAid.isEmpty() || association.size() < 2 || associationLastAt < 0 || nativeHciAt < nativeStarted
                || nativeHciAt < associationCutoff
                || nativeHciSession != physicalSession || Math.abs(nativeHciAt - associationLastAt) > 3000
                || at - nativeHciAt > 3000 || at < nativeHciAt
                || !rawFieldOn && (rawOffAt < 0 || at - rawOffAt > TapExplorer.MIN_OFF_MS)) {
            associationStatus=nativeHciAid.isEmpty() ? "等待本次目标HCI"
                : associationAwaitPhase ? "正式关联等待新阶段；尝试命令级临时关联"
                : "协议与目标HCI尚未满足本次接触配对";
            nativeTrialAssociate(at); return;
        }
        rememberUse(nativeHciAid, association, nativeHciAt);
        deferAssociation(nativeWorker, nativeReader, nativeHciAid, association, true);
        // A later poll-only phase may be observable but cannot replace the complete
        // exploration phase whose HCI was delivered after the real closing marker.
        if (!usableTrialProtocol(association)) nativeTrialAssociate(at);
    }
    /** Only real markers/clock rollback split this ingress view. A trailing close
     * keeps the phase just measured; a later incomplete phase replaces it. */
    private static List<ReaderProfileMatcher.Event> latestRequestPhase(List<ReaderProfileMatcher.Event> events) {
        List<ReaderProfileMatcher.Event> phase = new ArrayList<>(), latest = List.of(); long previous = -1;
        for (var event : events) {
            if (event.kind() == 16 || event.kind() == 17 || previous >= 0 && event.micros() < previous) {
                if (phase.stream().anyMatch(e -> ProtocolFeatures.requestShape(e.command()))) latest = List.copyOf(phase);
                phase.clear();
            }
            previous = event.micros();
            if (event.command() != 0) phase.add(event);
        }
        return phase.stream().anyMatch(e -> ProtocolFeatures.requestShape(e.command())) ? List.copyOf(phase) : latest;
    }
    private static boolean usableTrialProtocol(List<ReaderProfileMatcher.Event> data) {
        // Self-similarity can also match an access followed by a trailing poll.
        // Decoded requests need their actual leading anchor before they may replace
        // a complete observation or acquire an executable trial relation.
        return ReaderProfileMatcher.sameTrialProtocol(data, data)
            && (!ProtocolFeatures.hasRequestShape(data) || ProtocolFeatures.completeRequestMatch(data, data));
    }
    private void rejectConflictingClosedTrial(ReaderProfileMatcher.Event event) {
        if (closedTrial != null && !ReaderProfileMatcher.compatibleRequestUpdate(List.of(event), closedTrial.data()))
            closedTrial = null;
    }
    private void closeTrialPhase() {
        List<ReaderProfileMatcher.Event> data = trialTrace.snapshot();
        if (trialLastAt >= executionAt && trialLastAt >= nativeStarted && !trialMeasurementId.isEmpty()
                && ProtocolFeatures.completeRequestMatch(data, data)
                && ReaderProfileMatcher.sameTrialProtocol(data, data))
            closedTrial = new ClosedTrial(data, trialLastAt, trialMeasurementId, executionId, physicalSession);
        trialTrace.clear(); trialClockFloor = -1; trialLastAt = -1; trialMeasurementId = "";
    }
    private ClosedTrial trialEvidence() {
        List<ReaderProfileMatcher.Event> current = trialTrace.snapshot();
        if (usableTrialProtocol(current))
            return new ClosedTrial(current, trialLastAt, trialMeasurementId, executionId, physicalSession);
        return closedTrial != null && closedTrial.session() == physicalSession && closedTrial.execution().equals(executionId)
                && ReaderProfileMatcher.compatibleRequestUpdate(current, closedTrial.data())
            ? closedTrial : new ClosedTrial(current, trialLastAt, trialMeasurementId, executionId, physicalSession);
    }
    private void rememberCommandBatch(List<ReaderProfileMatcher.Event> events, long at, String measurement) {
        // Delayed execution notices need the same reader-command view as live
        // learning. Monotonic TX/activation batches contain no command or boundary;
        // counting them here lets response volume evict the actual RX request.
        if (events.isEmpty()) return;
        rememberReplayRequest(events, at, measurement);
        CommandBatch next = new CommandBatch(List.copyOf(events), at, measurement);
        if (events.size() == 1 && commandBatches.size() >= 2) {
            Iterator<CommandBatch> recent = commandBatches.descendingIterator();
            CommandBatch last = recent.next(), first = recent.next();
            if (sameReplayPoll(first, last) && sameReplayPoll(last, next)) {
                // Preserve both real endpoints, including their original receive
                // times/measurement IDs. Repeated polling must not consume all
                // replay slots or refresh an already observed access request.
                commandBatches.removeLast();
            }
        }
        commandBatches.addLast(next);
        while (commandBatches.size() > 32) commandBatches.removeFirst();
    }
    private void clearReplayRequest() {
        replayRequestTrace.clear(); closedReplay = null;
        replayFirstAt = replayMeasuredAt = -1; replayMeasurement = "";
    }
    private void rememberReplayRequest(List<ReaderProfileMatcher.Event> events, long at, String measurement) {
        for (var event : events) {
            if (event.kind() == 16 || event.kind() == 17) {
                List<ReaderProfileMatcher.Event> data = replayRequestTrace.snapshot();
                if (replayFirstAt >= 0 && replayMeasuredAt >= replayFirstAt && !replayMeasurement.isEmpty()
                        && ProtocolFeatures.completeRequestMatch(data, data)
                        && ReaderProfileMatcher.sameTrialProtocol(data, data))
                    closedReplay = new ClosedReplay(data, replayFirstAt, replayMeasuredAt, replayMeasurement, physicalSession);
                replayRequestTrace.clear(); replayFirstAt = replayMeasuredAt = -1; replayMeasurement = "";
            } else if (event.command() != 0) {
                if (closedReplay != null && !ReaderProfileMatcher.compatibleRequestUpdate(List.of(event), closedReplay.data()))
                    closedReplay = null;
                // Captured callback times may arrive out of order. The minimum
                // proves the whole retained phase is after an execution boundary.
                replayFirstAt = replayFirstAt < 0 ? at : Math.min(replayFirstAt, at);
                if (replayRequestTrace.add(event)) { replayMeasuredAt = at; replayMeasurement = measurement; }
            }
        }
    }
    private static boolean sameReplayPoll(CommandBatch first, CommandBatch last) {
        if (first.events().size() != 1 || last.events().size() != 1
                || last.received() < first.received()) return false;
        var a = first.events().get(0); var b = last.events().get(0);
        return TraceWindow.samePublicPoll(a, b) && b.micros() > a.micros()
            && b.micros() - a.micros() <= 1000000;
    }
    private void nativeTrialAssociate(long at) {
        if (measurementAdmissionClosed) return;
        ClosedTrial trial = trialEvidence();
        List<ReaderProfileMatcher.Event> data=trial.data();
        if (nativeHciAid.isEmpty() || nativeHciSession!=physicalSession || nativeHciAt<nativeStarted
                || nativeHciAt<executionAt || at<nativeHciAt || at-nativeHciAt>3000
                || trial.measuredAt()<executionAt || Math.abs(nativeHciAt-trial.measuredAt())>3000
                || !rawFieldOn && (rawOffAt<0 || at-rawOffAt>TapExplorer.MIN_OFF_MS)
                || !usableTrialProtocol(data)) return;
        String request=trialExecutionFor(nativeWorker,nativeReader,nativeHciAid,data,true,true);
        if (request.isEmpty() || pendingTask!=null && !pendingTrialOnly
                && usableTrialProtocol(pendingData)) return;
        rememberUse(nativeHciAid,data,nativeHciAt);
        deferAssociation(nativeWorker,nativeReader,nativeHciAid,data,true,true);
    }
    private String nativeExplicitReference(String aid, long at) {
        long now = SystemClock.elapsedRealtime();
        if (!publisherAccepted || nativeHciSession != physicalSession || !aid.equals(nativeHciAid) || nativeHciAt != at
                || at < nativeStarted || at < associationCutoff || associationFirstBatch || associationAwaitPhase
                || associationLastAt < associationCutoff || associationLastAt < 0 || associationLastAt > at
                || at - associationLastAt > 3000 || now < at || now - at > 3000 || associationMeasurementId.isEmpty()
                || !rawFieldOn && (rawOffAt < 0 || at - rawOffAt > TapExplorer.MIN_OFF_MS)) return "";
        String reference = ReaderProfileMatcher.explicitReference(associationTrace.snapshot(), profiles, observedProfiles,
            aid, sessionKey(), System.currentTimeMillis(), accessAids);
        return sessionKey().equals(reference) ? "" : reference;
    }
    private String trialExecutionFor(Handler handler, Object reader, String aid,
                                     List<ReaderProfileMatcher.Event> data, boolean targetHci, boolean commandOnly) {
        return trialExecutionRejection(handler, reader, aid, data, targetHci, commandOnly).isEmpty() ? executionId : "";
    }
    private String trialExecutionRejection(Handler handler, Object reader, String aid,
                                            List<ReaderProfileMatcher.Event> data, boolean targetHci, boolean commandOnly) {
        ClosedTrial trial = commandOnly ? trialEvidence() : null;
        long measuredAt=commandOnly ? trial.measuredAt() : associationLastAt;
        String measurement=commandOnly ? trial.measurement() : associationMeasurementId;
        if (!targetHci || handler != nativeWorker || reader != nativeReader
                || nativeHciSession != physicalSession || !aid.equals(nativeHciAid)) return "缺少本次原生目标HCI配对";
        if (!executionApplies(sessionKey())) return "本次接触无有效执行";
        if (!"exploration".equals(executionSource)) return "本次执行不是探索";
        if (!aid.equals(executionAid)) return "执行目标与HCI不符";
        if (nativeHciAt < executionAt || nativeHciAt < nativeStarted) return "目标HCI早于执行或接触";
        if (!commandOnly && (nativeHciAt < associationCutoff || !associationControlled
                || associationFirstBatch || associationAwaitPhase)) return "阶段尚未取得本次执行配对";
        if (measuredAt < (commandOnly ? executionAt : associationCutoff) || measuredAt < 0
                || measurement.isEmpty()) return "缺少执行后的有效测量";
        if (Math.abs(nativeHciAt - measuredAt) > 3000) return "请求与目标HCI间隔超过3秒";
        if (!data.equals(commandOnly ? trial.data() : associationTrace.snapshot())) return "配对测量窗口已变化";
        if (!usableTrialProtocol(data)) return "协议片段不足以严格匹配请求";
        return "";
    }
    private boolean executionApplies(String contact) {
        return !executionId.isEmpty() && "started".equals(executionStage) && (executionSession.equals(contact)
            || executionSession.isEmpty() && !boundExecutionSession.isEmpty() && boundExecutionSession.equals(contact));
    }
    private void bindExecutionToContact() {
        if (executionId.isEmpty() || !"started".equals(executionStage) || !executionSession.isEmpty() || !boundExecutionSession.isEmpty()) return;
        boundExecutionSession = firstContactAfter(executionAt);
    }
    /** A delayed preparation belongs to the first contact after execution, never the latest.
     * A process/disabled gap or evicted boundary cannot prove which contact was first.
     */
    private String firstContactAfter(long at) {
        if (at < contactHistorySince || at <= contactHistoryEvictedThrough) return "";
        for (ContactStart contact : contactStarts) if (contact.at() >= at)
            return contact.at() - at <= 30000 ? contact.session() : "";
        return "";
    }
    private static boolean newerReaderStamp(long at, String epoch, long sequence, long orderAt, String oldEpoch, long oldSequence) {
        return !epoch.isEmpty() && epoch.equals(oldEpoch) ? sequence > oldSequence : at > orderAt;
    }
    private void executionBoundary(Bundle config, long now) {
        for (String key : List.of("executionId", "executionAid", "executionSession", "executionStage", "executionEpoch", "executionSource"))
            if (!(config.get(key) instanceof String)) return;
        if (!(config.get("executionAt") instanceof Long) || !(config.get("executionSequence") instanceof Long)) return;
        String id = config.getString("executionId", ""), aid = config.getString("executionAid", "");
        long at = config.getLong("executionAt", -1);
        String contact = config.getString("executionSession", "");
        String stage = config.getString("executionStage", "");
        String epoch = config.getString("executionEpoch", "");
        long sequence = config.getLong("executionSequence", -1);
        boolean sameRevocation = "revoked".equals(stage) && id.equals(executionId) && at == executionAt;
        if (id.isEmpty() || id.length() > 80 || !accessAids.contains(aid) && !sameRevocation || !Set.of("started", "revoked").contains(stage)
                || epoch.isEmpty() || epoch.length() > 80 || sequence < 0
                || at < 0 || at > now || now - at > 45000 && !contact.equals(sessionKey()) && !sameRevocation) return;
        String source = config.getString("executionSource", "");
        if (!Set.of("prediction", "exploration", "manual").contains(source)) return;
        if (id.equals(executionId)) {
            if (at != executionAt || !aid.equals(executionAid) || !contact.equals(executionSession)
                    || !source.equals(executionSource) || !epoch.equals(executionEpoch) || sequence != executionSequence
                    || !"revoked".equals(stage) || "revoked".equals(executionStage)) return;
            boolean current = executionApplies(sessionKey()); executionStage = "revoked";
            rememberRevocation(id, at);
            if (current) {
                pauseDiscovery(now);
                cancelPending(); associationTrace.clear(); associationLastAt = -1; associationCutoff = now;
                trialTrace.clear(); trialLastAt=-1; trialMeasurementId=""; closedTrial=null;
                associationStatus="本次执行已撤销，未提交试用关联";
                associationMeasurementId = "";
                hciClearReason = "本次执行撤销";
                nativeHciAid = ""; nativeHciAt = -1; nativeHciSession = -1;
                associationFirstBatch = associationAwaitPhase = associationControlled = false;
            }
            if (id.equals(qualifiedRequestExecution)) publishCandidate("", now);
            return;
        }
        // Revocation is scoped to the request already held here. An older request,
        // including an unbound preparation, cannot overwrite or clear a newer one.
        if (!newerReaderStamp(at, epoch, sequence, executionNoticeAt, executionNoticeEpoch, executionNoticeSequence)
                || !executionId.isEmpty() && !newerReaderStamp(at, epoch, sequence, executionAt, executionEpoch, executionSequence)) return;
        if ("started".equals(stage) && revokedExecutions.containsKey(id)) return;
        executionNoticeAt = Math.max(executionNoticeAt, at); executionNoticeEpoch = epoch; executionNoticeSequence = sequence;
        if ("revoked".equals(stage)) {
            rememberRevocation(id, at);
            return;
        }
        executionId = id; executionAid = aid; executionAt = at;
        executionEpoch = epoch; executionSequence = sequence;
        executionSession = contact; executionSource = source; executionStage = stage; boundExecutionSession = "";
        bindExecutionToContact();
        if (!executionApplies(sessionKey())) return;
        boolean consumingDiscovery = "exploration".equals(source) && contact.equals(sessionKey())
            && discoveryOffered && discoveryOfferedAt >= 0 && at >= discoveryOfferedAt
            && now-discoveryOfferedAt <= 1500 && candidateScores.isEmpty() && candidateRequestConflicts.isEmpty();
        restartDiscovery(Math.max(at, now), "已下发新卡，重新观察该卡的请求周期", consumingDiscovery);
        // Consuming this same physical reader request is not counter-evidence to
        // its identity. Preserve it for this one prediction's final admission;
        // learning still starts a new execution epoch below. Never extend its age.
        boolean preserveRequest = "prediction".equals(source) && contact.equals(sessionKey())
            && aid.equals(qualifiedRequestAid) && !aid.isEmpty() && qualifiedRequestExecution.isEmpty()
            && qualifiedRequestEligible.equals(accessAids) && requestQualifiedAt >= 0
            && at >= requestQualifiedAt && now >= requestObservedAt && now - requestObservedAt <= 1500
            && aid.equals(ReaderProfileMatcher.completeRequestCandidate(qualifiedRequest, observedProfiles, profiles,
                sessionKey(), System.currentTimeMillis(), accessAids));
        boolean preserveConflict = "prediction".equals(source) && contact.equals(sessionKey())
            && qualifiedRequestExecution.isEmpty() && !requestPositiveRevoked && candidateRequestConflicts.contains(aid)
            && candidateConflictEligible.equals(accessAids) && candidateConflictAt >= 0 && at >= candidateConflictAt
            && now >= candidateConflictAt && now - candidateConflictAt <= 1500
            && requestEvidenceAt == candidateConflictAt && candidateScores.getOrDefault(aid, 0) >= 80
            && (ReaderProfileMatcher.analyze(requestEvidence, settledProfiles(), sessionKey()).scores().getOrDefault(aid, 0) >= 80
                || ReaderProfileMatcher.completeRequestDecision(requestEvidence, observedProfiles, profiles,
                    sessionKey(), System.currentTimeMillis(), accessAids).completeMatches().contains(aid))
            && candidateRequestConflicts.equals(ReaderProfileMatcher.completeRequestDecision(requestEvidence,
                observedProfiles, profiles, sessionKey(), System.currentTimeMillis(), accessAids).conflictingAids());
        // A delayed control stamp must not relabel already buffered old-card commands.
        // Retain those commands for reader recognition only. Learning resumes from a
        // post-boundary HCI and a newly observed command window for the target epoch.
        cancelPending(); associationTrace.clear(); associationCutoff = now; associationLastAt = -1;
        trialTrace.clear(); trialLastAt=-1; trialClockFloor=nativeClockLast; trialMeasurementId=""; closedTrial=null;
        associationStatus="已接收本次切卡执行，等待目标交换";
        associationMeasurementId = "";
        associationFirstBatch = associationAwaitPhase = associationControlled = true;
        hciClearReason = "新执行边界";
        nativeHciAid = ""; nativeHciAt = -1; nativeHciSession = -1; nativeReader = new Object();
        protocolTrace.readerCommandsOnly(); nativeEvents.clear(); nativeEvents.addAll(protocolTrace.snapshot());
        if (preserveRequest || preserveConflict) {
            qualifiedRequestExecution = id;
            // A partial phase on the old card cannot lend an anchor to a new RX.
            requestTrace.clear(); conflictPhaseBoundaryPending = false;
        } else publishCandidate("", now);
        // The broker may be read after fresh vendor callbacks. Their arrival timestamps
        // remain facts even though the execution notice arrived later. Only the command
        // view is replayed, never old card responses or formal/teacher qualification.
        long replayFloor = -1;
        if ("exploration".equals(source)) for(CommandBatch batch:commandBatches)
            if(batch.received()>at && batch.received()<=now && now-batch.received()<=3000) {
                for(var event:batch.events()) {
                    if (event.kind() == 16 || event.kind() == 17) {
                        // Preserve the same closed, complete request as live ingress,
                        // with its original receive time and measurement identity.
                        closeTrialPhase(); replayFloor = -1;
                    } else if (event.command() != 0 && event.micros() > replayFloor) {
                        rejectConflictingClosedTrial(event);
                        if (trialTrace.add(event)) { trialLastAt=batch.received(); trialMeasurementId=batch.measurement(); }
                        replayFloor = event.micros();
                    }
                }
            }
        // Frequent RF markers/public polls may evict the request's batches before
        // the broker notice arrives. Retain one exact closed phase independently;
        // every command's batch must have arrived strictly after this execution.
        if ("exploration".equals(source) && closedReplay != null && closedReplay.session() == physicalSession
                && closedReplay.firstAt() > at && closedReplay.measuredAt() <= now
                && now - closedReplay.measuredAt() <= 3000
                && (closedTrial == null || closedReplay.measuredAt() >= closedTrial.measuredAt()))
            closedTrial = new ClosedTrial(closedReplay.data(), closedReplay.measuredAt(), closedReplay.measurement(), id, physicalSession);
        // Replay consumes archived events, but the live stream has already reached
        // this controller time. Closing an archived phase must not lower its floor.
        trialClockFloor = nativeClockLast;
    }
    private void rememberRevocation(String id, long at) {
        revokedExecutions.put(id, at);
        while (revokedExecutions.size() > 32) revokedExecutions.remove(revokedExecutions.keySet().iterator().next());
    }
    private void readVisitSources(Bundle config, long now) {
        ArrayList<?> rows = config.getParcelableArrayList("visitSources");
        if (rows == null || rows.size() > 32) return;
        for (Object raw : rows) try {
            if (!(raw instanceof Bundle row)) continue;
            String contact = row.getString("contact", ""), aid = row.getString("aid", ""), origin = row.getString("origin", "");
            String episode = row.getString("episode", ""), epoch = row.getString("epoch", "");
            long at = row.getLong("at", -1), sequence = row.getLong("sequence", -1);
            if (contact.isEmpty() || contact.length() > 120 || aid.length() > 64 || origin.isEmpty() || origin.length() > 32
                    || !Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT", "MODEL", "EXPLORATION", "UNATTRIBUTED").contains(origin)
                    || episode.length() > 160 || epoch.isEmpty() || epoch.length() > 80 || at < 0 || at > now || sequence < 0) continue;
            if (!aid.isEmpty()) aid = Contract.normalizeAid(aid);
            VisitSource previous = visitSources.get(contact);
            boolean withdrawal = previous != null && origin.equals("UNATTRIBUTED") && at == previous.at()
                && epoch.equals(previous.epoch()) && sequence == previous.sequence()
                && aid.equals(previous.aid()) && episode.equals(previous.episode());
            if (previous != null && !withdrawal && !newerReaderStamp(at, epoch, sequence, previous.orderAt(), previous.epoch(), previous.sequence())) {
                if (!epoch.equals(previous.epoch()) && at == previous.orderAt()) visitSources.put(contact,
                    new VisitSource(previous.aid(), "UNATTRIBUTED", previous.episode(), previous.at(), previous.epoch(), previous.sequence(), previous.orderAt()));
                continue;
            }
            visitSources.remove(contact); visitSources.put(contact, new VisitSource(aid, origin, episode, at, epoch, sequence,
                previous == null ? at : Math.max(previous.orderAt(), at)));
            while (visitSources.size() > 32) visitSources.remove(visitSources.keySet().iterator().next());
        } catch (RuntimeException malformed) { /* One malformed contact cannot replace another contact's provenance. */ }
    }
    private boolean independentVisit(String aid, String contact, long at) {
        VisitSource source = visitSources.get(contact);
        if (source == null || !aid.equals(source.aid()) || !Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT").contains(source.origin())) return false;
        // Source and execution publications can fail independently. Only their shared
        // logical clock, never a later receipt/wall time, can prove a newer correction.
        if (!source.origin().equals("PASSIVE")) {
            if (!executionId.isEmpty() && "started".equals(executionStage)) {
                if (executionEpoch.isEmpty() || !executionEpoch.equals(source.epoch())) return false;
                if (source.sequence() > executionSequence) return true;
                // The same manual operation persists its source before issuing its
                // hardware execution stamp. This exception is request/target scoped.
                return "MANUAL".equals(source.origin()) && "manual".equals(executionSource)
                    && source.episode().equals(executionId) && aid.equals(executionAid);
            }
            return !pendingPredicted;
        }
        return !pendingPredicted
            && !(executionApplies(contact) && !"manual".equals(executionSource));
    }
    private EvidenceIdentity.Origin visitOrigin(String aid, String contact) {
        VisitSource source = visitSources.get(contact);
        if (source == null || !aid.equals(source.aid())) return EvidenceIdentity.Origin.UNATTRIBUTED;
        try { return EvidenceIdentity.Origin.valueOf(source.origin()); }
        catch (IllegalArgumentException unknown) { return EvidenceIdentity.Origin.UNATTRIBUTED; }
    }
    /** Late provenance withdrawals also revoke saved support, strictly within the
     * named contact. A source publication alone cannot upgrade old packet ownership. */
    private List<ReaderProfileMatcher.Profile> collection(String name) {
        return name.equals("profiles") ? profiles : observedProfiles;
    }
    private void blockLearningContact(String contact) {
        blockedLearningContacts.add(contact);
        while (blockedLearningContacts.size() > 256) blockedLearningContacts.remove(blockedLearningContacts.iterator().next());
    }
    private boolean learningBlocked(String aid, String contact) {
        return blockedLearningContacts.contains(contact) || learningHistory.blocked(aid, contact);
    }
    private boolean withdrawProfile(String name, ReaderProfileMatcher.Profile profile, String reason) {
        boolean changed = learningHistory.withdraw(name, profile, reason);
        collection(name).remove(profile); blockLearningContact(profile.contact());
        return changed;
    }
    private void reconcileSavedSources() throws JSONException {
        boolean changed = false, candidateRevoked = false;
        for (var p : List.copyOf(profiles)) {
            if (!visitSources.containsKey(p.contact())) continue;
            EvidenceIdentity.Origin origin = visitOrigin(p.aid(), p.contact());
            boolean supports = origin == EvidenceIdentity.Origin.PASSIVE || origin == EvidenceIdentity.Origin.MANUAL
                || origin == EvidenceIdentity.Origin.NATIVE_RESULT;
            if (!supports || origin == EvidenceIdentity.Origin.PASSIVE && p.explicitContact()) {
                changed |= withdrawProfile("profiles", p, "来源已撤回或降级，原协议记录保留");
                candidateRevoked |= p.aid().equals(predictedAid) || candidateScores.containsKey(p.aid());
            }
        }
        for (var p : List.copyOf(observedProfiles)) {
            EvidenceIdentity.Origin latest = visitOrigin(p.aid(), p.contact());
            if ((p.trialEligible() || p.origin() == EvidenceIdentity.Origin.PASSIVE) && visitSources.containsKey(p.contact())
                    && (latest == EvidenceIdentity.Origin.MODEL && p.origin() != EvidenceIdentity.Origin.MODEL
                        || latest == EvidenceIdentity.Origin.READER_REFERENCE
                        || latest == EvidenceIdentity.Origin.UNATTRIBUTED && p.origin() != EvidenceIdentity.Origin.UNATTRIBUTED)) {
                changed |= withdrawProfile("observedProfiles", p, "观察来源已撤回或降级，原协议观察保留");
                candidateRevoked |= p.aid().equals(candidateTrialAid);
            }
        }
        if (changed) save();
        if (candidateRevoked) publishCandidate("", SystemClock.elapsedRealtime());
    }
    /** Reference feedback names one teacher, independently of the recent-use cache. */
    private void rejectReference(String aid, String reference, long now) throws JSONException {
        List<ReaderProfileMatcher.Profile> withdrawn = new ArrayList<>();
        for (var p : List.copyOf(profiles)) if (aid.equals(p.aid()) && reference.equals(p.contact())) {
            withdrawn.add(p); withdrawProfile("profiles", p, "明确纠正撤回了这条读卡器引用");
        }
        if (withdrawn.isEmpty()) return;
        for (var p : withdrawn) revokeTrials(aid, p.events());
        save();
        if (aid.equals(pendingAid) && withdrawn.stream().anyMatch(p -> ReaderProfileMatcher.match(pendingData, p.events()) >= 4)) cancelPending();
        if (aid.equals(predictedAid) || candidateScores.containsKey(aid)) publishCandidate("", now);
        result = "明确纠正：指定读卡器引用已撤回，其他接触模板保留";
    }
    private boolean revokeTrials(String aid, List<ReaderProfileMatcher.Event> data) {
        boolean changed = false;
        Map<String,ReaderProfileMatcher.Profile> unique = new LinkedHashMap<>();
        for (var p : observedProfiles) if (aid.equals(p.aid()) && ReaderProfileMatcher.trialAvailable(p, System.currentTimeMillis()))
            unique.putIfAbsent(p.contact(), p);
        List<ReaderProfileMatcher.Profile> adaptive = new ArrayList<>(unique.values());
        Set<String> adaptedContacts = new HashSet<>();
        ProtocolFeatures.adaptiveRequests(data, adaptive).keySet().forEach(i -> adaptedContacts.add(adaptive.get(i).contact()));
        for (var p : List.copyOf(observedProfiles))
            if (p.trialEligible() && aid.equals(p.aid()) && (ReaderProfileMatcher.sameTrialProtocol(data, p.events())
                    || adaptedContacts.contains(p.contact())))
                changed |= withdrawProfile("observedProfiles", p, "重试或纠正撤回了相关临时协议关联");
        long independent = profiles.stream().filter(p -> aid.equals(p.aid()) && p.settled() && p.supportsLabel()
            && ReaderProfileMatcher.sameTrialProtocol(data, p.events())).map(ReaderProfileMatcher.Profile::contact).distinct().count();
        if (independent < 2) for (var p : List.copyOf(profiles))
            if (aid.equals(p.aid()) && p.settled() && p.origin() == EvidenceIdentity.Origin.PASSIVE
                    && ReaderProfileMatcher.sameTrialProtocol(data, p.events()))
                changed |= withdrawProfile("profiles", p, "相关协议已重试且独立支持不足，等待复核");
        return changed;
    }
    private void retainObservation(ReaderProfileMatcher.Profile next) {
        if (learningBlocked(next.aid(), next.contact())) return;
        long wall = System.currentTimeMillis();
        if (next.trialEligible()) {
            List<ProtocolFeatures.Pattern> nextPatterns = ProtocolFeatures.patterns(next.events());
            for (ReaderProfileMatcher.Profile old : observedProfiles) if (ReaderProfileMatcher.trialAvailable(old, wall)
                    && old.aid().equals(next.aid()) && ReaderProfileMatcher.sameTrialProtocol(next.events(), old.events())) {
                List<ProtocolFeatures.Pattern> oldPatterns = ProtocolFeatures.patterns(old.events());
                if (oldPatterns.size() == nextPatterns.size()
                        && oldPatterns.stream().allMatch(a -> nextPatterns.stream().anyMatch(b -> ProtocolFeatures.compatible(a, b, .01)))
                        && nextPatterns.stream().allMatch(a -> oldPatterns.stream().anyMatch(b -> ProtocolFeatures.compatible(a, b, .01)))) return;
            }
        }
        observedProfiles.add(next);
        while (observedProfiles.size() > 48) {
            ReaderProfileMatcher.Profile expendable = observedProfiles.stream()
                .filter(p -> !ReaderProfileMatcher.trialAvailable(p, wall)).findFirst().orElse(null);
            if (expendable == null) expendable = ReaderProfileMatcher.redundantRequest(observedProfiles, wall);
            if (expendable == null) expendable = observedProfiles.get(0);
            withdrawProfile("observedProfiles", expendable, "协议观察达到保留上限，原记录转入历史");
        }
    }
    private String sessionKey() { return ingressId + ":" + physicalSession; }
    private static String commandCounts(List<ReaderProfileMatcher.Event> events) {
        Map<String,Integer> counts = new TreeMap<>();
        for (var e : events) if (e.command() != 0) counts.merge(Integer.toHexString(e.command()), 1, Integer::sum);
        return counts.toString();
    }
    private static long measurementFingerprint(List<ReaderProfileMatcher.Event> events) {
        long hash = 0xcbf29ce484222325L;
        hash = (hash ^ events.size()) * 0x100000001b3L;
        for (var event : events) {
            hash = (hash ^ event.kind()) * 0x100000001b3L;
            hash = (hash ^ event.technology()) * 0x100000001b3L;
            hash = (hash ^ event.micros()) * 0x100000001b3L;
            hash = (hash ^ event.command()) * 0x100000001b3L;
        }
        return hash;
    }
    private void rememberUse(String aid, List<ReaderProfileMatcher.Event> data, long at) {
        if (ReaderProfileMatcher.match(data, data) < 4 && !ReaderProfileMatcher.sameTrialProtocol(data, data)) return;
        if (!recentUses.isEmpty() && recentUses.peekLast().aid.equals(aid) && recentUses.peekLast().session.equals(sessionKey())) recentUses.removeLast();
        recentUses.addLast(new Use(aid, List.copyOf(data), at, sessionKey()));
        while (recentUses.size() > 16) recentUses.removeFirst();
    }
    private void publishCandidate(String aid, long at) {
        boolean hadScores = !candidateScores.isEmpty();
        if (aid.isEmpty()) { resetRequestQualification(true); requestPositiveRevoked = true; candidateScores = Map.of(); candidateEvidenceReady = false; candidateRequestComplete = false; candidateTrialAid = ""; matchDetail = "协议候选已撤回"; }
        publishCandidate(aid, at, hadScores);
    }
    private void publishCandidate(String aid, long at, boolean sceneChanged) {
        publishCandidate(aid, at, sceneChanged, false);
    }
    private void publishCandidate(String aid, long at, boolean scoresChanged, boolean sceneChanged) {
        // Refining a template must not cancel an unchanged hardware candidate while service binding.
        long epoch = candidateRequestComplete ? requestEpoch : -1;
        long requestAt = candidateRequestComplete ? requestObservedAt : -1;
        boolean changed = !aid.equals(predictedAid) || scoresChanged || publishedRequestEpoch != epoch;
        // A newly completed RX renews freshness even if a preceding public poll just
        // published the old snapshot. Same-epoch renewal keeps the activation lease.
        boolean renewed = candidateRequestComplete && requestAt > publishedRequestObservedAt;
        if (!changed && !renewed && !sceneChanged && (aid.isEmpty() && candidateScores.isEmpty() || candidatePublishedAt >= 0 && at - candidatePublishedAt < 500)) return;
        if (changed) { candidateRevision++; if (!aid.isEmpty()) matches++; }
        predictedAid = aid; predictedAt = aid.isEmpty() ? -1 : at; candidatePublishedAt = at; publishedRequestEpoch = epoch;
        publishedRequestObservedAt = requestAt;
        if (!aid.isEmpty()) rememberUse(aid, nativeEvents, at);
        event("CANDIDATE", aid, at);
        result = matchDetail;
    }
    private void event(String type, String value, long at) {
        event(type, value, at, "");
    }
    private void event(String type, String value, long at, String fingerprint) {
        event(type, value, at, fingerprint, "", -1, "");
    }
    private void event(String type, String value, long at, String fingerprint, String readerReference,
                       long readerReferenceAt, String readerMeasurement) {
        if (context == null || !publisherAccepted) return;
        if (type.equals("DISCOVERY") && !value.equals("end") && firstOfferAt < 0) firstOfferAt = at;
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", value); event.putLong("at", at);
        event.putString("session", sessionKey()); event.putLong("revision", candidateRevision);
        event.putLong("readerLearningGeneration", generation);
        if (type.equals("HCI")) event.putString("fingerprint", fingerprint);
        if (type.equals("HCI") && !readerReference.isEmpty()) {
            event.putString("readerReference", readerReference); event.putLong("readerReferenceAt", readerReferenceAt);
            event.putString("readerMeasurement", readerMeasurement);
        }
        if (type.equals("CANDIDATE")) {
            event.putString("scene", nativeScene);
            Bundle scores = new Bundle(); candidateScores.forEach(scores::putInt);
            event.putBundle("matches", scores); event.putString("detail", matchDetail.substring(0, Math.min(600, matchDetail.length())));
            event.putBoolean("evidenceReady", candidateEvidenceReady);
            event.putBoolean("requestComplete", candidateRequestComplete);
            event.putLong("requestQualifiedAt", candidateRequestComplete ? requestQualifiedAt : -1);
            event.putLong("requestObservedAt", candidateRequestComplete ? requestObservedAt : -1);
            event.putLong("requestEpoch", candidateRequestComplete ? requestEpoch : -1);
            event.putStringArrayList("requestEligible", new ArrayList<>(candidateRequestComplete
                ? new TreeSet<>(qualifiedRequestEligible) : new TreeSet<>(candidateConflictEligible)));
            event.putStringArrayList("requestConflicts", new ArrayList<>(new TreeSet<>(candidateRequestConflicts)));
            event.putLong("requestConflictAt", candidateRequestConflicts.isEmpty() ? -1 : candidateConflictAt);
            event.putString("measurement", nativeMeasurementId);
        }
        try { context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerEvent", null, event); }
        catch (RuntimeException e) { result = "钱包事件桥接失败：" + e.getClass().getSimpleName(); }
    }
    private void putRequestDecision(Bundle target) {
        target.putString("readerRequestReason", requestDecision == null ? "NOT_EVALUATED" : requestDecision.reason().name());
        target.putString("readerRequestDecision", requestDecision == null ? "等待当前请求判断" : bounded(requestDecision.summary(), 600));
        target.putLong("readerRequestDecisionAt", requestDecisionAt);
    }
    private void recordRequestDecision(ReaderProfileMatcher.RequestDecision decision, long at,
                                      List<ReaderProfileMatcher.Event> evaluatedRequest,
                                      List<ReaderProfileMatcher.Profile> observed, List<ReaderProfileMatcher.Profile> established,
                                      String contact, long wall, Set<String> eligible) {
        if (!decision.equals(requestDecision)) { requestDecision = decision; requestDecisionAt = at; }
        if (at <= diagnosticClearedAt) return;
        // A second access, a real separator or changed measured interval can
        // retain the same rejection reason. Do not hide that evidence behind
        // reason-only deduplication. Absolute clock shifts and public-only phases
        // do not create another diagnostic stage.
        RequestDiagnostic diagnostic = decision.reason() == ReaderProfileMatcher.RequestReason.TIMING_OR_SEQUENCE
                || decision.reason() == ReaderProfileMatcher.RequestReason.FIRST_REQUEST_UNIT_TRIAL
            ? requestDiagnostic(evaluatedRequest, 660) : null;
        boolean changedRequest = diagnostic != null && !diagnostic.structure().equals(lastTracedRequestStructure);
        if (decision.equals(lastTracedRequestDecision) && !changedRequest) return;
        boolean timingTransition = diagnostic != null && (changedRequest || lastTracedRequestDecision == null
            || lastTracedRequestDecision.reason() != decision.reason());
        lastTracedRequestDecision = decision;
        lastTracedRequestStructure = diagnostic == null ? "" : diagnostic.structure();
        appendRequestTrace("+" + (nativeStarted < 0 ? 0 : at - nativeStarted) + "ms "
            + decision.reason().name() + " " + bounded(decision.summary(), 220)
            + (timingTransition ? timingRequestTrace(decision, diagnostic, observed, established, contact, wall, eligible) : ""));
    }
    private void appendRequestTrace(String entry) {
        requestDecisionTrace.addLast(bounded(entry, REQUEST_TRACE_ENTRY_LIMIT));
        int length = Math.max(0, requestDecisionTrace.size() - 1) * 3;
        for (String line : requestDecisionTrace) length += line.length();
        while (requestDecisionTrace.size() > 8 || length > REQUEST_TRACE_TOTAL_LIMIT) {
            length -= requestDecisionTrace.removeFirst().length();
            if (!requestDecisionTrace.isEmpty()) length -= 3;
        }
    }
    private record TraceTemplate(String collection, ReaderProfileMatcher.Profile profile) {}
    /** Only a new timing rejection or changed rejected request pays for template formatting.
     * Use the exact evaluated vector and evaluation-time provenance. This does not
     * call a matcher, change a decision or create another measurement/publication. */
    private static String timingRequestTrace(ReaderProfileMatcher.RequestDecision decision,
                                             RequestDiagnostic current,
                                             List<ReaderProfileMatcher.Profile> observed, List<ReaderProfileMatcher.Profile> established,
                                             String contact, long wall, Set<String> eligible) {
        Map<String,TraceTemplate> firstByAid = new TreeMap<>();
        collectTraceTemplates(firstByAid, observed, true, decision, contact, wall, eligible);
        collectTraceTemplates(firstByAid, established, false, decision, contact, wall, eligible);
        StringBuilder out = new StringBuilder(" · 请求对照(tech/kind:cmd；首项@相对us，后项+间隔us；段前=真实边界) 当前=")
            .append(current.text());
        int total = 0, shown = 0, activeCards = 0;
        for (var relation : decision.relations().values()) {
            total += relation.active(); if (relation.active() > 0) activeCards++;
        }
        for (var entry : firstByAid.entrySet()) {
            if (shown == 2) break;
            TraceTemplate template = entry.getValue(); var profile = template.profile();
            out.append(" · 模板[").append(bounded(entry.getKey(), 64))
                .append(" 可用").append(decision.relations().get(entry.getKey()).active()).append("条/展示首条 ")
                .append(ReaderLearningHistory.id(template.collection(), profile)).append(" ").append(profile.origin())
                .append("]=").append(requestDiagnostic(profile.events(), 300).text());
            shown++;
        }
        return out.append(" · 可用模板共").append(total).append("条/").append(activeCards)
            .append("卡，展示").append(shown).append("条，其余省略").append(Math.max(0, total - shown)).append("条").toString();
    }
    private static void collectTraceTemplates(Map<String,TraceTemplate> firstByAid,
                                              List<ReaderProfileMatcher.Profile> input, boolean observed,
                                              ReaderProfileMatcher.RequestDecision decision,
                                              String contact, long wall, Set<String> eligible) {
        for (int i = 0; i < Math.min(120, input.size()); i++) {
            var profile = input.get(i);
            if (!eligible.contains(profile.aid()) || !decision.relations().containsKey(profile.aid())
                    || firstByAid.containsKey(profile.aid())) continue;
            // Same source/age/contact predicates as completeRequestDecision;
            // no sequence, prefix, timing or adaptive matching is repeated here.
            boolean usable = observed ? ReaderProfileMatcher.trialAvailable(profile, wall) && !profile.contact().equals(contact)
                : profile.settled() && profile.supportsLabel() && profile.wall() > 0 && wall >= profile.lastSeen()
                    && !profile.contact().isEmpty() && !profile.contact().equals(contact);
            if (usable) firstByAid.put(profile.aid(), new TraceTemplate(observed ? "observedProfiles" : "profiles", profile));
        }
    }
    private record RequestDiagnostic(String structure, String text) {}
    private record DiagnosticPhase(String boundary, List<ReaderProfileMatcher.Event> commands) {}
    /** Diagnostic projection only: keep every access and every command between
     * the actual immediate leading anchor and last access in each real phase.
     * Public-only phases cannot bury these commands. No matching, deduplication
     * of accesses or timestamp splicing is performed here. */
    private static RequestDiagnostic requestDiagnostic(List<ReaderProfileMatcher.Event> data, int characters) {
        List<DiagnosticPhase> phases = new ArrayList<>();
        List<ReaderProfileMatcher.Event> phase = new ArrayList<>();
        String boundary = "起始"; long previous = -1, commandAt = -1;
        for (var event : data) {
            String nextBoundary = event.kind() == 16 || event.kind() == 17 ? "|" + event.kind()
                : previous >= 0 && event.micros() < previous ? "↶" : "";
            previous = event.micros();
            if (nextBoundary.isEmpty() && event.command() != 0 && commandAt >= 0
                    && (event.micros() <= commandAt || event.micros() - commandAt > 1000000))
                nextBoundary = "间隔";
            if (!nextBoundary.isEmpty()) {
                retainDiagnosticPhase(phases, boundary, phase);
                phase.clear(); boundary = nextBoundary; commandAt = -1;
            }
            if (event.command() != 0) { phase.add(event); commandAt = event.micros(); }
        }
        retainDiagnosticPhase(phases, boundary, phase);
        StringBuilder structure = new StringBuilder(), text = new StringBuilder();
        long base = data.isEmpty() ? 0 : data.get(0).micros(); int retained = 0, accesses = 0;
        for (var value : phases) {
            if (text.length() > 0) text.append(';');
            boolean anchored = !diagnosticAccess(value.commands().get(0));
            text.append(value.boundary()).append(anchored ? "[" : "[无前锚点:");
            structure.append(value.boundary()).append(anchored ? '[' : '?');
            long last = -1;
            for (var event : value.commands()) {
                if (last >= 0) { text.append(','); structure.append(','); }
                String key = event.technology() + "/" + event.kind() + ":" + Integer.toHexString(event.command());
                text.append(key).append(last < 0 ? "@" : "+").append(last < 0 ? event.micros() - base : event.micros() - last);
                structure.append(key).append('@').append(last < 0 ? 0 : event.micros() - last);
                last = event.micros(); retained++; if (diagnosticAccess(event)) accesses++;
            }
            text.append(']'); structure.append(']');
        }
        String result = data.size() + "项/请求" + accesses + "项/含请求" + phases.size() + "段/省略外围"
            + (data.size() - retained) + "项{" + text + "}";
        return new RequestDiagnostic(structure.toString(), result.length() <= characters ? result
            : bounded(result, characters - 6) + "(字符截断)");
    }
    private static boolean diagnosticAccess(ReaderProfileMatcher.Event event) {
        return ProtocolFeatures.requestShape(event.command()) || ProtocolFeatures.accessCommand(event.command());
    }
    private static void retainDiagnosticPhase(List<DiagnosticPhase> out, String boundary,
                                              List<ReaderProfileMatcher.Event> phase) {
        int first = -1, last = -1;
        for (int i = 0; i < phase.size(); i++) if (diagnosticAccess(phase.get(i))) {
            if (first < 0) first = i; last = i;
        }
        if (first >= 0) out.add(new DiagnosticPhase(boundary, List.copyOf(phase.subList(Math.max(0, first - 1), last + 1))));
    }
    static Object field(Object object,String name) throws Exception {
        Field f=object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    boolean enabled() {
        long now=SystemClock.elapsedRealtime();
        if (checked>=0 && now-checked<1000) return enabled;
        boolean previouslyEnabled = enabled;
        checked=now; enabled=false; publisherAccepted=false;
        try {
            if(context==null) {
                Context candidate=(Context)Reflect.call(Class.forName("android.app.ActivityThread"),"currentApplication");
                if(candidate==null) { initState = "Application 尚未就绪"; return false; }
                var p=candidate.getPackageManager().getPackageInfo(Contract.NFC,0);
                if(!"17".equals(p.versionName)||p.getLongVersionCode()!=37) { context = candidate; initState = "NFC版本不匹配：" + p.versionName + "/" + p.getLongVersionCode(); return false; }
                var wallet=candidate.getPackageManager().getPackageInfo(Contract.WALLET,0);
                if(!Contract.compatible(wallet.versionName,wallet.getLongVersionCode())) { context = candidate; initState = "智能卡版本不匹配"; return false; }
                // Commit initialization only after both package queries succeed. A
                // transient failure must keep bounded bootstrap retries available.
                context = candidate;
                initState = "初始化完成";
                try { featureState = String.valueOf(Reflect.call(loader.loadClass("com.android.nfc.Feature"), "isSelectCardSupported")); }
                catch (Exception e) { featureState = "读取失败：" + e.getClass().getSimpleName(); }
                load();
            }
            if (!initState.equals("初始化完成") && nativeWorker != null) return false;
            registerLearningControl();
            Bundle request = learningPublisherIdentity();
            request.putLong("readerStoredGeneration", generation);
            Bundle b=context.getContentResolver().call(Uri.parse("content://"+EnvironmentProvider.AUTHORITY),"readerConfig",null,request);
            if (b != null) clearDiagnosticHistory(b);
            publisherAccepted = b != null && b.get("candidateSchema") instanceof Integer schema
                && schema == EnvironmentProvider.CANDIDATE_SCHEMA && Boolean.TRUE.equals(b.get("readerLearningAccepted"));
            if (!publisherAccepted) {
                cancelPending(); if (previouslyEnabled) resetContactEvidence();
                result = "原生协议发布者尚未取得当前格式授权"; return false;
            }
            enabled=b.getBoolean("enabled");
            if (b != null) {
                applyPauseBoundary(b, now);
                readerLearningKnownRevision = b.getLong("readerLearningKnownRevision", -1);
                if (enabled && !previouslyEnabled) {
                    contactStarts.clear(); contactHistorySince = now; contactHistoryEvictedThrough = -1;
                }
                ArrayList<String> allowed = b.getStringArrayList("accessAids");
                Set<String> nextAids = allowed == null ? Set.of() : Set.copyOf(allowed);
                if ((!qualifiedRequestAid.isEmpty() || !candidateRequestConflicts.isEmpty()) && !accessAids.equals(nextAids)) {
                    candidateRequestConflicts = candidateConflictEligible = Set.of(); candidateConflictAt = -1;
                    publishCandidate("", now);
                }
                accessAids = nextAids;
                if (!reconcileReaderGeneration(b, now)) { enabled = false; return false; }
                readVisitSources(b, now);
                executionBoundary(b, now);
                reconcileSavedSources();
                ArrayList<Bundle> rejections = b.getParcelableArrayList("rejections");
                if (rejections != null) for (Bundle rejected : rejections) {
                    long at = rejected.getLong("at", -1);
                    String rejectionId = rejected.getString("id", "");
                    if (at < 0 || at > now || rejectionId.isEmpty() || rejectionId.length() > 80 || handledRejections.contains(rejectionId)) continue;
                    String aid = rejected.getString("aid", "");
                    Object rawReference = rejected.get("referenceId");
                    if (rawReference != null && !(rawReference instanceof String text && text.isEmpty())) {
                        // Malformed/non-correction reference feedback cannot fall back
                        // to the broader same-family correction path.
                        if (rawReference instanceof String reference && reference.length() <= 120
                                && "correction".equals(rejected.getString("cause"))) {
                            try { rejectReference(Contract.normalizeAid(aid), reference, now); }
                            catch (IllegalArgumentException malformedAid) { /* Keep every teacher when the named target is invalid. */ }
                        }
                        rememberRejection(rejectionId); continue;
                    }
                    String rejectedSession = rejected.getString("session", "");
                    Use used = null;
                    for (var iterator = recentUses.descendingIterator(); iterator.hasNext();) {
                        Use item = iterator.next();
                        if (item.aid.equals(aid) && at >= item.at && at - item.at <= 45000
                                && (rejectedSession.isEmpty() || rejectedSession.equals(item.session))) { used = item; break; }
                    }
                    List<ReaderProfileMatcher.Event> rejectedData = used != null ? used.data
                        : rejectedSession.isEmpty() && aid.equals(pendingAid) && at >= pendingAt && at - pendingAt <= 45000 ? pendingData : List.of();
                    if (!rejectedData.isEmpty()) {
                        boolean trialWithdrawn = revokeTrials(aid, rejectedData);
                        String correctedContact = used == null ? rejectedSession : used.session;
                        long wall = System.currentTimeMillis();
                        for (var p : List.copyOf(profiles)) if (p.aid().equals(aid)
                                && !correctedContact.isEmpty() && correctedContact.equals(p.contact())
                                && p.wall() > 0 && wall >= p.wall() && wall - p.wall() <= 45000)
                            withdrawProfile("profiles", p, "本次接触被重试或纠正，原记录保留");
                        boolean explicit = !"retry".equals(rejected.getString("cause"));
                        if (explicit) for (var p : List.copyOf(profiles)) {
                            boolean same = ProtocolFeatures.patterns(rejectedData).isEmpty()
                                ? ReaderProfileMatcher.match(rejectedData, p.events()) >= 4
                                : ProtocolFeatures.sameFamily(rejectedData, p.events());
                            if (p.aid().equals(aid) && same)
                                withdrawProfile("profiles", p, "明确纠正撤回了同类协议关联，等待复核");
                        }
                        for (var p : List.copyOf(observedProfiles)) if (p.aid().equals(aid)
                                && !correctedContact.isEmpty() && correctedContact.equals(p.contact()))
                            withdrawProfile("observedProfiles", p, "本次接触被重试或纠正，原观察保留");
                        if (!correctedContact.isEmpty()) blockLearningContact(correctedContact);
                        save();
                        if (aid.equals(pendingAid) && (ReaderProfileMatcher.match(rejectedData, pendingData) >= 4
                                || ReaderProfileMatcher.sameTrialProtocol(rejectedData, pendingData))) cancelPending();
                        if ((aid.equals(predictedAid) || candidateScores.containsKey(aid)) && (ReaderProfileMatcher.match(rejectedData, nativeEvents) >= 4
                                || ReaderProfileMatcher.sameTrialProtocol(rejectedData, nativeEvents))) publishCandidate("", now);
                        result = explicit ? "明确纠正：相关协议关联保留待复核，未删除其他读卡器历史"
                            : trialWithdrawn ? "重试：已撤回该协议的临时试用关联，保留历史独立证据" : "重试：只撤回本次关联，保留历史独立证据";
                    }
                    rememberRejection(rejectionId);
                }
            }
            if (!enabled) {
                cancelPending();
                if (previouslyEnabled) resetContactEvidence();
            }
            if (b != null) readLearningControls(b);
        } catch(Exception e) { enabled=false; publisherAccepted=false; cancelPending(); if (previouslyEnabled) resetContactEvidence(); result="读卡器开关读取失败："+e.getClass().getSimpleName(); }
        return enabled;
    }
    private boolean reconcileReaderGeneration(Bundle config, long now) {
        if (!(config.get("generation") instanceof Long target) || target < 0)
            throw new IllegalArgumentException("Invalid reader generation");
        if (target == generation) {
            if (config.getBoolean("readerClearPending", false)) reportReaderClear(target, "OK", "原生协议清空已持久保存");
            return true;
        }
        cancelPending(); resetContactEvidence(); observationFloor = Math.max(observationFloor, now);
        if (target < generation) {
            protocolStorage = "协议代次倒退，已暂停原生学习";
            reportReaderClear(target, "SAVE_FAILED", protocolStorage); return false;
        }
        if (readerClearTarget != target) { readerClearTarget = target; readerClearRetries = 0; }
        SharedPreferences stored = prefs(); Map<String,?> before = new HashMap<>(stored.getAll()); boolean committed;
        try {
            committed = stored.edit().putInt("schema", MEMORY_SCHEMA).putLong("generation", target)
                .putString("profiles", "[]").putString("observedProfiles", "[]").putString("scenes", "[]").commit();
        } catch (RuntimeException failure) { committed = false; }
        if (!committed) {
            restoreReaderPreferenceCache(stored, before);
            protocolStorage = "原生协议清空保存失败，保留旧代次并等待重试"; result = protocolStorage;
            reportReaderClear(target, "SAVE_FAILED", protocolStorage); scheduleReaderClearRetry(); return false;
        }
        generation = target; readerClearTarget = -1; readerClearRetries = 0;
        if (readerClearRetryTask != null && nativeWorker != null) nativeWorker.removeCallbacks(readerClearRetryTask);
        readerClearRetryTask = null;
        encodedProfiles.clear(); encodedHistory.clear(); learningHistory.resetForGeneration(); blockedLearningContacts.clear();
        learnedRowsRevision = -1; readerLearningKnownRevision = -1;
        profiles.clear(); observedProfiles.clear(); scenes.clear(); recentUses.clear(); learnedPhysicalSession = -1;
        associationCutoff = now; associationStatus = "学习已清空，等待新的接触";
        discardedProtocolRows = 0; visitSources.clear();
        protocolStorage = "当前协议记忆已持久清空"; result = protocolStorage;
        reportReaderClear(target, "OK", protocolStorage); return true;
    }
    private static void restoreReaderPreferenceCache(SharedPreferences stored, Map<String,?> before) {
        try {
            SharedPreferences.Editor rollback = stored.edit();
            for (String key : List.of("schema", "generation", "profiles", "observedProfiles", "scenes")) {
                Object value = before.get(key);
                if (value instanceof String text) rollback.putString(key, text);
                else if (value instanceof Long number) rollback.putLong(key, number);
                else if (value instanceof Integer number) rollback.putInt(key, number);
                else rollback.remove(key);
            }
            rollback.commit();
        } catch (RuntimeException ignored) { /* The in-memory runtime still refuses the unconfirmed generation. */ }
    }
    private void reportReaderClear(long target, String code, String reason) {
        if (context == null) return;
        Bundle receipt = learningPublisherIdentity(); receipt.putLong("generation", target);
        receipt.putString("code", code); receipt.putString("reason", reason);
        try { context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerClearResult", null, receipt); }
        catch (RuntimeException unavailable) { /* A later config/status handshake retries this same generation. */ }
    }
    private void scheduleReaderClearRetry() {
        if (nativeWorker == null || readerClearRetryTask != null || readerClearRetries >= 3) return;
        long delay = new long[]{1000, 4000, 15000}[readerClearRetries++];
        readerClearRetryTask = () -> {
            readerClearRetryTask = null;
            nativePost(() -> { checked = -1; enabled(); publish(true); });
        };
        nativeWorker.postDelayed(readerClearRetryTask, delay);
    }
    private void applyPauseBoundary(Bundle config, long now) {
        if (!(config.get("pauseRevision") instanceof Long revision) || revision < 0
                || !(config.get("pausedAt") instanceof Long at)
                || (revision == 0 ? at != -1 : at < 0))
            throw new IllegalArgumentException("Reader control contract mismatch");
        if (pauseRevision >= 0 && revision != pauseRevision) {
            cancelPending(); resetContactEvidence();
            // Only a transition observed by this process establishes an elapsed-time
            // cutoff. A persisted timestamp from a previous boot must not block new RF.
            observationFloor = Math.max(observationFloor, at >= 0 && at <= now ? at : now);
            contactStarts.clear(); contactHistorySince = observationFloor; contactHistoryEvictedThrough = -1;
            result = "智能选卡曾暂停，已取消暂停前的待提交观察";
        }
        pauseRevision = revision;
    }
    private void rememberRejection(String id) {
        handledRejections.add(id);
        while (handledRejections.size() > 64) handledRejections.remove(handledRejections.iterator().next());
    }
    private void readLearningControls(Bundle config) {
        ArrayList<?> controls = config.getParcelableArrayList("readerLearningControls");
        if (controls == null || controls.size() > 32) return;
        for (Object raw : controls) if (raw instanceof Bundle command) {
            Bundle answer;
            try { answer = learningControl(command); }
            catch (IllegalArgumentException | ClassCastException malformed) { continue; }
            catch (JSONException | RuntimeException failure) {
                // A record-operation failure is not a switch/configuration failure.
                // Preserve ordinary learning and let the bounded command journal retry.
                result = "协议记录操作失败：" + failure.getClass().getSimpleName(); continue;
            }
            if (answer == null) continue;
            try { context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY),
                "readerLearningControlResult", null, answer); }
            catch (RuntimeException unavailable) { /* The journal retries; the saved control identity makes replay idempotent. */ }
        }
    }
    private Bundle learningControl(Bundle command) throws JSONException {
        String control = command.getString("controlId", "");
        if (control.isEmpty() || control.length() > 80) return null;
        String id = command.getString("recordId", ""), aid = command.getString("aid", "");
        String contact = command.getString("contact", ""), action = command.getString("action", "");
        Bundle answer = new Bundle();
        answer.putString("controlId", control); answer.putString("recordId", id); answer.putString("aid", aid);
        answer.putString("contact", contact); answer.putString("action", action); answer.putLong("generation", generation);
        answer.putAll(learningPublisherIdentity());
        if (id.isEmpty() || id.length() > 160 || aid.isEmpty() || aid.length() > 64 || contact.isEmpty() || contact.length() > 120
                || !Set.of("revoke", "restore", "detail").contains(action)
                || !(command.get("generation") instanceof Long requestedGeneration) || requestedGeneration != generation
                || !(command.get("expectedRevision") instanceof Long expected) || expected <= 0
                || !(command.get("expiresAt") instanceof Long expires) || expires < 0)
            return learningControlAnswer(answer, null, "invalid", "操作身份或学习版本不匹配");
        if (SystemClock.elapsedRealtime() >= expires)
            return learningControlAnswer(answer, null, "expired", "请求已过期，请刷新记录状态");
        ReaderLearningHistory.Row row = learningHistory.get(id);
        if (row == null) return learningControlAnswer(answer, null, "missing", "这条协议记录已不在保留范围");
        if (!row.profile().aid().equals(aid) || !row.profile().contact().equals(contact))
            return learningControlAnswer(answer, row, "invalid", "协议记录身份不匹配");
        if (action.equals("detail")) {
            if (row.revision() != expected) return learningControlAnswer(answer, row, "stale", "记录状态已变化，请刷新后重试");
            answer.putAll(learningRow(row, 60));
            return learningControlAnswer(answer, row, "detail", row.reason());
        }
        if (row.controlId().equals(control)) {
            if (action.equals("revoke") != row.outcome().equals("revoked"))
                return learningControlAnswer(answer, row, "invalid", "操作编号已被其他动作使用");
            writeLearningHistory(true);
            if (row.outcome().equals("conflict")) putLearningConflicts(answer, row);
            return learningControlAnswer(answer, row, row.outcome(), row.reason());
        }
        if (row.revision() != expected) return learningControlAnswer(answer, row, "stale", "记录状态已变化，请刷新后重试");
        if (action.equals("restore") && row.active()) return learningControlAnswer(answer, row, "stale", "这条协议记录当前已生效");
        var profile = row.profile();
        String status, outcome, reason;
        if (action.equals("revoke")) {
            status = "withdrawn"; outcome = "revoked"; reason = "用户撤销了这条协议学习记录";
        } else {
            List<ReaderLearningHistory.Row> conflicts = learningHistory.rows().stream()
                .filter(other -> other.active() && !other.id().equals(id)
                    && ReaderLearningHistory.overlaps(profile, other.profile())).collect(java.util.stream.Collectors.toList());
            boolean sourceConflict = visitSources.containsKey(contact) && !visitOrigin(aid, contact).equals(profile.origin());
            boolean capacity = collection(row.collection()).size() >= (row.collection().equals("profiles") ? 120 : 48);
            boolean eligible = accessAids.contains(aid) && profile.wall() <= System.currentTimeMillis();
            boolean quarantined = !conflicts.isEmpty() || sourceConflict || capacity || !eligible;
            status = quarantined ? "quarantined" : "active"; outcome = quarantined ? "conflict" : "restored";
            reason = !conflicts.isEmpty() ? "恢复待复核：与其他卡的协议模板重叠（" + conflicts.stream()
                .map(other -> other.profile().aid()).distinct().limit(3).collect(java.util.stream.Collectors.joining("、")) + "）"
                : sourceConflict ? "恢复待复核：该接触的来源已被纠正"
                : capacity ? "恢复待复核：当前生效模板已达到保留上限"
                : !eligible ? "恢复待复核：卡片当前不可用或原观察时间异常"
                : "用户恢复了原协议记录；采样时间和原始确认级别不变";
        }
        long beforeRevision = learningHistory.revision();
        ReaderLearningHistory.Row next = learningHistory.control(row, status, reason, control, outcome);
        // The native worker serializes these changes with quiet-window callbacks.
        // Failed persistence leaves both evidence and its pending leases unchanged.
        try { writeLearningHistory(true); }
        catch (JSONException | RuntimeException failure) {
            learningHistory.rollbackControl(row, next, beforeRevision); encodedHistory.clear();
            throw failure;
        }
        // Retire leases before exposing the committed state to matching or callbacks.
        cancelPending(); blockLearningContact(contact); blockLearningContact(sessionKey());
        collection(row.collection()).removeIf(p -> ReaderLearningHistory.id(row.collection(), p).equals(id));
        if (next.active()) collection(row.collection()).add(profile);
        if (outcome.equals("conflict")) putLearningConflicts(answer, next);
        if (aid.equals(predictedAid) || candidateScores.containsKey(aid)) publishCandidate("", SystemClock.elapsedRealtime());
        result = reason; publishedAt = -1;
        return learningControlAnswer(answer, next, outcome, reason);
    }
    private static Bundle learningControlAnswer(Bundle answer, ReaderLearningHistory.Row row, String outcome, String reason) {
        answer.putBoolean("success", outcome.equals("revoked") || outcome.equals("restored") || outcome.equals("detail"));
        answer.putString("outcome", outcome); answer.putString("reason", reason);
        answer.putString("status", row == null ? "" : row.status()); answer.putLong("revision", row == null ? -1 : row.revision());
        return answer;
    }
    private void resetContactEvidence() {
        postHciPolling.clear(); stalledAids.clear(); stalledAid="";
        resetHciDiagnostics();
        commandBatches.clear(); clearReplayRequest();
        rawFieldOn = false; rawOffAt = -1; nativeFieldAt = -1; nativeStarted = -1;
        nativeLastAt = -1; nativeMeasurementId = "";
        measurementFingerprints.clear(); measurementAdmissionClosed = false;
        nativeEvents.clear(); protocolTrace.clear(); associationTrace.clear();
        trialTrace.clear(); trialLastAt=-1; trialClockFloor=-1; trialMeasurementId=""; closedTrial=null;
        nativeHciAid = ""; nativeHciAt = -1; nativeHciSession = -1; associationLastAt = -1;
        associationMeasurementId = "";
        nativeClockLast = -1; associationFirstBatch = associationAwaitPhase = associationControlled = false;
        nativeScene = ""; candidateScores = Map.of(); candidateEvidenceReady = false; candidateRequestComplete = false; candidateTrialAid = ""; predictedAid = ""; predictedAt = -1;
        resetRequestQualification(false);
    }
    private void resetRequestQualification(boolean invalidated) {
        requestTrace.clear(); conflictPhaseBoundaryPending = false; qualifiedRequest = List.of(); qualifiedRequestAid = "";
        qualifiedFirstRequestUnit = false;
        qualifiedRequestEligible = Set.of();
        qualifiedRequestExecution = "";
        requestQualifiedAt = requestObservedAt = -1; requestEpoch++;
        requestInvalidated = invalidated;
        requestDecision = null; requestDecisionAt = -1;
        if (!invalidated) {
            contactRequestQualified = false; requestDecisionTrace.clear(); lastTracedRequestDecision = null;
            lastTracedRequestStructure = "";
            candidateRequestConflicts = candidateConflictEligible = Set.of(); candidateConflictAt = requestEvidenceAt = -1;
            requestEvidence = List.of(); requestPositiveRevoked = false;
        }
    }
    private void revokeQualifiedRequest(String reason, long at, List<ReaderProfileMatcher.Event> incoming) {
        if (!qualifiedRequestAid.isEmpty()) {
            // Emit only on a real positive-to-revoked transition. This bounded
            // structural trace contains no NFC payload and adds no polling work.
            String events = incoming.stream().limit(6).map(e -> e.kind() + "/" + e.technology()
                + "/" + Integer.toHexString(e.command()) + "@" + e.micros())
                .collect(java.util.stream.Collectors.joining(","));
            appendRequestTrace("+" + (nativeStarted < 0 ? 0 : at - nativeStarted) + "ms 撤销资格 "
                + reason + " · RX年龄=" + (at - requestObservedAt) + "ms · epoch=" + requestEpoch
                + " · 触发(kind/tech/cmd@us)=" + events);
        }
        resetRequestQualification(true);
    }
    private void capturePresence(long at) {
        if(nativeHciAid.isEmpty() || !accessAids.contains(nativeHciAid) || nativeHciSession!=physicalSession || nativeHciAt<nativeStarted
                || at<nativeHciAt || at-nativeHciAt>3000
                || !rawFieldOn && (rawOffAt<0 || at-rawOffAt>TapExplorer.MIN_OFF_MS)) return;
        List<ReaderProfileMatcher.Event> data = associationTrace.snapshot(); long measuredAt = associationLastAt;
        boolean measuredRequest = ProtocolFeatures.hasRequestShape(data);
        if (!measuredRequest || trialLastAt > measuredAt) {
            List<ReaderProfileMatcher.Event> trial = trialTrace.snapshot();
            if (ProtocolFeatures.hasRequestShape(trial)) {
                data = trial; measuredAt = trialLastAt; measuredRequest = true;
            }
        }
        // A preserved recognition window is not a new request. Renew availability
        // only from an actually paired current command measurement, never TX time.
        if (!measuredRequest || measuredAt<nativeStarted || Math.abs(nativeHciAt-measuredAt)>3000
                || at<measuredAt || executionApplies(sessionKey()) && measuredAt<executionAt) return;
        long wall=System.currentTimeMillis()-(SystemClock.elapsedRealtime()-nativeHciAt);
        Set<String> matches=ReaderProfileMatcher.presenceMatches(data,
            observedProfiles.stream().filter(p -> accessAids.contains(p.aid())).collect(java.util.stream.Collectors.toList()),
            profiles.stream().filter(p -> accessAids.contains(p.aid())).collect(java.util.stream.Collectors.toList()),
            nativeHciAid,sessionKey(),wall);
        if(matches.isEmpty()) return;
        pendingPresence=new Presence(nativeHciAid,sessionKey(),physicalSession,generation,wall,matches);
        schedulePresence();
    }
    private void schedulePresence() {
        if(pendingPresence==null || nativeWorker==null || rawFieldOn) return;
        if(presenceTask!=null) nativeWorker.removeCallbacks(presenceTask);
        Presence receipt=pendingPresence;
        presenceTask=() -> {
            if(!gate.enter()) return;
            try {
                checked=-1;
                if(!enabled() || pendingPresence!=receipt || rawFieldOn || physicalSession!=receipt.session()
                        || generation!=receipt.generation() || !accessAids.contains(receipt.aid())) return;
                int changed=0;
                for(List<ReaderProfileMatcher.Profile> rows:List.of(profiles,observedProfiles)) for(int i=0;i<rows.size();i++) {
                    var p=rows.get(i);
                    if(receipt.aid().equals(p.aid()) && receipt.templates().contains(p.contact()) && receipt.wall()>p.lastSeen()
                            && (p.settled() && p.supportsLabel() || ReaderProfileMatcher.trialAvailable(p,receipt.wall()))) {
                        rows.set(i,new ReaderProfileMatcher.Profile(p.aid(),p.events(),p.settled(),p.wall(),p.contact(),p.origin(),p.trialEligible(),receipt.wall()));changed++;
                    }
                }
                if(changed>0) { presenceUpdates+=changed;save();result="已更新协议现场出现时间；原始关联与确认权重不变";publish(); }
            } catch(Exception e) { result="协议出现时间保存失败："+e.getClass().getSimpleName();publish(); }
            finally { if(pendingPresence==receipt) { pendingPresence=null;presenceTask=null; if(pendingTask==null) releaseLearningWindow(); } gate.leave(); }
        };
        holdLearningWindow();
        if (!nativeWorker.postDelayed(presenceTask, DailyLearning.QUIET_MS)) {
            presenceTask = null;
            if (pendingTask == null) releaseLearningWindow();
        }
    }
    private void holdLearningWindow() {
        if (learningWakeLock == null) {
            PowerManager power = context.getSystemService(PowerManager.class);
            if (power == null) return;
            learningWakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NfcSmart:Learning");
            learningWakeLock.setReferenceCounted(false);
        }
        learningWakeLock.acquire(DailyLearning.QUIET_MS + 2000);
    }
    private void releaseLearningWindow() {
        if(presenceTask!=null) return;
        if (learningWakeLock != null && learningWakeLock.isHeld()) learningWakeLock.release();
    }
    boolean retire() {
        if (!gate.retire()) return false;
        cancelPending();
        if (learningControlObserver != null && context != null) {
            try { context.getContentResolver().unregisterContentObserver(learningControlObserver); }
            catch (RuntimeException ignored) {}
            learningControlObserver = null;
        }
        if (nativeWorker != null) nativeWorker.removeCallbacksAndMessages(null);
        learningControlTask = null;
        extraFlushTask = null; extraDirty = false;
        readerClearRetryTask = null;
        nativeWorker = null;
        if (nativeThread != null) nativeThread.quitSafely();
        return true;
    }
    private void cancelPending() {
        pendingSerial++;
        if(nativeWorker!=null && presenceTask!=null) nativeWorker.removeCallbacks(presenceTask);
        presenceTask=null;pendingPresence=null;
        if (pendingHandler != null && pendingTask != null) pendingHandler.removeCallbacks(pendingTask);
        releaseLearningWindow();
        pendingTask = null; pendingAid = ""; pendingData = List.of(); pendingPhysicalSession = -1;
        pendingTargetHci = false;
        pendingLocalAssociation = false; pendingTrialAdvice=false;
        pendingTrialExecutionId = "";
        pendingTrialDiagnostic = "";
    }
    private void deferAssociation(Handler handler, Object reader, String aid, List<ReaderProfileMatcher.Event> data, boolean targetHci) {
        deferAssociation(handler,reader,aid,data,targetHci,false);
    }
    private void deferAssociation(Handler handler, Object reader, String aid, List<ReaderProfileMatcher.Event> data, boolean targetHci, boolean commandOnly) {
        long now = SystemClock.elapsedRealtime();
        if (learnedPhysicalSession == physicalSession) return;
        if (learningBlocked(aid, sessionKey())) return;
        // Only an executed control stamp can mark the native observation as our prediction.
        boolean wasPredicted = executionApplies(sessionKey()) && !"manual".equals(executionSource);
        if (stalledAids.contains(aid)) { associationStatus="本次卡片已有停滞证据，仅保留交换诊断"; return; }
        String trialRejection = trialExecutionRejection(handler, reader, aid, data, targetHci, commandOnly);
        String trialExecution = trialRejection.isEmpty() ? executionId : "";
        if (commandOnly && trialExecution.isEmpty()) return;
        boolean localAssociation = targetHci && handler==nativeWorker && reader==nativeReader
            && nativeHciSession==physicalSession && aid.equals(nativeHciAid) && nativeHciAt>=nativeStarted
            && usableTrialProtocol(data)
            && (!wasPredicted && !aid.equals(candidateTrialAid) || !trialExecution.isEmpty());
        String trialDiagnostic = !trialExecution.isEmpty() ? "执行与请求已配对，等待来源复核"
            : localAssociation ? "本次请求已配对，等待来源复核"
            : trialRejection;
        if (aid.equals(pendingAid) && pendingTask != null && pendingPhysicalSession == physicalSession) {
            // A later partial phase is not a replacement for an already paired template.
            // Keep the frozen useful observation; a later complete target phase may replace it.
            if (usableTrialProtocol(pendingData) && !usableTrialProtocol(data)) return;
            pendingData = List.copyOf(data); pendingPredicted |= wasPredicted; pendingTargetHci |= targetHci;
            pendingTrialOnly=commandOnly;
            pendingLocalAssociation=localAssociation; pendingTrialAdvice |= aid.equals(candidateTrialAid);
            pendingTrialExecutionId = trialExecution; pendingTrialDiagnostic = trialDiagnostic;
            noteHciPairing(aid, targetHci); return;
        }
        cancelPending(); pendingAid = aid; pendingData = data; pendingAt = now; pendingPredicted = wasPredicted;
        pendingTargetHci = targetHci;
        pendingTrialOnly=commandOnly;
        pendingLocalAssociation=localAssociation; pendingTrialAdvice=aid.equals(candidateTrialAid);
        pendingTrialExecutionId = trialExecution;
        pendingTrialDiagnostic = trialDiagnostic;
        pendingPhysicalSession = physicalSession;
        long ticket = pendingSerial, session = physicalSession;
        String pendingContact = sessionKey();
        pendingHandler = (Handler) handler;
        pendingTask = () -> {
            if (!gate.enter()) return;
            try {
                checked = -1;
                if (!enabled() || ticket != pendingSerial || pendingAid.isEmpty()) return;
                if(!accessAids.contains(pendingAid)) { cancelPending();result="目标卡已移出普通卡集合，取消待存关联";publish();return; }
                if (rawFieldOn || physicalSession != session || learningBlocked(pendingAid, pendingContact)) return;
                if (stalledAids.contains(pendingAid)) { cancelPending(); return; }
                // enabled() above rereads the latest contact provenance at commit time.
                // Keeping a model-selected card across RF contacts is still model-origin.
                EvidenceIdentity.Origin origin = visitOrigin(pendingAid, pendingContact);
                boolean explicit = origin == EvidenceIdentity.Origin.MANUAL || origin == EvidenceIdentity.Origin.NATIVE_RESULT;
                boolean passiveRepeat = origin == EvidenceIdentity.Origin.PASSIVE && !pendingPredicted
                    && !executionApplies(pendingContact) && pendingTargetHci
                    && !ReaderProfileMatcher.presenceMatches(pendingData, observedProfiles.stream()
                        .filter(p -> accessAids.contains(p.aid())).collect(java.util.stream.Collectors.toList()), settledProfiles(),
                        pendingAid, pendingContact, System.currentTimeMillis()).isEmpty();
                if (!explicit || passiveRepeat || pendingTrialOnly || (pendingPredicted || pendingTrialAdvice) && !explicit
                        || !independentVisit(pendingAid, pendingContact, pendingAt) || explicit && !pendingTargetHci) {
                    boolean executedTrial = origin == EvidenceIdentity.Origin.EXPLORATION && pendingTargetHci && !pendingTrialExecutionId.isEmpty()
                        && pendingTrialExecutionId.equals(executionId) && executionApplies(pendingContact)
                        && "exploration".equals(executionSource) && pendingAid.equals(executionAid);
                    // A card merely exchanging while selected is not a target label.
                    boolean localTrialSource = explicit;
                    boolean trial = !passiveRepeat && (executedTrial || pendingLocalAssociation && !pendingPredicted && !pendingTrialAdvice
                        && localTrialSource);
                    if (trial) pendingTrialDiagnostic = "可试用；门控结果未知";
                    else if (passiveRepeat) pendingTrialDiagnostic = "后续被动观察，不增加支持";
                    else if (!pendingTrialExecutionId.isEmpty()) pendingTrialDiagnostic = "执行或来源复核未通过；来源 " + origin;
                    else if (pendingLocalAssociation) pendingTrialDiagnostic = "本次来源或候选归因不允许新增试用";
                    retainObservation(new ReaderProfileMatcher.Profile(pendingAid, pendingData, false,
                        System.currentTimeMillis() - (SystemClock.elapsedRealtime() - pendingAt), pendingContact,
                        explicit && !pendingTargetHci ? EvidenceIdentity.Origin.UNATTRIBUTED : origin, trial));
                    save(); result = passiveRepeat ? "已保存被动后续请求采样；原关系、试用资格及支持次数不变，门控结果未知"
                        : trial ? "已保存首次协议关联，下次严格匹配可试用；门控结果未知"
                        : "受控或来源不明的协议观察已保留，不增加匹配支持次数";
                } else {
                    addProfile(pendingAid, pendingData, origin);
                    pendingTrialDiagnostic = "独立来源关联；门控结果未知";
                    result = explicit ? "明确目标协议关联已保存；下次精确区分匹配可用（非放行确认）"
                        : "最后感应结束后12.5秒无重试，形成一条推断关联（非放行确认）";
                }
                learnedPhysicalSession = session;
                associationStatus=result + " · 片段 " + pendingData.size() + " · 来源 " + origin;
                // Retain the last record for a late correction until a new HCI replaces it.
                pendingTask = null; publish();
            } catch (Exception e) { result = "协议关联提交失败：" + e.getClass().getSimpleName(); publish(); }
            finally { if (ticket == pendingSerial) releaseLearningWindow(); gate.leave(); }
        };
        noteHciPairing(aid, targetHci);
        if (rawFieldOn) holdLearningWindow();
        else scheduleAssociation();
        associationStatus=(commandOnly ? "命令级临时关联" : "阶段协议关联") + "已配对目标HCI，等待安静提交";
        result = "协议关联等待移开后的安静窗口；连续重试不增加次数"; publish();
    }
    private void scheduleAssociation() {
        if (measurementAdmissionClosed || pendingTask == null || pendingHandler == null || rawFieldOn) return;
        pendingHandler.removeCallbacks(pendingTask);
        holdLearningWindow();
        if (!pendingHandler.postDelayed(pendingTask, DailyLearning.QUIET_MS)) releaseLearningWindow();
    }
    private List<ReaderProfileMatcher.Profile> settledProfiles() {
        long now = System.currentTimeMillis();
        return profiles.stream().filter(p -> p.settled() && p.supportsLabel() && accessAids.contains(p.aid())
            // Keep mature protocol memory across calendar age. Missing provenance or
            // a future timestamp stays retained for review, without executable support.
            && p.wall() > 0 && now >= p.wall() && !p.contact().isEmpty()).collect(java.util.stream.Collectors.toList());
    }
    private void addProfile(String aid, List<ReaderProfileMatcher.Event> data, EvidenceIdentity.Origin origin) throws JSONException {
        if (ReaderProfileMatcher.match(data, data) < 4 || learningBlocked(aid, sessionKey())) return;
        observations++;
        long wall = System.currentTimeMillis();
        if (aid.equals(pendingAid)) wall -= Math.max(0, SystemClock.elapsedRealtime() - pendingAt);
        ReaderProfileMatcher.Profile next = new ReaderProfileMatcher.Profile(aid, data, true, wall, sessionKey(), origin);
        int existing = -1;
        for (int i = 0; i < profiles.size(); i++) if (aid.equals(profiles.get(i).aid())
                && sessionKey().equals(profiles.get(i).contact())) { existing = i; break; }
        if (existing >= 0) profiles.set(existing, next); else profiles.add(next);
        List<ReaderProfileMatcher.Profile> beforeTrim = List.copyOf(profiles);
        ReaderProfileMatcher.trim(profiles);
        for (var p : beforeTrim) if (!profiles.contains(p)) withdrawProfile("profiles", p, "协议模板达到保留上限，原记录转入历史");
        save();
    }
    private SharedPreferences prefs(){return context.getSharedPreferences("nfc_probe_reader_v1",0);}
    /** No migration: pre-schema protocol memories are intentionally discarded. */
    private boolean prepareStorage() throws JSONException {
        SharedPreferences stored = prefs();
        if (Integer.valueOf(MEMORY_SCHEMA).equals(stored.getAll().get("schema"))) return true;
        boolean previous = stored.contains("profiles") || stored.contains("observedProfiles") || stored.contains("scenes");
        Map<String,?> before = new HashMap<>(stored.getAll());
        try {
            if (!stored.edit().remove("profiles").remove("observedProfiles").remove("scenes")
                    .putInt("schema", MEMORY_SCHEMA).commit()) throw new JSONException("Cannot reset protocol storage");
        } catch (JSONException | RuntimeException failure) {
            // A failed reset can already expose the new schema in Android's cache.
            // Restore it before any later write or retry can treat that schema as durable.
            restoreReaderPreferenceCache(stored, before);
            throw failure;
        }
        encodedProfiles.clear(); encodedHistory.clear(); learningHistory.clear(); learnedRowsRevision = -1;
        protocolStorage = previous ? "旧格式协议记忆已删除，从新记录开始" : "新协议记忆已初始化";
        return false;
    }
    private void syncLearningHistory() {
        for (String name : List.of("profiles", "observedProfiles")) learningHistory.reconcile(name, collection(name));
    }
    private void save() throws JSONException { save(false); }
    private void save(boolean durable) throws JSONException {
        prepareStorage(); syncLearningHistory();
        writeLearningHistory(durable);
    }
    private void writeLearningHistory(boolean durable) throws JSONException {
        SharedPreferences stored = prefs();
        Map<String,?> before = durable ? new HashMap<>(stored.getAll()) : null;
        try {
            SharedPreferences.Editor editor = stored.edit().putInt("association_policy",1);
            writeRows(editor, "profiles", profiles); writeRows(editor, "observedProfiles", observedProfiles);
            if (durable) {
                if (!editor.commit()) throw new JSONException("Cannot save protocol control");
            } else editor.apply();
            if (!profiles.isEmpty() || !observedProfiles.isEmpty())
                protocolStorage = "当前协议记录已更新";
        } catch (JSONException | RuntimeException failure) {
            // A failed commit can already have changed Android's process cache.
            // A later scenes-only write must not persist the failed record operation.
            if (durable) restoreReaderPreferenceCache(stored, before);
            throw failure;
        }
    }
    private void load() {
        encodedProfiles.clear(); encodedHistory.clear(); learningHistory.clear(); learnedRowsRevision = -1;
        try {
            Object storedGeneration = prefs().getAll().get("generation");
            generation = storedGeneration instanceof Long value && value >= 0 ? value : 0;
            if (!prepareStorage()) { profiles.clear(); observedProfiles.clear(); scenes.clear(); return; }
            long discarded = discardedProtocolRows;
            loadRows("profiles", profiles, 120); loadRows("observedProfiles", observedProfiles, 48); loadRows("scenes", scenes, 120);
            if (!Integer.valueOf(1).equals(prefs().getAll().get("association_policy"))) {
                for (var profile : List.copyOf(observedProfiles))
                    if (profile.trialEligible() && !Set.of(EvidenceIdentity.Origin.MANUAL,EvidenceIdentity.Origin.NATIVE_RESULT).contains(profile.origin()))
                        withdrawProfile("observedProfiles",profile,"旧版未知交换试用缺少停滞复核，已停用并保留原记录");
                save(true);
            }
            if (discardedProtocolRows != discarded) {
                save(); saveScenes(); protocolStorage = "无效协议记录已丢弃，不兼容补字段";
            } else protocolStorage = "当前格式协议记忆已恢复";
        } catch (JSONException | RuntimeException invalid) {
            profiles.clear(); observedProfiles.clear(); scenes.clear(); learningHistory.clear();
            protocolStorage = "协议存储初始化失败：" + invalid.getClass().getSimpleName();
        }
    }
    private void loadRows(String key, List<ReaderProfileMatcher.Profile> target, int limit) {
        List<ReaderProfileMatcher.Profile> accepted = new ArrayList<>();
        try {
            Object stored = prefs().getAll().get(key); if (stored == null) stored = "[]";
            if (!(stored instanceof String text) || text.length() > 524288) throw new JSONException("Unsupported profile envelope");
            LearningPersistence.validateEnvelope(text, 524288, 8, 150000);
            JSONTokener tokener = new JSONTokener(text); Object decoded = tokener.nextValue();
            if (!(decoded instanceof JSONArray all) || tokener.nextClean() != 0) throw new JSONException("Unsupported profile envelope");
            Map<String, JSONObject> unique = new LinkedHashMap<>();
            Set<String> identities = new HashSet<>();
            for (int i = 0; i < all.length(); i++) {
                Object raw = all.get(i);
                try {
                    if (!(raw instanceof JSONObject row) || !(row.get("id") instanceof String id)
                            || id.isEmpty() || id.length() > (key.equals("scenes") ? 80 : 160))
                        throw new JSONException("Unrecognized profile identity");
                    // Even a damaged state with the same identity makes its active twin
                    // ambiguous. Resolve identities before parsing state or applying capacity.
                    if (!identities.add(id)) {
                        discardedProtocolRows += unique.remove(id) == null ? 1 : 2;
                        continue;
                    }
                    unique.put(id, row);
                } catch (JSONException | IllegalArgumentException invalid) { discardedProtocolRows++; }
            }
            for (JSONObject row : unique.values()) {
                try {
                    var profile = readProfile(row, key);
                    var history = key.equals("scenes") ? null : readHistoryRow(row, key, profile);
                    if (history == null) {
                        if (accepted.size() >= limit) throw new JSONException("Excessive active profiles");
                        accepted.add(profile);
                    } else {
                        if (history.active() && accepted.size() >= limit) throw new JSONException("Excessive active profiles");
                        learningHistory.restoreStored(history);
                        if (history.active()) accepted.add(profile);
                    }
                } catch (JSONException | IllegalArgumentException invalid) { discardedProtocolRows++; }
            }
            target.clear(); target.addAll(accepted);
        } catch (JSONException | RuntimeException invalid) {
            target.clear(); discardedProtocolRows++;
        }
    }
    private static ReaderProfileMatcher.Profile readProfile(JSONObject row, String key) throws JSONException {
        boolean scene = key.equals("scenes");
        Set<String> allowed = scene ? Set.of("id", "events") : Set.of("aid", "events", "settled", "wall", "seen", "contact", "origin", "trialEligible",
            "id", "status", "reason", "revision", "controlId", "outcome");
        if (row.length() != allowed.size()) throw new JSONException("Incomplete protocol row");
        for (Iterator<String> names = row.keys(); names.hasNext();) if (!allowed.contains(names.next())) throw new JSONException("Unknown profile field");
        Object rawId = row.get(scene ? "id" : "aid");
        if (!(rawId instanceof String id) || id.isEmpty() || id.length() > 80) throw new JSONException("Invalid profile identity");
        if (!scene) id = Contract.normalizeAid(id);
        JSONArray rawEvents = row.getJSONArray("events");
        if (rawEvents.length() == 0 || rawEvents.length() > 60) throw new JSONException("Invalid event count");
        List<ReaderProfileMatcher.Event> events = new ArrayList<>();
        for (int i = 0; i < rawEvents.length(); i++) {
            JSONArray event = rawEvents.getJSONArray(i);
            if (event.length() != 4) throw new JSONException("Unknown event format");
            int technology = (int) profileNumber(event.get(0), 255), kind = (int) profileNumber(event.get(1), 255);
            long micros = profileNumber(event.get(2), Long.MAX_VALUE);
            // NativeLx's established command namespace includes anticollision mode
            // (0x9320/0x9370) and tagged Type B commands (0x10005/0x1001d).
            int command = (int) profileNumber(event.get(3), 0x1ffff);
            events.add(new ReaderProfileMatcher.Event(technology, kind, micros, command));
        }
        if (scene) return new ReaderProfileMatcher.Profile(id, events);
        Object rawSettled = row.get("settled"), rawContact = row.get("contact");
        if (!(rawSettled instanceof Boolean) || !(rawContact instanceof String))
            throw new JSONException("Invalid profile provenance");
        String contact = (String) rawContact;
        if (contact.isEmpty() || contact.length() > 120) throw new JSONException("Invalid contact identity");
        long wall = profileNumber(row.get("wall"), Long.MAX_VALUE);
        if (wall == 0) throw new JSONException("Missing observation time");
        boolean settled = (Boolean) rawSettled;
        if (key.equals("observedProfiles") && settled) throw new JSONException("Observation cannot be settled");
        if (!(row.get("origin") instanceof String name)
                || !Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT", "MODEL", "EXPLORATION", "UNATTRIBUTED").contains(name))
            throw new JSONException("Invalid profile origin");
        EvidenceIdentity.Origin origin = EvidenceIdentity.Origin.valueOf(name);
        if (settled && !Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT").contains(name)) throw new JSONException("Invalid settled source");
        Object rawTrial = row.get("trialEligible");
        if (!(rawTrial instanceof Boolean)) throw new JSONException("Invalid trial flag");
        boolean trial = Boolean.TRUE.equals(rawTrial);
        if (trial && (!key.equals("observedProfiles") || Boolean.TRUE.equals(rawSettled))) throw new JSONException("Trial cannot be settled");
        long seen=profileNumber(row.get("seen"),Long.MAX_VALUE);
        if(seen<wall) throw new JSONException("Presence precedes original observation");
        return new ReaderProfileMatcher.Profile(id, events, settled, wall, contact, origin, trial,seen);
    }
    private static long profileNumber(Object raw, long maximum) throws JSONException {
        if (!(raw instanceof Integer) && !(raw instanceof Long)) throw new JSONException("Invalid profile integer");
        Number number = (Number) raw;
        long value = number.longValue();
        if (value < 0 || value > maximum)
            throw new JSONException("Invalid profile number");
        return value;
    }
    private static ReaderLearningHistory.Row readHistoryRow(JSONObject value, String collection,
                                                              ReaderProfileMatcher.Profile profile) throws JSONException {
        for (String name : List.of("id", "status", "reason", "controlId", "outcome"))
            if (!(value.get(name) instanceof String)) throw new JSONException("Invalid protocol history text");
        return new ReaderLearningHistory.Row(value.getString("id"), collection, profile, value.getString("status"),
            value.getString("reason"), profileNumber(value.get("revision"), Long.MAX_VALUE - 1),
            value.getString("controlId"), value.getString("outcome"));
    }
    private static JSONObject profileJson(ReaderProfileMatcher.Profile profile, boolean scene) throws JSONException {
        JSONArray events = new JSONArray();
        for (var event : profile.events()) events.put(new JSONArray().put(event.technology()).put(event.kind()).put(event.micros()).put(event.command()));
        JSONObject row = new JSONObject().put(scene ? "id" : "aid", profile.aid()).put("events", events);
        if (!scene) row.put("settled", profile.settled()).put("wall", profile.wall()).put("seen", profile.lastSeen())
            .put("contact", profile.contact()).put("origin", profile.origin().name()).put("trialEligible", profile.trialEligible());
        return row;
    }
    private void writeRows(SharedPreferences.Editor editor, String key, List<ReaderProfileMatcher.Profile> rows) throws JSONException {
        String encoded;
        if (key.equals("scenes")) {
            EncodedProfiles cached = encodedProfiles.get(key);
            if (cached != null && cached.rows().equals(rows)) { protocolEncodingHits++; encoded = cached.json(); }
            else {
                JSONArray all = new JSONArray();
                for (var profile : rows) all.put(profileJson(profile, true));
                encoded = all.toString(); protocolEncodingBuilds++;
                if (encoded.length() <= 524288) encodedProfiles.put(key, new EncodedProfiles(List.copyOf(rows), encoded));
            }
        } else {
            List<ReaderLearningHistory.Row> history = learningHistory.rows().stream()
                .filter(row -> row.collection().equals(key)).collect(java.util.stream.Collectors.toList());
            EncodedHistory cached = encodedHistory.get(key);
            if (cached != null && cached.rows().equals(history)) { protocolEncodingHits++; encoded = cached.json(); }
            else {
                JSONArray all = new JSONArray();
                for (var entry : history) all.put(profileJson(entry.profile(), false).put("id", entry.id())
                    .put("status", entry.status()).put("reason", entry.reason()).put("revision", entry.revision())
                    .put("controlId", entry.controlId()).put("outcome", entry.outcome()));
                encoded = all.toString(); protocolEncodingBuilds++;
                if (encoded.length() <= 524288) encodedHistory.put(key, new EncodedHistory(List.copyOf(history), encoded));
            }
        }
        if (encoded.length() > 524288) throw new JSONException("Protocol history exceeds storage limit");
        editor.putString(key, encoded);
    }
    private void saveScenes() {
        try { prepareStorage(); SharedPreferences.Editor editor = prefs().edit(); writeRows(editor, "scenes", scenes); editor.apply(); }
        catch (JSONException ignored) {}
    }
    private void resetHciDiagnostics() {
        contactHci = new HciCounts(); diagnosticTargetHci = diagnosticPairedHci = -1;
        contactLastHciAt = contactAcceptedHciAt = -1;
        contactLastHciAid = contactLastHciResult = contactAcceptedHciAid = hciClearReason = "";
    }
    private void noteHciPairing(String aid, boolean targetHci) {
        if (!targetHci || diagnosticTargetHci < 0 || diagnosticTargetHci == diagnosticPairedHci
                || nativeHciSession != physicalSession || !aid.equals(nativeHciAid)) return;
        diagnosticPairedHci = diagnosticTargetHci; totalHci.paired++; contactHci.paired++;
    }
    private String hciRelativeTime(long at) {
        if (at < 0 || nativeStarted < 0) return "无接触时间";
        long offset = at - nativeStarted;
        return (offset >= 0 ? "+" : "") + offset + "ms";
    }
    private String contactHciSummary() {
        String latest = contactHci.received == 0 ? "未收到" : contactLastHciAid + " "
            + hciRelativeTime(contactLastHciAt) + " " + contactLastHciResult;
        String target = contactHci.accepted == 0 ? "本次未接收目标HCI"
            : "已接收=" + contactAcceptedHciAid + " " + hciRelativeTime(contactAcceptedHciAt)
                + (nativeHciAid.isEmpty() ? "，当前阶段等待HCI（" + hciClearReason + "）" : "，当前阶段保留目标");
        String frozen = pendingTask != null && pendingTargetHci && pendingPhysicalSession == physicalSession
            ? pendingAid + (pendingTrialOnly ? " 命令配对" : " 阶段配对")
            : learnedPhysicalSession == physicalSession ? "已提交" : "无";
        String detail = pendingPhysicalSession == physicalSession && !pendingData.isEmpty()
            ? " · 试用资格=" + pendingTrialDiagnostic + " · 冻结片段(技术/类别:命令@微秒)=" + frozenProtocolSummary(pendingData) : "";
        return "HCI " + contactHci.summary() + " · 末HCI=" + latest + " · " + target + " · 冻结待存=" + frozen + detail;
    }
    private static String frozenProtocolSummary(List<ReaderProfileMatcher.Event> data) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < data.size(); i++) {
            if (data.size() > 8 && i == 4) { parts.add("省略" + (data.size() - 8) + "项"); i = data.size() - 4; }
            var event = data.get(i);
            parts.add(event.technology() + "/" + event.kind() + ":" + Integer.toHexString(event.command()) + "@" + event.micros());
        }
        return String.join(",", parts);
    }
    private void snapshotContact() {
        if (nativeStarted < 0 || nativeStarted <= diagnosticClearedAt) return;
        String summary = nativeStarted / 1000 + "s 协议#" + physicalSession + " · 特征 " + contactFeatures
            + " · 窗口拒绝 " + contactRejected + " · 首候选 "
            + (firstCandidateAt < 0 ? "无" : (firstCandidateAt - nativeStarted) + "ms") + " · " + matchDetail
            + " · 原地试用：" + discoveryStatus + " · 重发轮次 " + completedCycles
            + (firstOfferAt < 0 ? "" : " · 首次提交试用 +" + (firstOfferAt-nativeStarted) + "ms")
            + " · 学习：" + associationStatus + " · " + contactHciSummary()
            + (requestDecisionTrace.isEmpty() ? "" : " · 请求阶段：" + String.join(" → ", requestDecisionTrace));
        if (traceSession == physicalSession && !contactTrace.isEmpty()) contactTrace.removeLast();
        contactTrace.addLast(summary); traceSession = physicalSession;
        while (contactTrace.size() > 24) contactTrace.removeFirst();
    }
    private ArrayList<Bundle> learningRows() {
        if (learnedRowsRevision != learningHistory.revision()) {
            ArrayList<Bundle> rows = new ArrayList<>();
            List<ReaderLearningHistory.Row> ordered = new ArrayList<>(learningHistory.rows());
            ordered.sort(Comparator.comparingLong((ReaderLearningHistory.Row row) -> row.profile().wall()).reversed()
                .thenComparing(ReaderLearningHistory.Row::id));
            for (var row : ordered) rows.add(learningRow(row, 8));
            learnedRowsCache = rows; learnedRowsRevision = learningHistory.revision();
        }
        return new ArrayList<>(learnedRowsCache);
    }
    private Bundle learningRow(ReaderLearningHistory.Row entry, int eventLimit) {
        var profile = entry.profile(); Bundle row = new Bundle();
        row.putString("id", entry.id()); row.putString("aid", profile.aid()); row.putString("contact", profile.contact());
        row.putString("collection", entry.collection()); row.putLong("wall", profile.wall()); row.putLong("lastSeen", profile.lastSeen());
        row.putString("status", entry.status()); row.putString("reason", entry.reason()); row.putLong("revision", entry.revision());
        row.putString("source", profile.origin().name()); row.putBoolean("settled", profile.settled());
        row.putBoolean("trialEligible", profile.trialEligible()); row.putInt("eventCount", profile.events().size());
        row.putBoolean("eventsTruncated", profile.events().size() > eventLimit);
        LinkedHashSet<Integer> technologies = new LinkedHashSet<>(); Map<String,Integer> commands = new LinkedHashMap<>();
        List<String> events = new ArrayList<>(), intervals = new ArrayList<>(); long last = -1;
        for (int i = 0; i < profile.events().size(); i++) {
            var event = profile.events().get(i); technologies.add(event.technology());
            if (event.command() != 0) commands.merge("0x" + Integer.toHexString(event.command()).toUpperCase(Locale.ROOT), 1, Integer::sum);
            if (i < eventLimit) {
                boolean boundary = event.kind() == 16 || event.kind() == 17 || last >= 0 && event.micros() < last;
                String gap = last < 0 ? "起点" : boundary ? "边界" : "+" + (event.micros() - last) + "μs";
                events.add((i + 1) + ": 技术" + event.technology() + "/事件" + event.kind() + " @" + event.micros()
                    + "μs " + (event.command() == 0 ? "无命令" : "0x" + Integer.toHexString(event.command()).toUpperCase(Locale.ROOT)) + " " + gap);
                intervals.add(gap);
            }
            last = event.micros();
        }
        row.putString("protocolEvents", String.join("\n", events));
        row.putString("technologies", bounded(technologies.toString(), eventLimit == 60 ? 1000 : 80));
        row.putString("commands", bounded(commands.toString(), eventLimit == 60 ? 2000 : 160));
        row.putString("intervals", bounded(String.join("、", intervals), eventLimit == 60 ? 2000 : 120));
        if (eventLimit == 60 || !entry.status().equals("quarantined")) putLearningConflicts(row, entry);
        else {
            row.putParcelableArrayList("conflicts", new ArrayList<>());
            row.putBoolean("conflictsComplete", false);
        }
        return row;
    }
    /** Match one requested archived row, never the whole history on each vendor/status event. */
    private void putLearningConflicts(Bundle target, ReaderLearningHistory.Row entry) {
        ArrayList<Bundle> conflicts = new ArrayList<>(); int count = 0;
        if (entry.status().equals("quarantined")) for (var rival : learningHistory.rows())
            if (rival.active() && !rival.id().equals(entry.id()) && ReaderLearningHistory.overlaps(entry.profile(), rival.profile())) {
                count++;
                if (conflicts.size() < 32) {
                    Bundle row = new Bundle(); row.putString("id", rival.id()); row.putString("aid", rival.profile().aid());
                    row.putString("reason", "原生匹配发现这条协议模板与原记录重叠"); conflicts.add(row);
                }
            }
        target.putParcelableArrayList("conflicts", conflicts); target.putBoolean("conflictsComplete", count <= 32);
    }
    private static String bounded(String text, int maximum) { return text.length() <= maximum ? text : text.substring(0, maximum - 1) + "…"; }
    private void publish(){ publish(false); }
    private void publish(boolean extraFlush){
        if(context==null)return;
        long now=SystemClock.elapsedRealtime();
        if(!extraFlush&&result.equals(publishedResult)&&publishedAt>=0&&now-publishedAt<1000)return;
        publishedAt=now;publishedResult=result;
        // This publication includes every optional counter accumulated on the same worker.
        if (extraFlushTask != null && nativeWorker != null) {
            nativeWorker.removeCallbacks(extraFlushTask);
            extraFlushTask = null;
        }
        extraDirty = false;
        if (!initState.equals("初始化完成") || !publisherAccepted || readerClearTarget >= 0) {
            // Version refusal still has useful diagnostics, but cannot acknowledge a
            // learning generation, process controls or borrow a previously enabled switch.
            Bundle diagnostic = learningPublisherIdentity();
            diagnostic.putString("readerVersion", io.github.tinelese.nfccardcontrol.BuildConfig.VERSION_NAME);
            diagnostic.putString("readerResult", result); diagnostic.putString("readerInit", initState);
            diagnostic.putString("readerFeature", featureState); diagnostic.putString("readerHooks", hookContract);
            try { context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerInit", null, diagnostic); }
            catch (RuntimeException ignored) {}
            return;
        }
        Bundle b=new Bundle();b.putString("readerVersion",io.github.tinelese.nfccardcontrol.BuildConfig.VERSION_NAME);
        b.putLong("diagnosticGeneration", diagnosticGeneration);
        b.putString("readerResult",result + " · 重试合并 " + mergedLearningContacts + " · 历史已撤回/待复核 "
            + learningHistory.inactiveCount() + " · HCI累计 " + totalHci.summary());
        b.putString("readerStorage", protocolStorage); b.putInt("readerMemorySchema", MEMORY_SCHEMA);
        putRequestDecision(b);
        b.putLong("readerDiscardedRows", discardedProtocolRows);
        b.putLong("protocolEncodingBuilds", protocolEncodingBuilds); b.putLong("protocolEncodingHits", protocolEncodingHits);
        b.putString("readerInit", initState); b.putString("readerFeature", featureState); b.putString("readerHooks", hookContract);
        b.putLong("nativeOn", nativeOn); b.putLong("nativeOff", nativeOff); b.putLong("nativeVendor", nativeVendor + unrelatedVendor.get());
        b.putLong("nativeUnrelatedVendor", unrelatedVendor.get());
        b.putLong("mergedFieldEvents", mergedFieldEvents); b.putLong("staleFieldEvents", staleFieldEvents);
        b.putLong("nativeLx", nativeLx); b.putLong("nativeMalformed", nativeMalformed);
        NativeReaderObservations.Snapshot extra = extraObservations.snapshot();
        b.putString("readerExtraHooks", extraHooks); b.putString("readerExtraStatus", extra.status() + " · 队列略过=" + extraDropped.get());
        b.putLong("nativeEeActions", extra.eeActions()); b.putLong("nativeEeSelections", extra.selections());
        b.putLong("nativePollingFrames", extra.pollingFrames()); b.putLong("nativeExtraMalformed", extra.malformed());
        b.putLong("nativeExtraDuplicates", extra.duplicates());
        b.putLong("sceneEventsMerged", sceneEventsMerged); b.putLong("pairingRejected", pairingRejected);
        snapshotContact(); b.putString("readerTrace", String.join("\n", contactTrace));
        b.putString("readerScene", nativeScene); b.putLong("readerSceneAt", nativeSceneAt);
        b.putLong("readerHciEvents",hciEvents);b.putBoolean("readerPending",pendingTask!=null);
        b.putInt("readerUnconfirmed", observedProfiles.size()); b.putInt("readerProfiles",profiles.size());b.putLong("readerMatches",matches);b.putLong("readerObservations",observations);
        b.putInt("readerTrialProfiles", (int)observedProfiles.stream().filter(p -> accessAids.contains(p.aid())
            && ReaderProfileMatcher.trialAvailable(p, System.currentTimeMillis())).count());
        b.putLong("readerLearningRevision", learningHistory.revision());
        b.putLong("readerLearningGeneration", generation);
        b.putAll(learningPublisherIdentity());
        if (readerLearningKnownRevision != learningHistory.revision())
            b.putParcelableArrayList("readerLearningRows", learningRows());
        b.putLong("readerPresenceUpdates",presenceUpdates);
        b.putLong("readerTrialMatches", trialMatches);
        try {
            Bundle receipt = context.getContentResolver().call(Uri.parse("content://" + EnvironmentProvider.AUTHORITY), "readerStatus", null, b);
            if (b.containsKey("readerLearningRows") && receipt != null && "OK".equals(receipt.getString("code"))
                    && receipt.getLong("readerLearningKnownRevision", -1) == learningHistory.revision())
                readerLearningKnownRevision = learningHistory.revision();
        } catch (RuntimeException ignored) {}
    }
}
