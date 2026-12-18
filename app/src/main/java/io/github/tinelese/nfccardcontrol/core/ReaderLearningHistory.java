package io.github.tinelese.nfccardcontrol.core;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Original protocol evidence plus a reversible state; state changes never create an observation. */
public final class ReaderLearningHistory {
    public static final int MAX_ROWS = 240;
    public static final Set<String> STATES = Set.of("active", "withdrawn", "quarantined");
    public static final Set<String> COLLECTIONS = Set.of("profiles", "observedProfiles");
    public record Row(String id, String collection, ReaderProfileMatcher.Profile profile, String status,
                      String reason, long revision, String controlId, String outcome) {
        public Row {
            if (!COLLECTIONS.contains(collection) || !STATES.contains(status) || profile == null
                    || !ReaderLearningHistory.id(collection, profile).equals(id) || revision <= 0
                    || reason == null || reason.length() > 240 || controlId == null || controlId.length() > 80
                    || outcome == null || !Set.of("", "revoked", "restored", "conflict").contains(outcome)
                    || controlId.isEmpty() != outcome.isEmpty()
                    || outcome.equals("revoked") && !status.equals("withdrawn")
                    || outcome.equals("restored") && !status.equals("active")
                    || outcome.equals("conflict") && !status.equals("quarantined")) throw new IllegalArgumentException("Invalid protocol history state");
        }
        public boolean active() { return status.equals("active"); }
    }
    private final LinkedHashMap<String,Row> rows = new LinkedHashMap<>();
    private long revision;
    public long revision() { return revision; }
    public List<Row> rows() { return List.copyOf(rows.values()); }
    public int inactiveCount() {
        int count = 0;
        for (Row row : rows.values()) if (!row.active()) count++;
        return count;
    }
    public Row get(String id) { return rows.get(id); }
    public void clear() { long next = nextRevision(); rows.clear(); revision = next; }
    /** Only after a different durable storage generation has been established. */
    public void resetForGeneration() { rows.clear(); revision = 0; }
    private long nextRevision() {
        if (revision == Long.MAX_VALUE) throw new IllegalStateException("Protocol history revision exhausted");
        return revision + 1;
    }
    /** Reconcile a live collection without re-hashing every profile for every historical row. */
    public void reconcile(String collection, List<ReaderProfileMatcher.Profile> live) {
        if (live.isEmpty() && rows.isEmpty()) return;
        for (var profile : List.copyOf(live)) if (!retain(collection, profile)) live.remove(profile);
        // Build after retain/removal: withdrawn records must never count as live.
        // This is local to this save, so rollback, restore and clear cannot leave stale membership.
        Set<String> liveIds;
        if (live.isEmpty()) liveIds = Set.of();
        else if (live.size() == 1) liveIds = Set.of(id(collection, live.get(0)));
        else {
            liveIds = new HashSet<>();
            for (var profile : live) liveIds.add(id(collection, profile));
        }
        for (var row : rows()) if (row.collection().equals(collection) && row.active() && !liveIds.contains(row.id()))
            withdraw(collection, row.profile(), "协议模板已退出生效集合，原记录保留");
    }
    public static String id(String collection, ReaderProfileMatcher.Profile profile) {
        return "protocol:" + UUID.nameUUIDFromBytes((collection + "\n" + profile.aid() + "\n" + profile.contact())
            .getBytes(StandardCharsets.UTF_8));
    }
    public boolean blocked(String aid, String contact) {
        return rows.values().stream().anyMatch(row -> !row.active() && row.profile().aid().equals(aid)
            && row.profile().contact().equals(contact));
    }
    /** Only live evidence may refine a live row. A delayed callback cannot revive a withdrawal. */
    public boolean retain(String collection, ReaderProfileMatcher.Profile profile) {
        String id = id(collection, profile); Row old = rows.get(id);
        if (old != null && !old.active() || old == null && blocked(profile.aid(), profile.contact())) return false;
        if (old != null && old.profile().equals(profile)) return true;
        Row next = new Row(id, collection, profile, "active", old == null ? "" : old.reason(), nextRevision(),
            old == null ? "" : old.controlId(), old == null ? "" : old.outcome());
        rows.put(id, next); revision = next.revision();
        trim(); return true;
    }
    public boolean withdraw(String collection, ReaderProfileMatcher.Profile profile, String reason) {
        String id = id(collection, profile); Row old = rows.get(id);
        if (old != null && !old.active()) return false;
        Row next = new Row(id, collection, profile, "withdrawn", reason, nextRevision(), "", "");
        rows.put(id, next); revision = next.revision();
        trim(); return true;
    }
    /** Caller has already checked ownership, revision, eligibility and competing card templates. */
    public Row control(Row old, String status, String reason, String controlId, String outcome) {
        if (old == null || rows.get(old.id()) != old) throw new IllegalArgumentException("Stale protocol row");
        Row next = new Row(old.id(), old.collection(), old.profile(), status, reason, nextRevision(), controlId, outcome);
        rows.put(next.id(), next); revision = next.revision(); trim(); return next;
    }
    public void rollbackControl(Row before, Row attempted, long previousRevision) {
        if (rows.get(attempted.id()) != attempted || previousRevision < before.revision())
            throw new IllegalArgumentException("Cannot roll back a newer protocol state");
        rows.put(before.id(), before); revision = previousRevision;
    }
    public void restoreStored(Row row) {
        if (rows.containsKey(row.id()) || rows.size() >= MAX_ROWS) throw new IllegalArgumentException("Duplicate or excessive protocol history");
        rows.put(row.id(), row); revision = Math.max(revision, row.revision());
    }
    private void trim() {
        while (rows.size() > MAX_ROWS) {
            Row victim = rows.values().stream().filter(row -> !row.active())
                .min(Comparator.comparingLong(Row::revision)).orElseGet(() -> rows.values().iterator().next());
            rows.remove(victim.id());
        }
    }
    /** Conservative overlap: a shared compatible distinctive phase is enough to require review. */
    public static boolean overlaps(ReaderProfileMatcher.Profile first, ReaderProfileMatcher.Profile other) {
        if (first.aid().equals(other.aid())) return false;
        var a = first.events(); var b = other.events();
        if (ProtocolFeatures.requestConflict(a, b) || ProtocolFeatures.requestConflict(b, a)) return false;
        if (ReaderProfileMatcher.sameTrialProtocol(a, b) || ReaderProfileMatcher.sameTrialProtocol(b, a)
                || ReaderProfileMatcher.match(a, b) >= 4 || ReaderProfileMatcher.match(b, a) >= 4) return true;
        var left = ProtocolFeatures.opcodeView(a); var right = ProtocolFeatures.opcodeView(b);
        return ReaderProfileMatcher.sameTrialProtocol(left, right) || ReaderProfileMatcher.sameTrialProtocol(right, left);
    }
}
