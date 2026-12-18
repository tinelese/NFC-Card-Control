package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** RF visit grouping never erases the causal source of the selected card. */
public final class VisitTracker {
    public record ClockStamp(long elapsed, long wall, String bootId) {
        public ClockStamp { bootId = clean(bootId); }
        public static ClockStamp unknown() { return new ClockStamp(-1, -1, ""); }
    }
    public record Departure(Map<String,Integer> anchor, Map<String,Integer> candidate,
                            String measurement, long at, boolean confirmed,
                            Map<String,String> measurements, Map<String,Long> observed) {
        public Departure(Map<String,Integer> anchor, Map<String,Integer> candidate, String measurement, long at, boolean confirmed) {
            this(anchor, candidate, measurement, at, confirmed, Map.of(), Map.of());
        }
        public Departure {
            anchor = copy(anchor); candidate = copy(candidate); measurement = clean(measurement);
            measurements = measurements == null ? Map.of() : Map.copyOf(measurements);
            observed = observed == null ? Map.of() : Map.copyOf(observed);
        }
        public static Departure unknown() { return new Departure(Map.of(), Map.of(), "", -1, false); }
    }
    public record RadioReading(String key, String measurement, long at) {
        public RadioReading { key = clean(key); measurement = clean(measurement); }
        public static RadioReading unknown() { return new RadioReading("", "", -1); }
    }
    /** Positive A -> B -> A observations delimit a weak visit; they do not prove distance or gate acceptance. */
    public record SparseBoundary(String request, String bootId, long cutoff, RadioReading anchor,
                                 RadioReading firstAway, RadioReading secondAway, RadioReading returned) {
        public SparseBoundary {
            request = clean(request); bootId = clean(bootId);
            if (anchor == null) anchor = RadioReading.unknown();
            if (firstAway == null) firstAway = RadioReading.unknown();
            if (secondAway == null) secondAway = RadioReading.unknown();
            if (returned == null) returned = RadioReading.unknown();
        }
        public static SparseBoundary unknown() { return new SparseBoundary("", "", -1, null, null, null, null); }
    }
    public record State(String visit, String contact, String episode, String selectedAid,
                        EvidenceIdentity.Origin origin, long on, long off, long wall,
                        Map<String,Integer> scene, ClockStamp clock, Departure departure, SparseBoundary sparse, boolean selectionSinceOff) {
        public State(String visit, String contact, String episode, String selectedAid, EvidenceIdentity.Origin origin,
                     long on, long off, long wall, Map<String,Integer> scene, ClockStamp clock, Departure departure, SparseBoundary sparse) {
            this(visit,contact,episode,selectedAid,origin,on,off,wall,scene,clock,departure,sparse,true);
        }
        public State(String visit, String contact, String episode, String selectedAid, EvidenceIdentity.Origin origin,
                     long on, long off, long wall, Map<String,Integer> scene, ClockStamp clock, Departure departure) {
            this(visit, contact, episode, selectedAid, origin, on, off, wall, scene, clock, departure, SparseBoundary.unknown());
        }
        public State(String visit, String contact, String episode, String selectedAid, EvidenceIdentity.Origin origin,
                     long on, long off, long wall, Map<String,Integer> scene) {
            this(visit, contact, episode, selectedAid, origin, on, off, wall, scene, ClockStamp.unknown(),
                new Departure(scene, Map.of(), "", -1, false));
        }
        public State {
            visit = clean(visit); contact = clean(contact); episode = clean(episode); selectedAid = clean(selectedAid);
            Objects.requireNonNull(origin); scene = copy(scene);
            if (clock == null) clock = ClockStamp.unknown();
            if (departure == null) departure = Departure.unknown();
            if (sparse == null) sparse = SparseBoundary.unknown();
        }
    }
    private final String bootId;
    private String visit = "", contact = "", episode = "", selectedAid = "";
    private String latestRequestId = "";
    private String boundFromContact = "", boundToContact = "";
    private EvidenceIdentity.Origin origin = EvidenceIdentity.Origin.PASSIVE;
    private long on = -1, off = -1, wall = -1;
    private Map<String,Integer> scene = Map.of();
    private ClockStamp clock = ClockStamp.unknown();
    private Departure departure = Departure.unknown();
    private SparseBoundary sparse = SparseBoundary.unknown();
    private RadioReading latestWifi = RadioReading.unknown();
    private boolean timeQualified;
    private boolean selectionSinceOff = true, continuationEligible;

