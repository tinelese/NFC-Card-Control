package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import java.util.function.Function;

/** Bounded, local online fingerprint classification. Scores are heuristics, not probabilities. */
public final class SmartEngine {
    private final Function<Sample,Sample> trialPositiveProjection;
    /** Core callers provide already verified measurements. Persistent owners must bind
     * positive trial use to their original acquisition archive; null withholds support. */
    public SmartEngine() { this(Function.identity()); }
    public SmartEngine(Function<Sample,Sample> trialPositiveProjection) {
        this.trialPositiveProjection = Objects.requireNonNull(trialPositiveProjection);
    }
    public record Card(String aid, String name, boolean eligible, String site) {}
    public record Frame(Map<String, Integer> signals, Set<String> near, long elapsed, int hour,
                        Map<String, Long> observed, Map<String, Long> completeScans) {
        public Frame(Map<String, Integer> signals, Set<String> near, long elapsed, int hour) {
            this(signals, near, elapsed, hour, Map.of());
        }
        public Frame(Map<String,Integer> signals,Set<String> near,long elapsed,int hour,Map<String,Long> observed) {
            this(signals,near,elapsed,hour,observed,Map.of());
        }
        public Frame {
            signals = Map.copyOf(signals); near = Set.copyOf(near); observed = Map.copyOf(observed);
            completeScans = Map.copyOf(completeScans);
            for (var scan : completeScans.entrySet())
                if ((!scan.getKey().equals("w:") && !scan.getKey().equals("b:")) || scan.getValue() < 0)
                    throw new IllegalArgumentException("Invalid completed radio scan");
        }
        boolean signalCurrent(String key, long now) {
            Long sampled = observed.get(key);
            return signalCurrent(key, sampled == null ? elapsed : sampled, now);
        }
        public static boolean signalCurrent(String key, long at, long now) {
            long ttl = key.startsWith("t:") ? 120000 : key.startsWith("r:") ? 30000 : 90000;
            return at >= 0 && now >= at && now - at <= ttl;
        }
        public Frame current(long now) {
            Map<String,Integer> fresh = retaining(signals, key -> signalCurrent(key, now));
            Map<String,Long> complete = retaining(completeScans, key -> {
                long at = completeScans.get(key);
                return (key.equals("w:") || key.equals("b:")) && at >= 0 && now >= at && now-at <= 90000;
            });
            Map<String,Long> clocks = retaining(observed, fresh::containsKey);
            Set<String> nearby = now >= elapsed && now - elapsed <= 90000 ? near : Set.of();
            // Frame owns immutable maps. Reusing an unchanged projection never renews
            // any observation: every call still checks its supplied clock and TTLs.
            if (fresh == signals && complete == completeScans && clocks == observed && nearby.equals(near)) return this;
            return new Frame(fresh, nearby, elapsed, hour, clocks, complete);
        }
        private static <V> Map<String,V> retaining(Map<String,V> original, java.util.function.Predicate<String> keep) {
            Map<String,V> result = null;
            for (var entry : original.entrySet()) {
                if (keep.test(entry.getKey())) {
                    if (result != null) result.put(entry.getKey(), entry.getValue());
                } else if (result == null) {
                    result = new HashMap<>();
                    // Only the preceding entries have passed. Copy that prefix once;
                    // expired entries need no temporary nodes, even for a fully stale frame.
                    for (var previous : original.entrySet()) {
                        if (previous.getKey().equals(entry.getKey())) break;
                        result.put(previous.getKey(), previous.getValue());
                    }
                }
            }
            return result == null ? original : result;
        }
    }
    public record Sample(String aid, Map<String, Integer> signals, int hour, long time, boolean inferred, boolean directed, boolean settled, EvidenceIdentity identity, long lastSeen) {
        public Sample(String aid, Map<String,Integer> signals, int hour, long time, boolean inferred, boolean directed, boolean settled, EvidenceIdentity identity) {
            this(aid,signals,hour,time,inferred,directed,settled,identity,time);
        }
        public Sample(String aid, Map<String, Integer> signals, int hour, long time) { this(aid, signals, hour, time, false); }
        public Sample(String aid, Map<String, Integer> signals, int hour, long time, boolean inferred) { this(aid, signals, hour, time, inferred, false); }
        public Sample(String aid, Map<String, Integer> signals, int hour, long time, boolean inferred, boolean directed) { this(aid, signals, hour, time, inferred, directed, !inferred); }
        public Sample(String aid, Map<String, Integer> signals, int hour, long time, boolean inferred, boolean directed, boolean settled) {
            this(aid, signals, hour, time, inferred, directed, settled, EvidenceIdentity.unknown());
        }
        public Sample { signals = Map.copyOf(signals); if (identity == null) identity = EvidenceIdentity.unknown(); }
    }
    public record Trip(String from, String to, Map<String, Integer> signals, long time, long gapMillis, boolean inferred,
                       String fromContact, String fromMeasurement, String targetContact, String targetMeasurement) {
        public Trip {
            signals = Map.copyOf(signals);
            fromContact = fromContact == null ? "" : fromContact;
            fromMeasurement = fromMeasurement == null ? "" : fromMeasurement;
            targetContact = targetContact == null ? "" : targetContact;
            targetMeasurement = targetMeasurement == null ? "" : targetMeasurement;
        }
        /** Two original contacts and measurements are required; card names and clock differences cannot supply them. */
        public boolean hasProvenance() {
            return !fromContact.isBlank() && !fromMeasurement.isBlank() && !targetContact.isBlank()
                && !targetMeasurement.isBlank() && !fromContact.equals(targetContact);
        }
    }
    public record Rank(String aid, double score, String reason) {}
    public enum Readiness { NONE, WEAK, SCENE, LABELLED, PROTOCOL, GEO, FUSED, TRIAL }
    public record Decision(String aid, boolean change, String reason, List<Rank> ranks, Readiness readiness) {
        public Decision(String aid, boolean change, String reason, List<Rank> ranks) {
            this(aid, change, reason, ranks, Readiness.NONE);
        }
        public Decision { ranks = List.copyOf(ranks); if (readiness == null) readiness = Readiness.NONE; }
    }
    /** Frozen before target feedback. Qualification does not depend on winning a score margin. */
    public record CandidateEvidence(String aid, SelectionCalibration.Features features, double baseScore,
                                    boolean evidenceQualified, Readiness readiness, String sceneId) {
        public SelectionCalibration.Candidate calibrationCandidate() {
            return new SelectionCalibration.Candidate(aid,features,baseScore,evidenceQualified && readiness != Readiness.LABELLED);
        }
    }
    /** radioCounterexamples are execution vetoes: measured contradictions or a known rival whose
     * distinguishing modality is unavailable. They never turn that rival into a training label.
     */
    public record Evaluation(Decision decision, List<CandidateEvidence> candidates,
                             Map<String,Set<String>> radioCounterexamples) {
        public Evaluation(Decision decision,List<CandidateEvidence> candidates) { this(decision,candidates,Map.of()); }
        public Evaluation {
            candidates = List.copyOf(candidates);
            Map<String,Set<String>> frozen = new HashMap<>();
            radioCounterexamples.forEach((aid,rivals) -> frozen.put(aid,Set.copyOf(rivals)));
            radioCounterexamples = Map.copyOf(frozen);
        }
    }
    /** A current measured exclusion of every protocol rival, never a numeric score lease. */
    public static final class RadioDisambiguation {
        private final String winner;
        private final Set<String> conflicts;
        private final Frame frame;
        private final Evaluation evaluation;
        private final Decision selected;
        private final long observedAt;
        private final ModelRevision owner;
        private final long modelRevision, issuedWall, validThroughWall;
        private final List<Card> cards;
        private RadioDisambiguation(String winner,Set<String> conflicts,Frame frame,Evaluation evaluation,Decision selected,long at,
                ModelRevision owner,long modelRevision,List<Card> cards,long issuedWall,long validThroughWall) {
            this.winner = winner; this.conflicts = Set.copyOf(conflicts); this.frame = frame;
            this.evaluation = evaluation; this.selected = selected; observedAt = at;
            this.owner = owner; this.modelRevision = modelRevision; this.cards = List.copyOf(cards);
            this.issuedWall = issuedWall; this.validThroughWall = validThroughWall;
        }
        public String winner() { return winner; }
        public Set<String> conflicts() { return conflicts; }
        public Frame frame() { return frame; }
        public long observedAt() { return observedAt; }
        public boolean matches(Frame current,String aid,Set<String> conflictingAids,long elapsed) {
            return current != null && winner.equals(aid) && conflicts.equals(conflictingAids)
                && elapsed >= observedAt && elapsed-observedAt <= 1500 && frame.equals(current.current(elapsed));
        }
        public boolean matches(Decision current,Set<String> conflictingAids,long elapsed) {
            return selected.equals(current) && conflicts.equals(conflictingAids)
                && elapsed >= observedAt && elapsed-observedAt <= 1500;
        }
    }
    private final ModelRevision modelRevision = new ModelRevision();
    private RadioHistoryIndex radioIndex;
    private long radioIndexRevision = -1;
    public final SceneMemory sceneMemory = new SceneMemory(modelRevision);
    public void rebuildSceneMemory() { sceneMemory.absorb(samples); }
    public final List<Sample> samples = new ModelRevision.List<>(modelRevision);
    public final List<Trip> trips = new ArrayList<>();
    private Map<String,Set<String>> readerReferenceAuthority = Map.of();
    /** A complete current publisher snapshot authorizes aid/reference pairs. Unknown
     * authority withholds derived labels without deleting their original evidence. */
    public void setReaderReferenceAuthority(Map<String,Set<String>> references) {
        Map<String,Set<String>> frozen = new HashMap<>();
        references.forEach((aid,ids) -> frozen.put(aid,Set.copyOf(ids)));
        Map<String,Set<String>> next = Map.copyOf(frozen);
        if (readerReferenceAuthority.equals(next)) return;
        try (var ignored = modelRevision.write()) { readerReferenceAuthority = next; }
    }
    public void clearReaderReferenceAuthority() { setReaderReferenceAuthority(Map.of()); }
    /** Conservative scheduling hint, not a proof that the winner depends on this source.
     * The owner must re-evaluate after refreshing authority before executing a queued action. */
    public boolean hasReaderReferenceEvidence(String aid,long wall) {
        for (Sample sample : samples) if (referenceEvidence(sample,aid,wall)) return true;
        for (SceneMemory.Entry entry : sceneMemory.snapshot().entries()) if (entry.aid().equals(aid))
            for (Sample sample : entry.witnesses()) if (referenceEvidence(sample,aid,wall)) return true;
        return false;
    }
    private boolean referenceEvidence(Sample sample,String aid,long wall) {
        return sample.aid().equals(aid) && sample.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE
            && authorizedReference(sample) && MemoryPolicy.usable(sample,wall);
    }
    private boolean authorizedReference(Sample sample) {
        return sample.identity().origin() != EvidenceIdentity.Origin.READER_REFERENCE
            || readerReferenceAuthority.getOrDefault(sample.aid(),Set.of()).contains(sample.identity().referenceId());
    }
    private static final int SCENE_CACHE_AIDS = 16, SCENE_CACHE_WEIGHT = 16384;
    private record SceneInput(List<Sample> mature,List<SceneMemory.Entry> saved) {
        private SceneInput { mature = List.copyOf(mature); saved = List.copyOf(saved); }
    }
    private record CachedScenes(SceneInput input,List<Scene> scenes,int weight) {}
    private final LinkedHashMap<String,CachedScenes> sceneCache = new LinkedHashMap<>(16,.75f,true);
    private int sceneCacheWeight;
    public static final long MAX_AGE = 30L * 86400000;
    // A general observation horizon, not a prescribed route or travel time.
    public static final long MIN_TRIP_GAP = 4000, MAX_TRIP_GAP = 30 * 60000;

