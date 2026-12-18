package io.github.tinelese.nfccardcontrol.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class HeldDelivery0938Test {
    private RfSession claimed() {
        RfSession rf=new RfSession(); assertTrue(rf.begin(1000)); assertTrue(rf.retryEvidence(2000));
        assertTrue(rf.claim(2000)); return rf;
    }
    @Test public void shortGapWaitsButNeverDeliversWhileOff() {
        RfSession rf=claimed(); rf.suspend(2100);
        assertEquals(-1,rf.deliveryWait(2120)); assertEquals(330,rf.heldDeliveryWait(2120,350));
        assertFalse(rf.canDeliver(2120)); rf.resumeContact(2121);
        assertEquals(0,rf.heldDeliveryWait(2121,350)); assertTrue(rf.canDeliver(2121));
        assertFalse(rf.claim(2121)); assertEquals(-1,rf.heldDeliveryWait(3501,350));
    }
    @Test public void originalOffClockExpiresEvenWhenDebounceHasNotRun() {
        RfSession rf=claimed(); rf.suspend(2100);
        assertEquals(1,rf.heldDeliveryWait(2449,350)); assertEquals(-1,rf.heldDeliveryWait(2450,350));
        assertEquals(-1,rf.heldDeliveryWait(2099,350)); assertFalse(rf.canDeliver(2450));
    }
    @Test public void completionAndRevocationCannotBeTurnedIntoAWait() {
        RfSession rf=claimed(); rf.suspend(2100); rf.transaction(); assertEquals(-1,rf.heldDeliveryWait(2110,350));
        rf=claimed(); rf.suspend(2100); rf.releaseUnexecuted(); assertEquals(-1,rf.heldDeliveryWait(2110,350));
        rf=claimed(); rf.suspend(2100); rf.finish(); assertEquals(-1,rf.heldDeliveryWait(2110,350));
    }
}
