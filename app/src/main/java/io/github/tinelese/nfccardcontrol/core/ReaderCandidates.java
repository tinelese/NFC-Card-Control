package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** A batch from the NFC controller is separate from radio-place evidence. */
public final class ReaderCandidates {
    private final Map<String, Integer> scores = new HashMap<>();
    private boolean complete;
    private long observed = -1;
    private long revision, snapshotRevision = -1;
    private String session = "";
    private boolean snapshot;
    private boolean evidenceReady, requestComplete;
    private String leader = "";
    private long leaderSince = -1, strongSince = -1, completeSince = -1;
    private long requestObserved = -1, requestEpoch = -1;
    private Set<String> requestEligible = Set.of();
    private Set<String> requestConflicts = Set.of();
    private long requestConflictAt = -1;
    public record Lease(String aid, String session, long snapshotRevision, long revision, boolean fused) {
        public Lease(String aid, String session, long snapshotRevision, long revision) { this(aid, session, snapshotRevision, revision, false); }
    }
    /** A current complete request, separate from mature target confidence. Only its
     * owning candidate store can issue it; consumers must revalidate before acting. */
    public static final class CompleteRequestLease {
        private final ReaderCandidates owner;
        private final String aid, contact;
        private final Set<String> eligible;
        private final long snapshotRevision, revision, requestEpoch, qualifiedAt, requestObservedAt;
        private CompleteRequestLease(ReaderCandidates owner, String aid, String contact, Set<String> eligible,
                                     long snapshotRevision, long revision, long requestEpoch, long qualifiedAt, long requestObservedAt) {
            this.owner = owner; this.aid = aid; this.contact = contact; this.eligible = Set.copyOf(eligible);
            this.snapshotRevision = snapshotRevision; this.revision = revision; this.requestEpoch = requestEpoch;
            this.qualifiedAt = qualifiedAt; this.requestObservedAt = requestObservedAt;
        }
        public String aid() { return aid; }
        public String contact() { return contact; }
        public long snapshotRevision() { return snapshotRevision; }
        public long revision() { return revision; }
        public long requestEpoch() { return requestEpoch; }
        public long qualifiedAt() { return qualifiedAt; }
        public long requestObservedAt() { return requestObservedAt; }
    }
    public synchronized void clear() { scores.clear(); complete = false; observed = -1; session = ""; snapshotRevision = -1; snapshot = false; evidenceReady = requestComplete = false; requestEligible = requestConflicts = Set.of(); requestConflictAt = -1; leader = ""; leaderSince = strongSince = completeSince = requestObserved = requestEpoch = -1; revision++; }
    public synchronized void invalidatePositive() {
        if (requestConflicts.isEmpty()) { clear(); return; }
        scores.clear(); evidenceReady = requestComplete = false; leader = "";
        leaderSince = strongSince = completeSince = requestObserved = -1; revision++;
    }
    public synchronized void offer(Map<String, Integer> matches, boolean more, long now) {
        if (!requestConflicts.isEmpty()) return;
        if (snapshot || complete || observed >= 0 && (now < observed || now - observed > 1500)) clear();
        matches.forEach((aid, score) -> { if (score >= 80 && score <= 100) scores.merge(aid, score, Math::max); });
        complete = !more; observed = now; revision++;
    }
    /** Native matches are full snapshots; an empty snapshot explicitly withdraws the old match. */
    public synchronized boolean replace(Map<String, Integer> matches, String contact, long update, long at) {
        return replace(matches, contact, update, at, false);
    }
    /** Readiness is earned from independent timed access phases, never packet count or elapsed waiting. */
    public synchronized boolean replace(Map<String, Integer> matches, String contact, long update, long at, boolean ready) {
        return replace(matches, contact, update, at, ready, false, -1, -1, -1, Set.of(), Set.of(), -1);
    }
    public synchronized boolean replace(Map<String, Integer> matches, String contact, long update, long at,
                                         boolean ready, boolean completeRequest, long qualifiedAt, long requestAt, long epoch,
                                         Set<String> qualifiedEligible, Set<String> conflicts, long conflictAt) {
        if (qualifiedEligible == null || conflicts == null) return rejectSnapshot();
        if (snapshot && session.equals(contact) && (update < snapshotRevision || at < observed)) return rejectSnapshot();
        if (snapshot && session.equals(contact) && !requestConflicts.isEmpty() && update > snapshotRevision
                && conflicts.isEmpty() && conflictAt == -1 && qualifiedEligible.isEmpty()
                && !ready && !completeRequest && matches.isEmpty() && qualifiedAt == -1 && requestAt == -1 && epoch == -1) {
            // An empty withdrawal revokes executable evidence, not the physical
            // conflict. Carry its original authority across the newer snapshot.
            conflicts = requestConflicts; conflictAt = requestConflictAt; qualifiedEligible = requestEligible;
        }
        Map<String, Integer> valid = new HashMap<>();
        matches.forEach((aid, score) -> { if (score >= 80 && score <= 100) valid.put(aid, score); });
        // Completeness is a typed, current-contact request lease supplied by the
        // matcher. Neither a score nor a bare boolean can manufacture that lease.
        boolean conflicting = !conflicts.isEmpty();
        if (snapshot && session.equals(contact) && !requestConflicts.isEmpty()
                && (update == snapshotRevision && (!requestConflicts.equals(conflicts) || !requestEligible.equals(qualifiedEligible)
                        || requestConflictAt != conflictAt || !scores.equals(valid))
                    || !conflicting && (!completeRequest || requestAt <= requestConflictAt))) return rejectSnapshot();
        if (conflicting ? completeRequest || ready || contact.isEmpty() || update < 0 || conflicts.size() < 2 || conflicts.size() > 16
                || qualifiedEligible.isEmpty() || qualifiedEligible.size() > 16 || !qualifiedEligible.containsAll(conflicts)
                || !qualifiedEligible.containsAll(matches.keySet()) || conflictAt < 0 || conflictAt > at
                || conflicts.stream().anyMatch(aid -> aid == null || aid.isEmpty())
                || qualifiedEligible.stream().anyMatch(aid -> aid == null || aid.isEmpty())
                || snapshot && session.equals(contact) && !requestConflicts.isEmpty() && conflictAt < requestConflictAt
            : conflictAt != -1) return rejectSnapshot();
        if (completeRequest ? conflicting || qualifiedEligible.isEmpty() || qualifiedEligible.size() > 16
                || qualifiedEligible.stream().anyMatch(aid -> aid == null || aid.isEmpty())
                || contact.isEmpty() || update < 0 || qualifiedAt < 0 || requestAt < qualifiedAt || requestAt > at
                || at - requestAt > 1500 || epoch < 0 || valid.size() != 1 || matches.size() != 1
                || valid.values().iterator().next() < 95 || !qualifiedEligible.containsAll(valid.keySet())
                || snapshot && session.equals(contact) && requestEpoch >= 0 && (epoch < requestEpoch
                    || epoch == requestEpoch && (!requestComplete || qualifiedAt != completeSince || requestAt < requestObserved
                        || !requestEligible.equals(qualifiedEligible) || !scores.keySet().equals(valid.keySet())))
            : qualifiedAt != -1 || requestAt != -1 || epoch != -1 || !conflicting && !qualifiedEligible.isEmpty()) return rejectSnapshot();
        boolean discontinuity = !session.equals(contact) || observed >= 0 && (at < observed || at - observed > 1500);
        if (discontinuity) {
            leader = ""; leaderSince = strongSince = completeSince = -1;
            requestEpoch = -1;
        }
        boolean qualified = ready && valid.values().stream().anyMatch(score -> score >= 98);
        boolean changed = !snapshot || discontinuity || update != snapshotRevision || !scores.equals(valid)
            || evidenceReady != qualified || requestComplete != completeRequest
            || !requestEligible.equals(qualifiedEligible)
            || !requestConflicts.equals(conflicts) || requestConflictAt != conflictAt
            || completeRequest && (completeSince != qualifiedAt || requestEpoch != epoch);
        scores.clear(); scores.putAll(valid); complete = true; observed = at;
        snapshot = true; session = contact; snapshotRevision = update; evidenceReady = qualified; requestComplete = completeRequest;
        requestEligible = Set.copyOf(qualifiedEligible);
        requestConflicts = Set.copyOf(conflicts); requestConflictAt = conflictAt;
        requestObserved = completeRequest ? requestAt : -1;
        if (completeRequest) requestEpoch = epoch;
        String best = choose(completeRequest || conflicting ? qualifiedEligible : valid.keySet(), at);
        if (!leader.equals(best)) { leader = best; leaderSince = best.isEmpty() ? -1 : at; strongSince = completeSince = -1; }
        if (!best.isEmpty() && requestComplete) completeSince = qualifiedAt;
        else completeSince = -1;
        if (!best.isEmpty() && valid.getOrDefault(best, 0) >= 100) {
            if (strongSince < 0) strongSince = at;
        } else strongSince = -1;
        if (changed) revision++;
        return changed;
    }
    private boolean rejectSnapshot() { if (!requestConflicts.isEmpty()) invalidatePositive(); return false; }
    public synchronized Lease lease(Set<String> eligible, long now) { return new Lease(choose(eligible, now), snapshot ? session : "", snapshotRevision, revision); }
    public synchronized Lease fusedLease(String aid, Set<String> eligible, long now) {
        return new Lease(fresh(now) && eligibleDomain(eligible) && eligible.contains(aid) && scores.containsKey(aid) ? aid : "",
            snapshot ? session : "", snapshotRevision, revision, true);
    }
    public synchronized boolean valid(Lease lease, Set<String> eligible, long now) {
        return lease.revision == revision && !lease.aid.isEmpty() && (lease.fused
            ? fresh(now) && eligibleDomain(eligible) && eligible.contains(lease.aid) && scores.containsKey(lease.aid)
            : lease.aid.equals(choose(eligible, now)));
    }
    public synchronized long revision() { return revision; }
    /** A conflict constrains this contact until an explicit replacement/withdrawal;
     * elapsed time can expire positive scores, never turn known conflict into absence. */
    public synchronized Set<String> requestConflicts(String contact, Set<String> eligible) {
        return snapshot && session.equals(contact) && requestEligible.equals(eligible) ? requestConflicts : Set.of();
    }
    public synchronized long requestConflictAt() { return requestConflictAt; }
    public synchronized CompleteRequestLease completeRequestLease(String aid, String contact, Set<String> eligible, long now) {
        if (aid == null || contact == null || eligible == null || !snapshot || !requestComplete || !complete
                || contact.isEmpty() || !contact.equals(session) || !requestEligible.equals(eligible) || scores.size() != 1 || !eligible.contains(aid)
                || !aid.equals(leader) || !aid.equals(choose(eligible, now)) || snapshotRevision < 0 || requestEpoch < 0
                || completeSince < 0 || requestObserved < completeSince || requestObserved > observed) return null;
        return new CompleteRequestLease(this, aid, contact, eligible, snapshotRevision, revision,
            requestEpoch, completeSince, requestObserved);
    }
    public synchronized boolean validCompleteRequest(CompleteRequestLease lease, Set<String> eligible, long now) {
        if (lease == null || lease.owner != this || eligible == null || !lease.eligible.equals(eligible)
                || lease.revision != revision || lease.snapshotRevision != snapshotRevision || !snapshot || !requestComplete
                || !lease.contact.equals(session) || lease.requestEpoch != requestEpoch || lease.qualifiedAt != completeSince
                || requestObserved < lease.requestObservedAt || now < lease.requestObservedAt
                || now - lease.requestObservedAt > 1500) return false;
        return complete && fresh(now) && scores.size() == 1 && lease.aid.equals(leader)
            && requestEligible.equals(eligible)
            && eligible.contains(lease.aid) && lease.aid.equals(choose(eligible, now));
    }
    /** Explicit readiness for this fresh snapshot; a high score alone is not this proof. */
    public synchronized boolean ready(String aid, Set<String> eligible, long now) {
        return snapshot && evidenceReady && !aid.isEmpty() && aid.equals(leader)
            && scores.getOrDefault(aid, 0) >= 98 && aid.equals(choose(eligible, now));
    }
    /** Current-contact hold only: an exact complete request can preserve the card immediately.
     * This does not promote a trial to mature evidence, success, or a teacher for wireless learning.
     * Waiting alone never qualifies an incomplete request or a snapshot from another contact.
     */
    public synchronized boolean supportsCurrent(String aid, String contact, Set<String> eligible, long now) {
        return currentSupportDelay(aid, contact, eligible, now, Long.MAX_VALUE) == 0;
    }
    /** -1 means no concrete current request. A complete request must have qualified
     * by the fixed re-tap cutoff; later polling cannot move that time or renew its lease.
     * Explicitly ready protocol evidence does not need an observation grace period.
     */
    public synchronized long currentSupportDelay(String aid, String contact, Set<String> eligible, long now,
                                                 long evidenceDeadline) {
        if (!snapshot || contact.isEmpty() || !session.equals(contact) || aid.isEmpty()
                || !aid.equals(leader) || !aid.equals(choose(eligible, now))) return -1;
        if (ready(aid, eligible, now)) return 0;
        return requestComplete && completeSince >= 0 && completeSince <= evidenceDeadline
            ? activationDelay(aid, eligible, now) : -1;
    }
    /** Short matching prefixes need time to be distinguished from a different reader's later phase.
     * Applies only to native protocol predictions, never physical re-tap exploration or native AID hints.
     * A complete, unique request consumes immediately; an incomplete candidate still
     * settles. Duplicate packets do not move either start or count as independent support.
     */
    public synchronized long activationDelay(String aid, Set<String> eligible, long now) {
        if (!snapshot) return 0;
        if (!fresh(now) || !eligibleDomain(eligible) || !eligible.contains(aid) || !scores.containsKey(aid)) return -1;
        if (!aid.equals(leader)) return 0; // ambiguous set requires independent radio fusion
        if (ready(aid, eligible, now)) return 0;
        if (requestComplete && completeSince >= 0) return 0;
        long ready = leaderSince + 650;
        if (strongSince >= 0) ready = Math.min(ready, strongSince + 220);
        return Math.max(0, ready - now);
    }
    public synchronized String choose(Set<String> eligible, long now) {
        if (!fresh(now) || !eligibleDomain(eligible) || !requestConflicts.isEmpty()) return "";
        // Only the leader and its margin matter. Recompute from current scores and
        // eligibility so withdrawals, expiry and catalog changes remain immediate.
        String bestAid = "";
        int best = -1, runner = -1;
        for (var entry : scores.entrySet()) {
            if (!eligible.contains(entry.getKey())) continue;
            int score = entry.getValue();
            if (score > best) {
                runner = best; best = score; bestAid = entry.getKey();
            } else if (score > runner) runner = score;
        }
        if (best < 0 || snapshot && best < 95 || runner >= 0 && best - runner < 15) return "";
        return bestAid;
    }
    private boolean fresh(long now) {
        long evidenceAt = requestComplete ? requestObserved : !requestConflicts.isEmpty() ? requestConflictAt : observed;
        return complete && observed >= 0 && now >= observed && evidenceAt >= 0 && now >= evidenceAt && now - evidenceAt <= 1500;
    }
    private boolean eligibleDomain(Set<String> eligible) { return !requestComplete && requestConflicts.isEmpty() || requestEligible.equals(eligible); }
    public synchronized Map<String,Integer> snapshot(Set<String> eligible, long now) {
        if (!fresh(now) || !eligibleDomain(eligible)) return Map.of();
        Map<String,Integer> out = new TreeMap<>();
        scores.forEach((aid, score) -> { if (eligible.contains(aid)) out.put(aid, score); }); return Map.copyOf(out);
    }
    public synchronized String status() { return "候选 " + scores.size() + (complete ? " · 本批已结束" : " · 等待本批结束"); }
    public synchronized boolean waiting(long now) { return !complete && observed>=0 && now>=observed && now-observed<=1500; }
}
