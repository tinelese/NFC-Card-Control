package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.ContactEvidence;

import io.github.tinelese.nfccardcontrol.core.DailyLearning;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.RadioAcquisition;
import io.github.tinelese.nfccardcontrol.core.SceneMemory;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.util.*;

/** Bounded model storage. Feature keys are opaque. Only the complete current format is accepted. */
public final class LearningPersistence {
    public static final int VERSION = 11, MAX_SAMPLES = 240, MAX_TRIPS = 240, MAX_PENDING = 120, MAX_VISITS = ObservationLedger.MAX_VISITS;
    public static final int MAX_SIGNALS = 128, MAX_ID_CHARS = 256, MAX_COUNTER = 1000000000;
    public static final int MAX_JSON_CHARS = 4 * 1024 * 1024, MAX_JSON_DEPTH = 12;
    private static final int MAX_SEPARATORS = 150000;

    public record Data(List<SmartEngine.Sample> samples, List<SmartEngine.Trip> trips,
                       List<DailyLearning.Observation> pending, List<ObservationLedger.Visit> visits,
                       int automatic, int inferred, VisitTracker.State tracker, SceneMemory.Snapshot scenes) {
        public Data {
            samples = List.copyOf(samples); trips = List.copyOf(trips);
            pending = List.copyOf(pending); visits = List.copyOf(visits);
            if (scenes == null) scenes = emptyScenes();
        }
        public Data(List<SmartEngine.Sample> samples, List<SmartEngine.Trip> trips,
                    List<DailyLearning.Observation> pending, List<ObservationLedger.Visit> visits,
                    int automatic, int inferred) {
            this(samples, trips, pending, visits, automatic, inferred, null, emptyScenes());
        }
    }
    /** Invalid rows and capacity overflow are observable; a structural error throws and returns no replacement. */
    public record ReadResult(Data data, int rejectedRows, int overflowRows, int trackerRejections) {
        public ReadResult(Data data, int rejectedRows, int overflowRows) { this(data, rejectedRows, overflowRows, 0); }
    }
    private static final class Loss { int rejected, overflow; }
    @FunctionalInterface private interface Reader<T> { T read(JSONObject row) throws JSONException; }
    @FunctionalInterface private interface Writer<T> { JSONObject write(T value) throws JSONException; }
    @FunctionalInterface private interface Checked<T> { T get() throws JSONException; }

    /** Safe diagnostic fields contain schema names and row offsets, never stored identifiers or radio facts. */
    public static final class WriteException extends JSONException {
        private final String code, path;
        private WriteException(String code, String path, Throwable cause) {
            super(code + " @ " + path); this.code = code; this.path = path;
            initCause(cause);
        }
        public String code() { return code; }
        public String path() { return path; }
    }
    private static <T> T checked(String path, Checked<T> operation) throws JSONException {
        try { return operation.get(); }
        catch (WriteException invalid) {
            String nested = invalid.path().equals("$") ? path : path + (invalid.path().startsWith("[") ? "" : ".") + invalid.path();
            throw new WriteException(invalid.code(), nested, invalid);
        } catch (JSONException | IllegalArgumentException | NullPointerException invalid) {
            throw new WriteException("MODEL_INVALID_SNAPSHOT", path, invalid);
        }
    }

    public static Data read(String encoded) throws JSONException { return readDetailed(encoded).data(); }

    public static ReadResult readDetailed(String encoded) throws JSONException {
        return decodeModel(parseModelObject(encoded));
    }

    static JSONObject parseModelObject(String encoded) throws JSONException {
        envelope(encoded);
        JSONTokener tokens = new JSONTokener(encoded);
        JSONObject root = object(tokens.nextValue());
        if (tokens.nextClean() != 0) throw bad("Expected one model object");
        return root;
    }

    static ReadResult decodeModel(JSONObject root) throws JSONException {
        fields(root, "version", "s", "t", "pending", "visits", "auto", "inferred", "tracker", "scenes");
        if (integer(root,"version")!=VERSION) throw bad("Unsupported model version; no migration");
        for(String key:List.of("s","t","pending","visits","auto","inferred","scenes"))
            if(!root.has(key)) throw bad("Incomplete current model");
        Loss loss = new Loss();
        List<SmartEngine.Sample> samples = rows(root, "s", MAX_SAMPLES, LearningPersistence::readSample, loss);
        List<SmartEngine.Trip> trips = rows(root, "t", MAX_TRIPS, LearningPersistence::readTrip, loss);
        List<DailyLearning.Observation> pending = rows(root, "pending", MAX_PENDING, LearningPersistence::readPending, loss);
        List<ObservationLedger.Visit> visits = readVisits(array(root.get("visits")), loss);
        VisitTracker.State tracker = null;
        Loss trackerLoss = new Loss();
        if (root.has("tracker") && !root.isNull("tracker")) {
            try { tracker = readTracker(object(root.get("tracker")), trackerLoss); }
            catch (JSONException | IllegalArgumentException | NullPointerException invalid) { loss.rejected++; }
        }
        loss.rejected += trackerLoss.rejected;
        SceneMemory.Snapshot scenes = emptyScenes();
        if (root.has("scenes") && !root.isNull("scenes")) {
            try { scenes = readScenes(object(root.get("scenes")), loss); }
            catch (JSONException | IllegalArgumentException | NullPointerException invalid) { loss.rejected++; }
        }
        int automatic = readCounter(root, "auto", loss), inferred = readCounter(root, "inferred", loss);
        return new ReadResult(new Data(samples, trips, pending, visits, automatic, inferred, tracker, scenes),
            loss.rejected, loss.overflow, tracker == null ? 0 : trackerLoss.rejected);
    }

