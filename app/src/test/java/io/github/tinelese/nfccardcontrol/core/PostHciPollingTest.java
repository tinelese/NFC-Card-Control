package io.github.tinelese.nfccardcontrol.core;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class PostHciPollingTest {
    private ReaderProfileMatcher.Event e(int kind,int cmd,long clock) {
        return new ReaderProfileMatcher.Event(cmd>255?103:101,kind,clock,cmd);
    }
    @Test public void phaseAndTxMetadataDoNotHideMeasuredPostHciPolling() {
        var p=new PostHciPolling(); p.arm(100,1000,true);
        for(int i=0;i<5;i++) assertEquals(i==4,p.observe(List.of(e(17,0,2000+i*210000),
            e(16,0,2001+i*210000),e(24,0,2002+i*210000),e(25,0x26,2003+i*210000)),110+i*210));
    }
    @Test public void batchedReplayOneClockProgressAndNewRequestCannotQualify() {
        var p=new PostHciPolling(); p.arm(100,1000,true);
        assertFalse(p.observe(List.of(e(25,0x26,2000),e(25,0x26,900000)),110));
        assertFalse(p.observe(List.of(e(25,0x26,900000)),1000));
        assertFalse(p.observe(List.of(e(25,0x26,901000)),1200));
        assertFalse(p.observe(List.of(e(25,0x1602c,902000)),1300));
        assertFalse(p.observe(List.of(e(25,0x26,1902000)),2300));
        assertFalse(p.ready(5000));
    }
    @Test public void noPriorRequestRollbackAndRearmCannotBorrowOldPolls() {
        var p=new PostHciPolling(); p.arm(100,1000,false);
        for(int i=0;i<5;i++) assertFalse(p.observe(List.of(e(25,0x26,2000+i*210000)),110+i*210));
        p.arm(2000,1000,true);
        p.observe(List.of(e(25,0x26,2000)),2010);
        p.observe(List.of(e(25,0x26,250000)),2300);
        assertFalse(p.observe(List.of(e(25,0x26,1)),2400));
        assertFalse(p.observe(List.of(e(25,0x26,2000000)),4000));
        p.arm(4100,2000000,true);
        assertFalse(p.observe(List.of(e(25,0x26,3000000)),5200));
    }
    @Test public void denseTwoCardPollingRequiresSixSeparateReceiptsAndBothClocks() {
        for (boolean twoCards : List.of(false,true)) {
            var p = new PostHciPolling(); p.arm(100,1000,true,twoCards);
            for (int i=0; i<6; i++)
                assertFalse(p.observe(List.of(e(25,0x26,2000+i*90_000)),110+i*100));
            assertEquals(twoCards,p.observe(List.of(e(25,0x26,502_000)),620));
        }
    }
}