    /** Refresh presence only after a paired, quiet interaction. The original sample,
     * label, timestamp, visit and measurements remain unchanged; this never trains confidence. */
    public int observeAssociations(String aid, Frame observed, EvidenceIdentity receipt, List<Card> cards, long wall) {
        if(!ContinuationLearning.measured(observed,receipt)) return 0;
        observed = ContinuationLearning.radios(observed,receipt,observed.elapsed());
        List<Sample> available = continuationEvidence().stream().filter(s -> MemoryPolicy.usable(s,wall))
            .collect(java.util.stream.Collectors.toList());
        Decision match=ContinuationLearning.choose(ContinuationLearning.assess(cards,available,observed,wall,
            observed.elapsed(),trialPositiveProjection),aid,List.of());
        if(match==null || !aid.equals(match.aid())) return 0;
        List<Sample> positives = available.stream().map(trialPositiveProjection).filter(Objects::nonNull)
            .collect(java.util.stream.Collectors.toList());
        int count=0;
        for(int i=0;i<samples.size();i++) {
            Sample s=samples.get(i);
            if(aid.equals(s.aid()) && MemoryPolicy.trialEvidence(s) && MemoryPolicy.usable(s,wall)
                    && !s.identity().sameContact(receipt) && wall>s.lastSeen()) {
                Sample positive = trialPositiveProjection.apply(s);
                if (positive != null && ContinuationLearning.match(observed,positive,positives)>=.9) {
                    samples.set(i,new Sample(s.aid(),s.signals(),s.hour(),s.time(),s.inferred(),s.directed(),s.settled(),s.identity(),wall)); count++;
                }
            }
        }
        return count;
    }
    public void learn(String aid, Frame frame, long now) { learn(aid, frame, now, false); }
    public void learn(String aid, Frame frame, long now, boolean inferred) {
        learn(aid, frame, now, inferred, false);
    }
    public void learn(String aid, Frame frame, long now, boolean inferred, boolean directed) {
        learn(aid, frame, now, inferred, directed, !inferred);
    }
    public void learn(String aid, Frame frame, long now, boolean inferred, boolean directed, boolean settled) {
        learn(aid, frame, now, inferred, directed, settled, EvidenceIdentity.unknown());
    }
    public void learn(String aid, Frame frame, long now, boolean inferred, boolean directed, boolean settled, EvidenceIdentity identity) {
        learn(aid, frame, now, inferred, directed, settled, identity, now);
    }
    /** Restored capsule witnesses carry their original presence clock. Ordinary
     * deliveries still initialize it at collection and cannot renew an existing row. */
    private void learn(String aid, Frame frame, long now, boolean inferred, boolean directed, boolean settled,
                       EvidenceIdentity identity, long initialLastSeen) {
        if (identity == null) identity = EvidenceIdentity.unknown();
        if (aid == null || aid.isEmpty() || frame == null || !MemoryPolicy.validSignals(frame.signals())
                || !identity.supportsMatureSupport() && !identity.supportsTrialObservation()) return;
        if (identity.supportsTrialObservation()) { inferred = true; directed = false; settled = false; }
        if (identity.origin() == EvidenceIdentity.Origin.ASSOCIATION
                || identity.origin() == EvidenceIdentity.Origin.PASSIVE && inferred && !directed && !settled) {
            // This is the final admission boundary, including callers outside DailyLearning.
            // A Sample cannot recover the per-feature clocks after the frame is discarded.
            if (!ContinuationLearning.measured(frame,identity,frame.elapsed())) return;
            frame = ContinuationLearning.radios(frame,identity,frame.elapsed());
            Map<String,String> measurements = new TreeMap<>();
            for (String key : frame.signals().keySet()) measurements.put(key,identity.measurementFor(key));
            identity = identity.withMeasurements(measurements);
        }
        // 'now' is the original observation time, including older rows being promoted today.
        // Replaying one such row must not delete later observations from other cards.
        samples.removeIf(s -> !MemoryPolicy.retain(s, now));
        // Promotion updates one frozen measurement. A new measurement of the same contact keeps
        // its own feature cutoff, while visit/episode identity still prevents another visit vote.
        for (int i = 0; i < samples.size(); i++) {
            Sample old = samples.get(i);
            boolean sameMeasurement = identity.sameContact(old.identity())
                && !identity.measurementKey().isEmpty()
                && identity.measurementKey().equals(old.identity().measurementKey());
            if (old.aid().equals(aid) && sameMeasurement) {
                EvidenceIdentity source = identity.qualityRank() >= old.identity().qualityRank() ? identity : old.identity();
                Sample replacement = new Sample(aid, old.signals(), old.hour(), old.time(), old.inferred() && inferred,
                    old.directed() || directed, old.settled() || settled, old.identity().withSource(source), old.lastSeen());
                if (replacement.equals(old)) return;
                samples.set(i, replacement);
                sceneMemory.absorb(samples.stream().filter(s -> s.aid().equals(aid)).collect(java.util.stream.Collectors.toList()));
                return;
            }
        }
        samples.add(new Sample(aid, frame.signals(), frame.hour(), now, inferred, directed, settled, identity, initialLastSeen));
        sceneMemory.absorb(samples.stream().filter(s -> s.aid().equals(aid)).collect(java.util.stream.Collectors.toList()));
        LearningMemory.trim(samples);
    }
    /** Corrections require the actual contact or selection episode; time alone cannot identify a failed target. */
    public void correctRecent(String aid, Frame scene, long wall) {
        correctRecent(aid,scene,wall,EvidenceIdentity.unknown());
    }
    public void correctRecent(String aid, Frame scene, long wall, EvidenceIdentity identity) {
        if (scene == null) return;
        List<SceneMemory.Entry> before=sceneMemory.snapshot().entries();
        List<Sample> withdrawn = new ArrayList<>();
        for (Sample sample : samples) if (corrected(sample, aid, scene, wall, identity)) withdrawn.add(sample);
        for (SceneMemory.Entry entry : before) for (Sample sample : entry.witnesses())
            if (corrected(sample, aid, scene, wall, identity)) withdrawn.add(sample);
        samples.removeIf(s -> corrected(s,aid,scene,wall,identity));
        sceneMemory.correctRecent(aid,scene,wall,identity);
        restoreSurvivingWitnesses(before,aid,sample -> !corrected(sample,aid,scene,wall,identity));
        revokeTrips(withdrawn);
        // A target correction withdraws the full mislabelled contact, including measurements already evicted from raw storage.
        if (identity != null && !identity.contactId().isEmpty()) trips.removeIf(trip ->
            trip.from().equals(aid) && identity.contactId().equals(trip.fromContact())
                || trip.to().equals(aid) && identity.contactId().equals(trip.targetContact()));
    }
    static boolean corrected(Sample sample,String aid,Frame scene,long wall,EvidenceIdentity identity) {
        if (!sample.aid().equals(aid)) return false;
        if (identity != null && !identity.contactId().isEmpty()) {
            EvidenceIdentity old = sample.identity();
            if (identity.sameContact(old)) return true;
            // Independent targets and borrowed reader labels no longer depend on the original
            // automatic choice. Their other contacts are revoked only through their exact source.
            if (old.hasExplicitTarget() || old.origin() == EvidenceIdentity.Origin.READER_REFERENCE) return false;
            if (old.supportsTrialObservation() || MemoryPolicy.trialEvidence(sample))
                return SceneFingerprint.similarity(sample.signals(),scene.signals()) >= .75;
            return !identity.selectionEpisodeId().isEmpty()
                && identity.selectionEpisodeId().equals(old.selectionEpisodeId());
        }
        return false;
    }
    /** The exact contribution key used by learning and history controls, independent of label upgrades. */
    public static boolean matchesObservation(Sample sample, String aid, EvidenceIdentity identity) {
        return sample != null && identity != null && sample.aid().equals(aid)
            && identity.sameContact(sample.identity()) && identity.sameMeasurement(sample.identity());
    }
    /** Remove one measurement, preserving every unrelated raw sample and scene witness.
     * If returning orphaned witnesses cannot fit the raw budget, leave the model unchanged.
     */
    public boolean revokeObservation(String aid, EvidenceIdentity identity) {
        if (identity == null || identity.contactId().isEmpty() || identity.measurementId().isEmpty()) return true;
        SceneMemory.Snapshot before = sceneMemory.snapshot();
        List<Sample> kept = samples.stream().filter(sample -> !matchesObservation(sample, aid, identity))
            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        for (Sample survivor : sceneMemory.revokeObservation(aid, identity)) {
            boolean retained = kept.stream().anyMatch(sample -> sample.equals(survivor)
                || matchesObservation(sample, survivor.aid(), survivor.identity())
                    && sample.time() == survivor.time() && sample.hour() == survivor.hour()
                    && sample.identity().origin() == survivor.identity().origin()
                    && sample.identity().referenceId().equals(survivor.identity().referenceId())
                    && sample.identity().visitId().equals(survivor.identity().visitId())
                    && sample.identity().selectionEpisodeId().equals(survivor.identity().selectionEpisodeId())
                    && sample.identity().featureMeasurements().entrySet().containsAll(survivor.identity().featureMeasurements().entrySet())
                    && sample.inferred() == survivor.inferred() && sample.directed() == survivor.directed()
                    && sample.settled() == survivor.settled() && sample.lastSeen() == survivor.lastSeen()
                    && sample.signals().entrySet().containsAll(survivor.signals().entrySet()));
            if (!retained) kept.add(survivor);
        }
        long oldOwn = samples.stream().filter(sample -> sample.aid().equals(aid)).count();
        long keptOwn = kept.stream().filter(sample -> sample.aid().equals(aid)).count();
        if (kept.size() > 240 || keptOwn > Math.max(24L, oldOwn)) {
            if (!sceneMemory.restore(before)) throw new IllegalStateException("Cannot roll back exact withdrawal");
            return false;
        }
        samples.clear(); samples.addAll(kept);
        // A derived relation is withdrawn only when one stored endpoint is this exact original measurement.
        revokeTrips(aid, identity);
        return true;
    }