    public VisitTracker() { this(""); }
    public VisitTracker(String bootId) { this.bootId = clean(bootId); }

    public synchronized void begin(String nextContact, String aid, SmartEngine.Frame frame,
                                   long observedAt, long wallNow, boolean manual) {
        begin(nextContact, aid, frame, observedAt, observedAt, wallNow, manual);
    }
    /** sampledElapsed/wallNow are one clock read pair; observedAt may be an older delivered RF event. */
    public synchronized void begin(String nextContact, String aid, SmartEngine.Frame frame,
                                   long observedAt, long sampledElapsed, long wallNow, boolean manual) {
        begin(nextContact, aid, frame, Map.of(), observedAt, sampledElapsed, wallNow, manual);
    }
    /** Only native per-feature acquisitions qualify a boundary; an envelope ID is not a radio measurement. */
    public synchronized void begin(String nextContact, String aid, SmartEngine.Frame frame, Map<String,String> measurements,
                                   long observedAt, long sampledElapsed, long wallNow, boolean manual) {
        stamp(sampledElapsed, wallNow);
        if (Objects.equals(contact, nextContact) || observedAt < 0 || observedAt > sampledElapsed || observedAt < on) return;
        boolean separated = off >= 0 && observedAt >= off && observedAt - off > TapExplorer.RETAP_MS;
        SmartEngine.Frame current = frame == null ? null : frame.current(Math.min(observedAt, sampledElapsed));
        Map<String,Integer> fresh = current == null ? Map.of() : current.signals();
        RadioReading wifi = singleWifi(current, measurements);
        boolean changedCard = !selectedAid.isEmpty() && !clean(aid).isEmpty() && !selectedAid.equals(aid);
        continuationEligible = separated && on >= 0 && off >= on && !selectionSinceOff && !changedCard && !manual;
        if (changedCard && !manual) {
            // Observing a different actual card does not transfer the previous card's manual/native qualification.
            origin = EvidenceIdentity.Origin.UNATTRIBUTED; latestRequestId = "";
            episode = "unattributed:" + UUID.randomUUID();
            departure = new Departure(strongRadios(fresh).size() >= 2 ? fresh : scene, Map.of(), "", -1, false);
            sparse = new SparseBoundary(episode, bootId, -1, wifi, null, null, null);
        }
        boolean changedScene = separatedRadios(scene, fresh);
        if (intervened() && !changedCard) observeSparse(wifi, overlappingWifi(current));
        boolean sparseReturn = timeQualified && off >= on && on >= 0 && observedAt > off
            && valid(wifi) && valid(sparse.returned()) && wifi.equals(sparse.returned());
        boolean returned = intervened() && (sparseReturn || timeQualified && departure.confirmed() && strongRadios(fresh).size() >= 2);
        if (intervened() && !returned && off >= 0 && separatedRadios(departure.anchor(), fresh)
                && departure.candidate().isEmpty()) {
            // A real later RF contact can be our first observation of the away place.
            // Its measurement identity is still required; this seed is not a confirmation.
            departure = new Departure(departure.anchor(), fresh, "", observedAt, false);
        }
        if (visit.isEmpty() || separated || changedScene || returned) visit = UUID.randomUUID().toString();
        if (returned || !intervened() && (separated || changedScene)) {
            episode = ""; origin = EvidenceIdentity.Origin.PASSIVE; departure = Departure.unknown();
            sparse = SparseBoundary.unknown(); latestRequestId = "";
        }
        boundFromContact = boundToContact = "";
        contact = nextContact; selectedAid = aid; on = observedAt; off = -1; wall = wallNow;
        if (!fresh.isEmpty()) scene = Map.copyOf(fresh);
        latestWifi = wifi;
        if (intervened() && !valid(sparse.anchor()) && valid(wifi))
            sparse = new SparseBoundary(sparse.request().isEmpty() ? episode : sparse.request(), bootId, -1, wifi, null, null, null);
        if (intervened() && strongRadios(departure.anchor()).size() < 2 && strongRadios(fresh).size() >= 2)
            departure = new Departure(fresh, Map.of(), "", -1, false);
        if (manual) {
            if (intervened() || changedCard) { episode = ""; latestRequestId = ""; }
            origin = EvidenceIdentity.Origin.MANUAL; departure = Departure.unknown();
            sparse = SparseBoundary.unknown();
        }
    }
    /** Bind two ingress names for the same still-active contact without another visit or source vote. */
    public synchronized boolean bindContact(String expected, String nativeContact) {
        if (expected == null || expected.isEmpty() || nativeContact == null || nativeContact.isEmpty()
                || !contact.equals(expected) || on < 0 || off >= on) return false;
        boundFromContact = expected; boundToContact = nativeContact; contact = nativeContact;
        return true;
    }
    public synchronized void off(long at, long wallNow) {
        off(at, at, wallNow);
    }
    public synchronized void off(long at, long sampledElapsed, long wallNow) {
        stamp(sampledElapsed, wallNow);
        if (on >= 0 && at >= on && at >= off && at <= sampledElapsed) {
            boolean endingContact = off < on;
            off = at; wall = wallNow;
            if (endingContact) selectionSinceOff = false;
            if (intervened() && timeQualified && sparse.cutoff() < 0 && valid(sparse.anchor()) && at >= sparse.anchor().at())
                sparse = new SparseBoundary(sparse.request(), bootId, at, sparse.anchor(), null, null, null);
        }
    }
    public synchronized void selected(String aid, String request, EvidenceIdentity.Origin source, long elapsed, long wallNow) {
        stamp(elapsed, wallNow); select(aid, request, source, wallNow);
    }
    private void select(String aid, String request, EvidenceIdentity.Origin source, long wallNow) {
        if (source == null || source == EvidenceIdentity.Origin.PASSIVE) return;
        selectionSinceOff = true; continuationEligible = false;
        boolean continuingIntervention = intervened() && (source == EvidenceIdentity.Origin.MODEL
            || source == EvidenceIdentity.Origin.EXPLORATION || source == EvidenceIdentity.Origin.UNATTRIBUTED);
        latestRequestId = clean(request);
        selectedAid = clean(aid); origin = source; wall = wallNow;
        if (!continuingIntervention || episode.isEmpty()) episode = clean(request).isEmpty() ? UUID.randomUUID().toString() : request;
        // A new hardware execution needs evidence after that execution, even in the same causal episode.
        departure = intervened() ? new Departure(scene, Map.of(), "", -1, false) : Departure.unknown();
        sparse = intervened() ? new SparseBoundary(latestRequestId.isEmpty() ? episode : latestRequestId,
            bootId, -1, valid(latestWifi) && clock.elapsed() >= latestWifi.at() && clock.elapsed() - latestWifi.at() <= 90000
                ? latestWifi : RadioReading.unknown(), null, null, null) : SparseBoundary.unknown();
    }
    /** Two distinct fresh radio measurements outside the intervention scene establish departure.
     * Missing scans, a changed provisional reader UUID, or elapsed waiting alone do not.
     */
    public synchronized void observe(SmartEngine.Frame frame, Map<String,String> measurements, long elapsed, long wallNow) {
        stamp(elapsed, wallNow);
        if (frame == null) return;
        SmartEngine.Frame current = frame.current(elapsed);
        Map<String,Integer> fresh = current.signals();
        if (!fresh.isEmpty()) scene = Map.copyOf(fresh);
        latestWifi = singleWifi(current, measurements);
        if (!intervened() || !timeQualified) return;
        if (!valid(sparse.anchor()) && valid(latestWifi) && on >= 0 && off < on)
            sparse = new SparseBoundary(sparse.request().isEmpty() ? episode : sparse.request(), bootId, -1, latestWifi, null, null, null);
        observeSparse(latestWifi, overlappingWifi(current));
        if (measurements == null || measurements.isEmpty()
                || on >= 0 && off < on && departure.candidate().isEmpty()) return;
        Map<String,Integer> anchor = departure.anchor();
        if (strongRadios(anchor).size() < 2) {
            // An outside-field preparation may precede the first actual environment observation.
            if (strongRadios(fresh).size() >= 2) departure = new Departure(fresh, Map.of(), "", -1, false);
            return;
        }
        if (!separatedRadios(anchor, fresh)) {
            if (!departure.confirmed()) departure = new Departure(anchor, Map.of(), "", -1, false);
            return;
        }
        Set<String> measured = measuredRadios(current, measurements);
        if (measured.size() < 2) return;
        Map<String,String> ids = new HashMap<>(); Map<String,Long> times = new HashMap<>();
        for (String key : measured) { ids.put(key, measurements.get(key)); times.put(key, current.observed().get(key)); }
        long at = times.values().stream().mapToLong(Long::longValue).max().orElse(-1);
        long independent = measured.stream().filter(key -> !clean(departure.measurements().get(key)).isEmpty()
            && !ids.get(key).equals(departure.measurements().get(key))
            && times.get(key) > departure.observed().getOrDefault(key, Long.MAX_VALUE)).count();
        boolean corroborated = independent >= 2 && matchingRadios(departure.candidate(), fresh);
        if (departure.confirmed()) return;
        departure = new Departure(anchor, fresh, ids.values().stream().sorted().findFirst().orElse(""), at,
            corroborated, ids, times);
    }
    private void observeSparse(RadioReading reading, boolean overlapping) {
        if (!timeQualified || !intervened() || !valid(sparse.anchor()) || sparse.cutoff() < 0) return;
        if (overlapping) { resetSparseAway(); return; }
        // A missing scan/permission or a connection heartbeat supplies no new fact about the positive A -> B chain.
        if (!valid(reading)) return;
        if (reading.at() <= sparse.cutoff() || reading.at() <= sparse.anchor().at()) return;
        if (valid(sparse.secondAway()) && reading.at() < sparse.secondAway().at()) return;
        if (reading.key().equals(sparse.anchor().key())) {
            if (valid(sparse.secondAway()) && later(reading, sparse.secondAway())
                    && !reading.measurement().equals(sparse.anchor().measurement()))
                sparse = new SparseBoundary(sparse.request(), bootId, sparse.cutoff(), sparse.anchor(),
                    sparse.firstAway(), sparse.secondAway(), reading);
            else if (!valid(sparse.returned())) resetSparseAway();
            return;
        }
        // The first away observation follows an actual RF off. Subsequent observations may arrive at the away reader.
        if (!valid(sparse.firstAway()) && !(on >= 0 && off >= on)) return;
        if (!valid(sparse.firstAway()) || !reading.key().equals(sparse.firstAway().key())) {
            sparse = new SparseBoundary(sparse.request(), bootId, sparse.cutoff(), sparse.anchor(), reading, null, null);
        } else if (later(reading, sparse.firstAway()) && !reading.measurement().equals(sparse.firstAway().measurement())) {
            sparse = new SparseBoundary(sparse.request(), bootId, sparse.cutoff(), sparse.anchor(),
                sparse.firstAway(), reading, null);
        }
    }
    private void resetSparseAway() {
        sparse = new SparseBoundary(sparse.request(), sparse.bootId(), sparse.cutoff(), sparse.anchor(), null, null, null);
    }
    private static RadioReading singleWifi(SmartEngine.Frame frame, Map<String,String> measurements) {
        if (frame == null || measurements == null) return RadioReading.unknown();
        List<String> visible = frame.signals().keySet().stream().filter(key -> key.startsWith("w:"))
            .collect(java.util.stream.Collectors.toList());
        // Do not discard a shared but weaker AP and turn two overlapping scenes into singleton scenes.
        if (visible.size() != 1) return RadioReading.unknown();
        String key = visible.get(0), measurement = clean(measurements.get(key));
        long at = frame.observed().getOrDefault(key, -1L); int level = frame.signals().get(key);
        return key.length() > 2 && level >= -75 && level < 0 && !measurement.isEmpty() && at >= 0
            ? new RadioReading(key, measurement, at) : RadioReading.unknown();
    }
    private static boolean overlappingWifi(SmartEngine.Frame frame) {
        return frame != null && frame.signals().keySet().stream().filter(key -> key.startsWith("w:")).limit(2).count() > 1;
    }
    private static boolean valid(RadioReading value) {
        return value != null && value.key().startsWith("w:") && value.key().length() > 2 && !value.measurement().isEmpty() && value.at() >= 0;
    }
    private static boolean later(RadioReading value, RadioReading previous) { return value.at() > previous.at(); }
    private static Set<String> measuredRadios(SmartEngine.Frame frame, Map<String,String> measurements) {
        Set<String> result = strongRadios(frame.signals());
        result.removeIf(key -> clean(measurements.get(key)).isEmpty() || frame.observed().getOrDefault(key, -1L) < 0);
        return result;
    }
    public synchronized EvidenceIdentity identity(String measurement, EvidenceIdentity.Origin override) {
        // PASSIVE is never an escape hatch from a still-live model/exploration episode.
        EvidenceIdentity.Origin resolved = override == null || intervened()
            && override == EvidenceIdentity.Origin.PASSIVE ? origin : override;
        return new EvidenceIdentity(contact, visit, measurement, episode, resolved);
    }
    public synchronized EvidenceIdentity.Origin origin() { return origin; }
    public synchronized boolean allowsContinuation() { return continuationEligible && !selectionSinceOff && intervened(); }
    public synchronized String visitId() { return visit; }
    public synchronized boolean timeQualified() { return timeQualified; }
    public synchronized void remapSignals(Map<String,String> aliases) {
        scene = MemoryPolicy.remapSignals(scene, aliases);
        SmartEngine.Frame original = new SmartEngine.Frame(departure.candidate(), Set.of(), departure.at(), 0, departure.observed());
        SmartEngine.Frame mapped = MemoryPolicy.remapFrame(original, aliases);
        EvidenceIdentity identity = new EvidenceIdentity("", "", "", "", EvidenceIdentity.Origin.UNATTRIBUTED, departure.measurements());
        Map<String,String> remappedIds = MemoryPolicy.remapIdentity(identity, original, aliases).featureMeasurements();
        Map<String,String> ids = new HashMap<>(); Map<String,Long> times = new HashMap<>();
        for (String key : strongRadios(mapped.signals())) if (!clean(remappedIds.get(key)).isEmpty() && mapped.observed().getOrDefault(key, -1L) >= 0) {
            ids.put(key, remappedIds.get(key)); times.put(key, mapped.observed().get(key));
        }
        departure = new Departure(MemoryPolicy.remapSignals(departure.anchor(), aliases),
            mapped.signals(), departure.measurement(), departure.at(), departure.confirmed(),
            ids, times);
        if (departure.confirmed() && !validDeparture(departure, clock.elapsed()))
            departure = new Departure(departure.anchor(), Map.of(), "", -1, false);
        latestWifi = remapReading(latestWifi, aliases);
        sparse = new SparseBoundary(sparse.request(), sparse.bootId(), sparse.cutoff(), remapReading(sparse.anchor(), aliases),
            remapReading(sparse.firstAway(), aliases), remapReading(sparse.secondAway(), aliases), remapReading(sparse.returned(), aliases));
        if (!validSparse(sparse, clock.elapsed())) sparse = SparseBoundary.unknown();
    }
    private static RadioReading remapReading(RadioReading value, Map<String,String> aliases) {
        if (!valid(value)) return RadioReading.unknown();
        String key = MemoryPolicy.remapSignals(Map.of(value.key(), -50), aliases).keySet().iterator().next();
        return new RadioReading(key, value.measurement(), value.at());
    }
    public synchronized State snapshot() { return new State(visit, contact, episode, selectedAid, origin, on, off, wall, scene, clock, departure, sparse,selectionSinceOff); }
    /** Preserve provenance even across reboot/clock uncertainty; only same-boot RF continuity is restored. */
    public synchronized boolean restore(State state, long elapsed, long nowWall) {
        if (state == null) return false;
        selectionSinceOff = state.selectionSinceOff(); continuationEligible = false;
        latestRequestId = "";
        visit=state.visit(); contact=state.contact(); episode=state.episode(); selectedAid=state.selectedAid(); origin=state.origin();
        on=state.on(); off=state.off(); wall=state.wall(); scene=state.scene(); clock=state.clock(); departure=state.departure(); sparse=state.sparse();
        latestWifi = RadioReading.unknown();
        timeQualified = !bootId.isEmpty() && bootId.equals(clock.bootId()) && consistent(clock, elapsed, nowWall);
        if (!timeQualified || on > elapsed || off > elapsed) {
            selectionSinceOff = true;
            timeQualified = false;
            on = off = -1; contact = ""; visit = "";
            departure = new Departure(departure.anchor().isEmpty() ? scene : departure.anchor(), Map.of(), "", -1, false);
            sparse = SparseBoundary.unknown();
        } else {
            if (!validDeparture(departure, clock.elapsed()))
                departure = new Departure(departure.anchor(), Map.of(), "", -1, false);
            if (!bootId.equals(sparse.bootId()) || !validSparse(sparse, clock.elapsed())) sparse = SparseBoundary.unknown();
        }
        return true;
    }
    /** A late cancellation must not restore over a newer request or an explicit user selection. */
    public synchronized boolean rollbackSelection(String request, State previous, long elapsed, long wall) {
        if (clean(request).isEmpty() || !request.equals(latestRequestId) || previous == null) return false;
        String aliasFrom = boundFromContact, aliasTo = boundToContact;
        boolean bound = contact.equals(aliasTo) && previous.contact().equals(aliasFrom)
            && previous.on() == on && previous.visit().equals(visit);
        boolean restored = restore(previous, elapsed, wall);
        if (restored && bound) bindContact(aliasFrom, aliasTo);
        return restored;
    }
    private void stamp(long elapsed, long wallNow) {
        if (elapsed < 0 || wallNow < 0 || clock.elapsed() >= 0 && !consistent(clock, elapsed, wallNow)) {
            departure = new Departure(departure.anchor(), Map.of(), "", -1, false);
            sparse = SparseBoundary.unknown(); latestWifi = RadioReading.unknown();
        }
        if (elapsed < 0 || wallNow < 0) { timeQualified = false; return; }
        timeQualified = !bootId.isEmpty() && (clock.elapsed() < 0 || consistent(clock, elapsed, wallNow));
        clock = new ClockStamp(elapsed, wallNow, bootId);
    }
    private static boolean consistent(ClockStamp stamp, long elapsed, long wall) {
        return stamp.elapsed() >= 0 && stamp.wall() >= 0 && elapsed >= stamp.elapsed() && wall >= stamp.wall()
            && Math.abs((wall - stamp.wall()) - (elapsed - stamp.elapsed())) <= 5000;
    }
    private static boolean validDeparture(Departure value, long now) {
        if (value.candidate().isEmpty()) return !value.confirmed();
        if (value.measurement().isEmpty() || value.at() < 0 || value.at() > now
                || !separatedRadios(value.anchor(), value.candidate())) return false;
        long measured = strongRadios(value.candidate()).stream().filter(key -> !clean(value.measurements().get(key)).isEmpty()
            && value.observed().getOrDefault(key, -1L) >= 0 && value.observed().get(key) <= value.at()).count();
        return measured >= 2;
    }
    private static boolean validSparse(SparseBoundary value, long now) {
        if (!valid(value.anchor())) return value.cutoff() == -1
            && !valid(value.firstAway()) && !valid(value.secondAway()) && !valid(value.returned());
        if (value.request().isEmpty() || value.bootId().isEmpty() || value.anchor().at() > now
                || value.cutoff() < -1 || value.cutoff() > now || value.cutoff() >= 0 && value.cutoff() < value.anchor().at()) return false;
        if (!valid(value.firstAway())) return !valid(value.secondAway()) && !valid(value.returned());
        if (value.cutoff() < 0 || value.firstAway().at() <= value.cutoff() || value.firstAway().at() > now
                || value.firstAway().key().equals(value.anchor().key())) return false;
        if (!valid(value.secondAway())) return !valid(value.returned());
        if (!value.secondAway().key().equals(value.firstAway().key()) || !later(value.secondAway(), value.firstAway())
                || value.secondAway().measurement().equals(value.firstAway().measurement()) || value.secondAway().at() > now) return false;
        return !valid(value.returned()) || value.returned().key().equals(value.anchor().key())
            && later(value.returned(), value.secondAway()) && value.returned().at() <= now
            && !value.returned().measurement().equals(value.anchor().measurement());
    }
    private boolean intervened() { return origin == EvidenceIdentity.Origin.MODEL || origin == EvidenceIdentity.Origin.EXPLORATION
        || origin == EvidenceIdentity.Origin.UNATTRIBUTED; }
    private static Set<String> strongRadios(Map<String,Integer> values) {
        Set<String> keys = new HashSet<>();
        values.forEach((key, value) -> { if ((key.startsWith("w:") || key.startsWith("b:")) && value >= -75 && value < 0) keys.add(key); });
        return keys;
    }
    private static boolean separatedRadios(Map<String,Integer> first, Map<String,Integer> second) {
        Set<String> left = strongRadios(first), right = strongRadios(second);
        return left.size() >= 2 && right.size() >= 2 && Collections.disjoint(left, right);
    }
    private static boolean matchingRadios(Map<String,Integer> first, Map<String,Integer> second) {
        Set<String> left = strongRadios(first), right = strongRadios(second), common = new HashSet<>(left);
        common.retainAll(right);
        return common.size() >= 2 && common.size() >= .7 * Math.max(left.size(), right.size());
    }
    private static String clean(String value) { return value == null ? "" : value; }
    private static Map<String,Integer> copy(Map<String,Integer> values) { return values == null ? Map.of() : Map.copyOf(values); }
    public synchronized void clear() {
        visit="";contact="";episode="";selectedAid="";origin=EvidenceIdentity.Origin.PASSIVE;
        latestRequestId="";
        selectionSinceOff=true;continuationEligible=false;
        on=off=wall=-1;scene=Map.of();clock=ClockStamp.unknown();departure=Departure.unknown();
        sparse=SparseBoundary.unknown();latestWifi=RadioReading.unknown();timeQualified=false;
    }
}
