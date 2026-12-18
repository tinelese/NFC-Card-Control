package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Bounded learning history. Its original radio identifiers and acquisition clocks are immutable. */
public final class ObservationLedger {
    public static final int MAX_VISITS = 120, MAX_SAMPLE_SNAPSHOTS = 1;
    public static final long HISTORY_MS = 30L * 86400000;
    public static final int MAX_RAW_FEATURES = 128, MAX_RAW_FIELDS = 24, MAX_RAW_KEY_CHARS = 256;
    public static final int MAX_RAW_FIELD_NAME_CHARS = 64, MAX_RAW_VALUE_CHARS = 1024, MAX_RAW_FEATURE_CHARS = 2048;
    /** One archived fix, deliberately outside classifier signals and per-feature measurement identities. */
    public static final String LOCATION_RAW_KEY = "location:fix";
    public static final long LOCATION_MAX_AGE_MS = 90000, LOCATION_MAX_DELIVERY_DELAY_MS = 3500;
    private static final Set<String> LOCATION_FIELDS = Set.of("latitude", "longitude", "accuracy", "provider",
        "sampledElapsedNanos", "receivedElapsed", "isMock");
    public static final int MAX_RAW_JSON_BYTES = 32 * 1024;
    public static final int MAX_RAW_HISTORY_JSON_BYTES = 1024 * 1024;
    public static final int MAX_REFERENCE_PERMISSIONS = 240;
    public enum State { ACTIVE, REVOKED, CONFLICT }
    public record Visit(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted,
                        EvidenceIdentity identity, String recordId, State state, String reason, long changedAt,
                        long revision, EvidenceIdentity evidenceIdentity, List<SmartEngine.Sample> samples, boolean referenceRevoked,
                        Map<String,Map<String,String>> rawDetails, ContactEvidence contactEvidence,
                        int rawBudgetOmitted, int rawHistoryOmitted) {
        public Visit(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted,
                     EvidenceIdentity identity, String recordId, State state, String reason, long changedAt,
                     long revision, EvidenceIdentity evidenceIdentity, List<SmartEngine.Sample> samples, boolean referenceRevoked,
                     Map<String,Map<String,String>> rawDetails) {
            this(id, aid, frame, wall, predicted, trusted, identity, recordId, state, reason, changedAt, revision,
                evidenceIdentity, samples, referenceRevoked, rawDetails, null, 0, 0);
        }
        public Visit(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted) {
            this(id, aid, frame, wall, predicted, trusted, EvidenceIdentity.unknown());
        }
        public Visit(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted,
                     EvidenceIdentity identity) {
            this(id, aid, frame, wall, predicted, trusted, identity, Map.of());
        }
        public Visit(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted,
                     EvidenceIdentity identity, Map<String,Map<String,String>> rawDetails) {
            this(id, aid, frame, wall, predicted, trusted, identity, UUID.randomUUID().toString(), State.ACTIVE,
                "已记录现场观察", wall, 0, identity, List.of(), false, rawDetails);
        }
        public Visit {
            Objects.requireNonNull(id); Objects.requireNonNull(aid); Objects.requireNonNull(frame);
            if (identity == null) identity = EvidenceIdentity.unknown();
            if (evidenceIdentity == null) evidenceIdentity = identity;
            if (recordId == null || recordId.isBlank() || state == null || reason == null || reason.isBlank()
                    || wall < 0 || changedAt < 0 || revision < 0 || rawBudgetOmitted < 0 || rawHistoryOmitted < 0)
                throw new IllegalArgumentException("Invalid learning history");
            if (!sameAcquisition(identity, evidenceIdentity) || evidenceIdentity.qualityRank() < identity.qualityRank())
                throw new IllegalArgumentException("Feedback changed the acquisition identity");
            if (referenceRevoked && (state == State.ACTIVE || evidenceIdentity.origin() != EvidenceIdentity.Origin.READER_REFERENCE))
                throw new IllegalArgumentException("Revoked reference cannot be active");
            rawDetails = freezeRawDetails(frame, rawDetails);
            if (contactEvidence != null && (contactEvidence.hci() != frame.elapsed()
                    || contactEvidence.wall() - wall != contactEvidence.frame().elapsed() - frame.elapsed()
                    || !sameStage(identity, contactEvidence.identity())
                    || contactEvidence.usedForLearning() && (predicted || identity.origin() == EvidenceIdentity.Origin.MODEL)))
                throw new IllegalArgumentException("Contact acquisition does not belong to this HCI");
            samples = List.copyOf(samples);
            if (samples.size() > MAX_SAMPLE_SNAPSHOTS) throw new IllegalArgumentException("Too many historical samples");
            Set<String> measurements = new HashSet<>();
            for (SmartEngine.Sample sample : samples) {
                EvidenceIdentity acquisition = ObservationLedger.learningIdentity(identity, evidenceIdentity, contactEvidence);
                long sampleWall = contactEvidence != null && contactEvidence.usedForLearning() ? contactEvidence.wall() : wall;
                if (!matches(aid, acquisition, sample) || sample.time() != sampleWall
                        || !sameSource(sample.identity(), acquisition)
                        || !measurements.add(sample.identity().measurementId()))
                    throw new IllegalArgumentException("Historical sample is not this acquisition");
            }
        }
        public boolean isActive() { return state == State.ACTIVE; }
        public EvidenceIdentity learningIdentity() { return ObservationLedger.learningIdentity(identity, evidenceIdentity, contactEvidence); }
        public SmartEngine.Frame learningFrame() { return contactEvidence != null && contactEvidence.usedForLearning() ? contactEvidence.frame() : frame; }
        public long learningWall() { return contactEvidence != null && contactEvidence.usedForLearning() ? contactEvidence.wall() : wall; }
        public boolean owns(EvidenceIdentity candidate, long candidateWall) {
            return candidateWall == learningWall() && learningIdentity().sameContact(candidate) && learningIdentity().sameMeasurement(candidate);
        }
    }
    private static boolean sameStage(EvidenceIdentity a, EvidenceIdentity b) {
        return a.sameContact(b) && a.visitId().equals(b.visitId()) && a.selectionEpisodeId().equals(b.selectionEpisodeId());
    }
    private static EvidenceIdentity learningIdentity(EvidenceIdentity original, EvidenceIdentity effective, ContactEvidence contact) {
        if (contact == null || !contact.usedForLearning()) return effective;
        return effective.qualityRank() > contact.identity().qualityRank() ? contact.identity().withSource(effective) : contact.identity();
    }
    public final List<Visit> visits = new ArrayList<>();
    private record Reference(String aid, String id) {}
    private final Map<Reference,Long> revokedReferences = new LinkedHashMap<>();
    private final Set<Reference> allowedReferences = new LinkedHashSet<>();
    private static final String REFERENCE_UNAVAILABLE_REASON = "来源读卡器关联当前不可用，需要重新复核";
    private boolean referencePermissionsKnown;
    private boolean referencePermissionsSuspended = true;
    private long rawBudgetOmittedRecords, rawBudgetOmittedRows;
    /** The required empty rawDetails objects are base metadata, so only bytes beyond {} use this budget. */
    public record RawHistoryBudget(long usedBytes, int limitBytes, long omittedRecords, long omittedRows) {}
    public RawHistoryBudget rawHistoryBudget() {
        return new RawHistoryBudget(rawHistoryBytes(), MAX_RAW_HISTORY_JSON_BYTES, rawBudgetOmittedRecords, rawBudgetOmittedRows);
    }
    private long rawHistoryBytes() {
        long bytes = 0;
        for (Visit visit : visits) {
            bytes += rawDetailsJsonBytes(visit.frame(), visit.rawDetails()) - 2;
            if (visit.contactEvidence() != null) bytes += rawDetailsJsonBytes(visit.contactEvidence().frame(), visit.contactEvidence().rawDetails()) - 2;
        }
        return bytes;
    }

