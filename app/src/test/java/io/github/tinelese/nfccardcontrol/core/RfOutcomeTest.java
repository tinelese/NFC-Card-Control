package io.github.tinelese.nfccardcontrol.core;
import org.junit.Test;
import static org.junit.Assert.*;
public class RfOutcomeTest {
    @org.junit.Test public void exchangeDuringServiceBindingDefersDeliveryAndParsedSuccessCancelsIt() {
        RfSession session = new RfSession(); session.begin(1000); org.junit.Assert.assertTrue(session.claim(1000));
        session.exchange(1020);
        org.junit.Assert.assertEquals(200, session.deliveryWait(1020));
        org.junit.Assert.assertEquals(0, session.deliveryWait(1220));
        session.transaction(); org.junit.Assert.assertEquals(-1, session.deliveryWait(1221));
    }
    @Test public void unknownHciDefersButCannotStarveReaderCandidate() {
        RfSession session=new RfSession();session.begin(1000);session.readerCandidate(1000);
        for(long at=1000;at<1500;at+=50){session.exchange(at);assertFalse(session.claim(at));}
        session.exchange(1500);assertTrue(session.claim(1500));assertTrue(session.canDeliver(1500));
    }
    @Test public void parsedSuccessStillStopsEvenAfterUnknownObservationWindow() {
        RfSession session=new RfSession();session.begin(1000);session.readerCandidate(1000);session.exchange(1000);
        session.transaction();assertFalse(session.claim(1700));
        session.finish();session.begin(2000);assertTrue(session.claim(2100));
    }
    @Test public void extendedRetryExpiresAndOffCannotBeOverriddenByLateHci() {
        RfSession session=new RfSession();session.begin(1000);session.readerCandidate(1000);session.exchange(5900);
        assertFalse(session.claim(6100));session.finish();session.exchange(6200);assertFalse(session.claim(6500));
    }
}
