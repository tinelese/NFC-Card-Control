package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Bounded online ranking policy, never a source of card/scene admission or success labels. */
public final class SelectionCalibration {
    public static final int DIMENSIONS = 6, SNAPSHOT_VERSION = 3;
    public static final List<String> FEATURE_NAMES = List.of("radio", "reader", "cell", "geo", "sequence", "hour");
    public static final double MAX_ADJUSTMENT = 10, MAX_WEIGHT = .4, MAX_L1 = 1, TIE_EPSILON = 1e-6;
    /** Dedicated shadow/execution policy; the caller retains its original 65/15 scene admission. */
    public static final double CALIBRATED_MINIMUM_MARGIN = 3;
    public static final long MAX_MEASUREMENT_AGE_MS = 90000, MAX_FEEDBACK_DELAY_MS = 600000;
    public static final long MIN_VISIT_SPACING_MS = 10000, QUALITY_AGE_MS = 7L * 86400000, CONTEXT_IDLE_MS = QUALITY_AGE_MS;
    // Project rollout policy; not OEM thresholds, statistical significance, or a fixed-model accuracy claim.
    public static final int MIN_EVALUATIONS = 12, MIN_DISAGREEMENTS = 6, MIN_NET_WINS = 4;
    public static final int QUALITY_WINDOW = 32, MAX_FEEDBACK_PER_CONTEXT = 32, MAX_CONTEXTS = 32;
    public static final int MAX_PENDING = 64, MAX_IDENTITIES = 2048, MAX_CANDIDATES = 16;
    private static final int ALL_MASK = (1 << DIMENSIONS) - 1;
    private static final double RATE = .08, DECAY = .002, TEMPERATURE = 10;