    public Visit record(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted) {
        return record(id, aid, frame, wall, predicted, trusted, EvidenceIdentity.unknown());
    }
    /** Returning an inactive row (or null for a revoked source) means callers must not train from this delivery. */
    public Visit record(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted,
                        EvidenceIdentity identity) {
        return record(id, aid, frame, wall, predicted, trusted, identity, Map.of());
    }
    /** Raw details belong to this exact frozen frame. Invalid payloads fail before any ledger mutation. */
    public Visit record(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted,
                        EvidenceIdentity identity, Map<String,Map<String,String>> rawDetails) {
        return record(id, aid, frame, wall, predicted, trusted, identity, rawDetails, null, 0);
    }
    public Visit record(String id, String aid, SmartEngine.Frame frame, long wall, boolean predicted, boolean trusted,
                        EvidenceIdentity identity, Map<String,Map<String,String>> rawDetails, ContactEvidence contact, int rawBudgetOmitted) {
        if (identity == null) identity = EvidenceIdentity.unknown();
        Visit created = new Visit(id, aid, frame, wall, predicted, trusted, identity, UUID.randomUUID().toString(), State.ACTIVE,
            "已记录现场观察", wall, 0, identity, List.of(), false, rawDetails, contact, rawBudgetOmitted, 0);
        trim(wall);
        for (int i = 0; i < visits.size(); i++) {
            Visit previous = visits.get(i);
            if (!previous.aid().equals(aid) || !sameMeasurementSlot(previous, id, identity)) continue;
            // A repeated delivery cannot undo an explicit/automatic withdrawal, even with a stronger origin.
            if (!previous.isActive()) return previous;
            if (referenceRevoked(aid, identity)) return null;
            EvidenceIdentity effective = identity.qualityRank() >= previous.evidenceIdentity().qualityRank()
                ? previous.evidenceIdentity().withSource(identity) : previous.evidenceIdentity();
            boolean nextTrusted = previous.trusted() || trusted;
            boolean nextPredicted = previous.predicted() && predicted;
            if (effective.equals(previous.evidenceIdentity()) && nextTrusted == previous.trusted()
                    && nextPredicted == previous.predicted()) return previous;
            Visit updated = copy(previous, nextPredicted, nextTrusted, State.ACTIVE, "目标反馈已更新", wall,
                effective, previous.samples());
            visits.set(i, updated); return updated;
        }
        if (referenceRevoked(aid, identity) || withdrawnReferenceContact(aid, identity)) return null;
        // One selected attempt can report another target. Preserve the earlier target as withdrawn history.
        for (int i = 0; i < visits.size(); i++) {
            Visit previous = visits.get(i);
            if (previous.isActive() && previous.id().equals(id) && !previous.aid().equals(aid))
                visits.set(i, changed(previous, State.REVOKED, "同次感应已改用另一张卡", wall));
        }
        visits.add(created); trim(wall);
        // Apply ordinary age/capacity retention first. Never rewrite an existing record's frozen raw facts.
        int admitted = visits.indexOf(created);
        int rawRows = created.rawDetails().size() + (contact == null ? 0 : contact.rawDetails().size());
        if (admitted >= 0 && rawRows > 0 && rawHistoryBytes() > MAX_RAW_HISTORY_JSON_BYTES) {
            if (rawBudgetOmittedRecords < Long.MAX_VALUE) rawBudgetOmittedRecords++;
            rawBudgetOmittedRows = Math.min(Long.MAX_VALUE - rawRows, rawBudgetOmittedRows) + rawRows;
            created = new Visit(created.id(), created.aid(), created.frame(), created.wall(), created.predicted(), created.trusted(),
                created.identity(), created.recordId(), created.state(), created.reason(), created.changedAt(), created.revision(),
                created.evidenceIdentity(), created.samples(), created.referenceRevoked(), Map.of(),
                contact == null ? null : contact.withoutRawDetails(), created.rawBudgetOmitted(), rawRows);
            visits.set(admitted, created);
        }
        return created;
    }
    public record RawDetailsFit(Map<String,Map<String,String>> details, int invalidRows, int omittedRows, int jsonBytes) {}
    private record FrozenRawRow(Map<String,String> fields, int jsonBytes) {}