    /** Fail before preference replacement; an invalid in-memory row is never silently omitted on save. */
    public static String write(Data data) throws JSONException {
        return checked("$", () -> {
            if (data == null) throw bad("Missing model snapshot");
            Set<String> historyIds = new HashSet<>();
            for (ObservationLedger.Visit visit : data.visits())
                if (!historyIds.add(visit.recordId())) throw bad("Duplicate history record identifier");
            JSONObject root = new JSONObject().put("version", VERSION)
                .put("s", checked("s", () -> writeRows(data.samples(), MAX_SAMPLES, LearningPersistence::writeSample)))
                .put("t", checked("t", () -> writeRows(data.trips(), MAX_TRIPS, LearningPersistence::writeTrip)))
                .put("pending", checked("pending", () -> writeRows(data.pending(), MAX_PENDING, LearningPersistence::writePending)))
                .put("visits", checked("visits", () -> writeRows(data.visits(), MAX_VISITS, LearningPersistence::writeVisit)))
                .put("auto", checked("auto", () -> counter(data.automatic())))
                .put("inferred", checked("inferred", () -> counter(data.inferred())))
                .put("scenes", checked("scenes", () -> writeScenes(data.scenes())));
            root.put("tracker", data.tracker() == null ? JSONObject.NULL : checked("tracker", () -> writeTracker(data.tracker())));
            String encoded = root.toString();
            envelope(encoded);
            return encoded;
        });
    }

    private static SmartEngine.Sample readSample(JSONObject row) throws JSONException {
        fields(row, "a", "r", "h", "at", "weak", "directed", "settled", "identity", "seen");
        long seen=time(row,"seen",false);
        if(seen<time(row,"at",false)) throw bad("Last presence precedes the original observation");
        Map<String,Integer> signals = signals(object(row.get("r")));
        EvidenceIdentity identity = identity(row, signals);
        boolean inferred = bool(row, "weak"), directed = bool(row, "directed");
        if (identity.origin() == EvidenceIdentity.Origin.READER_REFERENCE && (!inferred || directed))
            throw bad("Reader reference is not an explicit sample label");
        if (identity.origin()==EvidenceIdentity.Origin.ASSOCIATION
                && (!inferred || directed || bool(row,"settled") || !identity.supportsTrialObservation()))
            throw bad("Association is only an unconfirmed trial");
        return new SmartEngine.Sample(id(row, "a", false), signals, hour(row),
            time(row, "at", false), inferred, directed, bool(row, "settled"), identity,seen);
    }
    private static JSONObject writeSample(SmartEngine.Sample value) throws JSONException {
        JSONObject row = new JSONObject().put("a", value.aid()).put("r", signalObject(value.signals()))
            .put("h", value.hour()).put("at", value.time()).put("weak", value.inferred())
            .put("directed", value.directed()).put("settled", value.settled())
            .put("identity", checked("identity", () -> identityObject(value.identity(), value.signals()))).put("seen",value.lastSeen());
        readSample(row); return row;
    }
    private static SmartEngine.Trip readTrip(JSONObject row) throws JSONException {
        fields(row, "f", "t", "r", "at", "gap", "weak", "fromContact", "fromMeasurement", "targetContact", "targetMeasurement");
        long gap = integer(row, "gap");
        if (gap < SmartEngine.MIN_TRIP_GAP || gap > SmartEngine.MAX_TRIP_GAP) throw bad("Invalid trip interval");
        String from = id(row, "f", false), to = id(row, "t", false);
        if (from.equals(to)) throw bad("Trip needs different endpoints");
        SmartEngine.Trip trip = new SmartEngine.Trip(from, to, signals(object(row.get("r"))), time(row, "at", false), gap,
            bool(row, "weak"), id(row, "fromContact", false), id(row, "fromMeasurement", false),
            id(row, "targetContact", false), id(row, "targetMeasurement", false));
        if (!trip.hasProvenance()) throw bad("Trip requires two original acquisition identities");
        return trip;
    }
    private static JSONObject writeTrip(SmartEngine.Trip value) throws JSONException {
        JSONObject row = new JSONObject().put("f", value.from()).put("t", value.to()).put("r", signalObject(value.signals()))
            .put("at", value.time()).put("gap", value.gapMillis()).put("weak", value.inferred())
            .put("fromContact", value.fromContact()).put("fromMeasurement", value.fromMeasurement())
            .put("targetContact", value.targetContact()).put("targetMeasurement", value.targetMeasurement());
        readTrip(row); return row;
    }
    private static DailyLearning.Observation readPending(JSONObject row) throws JSONException {
        fields(row, "a", "r", "h", "at", "settled", "identity", "elapsed", "near", "observed", "completeScans");
        SmartEngine.Frame frame = frame(row);
        return new DailyLearning.Observation(id(row, "a", false), frame, time(row, "at", false),
            bool(row, "settled"), identity(row, frame.signals()));
    }
    private static JSONObject writePending(DailyLearning.Observation value) throws JSONException {
        JSONObject row = frameObject(value.frame()).put("a", value.aid()).put("at", value.wall())
            .put("settled", value.settled()).put("identity", checked("identity", () -> identityObject(value.identity(), value.frame().signals())));
        readPending(row); return row;
    }
    private static List<ObservationLedger.Visit> readVisits(JSONArray all, Loss loss) throws JSONException {
        Set<String> seen = new HashSet<>(); Map<String,JSONObject> unique = new LinkedHashMap<>();
        // A damaged or over-capacity occurrence still makes this control identity
        // ambiguous. Resolve identities across the whole array before admitting rows.
        for (int i = 0; i < all.length(); i++) {
            try {
                JSONObject row = object(all.get(i)); String identity = id(row, "recordId", false);
                if (!seen.add(identity)) { loss.rejected += unique.remove(identity) == null ? 1 : 2; continue; }
                unique.put(identity, row);
            } catch (JSONException | IllegalArgumentException | NullPointerException invalid) { loss.rejected++; }
        }
        List<ObservationLedger.Visit> visits = new ArrayList<>();
        for (JSONObject row : unique.values()) {
            if (visits.size() == MAX_VISITS) { loss.overflow++; continue; }
            try { visits.add(readVisit(row)); }
            catch (JSONException | IllegalArgumentException | NullPointerException invalid) { loss.rejected++; }
        }
        return List.copyOf(visits);
    }
    private static ObservationLedger.Visit readVisit(JSONObject row) throws JSONException {
        fields(row, "id", "a", "r", "h", "at", "predicted", "trusted", "identity", "elapsed", "near", "observed", "completeScans",
            "recordId", "state", "reason", "changedAt", "revision", "evidenceIdentity", "samples", "referenceRevoked", "rawDetails",
            "contactEvidence", "rawBudgetOmitted", "rawHistoryOmitted");
        SmartEngine.Frame frame = frame(row);
        EvidenceIdentity identity = identity(row, frame.signals());
        EvidenceIdentity effective = identity(new JSONObject().put("identity", row.get("evidenceIdentity")), frame.signals());
        boolean trusted = bool(row, "trusted");
        if ((effective.origin() == EvidenceIdentity.Origin.READER_REFERENCE || effective.supportsTrialObservation()) && trusted)
            throw bad("Reader reference is not a trusted transaction result");
        ObservationLedger.State state;
        try { state = ObservationLedger.State.valueOf(id(row, "state", false)); }
        catch (IllegalArgumentException invalid) { throw bad("Unknown history state"); }
        long revision = integer(row, "revision");
        if (revision < 0 || revision == Long.MAX_VALUE) throw bad("Invalid history revision");
        JSONArray stored = array(row.get("samples"));
        if (stored.length() > ObservationLedger.MAX_SAMPLE_SNAPSHOTS) throw bad("Too many historical samples");
        List<SmartEngine.Sample> samples = new ArrayList<>();
        for (int i = 0; i < stored.length(); i++) samples.add(readSample(object(stored.get(i))));
        return new ObservationLedger.Visit(id(row, "id", false), id(row, "a", false), frame,
            time(row, "at", false), bool(row, "predicted"), trusted, identity,
            id(row, "recordId", false), state, id(row, "reason", false), time(row, "changedAt", false), revision,
            effective, samples, bool(row, "referenceRevoked"), readRawDetails(object(row.get("rawDetails"))),
            row.isNull("contactEvidence") ? null : readContactEvidence(object(row.get("contactEvidence"))),
            counter(integer(row, "rawBudgetOmitted")), counter(integer(row, "rawHistoryOmitted")));
    }
    private static JSONObject writeVisit(ObservationLedger.Visit value) throws JSONException {
        JSONObject row = frameObject(value.frame()).put("id", value.id()).put("a", value.aid()).put("at", value.wall())
            .put("predicted", value.predicted()).put("trusted", value.trusted())
            .put("identity", checked("identity", () -> identityObject(value.identity(), value.frame().signals())))
            .put("recordId", value.recordId()).put("state", value.state().name()).put("reason", value.reason())
            .put("changedAt", value.changedAt()).put("revision", value.revision())
            .put("evidenceIdentity", checked("evidenceIdentity", () -> identityObject(value.evidenceIdentity(), value.frame().signals())))
            .put("samples", checked("samples", () -> writeRows(value.samples(), ObservationLedger.MAX_SAMPLE_SNAPSHOTS, LearningPersistence::writeSample)))
            .put("referenceRevoked", value.referenceRevoked())
            .put("rawDetails", checked("rawDetails", () -> writeRawDetails(value.rawDetails())))
            .put("contactEvidence", value.contactEvidence() == null ? JSONObject.NULL : checked("contactEvidence", () -> writeContactEvidence(value.contactEvidence())))
            .put("rawBudgetOmitted", value.rawBudgetOmitted()).put("rawHistoryOmitted", value.rawHistoryOmitted());
        readVisit(row); return row;
    }

