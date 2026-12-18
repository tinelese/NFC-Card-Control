package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Scene-local radio statistics. Visits qualify an association; measurements estimate its noise. */
public final class SceneFingerprint {
    static final int MAX_GROUPS_PER_CARD = 64;
    static final Comparator<SmartEngine.Sample> SAMPLE_ORDER = Comparator.comparingLong(SmartEngine.Sample::time)
        .thenComparing(SmartEngine.Sample::aid).thenComparing(s -> s.identity().contactId())
        .thenComparing(s -> s.identity().visitKey()).thenComparing(s -> s.identity().measurementId())
        .thenComparing(s -> new TreeMap<>(s.signals()).toString())
        .thenComparing(s -> new TreeMap<>(s.identity().featureMeasurements()).toString())
        .thenComparing(s -> s.identity().origin().name()).thenComparing(s -> s.identity().referenceId())
        .thenComparing(s -> s.identity().selectionEpisodeId()).thenComparingInt(SmartEngine.Sample::hour)
        .thenComparingInt(s -> s.inferred() ? 1 : 0).thenComparingInt(s -> s.directed() ? 1 : 0)
        .thenComparingInt(s -> s.settled() ? 1 : 0).thenComparingLong(SmartEngine.Sample::lastSeen);
    public record Prototype(Map<String,Integer> signals, int visits, Map<String,Double> deviation,
                            double learnedShift, int measurements, Map<String,Integer> featureMeasurements) {
        public Prototype(Map<String,Integer> signals, int visits) { this(signals, visits, Map.of(), 0); }
        public Prototype(Map<String,Integer> signals, int visits, Map<String,Double> deviation) {
            this(signals, visits, deviation, 0);
        }
        public Prototype(Map<String,Integer> signals, int visits, Map<String,Double> deviation, double shift) {
            this(signals, visits, deviation, shift, visits, counts(signals, visits));
        }
        public Prototype {
            signals = Map.copyOf(signals); deviation = Map.copyOf(deviation);
            featureMeasurements = Map.copyOf(featureMeasurements);
        }
    }

    public static Map<String,Integer> radios(Map<String,Integer> input) {
        Map<String,Integer> result = new HashMap<>();
        input.forEach((k,v) -> { if (k.startsWith("w:") || k.startsWith("b:")) result.put(k,v); });
        return result;
    }

    private static final String[] MODALITIES = {"w:", "b:"};

    /** Each measured modality has one vote. Adding equal APs cannot drown contrary BLE. */
    public static double radioSimilarity(Map<String,Integer> a, Map<String,Integer> b) {
        double small = smallComparison(a,b,false);
        if (small >= 0) return small;
        return new RadioQuery(a, false).compare(b);
    }

    // Up to two terms per modality can be added in either order without changing
    // the double result. Larger sets use the established iteration order below.
    private static double smallComparison(Map<String,Integer> a, Map<String,Integer> b, boolean contextual) {
        if (a.size()>8) return -1;
        int wifi=0, ble=0, otherWifi=0, otherBle=0;
        boolean sharedBle=false, conflict=false, reader=false;
        double wifiSum=0, bleSum=0;
        for (var entry : a.entrySet()) {
            String key=entry.getKey();
            boolean isWifi=key.startsWith("w:");
            if (isWifi) {
                if (++wifi>2) return -1;
            } else if (key.startsWith("b:")) {
                if (++ble>2) return -1;
            } else {
                if (contextual && key.startsWith("r:") && b.containsKey(key)) reader=true;
                continue;
            }
            Integer level=b.get(key);
            if (level==null) continue;
            int delta=entry.getValue()-level;
            if (isWifi) wifiSum+=kernel(delta,10);
            else {
                sharedBle=true;
                conflict |= Math.abs(delta)>15;
                bleSum+=kernel(delta,10);
            }
        }
        for (String key : b.keySet()) {
            if (key.startsWith("w:")) otherWifi++;
            else if (key.startsWith("b:")) otherBle++;
        }
        if (wifi+ble==0) return reader && otherWifi+otherBle==0 ? 1 : 0;
        boolean compareWifi=wifi>0 && otherWifi>0;
        double score=compareWifi ? wifiSum/Math.max(wifi,otherWifi) : 0;
        if (sharedBle) {
            score+=bleSum/Math.max(ble,otherBle);
            if (compareWifi) score/=2;
        }
        return contextual && conflict ? Math.min(.59,score) : score;
    }

