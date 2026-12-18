package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Bounded mature scene capsules, independent of the rolling raw-observation budget. */
public final class SceneMemory {
    public static final int VERSION = 1, PER_CARD = 16, MAX_SCENES = 96, MAX_WITNESSES = 4, MAX_SIGNALS = 64;
    // Entries retain these immutable witness lists. Weak keys cannot pin discarded
    // scenes or an old module generation; values do not refer back to the witnesses.
    private static final Map<List<SmartEngine.Sample>,SceneFingerprint.Prototype> PROTOTYPES = new WeakHashMap<>();
    public record Entry(String id, String aid, List<SmartEngine.Sample> witnesses) {
        public Entry { witnesses = List.copyOf(witnesses); }
        public long lastWall() {
            if (witnesses.isEmpty()) return 0;
            long latest = witnesses.get(0).time();
            for (int i = 1; i < witnesses.size(); i++) latest = Math.max(latest,witnesses.get(i).time());
            return latest;
        }
        public SceneFingerprint.Prototype prototype() {
            synchronized (PROTOTYPES) { return PROTOTYPES.computeIfAbsent(witnesses, SceneFingerprint::summarize); }
        }
    }
    public record Snapshot(int version, List<Entry> entries, long evictions) {
        public Snapshot { entries = List.copyOf(entries); }
    }
    private final List<Entry> entries = new ArrayList<>();
    private final ModelRevision revision;
    private long evictions;
    public SceneMemory() { this(new ModelRevision()); }
    SceneMemory(ModelRevision revision) { this.revision = revision; }

    public synchronized Snapshot snapshot() { return new Snapshot(VERSION,entries,evictions); }
    public synchronized List<Entry> entries(String aid, long wall) {
        return entries(aid,wall,sample -> true);
    }
    /** Eligibility projections never rewrite stored witnesses or manufacture support. */
    synchronized List<Entry> entries(String aid, long wall,java.util.function.Predicate<SmartEngine.Sample> eligible) {
        List<Entry> current = new ArrayList<>();
        for (Entry entry : entries) if (entry.aid().equals(aid)) {
            List<SmartEngine.Sample> witnesses = entry.witnesses(), usable = null;
            for (int i = 0; i < witnesses.size(); i++) {
                SmartEngine.Sample sample = witnesses.get(i);
                if (eligible.test(sample) && MemoryPolicy.usable(sample,wall)) {
                    if (usable != null) usable.add(sample);
                } else if (usable == null) {
                    // The usual path keeps every immutable witness. Allocate a
                    // projection only after the first actual eligibility loss.
                    usable = new ArrayList<>(witnesses.subList(0,i));
                }
            }
            // A future-dated witness is withheld without hiding the older independent evidence.
            Entry candidate = usable == null ? entry : projected(entry,usable);
            if (mature(candidate.prototype())) current.add(candidate);
        }
        return List.copyOf(current);
    }
    public synchronized void clear() { try (var ignored = revision.write()) { entries.clear(); evictions = 0; } }
    public synchronized void removeAid(String aid) { try (var ignored = revision.write()) { entries.removeIf(e -> e.aid().equals(aid)); } }

    /** Restore fails atomically. Counters are recomputed from evidence, never trusted as extra visits. */
    public synchronized boolean restore(Snapshot snapshot) {
        try (var ignored = revision.write()) {
            if (snapshot == null || snapshot.version() != VERSION || snapshot.entries().size() > MAX_SCENES
                    || snapshot.evictions() < 0) return false;
            Set<String> ids = new HashSet<>(); Map<String,Integer> perCard = new HashMap<>();
            for (Entry entry : snapshot.entries()) {
                if (entry == null || entry.id() == null || entry.id().isEmpty() || entry.id().length() > 128
                        || entry.aid() == null || entry.aid().isEmpty() || entry.aid().length() > 256
                        || !ids.add(entry.id()) || perCard.merge(entry.aid(),1,Integer::sum) > PER_CARD
                        || !valid(entry)) return false;
            }
            entries.clear(); entries.addAll(snapshot.entries()); evictions = snapshot.evictions(); return true;
        }
    }