    private static ContactEvidence readContactEvidence(JSONObject row) throws JSONException {
        fields(row, "from", "hci", "at", "collectorSession", "readAt", "received", "r", "h", "elapsed", "near", "observed",
            "completeScans", "identity", "rawDetails", "usedForLearning", "rawBudgetOmitted");
        SmartEngine.Frame captured = frame(row); JSONObject clocks = object(row.get("received"));
        if (clocks.length() > MAX_SIGNALS) throw bad("Too many contact delivery clocks");
        Map<String,Long> received = new LinkedHashMap<>();
        for (String key : keys(clocks)) received.put(key, time(clocks, key, false));
        return new ContactEvidence(time(row, "from", false), time(row, "hci", false), time(row, "at", false),
            id(row, "collectorSession", false), time(row, "readAt", false), received, captured, identity(row, captured.signals()),
            readRawDetails(object(row.get("rawDetails"))), bool(row, "usedForLearning"), counter(integer(row, "rawBudgetOmitted")));
    }
    private static JSONObject writeContactEvidence(ContactEvidence value) throws JSONException {
        JSONObject received = new JSONObject();
        for (String key : new TreeSet<>(value.received().keySet())) received.put(key, value.received().get(key));
        JSONObject row = frameObject(value.frame()).put("from", value.from()).put("hci", value.hci()).put("at", value.wall())
            .put("collectorSession", value.collectorSession()).put("readAt", value.readAt()).put("received", received)
            .put("identity", checked("identity", () -> identityObject(value.identity(), value.frame().signals())))
            .put("rawDetails", checked("rawDetails", () -> writeRawDetails(value.rawDetails())))
            .put("usedForLearning", value.usedForLearning()).put("rawBudgetOmitted", value.rawBudgetOmitted());
        readContactEvidence(row); return row;
    }