    /** Per-evaluation only. Preserve both historical HashMap and HashSet iteration
     * orders on the left, since the sum is compared to hard score thresholds. */
    static final class RadioQuery {
        private final Map<String,Integer> input;
        private final Set<String> wifi, ble;
        RadioQuery(Map<String,Integer> input) { this(input,true); }
        private RadioQuery(Map<String,Integer> input, boolean project) {
            this.input = input;
            Map<String,Integer> left = project ? radios(input) : input;
            wifi = keys(left,"w:");
            ble = keys(left,"b:");
        }
        double similarity(Map<String,Integer> right) {
            if (input.equals(right)) return informative(input) ? 1 : 0;
            return different(right);
        }
        private double different(Map<String,Integer> right) {
            if (wifi.isEmpty() && ble.isEmpty()) {
                boolean commonReader = false;
                for (String key : right.keySet()) {
                    if (key.startsWith("w:") || key.startsWith("b:")) return 0;
                    if (key.startsWith("r:") && input.containsKey(key)) commonReader = true;
                }
                return commonReader ? 1 : 0;
            }
            double score = compare(right);
            if (score > .59) for (String key : ble) {
                Integer level = right.get(key);
                if (level != null && Math.abs(input.get(key)-level) > 15) return .59;
            }
            return score;
        }
        private double compare(Map<String,Integer> right) {
            int wifiCount=0, bleCount=0;
            for (String key : right.keySet()) {
                if (key.startsWith("w:")) wifiCount++;
                else if (key.startsWith("b:")) bleCount++;
            }
            double total=0;
            int modalities=0;
            for (String prefix : MODALITIES) {
                boolean bluetooth = prefix.equals("b:");
                Set<String> left = bluetooth ? ble : wifi;
                int count = bluetooth ? bleCount : wifiCount;
                if (left.isEmpty() || count==0) continue;
                double matched=0;
                boolean shared=false;
                for (String key : left) {
                    Integer level = right.get(key);
                    if (level == null) continue;
                    shared=true;
                    matched += kernel(input.get(key)-level,10);
                }
                if (bluetooth && !shared) continue;
                total += matched / Math.max(left.size(),count);
                modalities++;
            }
            return modalities==0 ? 0 : total/modalities;
        }
    }

    /** Protocol alone joins only observations which both lack radio measurements. */
    public static double similarity(Map<String,Integer> a, Map<String,Integer> b) {
        if (a.equals(b)) return informative(a) ? 1 : 0;
        double small = smallComparison(a,b,true);
        if (small >= 0) return small;
        return new RadioQuery(a).different(b);
    }

    /** Broad retrieval only. A distinguishing BLE feature must not remove its own rival. */
    public static boolean related(Map<String,Integer> query, Map<String,Integer> sample) {
        for (String key : query.keySet()) {
            if ((key.startsWith("w:") || key.startsWith("b:") || key.startsWith("r:")) && sample.containsKey(key)) return true;
        }
        return false;
    }
    public static boolean contraryBle(Map<String,Integer> left, Map<String,Integer> right) {
        for (var entry : left.entrySet()) if (entry.getKey().startsWith("b:") && right.containsKey(entry.getKey())
                && Math.abs(entry.getValue() - right.get(entry.getKey())) > 15) return true;
        return false;
    }
    public static boolean informative(Map<String,Integer> values) {
        for (String key : values.keySet())
            if (key.startsWith("w:") || key.startsWith("b:") || key.startsWith("r:")) return true;
        return false;
    }
    public static boolean sameContext(Map<String,Integer> left, Map<String,Integer> right) {
        return similarity(left,right) >= .7;
    }
    /** Two observed, disjoint reader templates can distinguish cards at one wireless place. */
    public static boolean distinctReaderTemplates(Map<String,Integer> left, Map<String,Integer> right) {
        boolean hasReader = false;
        for (String key : left.keySet()) if (key.startsWith("r:")) {
            if (right.containsKey(key)) return false;
            hasReader = true;
        }
        if (hasReader) for (String key : right.keySet()) if (key.startsWith("r:")) return true;
        return false;
    }