    /** Call before raw trimming and once after loading the current model. No predictions are accepted. */
    public synchronized void absorb(List<SmartEngine.Sample> samples) {
        try (var ignored = revision.write()) {
            List<SmartEngine.Sample> mature = samples.stream().filter(LearningMemory::established)
                .filter(s -> MemoryPolicy.validSignals(s.signals()) && s.time() >= 0)
                .map(SceneMemory::bounded).collect(java.util.stream.Collectors.toList());
            Set<String> aids = new HashSet<>(); mature.forEach(sample -> aids.add(sample.aid()));
            if (samples.isEmpty()) entries.forEach(entry -> aids.add(entry.aid()));
            // A rare positive mode must remain available to grouping after the raw budget
            // reclaims its rows. These are the same witnesses, not additional visit votes.
            for (Entry entry : entries) if (aids.contains(entry.aid()))
                for (var witness : entry.witnesses()) if (!mature.contains(witness)) mature.add(witness);
            List<List<SmartEngine.Sample>> groups = SceneFingerprint.groups(mature);
            Map<List<SmartEngine.Sample>,SceneFingerprint.Prototype> prototypes = SceneFingerprint.summaries(groups);
            Set<Entry> refined = new HashSet<>();
            for (Entry entry : entries) if (aids.contains(entry.aid()) && SceneFingerprint.refined(entry.witnesses(),prototypes)) refined.add(entry);
            for (List<SmartEngine.Sample> group : groups) {
                SmartEngine.Sample anchor = group.get(0);
                SceneFingerprint.Prototype incoming = prototypes.get(group);
                if (!mature(incoming)) continue;
                Entry existing = entries.stream().filter(e -> e.aid().equals(anchor.aid())
                    // Similarity is not transitive. Updating through a nearby group's
                    // median must not evict the original observation that anchors this mode.
                    && SceneFingerprint.anchoredBy(group,e.witnesses().get(0))
                    && SceneFingerprint.sameDomain(e.prototype(),incoming))
                    .max(Comparator.<Entry>comparingDouble(e -> SceneFingerprint.similarity(e.prototype().signals(),incoming.signals()))
                        .thenComparing(Entry::id))
                    .orElse(null);
                if (existing == null && entries.stream().anyMatch(e -> e.aid().equals(anchor.aid())
                        && !refined.contains(e) && SceneFingerprint.richerRadioDomain(e.prototype(),incoming))) continue;
                // Saved witnesses participated in grouping above. Do not append excluded
                // witnesses again: that would rejoin the local modes we just separated.
                List<SmartEngine.Sample> witnesses = retain(group,existing == null ? null : existing.witnesses().get(0));
                SceneFingerprint.Prototype retained = SceneFingerprint.summarize(witnesses);
                if (!SceneFingerprint.retainsRadio(incoming,retained)) continue;
                if (existing != null && !SceneFingerprint.retainsRadio(existing.prototype(),retained)) continue;
                // A changed stable radio domain gets a new calibration identity. A coarse old
                // AP capsule cannot lend its ID to either of two newly recovered local modes.
                String id = existing != null && SceneFingerprint.sameDomain(existing.prototype(),retained)
                    ? existing.id() : UUID.randomUUID().toString();
                Entry replacement = new Entry(id,anchor.aid(),witnesses);
                if (!valid(replacement)) continue;
                if (existing != null) entries.set(entries.indexOf(existing),replacement); else entries.add(replacement);
                trim();
            }
            // Retire a coarse capsule only after its real witnesses are represented by
            // mature replacements. Refinement neither invents nor discards an acquisition.
            for (Entry old : refined) if (entries.contains(old)) {
                List<List<SmartEngine.Sample>> retained = entries.stream().filter(e -> e != old)
                    .map(Entry::witnesses).collect(java.util.stream.Collectors.toList());
                if (SceneFingerprint.refined(old.witnesses(),SceneFingerprint.summaries(retained))) entries.remove(old);
            }
        }
    }