    public enum FeedbackSource {
        MANUAL_CORRECTION, TRUSTED_NATIVE_TARGET, ACTIVATION, SERVICE_ACCEPTED, UNKNOWN_HCI, QUIET_COMPLETION, MODEL_PREDICTION;
        public boolean independentTarget() { return this == MANUAL_CORRECTION || this == TRUSTED_NATIVE_TARGET; }
    }
    public enum Mode { OBSERVING, ACTIVE }
    public enum ActionKind { HOLD, SELECT }
    public record Action(ActionKind kind, String target) {
        public Action { if (kind == null) throw new IllegalArgumentException("Missing action"); optionalId(target); if (kind == ActionKind.SELECT) requireId(target); }
        public static Action hold(String current) { return new Action(ActionKind.HOLD, current); }
        public static Action select(String target) { return new Action(ActionKind.SELECT, target); }
    }
    /** Exact score floor and vetoes frozen at the decision boundary. */
    public record ActionConstraints(double minimumScore, Set<String> vetoTargets) {
        public ActionConstraints {
            if (!Double.isFinite(minimumScore) || minimumScore < 0) throw new IllegalArgumentException("Invalid action score floor");
            vetoTargets = Set.copyOf(vetoTargets);
            if (vetoTargets.size() > MAX_CANDIDATES) throw new IllegalArgumentException("Too many action vetoes");
            for (String target : vetoTargets) requireId(target);
        }
        public static ActionConstraints defaults() { return new ActionConstraints(65, Set.of()); }
    }
    public record Features(double[] values, int knownMask) {
        public Features {
            if (values == null || values.length != DIMENSIONS || (knownMask & ~ALL_MASK) != 0) throw new IllegalArgumentException("Invalid features");
            values = values.clone();
            for (int i = 0; i < DIMENSIONS; i++) {
                if ((knownMask & (1 << i)) == 0) values[i] = 0;
                else if (!Double.isFinite(values[i]) || values[i] < 0 || values[i] > 1) throw new IllegalArgumentException("Known feature outside [0,1]");
            }
        }
        @Override public double[] values() { return values.clone(); }
    }
    /** executable is independent scene/protocol qualification, not the final score margin. */
    public record Candidate(String id, Features features, double baseScore, boolean executable) {
        public Candidate {
            requireId(id);
            if (features == null || !Double.isFinite(baseScore) || Math.abs(baseScore) > 10000) throw new IllegalArgumentException("Invalid candidate");
        }
    }
    /** predictedTarget is the target actually held/selected by the baseline action, not its numeric argmax. */
    public record FrozenExample(String id, String context, String visitId, String measurementId, String predictedTarget,
                                Action baselineAction, double minimumMargin, long predictionWall, long measurementWall,
                                boolean evidenceQualified, List<Candidate> candidates, ActionConstraints actionConstraints) {
        public FrozenExample(String id, String context, String visitId, String measurementId, String predictedTarget,
                             Action baselineAction, double minimumMargin, long predictionWall, long measurementWall,
                             boolean evidenceQualified, List<Candidate> candidates) {
            this(id, context, visitId, measurementId, predictedTarget, baselineAction, minimumMargin, predictionWall,
                measurementWall, evidenceQualified, candidates, ActionConstraints.defaults());
        }
        public FrozenExample {
            requireId(id); requireId(context); requireId(visitId); requireId(measurementId); optionalId(predictedTarget);
            if (actionConstraints == null || baselineAction == null || !predictedTarget.equals(baselineAction.target())
                    || !Double.isFinite(minimumMargin) || minimumMargin <= TIE_EPSILON || minimumMargin > 1000)
                throw new IllegalArgumentException("Action and predicted target must agree");
            candidates = List.copyOf(candidates); validateCandidates(candidates);
            if (baselineAction.kind() == ActionKind.SELECT && candidate(candidates, predictedTarget) == null)
                throw new IllegalArgumentException("Selected target not admitted");
        }
    }
    public record PendingSnapshot(FrozenExample example, String baselineRankTarget, String shadowRankTarget,
                                  Action baselineAction, Action shadowAction, List<Double> shadowScores,
                                  int commonMask, long revision, long qualityEpoch, double shadowMinimumMargin) {
        public PendingSnapshot { shadowScores = List.copyOf(shadowScores); }
    }
    /** Original frozen features remain available until this bounded ledger evicts the feedback. */
    public record StrongFeedback(String feedbackId, PendingSnapshot prediction, String target, FeedbackSource source, long feedbackWall) {}
    public record ContextSnapshot(String context, List<Double> weights, List<StrongFeedback> feedbacks, long lastPredictionWall,
                                  long lastFeedbackWall, long lastUsedWall, long acceptedFeedback, long revision, long qualityEpoch) {
        public ContextSnapshot { weights = List.copyOf(weights); feedbacks = List.copyOf(feedbacks); }
    }
    public record Snapshot(int version, List<ContextSnapshot> contexts, List<PendingSnapshot> pending,
                           List<String> consumedVisits, List<String> consumedMeasurements, List<String> spentFeedbackIds,
                           long lastFeedbackWall) {
        public Snapshot {
            contexts = List.copyOf(contexts); pending = List.copyOf(pending); consumedVisits = List.copyOf(consumedVisits);
            consumedMeasurements = List.copyOf(consumedMeasurements); spentFeedbackIds = List.copyOf(spentFeedbackIds);
        }
    }
    public record FeedbackResult(boolean accepted, boolean updated, Mode mode, String reason) {}
    /** Compare frozen action outcomes, including a known HOLD at a tied numeric rank. */
    public record Status(Mode mode, int evaluations, int disagreements, int wins, int harms, int abstentions,
                         int baselineHolds, int shadowHolds, long acceptedFeedback, long revision, int commonMask, String reason) {}
    private record Rank(String target, double margin) {}
    private record Located(String context, Model model, int index) {}
    private static final class Model {
        final double[] weights = new double[DIMENSIONS];
        final List<StrongFeedback> feedbacks = new ArrayList<>();
        long lastPredictionWall, lastFeedbackWall, lastUsedWall, acceptedFeedback, revision, qualityEpoch;
    }
    private final Map<String, Model> models = new LinkedHashMap<>();
    private final Map<String, PendingSnapshot> pending = new LinkedHashMap<>();
    private final LinkedHashSet<String> consumedVisits = new LinkedHashSet<>(), consumedMeasurements = new LinkedHashSet<>(), spentFeedbackIds = new LinkedHashSet<>();
    private long lastFeedbackWall;

    public synchronized void clear() {
        models.clear(); pending.clear(); consumedVisits.clear(); consumedMeasurements.clear(); spentFeedbackIds.clear(); lastFeedbackWall = 0;
    }

