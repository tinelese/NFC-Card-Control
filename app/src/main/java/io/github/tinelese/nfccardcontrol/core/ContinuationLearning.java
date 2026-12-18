package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** A qualified first association or PASSIVE seed may guide a bounded trial, never a success label. */
public final class ContinuationLearning {
    // Unconfirmed one-shot selection needs a recent measurement, not the longer
    // retention window of a display/cache entry or another modality's heartbeat.
    public static final long TRIAL_MEASUREMENT_MS = 10000;
    public static boolean measured(SmartEngine.Frame frame, EvidenceIdentity identity) {
        return measured(frame, identity, frame == null ? -1 : frame.elapsed());
    }
    public static boolean measured(SmartEngine.Frame frame, EvidenceIdentity identity, long elapsed) {
        return frame != null && identity != null && !identity.contactId().isEmpty() && !identity.visitId().isEmpty()
            && !identity.measurementId().isEmpty() && frame.signals().entrySet().stream().anyMatch(e ->
                radio(e.getKey()) && e.getValue() >= -75 && e.getValue() < 0
                && recentMeasurement(frame, e.getKey(), elapsed) && !identity.measurementFor(e.getKey()).isEmpty());
    }
    /** Explain the exact radio gate without weakening selection-source or success requirements. */
    public static String missingMeasurement(SmartEngine.Frame frame, EvidenceIdentity identity) {
        return missingMeasurement(frame, identity, frame == null ? -1 : frame.elapsed());
    }
    public static String missingMeasurement(SmartEngine.Frame frame, EvidenceIdentity identity, long elapsed) {
        if (frame == null || frame.signals().keySet().stream().noneMatch(ContinuationLearning::radio))
            return "冻结现场没有 Wi-Fi/BLE，不能建立试用关联";
        if (identity == null || identity.contactId().isEmpty() || identity.visitId().isEmpty()
                || identity.measurementId().isEmpty()) return "冻结现场缺少接触、到访或采样身份";
        boolean measured = frame.signals().keySet().stream().anyMatch(key -> radio(key)
            && frame.observed().getOrDefault(key, -1L) >= 0 && !identity.measurementFor(key).isEmpty());
        if (!measured) return "冻结 Wi-Fi/BLE 缺少逐条采样身份";
        if (frame.signals().keySet().stream().noneMatch(key -> radio(key)
                && recentMeasurement(frame, key, elapsed) && !identity.measurementFor(key).isEmpty()))
            return "冻结 Wi-Fi/BLE 没有10秒内的原始测量，未建立试用关联";
        return measured(frame, identity, elapsed) ? "" : "10秒内带采样身份的 Wi-Fi/BLE 未达到 -75 dBm，未建立试用关联";
    }
    public static SmartEngine.Frame radios(SmartEngine.Frame frame, EvidenceIdentity identity) {
        return radios(frame, identity, frame.elapsed());
    }
    /** Form the trial template while per-feature clocks still exist. Archive frames
     * retain their longer horizon; neither a later read nor another radio renews it. */
    public static SmartEngine.Frame radios(SmartEngine.Frame frame, EvidenceIdentity identity, long elapsed) {
        Map<String,Integer> values = new TreeMap<>(); Map<String,Long> observed = new TreeMap<>();
        frame.signals().forEach((key,value) -> {
            if (radio(key) && recentMeasurement(frame, key, elapsed) && !identity.measurementFor(key).isEmpty()) {
                values.put(key,value); observed.put(key,frame.observed().get(key));
            }
        });
        Map<String,Long> complete = new TreeMap<>(trialFrame(frame, elapsed).completeScans());
        complete.keySet().removeIf(prefix -> frame.signals().keySet().stream().filter(key -> key.startsWith(prefix))
            .anyMatch(key -> !values.containsKey(key)));
        return new SmartEngine.Frame(values,Set.of(),elapsed,frame.hour(),observed,complete);
    }
    private static boolean recentMeasurement(SmartEngine.Frame frame, String key, long elapsed) {
        long at = frame.observed().getOrDefault(key, -1L);
        return at >= 0 && elapsed >= at && elapsed - at <= TRIAL_MEASUREMENT_MS;
    }
    /** A queued trial must be reconsidered once the radio inputs used by its query change age class. */
    public static long validThrough(SmartEngine.Frame frame,long elapsed) {
        SmartEngine.Frame recent = trialFrame(frame,elapsed);
        if (recent.signals().isEmpty()) return -1;
        long first = Collections.min(recent.observed().values());
        for (long scan : recent.completeScans().values()) first = Math.min(first,scan);
        return first > Long.MAX_VALUE-TRIAL_MEASUREMENT_MS ? Long.MAX_VALUE : first+TRIAL_MEASUREMENT_MS;
    }
    private static boolean radio(String key) { return key.startsWith("w:") || key.startsWith("b:"); }
    private static Map<String,Integer> radios(Map<String,Integer> input) {
        Map<String,Integer> out = new TreeMap<>(); input.forEach((key,value) -> { if (radio(key)) out.put(key,value); }); return out;
    }
    /** A match describes measured similarity, independently of target maturity and rival vetoes. */
    public record Assessment(double similarity, int wifiShared, int wifiExpected, int bleShared, int bleExpected,
                             boolean matched, Set<String> rivals) {
        public Assessment { rivals = Set.copyOf(rivals); }
        public boolean qualified() { return matched && rivals.isEmpty(); }
        public String reason() {
            return "无线核心匹配 " + Math.round(100 * similarity) + "/100，Wi-Fi " + wifiShared + "/" + wifiExpected
                + "，BLE " + bleShared + "/" + bleExpected + "；学习未确认；"
                + (!matched ? "近场测量或覆盖不足" : !rivals.isEmpty() ? "仍有 " + rivals.size() + " 张卡的现场不能排除"
                    : "仅取得现场试用资格");
        }
    }
    private record Core(Map<String,Integer> signals, Set<String> repeatedBle, boolean hasNearWifi, boolean establishedWifi) {}
    private static boolean near(int value) { return value >= -75 && value < 0; }
    private static Map<String,Integer> nearWifi(SmartEngine.Sample sample) {
        Map<String,Integer> result = trialRadios(sample);
        result.entrySet().removeIf(e -> !e.getKey().startsWith("w:") || !near(e.getValue()));
        return result;
    }
    /** Keep the original sample intact. A one-off distant AP/BLE is not a stable core,
     * and extra current APs say nothing about whether the saved core is still here. */
    private static Core core(SmartEngine.Sample sample,List<SmartEngine.Sample> history) {
        List<SmartEngine.Sample> own = history.stream().filter(row -> row.aid().equals(sample.aid()))
            .collect(java.util.stream.Collectors.toList());
        Map<SmartEngine.Sample,Map<String,Integer>> wifi = new HashMap<>();
        for (SmartEngine.Sample row : own) wifi.put(row,nearWifi(row));
        wifi.putIfAbsent(sample,nearWifi(sample));
        return core(sample,own,wifi);
    }
    private static Core core(SmartEngine.Sample sample,List<SmartEngine.Sample> history,
                             Map<SmartEngine.Sample,Map<String,Integer>> wifiBySample) {
        Map<String,Integer> saved = trialRadios(sample), wifi = wifiBySample.get(sample);
        List<SmartEngine.Sample> local = history.stream().filter(other -> sameWifiContext(wifi,wifiBySample.get(other)))
            .collect(java.util.stream.Collectors.toList());
        List<SmartEngine.Sample> originals = local.stream().filter(other -> sameRadioAcquisition(sample,other))
            .collect(java.util.stream.Collectors.toList());
        Set<String> repeatedBle = new HashSet<>();
        for (String key : saved.keySet()) if (key.startsWith("b:") && near(saved.get(key))) {
            List<SmartEngine.Sample> measured = local.stream().filter(other -> other.signals().containsKey(key)
                    && !other.identity().measurementFor(key).isEmpty()
                    && Math.abs(saved.get(key)-other.signals().get(key)) <= 8)
                .collect(java.util.stream.Collectors.toList());
            // Stability belongs to the actual local measurements. A cached copy may
            // share a visit with one witness and a measurement with another; it must
            // not offer a weaker BLE-free route around their already independent pair.
            boolean repeated = originals.stream().anyMatch(first -> measured.stream().anyMatch(second ->
                independentRadio(first,second,key) && Math.abs(first.signals().get(key)-second.signals().get(key)) <= 8
                    && sameWifiContext(wifiBySample.get(first),wifiBySample.get(second))));
            if (repeated) repeatedBle.add(key);
        }
        if (wifi.isEmpty()) return new Core(saved,Set.copyOf(repeatedBle),false,false); // no new BLE-only permission
        Map<String,Integer> result = new TreeMap<>(wifi);
        for (String key : repeatedBle) result.put(key,saved.get(key));
        boolean establishedWifi = LearningMemory.established(sample) && local.stream().anyMatch(other ->
            LearningMemory.established(other) && wifi.keySet().equals(wifiBySample.get(other).keySet())
                && LearningMemory.independent(List.of(sample,other)).size() >= 2
                && wifi.keySet().stream().allMatch(key -> independentRadio(sample,other,key)));
        return new Core(result,Set.copyOf(repeatedBle),true,establishedWifi);
    }
    private static boolean sameWifiContext(Map<String,Integer> first,Map<String,Integer> second) {
        return first.isEmpty() ? second.isEmpty() : directional(first,second) >= .9 && directional(second,first) >= .9;
    }
    private static boolean sameRadioAcquisition(SmartEngine.Sample first,SmartEngine.Sample second) {
        if (!first.signals().equals(second.signals())) return false;
        Set<String> keys = radios(first.signals()).keySet();
        return !keys.isEmpty() && keys.stream().allMatch(key -> !first.identity().measurementFor(key).isEmpty()
            && first.identity().measurementFor(key).equals(second.identity().measurementFor(key)));
    }
    private static boolean independentRadio(SmartEngine.Sample first,SmartEngine.Sample second,String key) {
        EvidenceIdentity a = first.identity(), b = second.identity();
        return !a.contactId().isEmpty() && !b.contactId().isEmpty() && !a.sameContact(b)
            && !a.visitId().isEmpty() && !b.visitId().isEmpty() && !a.visitId().equals(b.visitId())
            && !a.measurementFor(key).isEmpty() && !b.measurementFor(key).isEmpty()
            && !a.measurementFor(key).equals(b.measurementFor(key));
    }
    /** Each saved modality gets one vote; additions in the current scan never enter its denominator. */
    private static double directional(Map<String,Integer> current,Map<String,Integer> saved) {
        double total = 0; int modalities = 0;
        for (String prefix : List.of("w:","b:")) {
            int expected = 0; double matched = 0;
            for (var e : saved.entrySet()) if (e.getKey().startsWith(prefix)) {
                expected++;
                if (current.containsKey(e.getKey())) {
                    double delta = current.get(e.getKey())-e.getValue();
                    matched += Math.exp(-delta*delta/200d);
                }
            }
            if (expected > 0) { total += matched/expected; modalities++; }
        }
        return modalities == 0 ? 0 : total/modalities;
    }
    private static Assessment inspect(SmartEngine.Frame frame,Core core) {
        Map<String,Integer> observed = new TreeMap<>();
        for (var e : frame.signals().entrySet()) if (radio(e.getKey())
                && frame.observed().getOrDefault(e.getKey(),-1L) >= 0) observed.put(e.getKey(),e.getValue());
        int wifi = 0, ble = 0, wifiShared = 0, bleShared = 0;
        for (String key : core.signals().keySet()) {
            if (key.startsWith("w:")) { wifi++; if (observed.containsKey(key)) wifiShared++; }
            if (key.startsWith("b:")) { ble++; if (observed.containsKey(key)) bleShared++; }
        }
        double similarity = directional(observed,core.signals());
        boolean near = core.signals().entrySet().stream().anyMatch(e -> near(e.getValue())
            && observed.containsKey(e.getKey()) && near(observed.get(e.getKey())));
        boolean covered = wifiShared >= Math.ceil(wifi*.8) && bleShared >= Math.ceil(ble*.8);
        // Stable BLE remains an actual constraint; many equal APs cannot hide its contradiction.
        boolean contrary = core.signals().keySet().stream().filter(key -> key.startsWith("b:"))
            .anyMatch(key -> (core.repeatedBle().contains(key) || !core.hasNearWifi()) && observed.containsKey(key)
                && Math.abs(observed.get(key)-core.signals().get(key)) > 15);
        return new Assessment(similarity,wifiShared,wifi,bleShared,ble,near && covered && !contrary && similarity >= .9,Set.of());
    }
    static double match(SmartEngine.Frame frame, SmartEngine.Sample sample) {
        return match(frame,sample,List.of(sample));
    }
    static double match(SmartEngine.Frame frame, SmartEngine.Sample sample,List<SmartEngine.Sample> history) {
        Assessment match = inspect(trialFrame(frame,frame.elapsed()),core(sample,history));
        return match.matched() ? match.similarity() : 0;
    }
    private static SmartEngine.Frame trialFrame(SmartEngine.Frame frame,long elapsed) {
        Map<String,Integer> values = new TreeMap<>(); Map<String,Long> times = new TreeMap<>(), complete = new TreeMap<>();
        frame.signals().forEach((key,value) -> {
            long at = frame.observed().getOrDefault(key,-1L);
            if (radio(key) && recentMeasurement(frame, key, elapsed)) {
                values.put(key,value); times.put(key,at);
            }
        });
        frame.completeScans().forEach((key,at) -> {
            if (at >= 0 && elapsed >= at && elapsed-at <= TRIAL_MEASUREMENT_MS
                    && frame.signals().keySet().stream().filter(radio -> radio.startsWith(key)).allMatch(values::containsKey))
                complete.put(key,at);
        });
        return new SmartEngine.Frame(values,Set.of(),elapsed,frame.hour(),times,complete);
    }
    private static Map<String,Integer> trialRadios(SmartEngine.Sample sample) {
        Map<String,Integer> saved = radios(sample.signals());
        saved.keySet().removeIf(key -> sample.identity().measurementFor(key).isEmpty());
        return saved;
    }
    /** Missing acquisition is not a negative observation of a competing place.
     * Only measured contrast, or explicit complete Wi-Fi coverage of an independently
     * established core, excludes a rival. Request completion is not that coverage. */
    private static boolean rivalPossible(SmartEngine.Frame frame, Core positive,Map<String,Integer> positiveSignals,
                                         Core rival,SmartEngine.Sample witness) {
        // Positive core selection must not prune a rival's weak shared AP. Its stronger
        // local AP may simply be outside an incomplete scan; that is still a known rival.
        boolean shared = witness.signals().keySet().stream().anyMatch(key ->
            (key.startsWith("w:") || key.startsWith("b:") && (!rival.hasNearWifi() || rival.repeatedBle().contains(key)))
                && (frame.signals().containsKey(key) && frame.observed().getOrDefault(key,-1L) >= 0
                    || positiveSignals.containsKey(key)));
        // The original Wi-Fi/BLE bridge between two known scenes also matters when
        // its modality is currently unmeasured. A Wi-Fi trial cannot hide a BLE-only
        // rival merely by dropping its own one-off copy of that common beacon.
        if (!shared) return false;
        if (rival.establishedWifi() && frame.completeScans().containsKey("w:")) {
            long expected = rival.signals().keySet().stream().filter(key -> key.startsWith("w:")).count();
            long observed = rival.signals().keySet().stream().filter(key -> key.startsWith("w:")
                && frame.signals().containsKey(key)).count();
            if (expected > 0 && observed < Math.ceil(expected*.8)) return false;
        }
        // One shared BSSID's first RSSI is not a distribution. Require two measured
        // contrasts, or a repeated BLE contrast, before dismissing a known rival.
        int contrasts = 0; boolean stableBleContrast = false;
        for (String key : positive.signals().keySet()) if (rival.signals().containsKey(key)
                && frame.signals().containsKey(key) && frame.observed().getOrDefault(key,-1L) >= 0
                && Math.abs(positive.signals().get(key)-rival.signals().get(key)) > 8
                && Math.abs(frame.signals().get(key)-positive.signals().get(key))
                    < Math.abs(frame.signals().get(key)-rival.signals().get(key))) {
            contrasts++;
            if (positive.repeatedBle().contains(key) && rival.repeatedBle().contains(key)) stableBleContrast = true;
        }
        if (contrasts >= 2 || stableBleContrast) {
            var here = new SceneFingerprint.Prototype(positive.signals(),1);
            var there = new SceneFingerprint.Prototype(rival.signals(),1);
            if (SceneFingerprint.pairMargin(frame.signals(),here,there,1,1) >= 15) return false;
        }
        return true;
    }
    public static Map<String,Assessment> assess(List<SmartEngine.Card> cards,List<SmartEngine.Sample> samples,
            SmartEngine.Frame frame,long wall) {
        return assess(cards,samples,frame,wall,frame.elapsed());
    }
    public static Map<String,Assessment> assess(List<SmartEngine.Card> cards,List<SmartEngine.Sample> samples,
            SmartEngine.Frame frame,long wall,long elapsed) {
        return assess(cards,samples,frame,wall,elapsed,java.util.function.Function.identity());
    }
    /** A restored sample may lack provable acquisition time. Its eligible projection
     * can support a trial, while its full original evidence still constrains rivals. */
    public static Map<String,Assessment> assess(List<SmartEngine.Card> cards,List<SmartEngine.Sample> samples,
            SmartEngine.Frame frame,long wall,long elapsed,
            java.util.function.Function<SmartEngine.Sample,SmartEngine.Sample> positiveProjection) {
        return assess(new RadioHistoryIndex(samples).new Query(cards,wall),frame,elapsed,positiveProjection);
    }