    private static Map<String,Map<String,String>> readRawDetails(JSONObject value) throws JSONException {
        if (value.length() > ObservationLedger.MAX_RAW_FEATURES) throw bad("Too many raw feature details");
        Map<String,Map<String,String>> result = new LinkedHashMap<>();
        for (String feature : keys(value)) {
            JSONObject fields = object(value.get(feature));
            int limit = RadioAcquisition.RAW_KEY.equals(feature) ? RadioAcquisition.MAX_FIELDS : ObservationLedger.MAX_RAW_FIELDS;
            if (fields.length() > limit) throw bad("Too many raw detail fields");
            Map<String,String> details = new LinkedHashMap<>();
            for (String key : keys(fields)) {
                Object text = fields.get(key);
                if (!(text instanceof String)) throw bad("Raw detail fields must be strings");
                details.put(key, (String) text);
            }
            result.put(feature, details);
        }
        return result;
    }
    private static JSONObject writeRawDetails(Map<String,Map<String,String>> rawDetails) throws JSONException {
        JSONObject result = new JSONObject();
        for (String feature : new TreeSet<>(rawDetails.keySet())) {
            JSONObject fields = new JSONObject();
            for (String key : new TreeSet<>(rawDetails.get(feature).keySet())) fields.put(key, rawDetails.get(feature).get(key));
            result.put(feature, fields);
        }
        return result;
    }

    private static EvidenceIdentity identity(JSONObject row, Map<String,Integer> signals) throws JSONException {
        if (!row.has("identity")) throw bad("Missing current observation identity");
        JSONObject value = object(row.get("identity"));
        if(!value.has("featureMeasurements")) throw bad("Missing current per-feature identity map");
        fields(value, "contactId", "visitId", "measurementId", "selectionEpisodeId", "origin", "featureMeasurements", "referenceId");
        Map<String,String> measurements = new LinkedHashMap<>();
        {
            JSONObject features = object(value.get("featureMeasurements"));
            if (features.length() > MAX_SIGNALS || features.length() > signals.size()) throw bad("Too many feature measurement identities");
            for (String key : keys(features)) {
                featureKey(key);
                if (!signals.containsKey(key)) throw bad("Measurement identity without a signal");
                String measurement = id(features.get(key), true);
                if (!measurement.isEmpty() && measurement.isBlank()) throw bad("Blank feature measurement identity");
                // Empty values preserve an explicitly unknown acquisition.
                measurements.put(key, measurement);
            }
        }
        String contact = id(value, "contactId", true), visit = id(value, "visitId", true), measurement = id(value, "measurementId", true);
        String reference = id(value, "referenceId", true);
        EvidenceIdentity.Origin origin = origin(value, "origin");
        if (origin == EvidenceIdentity.Origin.READER_REFERENCE) {
            if (reference.isBlank() || contact.isBlank() || visit.isBlank() || measurement.isBlank()
                    || signals.isEmpty() || !measurements.keySet().equals(signals.keySet()))
                throw bad("Incomplete reader reference identity");
            for (var signal : signals.entrySet()) {
                String key = signal.getKey();
                if ((!key.startsWith("w:") && !key.startsWith("b:")) || signal.getValue() < -127 || signal.getValue() >= 0
                        || measurements.get(key).isBlank()) throw bad("Reader reference requires measured wireless features");
            }
        } else if (!reference.isEmpty()) throw bad("Reference dependency on a non-reference origin");
        return new EvidenceIdentity(contact, visit, measurement, id(value, "selectionEpisodeId", true), origin, measurements, reference);
    }
    private static JSONObject identityObject(EvidenceIdentity value, Map<String,Integer> signals) throws JSONException {
        if (value == null) throw bad("Missing evidence identity");
        if (value.featureMeasurements().size() > MAX_SIGNALS) throw bad("Too many feature measurement identities");
        JSONObject measurements = new JSONObject();
        for (String key : new TreeSet<>(value.featureMeasurements().keySet())) {
            String measurement = value.featureMeasurements().get(key);
            if (measurement == null) throw bad("Null feature measurement identity");
            measurements.put(key, measurement);
        }
        JSONObject result = new JSONObject().put("contactId", value.contactId()).put("visitId", value.visitId())
            .put("measurementId", value.measurementId()).put("selectionEpisodeId", value.selectionEpisodeId())
            .put("origin", value.origin().name()).put("featureMeasurements", measurements).put("referenceId", value.referenceId());
        identity(new JSONObject().put("identity", result), signals); return result;
    }
    private static EvidenceIdentity.Origin origin(JSONObject row, String key) throws JSONException {
        try { return EvidenceIdentity.Origin.valueOf(id(row, key, false)); }
        catch (IllegalArgumentException unknown) { throw bad("Unknown evidence origin"); }
    }

    private static SmartEngine.Frame frame(JSONObject row) throws JSONException {
        Map<String,Integer> signals = signals(object(row.get("r")));
        long elapsed = time(row, "elapsed", true);
        Set<String> near = new LinkedHashSet<>();
        {
            JSONArray values = array(row.get("near"));
            if (values.length() > MAX_SIGNALS) throw bad("Too many nearby identifiers");
            for (int i = 0; i < values.length(); i++) {
                if (!near.add(id(values.get(i), false))) throw bad("Duplicate nearby identifier");
            }
        }
        Map<String,Long> observed = new LinkedHashMap<>();
        {
            JSONObject times = object(row.get("observed"));
            if (times.length() > MAX_SIGNALS) throw bad("Too many observation clocks");
            for (String key : keys(times)) {
                featureKey(key);
                if (!signals.containsKey(key)) throw bad("Clock without a signal");
                observed.put(key, time(times, key, false));
            }
        }
        Map<String,Long> completeScans = new LinkedHashMap<>();
        {
            JSONObject scans = object(row.get("completeScans")); allowedFields(scans, "w:", "b:");
            for (String key : keys(scans)) completeScans.put(key, time(scans, key, false));
        }
        return new SmartEngine.Frame(signals, near, elapsed, hour(row), observed, completeScans);
    }
    private static JSONObject frameObject(SmartEngine.Frame value) throws JSONException {
        JSONArray near = new JSONArray(); for (String item : new TreeSet<>(value.near())) near.put(item);
        JSONObject times = new JSONObject(), completeScans = new JSONObject();
        for (String key : new TreeSet<>(value.observed().keySet())) times.put(key, value.observed().get(key));
        for (String key : new TreeSet<>(value.completeScans().keySet())) completeScans.put(key, value.completeScans().get(key));
        return new JSONObject().put("r", checked("r", () -> signalObject(value.signals()))).put("h", value.hour())
            .put("elapsed", value.elapsed()).put("near", near).put("observed", times).put("completeScans", completeScans);
    }