    public synchronized boolean offer(FrozenExample e) {
        if (e == null || !unresolved(e) || !validTimes(e) || e.predictionWall() < lastFeedbackWall
                || pending.containsKey(e.id()) || spentFeedbackIds.contains(e.id()) || retainedId(e.id()) || seen(e.visitId(), e.measurementId())) return false;
        pending.values().removeIf(p -> e.predictionWall() >= p.example().predictionWall()
            && e.predictionWall() - p.example().predictionWall() > MAX_FEEDBACK_DELAY_MS);
        if (pending.size() >= MAX_PENDING || pending.values().stream().anyMatch(p -> p.example().visitId().equals(e.visitId())
                || p.example().measurementId().equals(e.measurementId()))) return false;
        Model model = models.get(e.context());
        if (model == null) {
            if (models.size() >= MAX_CONTEXTS && !evictIdle(e.predictionWall())) return false;
            model = new Model(); models.put(e.context(), model);
        }
        if (model.lastPredictionWall > 0 && e.predictionWall() - model.lastPredictionWall < MIN_VISIT_SPACING_MS) return false;
        int mask = commonMask(e.candidates()); List<Double> scores = scores(model.weights, e.candidates(), mask);
        Rank base = rank(e.candidates(), null), shadow = rank(e.candidates(), scores);
        pending.put(e.id(), new PendingSnapshot(e, base.target(), shadow.target(), e.baselineAction(),
            action(shadow, e, scores, CALIBRATED_MINIMUM_MARGIN), scores, mask, model.revision, model.qualityEpoch,
            CALIBRATED_MINIMUM_MARGIN));
        model.lastUsedWall = Math.max(model.lastUsedWall, e.predictionWall());
        return true;
    }
    /** Default feedback ID equals the example ID. Explicit IDs support later replacement/auditing. */
    public synchronized FeedbackResult feedback(String id, String target, FeedbackSource source, long wall, String visitId) {
        return feedback(id, id, target, source, wall, visitId);
    }
    public synchronized FeedbackResult feedback(String id, String feedbackId, String target, FeedbackSource source, long wall, String visitId) {
        PendingSnapshot p = pending.get(id);
        if (p == null) return rejected("No frozen prediction");
        FrozenExample e = p.example(); Model model = models.get(e.context());
        if (!validId(feedbackId) || spentFeedbackIds.contains(feedbackId) || conflictsWithExample(feedbackId, id)) return rejected("Duplicate feedback identity");
        if (source == null || !source.independentTarget()) return rejected("Source is not independent target evidence");
        if (!e.visitId().equals(visitId) || seen(visitId, e.measurementId()) || candidate(e.candidates(), target) == null)
            return rejected("Visit, measurement, or admitted target mismatch");
        if (wall < lastFeedbackWall || wall < e.predictionWall() || wall - e.predictionWall() > MAX_FEEDBACK_DELAY_MS
                || model.lastPredictionWall > 0 && e.predictionWall() - model.lastPredictionWall < MIN_VISIT_SPACING_MS
                || p.qualityEpoch() != model.qualityEpoch || model.revision == Long.MAX_VALUE || model.acceptedFeedback == Long.MAX_VALUE)
            return rejected("Late, out-of-order, or invalidated feedback");
        StrongFeedback feedback = new StrongFeedback(feedbackId, p, target, source, wall);
        model.feedbacks.add(feedback);
        while (model.feedbacks.size() > MAX_FEEDBACK_PER_CONTEXT) model.feedbacks.remove(0);
        double[] old = model.weights.clone(); replay(model);
        model.lastPredictionWall = e.predictionWall(); model.lastFeedbackWall = wall; model.lastUsedWall = Math.max(model.lastUsedWall, wall);
        model.acceptedFeedback++; model.revision++; lastFeedbackWall = wall;
        remember(consumedVisits, visitId); remember(consumedMeasurements, e.measurementId()); remember(spentFeedbackIds, feedbackId); remember(spentFeedbackIds, id);
        pending.remove(id);
        return new FeedbackResult(true, !Arrays.equals(old, model.weights), status(e.context(), p.commonMask(), wall).mode(),
            "Independent target retained; frozen action evaluated before learning");
    }