    /** A rejected independent reader reference withdraws only observations derived from it. */
    public void revokeReference(String aid,String referenceId) {
        if (aid == null || aid.isEmpty() || referenceId == null || referenceId.isEmpty()) return;
        List<SceneMemory.Entry> before=sceneMemory.snapshot().entries();
        List<Sample> withdrawn = new ArrayList<>();
        for (Sample sample : samples) if (references(sample, aid, referenceId)) withdrawn.add(sample);
        for (SceneMemory.Entry entry : before) for (Sample sample : entry.witnesses())
            if (references(sample, aid, referenceId)) withdrawn.add(sample);
        samples.removeIf(sample -> references(sample,aid,referenceId));
        sceneMemory.revokeReference(aid,referenceId);
        restoreSurvivingWitnesses(before,aid,sample -> !references(sample,aid,referenceId));
        revokeTrips(withdrawn);
    }
    private void revokeTrips(String aid, EvidenceIdentity identity) {
        if (identity == null || identity.contactId().isEmpty() || identity.measurementId().isEmpty()) return;
        trips.removeIf(trip -> matchesTripEndpoint(trip, aid, identity));
    }
    private void revokeTrips(List<Sample> withdrawn) {
        trips.removeIf(trip -> withdrawn.stream().anyMatch(sample -> matchesTripEndpoint(trip, sample.aid(), sample.identity())));
    }
    private static boolean matchesTripEndpoint(Trip trip, String aid, EvidenceIdentity identity) {
        if (identity.contactId().isEmpty() || identity.measurementId().isEmpty()) return false;
        return trip.from().equals(aid) && identity.contactId().equals(trip.fromContact())
                && identity.measurementId().equals(trip.fromMeasurement())
            || trip.to().equals(aid) && identity.contactId().equals(trip.targetContact())
                && identity.measurementId().equals(trip.targetMeasurement());
    }
    private void restoreSurvivingWitnesses(List<SceneMemory.Entry> before,String aid,java.util.function.Predicate<Sample> keep) {
        Set<String> retained=new HashSet<>(); sceneMemory.snapshot().entries().forEach(entry -> retained.add(entry.id()));
        // Losing a capsule's maturity must not erase its surviving unrelated target observations.
        // Rehome them with their original identity/time; the ordinary raw budget still applies.
        for (SceneMemory.Entry entry : before) if (entry.aid().equals(aid) && !retained.contains(entry.id()))
            for (Sample sample : entry.witnesses()) if (keep.test(sample))
                learn(sample.aid(),new Frame(sample.signals(),Set.of(),-1,sample.hour()),sample.time(),
                    sample.inferred(),sample.directed(),sample.settled(),sample.identity(),sample.lastSeen());
    }
    static boolean references(Sample sample,String aid,String referenceId) {
        return sample.aid().equals(aid) && sample.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE
            && !referenceId.isEmpty() && referenceId.equals(sample.identity().referenceId());
    }
    public void remapSignals(Map<String,String> aliases) {
        if (aliases == null || aliases.isEmpty()) return;
        for (int i = 0; i < samples.size(); i++) samples.set(i,remap(samples.get(i),aliases));
        for (int i = 0; i < trips.size(); i++) {
            Trip t = trips.get(i);
            trips.set(i,new Trip(t.from(),t.to(),MemoryPolicy.remapSignals(t.signals(),aliases),t.time(),t.gapMillis(),t.inferred(),
                t.fromContact(),t.fromMeasurement(),t.targetContact(),t.targetMeasurement()));
        }
        List<Sample> ungrouped = sceneMemory.remapSignals(aliases);
        if (!ungrouped.isEmpty()) {
            for (Sample witness : ungrouped) if (!samples.contains(witness)) samples.add(witness);
            // Regroup only from the remapped real observations; lost agreement cannot
            // inherit the old scene's maturity or calibration identity.
            sceneMemory.absorb(samples);
            LearningMemory.trim(samples);
        }
    }
    static Sample remap(Sample sample,Map<String,String> aliases) {
        Frame original = new Frame(sample.signals(),Set.of(),-1,sample.hour());
        Frame mapped = MemoryPolicy.remapFrame(original,aliases);
        return new Sample(sample.aid(),mapped.signals(),sample.hour(),sample.time(),
            sample.inferred(),sample.directed(),sample.settled(),MemoryPolicy.remapIdentity(sample.identity(),original,aliases),sample.lastSeen());
    }
    /** Store the real source and target acquisitions together; incomplete endpoints never produce a trip. */
    public void transition(String from, String to, Frame frame, long now, long gapMillis, boolean inferred,
                           EvidenceIdentity fromIdentity, EvidenceIdentity targetIdentity) {
        if (from == null || from.isEmpty() || to == null || to.isEmpty() || from.equals(to) || frame == null
                || !MemoryPolicy.validSignals(frame.signals()) || now < 0 || gapMillis < MIN_TRIP_GAP || gapMillis > MAX_TRIP_GAP
                || fromIdentity == null || targetIdentity == null || !fromIdentity.supportsMatureSupport()
                || !targetIdentity.supportsMatureSupport() || fromIdentity.origin() == EvidenceIdentity.Origin.READER_REFERENCE
                || targetIdentity.origin() == EvidenceIdentity.Origin.READER_REFERENCE) return;
        Trip trip = new Trip(from, to, frame.signals(), now, gapMillis, inferred,
            fromIdentity.contactId(), fromIdentity.measurementId(), targetIdentity.contactId(), targetIdentity.measurementId());
        if (!trip.hasProvenance()) return;
        trips.add(trip);
        while (trips.size() > 240) trips.remove(0);
    }
    /** The timing of a single optional observation follows measured transitions. No learned timing means no timer. */
    public long nextObservationDelay(String from, long now) {
        List<Long> gaps = new ArrayList<>();
        for (Trip t : trips) if (t.hasProvenance() && !t.inferred() && from.equals(t.from()) && now >= t.time() && now - t.time() <= MAX_AGE
            && t.gapMillis() >= MIN_TRIP_GAP && t.gapMillis() <= MAX_TRIP_GAP) gaps.add(t.gapMillis());
        if (gaps.size() < 3) return 0;
        gaps.sort(Long::compareTo);
        // Timing of optional anticipation, independent of admission for an actual NFC request.
        return Math.max(30000, Math.min(120000, gaps.get(gaps.size() / 2) * 4 / 5));
    }
    private static boolean matchesLearnedTiming(long elapsed, long learned) {
        if (elapsed < MIN_TRIP_GAP || elapsed > MAX_TRIP_GAP || learned < MIN_TRIP_GAP || learned > MAX_TRIP_GAP) return false;
        double ratio = (elapsed + 1000d) / (learned + 1000d);
        return ratio >= .4 && ratio <= 2.5;
    }
    private record Scene(String id, SceneFingerprint.Prototype prototype, List<Sample> witnesses, boolean labelled) {
        Scene(String id,SceneFingerprint.Prototype prototype,List<Sample> witnesses) { this(id,prototype,witnesses,false); }
        int supportFloor() { return labelled ? 1 : 2; }
    }
    private record SceneAssessment(Scene scene, double match, boolean radioKnown, boolean qualified) {}
    private record Scored(CandidateEvidence evidence, double radio, Scene scene, List<SceneAssessment> alternatives, String reason) {}