    /** Anchor every group to an actual observation; never chain through intervening places. */
    static List<List<SmartEngine.Sample>> groups(List<SmartEngine.Sample> samples) {
        List<SmartEngine.Sample> usable = samples.stream().filter(LearningMemory::established)
            .sorted(SAMPLE_ORDER).collect(java.util.stream.Collectors.toList());
        List<List<SmartEngine.Sample>> result = new ArrayList<>();
        Set<List<SmartEngine.Sample>> coarse = new HashSet<>(), seen = new HashSet<>();
        Map<String,Set<Map<String,Integer>>> anchored = new HashMap<>();
        for (SmartEngine.Sample anchor : usable) {
            // Equal signal maps on this card produce the same group. Keep every
            // actual witness in that group, including distinct repeated visits.
            if (!anchored.computeIfAbsent(anchor.aid(), key -> new HashSet<>()).add(anchor.signals())) continue;
            List<SmartEngine.Sample> group = usable.stream().filter(s -> anchor.aid().equals(s.aid())
                && sameContext(anchor.signals(),s.signals())).collect(java.util.stream.Collectors.toList());
            if (coarse.add(List.copyOf(group))) for (var local : observedSubgroups(group))
                if (seen.add(local)) result.add(local);
        }
        // Raw observations and saved capsules are bounded separately. Also bound their
        // overlapping retrieval groups, without giving another card's rows extra votes.
        result.sort(Comparator.<List<SmartEngine.Sample>>comparingLong(group -> group.get(group.size()-1).time())
            .reversed().thenComparing(group -> group.get(0),SAMPLE_ORDER));
        Map<String,Integer> counts = new HashMap<>();
        result.removeIf(group -> counts.merge(group.get(0).aid(),1,Integer::sum) > MAX_GROUPS_PER_CARD);
        result.sort(Comparator.comparing(group -> group.get(0),SAMPLE_ORDER));
        return List.copyOf(result);
    }

    /** Positive observation modes, not physical places or evidence of an absent radio.
     * Shared APs must not average independently repeated local BSSID/BLE cores out of existence. */
    private static List<List<SmartEngine.Sample>> observedSubgroups(List<SmartEngine.Sample> group) {
        Set<String> radios = new TreeSet<>();
        for (var sample : group) for (String key : sample.signals().keySet())
            if (key.startsWith("w:") || key.startsWith("b:")) radios.add(key);
        if (radios.size() < 2) return List.of(List.copyOf(group));
        Prototype combined = summarize(group);
        if (combined != null && combined.signals().keySet().containsAll(radios)) return List.of(List.copyOf(group));
        // Reuse only within this invocation: no witness, expiry or provenance can go stale.
        Map<List<SmartEngine.Sample>,Prototype> supported = new LinkedHashMap<>();
        Set<String> lost = new HashSet<>();
        for (String key : radios) {
            List<SmartEngine.Sample> observed = group.stream().filter(s -> s.signals().containsKey(key)
                && !measurementToken(s,key).isEmpty()).collect(java.util.stream.Collectors.toList());
            if (observed.size() == group.size()) continue; // a shared core does not separate local modes
            if (observed.size() < 2 || observed.stream().map(s -> measurementToken(s,key)).distinct().limit(2).count() < 2
                    || LearningMemory.independent(observed).size() < 2) continue;
            Prototype local = summarize(observed);
            if (local == null || local.visits() < 2 || local.featureMeasurements().getOrDefault(key,0) < 2
                    || !local.signals().containsKey(key)) continue;
            if (combined == null || !combined.signals().containsKey(key)) lost.add(key);
            supported.putIfAbsent(List.copyOf(observed),local);
        }
        if (lost.isEmpty()) return List.of(List.copyOf(group));
        // Nested coverage can be one place with intermittent reception. Require two
        // independently supported positive modes; missing-only rows create no mode.
        List<List<SmartEngine.Sample>> distinct = supported.keySet().stream().filter(left -> supported.keySet().stream().anyMatch(right ->
            !left.containsAll(right) && !right.containsAll(left))).collect(java.util.stream.Collectors.toList());
        if (distinct.size() < 2 || distinct.stream().noneMatch(rows -> {
                Prototype local = supported.get(rows);
                return local != null && !Collections.disjoint(local.signals().keySet(),lost);
            })) return List.of(List.copyOf(group));
        // Remove a shared-core superset only when the supported local modes cover all
        // of its actual observations. It must not dilute their independently stable keys.
        return distinct.stream().filter(candidate -> {
            Set<SmartEngine.Sample> covered = new HashSet<>();
            for (var other : distinct) if (candidate != other && candidate.containsAll(other)) covered.addAll(other);
            return !covered.containsAll(candidate);
        }).collect(java.util.stream.Collectors.toList());
    }

