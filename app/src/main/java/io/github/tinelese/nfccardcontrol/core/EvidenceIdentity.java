package io.github.tinelese.nfccardcontrol.core;

import java.util.Map;

/** Local provenance. Contact, visit and measurement are different units of evidence. */
public record EvidenceIdentity(String contactId, String visitId, String measurementId,
                               String selectionEpisodeId, Origin origin, Map<String,String> featureMeasurements,
                               String referenceId) {
    public enum Origin { PASSIVE, MANUAL, MODEL, EXPLORATION, NATIVE_RESULT, UNATTRIBUTED, READER_REFERENCE, ASSOCIATION }

    public EvidenceIdentity(String contactId, String visitId, String measurementId, String selectionEpisodeId, Origin origin) {
        this(contactId, visitId, measurementId, selectionEpisodeId, origin, Map.of(), "");
    }
    public EvidenceIdentity(String contactId, String visitId, String measurementId, String selectionEpisodeId,
                            Origin origin, Map<String,String> featureMeasurements) {
        this(contactId, visitId, measurementId, selectionEpisodeId, origin, featureMeasurements, "");
    }

    public EvidenceIdentity {
        contactId = clean(contactId); visitId = clean(visitId); measurementId = clean(measurementId);
        selectionEpisodeId = clean(selectionEpisodeId); referenceId = clean(referenceId);
        if (origin == null) origin = Origin.UNATTRIBUTED;
        featureMeasurements = featureMeasurements == null ? Map.of() : Map.copyOf(featureMeasurements);
    }
    public static EvidenceIdentity unknown() { return new EvidenceIdentity("", "", "", "", Origin.UNATTRIBUTED); }
    public boolean allowsObservation() { return true; }
    /** Repetition of our own model/exploration action never creates independent target evidence. */
    public boolean supportsMatureSupport() {
        if (contactId.isEmpty() || !hasIndependentIdentity()) return false;
        if (origin == Origin.READER_REFERENCE)
            return !referenceId.isEmpty() && !contactId.isEmpty() && !visitId.isEmpty() && !measurementId.isEmpty();
        return origin != Origin.MODEL && origin != Origin.EXPLORATION && origin != Origin.UNATTRIBUTED
            && origin != Origin.ASSOCIATION;
    }
    public boolean supportsTrialObservation() { return origin == Origin.ASSOCIATION
        && !contactId.isEmpty() && !visitId.isEmpty() && !measurementId.isEmpty() && !featureMeasurements.isEmpty(); }
    /** This qualifies the source only; the calibration caller must still bind an explicit frozen feedback target. */
    public boolean supportsCalibrationLabel() {
        return (origin == Origin.MANUAL || origin == Origin.NATIVE_RESULT)
            && !contactId.isEmpty() && hasIndependentIdentity();
    }
    public int qualityRank() {
        return switch (origin) {
            case NATIVE_RESULT -> 6;
            case MANUAL -> 5;
            case READER_REFERENCE -> 4;
            case PASSIVE -> 3;
            case EXPLORATION, ASSOCIATION -> 1;
            case MODEL, UNATTRIBUTED -> 0;
        };
    }
    /** An explicit target is independent of the action which originally selected this card. */
    public boolean hasExplicitTarget() { return origin == Origin.MANUAL || origin == Origin.NATIVE_RESULT; }
    public boolean hasIndependentIdentity() {
        return !measurementId.isEmpty() && (!visitId.isEmpty() || hasExplicitTarget() && !contactId.isEmpty());
    }
    public String visitKey() {
        if (!hasIndependentIdentity()) return "";
        // Preserve the causal episode as metadata; it cannot collapse later external target feedback.
        if (hasExplicitTarget() || origin == Origin.READER_REFERENCE)
            return !visitId.isEmpty() ? "visit:" + visitId : "contact:" + contactId;
        return selectionEpisodeId.isEmpty() ? "visit:" + visitId : "episode:" + selectionEpisodeId;
    }
    public String measurementKey() { return hasIndependentIdentity() ? measurementId : ""; }
    /** Each feature requires its own acquisition identity; packet identity is not a radio measurement. */
    public String measurementFor(String key) {
        if (key == null) return "";
        return featureMeasurements.getOrDefault(key, "");
    }
    public EvidenceIdentity withMeasurements(Map<String,String> values) {
        return new EvidenceIdentity(contactId, visitId, measurementId, selectionEpisodeId, origin, values, referenceId);
    }
    public EvidenceIdentity withOrigin(Origin value) {
        return new EvidenceIdentity(contactId, visitId, measurementId, selectionEpisodeId, value, featureMeasurements,
            value == Origin.READER_REFERENCE ? referenceId : "");
    }
    /** Borrow a target only from an independently labelled reader template; never change selection state. */
    public EvidenceIdentity withReaderReference(String reference) {
        return new EvidenceIdentity(contactId, visitId, measurementId, selectionEpisodeId,
            Origin.READER_REFERENCE, featureMeasurements, reference);
    }
    /** Upgrade provenance without replacing the original frozen acquisition or contact. */
    public EvidenceIdentity withSource(EvidenceIdentity source) {
        return new EvidenceIdentity(contactId, visitId, measurementId, selectionEpisodeId,
            source.origin(), featureMeasurements, source.origin() == Origin.READER_REFERENCE ? source.referenceId() : "");
    }
    public boolean sameContact(EvidenceIdentity other) {
        return other != null && !contactId.isEmpty() && contactId.equals(other.contactId());
    }
    public boolean sameMeasurement(EvidenceIdentity other) {
        return other != null && !measurementId.isEmpty() && measurementId.equals(other.measurementId());
    }
    private static String clean(String value) { return value == null ? "" : value; }
}