    /** Revocation removes the gradient, not merely its quality counters. Bounded-history misses return false. */
    public synchronized boolean revoke(String feedbackOrExampleId, long wall) {
        Located found = locate(feedbackOrExampleId);
        if (found == null || !editable(found.model(), wall)) return false;
        StrongFeedback removed = found.model().feedbacks.remove(found.index());
        remember(consumedVisits, removed.prediction().example().visitId()); remember(consumedMeasurements, removed.prediction().example().measurementId());
        remember(spentFeedbackIds, removed.feedbackId()); remember(spentFeedbackIds, removed.prediction().example().id());
        invalidateAndReplay(found.context(), found.model(), wall); return true;
    }
    public synchronized FeedbackResult replaceFeedback(String feedbackOrExampleId, String replacementId, String target,
                                                       FeedbackSource source, long wall, String visitId) {
        Located found = locate(feedbackOrExampleId);
        if (found == null || !editable(found.model(), wall) || !validId(replacementId) || spentFeedbackIds.contains(replacementId)
                || source == null || !source.independentTarget()) return rejected("Replacement identity, source, or clock rejected");
        StrongFeedback original = found.model().feedbacks.get(found.index());
        FrozenExample e = original.prediction().example();
        if (!e.visitId().equals(visitId) || candidate(e.candidates(), target) == null || conflictsWithExample(replacementId, e.id()))
            return rejected("Replacement must refer to the same frozen visit and admitted target");
        found.model().feedbacks.set(found.index(), new StrongFeedback(replacementId, original.prediction(), target, source, wall));
        remember(spentFeedbackIds, replacementId); invalidateAndReplay(found.context(), found.model(), wall);
        return new FeedbackResult(true, true, Mode.OBSERVING, "Target replaced and weights replayed; fresh quality evidence required");
    }
    private void invalidateAndReplay(String context, Model model, long wall) {
        model.qualityEpoch++; model.revision++; model.lastFeedbackWall = wall; model.lastUsedWall = Math.max(model.lastUsedWall, wall);
        lastFeedbackWall = wall; pending.values().removeIf(p -> p.example().context().equals(context)); replay(model);
    }
    private boolean editable(Model model, long wall) {
        return wall >= lastFeedbackWall && wall >= model.lastFeedbackWall && model.revision < Long.MAX_VALUE && model.qualityEpoch < Long.MAX_VALUE;
    }
    private Located locate(String id) {
        Located found = null;
        for (var entry : models.entrySet()) for (int i = 0; i < entry.getValue().feedbacks.size(); i++) {
            StrongFeedback f = entry.getValue().feedbacks.get(i);
            if (f.feedbackId().equals(id) || f.prediction().example().id().equals(id)) {
                if (found != null) return null; // ambiguous aliases must not revoke the wrong feedback
                found = new Located(entry.getKey(), entry.getValue(), i);
            }
        }
        return found;
    }