    /** Capsule/calibration identity is narrower than broad wireless context. */
    static boolean anchoredBy(List<SmartEngine.Sample> group,SmartEngine.Sample anchor) {
        return group.contains(anchor) && group.stream().allMatch(sample -> anchor.aid().equals(sample.aid())
            && sameContext(anchor.signals(),sample.signals()));
    }
    static boolean sameDomain(Prototype left, Prototype right) {
        return left != null && right != null && left.signals().keySet().equals(right.signals().keySet())
            && sameContext(left.signals(),right.signals());
    }
    static boolean richerRadioDomain(Prototype retained, Prototype incoming) {
        if (retained == null || incoming == null) return false;
        Set<String> known = retained.signals().keySet(), partial = incoming.signals().keySet();
        return known.size() > partial.size() && known.containsAll(partial)
            && sameContext(retained.signals(),incoming.signals());
    }
    static boolean retainsRadio(Prototype retained, Prototype replacement) {
        return retained != null && replacement != null
            && replacement.signals().keySet().containsAll(retained.signals().keySet());
    }
    static Map<List<SmartEngine.Sample>,Prototype> summaries(List<List<SmartEngine.Sample>> groups) {
        Map<List<SmartEngine.Sample>,Prototype> result = new LinkedHashMap<>();
        for (var group : groups) result.put(group,summarize(group));
        return result;
    }
    static boolean refined(List<SmartEngine.Sample> witnesses,Map<List<SmartEngine.Sample>,Prototype> groups) {
        Prototype original = summarize(witnesses);
        Set<SmartEngine.Sample> covered = new HashSet<>(); int modes = 0;
        for (var entry : groups.entrySet()) {
            List<SmartEngine.Sample> group = entry.getKey();
            if (!witnesses.get(0).aid().equals(group.get(0).aid())) continue;
            Prototype local = entry.getValue();
            if (sameDomain(original,local)) return false;
            if (local == null || local.visits() < 2 || local.measurements() < 2
                    || Collections.disjoint(witnesses,group)) continue;
            covered.addAll(group); modes++;
        }
        return modes >= 2 && covered.containsAll(witnesses);
    }

    public static List<Prototype> prototypes(List<SmartEngine.Sample> samples) {
        List<Prototype> result = new ArrayList<>();
        for (var group : groups(samples)) {
            Prototype prototype = summarize(group);
            if (prototype != null && !result.contains(prototype)) result.add(prototype);
        }
        return List.copyOf(result);
    }