    static Map<String,Assessment> assess(RadioHistoryIndex.Query query,SmartEngine.Frame frame,long elapsed,
            java.util.function.Function<SmartEngine.Sample,SmartEngine.Sample> positiveProjection) {
        // No observation clock can qualify through recentMeasurement. The
        // mature classifier still evaluates the frame independently.
        if (frame.observed().isEmpty() || frame.signals().isEmpty()) return Map.of();
        SmartEngine.Frame current = trialFrame(frame,elapsed);
        if (current.signals().isEmpty()) return Map.of();
        Set<SmartEngine.Sample> liveHits = query.overlap(current.signals().keySet());
        Set<String> trialCards = new TreeSet<>();
        for (var row : liveHits) if (MemoryPolicy.trialEvidence(row)) trialCards.add(row.aid());
        if (trialCards.isEmpty()) return Map.of();
        Map<SmartEngine.Sample,Core> rivalCores = new HashMap<>();
        Map<String,Assessment> result = new TreeMap<>();
        for (String aid : trialCards) {
            Map<SmartEngine.Sample,SmartEngine.Sample> positive = new LinkedHashMap<>();
            for (var row : query.history(aid)) {
                var projected = positiveProjection.apply(row);
                if (projected != null && aid.equals(projected.aid())) positive.put(row,projected);
            }
            Map<SmartEngine.Sample,Core> positiveCores = cores(new ArrayList<>(positive.values()));
            Assessment best = null;
            for (var entry : positive.entrySet()) if (liveHits.contains(entry.getKey()) && MemoryPolicy.trialEvidence(entry.getValue())) {
                SmartEngine.Sample sample = entry.getValue();
                Core own = positiveCores.get(sample); Assessment match = inspect(current,own);
                Set<String> rivals = new TreeSet<>();
                if (match.matched()) {
                    Set<SmartEngine.Sample> hits = new LinkedHashSet<>(liveHits);
                    hits.addAll(query.overlap(entry.getKey().signals().keySet()));
                    for (var rival : hits) if (!aid.equals(rival.aid()) && !rivals.contains(rival.aid())) {
                        Core other = rivalCores.computeIfAbsent(rival,row -> core(row,query.history(row.aid())));
                        if (rivalPossible(current,own,entry.getKey().signals(),other,rival)
                                || unmeasuredOverlap(current,rival)) rivals.add(rival.aid());
                    }
                }
                match = new Assessment(match.similarity(),match.wifiShared(),match.wifiExpected(),match.bleShared(),
                    match.bleExpected(),match.matched(),rivals);
                if (best == null || match.qualified() && !best.qualified()
                        || match.qualified() == best.qualified() && match.similarity() > best.similarity()) best = match;
            }
            if (best != null) result.put(aid,best);
        }
        return Map.copyOf(result);
    }
    private static boolean unmeasuredOverlap(SmartEngine.Frame frame,SmartEngine.Sample row) {
        return row.signals().keySet().stream().anyMatch(key -> radio(key)
            && row.identity().measurementFor(key).isEmpty() && frame.signals().containsKey(key)
            && frame.observed().getOrDefault(key,-1L) >= 0);
    }