    private static VisitTracker.State readTracker(JSONObject row, Loss loss) throws JSONException {
        fields(row, "visit", "contact", "episode", "selectedAid", "origin", "on", "off", "wall", "scene", "clock", "departure", "sparse", "selectionSinceOff");
        fields(object(row.get("clock")), "elapsed", "wall", "bootId");
        fields(object(row.get("departure")), "anchor", "candidate", "measurement", "at", "confirmed", "measurements", "observed");
        fields(object(row.get("sparse")), "request", "bootId", "cutoff", "anchor", "firstAway", "secondAway", "returned");
        // Keep source facts when complete current records contain damaged timing; never infer PASSIVE.
        String visit = id(row, "visit", true), contact = id(row, "contact", true), episode = id(row, "episode", true);
        String selectedAid = id(row, "selectedAid", true); EvidenceIdentity.Origin origin = origin(row, "origin");
        if (origin == EvidenceIdentity.Origin.READER_REFERENCE) throw bad("Reader reference is not a selection origin");
        Map<String,Integer> scene = Map.of();
        try { scene = signals(object(row.get("scene"))); }
        catch (JSONException invalid) { recover(loss, invalid); }
        long on = -1, off = -1, wall = -1;
        try { on = time(row, "on", true); off = time(row, "off", true); wall = time(row, "wall", true); }
        catch (JSONException invalid) { recover(loss, invalid); on = off = wall = -1; }
        VisitTracker.ClockStamp clock = new VisitTracker.ClockStamp(-1, -1, "");
        {
            try {
                JSONObject stamp = object(row.get("clock")); fields(stamp, "elapsed", "wall", "bootId");
                long elapsed = time(stamp, "elapsed", true), stampedWall = time(stamp, "wall", true);
                if ((elapsed == -1) != (stampedWall == -1)) throw bad("Incomplete clock pair");
                clock = new VisitTracker.ClockStamp(elapsed, stampedWall, id(stamp, "bootId", true));
            } catch (JSONException invalid) { recover(loss, invalid); }
        }
        VisitTracker.Departure departure = new VisitTracker.Departure(scene, Map.of(), "", -1, false);
        {
            try { departure = readDeparture(object(row.get("departure")), clock); }
            catch (JSONException invalid) {
                recover(loss, invalid);
                // Valid source-scene facts can survive a damaged candidate proof.
                try { departure = new VisitTracker.Departure(signals(object(object(row.get("departure")).get("anchor"))), Map.of(), "", -1, false); }
                catch (JSONException ignored) { /* Fall back to the independently validated scene. */ }
            }
        }
        VisitTracker.SparseBoundary sparse = VisitTracker.SparseBoundary.unknown();
        {
            try { sparse = readSparse(object(row.get("sparse"))); }
            catch (JSONException invalid) { recover(loss, invalid); }
        }
        return new VisitTracker.State(visit, contact, episode, selectedAid, origin, on, off, wall, scene, clock, departure, sparse,
            bool(row,"selectionSinceOff"));
    }
    private static JSONObject writeTracker(VisitTracker.State value) throws JSONException {
        VisitTracker.ClockStamp clock = value.clock(); VisitTracker.Departure departure = value.departure();
        JSONObject row = new JSONObject().put("visit", value.visit()).put("contact", value.contact())
            .put("episode", value.episode()).put("selectedAid", value.selectedAid()).put("origin", value.origin().name())
            .put("on", value.on()).put("off", value.off()).put("wall", value.wall()).put("scene", signalObject(value.scene()))
            .put("selectionSinceOff",value.selectionSinceOff())
            .put("clock", new JSONObject().put("elapsed", clock.elapsed()).put("wall", clock.wall()).put("bootId", clock.bootId()))
            .put("departure", new JSONObject().put("anchor", signalObject(departure.anchor()))
                .put("candidate", signalObject(departure.candidate())).put("measurement", departure.measurement())
                .put("at", departure.at()).put("confirmed", departure.confirmed())
                .put("measurements", stringMap(departure.measurements())).put("observed", longMap(departure.observed())))
            .put("sparse", checked("sparse", () -> writeSparse(value.sparse())));
        checked("departure", () -> readDeparture(object(row.get("departure")), clock));
        readTracker(row, null); return row;
    }