    public Decision decide(List<Card> all, Frame frame, String current, String previous,
                           long sincePrevious, Map<String,Integer> hints, long nowWall, long nowElapsed) {
        return evaluate(all,frame,current,previous,sincePrevious,hints,nowWall,nowElapsed).decision();
    }

    /** Only actual radio cores can resolve a current protocol conflict. Missing history
     * or an unobserved rival mode remains unknown even when another mode scores poorly. */
    public RadioDisambiguation disambiguateRadio(List<Card> cards,Frame radioFrame,Evaluation evaluation,
            Decision selected,Set<String> conflictingAids,long wall,long elapsed) {
        long generation = modelRevision.stable();
        if (generation < 0 || wall < 0) return null;
        try {
            RadioDisambiguation proof = computeDisambiguation(cards == null ? null : List.copyOf(cards),radioFrame,evaluation,selected,
                conflictingAids == null ? null : Set.copyOf(conflictingAids),wall,elapsed,generation);
            return modelRevision.stable() == generation ? proof : null;
        } catch (RuntimeException changedDuringCapture) { return null; }
    }
    private RadioDisambiguation computeDisambiguation(List<Card> cards,Frame radioFrame,Evaluation evaluation,
            Decision selected,Set<String> conflictingAids,long wall,long elapsed,long generation) {
        if (cards == null || radioFrame == null || evaluation == null || selected == null || conflictingAids == null
                || elapsed < 0 || conflictingAids.size() < 2 || conflictingAids.size() > 16
                || !conflictingAids.contains(selected.aid()) || !readerKeys(radioFrame.signals()).isEmpty()
                || selected.readiness() != Readiness.SCENE && selected.readiness() != Readiness.LABELLED) return null;
        Set<String> eligible = new HashSet<>(); cards.forEach(card -> { if (card.eligible()) eligible.add(card.aid()); });
        Set<String> evaluated = new HashSet<>(); evaluation.candidates().forEach(candidate -> evaluated.add(candidate.aid()));
        if (!eligible.containsAll(conflictingAids) || !eligible.equals(evaluated)
                || evaluated.size() != evaluation.candidates().size()) return null;
        Frame current = radioFrame.current(elapsed);
        Map<String,Integer> measured = local(current.signals());
        if (measured.isEmpty() || measured.keySet().stream().anyMatch(key -> !current.observed().containsKey(key))) return null;
        CandidateEvidence target = evaluation.candidates().stream().filter(candidate -> candidate.aid().equals(selected.aid()))
            .findFirst().orElse(null);
        if (target == null || !target.evidenceQualified() || !Double.isFinite(target.baseScore()) || target.baseScore() < 65
                || target.readiness() != selected.readiness() || (target.features().knownMask() & 1) == 0) return null;
        RadioHistoryIndex.Query query = radioHistory().new Query(cards,wall);
        List<Scene> own = scenes(selected.aid(),query.matureHistory(selected.aid()),wall);
        Scene positive = null;
        for (Scene scene : own) if (scene.id().equals(target.sceneId())) {
            SceneAssessment assessment = assessScene(scene,current);
            if (assessment.qualified() && 80*assessment.match() >= 65
                    && Math.abs(assessment.match()-target.features().values()[0]) < 1e-9
                    && (scene.labelled() ? Readiness.LABELLED : Readiness.SCENE) == selected.readiness()) { positive = scene; break; }
        }
        if (positive == null) return null;
        for (String rival : conflictingAids) if (!rival.equals(selected.aid())) {
            List<Sample> history = query.matureHistory(rival);
            List<Scene> alternatives = scenes(rival,history,wall);
            if (alternatives.isEmpty()) return null;
            for (Scene alternative : alternatives) {
                if (!supportedRadioScene(alternative) || !excludesRadioMode(current,positive,alternative)) return null;
            }
            // A lone established row or a legal weak local mode can be absent from the
            // mature scene list. It cannot disappear just because an older scene exists.
            Set<Sample> observations = new LinkedHashSet<>(history);
            samples.stream().filter(row -> row.aid().equals(rival) && MemoryPolicy.usable(row,wall)
                && MemoryPolicy.trialEvidence(row)).forEach(observations::add);
            for (Sample row : observations) if (MemoryPolicy.usable(row,wall)
                    && hasLocalRadio(row.signals()) && alternatives.stream().noneMatch(scene -> explainsMode(scene,row))) return null;
        }
        long validThroughWall = validThroughWall(eligible,wall);
        return new RadioDisambiguation(selected.aid(),conflictingAids,current,evaluation,selected,elapsed,
            modelRevision,generation,cards,wall,validThroughWall);
    }
    /** Final-thread guard: immutable bindings and atomic model stamp only. No model
     * traversal, scene-cache access, monitor acquisition, IPC or owner-thread wait. */
    public boolean validDisambiguation(RadioDisambiguation proof,List<Card> cards,Frame radioFrame,long wall,long elapsed) {
        return proof != null && proof.owner == modelRevision && proof.cards.equals(cards)
            && wall >= proof.issuedWall && wall <= proof.validThroughWall
            && proof.matches(radioFrame,proof.winner(),proof.conflicts(),elapsed)
            && modelRevision.stable() == proof.modelRevision;
    }
    private long validThroughWall(Set<String> eligible,long wall) {
        RadioHistoryIndex index = radioHistory();
        long through = Long.MAX_VALUE;
        // Include authorized future and expired rows. A later time boundary may
        // admit a rival even when the model revision itself has stayed stable.
        for (String aid : eligible) for (Sample row : index.retained(aid)) {
            if (!row.identity().supportsMatureSupport() && !row.identity().supportsTrialObservation()) continue;
            if (row.time() > wall) through = Math.min(through,row.time()-1);
            if (!LearningMemory.established(row)) {
                if (row.lastSeen() > wall) through = Math.min(through,row.lastSeen()-1);
                long seen = row.identity().supportsTrialObservation() || MemoryPolicy.trialEvidence(row) ? row.lastSeen() : row.time();
                long expires = seen > Long.MAX_VALUE-MemoryPolicy.OBSERVATION_MS ? Long.MAX_VALUE : seen+MemoryPolicy.OBSERVATION_MS;
                if (expires >= wall) through = Math.min(through,expires);
            }
        }
        return through;
    }
    private static boolean supportedRadioScene(Scene scene) {
        SceneFingerprint.Prototype p = scene.prototype(); int floor = scene.supportFloor();
        return p.visits() >= floor && p.measurements() >= floor && !p.signals().isEmpty()
            && p.signals().keySet().stream().allMatch(key -> p.featureMeasurements().getOrDefault(key,0) >= floor);
    }
    private static boolean excludesRadioMode(Frame current,Scene positive,Scene rival) {
        if (positive.labelled() && rival.labelled() && positive.prototype().signals().size() == 1
                && rival.prototype().signals().size() == 1 && positive.prototype().signals().keySet().equals(rival.prototype().signals().keySet())
                && positive.prototype().signals().keySet().iterator().next().startsWith("w:")) return false;
        if (pairMargin(current.signals(),positive,rival) >= 15
                || SceneFingerprint.contradicted(current.signals(),rival.prototype(),rival.supportFloor())) return true;
        for (String prefix : current.completeScans().keySet()) {
            Set<String> expected = new HashSet<>(); rival.prototype().signals().keySet().stream()
                .filter(key -> key.startsWith(prefix) && rival.prototype().featureMeasurements().getOrDefault(key,0) >= rival.supportFloor())
                .forEach(expected::add);
            if (!expected.isEmpty() && expected.stream().filter(current.signals()::containsKey).count() < .7*expected.size()) return true;
        }
        return false;
    }
    private static boolean explainsMode(Scene scene,Sample row) {
        Map<String,Integer> observed = local(row.signals());
        Map<String,Integer> expected = scene.prototype().signals();
        if (observed.isEmpty() || !observed.keySet().equals(expected.keySet())
                || observed.keySet().stream().anyMatch(key -> row.identity().measurementFor(key).isEmpty())) return false;
        if (observed.equals(expected)) return true;
        // Only a fully measured repeat of the existing core is explained; a missing
        // modality or an additional local beacon remains an unrepresented rival mode.
        return SceneFingerprint.match(observed,scene.prototype()) >= .9
            && !SceneFingerprint.contradicted(observed,scene.prototype(),scene.supportFloor());
    }

