package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Reader command phases and timing envelopes learned from independent contacts. */
public final class ProtocolFeatures {
    public record Pattern(List<Integer> keys, List<Long> gaps) {}
    private record Variant(Pattern pattern, int skipped) {}
    /** Invocation-local parsed evidence. Provenance and contact votes stay with
     * profiles; only the immutable event vector may share these pure features. */
    static final class RequestView {
        final List<ReaderProfileMatcher.Event> events;
        final RequestPhases requests;
        private List<Pattern> patterns;
        RequestView(List<ReaderProfileMatcher.Event> events) {
            this.events = List.copyOf(events);
            this.requests = events.size() <= 60 ? completeAccessPhases(events) : new RequestPhases(List.of(), false);
        }
        List<Pattern> patterns() {
            if (patterns == null) patterns = ProtocolFeatures.patterns(events);
            return patterns;
        }
    }
    static RequestView requestView(List<ReaderProfileMatcher.Event> events) { return new RequestView(events); }
    public static boolean requestShape(int command) { return command >= 0x16000 && command <= 0x161ff; }
    public static int commandClass(int command) { return requestShape(command) ? (command >> 8) & 255 : command; }
    public static boolean hasRequestShape(List<ReaderProfileMatcher.Event> events) {
        for (var event : events) if (requestShape(event.command())) return true;
        return false;
    }
    /** Opcode-only comparison is weaker than a request shape; it never fills in an unobserved operand. */
    public static List<ReaderProfileMatcher.Event> opcodeView(List<ReaderProfileMatcher.Event> events) {
        return events.stream().map(e -> new ReaderProfileMatcher.Event(e.technology(), e.kind(), e.micros(), commandClass(e.command())))
            .collect(java.util.stream.Collectors.toList());
    }
    public static List<Pattern> patterns(List<ReaderProfileMatcher.Event> events) {
        List<Pattern> result = new ArrayList<>(); List<ReaderProfileMatcher.Event> phase = new ArrayList<>();
        long last = -1;
        for (var e : events) {
            if (e.kind() == 16 || e.kind() == 17 || last >= 0 && e.micros() < last) { append(result, phase); phase.clear(); }
            last = e.micros();
            if (e.command() == 0) continue;
            if (!phase.isEmpty()) {
                long gap = e.micros() - phase.get(phase.size()-1).micros();
                // An unusable interval ends this phase; it must not erase the valid
                // request already observed before it or join commands across the gap.
                if (gap <= 0 || gap > 1000000) { append(result, phase); phase.clear(); }
            }
            // Repeated polls are a run, not a single observation at its first time.
            // Keep both real endpoints so the preceding and following request keep
            // their measured intervals. Never collapse repeated access requests.
            if ((e.command() == 0x26 || e.command() == 0x52) && phase.size() >= 2
                    && phase.get(phase.size()-1).command() == e.command()
                    && phase.get(phase.size()-2).command() == e.command()
                    && normalized(phase.get(phase.size()-1)) == normalized(e)
                    && normalized(phase.get(phase.size()-2)) == normalized(e)
                    && e.micros() - phase.get(phase.size()-2).micros() <= 1000000) {
                phase.set(phase.size()-1, e); continue;
            }
            if (phase.size() == 8) phase.remove(0);
            phase.add(e);
            if (phase.size() == 8) append(result, phase);
        }
        append(result, phase); return result;
    }
    private static int normalized(ReaderProfileMatcher.Event e) {
        return e.technology() == 101 || e.technology() == 103 ? 1 : e.technology();
    }
    private static void append(List<Pattern> out, List<ReaderProfileMatcher.Event> phase) {
        if (phase.size() < 2 || phase.stream().noneMatch(e -> e.command() != 0x26 && e.command() != 0x52)) return;
        List<Integer> keys = new ArrayList<>(); List<Long> gaps = new ArrayList<>();
        for (int i = 0; i < phase.size(); i++) {
            var e = phase.get(i); keys.add(normalized(e) * 0x20000 + e.command());
            if (i > 0) { long gap = e.micros() - phase.get(i-1).micros();
                if (gap <= 0 || gap > 1000000) return; gaps.add(gap); }
        }
        Pattern pattern = new Pattern(List.copyOf(keys), List.copyOf(gaps));
        if (out.contains(pattern)) return;
        // Keep an early anchor and bounded recent windows, including a long phase's
        // discriminating tail. Every window remains contiguous within its real phase.
        if (out.size() == 16) out.remove(1);
        out.add(pattern);
    }
    public static boolean compatible(Pattern a, Pattern b, double tolerance) {
        if (!a.keys().equals(b.keys())) return false;
        for (int i = 0; i < a.gaps().size(); i++)
            if (Math.abs(a.gaps().get(i) - b.gaps().get(i)) > Math.max(100, b.gaps().get(i) * tolerance)) return false;
        return true;
    }
    public static int strict(List<ReaderProfileMatcher.Event> a, List<ReaderProfileMatcher.Event> b) {
        return strict(a, b, false);
    }
    public static int strict(List<ReaderProfileMatcher.Event> a, List<ReaderProfileMatcher.Event> b, boolean informativeOnly) {
        return strict(a, b, informativeOnly, false);
    }
    /** Exact receive-request shape and adjacent command timing, with no inferred
     * operand or authentication outcome. Callers still enforce source and contact support. */
    public static int strictRequests(List<ReaderProfileMatcher.Event> a, List<ReaderProfileMatcher.Event> b) {
        return strict(a, b, true, true);
    }
    /** A complete stored access phase must be reproduced with every access request,
     * operand and measured interval. Public commands before its immediate anchor or
     * after its last access request do not extend the request or restart its wait.
     * A later RF phase is a separate request, not a mandatory replay of every old retry.
     */
    public static boolean completeRequestMatch(List<ReaderProfileMatcher.Event> current,
                                               List<ReaderProfileMatcher.Event> stored) {
        return completeRequestMatch(requestView(current), requestView(stored));
    }
    static boolean completeRequestMatch(RequestView current, RequestView stored) {
        RequestPhases requests = stored.requests, now = current.requests;
        return now.complete() && !now.phases().isEmpty()
            && now.phases().stream().allMatch(q -> requests.phases().stream().anyMatch(p -> completeUnits(q, p)))
            && !requestConflict(current, stored);
    }
    /** A received first authentication request is complete as an observed shape,
     * even when its historical phase continues with another request. This narrow
     * trial predicate does not redefine a complete historical phase. */
    public static boolean firstRequestUnitMatch(List<ReaderProfileMatcher.Event> current,
                                                List<ReaderProfileMatcher.Event> stored) {
        return firstRequestUnitMatch(requestView(current), requestView(stored));
    }
    static boolean firstRequestUnitMatch(RequestView current, RequestView stored) {
        return firstRequestUnit(current, stored);
    }
    /** Rival first units, including a rival with no later request, retain ambiguity. */
    static boolean compatibleFirstRequestUnit(RequestView current, RequestView stored) {
        if (!current.requests.complete() || current.requests.phases().size() != 1
                || current.requests.phases().get(0).keys().size() != 2 || !typedAnchoredRequests(current.events)) return false;
        Pattern query = current.requests.phases().get(0);
        if (!publicPoll(query.keys().get(0)) || current.events.stream().filter(e -> requestShape(e.command())).count() != 1) return false;
        // A later incomplete/unknown request cannot erase a rival's already
        // complete first unit. Only the first access in each real phase counts.
        ReaderProfileMatcher.Event previous = null; long last = -1; boolean access = false;
        for (var event : stored.events) {
            if (event.kind() == 16 || event.kind() == 17 || last >= 0 && (event.micros() <= last || event.micros() - last > 1000000)) {
                previous = null; access = false;
            }
            last = event.micros();
            if (event.command() == 0) continue;
            if (requestShape(event.command()) || accessCommand(event.command())) {
                if (!access && previous != null && NativeLx.hasKnownReceivedTechnology(previous)
                        && NativeLx.hasKnownReceivedTechnology(event) && normalized(previous) == 1 && normalized(event) == 1
                        && query.keys().get(0) == normalized(previous) * 0x20000 + previous.command()
                        && query.keys().get(1) == normalized(event) * 0x20000 + event.command()) {
                    long gap = event.micros() - previous.micros();
                    if (gap > 0 && Math.abs(query.gaps().get(0) - gap) <= Math.max(100, gap * .25)) return true;
                }
                access = true;
            }
            previous = event;
        }
        return false;
    }
    private static boolean firstRequestUnit(RequestView current, RequestView stored) {
        if (!current.requests.complete() || current.requests.phases().size() != 1
                || !stored.requests.complete() || stored.requests.phases().isEmpty() || !typedAnchoredRequests(current.events)
                || !typedAnchoredRequests(stored.events)) return false;
        Pattern query = current.requests.phases().get(0);
        if (query.keys().size() != 2 || !publicPoll(query.keys().get(0))
                || !requestShape(query.keys().get(1) % 0x20000)
                || current.events.stream().filter(e -> requestShape(e.command())).count() != 1) return false;
        Pattern reference = stored.requests.phases().get(0);
        if (reference.keys().size() < 4 || !reference.keys().subList(0, 2).equals(query.keys())
                || reference.keys().stream().filter(key -> requestShape(key % 0x20000)).count() < 2) return false;
        long actual = query.gaps().get(0), old = reference.gaps().get(0);
        return Math.abs(actual - old) <= Math.max(100, old * .01);
    }
    private static boolean typedAnchoredRequests(List<ReaderProfileMatcher.Event> events) {
        ReaderProfileMatcher.Event previous = null;
        for (var event : events) {
            if (event.kind() == 16 || event.kind() == 17) previous = null;
            if (event.command() == 0) continue;
            if (requestShape(event.command()) && (previous == null
                    || !NativeLx.hasKnownReceivedTechnology(previous) || !NativeLx.hasKnownReceivedTechnology(event)
                    || normalized(previous) != 1 || normalized(event) != 1)) return false;
            previous = event;
        }
        return true;
    }
    /** A historical incomplete tail is not a usable unit and cannot erase another
     * complete phase actually stored before its real boundary. */
    public static boolean hasCompleteRequestPhase(List<ReaderProfileMatcher.Event> events) {
        return hasCompleteRequestPhase(requestView(events));
    }
    static boolean hasCompleteRequestPhase(RequestView view) { return !view.requests.phases().isEmpty();
    }
    /** An anchored, shorter access sequence may still be waiting for the rest of
     * its known unit. Unanchored or extra accesses are not this incomplete prefix. */
    public static boolean compatibleRequestPrefix(List<ReaderProfileMatcher.Event> current,
                                                   List<ReaderProfileMatcher.Event> witness) {
        return compatibleRequestPrefix(current, witness, .01, false);
    }
    /** A known competing reader's unfinished full request can remain plausible
     * within its conservative timing range. Complete earlier phases may coexist
     * with a still incomplete phase; this never grants request qualification. */
    public static boolean compatibleRequestPrefix(List<ReaderProfileMatcher.Event> current,
                                                   List<ReaderProfileMatcher.Event> witness, double tolerance) {
        return compatibleRequestPrefix(current, witness, tolerance, true);
    }
    private static boolean compatibleRequestPrefix(List<ReaderProfileMatcher.Event> current,
                                                    List<ReaderProfileMatcher.Event> witness, double tolerance,
                                                    boolean allowCompletePhases) {
        return compatibleRequestPrefix(requestView(current), requestView(witness), tolerance, allowCompletePhases);
    }
    static boolean compatibleRequestPrefix(RequestView current, RequestView witness, double tolerance) {
        return compatibleRequestPrefix(current, witness, tolerance, true);
    }
    private static boolean compatibleRequestPrefix(RequestView current, RequestView witness, double tolerance,
                                                    boolean allowCompletePhases) {
        if (!Double.isFinite(tolerance) || tolerance < .01 || tolerance > .25) return false;
        RequestPhases now = current.requests, stored = witness.requests;
        if (!now.complete() || now.phases().isEmpty()) return false;
        boolean incomplete = false;
        for (Pattern query : now.phases()) {
            boolean matched = false;
            for (Pattern reference : stored.phases()) {
                int length = query.keys().size();
                if (length > reference.keys().size() || !allowCompletePhases && length == reference.keys().size()
                        || !reference.keys().subList(0, length).equals(query.keys())) continue;
                boolean timing = true;
                for (int i = 0; i < query.gaps().size(); i++)
                    if (Math.abs(query.gaps().get(i) - reference.gaps().get(i))
                            > Math.max(100, reference.gaps().get(i) * tolerance)) { timing = false; break; }
                if (timing) { matched = true; incomplete |= length < reference.keys().size(); }
            }
            if (!matched) return false;
        }
        return incomplete;
    }
    private static boolean completeUnits(Pattern current, Pattern stored) {
        for (int size = 2; size <= stored.keys().size() / 2; size++) {
            if (!requestShape(stored.keys().get(size - 1) % 0x20000)) continue;
            Pattern unit = new Pattern(List.copyOf(stored.keys().subList(0, size)),
                List.copyOf(stored.gaps().subList(0, size - 1)));
            // A historical repeated phase may reveal its complete repeated unit;
            // every old access must also be covered, so an orphan tail forbids it.
            if (unitCopies(stored, unit)) return unitCopies(current, unit);
        }
        return unitCopies(current, stored);
    }
    private static boolean unitCopies(Pattern current, Pattern stored) {
        int size = stored.keys().size();
        if (current.keys().size() == size) return compatible(current, stored, .01);
        // Repetition means complete copies of this one measured unit, including its
        // leading anchor. A lone access or a different template cannot fill a gap.
        int anchor = stored.keys().get(0) % 0x20000;
        if (current.keys().size() < size
                || requestShape(anchor) || accessCommand(anchor)) return false;
        for (int start = 0; start < current.keys().size();) {
            // Between complete copies a public polling run may contain several
            // actual receives. Only its last poll anchors the next copy; the run
            // is never removed from inside an access-bearing unit.
            if (start > 0 && publicPoll(stored.keys().get(0)))
                while (start + 1 < current.keys().size()
                        && current.keys().get(start).equals(stored.keys().get(0))
                        && current.keys().get(start + 1).equals(stored.keys().get(0))) start++;
            if (start + size > current.keys().size()) return false;
            for (int i = 0; i < size; i++) {
                if (!current.keys().get(start + i).equals(stored.keys().get(i))) return false;
                if (i > 0) {
                    long gap = current.gaps().get(start + i - 1), reference = stored.gaps().get(i - 1);
                    if (Math.abs(gap - reference) > Math.max(100, reference * .01)) return false;
                }
            }
            start += size;
        }
        return true;
    }
    private record RequestPhases(List<Pattern> phases, boolean complete) {}
    private static RequestPhases completeAccessPhases(List<ReaderProfileMatcher.Event> events) {
        List<Pattern> result = new ArrayList<>();
        List<ReaderProfileMatcher.Event> phase = new ArrayList<>(); long last = -1; boolean complete = true;
        for (var event : events) {
            if (event.kind() == 16 || event.kind() == 17 || last >= 0 && event.micros() < last) {
                complete &= appendCompleteAccess(result, phase); phase.clear();
            }
            last = event.micros();
            if (event.command() == 0) continue;
            if (!phase.isEmpty()) {
                var previous = phase.get(phase.size() - 1); long gap = event.micros() - previous.micros();
                if (gap <= 0 || gap > 1000000) { complete &= appendCompleteAccess(result, phase); phase.clear(); }
                else if ((event.command() == 0x26 || event.command() == 0x52)
                        && event.command() == previous.command() && normalized(event) == normalized(previous)
                        && phase.size() >= 2 && phase.get(phase.size() - 2).command() == event.command()
                        && normalized(phase.get(phase.size() - 2)) == normalized(event)
                        && event.micros() - phase.get(phase.size() - 2).micros() <= 1000000) {
                    // Match the same first/last public-poll endpoints retained by
                    // ingress. Never time the following access from a stale first poll.
                    phase.set(phase.size() - 1, event); continue;
                }
            }
            phase.add(event);
        }
        complete &= appendCompleteAccess(result, phase);
        return new RequestPhases(List.copyOf(result), complete);
    }
    private static boolean appendCompleteAccess(List<Pattern> out, List<ReaderProfileMatcher.Event> phase) {
        int first = -1, last = -1;
        for (int i = 0; i < phase.size(); i++) {
            int command = phase.get(i).command();
            if (accessCommand(command)) return false; // An unreported operand cannot complete a request.
            if (requestShape(command)) { if (first < 0) first = i; last = i; }
        }
        if (first < 0) return true;
        if (first == 0) return false; // A later poll cannot supply a missing leading anchor.
        int start = Math.max(0, first - 1), end = Math.max(last + 1, start + 2);
        if (end > phase.size()) return false;
        List<Integer> keys = new ArrayList<>(); List<Long> gaps = new ArrayList<>();
        for (int i = start; i < end; i++) {
            var e = phase.get(i); keys.add(normalized(e) * 0x20000 + e.command());
            if (i > start) gaps.add(e.micros() - phase.get(i - 1).micros());
        }
        // Unlike the bounded similarity views, this must not cut a long phase into
        // sliding prefixes: every access request in the observed phase stays here.
        out.add(new Pattern(List.copyOf(keys), List.copyOf(gaps)));
        return true;
    }
    private static int strict(List<ReaderProfileMatcher.Event> a, List<ReaderProfileMatcher.Event> b,
                              boolean informativeOnly, boolean requestOnly) {
        int length = 0;
        List<Variant> left = views(a), right = views(b);
        for (Variant xv : left) for (Variant yv : right) {
            if (xv.skipped() + yv.skipped() > 1) continue;
            Pattern x = xv.pattern(), y = yv.pattern();
            // Public preambles may differ around a short request. The two-command
            // exception cannot omit a poll or ignore another access request.
            for (int i = 0; i <= x.keys().size() - 2; i++) for (int j = 0; j <= y.keys().size() - 2; j++) {
                int matched = 0; boolean informative = false;
                while (i + matched < x.keys().size() && j + matched < y.keys().size()) {
                    if (!x.keys().get(i + matched).equals(y.keys().get(j + matched))) break;
                    if (matched > 0) {
                        long gapLeft = x.gaps().get(i + matched - 1), gapRight = y.gaps().get(j + matched - 1);
                        if (Math.abs(gapLeft - gapRight) > Math.max(100, gapRight * .01)) break;
                    }
                    int command = x.keys().get(i + matched) % 0x20000;
                    informative |= requestOnly ? requestShape(command) : accessCommand(command);
                    matched++;
                    boolean sufficient = matched >= 3 || matched == 2 && informative
                        && xv.skipped() == 0 && yv.skipped() == 0
                        && noAccessOutside(x, i, matched) && noAccessOutside(y, j, matched);
                    if (sufficient && (!informativeOnly || informative)) length = Math.max(length, matched);
                }
            }
        }
        return length;
    }
    private static boolean noAccessOutside(Pattern pattern, int start, int length) {
        for (int i = 0; i < pattern.keys().size(); i++) if (i < start || i >= start + length) {
            int command = pattern.keys().get(i) % 0x20000;
            if (accessCommand(command) || requestShape(command)) return false;
        }
        return true;
    }
    /** At most one interior public poll may be omitted across both sides. Summing
     * adjacent gaps preserves actual anchor-to-anchor time, not compressed time.
     */
    private static List<Variant> variants(Pattern p) {
        List<Variant> out = new ArrayList<>(); out.add(new Variant(p, 0));
        if (p.keys().size() < 4) return out;
        for (int i = 1; i < p.keys().size() - 1; i++) {
            if (!publicPoll(p.keys().get(i))) continue;
            List<Integer> keys = new ArrayList<>(p.keys()); keys.remove(i);
            List<Long> gaps = new ArrayList<>(p.gaps()); gaps.set(i - 1, gaps.get(i - 1) + gaps.get(i)); gaps.remove(i);
            out.add(new Variant(new Pattern(List.copyOf(keys), List.copyOf(gaps)), 1));
        }
        return out;
    }
    private static List<Variant> views(List<ReaderProfileMatcher.Event> events) {
        List<Variant> result = new ArrayList<>();
        for (Pattern pattern : patterns(events)) result.addAll(variants(pattern));
        return result;
    }
    private static boolean publicPoll(int key) { int command = key % 0x20000; return command == 0x26 || command == 0x52; }
    /** A later request with matching phase anchors but different known details is
     * counterevidence. Another stored phase with the exact detail resolves it; an
     * opcode-only row cannot erase it or supply the missing operand.
     */
    public static boolean requestConflict(List<ReaderProfileMatcher.Event> current, List<ReaderProfileMatcher.Event> stored) {
        if (!hasRequestShape(current) || !hasRequestShape(stored)) return false;
        return conflictPatterns(patterns(current), patterns(stored));
    }
    private static boolean requestConflict(RequestView current, RequestView stored) {
        if (!hasRequestShape(current.events) || !hasRequestShape(stored.events)) return false;
        return conflictPatterns(current.patterns(), stored.patterns());
    }
    private static boolean conflictPatterns(List<Pattern> current, List<Pattern> history) {
        for (Pattern query : current) for (int i = 0; i < query.keys().size(); i++) {
            int key = query.keys().get(i); if (!requestShape(key % 0x20000)) continue;
            boolean alternative = false, conflict = false;
            for (Pattern record : history) for (int j = 0; j < record.keys().size(); j++) {
                int other = record.keys().get(j);
                if (key / 0x20000 != other / 0x20000 || !requestShape(other % 0x20000) || !sameAnchor(query, i, record, j)) continue;
                if (key == other) alternative = true; else conflict = true;
            }
            if (conflict && !alternative) return true;
        }
        return false;
    }
    private static boolean sameAnchor(Pattern a, int i, Pattern b, int j) {
        for (int direction : new int[]{-1, 1}) for (int stepA = 1; stepA <= 2; stepA++) for (int stepB = 1; stepB <= 2; stepB++) {
            if (stepA + stepB > 3) continue;
            int ai = i + direction * stepA, bj = j + direction * stepB;
            if (ai < 0 || bj < 0 || ai >= a.keys().size() || bj >= b.keys().size()) continue;
            if (stepA == 2 && !publicPoll(a.keys().get(i + direction))
                    || stepB == 2 && !publicPoll(b.keys().get(j + direction))) continue;
            if (!a.keys().get(ai).equals(b.keys().get(bj))) continue;
            long da = 0, db = 0;
            for (int k = Math.min(i, ai); k < Math.max(i, ai); k++) da += a.gaps().get(k);
            for (int k = Math.min(j, bj); k < Math.max(j, bj); k++) db += b.gaps().get(k);
            if (Math.abs(da - db) <= Math.max(100, db * .25)) return true;
        }
        return false;
    }
    /** Public discovery/anticollision/selection commands occur on unrelated readers.
     * Access authentication plus measured command timing can corroborate a stored reader;
     * simply waiting after a public prefix cannot provide that evidence.
     */
    public static boolean accessCommand(int command) { return command == 0x60 || command == 0x61; }
    public static boolean informative(Pattern pattern) {
        return pattern.keys().stream().anyMatch(key -> accessCommand(key % 0x20000));
    }
    public static boolean sameFamily(List<ReaderProfileMatcher.Event> a, List<ReaderProfileMatcher.Event> b) {
        List<Pattern> left = patterns(a);
        if (left.isEmpty()) return false;
        List<Pattern> right = patterns(b);
        if (hasRequestShape(a) && hasRequestShape(b)
                && (conflictPatterns(left, right) || conflictPatterns(right, left))) return false;
        for (Pattern x : left) for (Pattern y : right) if (compatible(x, y, .25)) return true;
        return false;
    }
    /** Values map profile indices to the matched command length, so one contact is counted once. */
    public static Map<Integer,Integer> adaptive(List<ReaderProfileMatcher.Event> events, List<ReaderProfileMatcher.Profile> profiles) {
        return adaptive(events, profiles, false);
    }
    public static Map<Integer,Integer> adaptive(List<ReaderProfileMatcher.Event> events, List<ReaderProfileMatcher.Profile> profiles, boolean informativeOnly) {
        return adaptive(events,profiles,informativeOnly,false);
    }
    /** Learn timing envelopes without dropping the actual request operand. The caller
     * supplies distinct observed contacts; this fits measurements, not success labels. */
    public static Map<Integer,Integer> adaptiveRequests(List<ReaderProfileMatcher.Event> events,List<ReaderProfileMatcher.Profile> profiles) {
        if(!hasRequestShape(events)) return Map.of();
        return adaptive(events,profiles,false,true);
    }
    /** Complete request timing from independent historical contacts of one card.
     * Similarity windows, sliced prefixes and omitted polls never authorize this path.
     * The same cohort must explain every current phase using whole historical phases;
     * the caller still enforces the current card catalog, known competing relations
     * and request leases. */
    public static boolean adaptiveCompleteRequestMatch(List<ReaderProfileMatcher.Event> current,
                                                       List<ReaderProfileMatcher.Profile> profiles,
                                                       String currentContact, long wall) {
        return adaptiveCompleteRequestMatch(requestView(current), profiles, currentContact, wall, new HashMap<>());
    }
    static boolean adaptiveCompleteRequestMatch(RequestView current, List<ReaderProfileMatcher.Profile> profiles,
                                                String currentContact, long wall,
                                                Map<List<ReaderProfileMatcher.Event>,RequestView> parsed) {
        if (current.events.size() > 60 || profiles.size() > 120 || currentContact == null || currentContact.isEmpty()
                || wall <= 0 || !hasRequestShape(current.events)) return false;
        RequestPhases now = current.requests;
        if (!now.complete() || now.phases().isEmpty()) return false;
        Map<String,ReaderProfileMatcher.Profile> contacts = new LinkedHashMap<>();
        Set<String> conflictingContacts = new HashSet<>();
        String aid = "";
        for (var profile : profiles) {
            if (profile.events().size() > 60 || profile.aid().isEmpty() || profile.contact().isEmpty()
                    || profile.contact().equals(currentContact) || profile.wall() <= 0
                    || profile.lastSeen() < profile.wall() || wall < profile.lastSeen()
                    || !(ReaderProfileMatcher.trialAvailable(profile, wall)
                        || profile.settled() && profile.supportsLabel())) continue;
            if (!aid.isEmpty() && !aid.equals(profile.aid())) return false;
            aid = profile.aid();
            if (conflictingContacts.contains(profile.contact())) continue;
            var previous = contacts.putIfAbsent(profile.contact(), profile);
            if (previous != null && !previous.events().equals(profile.events())) {
                // Ambiguous snapshots of one contact cannot let input order pick
                // the more convenient measurement or widen an independent cohort.
                contacts.remove(profile.contact()); conflictingContacts.add(profile.contact());
            }
        }
        if (contacts.size() < 2) return false;
        List<List<Pattern>> aligned = new ArrayList<>(), completeHistories = new ArrayList<>();
        for (var profile : contacts.values()) {
            List<Pattern> history = parsed.computeIfAbsent(profile.events(), ProtocolFeatures::requestView).requests.phases();
            List<Pattern> phases = new ArrayList<>();
            for (Pattern query : now.phases()) {
                Pattern selected = closestCompletePhase(query, history);
                if (selected == null) break;
                phases.add(selected);
            }
            if (phases.size() == now.phases().size()) {
                aligned.add(List.copyOf(phases)); completeHistories.add(history);
            }
        }
        if (aligned.size() < 2) return false;
        // The closest-vector fast path checks bounded contact cohorts. When it
        // cannot explain joint timing, the fallback visits real phase pairs and
        // intersects interval unions instead of multiplying all phase choices.
        // Histories/indexes may share computation; contacts never share votes.
        Map<List<Pattern>,Map<List<Integer>,List<Pattern>>> phaseIndexes = new HashMap<>();
        Set<TimingCohort> checkedCohorts = new HashSet<>();
        for (List<Pattern> anchor : new LinkedHashSet<>(aligned)) {
            List<List<Pattern>> cohort = new ArrayList<>(), histories = new ArrayList<>();
            for (int index = 0; index < aligned.size(); index++) {
                List<Pattern> candidate = aligned.get(index);
                boolean coherent = true;
                for (int phase = 0; phase < anchor.size(); phase++)
                    if (!compatible(candidate.get(phase), anchor.get(phase), .25)) { coherent = false; break; }
                if (coherent) { cohort.add(candidate); histories.add(completeHistories.get(index)); }
            }
            if (cohort.size() >= 2 && checkedCohorts.add(new TimingCohort(anchor, List.copyOf(cohort)))
                    && completeEnvelopeContains(now.phases(), cohort)
                    && (jointTimingContains(now.phases(), cohort)
                        || alternativeTimingContains(now.phases(), histories, anchor, phaseIndexes))) return true;
        }
        return false;
    }
    /** One interpolation weight must explain the whole measured vector, including
     * every phase. Marginal timing ranges alone can combine mutually exclusive
     * fast/slow intervals into a request no independent contact ever exhibited.
     * Baseline measurement tolerance remains 1%/100us; interpolation never drops
     * a command, extrapolates a new timing extreme, or creates an extra vote. */
    private static boolean jointTimingContains(List<Pattern> query, List<List<Pattern>> cohort) {
        List<List<Pattern>> vectors = new ArrayList<>(new LinkedHashSet<>(cohort));
        for (int left = 0; left < vectors.size(); left++) for (int right = left; right < vectors.size(); right++) {
            double low = 0, high = 1;
            for (int phase = 0; phase < query.size() && low <= high; phase++)
                for (int gap = 0; gap < query.get(phase).gaps().size(); gap++) {
                    double a = vectors.get(left).get(phase).gaps().get(gap);
                    double b = vectors.get(right).get(phase).gaps().get(gap);
                    double q = query.get(phase).gaps().get(gap), delta = b - a;
                    double slack = Math.max(100, Math.min(a, b) * .01);
                    if (delta == 0) { if (Math.abs(q - a) > slack) { low = 1; high = 0; break; } }
                    else {
                        double x = (q - slack - a) / delta, y = (q + slack - a) / delta;
                        low = Math.max(low, Math.min(x, y)); high = Math.min(high, Math.max(x, y));
                        if (low > high) break;
                    }
                }
            if (low <= high) return true;
        }
        return false;
    }
    private record TimingCohort(List<Pattern> anchor, List<List<Pattern>> contacts) {}
    private record AlphaInterval(double low, double high) {}
    /** Solve real alternative phases after the established cohort has passed its
     * original MAD envelope. One pair of independent contacts, one alpha direction
     * and one cohort-anchor direction cover every current phase. Interval unions
     * remove the need to enumerate a Cartesian product of phase choices. */
    private static boolean alternativeTimingContains(List<Pattern> query, List<List<Pattern>> histories,
                                                     List<Pattern> cohortAnchor,
                                                     Map<List<Pattern>,Map<List<Integer>,List<Pattern>>> phaseIndexes) {
        List<Map<List<Integer>,List<Pattern>>> indexed = new ArrayList<>(); boolean alternatives = false;
        for (List<Pattern> history : histories) {
            Map<List<Integer>,List<Pattern>> byKeys = phaseIndexes.computeIfAbsent(history, phases -> {
                Map<List<Integer>,List<Pattern>> result = new HashMap<>();
                for (Pattern phase : new LinkedHashSet<>(phases))
                    result.computeIfAbsent(phase.keys(), unused -> new ArrayList<>()).add(phase);
                return result;
            });
            for (Pattern phase : query) if (byKeys.getOrDefault(phase.keys(), List.of()).size() > 1) alternatives = true;
            indexed.add(byKeys);
        }
        if (!alternatives) return false;
        for (int left = 0; left < indexed.size(); left++) for (int right = left + 1; right < indexed.size(); right++) {
            List<AlphaInterval> feasible = List.of(new AlphaInterval(0, 1));
            for (int phaseIndex = 0; phaseIndex < query.size(); phaseIndex++) {
                Pattern phase = query.get(phaseIndex), measuredAnchor = cohortAnchor.get(phaseIndex);
                List<AlphaInterval> possible = new ArrayList<>();
                for (Pattern a : indexed.get(left).getOrDefault(phase.keys(), List.of()))
                    for (Pattern b : indexed.get(right).getOrDefault(phase.keys(), List.of())) {
                        if (!compatible(a, measuredAnchor, .25) || !compatible(b, measuredAnchor, .25)) continue;
                        AlphaInterval interval = phaseInterpolation(phase, a, b);
                        if (interval != null) possible.add(interval);
                    }
                feasible = intersectIntervals(feasible, mergeIntervals(possible));
                if (feasible.isEmpty()) break;
            }
            if (!feasible.isEmpty()) return true;
        }
        return false;
    }
    private static AlphaInterval phaseInterpolation(Pattern query, Pattern left, Pattern right) {
        double low = 0, high = 1;
        for (int gap = 0; gap < query.gaps().size(); gap++) {
            double a = left.gaps().get(gap), b = right.gaps().get(gap), q = query.gaps().get(gap);
            double slack = Math.max(100, Math.min(a, b) * .01), delta = b - a;
            if (delta == 0) { if (Math.abs(q - a) > slack) return null; }
            else {
                double x = (q - slack - a) / delta, y = (q + slack - a) / delta;
                low = Math.max(low, Math.min(x, y)); high = Math.min(high, Math.max(x, y));
                if (low > high) return null;
            }
        }
        return new AlphaInterval(low, high);
    }
    private static List<AlphaInterval> mergeIntervals(List<AlphaInterval> intervals) {
        if (intervals.isEmpty()) return List.of();
        intervals.sort(Comparator.comparingDouble(AlphaInterval::low).thenComparingDouble(AlphaInterval::high));
        List<AlphaInterval> merged = new ArrayList<>();
        for (AlphaInterval next : intervals) {
            if (merged.isEmpty() || next.low() > merged.get(merged.size() - 1).high()) merged.add(next);
            else {
                AlphaInterval previous = merged.remove(merged.size() - 1);
                merged.add(new AlphaInterval(previous.low(), Math.max(previous.high(), next.high())));
            }
        }
        return merged;
    }
    private static List<AlphaInterval> intersectIntervals(List<AlphaInterval> left, List<AlphaInterval> right) {
        List<AlphaInterval> result = new ArrayList<>(); int i = 0, j = 0;
        while (i < left.size() && j < right.size()) {
            AlphaInterval a = left.get(i), b = right.get(j);
            double low = Math.max(a.low(), b.low()), high = Math.min(a.high(), b.high());
            if (low <= high) result.add(new AlphaInterval(low, high));
            if (a.high() < b.high()) i++; else j++;
        }
        return result;
    }
    private static Pattern closestCompletePhase(Pattern query, List<Pattern> history) {
        Pattern selected = null; double best = Double.POSITIVE_INFINITY;
        for (Pattern candidate : history) {
            if (!candidate.keys().equals(query.keys())) continue;
            double distance = 0;
            for (int i = 0; i < query.gaps().size(); i++) {
                long reference = candidate.gaps().get(i);
                distance = Math.max(distance, Math.abs(query.gaps().get(i) - reference) / Math.max(100, reference * .25));
            }
            // Select an actual complete vector, never one interval from each of
            // several historical phases. Ties keep the original phase order.
            if (distance < best) { selected = candidate; best = distance; }
        }
        return selected;
    }
    private static boolean completeEnvelopeContains(List<Pattern> query, List<List<Pattern>> cohort) {
        for (int phase = 0; phase < query.size(); phase++) for (int gap = 0; gap < query.get(phase).gaps().size(); gap++) {
            List<Long> values = new ArrayList<>();
            for (List<Pattern> contact : cohort) values.add(contact.get(phase).gaps().get(gap));
            double center = median(values);
            List<Long> deviations = new ArrayList<>();
            for (long value : values) deviations.add(Math.round(Math.abs(value - center)));
            double learned = Math.max(Math.max(100, center * .01), 3 * median(deviations));
            double tolerance = Math.min(Math.max(100, center * .25), learned);
            if (Math.abs(query.get(phase).gaps().get(gap) - center) > tolerance) return false;
        }
        return true;
    }
    private static Map<Integer,Integer> adaptive(List<ReaderProfileMatcher.Event> events,List<ReaderProfileMatcher.Profile> profiles,
                                                boolean informativeOnly,boolean exactRequests) {
        Map<Integer,Integer> hits = new HashMap<>();
        if (informativeOnly && hasRequestShape(events)) return hits;
        Set<Integer> independent = independentIndices(profiles);
        List<List<Variant>> history = profiles.stream().map(p -> requestConflict(events, p.events())
            || informativeOnly && hasRequestShape(p.events()) || exactRequests && !hasRequestShape(p.events())
                ? List.<Variant>of() : views(informativeOnly || exactRequests ? p.events() : opcodeView(p.events())))
            .collect(java.util.stream.Collectors.toList());
        for (Variant queryVariant : views(informativeOnly || exactRequests ? events : opcodeView(events))) {
            Pattern query = queryVariant.pattern();
            if (informativeOnly && !informative(query)) continue;
            List<List<Pattern>> matching = new ArrayList<>();
            for (List<Variant> one : history) {
                List<Pattern> slices = new ArrayList<>();
                for (Variant v : one)
                    if (queryVariant.skipped() + v.skipped() <= 1) slices.addAll(slices(v.pattern(), query.keys()));
                matching.add(slices);
            }
            for (List<Pattern> one : matching) for (Pattern anchor : one) {
                Map<Integer,Pattern> cohort = new HashMap<>();
                for (int i = 0; i < matching.size(); i++) if (independent.contains(i)) for (Pattern p : matching.get(i))
                    if (compatible(p, anchor, .25)) { cohort.put(i, p); break; }
                if (cohort.size() < 2) continue;
                boolean matches = true;
                for (int gap = 0; gap < query.gaps().size(); gap++) {
                    List<Long> values = new ArrayList<>();
                    for (Pattern p : cohort.values()) values.add(p.gaps().get(gap));
                    double center = median(values);
                    List<Long> deviations = new ArrayList<>();
                    for (long v : values) deviations.add(Math.round(Math.abs(v - center)));
                    double learned = Math.max(Math.max(100, center * .01), 3 * median(deviations));
                    double tolerance = Math.min(Math.max(100, center * .25), learned);
                    if (Math.abs(query.gaps().get(gap) - center) > tolerance) { matches = false; break; }
                }
                if (matches && jointTimingContains(List.of(query), cohort.values().stream().map(List::of)
                        .collect(java.util.stream.Collectors.toList())))
                    for (int index : cohort.keySet()) hits.merge(index, query.keys().size(), Math::max);
            }
        }
        return hits;
    }
    private static Set<Integer> independentIndices(List<ReaderProfileMatcher.Profile> profiles) {
        Map<List<String>,Integer> contacts = new LinkedHashMap<>(); Set<List<String>> conflicts = new HashSet<>();
        for (int index = 0; index < profiles.size(); index++) {
            var profile = profiles.get(index);
            if (profile.contact().isEmpty()) continue;
            List<String> key = List.of(profile.aid(), profile.contact());
            if (conflicts.contains(key)) continue;
            Integer previous = contacts.putIfAbsent(key, index);
            if (previous != null && !profiles.get(previous).events().equals(profile.events())) {
                contacts.remove(key); conflicts.add(key);
            }
        }
        return new HashSet<>(contacts.values());
    }
    private static List<Pattern> slices(Pattern pattern, List<Integer> keys) {
        List<Pattern> result = new ArrayList<>();
        for (int start = 0; start + keys.size() <= pattern.keys().size(); start++)
            if (pattern.keys().subList(start, start + keys.size()).equals(keys))
                result.add(new Pattern(List.copyOf(keys), List.copyOf(pattern.gaps().subList(start, start + keys.size() - 1))));
        return result;
    }
    public static boolean pollingOnly(List<ReaderProfileMatcher.Event> events) {
        boolean poll = false;
        for (var e : events) if (e.command() != 0) {
            if (e.command() != 0x26 && e.command() != 0x52) return false;
            poll = true;
        }
        return poll;
    }
    private static double median(List<Long> values) {
        values.sort(Long::compareTo); int n = values.size();
        return n % 2 == 0 ? (values.get(n / 2 - 1) + (double)values.get(n / 2)) / 2 : values.get(n / 2);
    }
    private ProtocolFeatures() {}
}
