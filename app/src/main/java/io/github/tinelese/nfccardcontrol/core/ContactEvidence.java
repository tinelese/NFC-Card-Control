package io.github.tinelese.nfccardcontrol.core;

import java.util.Map;

/** A separate acquisition made after HCI, while the same target stage was still present. */
public record ContactEvidence(long from, long hci, long wall, String collectorSession, long readAt,
                              Map<String,Long> received, SmartEngine.Frame frame,
                              EvidenceIdentity identity, Map<String,Map<String,String>> rawDetails,
                              boolean usedForLearning, int rawBudgetOmitted) {
    public static final long MAX_AFTER_HCI_MS = 2500;
    /** Actual broker delivery deadline; processing and acquisition have separate bounds. */
    public static final long MAX_DELIVERY_MS = 6500;
    public static final long MAX_PROCESSING_DELAY_MS = 500;
    public static final long MAX_READ_MS = MAX_DELIVERY_MS + MAX_PROCESSING_DELAY_MS;
    public ContactEvidence {
        if (from < 0 || hci < from || frame == null || frame.elapsed() <= hci
                || frame.elapsed() - hci > MAX_AFTER_HCI_MS || wall < frame.elapsed() - hci
                || identity == null || identity.contactId().isEmpty() || identity.visitId().isEmpty()
                || identity.measurementId().isEmpty() || frame.signals().isEmpty()
                || collectorSession == null || collectorSession.isBlank() || collectorSession.length() > 256
                || readAt < frame.elapsed() || readAt - hci > MAX_READ_MS || received == null
                || !received.keySet().equals(frame.signals().keySet())
                || !frame.near().isEmpty() || !frame.completeScans().isEmpty() || rawBudgetOmitted < 0
                || !frame.observed().keySet().equals(frame.signals().keySet())
                || !identity.featureMeasurements().keySet().equals(frame.signals().keySet()))
            throw new IllegalArgumentException("Incomplete contact acquisition");
        for (String key : frame.signals().keySet()) {
            long sampled = frame.observed().get(key);
            if (!(key.startsWith("w:") || key.startsWith("b:") || key.startsWith("t:") || key.startsWith("c:"))
                    || (key.startsWith("t:") ? !RadioIdentity.validCellDbm(frame.signals().get(key))
                        : frame.signals().get(key) < -127 || frame.signals().get(key) >= 0)
                    || sampled <= hci || sampled > frame.elapsed() || identity.measurementFor(key).isEmpty()
                    || received.get(key) < sampled || received.get(key) > readAt || received.get(key) - hci > MAX_DELIVERY_MS)
                throw new IllegalArgumentException("Contact measurement outside its target stage");
        }
        if (rawDetails.containsKey(ObservationLedger.LOCATION_RAW_KEY))
            throw new IllegalArgumentException("Contact acquisition cannot borrow a later location");
        received = Map.copyOf(received); rawDetails = ObservationLedger.freezeRawDetails(frame, rawDetails);
        if (usedForLearning && (identity.origin() != EvidenceIdentity.Origin.ASSOCIATION
                || !ContinuationLearning.measured(frame, identity)))
            throw new IllegalArgumentException("Only a qualified weak association can use contact evidence");
    }
    public ContactEvidence withoutRawDetails() {
        return new ContactEvidence(from, hci, wall, collectorSession, readAt, received, frame, identity, Map.of(), usedForLearning, rawBudgetOmitted);
    }
}
