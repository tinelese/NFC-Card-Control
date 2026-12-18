package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Bounded matching of current RF metadata and ST reader commands with card responses removed. */
public final class ReaderProfileMatcher {
    public record Event(int technology, int kind, long micros, int command) {
        public Event(int technology, int kind, long micros) { this(technology, kind, micros, 0); }
    }
    public static final long TRIAL_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    public record Profile(String aid, List<Event> events, boolean settled, long wall, String contact, EvidenceIdentity.Origin origin,
                          boolean trialEligible, long lastSeen) {
        public Profile(String aid,List<Event> events,boolean settled,long wall,String contact,EvidenceIdentity.Origin origin,boolean trialEligible) {
            this(aid,events,settled,wall,contact,origin,trialEligible,wall);
        }
        public Profile(String aid, List<Event> events) { this(aid, events, true); }
        public Profile(String aid, List<Event> events, boolean settled) { this(aid, events, settled, 0, ""); }
        public Profile(String aid, List<Event> events, boolean settled, long wall, String contact) {
            this(aid, events, settled, wall, contact, EvidenceIdentity.Origin.UNATTRIBUTED);
        }
        public Profile(String aid, List<Event> events, boolean settled, long wall, String contact, EvidenceIdentity.Origin origin) {
            this(aid, events, settled, wall, contact, origin, false);
        }
        public Profile {
            events = List.copyOf(events);
            contact = contact == null ? "" : contact;
            origin = origin == null ? EvidenceIdentity.Origin.UNATTRIBUTED : origin;
            if(lastSeen<wall) throw new IllegalArgumentException("Presence precedes original observation");
            if (trialEligible && (settled || !Set.of(EvidenceIdentity.Origin.EXPLORATION, EvidenceIdentity.Origin.UNATTRIBUTED,
                    EvidenceIdentity.Origin.PASSIVE,
                    EvidenceIdentity.Origin.MANUAL,EvidenceIdentity.Origin.NATIVE_RESULT).contains(origin) || wall <= 0
                    || contact.isEmpty() || contact.length() > 120)) throw new IllegalArgumentException("Invalid trial provenance");
        }
        public boolean supportsLabel() {
            return origin == EvidenceIdentity.Origin.PASSIVE
                || origin == EvidenceIdentity.Origin.MANUAL || origin == EvidenceIdentity.Origin.NATIVE_RESULT;
        }
        public boolean explicitContact() {
            return settled && wall > 0 && !contact.isEmpty()
                && (origin == EvidenceIdentity.Origin.MANUAL || origin == EvidenceIdentity.Origin.NATIVE_RESULT);
        }
    }
    public record Hit(String aid, int rawLength, int commandLength, int support, int strength) {}
    public record Analysis(String aid, Map<String,Integer> scores, List<Hit> hits, String reason, boolean evidenceReady) {
        public Analysis(String aid, Map<String,Integer> scores, List<Hit> hits, String reason) { this(aid, scores, hits, reason, false); }
    }
    public enum RequestReason {
        EXACT_MATCH, ADAPTIVE_MATCH, FIRST_REQUEST_UNIT_TRIAL, INVALID_CONTEXT, SOURCE_UNAVAILABLE, MISSING_COVERAGE,
        INCOMPLETE_REQUEST, UNKNOWN_DETAILS, COMPETING_REQUEST, TIMING_OR_SEQUENCE
    }
    public record RelationCounts(int active, int complete, int unavailable) {}
    public enum UnavailableReason { MODEL, SOURCE_UNCONFIRMED, EXPIRED, SAME_CONTACT, FUTURE_TIME, MISSING_PROVENANCE }
    /** Bounded diagnostic of the same decision used by request qualification.
     * Counts describe stored rows, never independent confirmations or gate results. */
    public record RequestDecision(String aid, RequestReason reason, Set<String> missingCoverage,
                                  Set<String> conflictingAids, Map<String,RelationCounts> relations,
                                  Map<UnavailableReason,Integer> unavailableReasons, Set<String> completeMatches) {
        public RequestDecision(String aid, RequestReason reason, Set<String> missingCoverage,
                               Set<String> conflictingAids, Map<String,RelationCounts> relations) {
            this(aid, reason, missingCoverage, conflictingAids, relations, Map.of(), Set.of());
        }
        public RequestDecision {
            missingCoverage = Set.copyOf(missingCoverage); conflictingAids = Set.copyOf(conflictingAids);
            relations = Map.copyOf(relations); unavailableReasons = Map.copyOf(unavailableReasons);
            completeMatches = Set.copyOf(completeMatches);
        }
        /** Conflict is independent of the primary diagnostic (for example, an
         * incomplete tail can still be shared by two known access requests). */
        public boolean conflict() { return conflictingAids.size() > 1; }
        public String summary() {
            String why = switch (reason) {
                case EXACT_MATCH -> "已知关系中唯一完整请求（精确），仅未确认试用";
                case ADAPTIVE_MATCH -> "已知关系中唯一完整请求（独立时序），仅未确认试用";
                case FIRST_REQUEST_UNIT_TRIAL -> "已知关系中唯一首请求单元（精确），仅未确认试用；后续仍需核对";
                case INVALID_CONTEXT -> "当前接触或可选卡无效";
                case SOURCE_UNAVAILABLE -> "关系来源、年龄或接触不可用";
                case MISSING_COVERAGE -> "尚无可用完整请求关系";
                case INCOMPLETE_REQUEST -> "当前请求不完整或缺实际前锚点";
                case UNKNOWN_DETAILS -> "请求操作数或技术没有对应关系";
                case COMPETING_REQUEST -> "多卡请求关系冲突";
                case TIMING_OR_SEQUENCE -> "请求时序或完整序列不匹配";
            };
            return why + (unavailableReasons.isEmpty() ? "" : " · 不可用原因=" + new TreeMap<>(unavailableReasons))
                + (missingCoverage.isEmpty() ? "" : " · 模板未知=" + new TreeSet<>(missingCoverage))
                + (conflictingAids.isEmpty() ? "" : " · 竞争卡=" + new TreeSet<>(conflictingAids))
                + " · 关系[可用/完整/不可用]=" + new TreeMap<>(relations).entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue().active() + "/" + e.getValue().complete() + "/" + e.getValue().unavailable())
                    .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        }
    }
    private record Detail(int raw, int commands, boolean rawLimited, boolean informative, boolean opaqueQualified) {
        Detail(int raw, int commands) { this(raw, commands, false, false, false); }
        boolean ready() { return informative || opaqueQualified; }
        int strength() { return Math.max(rawLimited ? Math.min(raw, 4) : raw,
            commands >= 3 ? Math.min(10, commands + 3) : commands == 2 ? 6 : 0); }
    }
    public static int match(List<Event> current, List<Event> stored) { return detail(current, stored).strength(); }
    private static Detail detail(List<Event> current, List<Event> stored) {
        if (current.size() > 60 || stored.size() > 60) return new Detail(0, 0);
        if (ProtocolFeatures.pollingOnly(current) || ProtocolFeatures.pollingOnly(stored)) return new Detail(0, 0);
        if (ProtocolFeatures.requestConflict(current, stored)) return new Detail(0, 0);
        int raw = sequence(current, stored, false);
        boolean requestOnly = ProtocolFeatures.hasRequestShape(current) || ProtocolFeatures.hasRequestShape(stored);
        List<Event> weakCurrent = requestOnly ? ProtocolFeatures.opcodeView(current) : current;
        List<Event> weakStored = requestOnly ? ProtocolFeatures.opcodeView(stored) : stored;
        return new Detail(raw, Math.max(sequence(commands(weakCurrent), commands(weakStored), true), ProtocolFeatures.strict(weakCurrent, weakStored)),
            current.stream().anyMatch(e -> e.command() != 0),
            !requestOnly && Math.max(sequence(commands(current), commands(stored), true, true), ProtocolFeatures.strict(current, stored, true)) >= 2,
            current.stream().noneMatch(e -> e.command() != 0) && sequence(current, stored, false, false, true) >= 6);
    }
    /** Do not join across RF reset/off or backwards clock jumps. Ignore transmitted card response bytes. */
    public static List<Event> commands(List<Event> input) {
        List<Event> out = new ArrayList<>();
        long last = -1;
        for (Event e : input) {
            if (e.kind() == 16 || e.kind() == 17 || last >= 0 && e.micros() < last) {
                if (!out.isEmpty() && out.get(out.size() - 1).command() != 0) out.add(new Event(0, 0, 0));
            }
            last = e.micros();
            if (e.command() == 0) continue;
            // ST Type A receive formats 1/3 and kind 9/25 refer to the same command family.
            int tech = e.technology() == 101 || e.technology() == 103 ? 1 : e.technology();
            Event normalized = new Event(tech, e.command(), e.micros(), e.command());
            if (!out.isEmpty() && out.get(out.size() - 1).equals(normalized)) continue;
            out.add(normalized);
        }
        return List.copyOf(out);
    }
    private static int sequence(List<Event> a, List<Event> b, boolean semantic) {
        return sequence(a, b, semantic, false);
    }
    private static int sequence(List<Event> a, List<Event> b, boolean semantic, boolean informativeOnly) {
        return sequence(a, b, semantic, informativeOnly, false);
    }
    private static int sequence(List<Event> a, List<Event> b, boolean semantic, boolean informativeOnly, boolean opaqueOnly) {
        int minimum = semantic ? 3 : 4, best = 0;
        for (int i = 0; i <= a.size() - minimum; i++) for (int j = 0; j <= b.size() - minimum; j++) {
            int count = 0;
            int firstKind = -1;
            boolean distinct = false;
            int firstCommand = 0;
            boolean allKnown = true, distinctCommands = false, informative = false;
            for (int k = 0; k < 8 && i + k < a.size() && j + k < b.size(); k++) {
                Event x = a.get(i+k), y = b.get(j+k);
                if (x.kind() == 16 || x.kind() == 17 || y.kind() == 16 || y.kind() == 17) break;
                if (semantic && (x.command() == 0 || y.command() == 0)) break;
                if (x.technology() != y.technology() || x.kind() != y.kind()) break;
                // Never fall back to coarse raw kind matching when both commands are known and disagree.
                if (!semantic && x.command() != 0 && y.command() != 0 && x.command() != y.command()) break;
                if (k > 0) {
                    long dx = x.micros() - a.get(i+k-1).micros(), dy = y.micros() - b.get(j+k-1).micros();
                    if (dx <= 0 || dy <= 0 || dx > 1000000 || dy > 1000000
                            || Math.abs(dx - dy) > Math.max(100, dy * .01)) break;
                }
                count++;
                informative |= ProtocolFeatures.accessCommand(x.command());
                allKnown &= x.command() != 0 && y.command() != 0;
                if (firstCommand == 0) firstCommand = x.command();
                else if (x.command() != 0 && firstCommand != x.command()) distinctCommands = true;
                if (firstKind < 0) firstKind = x.kind(); else if (firstKind != x.kind()) distinct = true;
                if (count >= minimum && distinct && (!allKnown || distinctCommands) && (!informativeOnly || informative)
                        && (!opaqueOnly || opaqueWindow(a, i, count) && opaqueWindow(b, j, count))) best = Math.max(best, count);
            }
        }
        return best;
    }
    /** Opaque current metadata needs several event classes and a measured timing shape, not a
     * repeated RX/activation cycle or a uniform four-event prefix seen twice.
     * It remains a conservative 95-point candidate, never immediate readiness.
     */
    private static boolean opaqueWindow(List<Event> events, int start, int count) {
        if (count < 6) return false;
        List<Integer> keys = new ArrayList<>(); long shortest = Long.MAX_VALUE, longest = 0;
        for (int i = 0; i < count; i++) {
            Event event = events.get(start + i);
            if (event.command() != 0) return false;
            keys.add(event.technology() * 256 + event.kind());
            if (i > 0) {
                long gap = event.micros() - events.get(start + i - 1).micros();
                if (gap <= 0 || gap > 1000000) return false;
                shortest = Math.min(shortest, gap); longest = Math.max(longest, gap);
            }
        }
        if (new HashSet<>(keys).size() < 3 || longest - shortest < Math.max(100, shortest / 4)) return false;
        for (int period = 1; period <= count / 2; period++) {
            boolean repeated = true;
            for (int i = period; i < count; i++) if (!keys.get(i).equals(keys.get(i % period))) { repeated = false; break; }
            if (repeated) return false;
        }
        return true;
    }
    /** Explicit targets qualify once; an exact typed passive request may be tried once.
     * Inferred readiness still needs independent contacts, never repeated packet counts. */
    public static Analysis analyze(List<Event> current, List<Profile> profiles) {
        return analyze(current, profiles, "");
    }
    public static Analysis analyze(List<Event> current, List<Profile> profiles, String currentContact) {
        if (profiles.isEmpty()) {
            String reason = ProtocolFeatures.pollingOnly(current) ? "仅重复轮询，不能识别读卡器或判定成败"
                : current.size() < 2 ? "特征不足" : "没有匹配关联";
            return new Analysis("",Map.of(),List.of(),reason,false);
        }
        Map<String,List<Detail>> grouped = new TreeMap<>();
        Map<String,Long> readySupport = new TreeMap<>(), informativeSupport = new TreeMap<>();
        Map<String,Long> fastSupport = new TreeMap<>(), distinguishingSupport = new TreeMap<>(), firstSupport = new TreeMap<>();
        Map<String,List<Profile>> independent = new TreeMap<>();
        List<Profile> ordered = new ArrayList<>(profiles);
        ordered.sort(Comparator.comparingInt(ReaderProfileMatcher::retentionRank).reversed());
        List<Profile> eligibleProfiles = ordered.stream().filter(p -> p.settled() && p.supportsLabel()
                && !p.aid().isEmpty() && p.wall() > 0 && !p.contact().isEmpty())
            .collect(java.util.stream.Collectors.toList());
        for (Profile p : independentContacts(eligibleProfiles, currentContact)) {
            List<Profile> own = independent.computeIfAbsent(p.aid(), k -> new ArrayList<>());
            if (own.stream().anyMatch(old -> p.contact().equals(old.contact()))) continue;
            own.add(p);
        }
        Map<List<Event>,Detail> measuredDetails = new HashMap<>();
        Map<List<Event>,Integer> strictLengths = new HashMap<>();
        Map<List<Event>,Boolean> wholeRequests = new HashMap<>();
        independent.forEach((aid, own) -> {
            List<Detail> details = own.stream().map(p -> measuredDetails.computeIfAbsent(p.events(),
                    events -> detail(current, events))).collect(java.util.stream.Collectors.toList());
            Map<Integer,Integer> adaptive = details.stream().filter(d -> d.commands() >= 2).count() >= 2
                ? Map.of() : ProtocolFeatures.adaptive(current, own);
            Map<Integer,Integer> adaptiveInformative = details.stream().filter(Detail::informative).count() >= 2
                ? Map.of() : ProtocolFeatures.adaptive(current, own, true);
            for (int i = 0; i < own.size(); i++) {
                Profile profile = own.get(i);
                Detail base = details.get(i);
                int strictLength = strictLengths.computeIfAbsent(profile.events(), events -> strictTemplateLength(current, events));
                // A typed passive contact can corroborate a repeated request shape.
                // One exact typed request may be tried; immediate readiness still needs
                // independent support and it never becomes an explicit teacher.
                boolean wholeRequest = strictLength >= 2 && wholeRequests.computeIfAbsent(profile.events(),
                    events -> wholeTemplateRequest(current, events));
                boolean passiveRequest = profile.origin() == EvidenceIdentity.Origin.PASSIVE && profile.wall() > 0
                    && !profile.contact().isEmpty() && ProtocolFeatures.hasRequestShape(current)
                    && ProtocolFeatures.hasRequestShape(profile.events()) && wholeRequest;
                // Exact whole-request repetition is command evidence for an
                // explicit target too. Its provenance still supplies one contact;
                // counting the repeated packets cannot manufacture more support.
                boolean explicitRequest = profile.explicitContact() && wholeRequest;
                Detail d = new Detail(base.raw(), Math.max(Math.max(base.commands(), adaptive.getOrDefault(i, 0)),
                        passiveRequest || explicitRequest ? strictLength : 0), base.rawLimited(),
                    base.informative() || adaptiveInformative.getOrDefault(i, 0) >= 2 || passiveRequest, base.opaqueQualified());
                if (d.strength() >= 4) {
                    grouped.computeIfAbsent(aid, k -> new ArrayList<>()).add(d);
                    if (d.ready() || strictLength >= 2) distinguishingSupport.merge(aid, 1L, Long::sum);
                    if (explicitRequest)
                        fastSupport.merge(aid, 1L, Long::sum);
                    if (passiveRequest && !profile.contact().equals(currentContact))
                        firstSupport.merge(aid,1L,Long::sum);
                }
            }
        });
        List<Hit> hits = new ArrayList<>(); Map<String,Integer> scores = new TreeMap<>();
        grouped.forEach((aid, data) -> {
            readySupport.put(aid, data.stream().filter(Detail::ready).count());
            informativeSupport.put(aid, data.stream().filter(Detail::informative).count());
            data.sort(Comparator.comparingInt(Detail::strength).reversed());
            // A single long segment cannot outweigh two independently established shorter associations.
            int strength = data.get(Math.min(1, data.size()-1)).strength();
            hits.add(new Hit(aid, data.stream().mapToInt(Detail::raw).max().orElse(0),
                data.stream().mapToInt(Detail::commands).max().orElse(0), data.size(), strength));
            if (data.size() >= 2) scores.put(aid, 80);
        });
        hits.sort(Comparator.comparingInt(Hit::strength).reversed().thenComparing(Hit::aid));
        List<Hit> ready = hits.stream().filter(h -> readySupport.getOrDefault(h.aid(), 0L) >= 2
            || fastSupport.getOrDefault(h.aid(), 0L) > 0 || firstSupport.getOrDefault(h.aid(),0L)>0).collect(java.util.stream.Collectors.toList());
        String selected = "";
        // A longer old phase must not outweigh another card's informative later phase.
        // Public discovery-only overlap remains a candidate, not competing identity proof.
        if (ready.size() == 1 && hits.stream().noneMatch(h -> !h.aid().equals(ready.get(0).aid())
                && distinguishingSupport.getOrDefault(h.aid(), 0L) > 0)) selected = ready.get(0).aid();
        else if (!ready.isEmpty() && informativeSupport.values().stream().allMatch(count -> count == 0)
                && fastSupport.isEmpty()
                && current.stream().noneMatch(e -> e.kind() == 16 || e.kind() == 17)) {
            // Current RF metadata within one uninterrupted window may distinguish a full
            // sequence from its shared prefix. This never grants immediate readiness,
            // and cannot overrule a competing phase or decoded access command.
            Hit best = ready.get(0);
            int competitor = hits.stream().filter(h -> !h.aid().equals(best.aid())).mapToInt(Hit::strength).max().orElse(0);
            if (best.strength() >= 6 && best.strength() - competitor >= 2) selected = best.aid();
        }
        boolean evidenceReady = !selected.isEmpty() && (informativeSupport.getOrDefault(selected, 0L) >= 2
            || fastSupport.getOrDefault(selected, 0L) > 0);
        if (!selected.isEmpty()) {
            String winner = selected;
            Hit hit = hits.stream().filter(h -> h.aid().equals(winner)).findFirst().orElseThrow();
            scores.put(selected, evidenceReady ? hit.commandLength() == 2 ? 98 : 100 : 95);
        }
        String reason = !selected.isEmpty() ? fastSupport.getOrDefault(selected, 0L) > 0
                ? "明确目标接触的区分协议模板精确匹配" : "独立协议支持及区分片段匹配"
            : ProtocolFeatures.pollingOnly(current) ? "仅重复轮询，不能识别读卡器或判定成败"
            : current.size() < 2 ? "特征不足" : hits.isEmpty() ? "没有匹配关联"
            : scores.isEmpty() ? "独立关联不足2次" : ready.isEmpty() ? "仅公共前缀或低区分度元数据，等待有区分度的协议阶段"
            : "多卡协议重叠，等待现场消歧";
        return new Analysis(selected, Map.copyOf(scores), List.copyOf(hits), reason, evidenceReady);
    }
    /** Conflicting snapshots cannot let list order choose a convenient sample.
     * Repeated identical rows still provide only one independent contact. */
    private static List<Profile> independentContacts(List<Profile> profiles, String currentContact) {
        Map<List<String>,Profile> contacts = new LinkedHashMap<>(); Set<List<String>> conflicts = new HashSet<>();
        for (Profile p : profiles) {
            if (p.contact().isEmpty() || p.contact().equals(currentContact)) continue;
            List<String> key = List.of(p.aid(), p.contact());
            if (conflicts.contains(key)) continue;
            Profile previous = contacts.putIfAbsent(key, p);
            if (previous != null && !previous.events().equals(p.events())) {
                contacts.remove(key); conflicts.add(key);
            }
        }
        return new ArrayList<>(contacts.values());
    }
    /** Typed readiness needs every phase and operand. A single interior public
     * poll may still vary under the older measured-time alignment rule; removing
     * its event retains the actual anchor timestamps and never removes access. */
    private static boolean wholeTemplateRequest(List<Event> current, List<Event> stored) {
        if (!ProtocolFeatures.hasRequestShape(current) && !ProtocolFeatures.hasRequestShape(stored)) return true;
        if (ProtocolFeatures.completeRequestMatch(current, stored)) return true;
        if (ProtocolFeatures.strictRequests(current, stored) < 3) return false;
        for (int side = 0; side < 2; side++) {
            List<Event> events = side == 0 ? current : stored;
            for (int i = 1; i + 1 < events.size(); i++) {
                Event event = events.get(i);
                if (event.command() != 0x26 && event.command() != 0x52) continue;
                Event previous = events.get(i - 1), next = events.get(i + 1);
                if (previous.command() == 0 || next.command() == 0 || event.micros() <= previous.micros()
                        || next.micros() <= event.micros() || event.micros() - previous.micros() > 1000000
                        || next.micros() - event.micros() > 1000000
                        || next.micros() - previous.micros() > 1000000) continue;
                List<Event> withoutPoll = new ArrayList<>(events); withoutPoll.remove(i);
                if (side == 0 ? ProtocolFeatures.completeRequestMatch(withoutPoll, stored)
                        : ProtocolFeatures.completeRequestMatch(current, withoutPoll)) return true;
            }
        }
        return false;
    }
    /** Request operands are opaque fingerprint details. Their exact match can identify
     * a previously labelled exchange, never an authenticated sector or reader result. */
    private static int strictTemplateLength(List<Event> current, List<Event> stored) {
        if (current.size() > 60 || stored.size() > 60 || ProtocolFeatures.pollingOnly(current)
                || ProtocolFeatures.pollingOnly(stored) || ProtocolFeatures.requestConflict(current, stored)) return 0;
        if (ProtocolFeatures.hasRequestShape(current) || ProtocolFeatures.hasRequestShape(stored)) {
            int length = ProtocolFeatures.strictRequests(current, stored);
            // Repeating the entire measured request does not add a different
            // access. The bounded similarity view may contain more copies than
            // the stored view; exact whole-unit coverage still supplies its pair.
            return length >= 2 ? length : ProtocolFeatures.completeRequestMatch(current, stored) ? 2 : 0;
        }
        return Math.max(sequence(commands(current), commands(stored), true, true), ProtocolFeatures.strict(current, stored, true));
    }
    /** A reference to prior explicit evidence, not a new success or protocol label.
     * Shared specific fingerprints and inferred-only histories cannot teach another modality. */
    public static String explicitReference(List<Event> current, List<Profile> profiles, String aid) {
        if (aid == null || aid.isEmpty() || !aid.equals(analyze(current, profiles).aid())) return "";
        return profiles.stream().filter(p -> aid.equals(p.aid()) && p.explicitContact()
                && strictTemplateLength(current, p.events()) >= 2 && wholeTemplateRequest(current, p.events()))
            .max(Comparator.comparingLong(Profile::wall).thenComparing(Profile::contact))
            .map(Profile::contact).orElse("");
    }
    /** Runtime reference authority includes usable observed rivals. A mature
     * teacher's provenance cannot prove that a shared current request is unique. */
    public static String explicitReference(List<Event> current, List<Profile> profiles, List<Profile> observed,
                                           String aid, String contact, long wall, Set<String> eligible) {
        if (aid == null || !eligible.contains(aid) || contact == null || contact.isEmpty()) return "";
        RequestDecision decision = completeRequestDecision(current, observed, profiles, contact, wall, eligible);
        if (decision.conflict() || decision.reason() == RequestReason.FIRST_REQUEST_UNIT_TRIAL) return "";
        List<Profile> teachers = profiles.stream().filter(p -> eligible.contains(p.aid()) && p.settled() && p.supportsLabel()
                && p.wall() > 0 && wall >= p.lastSeen() && !p.contact().isEmpty() && !contact.equals(p.contact()))
            .collect(java.util.stream.Collectors.toList());
        return explicitReference(current, teachers, aid);
    }
    public static boolean trialAvailable(Profile profile, long wall) {
        return profile.trialEligible() && !profile.settled() && profile.origin() != EvidenceIdentity.Origin.MODEL
            && profile.wall() > 0 && profile.lastSeen()>=profile.wall() && wall >= profile.lastSeen() && wall - profile.lastSeen() <= TRIAL_MAX_AGE_MS
            && !profile.contact().isEmpty();
    }
    /** Bounded attempt ordering only. A trial has no mature support and is never a teacher. */
    public static String trialCandidate(List<Event> current, List<Profile> observed, List<Profile> established,
                                        String currentContact, long wall) {
        if (currentContact == null || currentContact.isEmpty() || !analyze(current, established, currentContact).aid().isEmpty()) return "";
        Set<String> candidates = new HashSet<>();
        Set<String> measured = new HashSet<>();
        for (Profile p : observed) if (trialAvailable(p, wall) && !p.contact().equals(currentContact)
                && !p.aid().isEmpty()) {
            if(strictTemplateLength(current,p.events())>=2) candidates.add(p.aid());
            measured.add(p.aid());
        }
        measured.forEach(aid -> {
            List<Profile> own = independentContacts(observed.stream().filter(p -> aid.equals(p.aid())
                    && trialAvailable(p, wall)).collect(java.util.stream.Collectors.toList()), currentContact);
            if(own.size()>=2 && ProtocolFeatures.adaptiveCompleteRequestMatch(current, own, currentContact, wall))
                candidates.add(aid);
        });
        if (candidates.size() != 1) return "";
        String aid = candidates.iterator().next();
        for (Profile p : observed) if (trialAvailable(p, wall) && !aid.equals(p.aid())
                && compatibleDistinctive(current, p.events())) return "";
        for (Profile p : established) if (p.settled() && p.supportsLabel() && p.wall() > 0 && wall >= p.wall()
                && !p.contact().isEmpty() && !aid.equals(p.aid()) && compatibleDistinctive(current, p.events())) return "";
        return aid;
    }
    /** A real later exchange can show that a known association is still present.
     * This returns existing contacts only; it never creates labels or support votes. */
    public static Set<String> presenceMatches(List<Event> current,List<Profile> observed,List<Profile> established,
                                              String aid,String contact,long wall) {
        if(contact==null || contact.isEmpty() || !ProtocolFeatures.hasRequestShape(current)) return Set.of();
        List<Profile> active=new ArrayList<>();
        for(Profile p:observed) if(trialAvailable(p,wall)) active.add(p);
        for(Profile p:established) if(p.settled() && p.supportsLabel() && p.wall()>0 && wall>=p.lastSeen()) active.add(p);
        if(active.stream().anyMatch(p -> !aid.equals(p.aid()) && compatibleDistinctive(current,p.events()))) return Set.of();
        List<Profile> own=independentContacts(active.stream().filter(p -> aid.equals(p.aid()))
            .collect(java.util.stream.Collectors.toList()), contact);Set<String> matches=new HashSet<>();
        for(Profile p:own) if(sameTrialProtocol(current,p.events())) matches.add(p.contact());
        var adaptive=ProtocolFeatures.adaptiveRequests(current,own);
        if(adaptive.size()>=2) adaptive.keySet().forEach(i -> matches.add(own.get(i).contact()));
        return Set.copyOf(matches);
    }
    /** Exact shape and measured command timing, for trial admission and scoped withdrawal. */
    public static boolean sameTrialProtocol(List<Event> current, List<Event> stored) {
        return strictTemplateLength(current, stored) >= 2;
    }
    /** Whole-phase completeness is distinct from the narrow first-unit trial.
     * Every known competing card is checked; cards without templates remain unknown.
     * No already observed access may be dropped to manufacture either qualification.
     */
    public static boolean completeTrialMatch(List<Event> current, List<Profile> observed, List<Profile> established,
                                             String aid, String contact, long wall, Set<String> eligible) {
        RequestDecision decision = completeRequestDecision(current, observed, established, contact, wall, eligible);
        return !aid.isEmpty() && aid.equals(decision.aid()) && decision.reason() != RequestReason.FIRST_REQUEST_UNIT_TRIAL;
    }
    public static RequestDecision completeRequestDecision(List<Event> current, List<Profile> observed, List<Profile> established,
                                                          String contact, long wall, Set<String> eligible) {
        if (contact == null || contact.isEmpty() || eligible.isEmpty())
            return new RequestDecision("", RequestReason.INVALID_CONTEXT, Set.of(), Set.of(), Map.of());
        List<Profile> active = new ArrayList<>();
        Map<String,int[]> counts = new TreeMap<>();
        Map<UnavailableReason,Integer> unavailableReasons = new EnumMap<>(UnavailableReason.class);
        for (String aid : new TreeSet<>(eligible)) if (counts.size() < 16) counts.put(aid, new int[3]);
        for (Profile p : observed) if (eligible.contains(p.aid())) {
            boolean usable = trialAvailable(p, wall) && !p.contact().equals(contact);
            if (usable) active.add(p); else {
                if (counts.containsKey(p.aid())) counts.get(p.aid())[2]++;
                unavailableReasons.merge(unavailableReason(p, contact, wall), 1, Integer::sum);
            }
        }
        for (Profile p : established) if (eligible.contains(p.aid())) {
            boolean usable = p.settled() && p.supportsLabel() && p.wall() > 0 && wall >= p.lastSeen()
                && !p.contact().isEmpty() && !p.contact().equals(contact);
            if (usable) active.add(p); else {
                if (counts.containsKey(p.aid())) counts.get(p.aid())[2]++;
                unavailableReasons.merge(unavailableReason(p, contact, wall), 1, Integer::sum);
            }
        }
        // These facts depend only on the full event vector and this invocation's
        // current request. Repeated stored contacts still count separately below
        // and remain separate inputs to adaptive timing/provenance validation.
        Map<List<Event>,ProtocolFeatures.RequestView> parsed = new HashMap<>();
        ProtocolFeatures.RequestView request = parsed.computeIfAbsent(current, ProtocolFeatures::requestView);
        Map<List<Event>,Boolean> completePhases = new HashMap<>(), exactMatches = new HashMap<>();
        Set<String> covered = new HashSet<>();
        for (Profile p : active) {
            int[] count = counts.get(p.aid()); if (count != null) count[0]++;
            if (completePhases.computeIfAbsent(p.events(), events ->
                    ProtocolFeatures.hasCompleteRequestPhase(parsed.computeIfAbsent(events, ProtocolFeatures::requestView)))) {
                covered.add(p.aid()); if (count != null) count[1]++;
            }
        }
        Map<String,RelationCounts> relations = new TreeMap<>();
        counts.forEach((aid, n) -> relations.put(aid, new RelationCounts(n[0], n[1], n[2])));
        Set<String> missing = new TreeSet<>(eligible); missing.removeAll(covered);
        Set<String> unknown = boundedAids(missing);
        boolean currentComplete = exactMatches.computeIfAbsent(current, events -> ProtocolFeatures.completeRequestMatch(request, parsed.computeIfAbsent(events, ProtocolFeatures::requestView)));
        Set<String> compatible = new TreeSet<>(), exact = new TreeSet<>(), adaptive = new TreeSet<>(), details = new TreeSet<>();
        Set<String> firstUnits = new TreeSet<>();
        for (Profile p : active) if (!exact.contains(p.aid())
                && exactMatches.computeIfAbsent(p.events(), events -> ProtocolFeatures.completeRequestMatch(request, parsed.computeIfAbsent(events, ProtocolFeatures::requestView))))
            exact.add(p.aid());
        for (Profile p : active) if (!exact.contains(p.aid()) && ProtocolFeatures.firstRequestUnitMatch(request,
                parsed.computeIfAbsent(p.events(), ProtocolFeatures::requestView))) firstUnits.add(p.aid());
        Map<String,List<Profile>> byAid = active.stream().collect(java.util.stream.Collectors.groupingBy(Profile::aid));
        for (String aid : eligible) {
            List<Profile> own = byAid.getOrDefault(aid, List.of());
            if (requestDetailsCovered(current, own.stream().map(Profile::events).collect(java.util.stream.Collectors.toList()))) details.add(aid);
            // Only whole phases backed by the same independent contacts may
            // qualify adaptively. The older sliced similarity is not this proof.
            if (!exact.contains(aid) && ProtocolFeatures.adaptiveCompleteRequestMatch(request, own, contact, wall, parsed)) adaptive.add(aid);
        }
        compatible.addAll(exact); compatible.addAll(adaptive); compatible.addAll(firstUnits);
        // Whole exact/adaptive matches already establish compatibility for their
        // AID. Only remaining cards need the weaker prefix/partial comparison;
        // never stop after a winning card or discard a competing card's history.
        boolean singleRequestPhase = singleRequestPhase(current);
        Map<List<Event>,Boolean> compatibleMatches = new HashMap<>();
        for (Profile p : active) if (!compatible.contains(p.aid()) && compatibleMatches.computeIfAbsent(p.events(), events -> {
            // A not-yet-received tail cannot contradict a real shared prefix.
            // An actual additional access beyond a whole stored phase can,
            // including a repeated operand already seen elsewhere in history.
            // Public tails and separate phases cannot supply that counterevidence.
            boolean measuredBeyondStoredRequest = currentComplete && singleRequestPhase
                && !exactMatches.computeIfAbsent(events, value -> ProtocolFeatures.completeRequestMatch(request,
                    parsed.computeIfAbsent(value, ProtocolFeatures::requestView)))
                && ProtocolFeatures.compatibleRequestPrefix(parsed.computeIfAbsent(events, ProtocolFeatures::requestView), request, .25);
            return !measuredBeyondStoredRequest && (ProtocolFeatures.compatibleRequestPrefix(request, parsed.computeIfAbsent(events, ProtocolFeatures::requestView), .25)
                || compatibleDistinctive(current, events));
        })) compatible.add(p.aid());
        if (!firstUnits.isEmpty()) {
            // An unconfirmed real observation can veto an early trial without
            // becoming a positive label. Never discard a rival merely because
            // it is not yet eligible to teach or qualify its own card.
            List<Profile> rivals = new ArrayList<>(observed); rivals.addAll(established);
            for (Profile p : rivals) if (eligible.contains(p.aid()) && p.origin() != EvidenceIdentity.Origin.MODEL
                    && p.wall() > 0 && !p.contact().isEmpty() && !p.contact().equals(contact)
                    && wall >= p.lastSeen() && wall - p.lastSeen() <= TRIAL_MAX_AGE_MS
                    && ProtocolFeatures.compatibleFirstRequestUnit(request,
                        parsed.computeIfAbsent(p.events(), ProtocolFeatures::requestView))) compatible.add(p.aid());
        }
        Set<String> complete = new TreeSet<>(exact); complete.addAll(adaptive);
        Set<String> supported = new TreeSet<>(complete); supported.retainAll(details);
        Set<String> qualified = new TreeSet<>(complete); qualified.addAll(firstUnits);
        String selected = "";
        for (String aid : qualified) if (details.contains(aid) && compatible.stream().noneMatch(other -> !other.equals(aid))) {
            if (!selected.isEmpty()) return new RequestDecision("", RequestReason.COMPETING_REQUEST, unknown, boundedAids(complete), relations, unavailableReasons, supported);
            selected = aid;
        }
        if (!selected.isEmpty()) return new RequestDecision(selected,
            exact.contains(selected) ? RequestReason.EXACT_MATCH : adaptive.contains(selected) ? RequestReason.ADAPTIVE_MATCH
                : RequestReason.FIRST_REQUEST_UNIT_TRIAL, unknown, Set.of(), relations, unavailableReasons, supported);
        boolean unavailable = counts.values().stream().anyMatch(n -> n[2] > 0);
        RequestReason reason = !currentComplete ? RequestReason.INCOMPLETE_REQUEST
            : active.isEmpty() ? unavailable ? RequestReason.SOURCE_UNAVAILABLE : RequestReason.MISSING_COVERAGE
            : details.isEmpty() ? RequestReason.UNKNOWN_DETAILS
            : compatible.size() > 1 ? RequestReason.COMPETING_REQUEST : RequestReason.TIMING_OR_SEQUENCE;
        return new RequestDecision("", reason, unknown, compatible.size() > 1 ? boundedAids(compatible) : Set.of(), relations, unavailableReasons, supported);
    }
    private static boolean singleRequestPhase(List<Event> events) {
        int phases = 0; boolean access = false; long previous = -1, commandAt = -1;
        for (Event event : events) {
            boolean boundary = event.kind() == 16 || event.kind() == 17 || previous >= 0 && event.micros() < previous;
            if (boundary) { access = false; commandAt = -1; }
            previous = event.micros();
            if (event.command() == 0) continue;
            if (commandAt >= 0 && (event.micros() <= commandAt || event.micros() - commandAt > 1000000)) access = false;
            commandAt = event.micros();
            if (ProtocolFeatures.requestShape(event.command()) && !access) {
                if (++phases > 1) return false;
                access = true;
            }
        }
        return phases == 1;
    }
    private static UnavailableReason unavailableReason(Profile p, String contact, long wall) {
        if (p.origin() == EvidenceIdentity.Origin.MODEL) return UnavailableReason.MODEL;
        if (p.wall() <= 0 || p.contact().isEmpty()) return UnavailableReason.MISSING_PROVENANCE;
        if (wall < p.wall() || wall < p.lastSeen()) return UnavailableReason.FUTURE_TIME;
        if (p.contact().equals(contact)) return UnavailableReason.SAME_CONTACT;
        if (p.trialEligible() && wall - p.lastSeen() > TRIAL_MAX_AGE_MS) return UnavailableReason.EXPIRED;
        return UnavailableReason.SOURCE_UNCONFIRMED;
    }
    private static Set<String> boundedAids(Set<String> input) {
        Set<String> result = new TreeSet<>();
        for (String aid : new TreeSet<>(input)) { if (result.size() == 16) break; result.add(aid); }
        return Set.copyOf(result);
    }
    public static String completeRequestCandidate(List<Event> current, List<Profile> observed, List<Profile> established,
                                                   String contact, long wall, Set<String> eligible) {
        return completeRequestDecision(current, observed, established, contact, wall, eligible).aid();
    }
    /** A newly observed operand or known RX technology must belong to the retained
     * request. Unclassified ST values carry no technology identity; receiving one
     * cannot revoke an otherwise complete request. No metadata or public poll
     * renews the request's measurement time.
     */
    public static boolean compatibleRequestUpdate(List<Event> incoming, List<Event> witness) {
        Set<Integer> technologies = new HashSet<>();
        for (Event e : witness) if (e.command() != 0) technologies.add(requestTechnology(e));
        for (Event e : incoming) {
            if (NativeLx.hasKnownReceivedTechnology(e)
                    && !technologies.contains(requestTechnology(e))) return false;
        }
        return requestDetailsCovered(incoming, List.of(witness));
    }
    private static boolean requestDetailsCovered(List<Event> current, List<List<Event>> histories) {
        for (Event request : current) if (ProtocolFeatures.requestShape(request.command())) {
            boolean known = histories.stream().anyMatch(events -> events.stream().anyMatch(old ->
                old.command() == request.command() && requestTechnology(old) == requestTechnology(request)));
            if (!known) return false;
        }
        return true;
    }
    private static int requestTechnology(Event event) {
        return event.technology() == 101 || event.technology() == 103 ? 1 : event.technology();
    }
    public static Analysis reconcileAssociations(List<Event> current, Analysis analysis, List<Profile> observed, long wall) {
        if(analysis.aid().isEmpty() || analysis.evidenceReady()) return analysis;
        boolean conflict=observed.stream().anyMatch(p -> trialAvailable(p,wall) && !p.aid().equals(analysis.aid())
            && compatibleDistinctive(current,p.events()));
        return conflict ? new Analysis("",Map.of(),analysis.hits(),"不同卡的初次协议关联重叠，等待更多特征或纠正",false) : analysis;
    }
    private static boolean compatibleDistinctive(List<Event> current, List<Event> stored) {
        if (sameTrialProtocol(current, stored)) return true;
        if (ProtocolFeatures.requestConflict(current, stored) || ProtocolFeatures.requestConflict(stored, current)) return false;
        // A known operand conflict distinguishes the readers. An unreported native
        // operand does not erase an otherwise compatible competing access phase.
        var currentPatterns = ProtocolFeatures.patterns(ProtocolFeatures.opcodeView(current));
        if (currentPatterns.isEmpty()) return false;
        var storedPatterns = ProtocolFeatures.patterns(ProtocolFeatures.opcodeView(stored));
        for (var a : currentPatterns)
            for (var b : storedPatterns)
                for (int i = 0; i + 1 < a.keys().size(); i++) for (int j = 0; j + 1 < b.keys().size(); j++) {
                    int count = 0; boolean access = false;
                    while (i + count < a.keys().size() && j + count < b.keys().size()) {
                        if (!a.keys().get(i + count).equals(b.keys().get(j + count))) break;
                        if (count > 0 && Math.abs(a.gaps().get(i + count - 1) - b.gaps().get(j + count - 1))
                                > Math.max(100, b.gaps().get(j + count - 1) * .25)) break;
                        access |= ProtocolFeatures.accessCommand(a.keys().get(i + count) % 0x20000);
                        if (++count >= 2 && access) return true;
                    }
                }
        return false;
    }
    /** Template identity lookup, not a decision/confirmation count. */
    public static String choose(List<Event> current, List<Profile> profiles) {
        return sceneMatch(current,profiles).aid();
    }
    public record SceneMatch(String aid,boolean directMatch) {}
    public static SceneMatch sceneMatch(List<Event> current,List<Profile> profiles) {
        Set<String> hits = new HashSet<>();
        boolean direct = false;
        for (Profile p : profiles) {
            boolean matched = match(current,p.events()) >= 4;
            direct |= matched;
            if (!p.aid().isEmpty() && (matched || ProtocolFeatures.sameFamily(current,p.events()))) hits.add(p.aid());
        }
        return new SceneMatch(hits.size() == 1 ? hits.iterator().next() : "",direct);
    }
    public static void trim(List<Profile> profiles) {
        long wall = System.currentTimeMillis();
        for (String aid : profiles.stream().map(Profile::aid).distinct().collect(java.util.stream.Collectors.toList()))
            while (profiles.stream().filter(p -> p.aid().equals(aid)).count() > 15) {
                List<Profile> own = profiles.stream().filter(p -> p.aid().equals(aid)).collect(java.util.stream.Collectors.toList());
                Profile weak = own.stream().filter(p -> !p.settled() || !p.supportsLabel()).findFirst().orElse(null);
                Profile unavailable = own.stream().filter(p -> (!p.settled() || !p.supportsLabel()) && !trialAvailable(p, wall))
                    .findFirst().orElse(null);
                if (unavailable != null) { profiles.remove(unavailable); continue; }
                Profile redundant = redundantRequest(own, wall);
                if (redundant != null) { profiles.remove(redundant); continue; }
                if (weak != null) { profiles.remove(weak); continue; }
                Profile remove = own.get(0); int most = 2;
                for (Profile p : own) {
                    int count = (int)own.stream().filter(other -> ProtocolFeatures.sameFamily(p.events(), other.events())
                        || match(p.events(), other.events()) >= 4).count();
                    // Prefer a duplicate inferred row over the only explicit target
                    // when capacity is reached. Never rebuild a row without provenance.
                    if (retentionRank(p) < retentionRank(remove)
                            || retentionRank(p) == retentionRank(remove) && count > most) { most = count; remove = p; }
                }
                profiles.remove(remove);
            }
        while (profiles.size() > 120) {
            Profile weakest = profiles.stream().min(Comparator.comparingInt(ReaderProfileMatcher::retentionRank)).orElseThrow();
            Profile unavailable = profiles.stream().filter(p -> (!p.settled() || !p.supportsLabel()) && !trialAvailable(p, wall))
                .findFirst().orElse(null);
            Profile redundant = unavailable == null ? redundantRequest(profiles, wall) : null;
            profiles.remove(unavailable != null ? unavailable : redundant != null ? redundant : weakest);
        }
    }
    /** Capacity-only eviction: two other independent contacts of this same card
     * must still explain every complete phase. This never merges contacts or adds
     * evidence, and lower-provenance rows cannot replace an explicit teacher. */
    public static Profile redundantRequest(List<Profile> profiles, long wall) {
        List<Profile> ordered = profiles.stream().filter(p -> p.wall() > 0 && wall >= p.lastSeen()
                && !p.contact().isEmpty() && (trialAvailable(p, wall) || p.settled() && p.supportsLabel()))
            .sorted(Comparator.comparingInt(ReaderProfileMatcher::retentionRank)
                .thenComparingLong(Profile::lastSeen).thenComparingLong(Profile::wall))
            .collect(java.util.stream.Collectors.toList());
        for (Profile candidate : ordered) {
            List<Profile> others = ordered.stream().filter(p -> p.aid().equals(candidate.aid())
                    && !p.contact().equals(candidate.contact()) && retentionRank(p) >= retentionRank(candidate))
                .collect(java.util.stream.Collectors.toList());
            // A labelled exact phase carries readiness/reference authority that
            // an interpolated timing alone cannot replace. Keep that authority
            // in two independent full matches; rank filtering also retains an
            // explicit teacher when the candidate itself is explicit.
            if (candidate.settled() && candidate.supportsLabel() && others.stream()
                    .filter(p -> strictTemplateLength(candidate.events(), p.events()) >= 2
                        && wholeTemplateRequest(candidate.events(), p.events()))
                    .map(Profile::contact).distinct().limit(2).count() < 2) continue;
            if (others.size() >= 2 && ProtocolFeatures.adaptiveCompleteRequestMatch(candidate.events(), others,
                    candidate.contact(), wall)) return candidate;
        }
        return null;
    }
    private static int retentionRank(Profile p) {
        if (!p.settled() || !p.supportsLabel()) return 0;
        if (p.explicitContact()) return 3;
        return 2;
    }
}
