package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class HistoryMutationAtomicityTest {
    private static ReaderProfileMatcher.Profile profile(String contact) {
        return new ReaderProfileMatcher.Profile("0102030405",List.of(new ReaderProfileMatcher.Event(103,9,1000,0x52)),
            true,1000,contact,EvidenceIdentity.Origin.MANUAL,false,1000);
    }
    private static ReaderLearningHistory populated(long revision) {
        var h=new ReaderLearningHistory();var p=profile("old");
        h.restoreStored(new ReaderLearningHistory.Row(ReaderLearningHistory.id("profiles",p),"profiles",p,"active","",revision,"",""));
        return h;
    }
    @Test public void invalidWithdrawalDoesNotConsumeRevision() {
        var h=populated(5);var rows=h.rows();
        assertThrows(IllegalArgumentException.class,()->h.withdraw("profiles",profile("old"),"x".repeat(241)));
        assertEquals(rows,h.rows());assertEquals(5,h.revision());
    }
    @Test public void invalidControlDoesNotConsumeRevision() {
        var h=populated(5);var row=h.rows().get(0);
        assertThrows(IllegalArgumentException.class,()->h.control(row,"withdrawn","reason","","revoked"));
        assertEquals(List.of(row),h.rows());assertEquals(5,h.revision());
    }
    @Test public void exhaustedRetainLeavesRevisionAndRowsIntact() {
        var h=populated(Long.MAX_VALUE);var rows=h.rows();
        assertThrows(RuntimeException.class,()->h.retain("profiles",profile("new")));
        assertEquals(rows,h.rows());assertEquals(Long.MAX_VALUE,h.revision());
    }
    @Test public void exhaustedWithdrawalLeavesRevisionAndRowsIntact() {
        var h=populated(Long.MAX_VALUE);var rows=h.rows();
        assertThrows(RuntimeException.class,()->h.withdraw("profiles",profile("old"),"reason"));
        assertEquals(rows,h.rows());assertEquals(Long.MAX_VALUE,h.revision());
    }
    @Test public void exhaustedControlLeavesRevisionAndRowsIntact() {
        var h=populated(Long.MAX_VALUE);var row=h.rows().get(0);
        assertThrows(RuntimeException.class,()->h.control(row,"withdrawn","reason","control","revoked"));
        assertEquals(List.of(row),h.rows());assertEquals(Long.MAX_VALUE,h.revision());
    }
    @Test public void exhaustedClearDoesNotEraseBeforeRejecting() {
        var h=populated(Long.MAX_VALUE);var rows=h.rows();
        assertThrows(RuntimeException.class,h::clear);
        assertEquals(rows,h.rows());assertEquals(Long.MAX_VALUE,h.revision());
    }
}