    /** A raw competing observation can constrain a mature scene before it has enough
     * independent visits to form its own prototype. It supplies no positive authority. */
    static boolean unresolvedRow(SmartEngine.Frame frame,SceneFingerprint.Prototype scene,
            SmartEngine.Sample rival,RadioHistoryIndex.Query query) {
        Map<String,Integer> signals = scene.signals();
        Set<String> repeatedBle = new HashSet<>();
        for (String key : signals.keySet()) if (key.startsWith("b:")
                && scene.featureMeasurements().getOrDefault(key,0) >= 2) repeatedBle.add(key);
        Core positive = new Core(signals,repeatedBle,signals.keySet().stream().anyMatch(k -> k.startsWith("w:")),false);
        return unmeasuredOverlap(frame,rival)
            || rivalPossible(frame,positive,signals,core(rival,query.history(rival.aid())),rival);
    }
    private static Map<SmartEngine.Sample,Core> cores(List<SmartEngine.Sample> samples) {
        Map<String,List<SmartEngine.Sample>> byAid = new HashMap<>();
        Map<SmartEngine.Sample,Map<String,Integer>> wifiBySample = new HashMap<>();
        for (SmartEngine.Sample sample : samples) {
            byAid.computeIfAbsent(sample.aid(),key -> new ArrayList<>()).add(sample);
            wifiBySample.put(sample,nearWifi(sample));
        }
        Map<SmartEngine.Sample,Core> result = new LinkedHashMap<>();
        for (SmartEngine.Sample sample : samples) result.put(sample,core(sample,byAid.get(sample.aid()),wifiBySample));
        return result;
    }
    public static SmartEngine.Decision choose(List<SmartEngine.Card> cards, List<SmartEngine.Sample> samples,
            SmartEngine.Frame frame, String current, long wall, List<SmartEngine.Rank> original) {
        return choose(assess(cards,samples,frame,wall),current,original);
    }
    static SmartEngine.Decision choose(Map<String,Assessment> matches,String current,List<SmartEngine.Rank> original) {
        List<String> winners = matches.entrySet().stream().filter(e -> e.getValue().qualified()).map(Map.Entry::getKey)
            .collect(java.util.stream.Collectors.toList());
        if (winners.size()!=1) return null;
        String aid=winners.get(0), reason="已记录交互的现场关联；再次重试可纠正（非门控确认）；"+matches.get(aid).reason();
        List<SmartEngine.Rank> ranks=new ArrayList<>();
        for (SmartEngine.Rank rank:original) ranks.add(aid.equals(rank.aid()) ? new SmartEngine.Rank(aid,75,reason) : rank);
        ranks.sort(Comparator.comparingDouble(SmartEngine.Rank::score).reversed().thenComparing(SmartEngine.Rank::aid));
        return new SmartEngine.Decision(aid,!aid.equals(current),reason,ranks,SmartEngine.Readiness.TRIAL);
    }
    private ContinuationLearning() {}
}