    private static final RawDetailsFit EMPTY_RAW = new RawDetailsFit(Map.of(), 0, 0, 2);

    /** Only constructed from privately owned, deeply validated rows. Frame identity binds acquisition clocks. */
    private static final class FrozenDetails extends AbstractMap<String,Map<String,String>> {
        private final SmartEngine.Frame frame;
        private final Map<String,Map<String,String>> rows;
        private final int jsonBytes;

        FrozenDetails(SmartEngine.Frame frame, Map<String,Map<String,String>> rows, int jsonBytes) {
            this.frame = frame;
            this.rows = Collections.unmodifiableMap(rows);
            this.jsonBytes = jsonBytes;
        }

        @Override public Set<Entry<String,Map<String,String>>> entrySet() { return rows.entrySet(); }
        @Override public Map<String,String> get(Object key) { return rows.get(key); }
        @Override public boolean containsKey(Object key) { return rows.containsKey(key); }
        @Override public int size() { return rows.size(); }
    }

    /** Deep-copy bounded original fields without truncating or normalizing their values. */
    public static Map<String,Map<String,String>> freezeRawDetails(SmartEngine.Frame frame, Map<String,Map<String,String>> rawDetails) {
        if (rawDetails instanceof FrozenDetails frozen && frozen.frame == frame) return frozen;
        return validateRawDetails(frame, rawDetails).details();
    }
    /** Exact UTF-8 size of the compact Android JSONObject representation, including braces and separators. */
    public static int rawDetailsJsonBytes(SmartEngine.Frame frame, Map<String,Map<String,String>> rawDetails) {
        if (rawDetails instanceof FrozenDetails frozen && frozen.frame == frame) return frozen.jsonBytes;
        return validateRawDetails(frame, rawDetails).jsonBytes();
    }
    private static RawDetailsFit validateRawDetails(SmartEngine.Frame frame, Map<String,Map<String,String>> rawDetails) {
        if (frame == null || rawDetails == null) throw new IllegalArgumentException("Missing frozen frame or raw details");
        if (rawDetails.isEmpty()) return EMPTY_RAW;
        if (rawDetails.size() > MAX_RAW_FEATURES) throw new IllegalArgumentException("Raw details exceed 128 feature entries");
        Map<String,Map<String,String>> frozen = new LinkedHashMap<>(); int bytes = 2;
        for (var entry : rawDetails.entrySet()) {
            FrozenRawRow row = validateRawRow(frame, entry.getKey(), entry.getValue());
            bytes += rawEntryBytes(entry.getKey(), row, !frozen.isEmpty());
            if (bytes > MAX_RAW_JSON_BYTES) throw new IllegalArgumentException("Raw details exceed 32768 JSON bytes");
            frozen.put(entry.getKey(), row.fields());
        }
        return new RawDetailsFit(new FrozenDetails(frame, frozen, bytes), 0, 0, bytes);
    }
    /** Optional display facts are admitted whole: a valid fix and collector state, then strongest radio facts. Never changes the frame.
     * A bad or over-budget fact cannot prevent an otherwise valid observation from being recorded or learned.
     */
    public static Map<String,Map<String,String>> fitRawDetails(SmartEngine.Frame frame, Map<String,Map<String,String>> rawDetails) {
        return fitRawDetailsDetailed(frame, rawDetails).details();
    }
    public static RawDetailsFit fitRawDetailsDetailed(SmartEngine.Frame frame, Map<String,Map<String,String>> rawDetails) {
        if (rawDetails == null || rawDetails.isEmpty()) return EMPTY_RAW;
        if (frame == null) return new RawDetailsFit(Map.of(), rawDetails.size(), 0, 2);
        List<Map.Entry<String,Integer>> features = new ArrayList<>(frame.signals().entrySet());
        // Reserve this small independent acquisition before optional radio display details.
        if (rawDetails.containsKey(LOCATION_RAW_KEY) && !frame.signals().containsKey(LOCATION_RAW_KEY))
            features.add(Map.entry(LOCATION_RAW_KEY, Integer.MAX_VALUE));
        if (rawDetails.containsKey(RadioAcquisition.RAW_KEY) && !frame.signals().containsKey(RadioAcquisition.RAW_KEY))
            features.add(Map.entry(RadioAcquisition.RAW_KEY, Integer.MAX_VALUE - 1));
        features.sort(Comparator.<Map.Entry<String,Integer>>comparingInt(entry -> entry.getValue()).reversed()
            .thenComparingInt(entry -> entry.getKey().startsWith("s:") ? 1 : 0).thenComparing(Map.Entry::getKey));
        Map<String,Map<String,String>> accepted = new LinkedHashMap<>();
        int bytes = 2, matched = 0, invalid = 0, omitted = 0;
        for (var feature : features) {
            if (!rawDetails.containsKey(feature.getKey())) continue;
            matched++;
            FrozenRawRow row; int extra;
            try {
                row = validateRawRow(frame, feature.getKey(), rawDetails.get(feature.getKey()));
                extra = rawEntryBytes(feature.getKey(), row, !accepted.isEmpty());
            } catch (IllegalArgumentException | ClassCastException malformed) { invalid++; continue; }
            if (accepted.size() == MAX_RAW_FEATURES || bytes + extra > MAX_RAW_JSON_BYTES) { omitted++; continue; }
            accepted.put(feature.getKey(), row.fields()); bytes += extra;
        }
        invalid += Math.max(0, rawDetails.size() - matched);
        return new RawDetailsFit(accepted.isEmpty() ? Map.of() : new FrozenDetails(frame, accepted, bytes), invalid, omitted, bytes);
    }
    private static FrozenRawRow validateRawRow(SmartEngine.Frame frame, String feature, Map<String,String> values) {
        boolean location = LOCATION_RAW_KEY.equals(feature);
        boolean collection = RadioAcquisition.RAW_KEY.equals(feature);
        if (feature == null || feature.isBlank() || feature.length() > MAX_RAW_KEY_CHARS
                || !location && !collection && !frame.signals().containsKey(feature))
            throw new IllegalArgumentException("Raw details do not match a frozen frame feature");
        if (location) validateLocation(frame, values);
        if (collection) values = RadioAcquisition.validate(frame, values);
        int fieldLimit = collection ? RadioAcquisition.MAX_FIELDS : MAX_RAW_FIELDS;
        if (values == null || values.size() > fieldLimit) throw new IllegalArgumentException("Raw feature exceeds field limit");
        Map<String,String> fields = new LinkedHashMap<>(); int characters = 0, bytes = 2;
        for (var value : values.entrySet()) {
            String key = value.getKey(), text = value.getValue();
            if (key == null || key.isBlank() || key.length() > MAX_RAW_FIELD_NAME_CHARS
                    || key.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Raw field name is invalid");
            if (text == null || text.length() > MAX_RAW_VALUE_CHARS)
                throw new IllegalArgumentException("Raw field value exceeds 1024 characters");
            characters += text.length();
            if (characters > (collection ? RadioAcquisition.MAX_VALUE_CHARS : MAX_RAW_FEATURE_CHARS))
                throw new IllegalArgumentException("Raw feature exceeds its character budget");
            bytes += (fields.isEmpty() ? 0 : 1) + jsonStringBytes(key) + 1 + jsonStringBytes(text);
            fields.put(key, text);
        }
        return new FrozenRawRow(Collections.unmodifiableMap(fields), bytes);
    }
    private static void validateLocation(SmartEngine.Frame frame, Map<String,String> fields) {
        if (frame.signals().containsKey(LOCATION_RAW_KEY) || fields == null || !fields.keySet().equals(LOCATION_FIELDS))
            throw new IllegalArgumentException("Location must be a separate complete acquisition");
        try {
            double latitude = Double.parseDouble(fields.get("latitude")), longitude = Double.parseDouble(fields.get("longitude"));
            double accuracy = Double.parseDouble(fields.get("accuracy"));
            long nanos = Long.parseLong(fields.get("sampledElapsedNanos")), received = Long.parseLong(fields.get("receivedElapsed"));
            long observed = nanos / 1000000;
            String provider = fields.get("provider");
            if (!Double.isFinite(latitude) || latitude < -90 || latitude > 90
                    || !Double.isFinite(longitude) || longitude < -180 || longitude > 180
                    || !Double.isFinite(accuracy) || accuracy < 0 || provider == null || provider.isBlank() || provider.length() > 64
                    || provider.chars().anyMatch(Character::isISOControl) || !"false".equals(fields.get("isMock"))
                    || nanos <= 0 || observed > frame.elapsed() || frame.elapsed() - observed > LOCATION_MAX_AGE_MS
                    || received < observed || received < 0 || received > frame.elapsed() && received - frame.elapsed() > LOCATION_MAX_DELIVERY_DELAY_MS)
                throw new IllegalArgumentException("Invalid or noncausal location acquisition");
        } catch (NumberFormatException | NullPointerException invalid) {
            throw new IllegalArgumentException("Invalid location acquisition scalar", invalid);
        }
    }
    public static long locationSampledElapsed(Map<String,String> fields) {
        if (fields == null) return -1;
        try { long nanos = Long.parseLong(fields.get("sampledElapsedNanos")); return nanos > 0 ? nanos / 1000000 : -1; }
        catch (NumberFormatException | NullPointerException invalid) { return -1; }
    }
    private static int rawEntryBytes(String feature, FrozenRawRow row, boolean separator) {
        return (separator ? 1 : 0) + jsonStringBytes(feature) + 1 + row.jsonBytes();
    }
    /** Match Android JSONStringer escaping; Unicode line separators are ordinary UTF-8 characters. */
    private static int jsonStringBytes(String text) {
        int bytes = 2;
        for (int i = 0; i < text.length(); i++) {
            char value = text.charAt(i);
            if (Character.isHighSurrogate(value)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1)))
                    throw new IllegalArgumentException("Invalid Unicode in raw details");
                bytes += 4; i++;
            } else if (Character.isLowSurrogate(value)) throw new IllegalArgumentException("Invalid Unicode in raw details");
            else if (value == '"' || value == '\\' || value == '/' || value == '\t' || value == '\b'
                    || value == '\n' || value == '\r' || value == '\f') bytes += 2;
            else if (value <= 0x1f) bytes += 6;
            else if (value <= 0x7f) bytes++;
            else if (value <= 0x7ff) bytes += 2;
            else bytes += 3;
        }
        return bytes;
    }
    private static boolean sameMeasurementSlot(Visit previous, String id, EvidenceIdentity identity) {
        if (previous.identity().sameContact(identity) && previous.identity().sameMeasurement(identity)) return true;
        return previous.id().equals(id) && previous.identity().contactId().equals(identity.contactId())
            && previous.identity().measurementId().equals(identity.measurementId());
    }
    private static boolean sameAcquisition(EvidenceIdentity original, EvidenceIdentity effective) {
        return original.contactId().equals(effective.contactId()) && original.visitId().equals(effective.visitId())
            && original.measurementId().equals(effective.measurementId())
            && original.selectionEpisodeId().equals(effective.selectionEpisodeId())
            && original.featureMeasurements().equals(effective.featureMeasurements());
    }
    private static boolean sameSource(EvidenceIdentity first, EvidenceIdentity second) {
        return first.origin() == second.origin() && first.referenceId().equals(second.referenceId());
    }
    private static boolean matches(String aid, EvidenceIdentity identity, SmartEngine.Sample sample) {
        return sample != null && aid.equals(sample.aid()) && identity.sameContact(sample.identity())
            && identity.sameMeasurement(sample.identity()) && identity.visitId().equals(sample.identity().visitId())
            && identity.selectionEpisodeId().equals(sample.identity().selectionEpisodeId());
    }
    public Visit find(String recordId) {
        if (recordId == null) return null;
        for (Visit visit : visits) if (recordId.equals(visit.recordId())) return visit;
        return null;
    }
    /** Rebuilt by the coordinator only from the current authoritative active protocol rows. */
    public void clearReferencePermissions() {
        // A complete authority snapshot denies missing parents, including parents with no retained children.
        referencePermissionsKnown = true; referencePermissionsSuspended = false; allowedReferences.clear();
    }
    /** An unavailable publisher withholds use without changing any retained record state. */
    public void suspendReferencePermissions() {
        referencePermissionsKnown = false; referencePermissionsSuspended = true; allowedReferences.clear();
    }
    public void allowReference(String aid, String referenceId) {
        if (aid == null || aid.isEmpty() || referenceId == null || referenceId.isEmpty()) return;
        Reference reference = new Reference(aid, referenceId);
        revokedReferences.remove(reference); allowedReferences.add(reference);
        while (allowedReferences.size() > MAX_REFERENCE_PERMISSIONS) {
            Reference oldest = allowedReferences.iterator().next(); allowedReferences.remove(oldest);
            revokedReferences.put(oldest, Long.MAX_VALUE);
        }
        boundReferenceBlocks();
    }
    public boolean referenceBlocked(String aid, EvidenceIdentity identity) { return referenceRevoked(aid, identity); }
    private void boundReferenceBlocks() {
        while (revokedReferences.size() > MAX_REFERENCE_PERMISSIONS)
            revokedReferences.remove(revokedReferences.keySet().iterator().next());
    }
    private boolean withdrawnReferenceContact(String aid, EvidenceIdentity identity) {
        if (identity == null || identity.origin() != EvidenceIdentity.Origin.READER_REFERENCE) return false;
        for (Visit visit : visits) if (!visit.isActive() && visit.referenceRevoked() && visit.aid().equals(aid)
                && identity.sameContact(visit.identity())
                && identity.referenceId().equals(visit.evidenceIdentity().referenceId())) return true;
        return false;
    }
    /** Parent permission admits new contacts; it never overrides the state of an existing child record. */
    public boolean allows(String aid, EvidenceIdentity identity) {
        if (referenceRevoked(aid, identity)) return false;
        if (identity == null) return true;
        boolean activeMeasurement = false;
        for (Visit visit : visits) if (visit.aid().equals(aid)
                && (visit.identity().sameContact(identity) && (visit.identity().sameMeasurement(identity)
                        || visit.identity().measurementId().isEmpty() && identity.measurementId().isEmpty() && sameStage(visit.identity(), identity))
                    || visit.contactEvidence() != null && visit.contactEvidence().identity().sameContact(identity)
                        && visit.contactEvidence().identity().sameMeasurement(identity))) {
            if (!visit.isActive()) return false;
            activeMeasurement = true;
        }
        return activeMeasurement || !withdrawnReferenceContact(aid, identity);
    }
    /** Freeze actual engine samples, including their original flags and lastSeen, before they can be removed.
     * Inactive records cannot acquire new evidence. Callers include scene-memory witnesses when necessary.
     */
    public void captureSamples(Collection<SmartEngine.Sample> samples) {
        if (samples == null || samples.isEmpty()) return;
        for (int i = 0; i < visits.size(); i++) {
            Visit previous = visits.get(i);
            if (!previous.isActive()) continue;
            List<SmartEngine.Sample> captured = new ArrayList<>(previous.samples());
            for (SmartEngine.Sample sample : samples) {
                if (!matches(previous.aid(), previous.learningIdentity(), sample) || sample.time() != previous.learningWall()
                        || !sameSource(sample.identity(), previous.learningIdentity())) continue;
                SmartEngine.Sample old = captured.isEmpty() ? null : captured.get(0);
                if (old != null && snapshotQuality(old, sample) >= 0) continue;
                captured.clear(); captured.add(sample);
            }
            if (!captured.equals(previous.samples())) visits.set(i, copy(previous, previous.predicted(), previous.trusted(),
                previous.state(), previous.reason(), previous.changedAt(), previous.evidenceIdentity(), captured));
        }
    }
    private static int snapshotQuality(SmartEngine.Sample first, SmartEngine.Sample second) {
        int quality = Integer.compare(first.identity().qualityRank(), second.identity().qualityRank());
        if (quality == 0) quality = Boolean.compare(first.settled(), second.settled());
        if (quality == 0) quality = Boolean.compare(first.directed(), second.directed());
        if (quality == 0) quality = Boolean.compare(!first.inferred(), !second.inferred());
        if (quality != 0) return quality;
        // A capsule may retain only part of this exact acquisition. Keep the complete
        // real sample in either traversal order; never construct a union of witnesses.
        boolean firstContains = containsSnapshot(first, second), secondContains = containsSnapshot(second, first);
        if (firstContains != secondContains) return firstContains ? 1 : -1;
        // Incompatible values or measurement identities cannot replace the saved facts.
        return firstContains ? Long.compare(first.lastSeen(), second.lastSeen()) : 0;
    }
    private static boolean containsSnapshot(SmartEngine.Sample first, SmartEngine.Sample second) {
        return first.hour() == second.hour() && first.signals().entrySet().containsAll(second.signals().entrySet())
            && first.identity().featureMeasurements().entrySet().containsAll(second.identity().featureMeasurements().entrySet());
    }
    /** Optimistic revisions prevent a stale detail page from changing a newer history state. */
    public Visit revoke(String recordId, long expectedRevision, String reason, long wall) {
        return setState(recordId, expectedRevision, State.REVOKED, reason, wall);
    }
    /** Conflict detection belongs to the coordinator that owns current samples. This does not train anything. */
    public Visit restore(String recordId, long expectedRevision, String conflictReason, long wall) {
        Visit previous = find(recordId);
        if (previous == null || previous.revision() != expectedRevision || previous.isActive()) return null;
        String conflict = conflictReason == null ? "" : conflictReason;
        if (conflict.isBlank() && referenceRevoked(previous.aid(), previous.evidenceIdentity()))
            conflict = REFERENCE_UNAVAILABLE_REASON;
        return setState(recordId, expectedRevision, conflict.isBlank() ? State.ACTIVE : State.CONFLICT,
            conflict.isBlank() ? "已按原始证据恢复" : conflict, wall);
    }
    private Visit setState(String recordId, long expectedRevision, State state, String reason, long wall) {
        for (int i = 0; i < visits.size(); i++) {
            Visit previous = visits.get(i);
            if (!previous.recordId().equals(recordId)) continue;
            if (previous.revision() != expectedRevision || reason == null || reason.isBlank() || wall < 0) return null;
            if (previous.state() == state && previous.reason().equals(reason)) return previous;
            Visit updated;
            if (state == State.ACTIVE && previous.referenceRevoked()) {
                if (!allowedReferences.contains(new Reference(previous.aid(), previous.evidenceIdentity().referenceId()))) return null;
                updated = copy(previous, previous.predicted(), previous.trusted(), state, reason, wall,
                    previous.evidenceIdentity(), previous.samples(), false);
            } else updated = changed(previous, state, reason, wall);
            visits.set(i, updated); return updated;
        }
        return null;
    }
    private static Visit changed(Visit previous, State state, String reason, long wall) {
        return copy(previous, previous.predicted(), previous.trusted(), state, reason, wall,
            previous.evidenceIdentity(), previous.samples());
    }
    private static Visit copy(Visit previous, boolean predicted, boolean trusted, State state, String reason,
                              long changedAt, EvidenceIdentity effective, List<SmartEngine.Sample> samples) {
        return copy(previous, predicted, trusted, state, reason, changedAt, effective, samples, previous.referenceRevoked());
    }
    private static Visit copy(Visit previous, boolean predicted, boolean trusted, State state, String reason,
                              long changedAt, EvidenceIdentity effective, List<SmartEngine.Sample> samples, boolean referenceRevoked) {
        if (previous.revision() == Long.MAX_VALUE) throw new IllegalStateException("History revision exhausted");
        return new Visit(previous.id(), previous.aid(), previous.frame(), previous.wall(), predicted, trusted,
            previous.identity(), previous.recordId(), state, reason, Math.max(0, changedAt), previous.revision() + 1,
            effective, samples.stream().filter(sample -> sameSource(sample.identity(), learningIdentity(previous.identity(), effective, previous.contactEvidence())))
                .collect(java.util.stream.Collectors.toList()), referenceRevoked, previous.rawDetails(), previous.contactEvidence(),
            previous.rawBudgetOmitted(), previous.rawHistoryOmitted());
    }
    /** Explicit feedback labels only active contacts, without rewriting the acquisition or fabricating a visit. */
    public List<DailyLearning.Observation> confirmTarget(String aid, EvidenceIdentity feedback, long wall) {
        if (feedback == null || !feedback.hasExplicitTarget() || feedback.contactId().isEmpty()) return List.of();
        List<DailyLearning.Observation> confirmed = new ArrayList<>();
        for (int i = 0; i < visits.size(); i++) {
            Visit previous = visits.get(i);
            if (!previous.isActive() || !previous.aid().equals(aid) || !feedback.sameContact(previous.identity())
                    || previous.learningWall() > wall || !MemoryPolicy.validSignals(previous.learningFrame().signals())) continue;
            EvidenceIdentity source = previous.evidenceIdentity().qualityRank() > feedback.qualityRank()
                ? previous.evidenceIdentity() : previous.evidenceIdentity().withSource(feedback);
            boolean trusted = previous.trusted() || feedback.origin() == EvidenceIdentity.Origin.NATIVE_RESULT;
            if (!source.equals(previous.evidenceIdentity()) || trusted != previous.trusted())
                visits.set(i, copy(previous, previous.predicted(), trusted, State.ACTIVE, "目标反馈已更新", wall, source, previous.samples()));
            confirmed.add(new DailyLearning.Observation(previous.aid(), previous.learningFrame(), previous.learningWall(), true,
                learningIdentity(previous.identity(), source, previous.contactEvidence())));
        }
        return List.copyOf(confirmed);
    }
    public void correct(String aid, SmartEngine.Frame frame, long wall) {
        for (int i = 0; i < visits.size(); i++) {
            Visit visit = visits.get(i);
            if (visit.isActive() && !visit.trusted() && visit.aid().equals(aid) && wall >= visit.wall() && wall - visit.wall() <= 45000
                    && (frame == null || SmartEngine.correctionSimilarity(visit.learningFrame().signals(), frame.signals()) >= .6))
                visits.set(i, changed(visit, State.REVOKED, "自动纠正已撤回", wall));
        }
    }
    public void correct(String aid, SmartEngine.Frame frame, long wall, EvidenceIdentity identity) {
        if (identity == null || identity.contactId().isEmpty()) return;
        for (int i = 0; i < visits.size(); i++) {
            Visit visit = visits.get(i);
            if (!visit.isActive() || !visit.aid().equals(aid)) continue;
            boolean affected = identity.sameContact(visit.identity());
            if (!affected && frame != null) for (SmartEngine.Sample sample : visit.samples())
                if (SmartEngine.corrected(sample, aid, frame, wall, identity)) { affected = true; break; }
            if (affected) visits.set(i, changed(visit, State.REVOKED, "自动纠正已撤回", wall));
        }
    }
    public void revokeReference(String aid, String referenceId) {
        revokeReference(aid, referenceId, visits.stream().mapToLong(Visit::changedAt).max().orElse(0));
    }
    /** Preserve every row withdrawn with this source; later deliveries from it stay ineligible. */
    public void revokeReference(String aid, String referenceId, long wall) {
        blockReference(aid, referenceId, wall, false);
    }
    /** A missing authoritative parent blocks execution without claiming an explicit withdrawal.
     * Captured samples and previous user withdrawals remain available for individual review.
     */
    public void quarantineReference(String aid, String referenceId, long wall) {
        blockReference(aid, referenceId, wall, true);
    }
    private void blockReference(String aid, String referenceId, long wall, boolean unavailable) {
        if (aid == null || aid.isEmpty() || referenceId == null || referenceId.isEmpty()) return;
        Reference reference = new Reference(aid, referenceId); allowedReferences.remove(reference);
        revokedReferences.put(reference, Math.max(0, wall)); boundReferenceBlocks();
        for (int i = 0; i < visits.size(); i++) {
            Visit visit = visits.get(i);
            boolean confirmsWithdrawal = !unavailable && visit.state() == State.CONFLICT
                && visit.reason().equals(REFERENCE_UNAVAILABLE_REASON);
            if ((!visit.referenceRevoked() || confirmsWithdrawal) && references(visit.aid(), visit.evidenceIdentity(), aid, referenceId)) {
                State state = unavailable && visit.state() != State.REVOKED ? State.CONFLICT : State.REVOKED;
                String reason = !unavailable ? "来源读卡器引用已撤回"
                    : visit.state() == State.REVOKED ? visit.reason() : REFERENCE_UNAVAILABLE_REASON;
                Visit withdrawn = changed(visit, state, reason, wall);
                visits.set(i, new Visit(withdrawn.id(), withdrawn.aid(), withdrawn.frame(), withdrawn.wall(),
                    withdrawn.predicted(), withdrawn.trusted(), withdrawn.identity(), withdrawn.recordId(), withdrawn.state(),
                    withdrawn.reason(), withdrawn.changedAt(), withdrawn.revision(), withdrawn.evidenceIdentity(), withdrawn.samples(), true,
                    withdrawn.rawDetails(), withdrawn.contactEvidence(), withdrawn.rawBudgetOmitted(), withdrawn.rawHistoryOmitted()));
            }
        }
    }
    private static boolean references(String aid, EvidenceIdentity identity, String revokedAid, String referenceId) {
        return identity != null && aid.equals(revokedAid) && identity.origin() == EvidenceIdentity.Origin.READER_REFERENCE
            && identity.referenceId().equals(referenceId);
    }
    private boolean referenceRevoked(String aid, EvidenceIdentity identity) {
        if (identity == null || identity.origin() != EvidenceIdentity.Origin.READER_REFERENCE) return false;
        Reference reference = new Reference(aid, identity.referenceId());
        if (allowedReferences.contains(reference)) return false;
        if (referencePermissionsSuspended) return true;
        if (referencePermissionsKnown) return true;
        if (revokedReferences.containsKey(reference)) return true;
        // Rebuild the rejection from persisted historical withdrawals after process restart.
        for (Visit visit : visits) if (visit.referenceRevoked()
                && references(aid, identity, visit.aid(), visit.evidenceIdentity().referenceId())) return true;
        return false;
    }
    /** Later active independent observations corroborate context; withdrawn records never count as support. */
    public long corroborated() { return corroborated(visits.stream().mapToLong(Visit::wall).max().orElse(0)); }
    public long corroborated(long wall) {
        return visits.stream().filter(Visit::isActive).filter(v -> allows(v.aid(), v.evidenceIdentity())).filter(Visit::predicted).filter(v -> {
            if (!MemoryPolicy.observationActive(v.wall(), wall)) return false;
            List<DailyLearning.Observation> later = new ArrayList<>();
            for (Visit other : visits) if (other.isActive() && allows(other.aid(), other.learningIdentity()) && !other.predicted() && other.aid().equals(v.aid()) && other.learningWall() > v.wall()
                && MemoryPolicy.observationActive(other.learningWall(), wall) && other.learningIdentity().supportsMatureSupport()
                && SceneFingerprint.similarity(v.frame().signals(), other.learningFrame().signals()) >= .7
                && (v.evidenceIdentity().visitKey().isEmpty() || !v.evidenceIdentity().visitKey().equals(other.learningIdentity().visitKey()))) {
                later.add(new DailyLearning.Observation(other.aid(), other.learningFrame(), other.learningWall(), true, other.learningIdentity()));
            }
            return DailyLearning.independent(later).size() >= 2;
        }).count();
    }
    /** Alias maintenance changes only reusable sample keys, never the clues shown for the original event. */
    public void remapSignals(Map<String,String> aliases) {
        if (aliases == null || aliases.isEmpty()) return;
        for (int i = 0; i < visits.size(); i++) {
            Visit previous = visits.get(i);
            List<SmartEngine.Sample> remapped = previous.samples().stream().map(s -> SmartEngine.remap(s, aliases)).collect(java.util.stream.Collectors.toList());
            if (!remapped.equals(previous.samples())) visits.set(i, copy(previous, previous.predicted(), previous.trusted(),
                previous.state(), previous.reason(), previous.changedAt(), previous.evidenceIdentity(), remapped));
        }
    }
    /** Active learned evidence shares the model's long retention, within a fixed history capacity.
     * Ordinary observations age from collection. Withdrawals get a bounded undo window from the state change.
     * Neither clock changes nor restoration rewrite the original acquisition or sample availability clocks.
     */
    public void trim(long wall) {
        visits.removeIf(v -> {
            if (v.isActive() && !v.samples().isEmpty()) return false;
            long retainedAt = v.isActive() ? v.wall() : Math.max(v.wall(), v.changedAt());
            return wall >= retainedAt && wall - retainedAt > HISTORY_MS;
        });
        revokedReferences.entrySet().removeIf(e -> wall >= e.getValue() && wall - e.getValue() > HISTORY_MS);
        while (visits.size() > MAX_VISITS) visits.remove(visits.stream().min(
            Comparator.comparingLong(Visit::wall).thenComparing(Visit::recordId)).orElseThrow());
    }
    public void clear() {
        visits.clear(); revokedReferences.clear(); allowedReferences.clear(); referencePermissionsKnown = false; referencePermissionsSuspended = true;
        rawBudgetOmittedRecords = 0; rawBudgetOmittedRows = 0;
    }
}
