package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Evidence counting and bounded retention shared by every classifier path. */
public final class LearningMemory {
    private record Acquisition(String aid, String contact, String measurement) {}
    public static List<SmartEngine.Sample> independent(List<SmartEngine.Sample> input) {
        return independent(input, false);
    }
    /** Independent aggregate snapshots; per-radio statistics must additionally deduplicate measurementFor(key). */
    public static List<SmartEngine.Sample> independentMeasurements(List<SmartEngine.Sample> input) {
        return independent(input, true);
    }
    private static List<SmartEngine.Sample> independent(List<SmartEngine.Sample> input, boolean measurements) {
        if (input.isEmpty()) return new ArrayList<>();
        // Resolve labels for the same physical acquisition before counting visits.
        // A later label may carry a different visit/episode, never a new acquisition vote.
        Map<Acquisition,SmartEngine.Sample> acquisitions = new LinkedHashMap<>();
        for (var sample : input) if (sample.identity().supportsMatureSupport()) {
            EvidenceIdentity identity = sample.identity();
            acquisitions.merge(new Acquisition(sample.aid(), identity.contactId(), identity.measurementId()),
                sample, LearningMemory::preferred);
        }
        Map<String,SmartEngine.Sample> representatives = new LinkedHashMap<>();
        for (var sample : acquisitions.values()) {
            EvidenceIdentity identity = sample.identity();
            if (!identity.supportsMatureSupport()) continue;
            String key = measurements ? identity.measurementKey() : identity.visitKey();
            if (!key.isEmpty()) representatives.merge(sample.aid() + ":" + key, sample, LearningMemory::preferred);
        }
        List<SmartEngine.Sample> result = new ArrayList<>();
        Set<String> contacts = new HashSet<>();
        List<SmartEngine.Sample> current = new ArrayList<>(representatives.values());
        current.sort(Comparator.comparingInt(LearningMemory::quality).reversed()
            .thenComparingLong(SmartEngine.Sample::time));
        for (SmartEngine.Sample sample : current) {
            String contact = sample.identity().contactId();
            if (!measurements && !contact.isEmpty() && !contacts.add(sample.aid() + ":" + contact)) continue;
            result.add(sample);
        }
        result.sort(Comparator.comparingLong(SmartEngine.Sample::time));
        return result;
    }
    private static SmartEngine.Sample preferred(SmartEngine.Sample first, SmartEngine.Sample second) {
        if (first == second && (first.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE
                || first.identity().referenceId().isEmpty())) return first;
        SmartEngine.Sample best = quality(second) > quality(first) ? second : quality(second) < quality(first) ? first
            : second.signals().size() > first.signals().size() ? second : second.signals().size() < first.signals().size() ? first
            : second.time() < first.time() ? second : first;
        if (first.identity().sameContact(second.identity()) && first.identity().sameMeasurement(second.identity())) {
            // A late label for the same frozen measurement upgrades provenance, never its feature cutoff.
            SmartEngine.Sample frozen = first.time() <= second.time() ? first : second;
            EvidenceIdentity source = first.identity().qualityRank() > second.identity().qualityRank() ? first.identity() : second.identity();
            if (frozen.inferred() == (first.inferred() && second.inferred())
                    && frozen.directed() == (first.directed() || second.directed())
                    && frozen.settled() == (first.settled() || second.settled())
                    && frozen.lastSeen() == Math.max(first.lastSeen(),second.lastSeen())
                    && frozen.identity().origin() == source.origin()
                    && frozen.identity().referenceId().equals(source.origin() == EvidenceIdentity.Origin.READER_REFERENCE
                        ? source.referenceId() : "")) return frozen;
            return new SmartEngine.Sample(frozen.aid(), frozen.signals(), frozen.hour(), frozen.time(),
                first.inferred() && second.inferred(), first.directed() || second.directed(),
                first.settled() || second.settled(), frozen.identity().withSource(source),Math.max(first.lastSeen(),second.lastSeen()));
        }
        // A different measurement keeps its own timestamp; it is not backfilled into the earlier frame.
        return best;
    }
    public static boolean established(SmartEngine.Sample s) { return MemoryPolicy.established(s); }