    /** Computes the baseline and all admissible candidates without consuming a label or changing memory. */
    public Evaluation evaluate(List<Card> all, Frame frame, String current, String previous,
                               long sincePrevious, Map<String,Integer> hints, long nowWall, long nowElapsed) {
        Frame observed = frame.current(nowElapsed);
        Map<String,Card> byAid = new TreeMap<>();
        for (Card card : all) if (card.eligible()) byAid.merge(card.aid(),card,(first,second) ->
            first.site().equals(second.site()) ? first : new Card(first.aid(),first.name(),true,""));
        List<Card> cards = List.copyOf(byAid.values());
        RadioHistoryIndex.Query query = radioHistory().new Query(cards,nowWall);
        Map<String,ContinuationLearning.Assessment> trialMatches =
            ContinuationLearning.assess(query,observed,nowElapsed,trialPositiveProjection);
        List<Scored> scored = new ArrayList<>();
        Set<String> readers = readerKeys(observed.signals());
        Map<String,Integer> region = cells(observed.signals());
        TripSupport support = cards.isEmpty() ? null : tripSupport(previous,sincePrevious,nowWall,observed);
        for (Card card : cards) scored.add(score(card,cards,observed,support,hints,nowWall,
            trialMatches.get(card.aid()),query,readers,region));
        // The TreeMap above already supplies unique candidates in AID order.
        List<Rank> ranks = new ArrayList<>(scored.size());
        List<CandidateEvidence> candidates = new ArrayList<>(scored.size());
        for (Scored row : scored) {
            CandidateEvidence evidence = row.evidence();
            candidates.add(evidence);
            ranks.add(new Rank(evidence.aid(),evidence.baseScore(),row.reason()));
        }
        ranks.sort(RANK_ORDER);
        Map<String,Set<String>> counterexamples = new HashMap<>();
        Set<String> missingDiscriminators = new HashSet<>();
        // Query.overlap only returns rows belonging to eligible AIDs. With one
        // distinct eligible AID every hit would be discarded as self-evidence.
        boolean hasRivals = scored.size() > 1;
        Set<Sample> represented = null, liveHits = null;
        for (Scored candidate : scored) {
            if (!hasRivals) { counterexamples.put(candidate.evidence().aid(),Set.of()); continue; }
            Set<String> rivals = new HashSet<>();
            if (candidate.scene() != null && (candidate.evidence().readiness() == Readiness.SCENE
                    || candidate.evidence().readiness() == Readiness.LABELLED || candidate.evidence().readiness() == Readiness.GEO)) {
                // Build the witness index only if a qualified scene needs it.
                if (represented == null) {
                    represented = new HashSet<>();
                    for (Scored card : scored) for (var mode : card.alternatives()) represented.addAll(mode.scene().witnesses());
                    liveHits = query.overlap(observed.signals().keySet());
                }
                Set<Sample> possible = query.overlap(candidate.scene().prototype().signals().keySet());
                possible.addAll(liveHits);
                for (Sample row : possible) {
                    if (candidate.evidence().aid().equals(row.aid()) || rivals.contains(row.aid())) continue;
                    if (!MemoryPolicy.trialEvidence(row) && (!LearningMemory.established(row)
                            || represented.contains(row))) continue;
                    if (ContinuationLearning.unresolvedRow(observed,candidate.scene().prototype(),row,query)) rivals.add(row.aid());
                }
                if (!rivals.isEmpty()) missingDiscriminators.add(candidate.evidence().aid());
            }
            for (Scored rival : scored) if (candidate != rival) {
                if (rival.evidence().evidenceQualified()) {
                    double pair = rivalMargin(observed.signals(),candidate.scene(),rival);
                    if (pair <= -15 || rival.radio()-candidate.radio() >= 15) rivals.add(rival.evidence().aid());
                }
                if (!candidate.evidence().evidenceQualified() || candidate.scene() == null) continue;
                for (SceneAssessment mode : rival.alternatives()) {
                    if (!SceneFingerprint.unobservedCompetitor(observed.signals(),observed.completeScans().keySet(),
                            candidate.scene().prototype(),mode.scene().prototype(),mode.qualified(),
                            candidate.scene().supportFloor(),mode.scene().supportFloor())) continue;
                    rivals.add(rival.evidence().aid()); missingDiscriminators.add(candidate.evidence().aid());
                    break;
                }
            }
            counterexamples.put(candidate.evidence().aid(),Set.copyOf(rivals));
        }
        if (cards.isEmpty()) return new Evaluation(hold(current,"没有可自动切换的普通 NFC 卡",ranks),candidates,counterexamples);
        List<Scored> winners = new ArrayList<>();
        for (Scored candidate : scored) {
            if (!candidate.evidence().evidenceQualified() || candidate.evidence().baseScore() < 65) continue;
            if (missingDiscriminators.contains(candidate.evidence().aid()) && candidate.evidence().readiness() != Readiness.PROTOCOL) continue;
            boolean wins = true;
            for (Scored rival : scored) {
                if (rival == candidate || !rival.evidence().evidenceQualified()) continue;
                double radioMargin = rivalMargin(observed.signals(),candidate.scene(),rival);
                boolean direct = candidate.evidence().readiness() == Readiness.PROTOCOL
                    || candidate.evidence().readiness() == Readiness.GEO;
                // Learned habits or missing modalities cannot overturn an actual radio counterexample.
                if (!direct && (radioMargin <= -15 || rival.radio()-candidate.radio() >= 15)) { wins = false; break; }
                double margin = candidate.evidence().baseScore()-rival.evidence().baseScore();
                if (margin < 15 && (direct || radioMargin < 15
                        || rival.evidence().readiness() == Readiness.PROTOCOL
                        || rival.evidence().readiness() == Readiness.GEO)) { wins = false; break; }
            }
            if (wins) winners.add(candidate);
        }
        Decision trial = ContinuationLearning.choose(trialMatches,current,ranks);
        if (trial != null && winners.stream().noneMatch(s -> s.evidence().aid().equals(trial.aid()))) {
            boolean directRival = candidates.stream().anyMatch(c -> !c.aid().equals(trial.aid())
                && (c.readiness() == Readiness.PROTOCOL || c.readiness() == Readiness.GEO));
            boolean unresolvedScene = candidates.stream().anyMatch(c -> c.evidenceQualified()
                && !c.aid().equals(trial.aid()) && !counterexamples.get(c.aid()).contains(trial.aid()));
            if (!directRival && !unresolvedScene && winners.isEmpty() && counterexamples.get(trial.aid()).isEmpty())
                return new Evaluation(trial,candidates,counterexamples);
            if (!directRival && !winners.isEmpty()) {
                for (var c : candidates) if (c.evidenceQualified() && !c.aid().equals(trial.aid())) {
                    Set<String> vetoes = new HashSet<>(counterexamples.get(c.aid()));
                    vetoes.add(trial.aid());
                    counterexamples.put(c.aid(),vetoes);
                }
                return new Evaluation(hold(current,"现场试用与成熟场景指向不同卡，等待区分线索",ranks),candidates,counterexamples);
            }
        }
        if (winners.size() != 1) return new Evaluation(hold(current,
            !missingDiscriminators.isEmpty() ? "已知竞争场景缺少可靠区分依据，等待测量或明确协议"
                : candidates.stream().filter(CandidateEvidence::evidenceQualified).count() > 1
                ? "多张卡有现场依据但尚不能消歧，保留当前卡" : "现场证据不足，等待独立观察或明确协议",ranks),candidates,counterexamples);
        Scored best = winners.get(0);
        String why = best.reason();
        if (ranks.stream().anyMatch(r -> !r.aid().equals(best.evidence().aid())
                && best.evidence().baseScore()-r.score() < 15)) why += "、成熟场景的局部 RSSI 对照已消歧";
        return new Evaluation(new Decision(best.evidence().aid(),!best.evidence().aid().equals(current),why,
            ranks,best.evidence().readiness()),candidates,counterexamples);
    }

