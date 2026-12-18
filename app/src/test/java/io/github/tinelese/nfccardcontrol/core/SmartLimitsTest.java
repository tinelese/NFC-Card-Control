package io.github.tinelese.nfccardcontrol.core;
import org.junit.Test;
import static org.junit.Assert.*;
public class SmartLimitsTest {
    @Test public void fieldAllowsAtMostOneSelectionAndRejectsTransaction() {
        RfSession rf = new RfSession();
        rf.begin(1000); assertTrue(rf.claim(1150)); assertFalse(rf.claim(1160));
        rf.begin(1200); assertFalse(rf.claim(1250));
        rf.begin(1500); assertFalse(rf.claim(1600));
        rf.finish(); rf.begin(2000); rf.transaction(); assertFalse(rf.claim(2150));
        rf.finish(); rf.begin(3000); assertTrue(rf.claim(3150));
    }
    @Test public void expiredOrEndedFieldNeverSwitches() {
        RfSession rf = new RfSession();
        rf.begin(1000); assertFalse(rf.claim(999)); assertFalse(rf.claim(1601));
        rf.finish(); assertFalse(rf.claim(1500));
    }
    @Test public void queuedNativeDeliveryIsRejectedAfterTransactionOffOrDeadline() {
        RfSession rf = new RfSession();
        rf.begin(1000); assertTrue(rf.claim(1150)); assertTrue(rf.canDeliver(1200));
        rf.transaction(); assertFalse(rf.canDeliver(1201));
        rf.finish(); rf.begin(2000); rf.claim(2150); rf.finish(); assertFalse(rf.canDeliver(2200));
        rf.begin(3000); rf.claim(3150); assertFalse(rf.canDeliver(3601));
    }
    @Test public void duplicateFieldOnAfterTenSecondsDoesNotStartNewSession() {
        RfSession rf = new RfSession(); rf.begin(1000); rf.transaction();
        assertFalse(rf.begin(12000)); assertFalse(rf.claim(12001));
        rf.finish(); assertTrue(rf.begin(13000)); assertTrue(rf.claim(13001));
    }

}