    static Prototype summarize(List<SmartEngine.Sample> group) {
        // An RF batch or a BLE result can change the frame ID while its Wi-Fi values are cached.
        // Only the identity of this particular feature can add a level to its distribution.
        List<SmartEngine.Sample> evidence = group.stream().filter(LearningMemory::established)
            .collect(java.util.stream.Collectors.toList());
        Map<String,Map<String,Integer>> values = new HashMap<>();
        Map<String,Map<String,Set<String>>> observedVisits = new HashMap<>();
        Map<String,Set<String>> inconsistent = new HashMap<>();
        for (var sample : evidence) for (var feature : radios(sample.signals()).entrySet()) {
            String key = feature.getKey(); EvidenceIdentity identity = sample.identity();
            String measurement = measurementToken(sample,key);
            if (measurement.isEmpty()) continue;
            String visit = identity.visitKey();
            Map<String,Integer> levels = values.computeIfAbsent(key,k -> new HashMap<>());
            Map<String,Set<String>> visitMap = observedVisits.computeIfAbsent(key,k -> new HashMap<>());
            Set<String> rejected = inconsistent.computeIfAbsent(key,k -> new HashSet<>());
            if (rejected.contains(measurement)) continue;
            Integer previous = levels.putIfAbsent(measurement,feature.getValue());
            // One measurement cannot truthfully contain two different RSSI values for the same key.
            if (previous != null && !previous.equals(feature.getValue())) {
                levels.remove(measurement); visitMap.remove(measurement); rejected.add(measurement);
            } else if (!visit.isEmpty()) visitMap.computeIfAbsent(measurement,k -> new HashSet<>()).add(visit);
        }
        // No measured radio can produce a prototype. Avoid visit grouping on this common empty path.
        if (values.isEmpty()) return null;
        int visits = LearningMemory.independent(group).size();
        Map<String,Integer> stable = new HashMap<>(), measured = new HashMap<>();
        Map<String,Double> dispersion = new HashMap<>();
        int neededVisits = Math.max(1,(int)Math.ceil(visits * .6));
        values.forEach((key,unique) -> {
            Set<String> present = new HashSet<>(); observedVisits.getOrDefault(key,Map.of()).values().forEach(present::addAll);
            if (unique.size() < 2 || present.size() < neededVisits) return;
            int[] levels = new int[unique.size()]; int index = 0;
            for (int level : unique.values()) levels[index++] = level;
            int center = median(levels); stable.put(key,center); measured.put(key,levels.length);
            if (levels.length >= 3) {
                // The private buffer can become residuals after its center has been recorded.
                for (int i = 0; i < levels.length; i++) levels[i] = Math.abs(levels[i]-center);
                dispersion.put(key,Math.max(4,Math.min(16,1.4826 * median(levels))));
            }
        });
        if (stable.isEmpty()) return null;
        // A conservative count for the actual stable core, not a union of unrelated frame updates.
        int measurements = measured.values().stream().mapToInt(Integer::intValue).min().orElse(0);
        List<SmartEngine.Sample> supporting = evidence.stream().filter(sample -> stable.keySet().stream().anyMatch(key ->
            sample.signals().containsKey(key) && values.get(key).containsKey(measurementToken(sample,key))))
            .collect(java.util.stream.Collectors.toList());
        return new Prototype(stable,LearningMemory.independent(supporting).size(),dispersion,0,measurements,measured);
    }

    private static String measurementToken(SmartEngine.Sample sample,String key) {
        EvidenceIdentity identity = sample.identity();
        String actual = identity.measurementFor(key); return actual.isEmpty() ? "" : "actual|"+actual;
    }

    /** Stable-core coverage is required within observed modalities. Unscanned BLE is not rejection. */
    public static double match(Map<String,Integer> current, Prototype prototype) {
        return match(current,prototype,Set.of());
    }
    public static double match(Map<String,Integer> current, Prototype prototype, Set<String> completeScans) {
        return coverage(current,prototype,completeScans) ? matchCovered(current,prototype,completeScans) : 0;
    }

    static double matchCovered(Map<String,Integer> current,Prototype prototype,Set<String> completeScans) {
        double total = 0; int modalities = 0;
        for (String prefix : MODALITIES) {
            Set<String> core = keys(prototype.signals(),prefix);
            if (core.isEmpty()) continue;
            int observed = 0, shared = 0;
            for (String key : current.keySet()) if (key.startsWith(prefix)) {
                observed++;
                if (core.contains(key)) shared++;
            }
            if (observed == 0) continue;
            // A partial asynchronous BLE result does not establish this modality's coverage.
            // It supplies neither a positive modality score nor a penalty on measured Wi-Fi.
            if (prefix.equals("b:") && shared < .7 * core.size() && !completeScans.contains(prefix)) continue;
            double matched = 0;
            for (String key : core) if (current.containsKey(key)) {
                double sigma = Math.max(10,prototype.deviation().getOrDefault(key,4d));
                matched += kernel(current.get(key)-prototype.signals().get(key),sigma);
            }
            total += matched/core.size(); modalities++;
        }
        double score = modalities == 0 ? 0 : total/modalities;
        return contradicted(current,prototype) ? Math.min(.59,score) : score;
    }