    /** Caller must establish ACTIVE calibration for this frozen context. Calibration changes ranking
     * only: it cannot supply a scene, remove measured counterevidence, or requalify a protocol conflict.
     */
    public Decision applyCalibration(Evaluation frozen,Map<String,Double> adjustments,String current) {
        return applyCalibration(frozen,adjustments,current,15);
    }
    /** The specialized margin requires the caller to establish ACTIVE quality for that exact policy. */
    public Decision applyCalibration(Evaluation frozen,Map<String,Double> adjustments,String current,double requiredMargin) {
        if (frozen == null || adjustments == null || frozen.decision().readiness() != Readiness.NONE)
            return frozen == null ? hold(current,"没有可校准的冻结现场",List.of()) : frozen.decision();
        if (requiredMargin != 15 && requiredMargin != SelectionCalibration.CALIBRATED_MINIMUM_MARGIN) return frozen.decision();
        List<CandidateEvidence> admitted = frozen.candidates().stream().filter(CandidateEvidence::evidenceQualified)
            .collect(java.util.stream.Collectors.toList());
        if (admitted.size() < 2 || admitted.stream().anyMatch(c -> c.readiness() != Readiness.SCENE
                || !frozen.radioCounterexamples().containsKey(c.aid()))
                || adjustments.values().stream().anyMatch(value -> value == null || !Double.isFinite(value) || Math.abs(value) > 10))
            return frozen.decision();
        List<Rank> ranks = new ArrayList<>();
        for (CandidateEvidence candidate : frozen.candidates()) ranks.add(new Rank(candidate.aid(),candidate.baseScore()
            + (candidate.evidenceQualified() ? adjustments.getOrDefault(candidate.aid(),0d) : 0),"冻结现场与独立反馈校准"));
        ranks.sort(Comparator.comparingDouble(Rank::score).reversed().thenComparing(Rank::aid));
        List<CandidateEvidence> winners = new ArrayList<>();
        for (CandidateEvidence candidate : admitted) {
            double score = candidate.baseScore()+adjustments.getOrDefault(candidate.aid(),0d);
            if (score < 65 || !frozen.radioCounterexamples().get(candidate.aid()).isEmpty()) continue;
            if (admitted.stream().filter(r -> !r.aid().equals(candidate.aid())).allMatch(r ->
                    score-r.baseScore()-adjustments.getOrDefault(r.aid(),0d) >= requiredMargin)) winners.add(candidate);
        }
        if (winners.size() != 1) return hold(current,"校准后仍缺少分差或存在原始无线反证",ranks);
        return new Decision(winners.get(0).aid(),!winners.get(0).aid().equals(current),
            "成熟现场资格与独立反馈校准共同支持",ranks,Readiness.SCENE);
    }

    private static final Comparator<Rank> RANK_ORDER = Comparator.comparingDouble(Rank::score)
            .reversed().thenComparing(Rank::aid);
    private static final class TripCounts { int selected, trusted; }
    private static final class TripSupport {
        int total;
        final Map<String,TripCounts> targets = new HashMap<>();
    }
    private TripSupport tripSupport(String previous,long gap,long wall,Frame frame) {
        if (previous.isEmpty() || trips.size() < 3 || gap < MIN_TRIP_GAP || gap > MAX_TRIP_GAP) return null;
        TripSupport support = null;
        SceneFingerprint.RadioQuery query = null;
        for (Trip trip : trips) {
            if (!trip.from().equals(previous) || !trip.hasProvenance() || wall < trip.time()
                    || wall-trip.time() > MAX_AGE || !matchesLearnedTiming(gap,trip.gapMillis())) continue;
            if (query == null) query = new SceneFingerprint.RadioQuery(frame.signals());
            if (!(query.similarity(trip.signals()) >= .6)) continue;
            if (support == null) support = new TripSupport();
            // Keep even absent destinations in the denominator, as in the per-card calculation.
            support.total++;
            TripCounts counts = support.targets.computeIfAbsent(trip.to(), ignored -> new TripCounts());
            counts.selected++;
            if (!trip.inferred()) counts.trusted++;
        }
        return support;
    }