    private static VisitTracker.Departure readDeparture(JSONObject value, VisitTracker.ClockStamp clock) throws JSONException {
        fields(value, "anchor", "candidate", "measurement", "at", "confirmed", "measurements", "observed");
        Map<String,Integer> anchor = signals(object(value.get("anchor"))), candidate = signals(object(value.get("candidate")));
        String measurement = id(value, "measurement", true); long at = time(value, "at", true);
        boolean confirmed = bool(value, "confirmed");
        if (candidate.isEmpty() ? !measurement.isEmpty() || at != -1 || confirmed : at < 0 || confirmed && measurement.isEmpty())
            throw bad("Incomplete departure evidence");
        Map<String,String> measurements = new LinkedHashMap<>(); Map<String,Long> observed = new LinkedHashMap<>();
        {
            JSONObject rows = object(value.get("measurements"));
            if (rows.length() > MAX_SIGNALS) throw bad("Too many departure measurements");
            for (String key : keys(rows)) {
                measuredRadio(key, candidate); measurements.put(key, id(rows.get(key), false));
            }
        }
        {
            JSONObject rows = object(value.get("observed"));
            if (rows.length() > MAX_SIGNALS) throw bad("Too many departure clocks");
            for (String key : keys(rows)) {
                measuredRadio(key, candidate); long observedAt = time(rows, key, false);
                if (observedAt > at) throw bad("Departure measurement after its source cutoff");
                observed.put(key, observedAt);
            }
        }
        if (!measurements.keySet().equals(observed.keySet())) throw bad("Departure measurement and clock keys differ");
        if (confirmed && (measurements.size() < 2 || !separatedRadios(anchor, candidate)
                || clock.bootId().isEmpty() || clock.elapsed() < at || clock.wall() < 0)) {
            throw bad("Unqualified persisted departure");
        }
        return new VisitTracker.Departure(anchor, candidate, measurement, at, confirmed, measurements, observed);
    }
    private static void measuredRadio(String key, Map<String,Integer> candidate) throws JSONException {
        featureKey(key); Integer level = candidate.get(key);
        if ((!key.startsWith("w:") && !key.startsWith("b:")) || level == null || level < -75 || level >= 0)
            throw bad("Departure identity does not describe a strong candidate radio");
    }
    private static boolean separatedRadios(Map<String,Integer> first, Map<String,Integer> second) {
        Set<String> left = strongRadios(first), right = strongRadios(second);
        return left.size() >= 2 && right.size() >= 2 && Collections.disjoint(left, right);
    }
    private static Set<String> strongRadios(Map<String,Integer> signals) {
        Set<String> result = new HashSet<>();
        signals.forEach((key, level) -> {
            if ((key.startsWith("w:") || key.startsWith("b:")) && level >= -75 && level < 0) result.add(key);
        });
        return result;
    }
    private static JSONObject stringMap(Map<String,String> values) throws JSONException {
        if (values == null || values.size() > MAX_SIGNALS) throw bad("String map outside bounds");
        JSONObject result = new JSONObject();
        for (String key : new TreeSet<>(values.keySet())) {
            if (values.get(key) == null) throw bad("Missing string map value");
            result.put(key, values.get(key));
        }
        return result;
    }
    private static JSONObject longMap(Map<String,Long> values) throws JSONException {
        if (values == null || values.size() > MAX_SIGNALS) throw bad("Clock map outside bounds");
        JSONObject result = new JSONObject();
        for (String key : new TreeSet<>(values.keySet())) {
            if (values.get(key) == null) throw bad("Missing clock map value");
            result.put(key, values.get(key));
        }
        return result;
    }

    private static VisitTracker.RadioReading readReading(JSONObject row) throws JSONException {
        fields(row, "key", "measurement", "at");
        String key = id(row, "key", true), measurement = id(row, "measurement", true); long at = time(row, "at", true);
        if (key.isEmpty() && measurement.isEmpty() && at == -1) return VisitTracker.RadioReading.unknown();
        featureKey(key);
        if (!key.startsWith("w:") || measurement.isBlank() || at < 0) throw bad("Invalid sparse Wi-Fi reading");
        return new VisitTracker.RadioReading(key, measurement, at);
    }
    private static VisitTracker.SparseBoundary readSparse(JSONObject row) throws JSONException {
        fields(row, "request", "bootId", "cutoff", "anchor", "firstAway", "secondAway", "returned");
        String request = id(row, "request", true), boot = id(row, "bootId", true); long cutoff = time(row, "cutoff", true);
        VisitTracker.RadioReading anchor = readReading(object(row.get("anchor"))), first = readReading(object(row.get("firstAway"))),
            second = readReading(object(row.get("secondAway"))), returned = readReading(object(row.get("returned")));
        if (unknown(anchor)) {
            if (cutoff != -1 || !unknown(first) || !unknown(second) || !unknown(returned)) throw bad("Sparse path without an anchor");
        } else {
            if (request.isBlank() || cutoff >= 0 && cutoff < anchor.at()) throw bad("Invalid sparse request cutoff");
            if (unknown(first)) {
                if (!unknown(second) || !unknown(returned)) throw bad("Sparse path missing first away reading");
            } else {
                if (cutoff < 0 || first.at() <= cutoff || first.key().equals(anchor.key())) throw bad("Invalid first away reading");
                if (unknown(second)) {
                    if (!unknown(returned)) throw bad("Sparse return without a second away reading");
                } else {
                    if (!second.key().equals(first.key()) || second.at() <= first.at()
                            || second.measurement().equals(first.measurement())) throw bad("Repeated or unordered away reading");
                    if (!unknown(returned) && (!returned.key().equals(anchor.key()) || returned.at() <= second.at()
                            || returned.measurement().equals(anchor.measurement()))) throw bad("Invalid sparse return reading");
                }
            }
        }
        return new VisitTracker.SparseBoundary(request, boot, cutoff, anchor, first, second, returned);
    }
    private static boolean unknown(VisitTracker.RadioReading value) { return value.at() == -1; }
    private static JSONObject writeReading(VisitTracker.RadioReading value) throws JSONException {
        return new JSONObject().put("key", value.key()).put("measurement", value.measurement()).put("at", value.at());
    }
    private static JSONObject writeSparse(VisitTracker.SparseBoundary value) throws JSONException {
        JSONObject row = new JSONObject().put("request", value.request()).put("bootId", value.bootId()).put("cutoff", value.cutoff())
            .put("anchor", writeReading(value.anchor())).put("firstAway", writeReading(value.firstAway()))
            .put("secondAway", writeReading(value.secondAway())).put("returned", writeReading(value.returned()));
        readSparse(row); return row;
    }
    private static void recover(Loss loss, JSONException invalid) throws JSONException {
        if (loss == null) throw invalid;
        loss.rejected++;
    }