    /** Batch comparison projects every admitted candidate into the same observed domain. */
    public synchronized Map<String, Double> adjust(String context, List<Candidate> candidates, long wall) {
        return adjust(context, candidates, wall, 15);
    }
    public synchronized Map<String, Double> adjust(String context, List<Candidate> candidates, long wall, double minimumMargin) {
        if (candidates == null || candidates.isEmpty()) return Map.of();
        if (candidates.size() == 1) return Map.of(candidates.get(0).id(), 0d);
        validateCandidates(candidates); int mask = commonMask(candidates); Model model = models.get(context);
        Map<String, Double> result = new LinkedHashMap<>();
        Rank base = rank(candidates, null);
        boolean active = model != null && mask != 0 && Double.isFinite(minimumMargin) && minimumMargin > TIE_EPSILON
            && base.margin() < minimumMargin && status(context, mask, wall).mode() == Mode.ACTIVE;
        if (model != null && wall >= lastFeedbackWall) model.lastUsedWall = Math.max(model.lastUsedWall, wall);
        // Final admission, minimum margin, manual priority and RF execution remain with the caller.
        for (Candidate c : candidates) result.put(c.id(), active && c.executable() ? raw(model.weights, c.features(), mask) : 0d);
        return Collections.unmodifiableMap(result);
    }
    public static int commonMask(List<Candidate> candidates) {
        if (candidates == null || candidates.size() < 2) return 0;
        int mask = ALL_MASK, admitted = 0;
        for (Candidate c : candidates) if (c.executable()) { mask &= c.features().knownMask(); admitted++; }
        return admitted >= 2 ? mask : 0;
    }
    public synchronized Status status(String context, long wall) {
        Model model = models.get(context);
        int mask = model == null || model.feedbacks.isEmpty() ? 0 : model.feedbacks.get(model.feedbacks.size() - 1).prediction().commonMask();
        return status(context, mask, wall);
    }
    public synchronized Status status(String context, int mask, long wall) {
        Model model = models.get(context);
        if (model == null) return new Status(Mode.OBSERVING, 0, 0, 0, 0, 0, 0, 0, 0, 0, mask, "No independent target feedback");
        int evaluated = 0, disagreed = 0, wins = 0, harms = 0, abstained = 0, holds = 0, shadowHolds = 0, inspected = 0;
        for (int i = model.feedbacks.size() - 1; i >= 0 && inspected < QUALITY_WINDOW; i--) {
            StrongFeedback f = model.feedbacks.get(i); PendingSnapshot p = f.prediction();
            if (p.qualityEpoch() != model.qualityEpoch || p.commonMask() != mask || wall < f.feedbackWall() || wall - f.feedbackWall() > QUALITY_AGE_MS) continue;
            inspected++; if (p.baselineAction().kind() == ActionKind.HOLD) holds++;
            if (p.shadowAction().kind() == ActionKind.HOLD) shadowHolds++;
            if (!currentActionPolicy(p)) { abstained++; continue; }
            evaluated++;
            // HOLD(current) is a real outcome. Selecting that same target is no improvement.
            if (!p.baselineAction().target().equals(p.shadowAction().target())) {
                disagreed++; if (p.shadowAction().target().equals(f.target())) wins++;
                if (p.baselineAction().target().equals(f.target())) harms++;
            }
        }
        boolean current = mask != 0 && wall >= model.lastFeedbackWall && wall >= lastFeedbackWall && wall - model.lastFeedbackWall <= QUALITY_AGE_MS;
        boolean active = current && evaluated >= MIN_EVALUATIONS && disagreed >= MIN_DISAGREEMENTS && wins - harms >= MIN_NET_WINS && harms == 0;
        return new Status(active ? Mode.ACTIVE : Mode.OBSERVING, evaluated, disagreed, wins, harms, abstained, holds, shadowHolds,
            model.acceptedFeedback, model.revision, mask, !current ? "Domain, time, or quality evidence unavailable"
                : harms > 0 ? "Recent shadow action harmed a known held target" : active ? "Common-domain prospective action gates passed" : "Observing frozen actions under the calibrated margin");
    }

    private static boolean currentActionPolicy(PendingSnapshot p) {
        return p.shadowMinimumMargin() == CALIBRATED_MINIMUM_MARGIN && p.shadowMinimumMargin() < p.example().minimumMargin();
    }

