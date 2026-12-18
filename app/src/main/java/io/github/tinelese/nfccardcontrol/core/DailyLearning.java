package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Evidence history, separate from classifier predictions. Radio identifiers are already HMACed. */
public final class DailyLearning {
    public enum Evidence { ACTIVATION, REPORTED, PARSED_OBSERVATION, PROTOCOL_REFERENCE, DIRECTED_OBSERVATION, PARSED_SUCCESS, PARSED_FAILURE }
    public record Observation(String aid, SmartEngine.Frame frame, long wall, boolean settled, EvidenceIdentity identity) {
        public Observation(String aid, SmartEngine.Frame frame, long wall) { this(aid, frame, wall, false); }
        public Observation(String aid, SmartEngine.Frame frame, long wall, boolean settled) {
            this(aid, frame, wall, settled, EvidenceIdentity.unknown());
        }
        public Observation { if (identity == null) identity = EvidenceIdentity.unknown(); }
    }
    public record Result(List<Observation> samples, boolean trusted, String reason, boolean directed) {
        public Result(List<Observation> samples, boolean trusted, String reason) { this(samples, trusted, reason, false); }
    }
    public final List<Observation> tentative = new ArrayList<>();
    private final List<Observation> last = new ArrayList<>(), lastTrusted = new ArrayList<>();
    private final List<Observation> anchors = new ArrayList<>();
    private record Event(String contact, String aid, Evidence evidence, String measurement) {}
    private final Map<Event,EvidenceIdentity> contacts = new LinkedHashMap<>();
    private record Reference(String aid, String id) {}
    private final Set<Reference> revokedReferences = new LinkedHashSet<>();
    private final Set<Reference> allowedReferences = new LinkedHashSet<>();
    private boolean referencePermissionsKnown;
    private boolean referencePermissionsSuspended = true;
    private Set<String> eligibleAids;
    private record Withdrawn(String aid, String contact, String measurement) {}
    private final Set<Withdrawn> withdrawnObservations = new LinkedHashSet<>();
    private static final int MAX_WITHDRAWN = 480;
    public static final long INDEPENDENT_MS = 10000, HISTORY_MS = MemoryPolicy.OBSERVATION_MS;
    public static final long QUIET_MS = TapExplorer.RETAP_MS + 500;
    /** Current automatic-card scope affects competing votes, never retained history. */
    public void setEligibleAids(Set<String> aids) { eligibleAids = Set.copyOf(Objects.requireNonNull(aids)); }
    public Result accept(String aid, SmartEngine.Frame frozen, Evidence evidence, long wall, long capturedElapsed) {
        return accept(aid, frozen, evidence, wall, capturedElapsed, "");
    }
    /** Called after a quiet, completed contact, except for explicit parsed results. */
    public Result accept(String aid, SmartEngine.Frame frozen, Evidence evidence, long wall, long capturedElapsed, String contact) {
        return accept(aid, frozen, evidence, wall, capturedElapsed, contact, EvidenceIdentity.unknown());
    }
    public Result accept(String aid, SmartEngine.Frame frozen, Evidence evidence, long wall, long capturedElapsed,
                         String contact, EvidenceIdentity identity) {
        if (identity == null) identity = EvidenceIdentity.unknown();
        if (observationRevoked(aid, identity)) return result("这条采集已撤回，忽略迟到观察");
        if (evidence == Evidence.ACTIVATION) return result("激活不作为刷卡样本");
        if (evidence == Evidence.PARSED_FAILURE) {
            correctRecent(aid, frozen, wall, identity); return result("明确解析失败，未建立样本");
        }
        if (aid.isEmpty() || !TapExplorer.fresh(frozen, capturedElapsed)) return result("刷卡时没有新鲜现场，不补用离场后的环境");
        if (!MemoryPolicy.validSignals(frozen.signals()))
            return result("已记录交易；只有基站或随身设备，缺少可学习的现场无线/协议特征");
        if (evidence == Evidence.PARSED_SUCCESS) identity = identity.withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT);
        if (referenceBlocked(aid, identity)) return result("引用模板尚未授权或已撤回，忽略迟到观察");
        prune(wall);
        String event = identity.contactId().isEmpty() ? contact : identity.contactId();
        Event key = event.isEmpty() ? null : new Event(event, aid, evidence, identity.measurementId());
        EvidenceIdentity processedSource = key == null ? null : contacts.get(key);
        if (processedSource != null && processedSource.qualityRank() >= identity.qualityRank()
                && !replacesReference(processedSource, identity)) return result("同次感应同来源同采集已处理");
        if (key != null) contacts.put(key, identity);
        while (contacts.size() > 128) contacts.remove(contacts.keySet().iterator().next());
        if (identity.supportsTrialObservation() && ContinuationLearning.measured(frozen,identity,capturedElapsed)) {
            SmartEngine.Frame radios = ContinuationLearning.radios(frozen,identity,capturedElapsed);
            Map<String,String> measured = new TreeMap<>();
            for (String radioKey : radios.signals().keySet()) measured.put(radioKey,identity.featureMeasurements().get(radioKey));
            Observation trial = new Observation(aid,radios,wall,false,identity.withMeasurements(measured));
            return new Result(List.of(trial),false,"首次交互关联已保存；下次匹配可用，门控结果仍未知");
        }
        if (!identity.supportsMatureSupport()) {
            if (identity.origin() == EvidenceIdentity.Origin.EXPLORATION || identity.origin() == EvidenceIdentity.Origin.UNATTRIBUTED) {
                putObservation(tentative, new Observation(aid, frozen, wall, false, identity)); bound(wall);
            }
            String missing = ContinuationLearning.missingMeasurement(frozen, identity, capturedElapsed);
            return result("选择来源尚无独立目标反馈，只保留观察，不作为训练标签"
                + (missing.isEmpty() ? "" : "；" + missing));
        }
        List<Observation> clock = evidence == Evidence.PARSED_SUCCESS ? lastTrusted : last;
        final EvidenceIdentity source = identity;
        boolean referenceUpdate = processedSource != null && replacesReference(processedSource, source)
            || pool().stream().anyMatch(o -> aid.equals(o.aid()) && source.sameContact(o.identity())
                && source.sameMeasurement(o.identity()) && replacesReference(o.identity(), source));
        boolean duplicate = !referenceUpdate && clock.stream().anyMatch(o -> o.aid().equals(aid)
            && (!source.visitKey().isEmpty() && source.visitKey().equals(o.identity().visitKey()))
            // A second real acquisition in this contact adds measurements, never another visit.
            && !(source.sameContact(o.identity()) && !source.measurementId().isEmpty()
                && !o.identity().measurementId().isEmpty() && !source.sameMeasurement(o.identity()))
            && SceneFingerprint.sameContext(o.frame().signals(), frozen.signals())
            && o.identity().qualityRank() >= source.qualityRank()
            && o.frame().signals().size() >= frozen.signals().size());
        if (duplicate) return result("同现场短时重复上报不重复学习");
        Observation current = new Observation(aid, frozen, wall, true, identity);
        for (Observation previous : pool()) if (aid.equals(previous.aid())
                && identity.sameContact(previous.identity())
                && identity.sameMeasurement(previous.identity()))
            current = preferred(previous, current);
        replaceReference(current);
        if (referenceUpdate) putObservation(clock, current); else clock.add(current);
        while (clock.size() > 64) clock.remove(0);
        if (evidence == Evidence.DIRECTED_OBSERVATION
                && identity.origin() == EvidenceIdentity.Origin.MANUAL) {
            return new Result(confirmTarget(current, wall), false, "实际换卡后的交易关联已学习；未冒充门禁放行", true);
        }
        if (evidence == Evidence.PARSED_SUCCESS) {
            return new Result(confirmTarget(current, wall), true, "根据独立解析结果自动学习");
        }
        // Reports alone can only yield inferred fingerprints after independent corroboration.
        boolean conflict = conflicts(aid, frozen, wall);
        putObservation(tentative, current);
        bound(wall);
        List<Observation> similar = new ArrayList<>();
        for (Observation o : pool()) if (eligible(o, wall) && aid.equals(o.aid())
            && SceneFingerprint.sameContext(o.frame().signals(), frozen.signals())) similar.add(o);
        if (similar.size() < 2 || conflict) return seed(current, conflict ? "观察已保存为弱样本；现场有其他卡冲突，尚未晋升"
            : "观察已保存为弱样本；当前现场安静结束证据 " + similar.size() + "/2", capturedElapsed);
        List<Observation> independent = independent(similar);
        if (independent.size() < 2) return seed(current, "观察已保存为弱样本；独立到访或采集证据不足，未晋升", capturedElapsed);
        tentative.removeAll(similar);
        return new Result(independentMeasurements(similar), false, "多次独立一致上报形成推断样本；不代表门禁确认放行");
    }
    public void correct(String aid, SmartEngine.Frame frame) {
        tentative.removeIf(o -> o.aid().equals(aid) && (frame == null
            || SmartEngine.correctionSimilarity(o.frame().signals(), frame.signals()) >= .6));
    }
    public void correctRecent(String aid, SmartEngine.Frame frame, long wall) {
        tentative.removeIf(o -> o.aid().equals(aid) && wall >= o.wall() && wall - o.wall() <= 45000
            && (frame == null || SmartEngine.correctionSimilarity(o.frame().signals(), frame.signals()) >= .6));
        anchors.removeIf(o -> o.aid().equals(aid) && wall >= o.wall() && wall - o.wall() <= 45000
            && (frame == null || SmartEngine.correctionSimilarity(o.frame().signals(), frame.signals()) >= .6));
    }
    public void correctRecent(String aid, SmartEngine.Frame frame, long wall, EvidenceIdentity identity) {
        if (identity == null || identity.contactId().isEmpty()) return;
        correctContact(aid, identity);
        if (frame != null) tentative.removeIf(o -> o.aid().equals(aid)
            && (o.identity().supportsTrialObservation() || o.identity().origin() == EvidenceIdentity.Origin.PASSIVE)
            && SceneFingerprint.similarity(o.frame().signals(),frame.signals()) >= .75);
    }
    public void correctContact(String aid, EvidenceIdentity identity) {
        if (identity == null || identity.contactId().isEmpty()) return;
        java.util.function.Predicate<Observation> match = o -> o.aid().equals(aid) && identity.sameContact(o.identity());
        tentative.removeIf(match); anchors.removeIf(match); last.removeIf(match); lastTrusted.removeIf(match);
    }
    /** Remove only one card/contact/measurement from all learning queues and anchors. */
    public void revokeObservation(String aid, EvidenceIdentity identity) {
        if (identity == null || identity.contactId().isEmpty() || identity.measurementId().isEmpty()) return;
        rememberWithdrawal(aid, identity);
        java.util.function.Predicate<Observation> exact = observation -> observation.aid().equals(aid)
            && identity.sameContact(observation.identity()) && identity.sameMeasurement(observation.identity());
        tentative.removeIf(exact); anchors.removeIf(exact); last.removeIf(exact); lastTrusted.removeIf(exact);
        // Processed event identities remain so delayed delivery cannot manufacture another acceptance.
    }

    /** Permit only the one acquisition explicitly restored by the user; do not recreate queues or anchors. */
    public void allowObservation(String aid, EvidenceIdentity identity) {
        if (identity != null) withdrawnObservations.remove(new Withdrawn(aid, identity.contactId(), identity.measurementId()));
    }
    /** An exact user restoration reinstates the saved quiet acquisition, not a new visit or label. */
    public void restorePassiveTrial(SmartEngine.Sample sample, long wall) {
        if (sample == null || sample.identity().origin() != EvidenceIdentity.Origin.PASSIVE
                || !MemoryPolicy.trialEvidence(sample) || !MemoryPolicy.usable(sample, wall)
                || observationRevoked(sample.aid(), sample.identity())) return;
        putObservation(tentative, new Observation(sample.aid(),
            new SmartEngine.Frame(sample.signals(), Set.of(), -1, sample.hour()), sample.time(), true, sample.identity()));
        bound(wall);
    }
    private void rememberWithdrawal(String aid, EvidenceIdentity identity) {
        if (identity.contactId().isEmpty() || identity.measurementId().isEmpty()) return;
        withdrawnObservations.add(new Withdrawn(aid, identity.contactId(), identity.measurementId()));
        while (withdrawnObservations.size() > MAX_WITHDRAWN) withdrawnObservations.remove(withdrawnObservations.iterator().next());
    }
    private boolean observationRevoked(String aid, EvidenceIdentity identity) {
        return identity != null && withdrawnObservations.contains(new Withdrawn(aid, identity.contactId(), identity.measurementId()));
    }
    public void clearReferencePermissions() {
        referencePermissionsKnown = true; referencePermissionsSuspended = false; allowedReferences.clear();
    }
    /** Lost authority pauses use; it supplies no withdrawal evidence and cannot erase queues. */
    public void suspendReferencePermissions() {
        referencePermissionsKnown = false; referencePermissionsSuspended = true; allowedReferences.clear();
    }
    public void allowReference(String aid, String referenceId) {
        if (aid == null || aid.isEmpty() || referenceId == null || referenceId.isEmpty()) return;
        Reference reference = new Reference(aid, referenceId);
        revokedReferences.remove(reference); allowedReferences.add(reference);
        while (allowedReferences.size() > ObservationLedger.MAX_REFERENCE_PERMISSIONS) {
            Reference oldest = allowedReferences.iterator().next(); allowedReferences.remove(oldest); revokedReferences.add(oldest);
        }
        boundReferenceBlocks();
    }
    private void boundReferenceBlocks() {
        while (revokedReferences.size() > ObservationLedger.MAX_REFERENCE_PERMISSIONS)
            revokedReferences.remove(revokedReferences.iterator().next());
    }
    /** A revoked template withdraws its child acquisitions, even after its parent is later allowed again. */
    public void revokeReference(String aid, String referenceId) {
        if (aid == null || aid.isEmpty() || referenceId == null || referenceId.isEmpty()) return;
        Reference reference = new Reference(aid, referenceId); allowedReferences.remove(reference); revokedReferences.add(reference); boundReferenceBlocks();
        java.util.function.Predicate<Observation> affected = observation -> references(observation.aid(), observation.identity(), aid, referenceId);
        List<Observation> withdrawn = new ArrayList<>();
        for (List<Observation> rows : List.of(tentative, anchors, last, lastTrusted)) {
            for (Observation observation : rows) if (affected.test(observation)) withdrawn.add(observation);
            rows.removeIf(affected);
        }
        for (Observation observation : withdrawn) if (!hasIndependentReplacement(observation.aid(), observation.identity()))
            rememberWithdrawal(observation.aid(), observation.identity());
        // Processed deliveries may outlive an evicted queue row. Preserve their exact withdrawal too.
        for (var processed : contacts.entrySet()) if (references(processed.getKey().aid(), processed.getValue(), aid, referenceId)
                && !hasIndependentReplacement(processed.getKey().aid(), processed.getValue()))
            rememberWithdrawal(processed.getKey().aid(), processed.getValue());
    }
    private static boolean references(String aid, EvidenceIdentity identity, String targetAid, String referenceId) {
        return targetAid.equals(aid) && identity.origin() == EvidenceIdentity.Origin.READER_REFERENCE
            && referenceId.equals(identity.referenceId());
    }
    private boolean hasIndependentReplacement(String aid, EvidenceIdentity withdrawn) {
        for (List<Observation> rows : List.of(tentative, anchors, last, lastTrusted)) for (Observation other : rows)
            if (other.aid().equals(aid) && survivingSource(aid, withdrawn, other.identity())) return true;
        for (var processed : contacts.entrySet()) if (processed.getKey().aid().equals(aid)
                && survivingSource(aid, withdrawn, processed.getValue())) return true;
        return false;
    }
    private boolean survivingSource(String aid, EvidenceIdentity withdrawn, EvidenceIdentity other) {
        return withdrawn.sameContact(other) && withdrawn.sameMeasurement(other)
            && (other.hasExplicitTarget() || other.origin() == EvidenceIdentity.Origin.READER_REFERENCE && !referenceRevoked(aid, other));
    }
    private boolean referenceRevoked(String aid, EvidenceIdentity identity) {
        if (identity == null || identity.origin() != EvidenceIdentity.Origin.READER_REFERENCE) return false;
        Reference reference = new Reference(aid, identity.referenceId());
        return !allowedReferences.contains(reference) && (referencePermissionsKnown || revokedReferences.contains(reference));
    }
    private boolean referenceBlocked(String aid,EvidenceIdentity identity) {
        return identity != null && identity.origin() == EvidenceIdentity.Origin.READER_REFERENCE
            && (referenceRevoked(aid,identity) || referencePermissionsSuspended
                && !allowedReferences.contains(new Reference(aid,identity.referenceId())));
    }
    private static boolean replacesReference(EvidenceIdentity previous, EvidenceIdentity next) {
        return previous.origin() == EvidenceIdentity.Origin.READER_REFERENCE
            && next.origin() == EvidenceIdentity.Origin.READER_REFERENCE
            && previous.qualityRank() == next.qualityRank() && !next.referenceId().isEmpty()
            && !previous.referenceId().equals(next.referenceId());
    }
    /** Coordinator has verified the new root; replace its binding without manufacturing another event. */
    private void replaceReference(Observation update) {
        for (List<Observation> rows : List.of(tentative, anchors, last, lastTrusted)) rows.replaceAll(previous ->
            previous.aid().equals(update.aid()) && update.identity().sameContact(previous.identity())
                && update.identity().sameMeasurement(previous.identity()) && replacesReference(previous.identity(), update.identity())
                    ? preferred(previous, update) : previous);
    }
    public void confirm(Observation observation) {
        if (!observation.identity().supportsMatureSupport() || referenceBlocked(observation.aid(), observation.identity())
                || observationRevoked(observation.aid(), observation.identity())) return;
        putObservation(anchors, observation);
        tentative.removeIf(o -> o.aid().equals(observation.aid())
            && observation.identity().sameContact(o.identity()) && observation.identity().sameMeasurement(o.identity())
            && SceneFingerprint.sameContext(o.frame().signals(), observation.frame().signals()));
    }
    /** The owner supplies its bounded raw/capsule evidence at learning boundaries.
     * Replace the projection as a whole: an independent FIFO can forget a still-live scene
     * or keep support after the model evicts it. Neither replay nor projection adds a visit.
     */
    public void synchronizeAnchors(Collection<SmartEngine.Sample> samples, long wall) {
        List<Observation> projected = new ArrayList<>();
        for (SmartEngine.Sample sample : samples) {
            if (!MemoryPolicy.established(sample) || !MemoryPolicy.usable(sample, wall)
                    || referenceRevoked(sample.aid(), sample.identity()) || observationRevoked(sample.aid(), sample.identity())) continue;
            putObservation(projected, new Observation(sample.aid(),
                new SmartEngine.Frame(sample.signals(), Set.of(), -1, sample.hour()), sample.time(), true, sample.identity()));
        }
        if (!anchors.equals(projected)) { anchors.clear(); anchors.addAll(projected); }
        tentative.removeIf(observation -> projected.stream().anyMatch(anchor -> anchor.aid().equals(observation.aid())
            && anchor.identity().sameContact(observation.identity()) && anchor.identity().sameMeasurement(observation.identity())
            && SceneFingerprint.sameContext(anchor.frame().signals(), observation.frame().signals())));
    }
    /** Bind explicit feedback only to this actual card/contact, retaining every original measurement cutoff. */
    private List<Observation> confirmTarget(Observation feedback, long feedbackWall) {
        List<Observation> confirmed = new ArrayList<>();
        if (feedback.identity().hasExplicitTarget()) for (Observation previous : pool()) {
            if (!previous.aid().equals(feedback.aid()) || !feedback.identity().sameContact(previous.identity())
                    || previous.wall() < 0 || previous.wall() > feedbackWall
                    || !MemoryPolicy.validSignals(previous.frame().signals())) continue;
            EvidenceIdentity identity = previous.identity().qualityRank() > feedback.identity().qualityRank()
                ? previous.identity() : previous.identity().withOrigin(feedback.identity().origin());
            putObservation(confirmed, new Observation(previous.aid(), previous.frame(), previous.wall(), true, identity));
        }
        putObservation(confirmed, feedback);
        confirmed.sort(Comparator.comparingLong(Observation::wall));
        for (Observation observation : confirmed) confirm(observation);
        return List.copyOf(confirmed);
    }
    private static void putObservation(List<Observation> rows, Observation update) {
        for (int i = 0; i < rows.size(); i++) {
            Observation previous = rows.get(i);
            if (previous.aid().equals(update.aid()) && update.identity().sameContact(previous.identity())
                    && update.identity().sameMeasurement(previous.identity())) {
                rows.set(i, preferred(previous, update)); return;
            }
        }
        rows.add(update);
    }
    private List<Observation> pool() {
        List<Observation> all = new ArrayList<>(tentative);
        for (var o : anchors) if (!all.contains(o)) all.add(o);
        return all;
    }
    private void bound(long wall) {
        while (tentative.size() > 120) tentative.remove(tentative.stream()
            .min(Comparator.comparingInt((Observation o) -> MemoryPolicy.observationExpired(o.wall(), wall) ? 0 : 1)
                .thenComparingInt(o -> o.identity().qualityRank()).thenComparingLong(Observation::wall)).orElseThrow());
    }
    private void prune(long wall) {
        tentative.removeIf(o -> !MemoryPolicy.retainObservation(o.wall(), wall) || referenceRevoked(o.aid(), o.identity()) || observationRevoked(o.aid(), o.identity()));
        // Established anchors outlive the short observation queue; a future wall is quarantined below.
        anchors.removeIf(o -> o.wall() < 0 || !MemoryPolicy.validSignals(o.frame().signals()) || referenceRevoked(o.aid(), o.identity()) || observationRevoked(o.aid(), o.identity()));
    }
    private boolean eligible(Observation observation, long wall) {
        return observation.settled() && observation.identity().supportsMatureSupport()
            && !referenceBlocked(observation.aid(), observation.identity()) && !observationRevoked(observation.aid(), observation.identity())
            && observation.wall() >= 0 && wall >= observation.wall()
            && (anchors.contains(observation) || MemoryPolicy.observationActive(observation.wall(), wall));
    }
    private boolean conflicts(String aid, SmartEngine.Frame frame, long wall) {
        return pool().stream().anyMatch(o -> eligible(o, wall) && competingAid(o.aid()) && !aid.equals(o.aid())
            && !SceneFingerprint.distinctReaderTemplates(o.frame().signals(), frame.signals())
            && SceneFingerprint.similarity(o.frame().signals(), frame.signals()) >= .7);
    }
    private boolean competingAid(String aid) { return eligibleAids == null || eligibleAids.contains(aid); }
    static List<Observation> independent(List<Observation> input) {
        return representatives(input, true);
    }
    /** Keep additional real acquisitions once visit support is established, without adding visit votes. */
    private static List<Observation> independentMeasurements(List<Observation> input) {
        return representatives(input, false);
    }
    private static List<Observation> representatives(List<Observation> input, boolean countVisits) {
        if (input.isEmpty()) return new ArrayList<>();
        List<Observation> sorted = input.stream().filter(o -> o.identity().supportsMatureSupport())
            .sorted(Comparator.comparingInt((Observation o) -> o.identity().qualityRank()).reversed()
                .thenComparing(Comparator.comparingInt((Observation o) -> o.frame().signals().size()).reversed())
                .thenComparingLong(Observation::wall)).collect(java.util.stream.Collectors.toList());
        // Keep arrival order within each acquisition. Equal-time/reference updates
        // still fold from each actual candidate, exactly as the full scan did.
        AcquisitionIndex index = input.size() >= 64 && sorted.size() >= 4 ? new AcquisitionIndex(input) : null;
        List<Observation> result = new ArrayList<>();
        Set<String> visits = new HashSet<>(), measurements = new HashSet<>(), contacts = new HashSet<>();
        for (Observation candidate : sorted) {
            Observation observation = candidate;
            if (index != null) observation = index.merge(candidate);
            else for (Observation other : input) if (other.aid().equals(candidate.aid())
                    && candidate.identity().sameContact(other.identity())
                    && candidate.identity().sameMeasurement(other.identity()))
                observation = preferred(observation, other);
            EvidenceIdentity identity = observation.identity();
            String visit = identity.visitKey(), measurement = identity.measurementKey();
            if (visit.isEmpty() || measurement.isEmpty()) continue;
            visit = observation.aid() + ":" + visit; measurement = observation.aid() + ":" + measurement;
            String contact = identity.contactId().isEmpty() ? "" : observation.aid() + ":" + identity.contactId();
            if (countVisits && (visits.contains(visit) || !contact.isEmpty() && contacts.contains(contact))
                    || measurements.contains(measurement)) continue;
            // New RF/envelope identities cannot turn one cached radio acquisition into two votes.
            Observation resolved = observation;
            if (identity.origin() == EvidenceIdentity.Origin.PASSIVE
                    && hasRadio(observation.frame().signals())
                    && (identity.featureMeasurements().isEmpty() || result.stream().anyMatch(previous ->
                        previous.aid().equals(resolved.aid())
                            && previous.identity().origin() == EvidenceIdentity.Origin.PASSIVE
                            && !independentRadios(previous, resolved)))) continue;
            visits.add(visit); measurements.add(measurement);
            if (!contact.isEmpty()) contacts.add(contact);
            result.add(observation);
        }
        result.sort(Comparator.comparingLong(Observation::wall));
        return result;
    }
    /** Invocation-local buckets only narrow retrieval; exact identity and arrival order still decide merging. */
    private static final class AcquisitionIndex {
        private final Observation[] rows;
        private final int[] heads, next;
        AcquisitionIndex(List<Observation> input) {
            rows = input.toArray(new Observation[0]);
            int buckets = 16;
            while (buckets < rows.length && buckets < 1024) buckets <<= 1;
            heads = new int[buckets]; Arrays.fill(heads, -1); next = new int[rows.length];
            for (int i = rows.length - 1; i >= 0; i--) {
                int bucket = acquisitionHash(rows[i]) & (buckets - 1);
                next[i] = heads[bucket]; heads[bucket] = i;
            }
        }
        Observation merge(Observation candidate) {
            Observation result = candidate;
            for (int i = heads[acquisitionHash(candidate) & (heads.length - 1)]; i >= 0; i = next[i]) {
                Observation other = rows[i];
                if (other.aid().equals(candidate.aid()) && candidate.identity().sameContact(other.identity())
                        && candidate.identity().sameMeasurement(other.identity())) result = preferred(result, other);
            }
            return result;
        }
    }
    private static int acquisitionHash(Observation row) {
        int hash = 31 * (31 * row.aid().hashCode() + row.identity().contactId().hashCode())
            + row.identity().measurementId().hashCode();
        return hash ^ (hash >>> 16);
    }
    private static boolean hasRadio(Map<String,Integer> signals) {
        for (String key : signals.keySet()) if (key.startsWith("w:") || key.startsWith("b:")) return true;
        return false;
    }
    private static boolean independentRadios(Observation first, Observation second) {
        return first.frame().signals().keySet().stream().anyMatch(key ->
            (key.startsWith("w:") || key.startsWith("b:")) && second.frame().signals().containsKey(key)
                && !first.identity().measurementFor(key).isEmpty() && !second.identity().measurementFor(key).isEmpty()
                && !first.identity().measurementFor(key).equals(second.identity().measurementFor(key)));
    }
    private static Observation preferred(Observation first, Observation second) {
        if (first == second && (first.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE
                || first.identity().referenceId().isEmpty())) return first;
        Observation best = second.identity().qualityRank() > first.identity().qualityRank() ? second
            : second.identity().qualityRank() < first.identity().qualityRank() ? first
            : second.frame().signals().size() > first.frame().signals().size() ? second : first;
        if (first.identity().sameContact(second.identity()) && first.identity().sameMeasurement(second.identity())) {
            if (replacesReference(first.identity(), second.identity())) best = second;
            Observation frozen = first.wall() <= second.wall() ? first : second;
            if (frozen.settled() == (first.settled() || second.settled())
                    && frozen.identity().origin() == best.identity().origin()
                    && frozen.identity().referenceId().equals(best.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE
                        ? best.identity().referenceId() : "")) return frozen;
            return new Observation(frozen.aid(), frozen.frame(), frozen.wall(), first.settled() || second.settled(),
                frozen.identity().withSource(best.identity()));
        }
        return best;
    }
    public long missingContext(long wall) {
        return tentative.stream().filter(o -> MemoryPolicy.observationActive(o.wall(), wall)
            && !SceneFingerprint.informative(o.frame().signals())).count();
    }
    private Result seed(Observation current, String reason, long capturedElapsed) {
        SmartEngine.Frame frame = current.frame(); EvidenceIdentity identity = current.identity();
        if (identity.origin() == EvidenceIdentity.Origin.PASSIVE) {
            // The pending independent observation keeps its original archive frame.
            // Only the one-shot trial projection uses the narrower measurement age.
            if (!ContinuationLearning.measured(frame, identity, capturedElapsed))
                return result(reason + "；" + ContinuationLearning.missingMeasurement(frame, identity, capturedElapsed));
            frame = ContinuationLearning.radios(frame, identity, capturedElapsed);
            Map<String,String> measurements = new TreeMap<>();
            for (String key : frame.signals().keySet()) measurements.put(key, identity.measurementFor(key));
            identity = identity.withMeasurements(measurements);
        }
        return new Result(List.of(new Observation(current.aid(), frame, current.wall(), false, identity)), false, reason);
    }
    public int sceneGroups() {
        return sceneGroups(Long.MAX_VALUE, false);
    }
    public int sceneGroups(long wall) { return sceneGroups(wall, true); }
    public long activePending(long wall) {
        return tentative.stream().filter(o -> MemoryPolicy.observationActive(o.wall(), wall)).count();
    }
    private int sceneGroups(long wall, boolean filterAge) {
        List<Observation> groups = new ArrayList<>();
        for (Observation o : tentative) if ((!filterAge || MemoryPolicy.observationActive(o.wall(), wall))
            && MemoryPolicy.validSignals(o.frame().signals()) && groups.stream().noneMatch(g -> g.aid().equals(o.aid())
            && SceneFingerprint.sameContext(g.frame().signals(), o.frame().signals()))) groups.add(o);
        return groups.size();
    }
    public String describe(String aid, SmartEngine.Frame scene) {
        return describe(aid, scene, Long.MAX_VALUE, false);
    }
    public String describe(String aid, SmartEngine.Frame scene, long wall) { return describe(aid, scene, wall, true); }
    private String describe(String aid, SmartEngine.Frame scene, long wall, boolean filterAge) {
        if (!SceneFingerprint.informative(scene.signals())) return "只有区域线索，缺少可学习的现场无线/协议";
        int same = 0, conflict = 0;
        List<Observation> sameScene = new ArrayList<>();
        for (Observation o : pool()) if ((!filterAge || eligible(o, wall))
                && SceneFingerprint.similarity(o.frame().signals(), scene.signals()) >= .7) {
            if (o.aid().equals(aid)) sameScene.add(o);
            else if (competingAid(o.aid()) && !SceneFingerprint.distinctReaderTemplates(o.frame().signals(), scene.signals())) conflict++;
        }
        same = independent(sameScene).size();
        return "当前现场待确认 " + same + "/2、冲突 " + conflict;
    }
    /** Re-evaluate persisted quiet observations with the current representation, without inventing visits. */
    public List<Observation> reconcile(long wall) {
        prune(wall);
        List<Observation> promoted = new ArrayList<>();
        for (Observation anchor : List.copyOf(tentative)) {
            if (!eligible(anchor, wall) || !tentative.contains(anchor) || !MemoryPolicy.validSignals(anchor.frame().signals())) continue;
            if (conflicts(anchor.aid(), anchor.frame(), wall)) continue;
            List<Observation> similar = pool().stream().filter(o -> eligible(o, wall) && o.aid().equals(anchor.aid())
                && SceneFingerprint.sameContext(o.frame().signals(), anchor.frame().signals()))
                .sorted(Comparator.comparingLong(Observation::wall)).collect(java.util.stream.Collectors.toList());
            List<Observation> independent = independent(similar);
            if (independent.size() >= 2) { promoted.addAll(independentMeasurements(similar)); tentative.removeAll(similar); }
        }
        return List.copyOf(promoted);
    }
    public void remapSignals(Map<String,String> aliases) {
        if (aliases == null || aliases.isEmpty()) return;
        for (List<Observation> rows : List.of(tentative, anchors, last, lastTrusted))
            rows.replaceAll(o -> new Observation(o.aid(), MemoryPolicy.remapFrame(o.frame(), aliases), o.wall(), o.settled(),
                MemoryPolicy.remapIdentity(o.identity(), o.frame(), aliases)));
    }
    public void clear() {
        tentative.clear(); last.clear(); lastTrusted.clear(); anchors.clear(); contacts.clear(); revokedReferences.clear();
        allowedReferences.clear(); referencePermissionsKnown = false; referencePermissionsSuspended = true; withdrawnObservations.clear();
    }
    private Result result(String reason) { return new Result(List.of(), false, reason); }
}