    private static SceneMemory.Snapshot emptyScenes() { return new SceneMemory.Snapshot(SceneMemory.VERSION, List.of(), 0); }
    private static SceneMemory.Snapshot readScenes(JSONObject row, Loss loss) throws JSONException {
        fields(row, "version", "entries", "evictions");
        if (integer(row, "version") != SceneMemory.VERSION) throw bad("Unsupported scene memory version");
        long evictions = integer(row, "evictions");
        if (evictions < 0) throw bad("Negative scene eviction count");
        JSONArray all = array(row.get("entries"));
        Set<String> ids = new HashSet<>(); Map<String,JSONObject> unique = new LinkedHashMap<>();
        // Identity ambiguity must be resolved before either capacity budget can choose
        // a surviving card/calibration binding. Later and third duplicates cannot revive it.
        for (int i = 0; i < all.length(); i++) {
            try {
                JSONObject value = object(all.get(i)); String id = id(value, "id", false);
                if (!ids.add(id)) { loss.rejected += unique.remove(id) == null ? 1 : 2; continue; }
                unique.put(id, value);
            } catch (JSONException | IllegalArgumentException | NullPointerException invalid) { loss.rejected++; }
        }
        Map<String,Integer> cards = new HashMap<>(); List<SceneMemory.Entry> accepted = new ArrayList<>();
        for (JSONObject value : unique.values()) {
            if (accepted.size() == SceneMemory.MAX_SCENES) { loss.overflow++; continue; }
            try {
                SceneMemory.Entry entry = readScene(value);
                if (cards.getOrDefault(entry.aid(), 0) >= SceneMemory.PER_CARD) throw bad("Excess per-card scene");
                cards.merge(entry.aid(), 1, Integer::sum); accepted.add(entry);
            } catch (JSONException | IllegalArgumentException | NullPointerException invalid) { loss.rejected++; }
        }
        return new SceneMemory.Snapshot(SceneMemory.VERSION, accepted, evictions);
    }
    private static SceneMemory.Entry readScene(JSONObject row) throws JSONException {
        fields(row, "id", "aid", "witnesses");
        JSONArray witnesses = array(row.get("witnesses"));
        if (witnesses.length() < 2 || witnesses.length() > SceneMemory.MAX_WITNESSES) throw bad("Invalid scene witness count");
        List<SmartEngine.Sample> samples = new ArrayList<>();
        for (int i = 0; i < witnesses.length(); i++) samples.add(readSample(object(witnesses.get(i))));
        SceneMemory.Entry entry = new SceneMemory.Entry(id(row, "id", false), id(row, "aid", false), samples);
        if (!new SceneMemory().restore(new SceneMemory.Snapshot(SceneMemory.VERSION, List.of(entry), 0)))
            throw bad("Scene witnesses do not establish a mature context");
        return entry;
    }
    private static JSONObject writeScenes(SceneMemory.Snapshot value) throws JSONException {
        if (!new SceneMemory().restore(value)) throw bad("Invalid scene memory snapshot");
        JSONArray entries = new JSONArray();
        for (SceneMemory.Entry entry : value.entries()) {
            JSONObject row = new JSONObject().put("id", entry.id()).put("aid", entry.aid())
                .put("witnesses", checked("witnesses", () -> writeRows(entry.witnesses(), SceneMemory.MAX_WITNESSES, LearningPersistence::writeSample)));
            readScene(row); entries.put(row);
        }
        return new JSONObject().put("version", value.version()).put("entries", entries).put("evictions", value.evictions());
    }

    private static <T> List<T> rows(JSONObject root, String key, int max, Reader<T> reader, Loss loss) throws JSONException {
        if (!root.has(key)) return List.of();
        JSONArray array = array(root.get(key)); List<T> values = new ArrayList<>();
        // Continue past a damaged row to recover the following valid rows within the capacity budget.
        for (int i = 0; i < array.length(); i++) {
            if (values.size() == max) { loss.overflow += array.length() - i; break; }
            try { values.add(reader.read(object(array.get(i)))); }
            catch (JSONException | IllegalArgumentException | NullPointerException invalid) { loss.rejected++; }
        }
        return List.copyOf(values);
    }
    private static <T> JSONArray writeRows(List<T> values, int max, Writer<T> writer) throws JSONException {
        if (values == null || values.size() > max)
            throw new WriteException("MODEL_CAPACITY_EXCEEDED", "$", bad("Model row capacity exceeded"));
        JSONArray result = new JSONArray();
        for (int i = 0; i < values.size(); i++) {
            T value = values.get(i); result.put(checked("[" + i + "]", () -> writer.write(value)));
        }
        return result;
    }
    private static int readCounter(JSONObject root, String key, Loss loss) {
        try { return counter(integer(root, key)); }
        catch (JSONException invalid) { loss.rejected++; return 0; }
    }
    private static int counter(long value) throws JSONException {
        if (value < 0 || value > MAX_COUNTER) throw bad("Model counter outside bounds");
        return (int) value;
    }
    private static Map<String,Integer> signals(JSONObject row) throws JSONException {
        if (row.length() > MAX_SIGNALS) throw bad("Too many feature keys");
        Map<String,Integer> result = new LinkedHashMap<>();
        for (String key : keys(row)) {
            featureKey(key); long value = integer(row, key);
            if (value < -32768 || value > 32767) throw bad("Feature value outside bounds");
            result.put(key, (int) value);
        }
        return Map.copyOf(result);
    }
    private static JSONObject signalObject(Map<String,Integer> values) throws JSONException {
        if (values == null || values.size() > MAX_SIGNALS) throw bad("Too many feature keys");
        JSONObject result = new JSONObject();
        for (String key : new TreeSet<>(values.keySet())) {
            if (values.get(key) == null) throw bad("Missing feature value");
            result.put(key, values.get(key));
        }
        signals(result); return result;
    }
    private static void featureKey(String value) throws JSONException {
        id(value, false);
        if (value.length() < 3 || value.charAt(1) != ':') throw bad("Invalid feature key");
    }
    private static int hour(JSONObject row) throws JSONException {
        long hour = integer(row, "h"); if (hour < 0 || hour > 23) throw bad("Invalid hour"); return (int) hour;
    }
    private static long time(JSONObject row, String key, boolean unknown) throws JSONException {
        long value = integer(row, key);
        if (value < (unknown ? -1 : 0)) throw bad("Invalid timestamp");
        return value;
    }
    private static long integer(JSONObject row, String key) throws JSONException {
        Object value = row.get(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) throw bad("Expected exact finite integer");
        return ((Number) value).longValue();
    }
    private static boolean bool(JSONObject row, String key) throws JSONException {
        Object value = row.get(key); if (!(value instanceof Boolean)) throw bad("Expected boolean"); return (Boolean) value;
    }
    private static String id(JSONObject row, String key, boolean empty) throws JSONException { return id(row.get(key), empty); }
    private static String id(Object value, boolean empty) throws JSONException {
        if (!(value instanceof String)) throw bad("Expected identifier string");
        String text = (String) value;
        if ((!empty && text.isBlank()) || text.length() > MAX_ID_CHARS) throw bad("Identifier outside bounds");
        for (int i = 0; i < text.length(); i++) if (Character.isISOControl(text.charAt(i))) throw bad("Control character in identifier");
        return text;
    }
    private static JSONObject object(Object value) throws JSONException {
        if (!(value instanceof JSONObject)) throw bad("Expected object"); return (JSONObject) value;
    }
    private static JSONArray array(Object value) throws JSONException {
        if (!(value instanceof JSONArray)) throw bad("Expected row array"); return (JSONArray) value;
    }
    private static List<String> keys(JSONObject row) {
        List<String> result = new ArrayList<>(); row.keys().forEachRemaining(result::add); return result;
    }
    private static void fields(JSONObject row, String... required) throws JSONException {
        if (row.length() != required.length) throw bad("Incomplete current record");
        allowedFields(row, required);
    }
    private static void allowedFields(JSONObject row, String... allowed) throws JSONException {
        Set<String> names = new HashSet<>(Arrays.asList(allowed));
        if (row.length() > names.size()) throw bad("Too many object fields");
        for (String key : keys(row)) if (!names.contains(key)) throw bad("Unexpected model field");
    }

