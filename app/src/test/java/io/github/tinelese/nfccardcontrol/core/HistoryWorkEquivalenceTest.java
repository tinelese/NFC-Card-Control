package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import static org.junit.Assert.*;

/** Frozen 0.9.74 reconciliation oracle against changing histories, not only repeated cache hits. */
@RunWith(Parameterized.class)
public class HistoryWorkEquivalenceTest {
    @Parameterized.Parameters(name="size={0}, workload={1}")
    public static Collection<Object[]> cases() {
        List<Object[]> cases = new ArrayList<>();
        for (int size : new int[]{0, 1, 2, 3, 8, 24, 48, 120, 168, 240})
            for (int mode = 0; mode < 5; mode++) cases.add(new Object[]{size, mode});
        return cases;
    }
    private final int size, mode;
    public HistoryWorkEquivalenceTest(int size, int mode) { this.size=size; this.mode=mode; }
    public static void original(ReaderLearningHistory history, String name, List<ReaderProfileMatcher.Profile> live) {
        for (var profile : List.copyOf(live)) if (!history.retain(name, profile)) live.remove(profile);
        for (var row : history.rows()) if (row.collection().equals(name) && row.active()
                && live.stream().noneMatch(p -> ReaderLearningHistory.id(name, p).equals(row.id())))
            history.withdraw(name, row.profile(), "协议模板已退出生效集合，原记录保留");
    }
    public static ReaderProfileMatcher.Profile profile(int n, int step) {
        return new ReaderProfileMatcher.Profile(n % 2 == 0 ? "0102030405" : "0102030406",
            List.of(new ReaderProfileMatcher.Event(103, 9, 1000 + step, 0x52)), true, 1000,
            "contact" + n, EvidenceIdentity.Origin.MANUAL, false, 1500 + step);
    }
    private void transition(ReaderLearningHistory h, List<ReaderProfileMatcher.Profile> live, int step) {
        if (mode == 0) return;
        if (mode == 1) { // Continuous real measurements, identity unchanged.
            for (int i=0; i<live.size(); i++) live.set(i, profile(i, step));
        } else if (mode == 2) { // Eviction, withdrawal and delayed replay, including duplicates.
            if (!live.isEmpty()) live.remove(0);
            var p=profile(size+step, step); live.add(p);
            if (step%3==0) live.add(p);
            if (step%4==0) h.withdraw("profiles", p, "user withdrawal");
        } else if (mode == 3) { // Controls, rollback and same-contact cross-collection replay.
            if (!h.rows().isEmpty()) {
                var row=h.rows().get(step%h.rows().size()); long revision=h.revision();
                var changed=h.control(row, "withdrawn", "user withdrawal", "control", "revoked");
                if (step%2==0) h.rollbackControl(row, changed, revision);
                else if (step%3==0) h.control(changed, "active", "user restore", "control2", "restored");
                h.retain("observedProfiles", row.profile());
            }
        } else { // Clear, reload, capacity turnover.
            if (step%5==0) h.clear();
            if (step%5==1) {
                var rows=h.rows(); h.clear();
                for (var row:rows) h.restoreStored(row);
            }
            live.add(profile(size+step, step));
            if (step%3==0 && !live.isEmpty()) live.remove(0);
        }
    }
    @Test public void evolvingHistoryMatchesFrozenReconciliation() {
        var old=new ReaderLearningHistory(); var next=new ReaderLearningHistory();
        List<ReaderProfileMatcher.Profile> a=new ArrayList<>(), b=new ArrayList<>();
        for (int i=0;i<size;i++) { a.add(profile(i,0)); b.add(profile(i,0)); }
        for (int step=0;step<24;step++) {
            transition(old,a,step); transition(next,b,step);
            original(old,"profiles",a); next.reconcile("profiles",b);
            List<ReaderProfileMatcher.Profile> observedA=new ArrayList<>(), observedB=new ArrayList<>();
            if (mode==3 && !a.isEmpty()) { observedA.add(a.get(0)); observedB.add(b.get(0)); }
            original(old,"observedProfiles",observedA); next.reconcile("observedProfiles",observedB);
            assertEquals("live at step "+step,a,b); assertEquals(observedA,observedB);
            assertEquals("history at step "+step,old.rows(),next.rows());
            assertEquals(old.revision(),next.revision()); assertEquals(old.inactiveCount(),next.inactiveCount());
        }
    }
}