    public static boolean coverage(Map<String,Integer> current, Prototype prototype) {
        return coverage(current,prototype,Set.of());
    }
    public static boolean coverage(Map<String,Integer> current, Prototype prototype, Set<String> completeScans) {
        boolean sharedModality = false;
        for (String prefix : MODALITIES) {
            int expected = 0, shared = 0;
            for (String key : prototype.signals().keySet()) if (key.startsWith(prefix)) {
                expected++;
                if (current.containsKey(key)) shared++;
            }
            if (expected == 0) continue;
            if (shared == 0 && !completeScans.contains(prefix)
                    && (prefix.equals("b:") || current.keySet().stream().noneMatch(key -> key.startsWith(prefix)))) continue;
            if (shared < .7 * expected) {
                if (prefix.equals("b:") && !completeScans.contains(prefix)) continue;
                return false;
            }
            sharedModality = true;
        }
        return sharedModality;
    }

    /** Only an actually measured stable BLE identity can contradict a scene. */
    public static boolean contradicted(Map<String,Integer> current, Prototype prototype) {
        return contradicted(current,prototype,2);
    }
    /** Explicit target associations may veto themselves from their one actual measurement. */
    static boolean contradicted(Map<String,Integer> current, Prototype prototype, int minimumSupport) {
        for (String key : prototype.signals().keySet()) if (key.startsWith("b:") && current.containsKey(key)
                && prototype.featureMeasurements().getOrDefault(key,0) >= minimumSupport
                && Math.abs(current.get(key)-prototype.signals().get(key))
                    > Math.max(15,3 * prototype.deviation().getOrDefault(key,4d))) return true;
        return false;
    }

    /** A known rival cannot disappear solely because the modality linking these scenes was not
     * observed. This is unresolved competition, not evidence that the rival is the correct card.
     */
    static boolean unobservedCompetitor(Map<String,Integer> current, Set<String> completeScans,
                                       Prototype here, Prototype rival, boolean rivalQualified) {
        return unobservedCompetitor(current,completeScans,here,rival,rivalQualified,2,2);
    }
    /** Support floors come from typed provenance; callers must not invent extra visits. */
    static boolean unobservedCompetitor(Map<String,Integer> current, Set<String> completeScans,
                                       Prototype here, Prototype rival, boolean rivalQualified, int hereSupport, int rivalSupport) {
        if (here == null || rival == null || here.visits() < hereSupport || rival.visits() < rivalSupport
                || here.measurements() < hereSupport || rival.measurements() < rivalSupport
                || contradicted(current,rival,rivalSupport)) return false;
        if (rival.signals().size() == 1) {
            String only = rival.signals().keySet().iterator().next();
            if (only.startsWith("b:") && (rival.visits() < 3 || rival.featureMeasurements().getOrDefault(only,0) < 3
                    || rival.deviation().getOrDefault(only,4d) > 6)) return false;
        }
        // Two one-off target labels at the same lone AP do not establish an RSSI distribution.
        // A difference between those first readings may be posture/noise, not another scene.
        if (hereSupport == 1 && rivalSupport == 1 && here.signals().size() == 1 && rival.signals().size() == 1) {
            String only=here.signals().keySet().iterator().next();
            if (only.startsWith("w:") && rival.signals().containsKey(only)) return true;
        }
        // An actually observed contrast, or explicit complete-scan absence, can rule out this rival.
        if (pairMargin(current,here,rival,hereSupport,rivalSupport) >= 15) return false;
        for (String prefix : completeScans) {
            int expected = 0, observed = 0;
            for (String key : rival.signals().keySet()) if (key.startsWith(prefix)) {
                expected++;
                if (current.containsKey(key)) observed++;
            }
            if (expected > 0 && observed < .7*expected) return false;
        }
        boolean shared = false;
        for (String key : here.signals().keySet())
            if ((key.startsWith("w:") || key.startsWith("b:")) && stableKey(here,key,hereSupport)
                    && stableKey(rival,key,rivalSupport)) { shared = true; break; }
        // Only membership of the symmetric difference matters; no temporary sets
        // or ordering changes are needed for this boolean hard-negative gate.
        if (shared && (missingDistinction(current,completeScans,here,rival,hereSupport,rivalSupport)
                || missingDistinction(current,completeScans,rival,here,rivalSupport,hereSupport))) return true;
        for (String key : here.signals().keySet()) {
            if (!rival.signals().containsKey(key) || current.containsKey(key)
                    || completeScans.contains(key.substring(0,2))
                    || here.featureMeasurements().getOrDefault(key,0) < hereSupport
                    || rival.featureMeasurements().getOrDefault(key,0) < rivalSupport) continue;
            double noise = Math.max(8,here.deviation().getOrDefault(key,4d)+rival.deviation().getOrDefault(key,4d));
            // Qualified rivals already participate in ordinary ranking. Only a missing known
            // discriminator adds a veto; unqualified rivals must first be retained as competitors.
            if (!rivalQualified || Math.abs(here.signals().get(key)-rival.signals().get(key)) > noise) return true;
        }
        return false;
    }

