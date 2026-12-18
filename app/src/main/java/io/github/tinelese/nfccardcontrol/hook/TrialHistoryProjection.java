package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.ContinuationLearning;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.HashSet;

/** Read-only trial view. Sample storage has no radio clocks, so only its own original
 * acquisition can prove positive support. Unverified originals remain rival evidence. */
final class TrialHistoryProjection {
    static SmartEngine.Sample positive(SmartEngine.Sample sample, List<ObservationLedger.Visit> visits) {
        if (sample == null || visits == null) return null;
        ObservationLedger.Visit original = null;
        for (ObservationLedger.Visit visit : visits) {
            if (!sample.aid().equals(visit.aid()) || sample.time() != visit.learningWall()
                    || !sameAcquisition(sample.identity(),visit.learningIdentity())) continue;
            // Ambiguous ownership must not select whichever saved clock happens to pass.
            if (original != null || !visit.isActive() || visit.referenceRevoked()) return null;
            original = visit;
        }
        if (original == null) return null;
        SmartEngine.Frame frame = original.learningFrame();
        EvidenceIdentity identity = original.learningIdentity();
        if (sample.hour() != frame.hour() || frame.elapsed() < 0) return null;
        Map<String,Long> clocks = new TreeMap<>();
        Set<String> renamedSources = null;
        for (var feature : sample.signals().entrySet()) {
            String key = feature.getKey();
            String source = sourceKey(sample,original,key);
            if (source == null
                    || !feature.getValue().equals(frame.signals().get(source))
                    || !sample.identity().measurementFor(key).equals(identity.measurementFor(source))) return null;
            if (!source.equals(key)) {
                if (sample.signals().containsKey(source)) return null;
                if (renamedSources == null) renamedSources = new HashSet<>();
                if (!renamedSources.add(source)) return null;
            }
            if (frame.observed().containsKey(source)) clocks.put(key,frame.observed().get(source));
        }
        // Restrict the archive to this exact sample/capsule subset. An adjacent radio
        // in the same Visit may never repair a missing signal or measurement in Sample.
        SmartEngine.Frame subset = new SmartEngine.Frame(sample.signals(),Set.of(),frame.elapsed(),sample.hour(),clocks);
        if (!ContinuationLearning.measured(subset,sample.identity(),frame.elapsed())) return null;
        SmartEngine.Frame radios = ContinuationLearning.radios(subset,sample.identity(),frame.elapsed());
        Map<String,String> measurements = new TreeMap<>();
        for (String key : radios.signals().keySet()) measurements.put(key,sample.identity().measurementFor(key));
        return new SmartEngine.Sample(sample.aid(),radios.signals(),sample.hour(),sample.time(),sample.inferred(),
            sample.directed(),sample.settled(),sample.identity().withMeasurements(measurements),sample.lastSeen());
    }

    /** The archive's saved sample is remapped by ObservationLedger together with the model,
     * while its original frame stays immutable. That saved key/value/measurement proves a
     * published BLE rename; measurement equality alone cannot authorize a new feature key.
     * Resolve only one exact original acquisition. Shared IDs/RSSI remain ambiguous.
     */
    private static String sourceKey(SmartEngine.Sample sample, ObservationLedger.Visit original, String key) {
        SmartEngine.Frame frame = original.learningFrame();
        if (frame.signals().containsKey(key)) return key;
        String measurement = sample.identity().measurementFor(key);
        if (!key.startsWith("b:") || measurement.isEmpty()) return null;
        boolean archived = false;
        for (SmartEngine.Sample saved : original.samples()) {
            if (saved.time() == sample.time() && saved.hour() == sample.hour()
                    && sameAcquisition(saved.identity(),sample.identity())
                    && sample.signals().get(key).equals(saved.signals().get(key))
                    && measurement.equals(saved.identity().measurementFor(key))) { archived = true; break; }
        }
        if (!archived) return null;
        String source = null;
        for (var feature : frame.signals().entrySet()) {
            if (!feature.getKey().startsWith("b:") || !feature.getValue().equals(sample.signals().get(key))
                    || !measurement.equals(original.learningIdentity().measurementFor(feature.getKey()))) continue;
            if (source != null) return null;
            source = feature.getKey();
        }
        return source;
    }

    private static boolean sameAcquisition(EvidenceIdentity sample, EvidenceIdentity original) {
        return sample.sameContact(original) && !sample.visitId().isEmpty() && sample.visitId().equals(original.visitId())
            && sample.sameMeasurement(original) && sample.selectionEpisodeId().equals(original.selectionEpisodeId())
            && sample.origin() == original.origin() && sample.referenceId().equals(original.referenceId());
    }

    private TrialHistoryProjection() {}
}
