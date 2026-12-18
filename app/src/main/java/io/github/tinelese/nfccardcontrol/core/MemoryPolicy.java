package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Retention is separate from current eligibility. Wall-clock anomalies never erase known history. */
public final class MemoryPolicy {
    public static final long OBSERVATION_MS = 7L * 86400000;
    public static final long ACTIVE_MS = 30L * 86400000;
    public enum State { ACTIVE, DORMANT, WEAK, EXPIRED }

    public static boolean established(SmartEngine.Sample sample) {
        return sample.identity().supportsMatureSupport() && (!sample.inferred() || sample.settled());
    }
    /** Trial use is a property of a weak sample, never a replacement for its real source.
     * A first quiet PASSIVE acquisition keeps its independent provenance for later corroboration. */
    public static boolean trialEvidence(SmartEngine.Sample sample) {
        if (sample == null || established(sample)) return false;
        EvidenceIdentity identity = sample.identity();
        boolean source = identity.supportsTrialObservation()
            || identity.origin() == EvidenceIdentity.Origin.PASSIVE && identity.supportsMatureSupport()
                && sample.inferred() && !sample.directed() && !sample.settled();
        if (!source) return false;
        for (var feature : sample.signals().entrySet()) {
            String key = feature.getKey();
            if ((key.startsWith("w:") || key.startsWith("b:")) && feature.getValue() >= -75
                    && feature.getValue() < 0 && !identity.measurementFor(key).isEmpty()) return true;
        }
        return false;
    }
    public static boolean calibrationTarget(SmartEngine.Sample sample) {
        return sample.identity().supportsCalibrationLabel() && (!sample.inferred() || sample.directed());
    }
    public static boolean calibrationTarget(SmartEngine.Sample sample, long wall) {
        return usable(sample, wall) && calibrationTarget(sample);
    }
    public static boolean validSignals(Map<String,Integer> signals) {
        if (signals == null || signals.isEmpty()) return false;
        boolean informative = false;
        for (var entry : signals.entrySet()) {
            String key = entry.getKey(); Integer value = entry.getValue();
            if (key == null || key.length() <= 2 || value == null) return false;
            if (key.startsWith("w:") || key.startsWith("b:") || key.startsWith("r:")) {
                // The collector admits negative dBm; 0 / positive values are unavailable readings.
                if (value < -127 || value >= 0) return false;
                informative = true;
            }
        }
        return informative;
    }
    public static State state(SmartEngine.Sample sample, long wall) {
        if (!validSignals(sample.signals()) || sample.time() < 0) return State.EXPIRED;
        // A future timestamp cannot turn an unconfirmed row into dormant learned knowledge.
        if (wall < sample.time()) return established(sample) ? State.DORMANT : State.WEAK;
        if (established(sample)) return wall - sample.time() <= ACTIVE_MS ? State.ACTIVE : State.DORMANT;
        long seen=sample.identity().supportsTrialObservation() || trialEvidence(sample) ? sample.lastSeen() : sample.time();
        if(seen<sample.time() || seen>wall) return State.WEAK;
        return wall - seen <= OBSERVATION_MS ? State.WEAK : State.EXPIRED;
    }
    public static boolean usable(SmartEngine.Sample sample, long wall) {
        return (sample.identity().supportsMatureSupport() || sample.identity().supportsTrialObservation())
            && wall >= sample.time() && sample.time() >= 0 && sample.lastSeen()>=sample.time()
            && (established(sample) || wall>=sample.lastSeen()) && state(sample, wall) != State.EXPIRED;
    }
    /** Availability only; apply provenance and measured scene uncertainty once in the classifier. */
    public static double weight(SmartEngine.Sample sample, long wall) { return usable(sample, wall) ? 1 : 0; }
    public static boolean retain(SmartEngine.Sample sample, long wall) {
        // Calendar age controls admission above. Legal history is reclaimed only under bounded capacity pressure.
        return validSignals(sample.signals()) && sample.time() >= 0;
    }
    /** A wall jump must not destroy legal observations; queues apply their own capacity bounds. */
    public static boolean retainObservation(long observedWall, long wall) {
        return observedWall >= 0;
    }
    public static boolean observationActive(long observedWall, long wall) {
        return observedWall >= 0 && wall >= observedWall && wall - observedWall <= OBSERVATION_MS;
    }
    public static boolean observationExpired(long observedWall, long wall) {
        return observedWall >= 0 && wall >= observedWall && wall - observedWall > OBSERVATION_MS;
    }
    /** Rename one observed entity, without creating a measurement, vote or timestamp. */
    public static SmartEngine.Frame remapFrame(SmartEngine.Frame frame, Map<String,String> aliases) {
        if (aliases == null || aliases.isEmpty()) return frame;
        if (Collections.disjoint(aliases.keySet(), frame.signals().keySet())
                && frame.signals().keySet().containsAll(frame.observed().keySet())) return frame;
        Map<String,Integer> values = new TreeMap<>(); Map<String,Long> times = new TreeMap<>();
        Map<String,Long> selectedTimes = new TreeMap<>();
        for (var entry : new TreeMap<>(frame.signals()).entrySet()) {
            String key = canonical(entry.getKey(), aliases);
            long observed = frame.observed().getOrDefault(entry.getKey(), frame.elapsed());
            if (!values.containsKey(key) || observed > selectedTimes.get(key)
                    || observed == selectedTimes.get(key) && key.equals(entry.getKey())) {
                values.put(key, entry.getValue()); selectedTimes.put(key, observed);
                // Samples restored into the daily queue have elapsed=-1 and no
                // per-feature clocks. Keep missing clocks missing; the fallback
                // above chooses a collision winner, it is not a new observation.
                if (frame.observed().containsKey(entry.getKey())) times.put(key, frame.observed().get(entry.getKey()));
                else times.remove(key);
            }
        }
        return new SmartEngine.Frame(values, frame.near(), frame.elapsed(), frame.hour(), times, frame.completeScans());
    }
    /** Keep each remapped feature's original measurement aligned with the value selected by remapFrame. */
    public static EvidenceIdentity remapIdentity(EvidenceIdentity identity, SmartEngine.Frame frame, Map<String,String> aliases) {
        if (aliases == null || aliases.isEmpty() || identity.featureMeasurements().isEmpty()) return identity;
        Set<String> measured = identity.featureMeasurements().keySet();
        if (Collections.disjoint(aliases.keySet(), measured) && measured.containsAll(frame.signals().keySet())) return identity;
        Map<String,String> measurements = new TreeMap<>();
        for (var entry : new TreeMap<>(identity.featureMeasurements()).entrySet()) {
            String key = canonical(entry.getKey(), aliases);
            if (!measurements.containsKey(key) || key.equals(entry.getKey())) measurements.put(key, entry.getValue());
        }
        Map<String,Long> times = new TreeMap<>();
        for (String original : new TreeSet<>(frame.signals().keySet())) {
            String key = canonical(original, aliases);
            long observed = frame.observed().getOrDefault(original, frame.elapsed());
            if (!times.containsKey(key) || observed > times.get(key) || observed == times.get(key) && key.equals(original)) {
                times.put(key, observed); measurements.put(key, identity.measurementFor(original));
            }
        }
        return identity.withMeasurements(measurements);
    }
    public static Map<String,Integer> remapSignals(Map<String,Integer> signals, Map<String,String> aliases) {
        if (aliases == null || aliases.isEmpty()) return signals;
        if (Collections.disjoint(aliases.keySet(), signals.keySet())) return Map.copyOf(signals);
        Map<String,Integer> result = new TreeMap<>();
        for (var entry : new TreeMap<>(signals).entrySet()) {
            String key = canonical(entry.getKey(), aliases);
            if (!result.containsKey(key) || key.equals(entry.getKey())) result.put(key, entry.getValue());
        }
        return Map.copyOf(result);
    }
    private static String canonical(String key, Map<String,String> aliases) {
        if (key == null || key.length() <= 2 || !aliases.containsKey(key)) return key;
        Set<String> seen = new HashSet<>(); String current = key;
        while (aliases.containsKey(current)) {
            if (!seen.add(current) || seen.size() > 32) return key;
            String next = aliases.get(current);
            if (next == null || next.length() <= 2 || !next.regionMatches(0, key, 0, 2)) return key;
            if (next.equals(current)) return current;
            current = next;
        }
        return current;
    }
    public record Counts(long active, long dormant, long weak, long expired) {}
    public static Counts counts(Iterable<SmartEngine.Sample> samples, long wall) {
        long active = 0, dormant = 0, weak = 0, expired = 0;
        for (var sample : samples) {
            switch (state(sample, wall)) {
                case ACTIVE -> active++;
                case DORMANT -> dormant++;
                case WEAK -> weak++;
                case EXPIRED -> expired++;
            }
        }
        return new Counts(active, dormant, weak, expired);
    }
    private MemoryPolicy() {}
}