    private static boolean stableKey(Prototype prototype,String key,int minimumSupport) {
        return prototype.signals().containsKey(key)
            && prototype.featureMeasurements().getOrDefault(key,0) >= minimumSupport;
    }
    private static boolean missingDistinction(Map<String,Integer> current,Set<String> complete,
                                              Prototype left,Prototype right,int leftSupport,int rightSupport) {
        for (String key : left.signals().keySet()) {
            String prefix = key.startsWith("w:") ? "w:" : key.startsWith("b:") ? "b:" : "";
            if (!prefix.isEmpty() && !complete.contains(prefix) && !current.containsKey(key)
                    && stableKey(left,key,leftSupport) && !stableKey(right,key,rightSupport)) return true;
        }
        return false;
    }

    /** Signed A-versus-B radio margin. No third card or nondiscriminating AP enters this estimate. */
    public static double pairMargin(Map<String,Integer> query, Prototype a, Prototype b) {
        return pairMargin(query,a,b,2,2);
    }
    static double pairMargin(Map<String,Integer> query, Prototype a, Prototype b, int aSupport, int bSupport) {
        if (a == null || b == null || a.visits() < aSupport || b.visits() < bSupport) return 0;
        double difference = 0, totalWeight = 0;
        for (String key : a.signals().keySet()) {
            if (!b.signals().containsKey(key) || !query.containsKey(key)
                    || a.featureMeasurements().getOrDefault(key,0) < aSupport
                    || b.featureMeasurements().getOrDefault(key,0) < bSupport) continue;
            double delta = a.signals().get(key)-b.signals().get(key);
            double noise = Math.max(8,a.deviation().getOrDefault(key,4d) + b.deviation().getOrDefault(key,4d));
            if (Math.abs(delta) <= noise) continue; // shared equal APs contribute exactly zero
            double weight = delta * delta / (delta * delta + noise * noise);
            double sigma = Math.max(10,noise);
            difference += weight * (kernel(query.get(key)-a.signals().get(key),sigma)
                - kernel(query.get(key)-b.signals().get(key),sigma));
            totalWeight += weight;
        }
        return totalWeight == 0 ? 0 : 80 * difference/totalWeight;
    }

    private static Set<String> keys(Map<String,Integer> input,String prefix) {
        String first = null;
        Set<String> result = null;
        for (String key : input.keySet()) if (key.startsWith(prefix)) {
            if (first == null) { first = key; continue; }
            if (result == null) { result = new HashSet<>(); result.add(first); }
            result.add(key);
        }
        if (result != null) return result;
        return first == null ? Set.of() : Set.of(first);
    }
    private static Map<String,Integer> counts(Map<String,Integer> signals,int count) {
        Map<String,Integer> result = new HashMap<>(); signals.keySet().forEach(key -> result.put(key,count)); return result;
    }
    private static double kernel(double delta,double sigma) { return Math.exp(-delta*delta/(2*sigma*sigma)); }
    private static int median(int[] values) {
        Arrays.sort(values); int n = values.length;
        return (n & 1) == 1 ? values[n/2] : (values[n/2-1]+values[n/2])/2;
    }
    private SceneFingerprint() {}
}