    public synchronized void correctRecent(String aid, SmartEngine.Frame scene, long wall, EvidenceIdentity identity) {
        try (var ignored = revision.write()) {
            for (int i = entries.size()-1; i >= 0; i--) {
                Entry entry = entries.get(i); if (!entry.aid().equals(aid)) continue;
                List<SmartEngine.Sample> kept = entry.witnesses().stream()
                    .filter(s -> !SmartEngine.corrected(s,aid,scene,wall,identity)).collect(java.util.stream.Collectors.toList());
                Entry replacement = replacement(entry,kept);
                if (!valid(replacement)) entries.remove(i); else entries.set(i,replacement);
            }
        }
    }
    public synchronized void revokeReference(String aid,String referenceId) {
        try (var ignored = revision.write()) {
            if (aid == null || aid.isEmpty() || referenceId == null || referenceId.isEmpty()) return;
            for (int i=entries.size()-1;i>=0;i--) {
                Entry entry=entries.get(i); if (!entry.aid().equals(aid)) continue;
                List<SmartEngine.Sample> kept=entry.witnesses().stream()
                    .filter(sample -> !SmartEngine.references(sample,aid,referenceId)).collect(java.util.stream.Collectors.toList());
                if (kept.size()==entry.witnesses().size()) continue;
                Entry replacement=replacement(entry,kept);
                if (!valid(replacement)) entries.remove(i); else entries.set(i,replacement);
            }
        }
    }
    /** Withdraw one original measurement. Surviving witnesses from a capsule that loses
     * maturity are returned to the owning engine with their original flags and clocks intact.
     */
    public synchronized List<SmartEngine.Sample> revokeObservation(String aid, EvidenceIdentity identity) {
        try (var ignored = revision.write()) {
            List<SmartEngine.Sample> orphaned = new ArrayList<>();
            if (identity == null || identity.contactId().isEmpty() || identity.measurementId().isEmpty()) return List.of();
            for (int i = entries.size() - 1; i >= 0; i--) {
                Entry entry = entries.get(i);
                List<SmartEngine.Sample> kept = entry.witnesses().stream()
                    .filter(sample -> !SmartEngine.matchesObservation(sample, aid, identity)).collect(java.util.stream.Collectors.toList());
                if (kept.size() == entry.witnesses().size()) continue;
                Entry replacement = replacement(entry,kept);
                if (valid(replacement)) entries.set(i, replacement);
                else { entries.remove(i); orphaned.addAll(kept); }
            }
            return List.copyOf(orphaned);
        }
    }

    /** Current BLE alias resolution changes feature keys only. It cannot manufacture a timestamp, visit, or measurement. */
    public synchronized List<SmartEngine.Sample> remapSignals(Map<String,String> aliases) {
        try (var ignored = revision.write()) {
            List<SmartEngine.Sample> ungrouped = new ArrayList<>();
            for (int i = entries.size() - 1; i >= 0; i--) {
                Entry entry = entries.get(i);
                Entry mapped = replacement(entry,entry.witnesses().stream()
                    .map(s -> SmartEngine.remap(s,aliases)).collect(java.util.stream.Collectors.toList()));
                // A collision can expose previously distinct RSSI/acquisition evidence.
                // Keep those original witnesses, but do not serialize an invalid mature group.
                if (valid(mapped)) entries.set(i, mapped);
                else { entries.remove(i); ungrouped.addAll(mapped.witnesses()); }
            }
            return List.copyOf(ungrouped);
        }
    }