    /** Evict redundant observations before the last representatives of a less frequent place. */
    public static SmartEngine.Sample victim(List<SmartEngine.Sample> input) {
        return victim(input, input.stream().mapToLong(SmartEngine.Sample::time).max().orElse(0));
    }
    public static SmartEngine.Sample victim(List<SmartEngine.Sample> input, long wall) {
        var expired = input.stream().filter(s -> !established(s) && MemoryPolicy.state(s, wall) == MemoryPolicy.State.EXPIRED)
            .min(Comparator.comparingInt(LearningMemory::quality).thenComparingLong(SmartEngine.Sample::time));
        if (expired.isPresent()) return expired.get();
        // Re-delivering one actual acquisition must not displace the only other
        // independent radio witness. Aggregate frame/visit IDs are not enough:
        // every retained radio value and its own acquisition identity must agree.
        var repeatedAcquisition = input.stream().filter(s -> !established(s) && input.stream().anyMatch(other ->
                other != s && !established(other) && s.aid().equals(other.aid())
                    && quality(s) == quality(other) && s.identity().origin() == other.identity().origin()
                    && s.identity().referenceId().equals(other.identity().referenceId())
                    && s.signals().equals(other.signals()) && sameRadioAcquisition(s,other)
                    && preservesIndependentRadios(input,s,other,wall)))
            .min(Comparator.comparingInt(LearningMemory::quality).thenComparingLong(SmartEngine.Sample::time));
        if (repeatedAcquisition.isPresent()) return repeatedAcquisition.get();
        var weak = input.stream().filter(s -> !established(s))
            .min(Comparator.comparingInt(LearningMemory::quality).thenComparingLong(SmartEngine.Sample::time));
        if (weak.isPresent()) return weak.get();
        // Several sources/scans from one visit must not displace another visit's last representative.
        for (var sample : input) if (!sample.identity().visitKey().isEmpty()) {
            var duplicate = input.stream().filter(other -> other != sample && other.aid().equals(sample.aid())
                && other.identity().visitKey().equals(sample.identity().visitKey())
                && SceneFingerprint.sameContext(other.signals(), sample.signals()))
                .min(Comparator.comparingInt(LearningMemory::quality).thenComparingLong(SmartEngine.Sample::time));
            if (duplicate.isPresent()) return quality(sample) < quality(duplicate.get()) ? sample : duplicate.get();
        }
        List<List<SmartEngine.Sample>> groups = new ArrayList<>();
        for (var s : input) {
            List<SmartEngine.Sample> group = groups.stream().filter(g -> g.get(0).aid().equals(s.aid())
                && SceneFingerprint.sameContext(g.get(0).signals(), s.signals())).findFirst().orElse(null);
            if (group == null) { group = new ArrayList<>(); groups.add(group); }
            group.add(s);
        }
        List<SmartEngine.Sample> redundant = groups.stream().filter(g -> g.size() > 2)
            .max(Comparator.comparingInt(List::size)).orElse(input);
        return redundant.stream().min(Comparator.comparingLong(SmartEngine.Sample::time)).orElseThrow();
    }
    public static void trim(List<SmartEngine.Sample> samples, long wall) {
        samples.removeIf(sample -> !MemoryPolicy.retain(sample, wall));
        for (String aid : samples.stream().map(SmartEngine.Sample::aid).distinct().collect(java.util.stream.Collectors.toList())) {
            List<SmartEngine.Sample> own = samples.stream().filter(s -> s.aid().equals(aid)).collect(java.util.stream.Collectors.toList());
            while (own.size() > 24) {
                samples.remove(victim(own, wall));
                own = samples.stream().filter(s -> s.aid().equals(aid)).collect(java.util.stream.Collectors.toList());
            }
        }
        while (samples.size() > 240) samples.remove(victim(samples, wall));
    }
    public static void trim(List<SmartEngine.Sample> samples) {
        trim(samples, samples.stream().mapToLong(SmartEngine.Sample::time).max().orElse(0));
    }
    private static int quality(SmartEngine.Sample sample) {
        return (!sample.inferred() ? 30 : sample.directed() ? 20 : sample.settled() ? 10 : 0) + sample.identity().qualityRank();
    }
    private static boolean sameRadioAcquisition(SmartEngine.Sample first,SmartEngine.Sample second) {
        Set<String> radios = SceneFingerprint.radios(first.signals()).keySet();
        return !radios.isEmpty() && radios.stream().allMatch(key -> !first.identity().measurementFor(key).isEmpty()
            && first.identity().measurementFor(key).equals(second.identity().measurementFor(key)));
    }
    /** A cached acquisition seen in another visit cannot replace its original
     * visit if that would collapse an existing independent radio pair. Values are
     * identical above; preserve the contact/visit/acquisition relation as well. */
    private static boolean preservesIndependentRadios(List<SmartEngine.Sample> input,SmartEngine.Sample removed,
                                                       SmartEngine.Sample replacement,long wall) {
        Set<String> radios = SceneFingerprint.radios(removed.signals()).keySet();
        for (SmartEngine.Sample peer : input) if (peer != removed && peer.aid().equals(removed.aid())
                && MemoryPolicy.usable(peer,wall)) {
            for (String key : radios) if (independentRadio(removed,peer,key)
                    && !independentRadio(replacement,peer,key)) return false;
        }
        return true;
    }
    private static boolean independentRadio(SmartEngine.Sample first,SmartEngine.Sample second,String key) {
        EvidenceIdentity a = first.identity(), b = second.identity();
        return first.signals().containsKey(key) && second.signals().containsKey(key)
            && !a.contactId().isEmpty() && !b.contactId().isEmpty() && !a.sameContact(b)
            && !a.visitId().isEmpty() && !b.visitId().isEmpty() && !a.visitId().equals(b.visitId())
            && !a.measurementFor(key).isEmpty() && !b.measurementFor(key).isEmpty()
            && !a.measurementFor(key).equals(b.measurementFor(key));
    }
    private LearningMemory() {}
}