    /** Bound org.json recursion and reject ambiguous duplicate fields before a model is parsed. */
    private static void envelope(String encoded) throws JSONException {
        validateEnvelope(encoded, MAX_JSON_CHARS, MAX_JSON_DEPTH, MAX_SEPARATORS);
    }
    /** Shared strict syntax admission; each storage format retains its own size/depth budget. */
    static void validateEnvelope(String encoded, int maxChars, int maxDepth, int maxSeparators) throws JSONException {
        if (encoded == null || encoded.isBlank() || encoded.length() > maxChars) throw bad("Model payload size rejected");
        Envelope parser = new Envelope(encoded, maxDepth, maxSeparators); parser.value(0); parser.space();
        if (parser.at != encoded.length()) throw bad("Trailing model data");
    }
    /** Strict grammar is necessary because Android JSONTokener also accepts array holes and trailing commas. */
    private static final class Envelope {
        private final String text;
        private final int maxDepth, maxSeparators;
        private int at, separators;
        Envelope(String text, int maxDepth, int maxSeparators) {
            this.text = text; this.maxDepth = maxDepth; this.maxSeparators = maxSeparators;
        }
        private void space() {
            while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++;
        }
        private boolean take(char c) {
            space(); if (at < text.length() && text.charAt(at) == c) { at++; return true; } return false;
        }
        private void require(char c) throws JSONException { if (!take(c)) throw bad("Invalid model JSON syntax"); }
        private void comma() throws JSONException {
            require(','); if (++separators > maxSeparators) throw bad("Model item limit exceeded");
        }
        private void value(int depth) throws JSONException {
            space(); if (at >= text.length()) throw bad("Incomplete model JSON");
            char c = text.charAt(at);
            if (c == '{' || c == '[') {
                if (depth >= maxDepth) throw bad("Model nesting limit exceeded");
                at++;
                if (c == '{') {
                    Set<String> keys = new HashSet<>(); if (take('}')) return;
                    do {
                        space(); int start = at; quoted();
                        Object key = new JSONTokener(text.substring(start, at)).nextValue();
                        if (!(key instanceof String) || !keys.add((String) key)) throw bad("Duplicate model field");
                        require(':'); value(depth + 1);
                        if (take('}')) return; comma();
                    } while (true);
                }
                if (take(']')) return;
                do { value(depth + 1); if (take(']')) return; comma(); } while (true);
            }
            if (c == '"') { quoted(); return; }
            for (String literal : List.of("true", "false", "null")) {
                if (text.startsWith(literal, at)) { at += literal.length(); return; }
            }
            number();
        }
        private void quoted() throws JSONException {
            if (at >= text.length() || text.charAt(at++) != '"') throw bad("Expected JSON string");
            while (at < text.length()) {
                char c = text.charAt(at++);
                if (c == '"') return;
                if (c < 32) throw bad("Control character in JSON string");
                if (c != '\\') continue;
                if (at == text.length()) throw bad("Incomplete JSON escape");
                char escape = text.charAt(at++);
                if (escape == 'u') {
                    for (int i = 0; i < 4; i++) {
                        if (at == text.length()) throw bad("Invalid Unicode escape");
                        char hex = text.charAt(at++);
                        if (!(hex >= '0' && hex <= '9' || hex >= 'a' && hex <= 'f' || hex >= 'A' && hex <= 'F'))
                            throw bad("Invalid Unicode escape");
                    }
                } else if ("\"\\/bfnrt".indexOf(escape) < 0) throw bad("Invalid JSON escape");
            }
            throw bad("Unterminated JSON string");
        }
        private void number() throws JSONException {
            if (at < text.length() && text.charAt(at) == '-') at++;
            if (at >= text.length() || !digit(text.charAt(at))) throw bad("Invalid JSON value");
            if (text.charAt(at) == '0') at++;
            else while (at < text.length() && digit(text.charAt(at))) at++;
            if (at < text.length() && text.charAt(at) == '.') { at++; digits(); }
            if (at < text.length() && (text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
                at++; if (at < text.length() && (text.charAt(at) == '+' || text.charAt(at) == '-')) at++; digits();
            }
        }
        private void digits() throws JSONException {
            int start = at; while (at < text.length() && digit(text.charAt(at))) at++;
            if (start == at) throw bad("Incomplete JSON number");
        }
        private static boolean digit(char c) { return c >= '0' && c <= '9'; }
    }
    private static JSONException bad(String message) { return new JSONException(message); }
    private LearningPersistence() {}
}