    private Scored score(Card card,List<Card> cards,Frame frame,TripSupport support,
                         Map<String,Integer> hints,long wall,ContinuationLearning.Assessment trialMatch,RadioHistoryIndex.Query query,
                         Set<String> readers, Map<String,Integer> region) {
        List<Sample> mature = query.matureHistory(card.aid());
        List<Scene> scenes = scenes(card.aid(),mature,wall);
        List<SceneAssessment> alternatives = new ArrayList<>(scenes.size());
        SceneAssessment chosen = null;
        for (Scene scene : scenes) {
            SceneAssessment candidate = assessScene(scene,frame);
            alternatives.add(candidate);
            if (chosen == null || candidate.qualified() && !chosen.qualified()
                    || candidate.qualified() == chosen.qualified() && (candidate.match() > chosen.match()
                        || candidate.match() == chosen.match()
                            && candidate.scene().prototype().visits() > chosen.scene().prototype().visits())) chosen = candidate;
        }
        Scene best = chosen == null ? null : chosen.scene();
        double matched = chosen == null ? 0 : chosen.match();
        boolean radioKnown = chosen != null && chosen.radioKnown();
        int visits = best == null ? 0 : best.prototype().visits();
        int measurements = best == null ? 0 : best.prototype().measurements();
        boolean sceneQualified = chosen != null && chosen.qualified();
        double wireless = radioKnown ? 80*matched : 0;
        if (!sceneQualified) wireless = Math.min(52,wireless);
        double[] features = new double[6]; int known = 0;
        if (radioKnown) { features[0] = matched; known |= 1; }
        List<Sample> contextSamples = radioKnown ? best.witnesses() : mature;
        // Cross-modal reference labels may teach radio context, but cannot vote for the reader
        // template which supplied that label. Keep those references outside protocol support.
        boolean readerKnown = false;
        List<Sample> matches = null;
        if (!readers.isEmpty()) for (Sample row : mature) {
            if (!row.identity().hasExplicitTarget() && row.identity().origin() != EvidenceIdentity.Origin.PASSIVE) continue;
            for (String key : row.signals().keySet()) if (key.startsWith("r:")) {
                readerKnown = true;
                if (!readers.contains(key)) continue;
                if (matches == null) matches = new ArrayList<>();
                matches.add(row);
                break; // One acquisition can have several matching reader keys.
            }
        }
        int readerSupport = matches == null ? 0 : LearningMemory.independent(matches).size();
        int hint = hints.getOrDefault(card.aid(),0);
        if (hint >= 80 && hint <= 100 || readerKnown) {
            features[1] = Math.max(Math.min(1,readerSupport/2d),hint >= 80 && hint <= 100 ? (hint-70)/30d : 0);
            known |= 2;
        }
        if (!region.isEmpty()) for (Sample row : mature) {
            double similarity = regionSimilarity(region,row.signals());
            if (similarity < 0) continue;
            features[2] = Math.max(features[2], similarity);
            known |= 4;
            if (features[2] == 1) break;
        }
        if (!frame.near().isEmpty()) { features[3] = frame.near().contains(card.aid()) ? 1 : 0; known |= 8; }
        TripCounts counts = support == null ? null : support.targets.get(card.aid());
        int total = support == null ? 0 : support.total;
        int selected = counts == null ? 0 : counts.selected, trusted = counts == null ? 0 : counts.trusted;
        if (total >= 3) { features[4] = selected/(double)total; known |= 16; }
        List<Sample> ownVisits = contextSamples.size() >= 3 && frame.hour() >= 0 && frame.hour() < 24
            ? LearningMemory.independent(contextSamples) : List.of();
        if (ownVisits.size() >= 3) {
            int nearby = 0;
            for (Sample visit : ownVisits) if (visit.hour() >= 0 && visit.hour() < 24) {
                int distance = Math.abs(visit.hour()-frame.hour());
                if (Math.min(distance,24-distance) <= 1) nearby++;
            }
            features[5] = nearby/(double)ownVisits.size();
            known |= 32;
        }
        boolean hardware = hint >= 95 && hint <= 100 && hints.entrySet().stream()
            .noneMatch(e -> !e.getKey().equals(card.aid()) && e.getValue() > hint-20
                && cards.stream().anyMatch(c -> c.aid().equals(e.getKey())));
        boolean geo = frame.near().contains(card.aid()) && cards.stream().filter(c -> frame.near().contains(c.aid())).count() == 1
            && cards.stream().filter(c -> !card.site().isEmpty() && card.site().equals(c.site())).count() == 1;
        Readiness readiness = hardware ? Readiness.PROTOCOL : geo ? Readiness.GEO
            : sceneQualified ? best.labelled() ? Readiness.LABELLED : Readiness.SCENE : Readiness.WEAK;
        boolean qualified = hardware || geo || sceneQualified;
        double score = wireless;
        List<String> why = new ArrayList<>();
        if (radioKnown) why.add((best.labelled() ? "明确目标现场匹配 " : "成熟现场匹配 ") + Math.round(100*matched) + "/100"
            + "，独立到访 " + visits + "，测量 " + measurements);
        if (wireless >= 35 && readerSupport >= 2) { score += 20; why.add("重复协议场景支持"); }
        if (features[2] >= .5) score += 8*features[2];
        if (features[3] > 0) score += 10;
        if (hardware || geo) score = Math.max(score,85);
        if (hint >= 80 && hint <= 100) { score += hint-70; why.add("NFC 候选提示"); }
        if (sceneQualified && !best.labelled() && selected >= 3 && features[4] >= .8) {
            score += trusted >= 3 ? 28 : 16; why.add(trusted >= 3 ? "相似现场与间隔下的使用习惯" : "使用顺序辅助");
        }
        if (sceneQualified && !best.labelled() && features[5] >= .7) score += 4;
        if (!qualified) {
            // Weak rows and SSID aliases never enter mature prototypes or calibration qualification.
            double weak = 0;
            if (trialMatch != null) {
                // A weak evidence score remains bounded. Its measured match and source
                // eligibility are reported separately; neither supplies mature readiness.
                weak = 40*trialMatch.similarity();
                why.add(trialMatch.reason());
            } else {
                // This query has already applied authorization, availability and age.
                // Saved scene witnesses are mature and cannot supply a weak vote.
                for (Sample row : query.history(card.aid())) if (!LearningMemory.established(row))
                    weak = Math.max(weak,40*SceneFingerprint.similarity(frame.signals(),row.signals()));
            }
            score = Math.max(score,weak);
            if (hasAlias(frame.signals(),mature)) { score += 2; why.add("网络名称弱提示"); }
            score = Math.min(60,score);
        }
        String sceneId = best == null ? hardware ? "protocol:"+card.aid() : geo ? "geo:"+card.site() : "" : best.id();
        return new Scored(new CandidateEvidence(card.aid(),new SelectionCalibration.Features(features,known),
            score,qualified,readiness,sceneId),wireless,best,alternatives,String.join("、",why));
    }

    /** A closer immature retrieval hit cannot withdraw another scene's independent qualification. */
    private static SceneAssessment assessScene(Scene scene,Frame frame) {
        SceneFingerprint.Prototype prototype = scene.prototype();
        boolean radioKnown = SceneFingerprint.coverage(frame.signals(),prototype,frame.completeScans().keySet());
        double matched = radioKnown ? SceneFingerprint.matchCovered(frame.signals(),prototype,frame.completeScans().keySet()) : 0;
        if (scene.labelled()) {
            // One explicit target is a narrow association, not two visits or a noise estimate.
            // Missing per-key clocks must not be replaced with the frame's aggregate clock.
            boolean measured = true, nearbyWifi = false;
            for (var entry : prototype.signals().entrySet()) {
                String key = entry.getKey();
                Integer current = frame.signals().get(key);
                if (current == null) continue;
                if (!frame.observed().containsKey(key)) { measured = false; break; }
                if (key.startsWith("w:") && entry.getValue() >= -80 && current >= -80) nearbyWifi = true;
            }
            boolean qualified = radioKnown && measured && nearbyWifi && matched >= .9
                && !SceneFingerprint.contradicted(frame.signals(),prototype,1);
            return new SceneAssessment(scene,matched,radioKnown,qualified);
        }
        // Only a single shared BLE feature needs additional stability evidence.
        String loneKey = "";
        for (String key : prototype.signals().keySet()) if (frame.signals().containsKey(key)) {
            if (!loneKey.isEmpty() || !key.startsWith("b:")) { loneKey = ""; break; }
            loneKey = key;
        }
        boolean stableLoneBle = !loneKey.startsWith("b:") || prototype.visits() >= 3
            && prototype.featureMeasurements().getOrDefault(loneKey,0) >= 3
            && prototype.deviation().getOrDefault(loneKey,4d) <= 6 && matched >= .85;
        boolean qualified = radioKnown && prototype.visits() >= 2 && prototype.measurements() >= 2 && matched >= .55
            && !SceneFingerprint.contradicted(frame.signals(),prototype) && stableLoneBle;
        return new SceneAssessment(scene,matched,radioKnown,qualified);
    }

    private static double pairMargin(Map<String,Integer> signals,Scene left,Scene right) {
        return left == null || right == null ? 0 : SceneFingerprint.pairMargin(signals,left.prototype(),right.prototype(),
            left.supportFloor(),right.supportFloor());
    }
    private static double rivalMargin(Map<String,Integer> signals,Scene here,Scored rival) {
        // Every qualified location belonging to this card can explain this contact.
        // A large RSSI contrast against one location cannot eliminate a closer alternative.
        double margin = pairMargin(signals,here,rival.scene());
        for (var mode : rival.alternatives()) if (mode.qualified() && mode.scene() != rival.scene())
            margin = Math.min(margin,pairMargin(signals,here,mode.scene()));
        return margin;
    }