    private static Entry replacement(Entry original,List<SmartEngine.Sample> witnesses) {
        SceneFingerprint.Prototype next = SceneFingerprint.summarize(witnesses);
        return new Entry(SceneFingerprint.sameDomain(original.prototype(),next) ? original.id() : UUID.randomUUID().toString(),
            original.aid(),witnesses);
    }
    private static Entry projected(Entry original,List<SmartEngine.Sample> witnesses) {
        SceneFingerprint.Prototype next = SceneFingerprint.summarize(witnesses);
        if (SceneFingerprint.sameDomain(original.prototype(),next)) return new Entry(original.id(),original.aid(),witnesses);
        // A wall-clock projection is read-only and repeatable. It cannot borrow the
        // unfiltered calibration ID or mint another identity on every evaluation.
        String domain = original.id()+"|projection|"+(next == null ? "" : new TreeMap<>(next.signals()));
        String id = UUID.nameUUIDFromBytes(domain.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return new Entry(id,original.aid(),witnesses);
    }

    private void trim() {
        Comparator<Entry> oldestFirst = Comparator.comparingLong(Entry::lastWall).thenComparing(Entry::aid)
            .thenComparing(e -> new TreeMap<>(e.prototype().signals()).toString());
        for (String aid : entries.stream().map(Entry::aid).distinct().collect(java.util.stream.Collectors.toList()))
            while (entries.stream().filter(e -> e.aid().equals(aid)).count() > PER_CARD) evict(entries.stream()
                .filter(e -> e.aid().equals(aid)).min(oldestFirst).orElseThrow());
        while (entries.size() > MAX_SCENES) {
            // Prefer cards with multiple scenes before removing another card's last scene.
            Entry oldest = entries.stream().filter(e -> entries.stream().filter(v -> v.aid().equals(e.aid())).count() > 1)
                .min(oldestFirst).orElseGet(() -> entries.stream().min(oldestFirst).orElseThrow());
            evict(oldest);
        }
    }
    private void evict(Entry entry) { entries.remove(entry); if (evictions < Long.MAX_VALUE) evictions++; }
    private static boolean mature(SceneFingerprint.Prototype p) { return p != null && p.visits() >= 2 && p.measurements() >= 2; }
    private static boolean valid(Entry entry) {
        if (entry.witnesses().size() < 2 || entry.witnesses().size() > MAX_WITNESSES) return false;
        for (var s : entry.witnesses()) if (!entry.aid().equals(s.aid()) || !LearningMemory.established(s)
                || !MemoryPolicy.validSignals(s.signals()) || s.signals().size() > MAX_SIGNALS || s.time() < 0
                || !SceneFingerprint.sameContext(entry.witnesses().get(0).signals(),s.signals())) return false;
        return mature(entry.prototype());
    }
    private static List<SmartEngine.Sample> retain(List<SmartEngine.Sample> input,SmartEngine.Sample originalAnchor) {
        List<SmartEngine.Sample> ordered = new ArrayList<>(input);
        ordered.sort(SceneFingerprint.SAMPLE_ORDER);
        List<SmartEngine.Sample> visits = LearningMemory.independent(ordered);
        SmartEngine.Sample anchor = originalAnchor == null ? visits.isEmpty() ? null : visits.get(0)
            : upgradedAnchor(ordered,originalAnchor);
        List<SmartEngine.Sample> seed = new ArrayList<>();
        if (anchor != null) seed.add(anchor);
        // Teacher-derived visits must not reclaim the independently learned core.
        // A later authority loss then withholds only dependent evidence, not that core.
        List<SmartEngine.Sample> independent = ordered.stream()
            .filter(sample -> sample.identity().origin() != EvidenceIdentity.Origin.READER_REFERENCE)
            .collect(java.util.stream.Collectors.toList());
        SceneFingerprint.Prototype independentCore = SceneFingerprint.summarize(independent);
        List<SmartEngine.Sample> independentKept = new ArrayList<>();
        if (anchor != null && independent.contains(anchor)) independentKept.add(anchor);
        // Two visits may share one cached acquisition. Preserve the actual independent
        // feature support, not just the earliest two visit IDs.
        while (mature(independentCore) && seed.size() < MAX_WITNESSES) {
            SceneFingerprint.Prototype keptCore = SceneFingerprint.summarize(independentKept);
            if (mature(keptCore) && SceneFingerprint.retainsRadio(independentCore,keptCore)) break;
            SmartEngine.Sample next = null; int bestGain = 0;
            for (var sample : independent) if (!independentKept.contains(sample)) {
                int gain = supportGain(independentKept,sample,independentCore.signals().keySet());
                if (gain > bestGain) { next = sample; bestGain = gain; }
            }
            if (next == null) break;
            independentKept.add(next); if (!seed.contains(next)) seed.add(next);
        }
        List<SmartEngine.Sample> result = new ArrayList<>(seed);
        // Keep the fixed original anchor, then other visits before extra scans of one visit.
        for (int i = visits.size()-1; i >= 0 && result.size() < MAX_WITNESSES; i--)
            if (!result.contains(visits.get(i))) result.add(visits.get(i));
        List<SmartEngine.Sample> extra = new ArrayList<>(ordered);
        extra.sort(SceneFingerprint.SAMPLE_ORDER);
        for (var measurement : extra) if (result.size() < MAX_WITNESSES && !result.contains(measurement)
                && SceneFingerprint.radios(measurement.signals()).keySet().stream().anyMatch(key -> {
                    String id = measurement(measurement,key);
                    return !id.isEmpty() && result.stream().noneMatch(kept -> kept.signals().containsKey(key)
                        && id.equals(measurement(kept,key)));
                })) result.add(measurement);
        List<SmartEngine.Sample> retained = anchorFirst(result,anchor);
        SceneFingerprint.Prototype intended = SceneFingerprint.summarize(ordered);
        if (SceneFingerprint.retainsRadio(intended,SceneFingerprint.summarize(retained))) return List.copyOf(retained);
        // Recent visits may all reuse one cached radio acquisition. Keep the original
        // independent feature witnesses before letting recency consume all four slots.
        Set<String> required = new TreeSet<>();
        if (intended != null) required.addAll(intended.signals().keySet());
        List<SmartEngine.Sample> supported = new ArrayList<>(seed);
        while (supported.size() < MAX_WITNESSES) {
            SmartEngine.Sample next = null; int bestGain = 0;
            for (var sample : ordered) if (!supported.contains(sample)) {
                int gain = supportGain(supported,sample,required);
                if (gain > bestGain || gain > 0 && gain == bestGain && next != null
                        && SceneFingerprint.SAMPLE_ORDER.compare(sample,next) > 0) { next = sample; bestGain = gain; }
            }
            if (next == null) break;
            supported.add(next);
            SceneFingerprint.Prototype prototype = SceneFingerprint.summarize(supported);
            if (mature(prototype) && SceneFingerprint.retainsRadio(intended,prototype)) {
                return List.copyOf(anchorFirst(supported,anchor));
            }
        }
        return List.copyOf(retained); // caller retains the old capsule if its core cannot fit
    }
    private static SmartEngine.Sample upgradedAnchor(List<SmartEngine.Sample> input,SmartEngine.Sample original) {
        return input.stream().filter(sample -> sample.aid().equals(original.aid()) && sample.time() == original.time()
                && sample.hour() == original.hour() && sample.signals().equals(original.signals())
                && sample.identity().sameContact(original.identity()) && sample.identity().sameMeasurement(original.identity()))
            .max(Comparator.comparingInt(sample -> sample.identity().qualityRank()*8
                + (sample.inferred() ? 0 : 4) + (sample.directed() ? 2 : 0) + (sample.settled() ? 1 : 0)))
            .orElse(original);
    }
    private static List<SmartEngine.Sample> anchorFirst(List<SmartEngine.Sample> input,SmartEngine.Sample anchor) {
        List<SmartEngine.Sample> result = new ArrayList<>(input); result.sort(SceneFingerprint.SAMPLE_ORDER);
        if (anchor != null && result.remove(anchor)) result.add(0,anchor);
        return result;
    }
    private static int supportGain(List<SmartEngine.Sample> kept,SmartEngine.Sample incoming,Set<String> keys) {
        int gain = 0;
        for (String key : keys) {
            String measurement = measurement(incoming,key);
            if (!incoming.signals().containsKey(key) || measurement.isEmpty()) continue;
            Set<String> measurements = new HashSet<>(), visits = new HashSet<>();
            for (var sample : kept) if (sample.signals().containsKey(key) && !measurement(sample,key).isEmpty()) {
                measurements.add(measurement(sample,key)); visits.add(sample.identity().visitKey());
            }
            if (measurements.size() < 2 && !measurements.contains(measurement)) gain++;
            if (visits.size() < 2 && !visits.contains(incoming.identity().visitKey())) gain++;
        }
        return gain;
    }
    private static String measurement(SmartEngine.Sample sample,String key) {
        return sample.identity().measurementFor(key);
    }
    private static SmartEngine.Sample bounded(SmartEngine.Sample s) {
        if (s.signals().size() <= MAX_SIGNALS) return s;
        Map<String,Integer> kept = new LinkedHashMap<>();
        s.signals().entrySet().stream().sorted(Comparator.<Map.Entry<String,Integer>>comparingInt(e ->
            e.getKey().startsWith("b:") ? 0 : e.getKey().startsWith("w:") ? 1 : 2)
            .thenComparing(Comparator.comparingInt((Map.Entry<String,Integer> e) -> e.getValue()).reversed())
            .thenComparing(Map.Entry::getKey)).limit(MAX_SIGNALS).forEach(e -> kept.put(e.getKey(),e.getValue()));
        EvidenceIdentity identity = s.identity();
        if (!identity.featureMeasurements().isEmpty()) {
            Map<String,String> measurements = new HashMap<>();
            for (String key : kept.keySet()) measurements.put(key,identity.measurementFor(key));
            identity = identity.withMeasurements(measurements);
        }
        return new SmartEngine.Sample(s.aid(),kept,s.hour(),s.time(),s.inferred(),s.directed(),s.settled(),identity,s.lastSeen());
    }
}