    private boolean evictIdle(long wall) {
        String victim = null; long oldest = Long.MAX_VALUE;
        for (var entry : models.entrySet()) {
            long used = entry.getValue().lastUsedWall;
            if (wall < used || wall - used < CONTEXT_IDLE_MS || pending.values().stream().anyMatch(p -> p.example().context().equals(entry.getKey()))) continue;
            if (used < oldest) { oldest = used; victim = entry.getKey(); }
        }
        if (victim == null) return false;
        models.remove(victim); return true;
    }
    private static boolean unresolved(FrozenExample e) {
        return e.evidenceQualified() && e.baselineAction().kind() == ActionKind.HOLD && commonMask(e.candidates()) != 0
            && rank(e.candidates(), null).margin() < e.minimumMargin();
    }
    private static Action action(Rank rank, FrozenExample e, List<Double> shadowScores, double minimumMargin) {
        ActionConstraints constraints = e.actionConstraints();
        if (!rank.target().isEmpty() && rank.margin() >= minimumMargin
                && !constraints.vetoTargets().contains(rank.target())) {
            for (int i = 0; i < e.candidates().size(); i++) if (e.candidates().get(i).id().equals(rank.target())
                    && shadowScores.get(i) >= constraints.minimumScore()) return Action.select(rank.target());
        }
        return Action.hold(e.predictedTarget());
    }
    private static Rank rank(List<Candidate> candidates, List<Double> scores) {
        double best = -Double.MAX_VALUE, second = -Double.MAX_VALUE; String winner = ""; int count = 0;
        for (int i = 0; i < candidates.size(); i++) if (candidates.get(i).executable()) {
            double score = scores == null ? candidates.get(i).baseScore() : scores.get(i); count++;
            if (score > best) { second = best; best = score; winner = candidates.get(i).id(); }
            else second = Math.max(second, score);
        }
        if (count < 2) return new Rank("", 0);
        double margin = best - second;
        return new Rank(margin <= TIE_EPSILON ? "" : winner, margin <= TIE_EPSILON ? 0 : margin);
    }
    private static List<Double> scores(double[] weights, List<Candidate> candidates, int mask) {
        List<Double> scores = new ArrayList<>();
        for (Candidate c : candidates) scores.add(c.baseScore() + (c.executable() ? raw(weights, c.features(), mask) : 0));
        return scores;
    }
    private static double raw(double[] weights, Features features, int mask) {
        double score = 0;
        for (int i = 0; i < DIMENSIONS; i++) if ((mask & (1 << i)) != 0) score += weights[i] * features.values[i];
        return Math.max(-MAX_ADJUSTMENT, Math.min(MAX_ADJUSTMENT, 10 * score));
    }
    /** Replaying retained, original features removes all influence of evicted/revoked gradients. */
    private static void replay(Model model) {
        Arrays.fill(model.weights, 0);
        for (StrongFeedback f : model.feedbacks) learn(model.weights, f);
    }
    private static void learn(double[] weights, StrongFeedback f) {
        PendingSnapshot p = f.prediction(); List<Candidate> candidates = p.example().candidates();
        Candidate target = candidate(candidates, f.target()); List<Double> current = scores(weights, candidates, p.commonMask());
        double top = -Double.MAX_VALUE; List<Candidate> rivals = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            Candidate c = candidates.get(i); if (!c.executable() || c.id().equals(f.target())) continue;
            top = Math.max(top, current.get(i));
        }
        for (int i = 0; i < candidates.size(); i++) if (candidates.get(i).executable() && !candidates.get(i).id().equals(f.target())
            && top - current.get(i) <= TIE_EPSILON) rivals.add(candidates.get(i));
        if (rivals.isEmpty()) return;
        double[] delta = new double[DIMENSIONS]; double norm = 0;
        for (int i = 0; i < DIMENSIONS; i++) if ((p.commonMask() & (1 << i)) != 0) {
            double average = 0; for (Candidate rival : rivals) average += rival.features().values[i] / rivals.size();
            delta[i] = target.features().values[i] - average; norm += delta[i] * delta[i];
        }
        if (norm < 1e-12) return;
        double targetScore = target.baseScore() + raw(weights, target.features(), p.commonMask());
        double gradient = 1 / (1 + Math.exp(Math.max(-30, Math.min(30, (targetScore - top) / TEMPERATURE))));
        for (int i = 0; i < DIMENSIONS; i++) if ((p.commonMask() & (1 << i)) != 0)
            weights[i] = Math.max(-MAX_WEIGHT, Math.min(MAX_WEIGHT, weights[i] * (1 - DECAY) + RATE * gradient * delta[i] / Math.max(1, Math.sqrt(norm))));
        double norm1 = 0; for (double value : weights) norm1 += Math.abs(value);
        if (norm1 > MAX_L1) for (int i = 0; i < DIMENSIONS; i++) weights[i] /= norm1;
    }
    private static Candidate candidate(List<Candidate> candidates, String id) {
        for (Candidate c : candidates) if (c.executable() && c.id().equals(id)) return c; return null;
    }
    private static void validateCandidates(List<Candidate> candidates) {
        if (candidates == null || candidates.size() < 2 || candidates.size() > MAX_CANDIDATES) throw new IllegalArgumentException("Expected 2..16 candidates");
        Set<String> ids = new HashSet<>(); for (Candidate c : candidates) if (c == null || !ids.add(c.id())) throw new IllegalArgumentException("Duplicate candidate");
    }
    private static boolean validTimes(FrozenExample e) { return e.measurementWall() > 0 && e.predictionWall() >= e.measurementWall() && e.predictionWall() - e.measurementWall() <= MAX_MEASUREMENT_AGE_MS; }
    private boolean seen(String visit, String measurement) {
        if (consumedVisits.contains(visit) || consumedMeasurements.contains(measurement)) return true;
        for (Model m : models.values()) for (StrongFeedback f : m.feedbacks) {
            FrozenExample e = f.prediction().example(); if (e.visitId().equals(visit) || e.measurementId().equals(measurement)) return true;
        }
        return false;
    }
    private boolean conflictsWithExample(String feedbackId, String ownExample) {
        for (PendingSnapshot p : pending.values()) if (!p.example().id().equals(ownExample) && p.example().id().equals(feedbackId)) return true;
        for (Model m : models.values()) for (StrongFeedback f : m.feedbacks)
            if (f.feedbackId().equals(feedbackId) || !f.prediction().example().id().equals(ownExample) && f.prediction().example().id().equals(feedbackId)) return true;
        return false;
    }
    private boolean retainedId(String id) {
        for (Model m : models.values()) for (StrongFeedback f : m.feedbacks)
            if (f.feedbackId().equals(id) || f.prediction().example().id().equals(id)) return true;
        return false;
    }
    private static void remember(LinkedHashSet<String> ids, String id) { ids.add(id); while (ids.size() > MAX_IDENTITIES) ids.remove(ids.iterator().next()); }
    private static boolean validId(String id) { return id != null && !id.isBlank() && id.length() <= 256; }
    private static void requireId(String id) { if (!validId(id)) throw new IllegalArgumentException("Invalid evidence ID"); }
    private static void optionalId(String id) { if (id == null || !id.isEmpty() && !validId(id)) throw new IllegalArgumentException("Invalid optional ID"); }
    private static FeedbackResult rejected(String reason) { return new FeedbackResult(false, false, Mode.OBSERVING, reason); }

    public synchronized Snapshot snapshot() {
        List<ContextSnapshot> contexts = new ArrayList<>();
        models.forEach((context, m) -> {
            List<Double> weights = new ArrayList<>(); for (double value : m.weights) weights.add(value);
            contexts.add(new ContextSnapshot(context, weights, m.feedbacks, m.lastPredictionWall, m.lastFeedbackWall, m.lastUsedWall,
                m.acceptedFeedback, m.revision, m.qualityEpoch));
        });
        return new Snapshot(SNAPSHOT_VERSION, contexts, new ArrayList<>(pending.values()), new ArrayList<>(consumedVisits),
            new ArrayList<>(consumedMeasurements), new ArrayList<>(spentFeedbackIds), lastFeedbackWall);
    }
    public synchronized boolean restore(Snapshot snapshot) {
        try {
            SelectionCalibration copy = decode(snapshot);
            models.clear(); models.putAll(copy.models); pending.clear(); pending.putAll(copy.pending);
            consumedVisits.clear(); consumedVisits.addAll(copy.consumedVisits); consumedMeasurements.clear(); consumedMeasurements.addAll(copy.consumedMeasurements);
            spentFeedbackIds.clear(); spentFeedbackIds.addAll(copy.spentFeedbackIds); lastFeedbackWall = copy.lastFeedbackWall; return true;
        } catch (IllegalArgumentException | NullPointerException exception) { return false; }
    }
    private static SelectionCalibration decode(Snapshot snapshot) {
        if (snapshot == null || snapshot.version() != SNAPSHOT_VERSION || snapshot.lastFeedbackWall() < 0
                || snapshot.contexts().size() > MAX_CONTEXTS || snapshot.pending().size() > MAX_PENDING) throw new IllegalArgumentException("Snapshot shape");
        SelectionCalibration copy = new SelectionCalibration(); copy.lastFeedbackWall = snapshot.lastFeedbackWall();
        restoreIds(snapshot.consumedVisits(), copy.consumedVisits); restoreIds(snapshot.consumedMeasurements(), copy.consumedMeasurements);
        restoreIds(snapshot.spentFeedbackIds(), copy.spentFeedbackIds);
        Set<String> visits = new HashSet<>(), measurements = new HashSet<>(), examples = new HashSet<>(), feedbackIds = new HashSet<>();
        for (ContextSnapshot stored : snapshot.contexts()) {
            requireId(stored.context());
            if (copy.models.containsKey(stored.context()) || stored.weights().size() != DIMENSIONS || stored.feedbacks().size() > MAX_FEEDBACK_PER_CONTEXT
                    || stored.acceptedFeedback() < stored.feedbacks().size() || stored.acceptedFeedback() < 0 || stored.revision() < stored.acceptedFeedback()
                    || stored.qualityEpoch() < 0 || stored.qualityEpoch() > stored.revision() || stored.lastPredictionWall() < 0
                    || stored.lastFeedbackWall() < stored.lastPredictionWall() || stored.lastFeedbackWall() > copy.lastFeedbackWall
                    || stored.lastUsedWall() < stored.lastFeedbackWall()) throw new IllegalArgumentException("Context history");
            Model m = new Model(); m.lastPredictionWall = stored.lastPredictionWall(); m.lastFeedbackWall = stored.lastFeedbackWall();
            m.lastUsedWall = stored.lastUsedWall(); m.acceptedFeedback = stored.acceptedFeedback(); m.revision = stored.revision(); m.qualityEpoch = stored.qualityEpoch();
            long previousPrediction = 0;
            for (StrongFeedback f : stored.feedbacks()) {
                requireId(f.feedbackId()); requireId(f.target()); PendingSnapshot p = f.prediction(); FrozenExample e = p.example(); validateFrozen(p, m, stored.context());
                if (f.source() == null || !f.source().independentTarget() || candidate(e.candidates(), f.target()) == null
                        || f.feedbackWall() < e.predictionWall() || f.feedbackWall() > m.lastFeedbackWall || e.predictionWall() > m.lastPredictionWall
                        || previousPrediction > 0 && e.predictionWall() - previousPrediction < MIN_VISIT_SPACING_MS
                        || !visits.add(e.visitId()) || !measurements.add(e.measurementId()) || !examples.add(e.id()) || !feedbackIds.add(f.feedbackId()))
                    throw new IllegalArgumentException("Strong feedback history");
                previousPrediction = e.predictionWall(); m.feedbacks.add(f);
            }
            replay(m);
            for (int i = 0; i < DIMENSIONS; i++) {
                double recorded = stored.weights().get(i);
                if (!Double.isFinite(recorded) || Math.abs(recorded - m.weights[i]) > 1e-10) throw new IllegalArgumentException("Weights must replay from retained evidence");
            }
            copy.models.put(stored.context(), m);
        }
        for (PendingSnapshot p : snapshot.pending()) {
            FrozenExample e = p.example(); Model m = copy.models.get(e.context());
            if (m == null) throw new IllegalArgumentException("Missing context"); validateFrozen(p, m, e.context());
            if (p.qualityEpoch() != m.qualityEpoch || copy.seen(e.visitId(), e.measurementId()) || copy.spentFeedbackIds.contains(e.id())
                    || !examples.add(e.id()) || !visits.add(e.visitId()) || !measurements.add(e.measurementId())) throw new IllegalArgumentException("Duplicate pending identity");
            copy.pending.put(e.id(), p);
        }
        for (Model m : copy.models.values()) for (StrongFeedback f : m.feedbacks)
            if (examples.contains(f.feedbackId()) && !f.prediction().example().id().equals(f.feedbackId()))
                throw new IllegalArgumentException("Ambiguous feedback/example identity");
        return copy;
    }
    private static void restoreIds(List<String> values, LinkedHashSet<String> target) {
        if (values.size() > MAX_IDENTITIES) throw new IllegalArgumentException("Identity capacity");
        for (String id : values) { requireId(id); if (!target.add(id)) throw new IllegalArgumentException("Duplicate identity"); }
    }
    private static void validateFrozen(PendingSnapshot p, Model m, String context) {
        FrozenExample e = p.example();
        if (!e.context().equals(context) || !unresolved(e) || !validTimes(e) || p.commonMask() != commonMask(e.candidates())
                || p.revision() < 0 || p.revision() > m.revision || p.qualityEpoch() < 0 || p.qualityEpoch() > m.qualityEpoch
                || !Double.isFinite(p.shadowMinimumMargin())
                || p.shadowMinimumMargin() != CALIBRATED_MINIMUM_MARGIN
                || p.shadowScores().size() != e.candidates().size() || !p.baselineAction().equals(e.baselineAction())) throw new IllegalArgumentException("Frozen contract");
        for (int i = 0; i < e.candidates().size(); i++) {
            double score = p.shadowScores().get(i); Candidate c = e.candidates().get(i);
            if (!Double.isFinite(score) || Math.abs(score - c.baseScore()) > (c.executable() ? MAX_ADJUSTMENT + 1e-9 : 0)) throw new IllegalArgumentException("Frozen score");
        }
        Rank base = rank(e.candidates(), null), shadow = rank(e.candidates(), p.shadowScores());
        if (!base.target().equals(p.baselineRankTarget()) || !shadow.target().equals(p.shadowRankTarget())
                || !action(shadow, e, p.shadowScores(), p.shadowMinimumMargin()).equals(p.shadowAction()))
            throw new IllegalArgumentException("Frozen rank/action mismatch");
    }
}