    /** Trial retrieval must retain the same original rivals as mature retrieval. A
     * capsule whose core is only partly scanned still contradicts a claim of uniqueness. */
    private List<Sample> continuationEvidence() {
        Set<Sample> result = new LinkedHashSet<>(samples);
        for (SceneMemory.Entry entry : sceneMemory.snapshot().entries()) result.addAll(entry.witnesses());
        result.removeIf(sample -> !authorizedReference(sample));
        return List.copyOf(result);
    }
    private RadioHistoryIndex radioHistory() {
        long revision = modelRevision.stable();
        if (revision >= 0 && revision == radioIndexRevision && radioIndex != null) return radioIndex;
        RadioHistoryIndex built = new RadioHistoryIndex(continuationEvidence());
        if (revision >= 0 && revision == modelRevision.stable()) {
            radioIndex = built;
            radioIndexRevision = revision;
        }
        return built;
    }
    private List<Scene> scenes(String aid,List<Sample> mature,long wall) {
        List<SceneMemory.Entry> available = sceneMemory.entries(aid,wall,this::authorizedReference);
        SceneInput input = new SceneInput(mature,available);
        CachedScenes cached = sceneCache.get(aid);
        if (cached != null && cached.input().equals(input)) return cached.scenes();
        // Exact immutable evidence is the key: samples and sceneMemory are public and
        // can change without a coordinator revision. Wall-filtered witnesses are also
        // part of this key; current radio/near/hints remain outside it and are rescored.
        if (cached != null) { sceneCache.remove(aid); sceneCacheWeight -= cached.weight(); }
        List<Scene> result = buildScenes(aid,mature,available);
        int weight = sceneCacheWeight(aid,input,result);
        if (weight <= SCENE_CACHE_WEIGHT) {
            while (!sceneCache.isEmpty() && (sceneCache.size() >= SCENE_CACHE_AIDS
                    || sceneCacheWeight + weight > SCENE_CACHE_WEIGHT)) {
                var oldest = sceneCache.entrySet().iterator();
                sceneCacheWeight -= oldest.next().getValue().weight(); oldest.remove();
            }
            sceneCache.put(aid,new CachedScenes(input,result,weight)); sceneCacheWeight += weight;
        }
        return result;
    }
    private static int sceneCacheWeight(String aid,SceneInput input,List<Scene> scenes) {
        // Cache admission only. Oversized public/test input is still evaluated in full.
        if (aid.length() > 256 || input.mature().size() > 88 || input.saved().size() > SceneMemory.PER_CARD)
            return SCENE_CACHE_WEIGHT + 1;
        long weight = 1L + input.mature().size() + input.saved().size() + scenes.size();
        Set<Sample> sources = new HashSet<>(input.mature());
        for (var entry : input.saved()) { weight += 1L + entry.witnesses().size(); sources.addAll(entry.witnesses()); }
        for (Scene scene : scenes) {
            weight += 1L + scene.witnesses().size() + scene.prototype().signals().size()
                + scene.prototype().deviation().size() + scene.prototype().featureMeasurements().size();
            sources.addAll(scene.witnesses());
        }
        for (Sample sample : sources) {
            if (sample.signals().size() > 128 || sample.identity().featureMeasurements().size() > 128)
                return SCENE_CACHE_WEIGHT + 1;
            weight += 1L + sample.signals().size() + sample.identity().featureMeasurements().size();
        }
        return (int)Math.min(SCENE_CACHE_WEIGHT + 1L,weight);
    }
    private List<Scene> buildScenes(String aid,List<Sample> mature,List<SceneMemory.Entry> available) {
        List<Scene> result = new ArrayList<>();
        List<List<Sample>> groups = SceneFingerprint.groups(mature);
        Map<List<Sample>,SceneFingerprint.Prototype> prototypes = SceneFingerprint.summaries(groups);
        List<SceneMemory.Entry> saved = available.stream()
            .filter(entry -> !SceneFingerprint.refined(entry.witnesses(),prototypes)).collect(java.util.stream.Collectors.toList());
        for (var group : groups) {
            SceneFingerprint.Prototype p = prototypes.get(group); if (p == null) continue;
            if (saved.stream().anyMatch(e -> SceneFingerprint.richerRadioDomain(e.prototype(),p))) continue;
            SceneMemory.Entry stored = saved.stream().filter(e -> SceneFingerprint.anchoredBy(group,e.witnesses().get(0))
                    && SceneFingerprint.sameDomain(e.prototype(),p))
                .max(Comparator.<SceneMemory.Entry>comparingDouble(e -> SceneFingerprint.similarity(e.prototype().signals(),p.signals()))
                    .thenComparing(SceneMemory.Entry::id)).orElse(null);
            String id = stored == null ? UUID.nameUUIDFromBytes((aid+new TreeMap<>(p.signals()))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString() : stored.id();
            result.add(new Scene(id,p,List.copyOf(group)));
        }
        // Missing-only observations must not erase an independently established local
        // core. These capsules retain original witnesses; scoring still picks one scene
        // per card and independent() deduplicates any overlapping visit identities.
        for (SceneMemory.Entry entry : saved) if (result.stream().noneMatch(scene ->
                SceneFingerprint.sameDomain(scene.prototype(),entry.prototype())
                    || SceneFingerprint.richerRadioDomain(scene.prototype(),entry.prototype()))
                && saved.stream().noneMatch(other -> SceneFingerprint.richerRadioDomain(other.prototype(),entry.prototype())))
            result.add(new Scene(entry.id(),entry.prototype(),entry.witnesses()));
        for (Sample sample : mature) {
            EvidenceIdentity identity = sample.identity();
            if (!sample.settled() || !identity.hasExplicitTarget() || identity.contactId().isEmpty()
                    || !identity.hasIndependentIdentity() || identity.featureMeasurements().isEmpty()) continue;
            Map<String,Integer> measured = local(sample.signals());
            if (measured.keySet().stream().noneMatch(k -> k.startsWith("w:"))
                    || measured.keySet().stream().anyMatch(k -> identity.measurementFor(k).isEmpty())) continue;
            // Once this exact evidence belongs to a mature scene, use its measured distribution.
            // Singleton labels never duplicate that scene or suppress its calibration domain.
            if (result.stream().anyMatch(scene -> !scene.labelled() && scene.prototype().visits() >= 2
                    && scene.prototype().measurements() >= 2 && scene.witnesses().stream().anyMatch(witness ->
                        identity.sameContact(witness.identity()) && identity.sameMeasurement(witness.identity())))) continue;
            String id = "label:" + UUID.nameUUIDFromBytes((aid+"|"+identity.contactId()+"|"+identity.measurementId())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            result.add(new Scene(id,new SceneFingerprint.Prototype(measured,1),List.of(sample),true));
        }
        return List.copyOf(result);
    }
    private static boolean hasAlias(Map<String,Integer> frame,List<Sample> samples) {
        for (String key : frame.keySet()) if (key.startsWith("s:"))
            for (Sample row : samples) if (row.signals().containsKey(key)) return true;
        return false;
    }
    private static Decision hold(String aid,String reason,List<Rank> ranks) {
        return new Decision(aid,false,reason,ranks,Readiness.NONE);
    }
    public static double similarity(Map<String,Integer> a,Map<String,Integer> b) {
        if (hasLocalRadio(a) || hasLocalRadio(b)) return SceneFingerprint.similarity(a,b);
        return nonRadioSimilarity(a,b);
    }
    public static double rawSimilarity(Map<String,Integer> a,Map<String,Integer> b) {
        if (hasLocalRadio(a) || hasLocalRadio(b)) return SceneFingerprint.radioSimilarity(a,b);
        return nonRadioSimilarity(a,b);
    }
    private static double nonRadioSimilarity(Map<String,Integer> a,Map<String,Integer> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        Set<String> union = new HashSet<>(a.keySet()); union.addAll(b.keySet());
        double matched = 0,weight = 0;
        for (String key : union) {
            double w = key.startsWith("r:") ? 4 : key.startsWith("t:") ? 1 : key.startsWith("c:") ? .15 : 0;
            if (w == 0) continue; // SSID aliases cannot become a scene, a correction, or a route.
            weight += w;
            if (a.containsKey(key) && b.containsKey(key)) {
                double delta = a.get(key)-b.get(key); matched += w*Math.exp(-delta*delta/200d);
            }
        }
        return weight == 0 ? 0 : matched/weight;
    }
    /** Corrections are destructive: two distinct templates must not erase each other's historical labels. */
    public static double correctionSimilarity(Map<String,Integer> a, Map<String,Integer> b) {
        if (SceneFingerprint.distinctReaderTemplates(a, b)) return 0;
        return similarity(a, b);
    }
    public static Set<String> readerKeys(Map<String, Integer> values) {
        Set<String> keys = new HashSet<>(); for (String key : values.keySet()) if (key.startsWith("r:")) keys.add(key); return keys;
    }
    private static Map<String, Integer> local(Map<String, Integer> values) {
        return SceneFingerprint.radios(values);
    }
    private static boolean hasLocalRadio(Map<String,Integer> values) {
        for (String key : values.keySet()) if (key.startsWith("w:") || key.startsWith("b:")) return true;
        return false;
    }
    // Only cell IDs contribute here, all with weight one. Up to two shared
    // values sum exactly as before. Preserve union order for larger overlaps.
    private static double regionSimilarity(Map<String,Integer> region, Map<String,Integer> signals) {
        int count = 0, shared = 0;
        double matched = 0;
        for (var entry : signals.entrySet()) {
            if (!entry.getKey().startsWith("t:")) continue;
            count++;
            Integer value = region.get(entry.getKey());
            if (value == null) continue;
            if (++shared > 2) return nonRadioSimilarity(region,cells(signals));
            double delta = value-entry.getValue();
            matched += Math.exp(-delta*delta/200d);
        }
        return count == 0 ? -1 : matched/(region.size()+count-shared);
    }
    private static Map<String, Integer> cells(Map<String, Integer> values) {
        // Retain the existing map order for exact floating-point accumulation when cells exist.
        if (!hasCell(values)) return Map.of();
        Map<String, Integer> result = new HashMap<>(values); result.keySet().removeIf(k -> !k.startsWith("t:")); return result;
    }
    private static boolean hasCell(Map<String, Integer> values) {
        for (String key : values.keySet()) if (key.startsWith("t:")) return true;
        return false;
    }
}
