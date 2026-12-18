package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.SelectionCalibration;
import io.github.tinelese.nfccardcontrol.core.SelectionCalibration.*;
import org.json.*;
import java.util.*;

/** Current schema persists complete replayable feedback and frozen action constraints. */
public final class CalibrationPersistence {
    public static final int MAX_JSON_CHARS = 4194304, MAX_JSON_DEPTH = 16;
    private static final int MAX_SEPARATORS = 262144, MAX_ID_CHARS = 256;
    private CalibrationPersistence() {}

    public static String encode(Snapshot snapshot) throws JSONException {
        validate(snapshot);
        JSONObject root = new JSONObject().put("version", snapshot.version()).put("lastFeedbackWall", snapshot.lastFeedbackWall());
        JSONArray contexts = new JSONArray(), pending = new JSONArray();
        for (ContextSnapshot context : snapshot.contexts()) contexts.put(writeContext(context));
        for (PendingSnapshot p : snapshot.pending()) pending.put(writePending(p));
        root.put("contexts", contexts).put("pending", pending).put("consumedVisits", strings(snapshot.consumedVisits()))
            .put("consumedMeasurements", strings(snapshot.consumedMeasurements())).put("spentFeedbackIds", strings(snapshot.spentFeedbackIds()));
        String encoded = root.toString(); envelope(encoded); return encoded;
    }
    /** Decode is complete and atomic; callers catch JSONException for this separate preference key. */
    public static Snapshot decode(String encoded) throws JSONException {
        envelope(encoded);
        try {
            JSONTokener tokenizer = new JSONTokener(encoded); Object value = tokenizer.nextValue();
            if (!(value instanceof JSONObject) || tokenizer.nextClean() != 0) throw bad("Expected one object");
            JSONObject root = (JSONObject) value;
            keys(root, "version", "lastFeedbackWall", "contexts", "pending", "consumedVisits", "consumedMeasurements", "spentFeedbackIds");
            long version = integer(root, "version");
            if (version != SelectionCalibration.SNAPSHOT_VERSION) throw bad("Unsupported calibration version; no weight-only migration");
            List<ContextSnapshot> contexts = new ArrayList<>(); JSONArray rows = array(root, "contexts", 0, SelectionCalibration.MAX_CONTEXTS);
            for (int i = 0; i < rows.length(); i++) contexts.add(readContext(object(rows.get(i))));
            List<PendingSnapshot> pending = new ArrayList<>(); rows = array(root, "pending", 0, SelectionCalibration.MAX_PENDING);
            for (int i = 0; i < rows.length(); i++) pending.add(readPending(object(rows.get(i))));
            Snapshot snapshot = new Snapshot((int) version, contexts, pending,
                readStrings(array(root, "consumedVisits", 0, SelectionCalibration.MAX_IDENTITIES)),
                readStrings(array(root, "consumedMeasurements", 0, SelectionCalibration.MAX_IDENTITIES)),
                readStrings(array(root, "spentFeedbackIds", 0, SelectionCalibration.MAX_IDENTITIES)), integer(root, "lastFeedbackWall"));
            validate(snapshot); return snapshot;
        } catch (IllegalArgumentException | NullPointerException exception) { throw bad("Invalid calibration record"); }
    }
    public static boolean restore(SelectionCalibration calibration, String encoded) throws JSONException {
        if (calibration == null) throw bad("Missing calibration instance"); return calibration.restore(decode(encoded));
    }
    private static JSONObject writeContext(ContextSnapshot context) throws JSONException {
        JSONArray feedbacks = new JSONArray();
        for (StrongFeedback f : context.feedbacks()) feedbacks.put(new JSONObject().put("feedbackId", f.feedbackId())
            .put("prediction", writePending(f.prediction())).put("target", f.target()).put("source", f.source().name()).put("feedbackWall", f.feedbackWall()));
        return new JSONObject().put("context", context.context()).put("weights", numbers(context.weights())).put("feedbacks", feedbacks)
            .put("lastPredictionWall", context.lastPredictionWall()).put("lastFeedbackWall", context.lastFeedbackWall())
            .put("lastUsedWall", context.lastUsedWall()).put("acceptedFeedback", context.acceptedFeedback())
            .put("revision", context.revision()).put("qualityEpoch", context.qualityEpoch());
    }
    private static ContextSnapshot readContext(JSONObject row) throws JSONException {
        keys(row, "context", "weights", "feedbacks", "lastPredictionWall", "lastFeedbackWall", "lastUsedWall", "acceptedFeedback", "revision", "qualityEpoch");
        List<StrongFeedback> feedbacks = new ArrayList<>(); JSONArray rows = array(row, "feedbacks", 0, SelectionCalibration.MAX_FEEDBACK_PER_CONTEXT);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject f = object(rows.get(i)); keys(f, "feedbackId", "prediction", "target", "source", "feedbackWall");
            feedbacks.add(new StrongFeedback(string(f, "feedbackId"), readPending(object(f.get("prediction"))), string(f, "target"),
                FeedbackSource.valueOf(string(f, "source")), integer(f, "feedbackWall")));
        }
        return new ContextSnapshot(string(row, "context"), readNumbers(array(row, "weights", SelectionCalibration.DIMENSIONS, SelectionCalibration.DIMENSIONS)),
            feedbacks, integer(row, "lastPredictionWall"), integer(row, "lastFeedbackWall"), integer(row, "lastUsedWall"),
            integer(row, "acceptedFeedback"), integer(row, "revision"), integer(row, "qualityEpoch"));
    }
    private static JSONObject writeAction(Action action) throws JSONException {
        return new JSONObject().put("kind", action.kind().name()).put("target", action.target());
    }
    private static Action readAction(Object value) throws JSONException {
        JSONObject action = object(value); keys(action, "kind", "target");
        return new Action(ActionKind.valueOf(string(action, "kind")), optionalString(action, "target"));
    }
    private static JSONObject writeConstraints(ActionConstraints constraints) throws JSONException {
        return new JSONObject().put("minimumScore", constraints.minimumScore())
            .put("vetoTargets", strings(new ArrayList<>(new TreeSet<>(constraints.vetoTargets()))));
    }
    private static ActionConstraints readConstraints(Object value) throws JSONException {
        JSONObject object = object(value); keys(object, "minimumScore", "vetoTargets");
        List<String> targets = readStrings(array(object, "vetoTargets", 0, SelectionCalibration.MAX_CANDIDATES));
        Set<String> vetoes = new HashSet<>(targets);
        if (vetoes.size() != targets.size()) throw bad("Duplicate action veto");
        return new ActionConstraints(finite(object.get("minimumScore")), vetoes);
    }
    private static JSONObject writePending(PendingSnapshot p) throws JSONException {
        FrozenExample e = p.example(); JSONArray candidates = new JSONArray();
        for (Candidate c : e.candidates()) {
            JSONArray values = new JSONArray(); for (double number : c.features().values()) values.put(number);
            candidates.put(new JSONObject().put("id", c.id()).put("baseScore", c.baseScore()).put("executable", c.executable())
                .put("features", new JSONObject().put("knownMask", c.features().knownMask()).put("values", values)));
        }
        JSONObject example = new JSONObject().put("id", e.id()).put("context", e.context()).put("visitId", e.visitId())
            .put("measurementId", e.measurementId()).put("predictedTarget", e.predictedTarget()).put("baselineAction", writeAction(e.baselineAction()))
            .put("minimumMargin", e.minimumMargin()).put("predictionWall", e.predictionWall()).put("measurementWall", e.measurementWall())
            .put("evidenceQualified", e.evidenceQualified()).put("candidates", candidates).put("actionConstraints", writeConstraints(e.actionConstraints()));
        return new JSONObject().put("example", example).put("baselineRankTarget", p.baselineRankTarget()).put("shadowRankTarget", p.shadowRankTarget())
            .put("baselineAction", writeAction(p.baselineAction())).put("shadowAction", writeAction(p.shadowAction()))
            .put("shadowScores", numbers(p.shadowScores())).put("commonMask", p.commonMask()).put("revision", p.revision()).put("qualityEpoch", p.qualityEpoch())
            .put("shadowMinimumMargin", p.shadowMinimumMargin());
    }
    private static PendingSnapshot readPending(JSONObject row) throws JSONException {
        keys(row, "example", "baselineRankTarget", "shadowRankTarget", "baselineAction", "shadowAction", "shadowScores", "commonMask", "revision", "qualityEpoch", "shadowMinimumMargin");
        JSONObject e = object(row.get("example"));
        keys(e, "id", "context", "visitId", "measurementId", "predictedTarget", "baselineAction", "minimumMargin", "predictionWall", "measurementWall", "evidenceQualified", "candidates", "actionConstraints");
        JSONArray rows = array(e, "candidates", 2, SelectionCalibration.MAX_CANDIDATES); List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject c = object(rows.get(i)); keys(c, "id", "baseScore", "executable", "features");
            JSONObject feature = object(c.get("features")); keys(feature, "knownMask", "values");
            int mask = mask(feature, "knownMask"); List<Double> numbers = readNumbers(array(feature, "values", SelectionCalibration.DIMENSIONS, SelectionCalibration.DIMENSIONS));
            double[] values = new double[SelectionCalibration.DIMENSIONS];
            for (int j = 0; j < values.length; j++) {
                values[j] = numbers.get(j); if ((mask & (1 << j)) == 0 && values[j] != 0) throw bad("Noncanonical missing feature");
            }
            candidates.add(new Candidate(string(c, "id"), new Features(values, mask), finite(c.get("baseScore")), bool(c, "executable")));
        }
        FrozenExample example = new FrozenExample(string(e, "id"), string(e, "context"), string(e, "visitId"), string(e, "measurementId"),
            optionalString(e, "predictedTarget"), readAction(e.get("baselineAction")), finite(e.get("minimumMargin")),
            integer(e, "predictionWall"), integer(e, "measurementWall"), bool(e, "evidenceQualified"), candidates,
            readConstraints(e.get("actionConstraints")));
        List<Double> shadowScores = readNumbers(array(row, "shadowScores", candidates.size(), candidates.size()));
        String shadowRank = optionalString(row, "shadowRankTarget"); Action shadowAction = readAction(row.get("shadowAction"));
        return new PendingSnapshot(example, optionalString(row, "baselineRankTarget"), shadowRank,
            readAction(row.get("baselineAction")), shadowAction, shadowScores,
            mask(row, "commonMask"), integer(row, "revision"), integer(row, "qualityEpoch"),
            finite(row.get("shadowMinimumMargin")));
    }
    private static int mask(JSONObject object, String key) throws JSONException {
        long value = integer(object, key); if (value < 0 || value >= 1 << SelectionCalibration.DIMENSIONS) throw bad("Invalid feature mask"); return (int) value;
    }
    private static void validate(Snapshot snapshot) throws JSONException {
        if (!new SelectionCalibration().restore(snapshot)) throw bad("Calibration state cannot be replayed or violates core invariants");
    }
    private static JSONArray numbers(List<Double> values) throws JSONException {
        JSONArray array = new JSONArray(); for (Double value : values) array.put(finite(value)); return array;
    }
    private static JSONArray strings(List<String> values) { JSONArray array = new JSONArray(); for (String value : values) array.put(value); return array; }
    private static List<Double> readNumbers(JSONArray array) throws JSONException {
        List<Double> values = new ArrayList<>(); for (int i = 0; i < array.length(); i++) values.add(finite(array.get(i))); return List.copyOf(values);
    }
    private static List<String> readStrings(JSONArray array) throws JSONException {
        List<String> values = new ArrayList<>(); for (int i = 0; i < array.length(); i++) values.add(string(array.get(i))); return List.copyOf(values);
    }
    private static double finite(Object value) throws JSONException {
        if (!(value instanceof Number) || !Double.isFinite(((Number) value).doubleValue())) throw bad("Expected finite number"); return ((Number) value).doubleValue();
    }
    private static long integer(JSONObject object, String key) throws JSONException {
        Object value = object.get(key); if (!(value instanceof Integer) && !(value instanceof Long)) throw bad("Expected exact integer"); return ((Number) value).longValue();
    }
    private static boolean bool(JSONObject object, String key) throws JSONException {
        Object value = object.get(key); if (!(value instanceof Boolean)) throw bad("Expected boolean"); return (Boolean) value;
    }
    private static String optionalString(JSONObject object, String key) throws JSONException {
        Object value = object.get(key); return value instanceof String && ((String) value).isEmpty() ? "" : string(value);
    }
    private static String string(JSONObject object, String key) throws JSONException { return string(object.get(key)); }
    private static String string(Object value) throws JSONException {
        if (!(value instanceof String)) throw bad("Expected string ID"); String id = (String) value;
        if (id.isBlank() || id.length() > MAX_ID_CHARS) throw bad("Invalid ID length"); return id;
    }
    private static JSONObject object(Object value) throws JSONException { if (!(value instanceof JSONObject)) throw bad("Expected object row"); return (JSONObject) value; }
    private static JSONArray array(JSONObject object, String key, int min, int max) throws JSONException {
        Object value = object.get(key); if (!(value instanceof JSONArray)) throw bad("Expected array"); JSONArray array = (JSONArray) value;
        if (array.length() < min || array.length() > max) throw bad("Array limit"); return array;
    }
    private static void keys(JSONObject object, String... names) throws JSONException {
        if (object.length() != names.length) throw bad("Unknown/missing field"); for (String name : names) if (!object.has(name)) throw bad("Missing field");
    }
    private static void envelope(String encoded) throws JSONException {
        LearningPersistence.validateEnvelope(encoded, MAX_JSON_CHARS, MAX_JSON_DEPTH, MAX_SEPARATORS);
    }
    private static JSONException bad(String message) { return new JSONException(message); }
}
