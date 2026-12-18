package io.github.tinelese.nfccardcontrol.core;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class ProbeSafetyTest {
    @Test public void unauthorizedAppsAndRootCannotUseTheBridge() {
        assertTrue(Contract.authorized(10429, 10429));
        assertFalse(Contract.authorized(10430, 10429));
        assertFalse(Contract.authorized(0, 10429));
        assertFalse(Contract.authorized(1000, 10429));
        assertFalse(Contract.authorized(-1, -1));
        assertFalse(Contract.authorized(1010429, 10429));
    }
    @Test public void adapterIsPinnedToBothVersionNameAndCode() {
        assertTrue(Contract.compatible("26.10.09.4.f", 4230));
        assertFalse(Contract.compatible("26.10.10.4.f", 4230));
        assertFalse(Contract.compatible("26.10.09.4.f", 4231));
        assertFalse(Contract.compatible(null, 4230));
    }
    @Test public void invalidAndAmbiguousAidInputsAreRejected() {
        assertEquals("A000000001", Contract.normalizeAid("a000000001"));
        for (String bad : new String[]{null, "", "A", "../", " A000", "A000;id", "0".repeat(66)}) {
            assertThrows(IllegalArgumentException.class, () -> Contract.normalizeAid(bad));
        }
    }
    @Test public void appLifecycleByteCannotProveContactlessActivation() {
        assertEquals(ContactlessState.UNKNOWN, ContactlessState.decode(new byte[]{7}));
        assertEquals(ContactlessState.DEACTIVATED, ContactlessState.decode(new byte[]{7, 0}));
        assertEquals(ContactlessState.ACTIVATED, ContactlessState.decode(new byte[]{7, 1}));
        assertEquals(ContactlessState.NON_ACTIVATABLE, ContactlessState.decode(new byte[]{7, (byte) 0x80}));
    }
    @Test public void malformedAndReservedChipStatesStayUnknown() {
        for (byte[] input : new byte[][]{null, {}, {7, (byte) 0x81}, {7, 3}, {7, 1, 0}})
            assertEquals(ContactlessState.UNKNOWN, ContactlessState.decode(input));
    }
    @Test public void uiChangeAndOldNativeSuccessDoNotCountAsNewSuccess() {
        assertFalse(confirmed("A0", "A0", "A0", "ENABLE_PAY", 0, 10, 10));
        assertFalse(confirmed("A0", "A0", "B0", "ENABLE_PAY", 0, 11, 10));
        assertFalse(confirmed("A0", "B0", "A0", "ENABLE_PAY", 0, 11, 10));
        assertFalse(confirmed("A0", "A0", "A0", "DISABLE_PAY", 0, 11, 10));
        assertFalse(confirmed("A0", "A0", "A0", "ENABLE_PAY", -2, 11, 10));
        assertTrue(confirmed("A0", "A0", "A0", "ENABLE_PAY", 0, 11, 10));
    }
    @Test public void reloadRefusalKeepsTheOldGenerationUsable() {
        ReloadGate gate = new ReloadGate();
        assertTrue(gate.enter());
        assertFalse(gate.retire());
        assertTrue(gate.enter());
        gate.leave(); gate.leave();
        assertTrue(gate.enter()); gate.leave();
        assertTrue(gate.retire());
        assertFalse(gate.enter());
    }
    @Test public void queuedUiWorkBlocksReloadEvenAfterBinderRequestEnds() {
        ReloadGate gate = new ReloadGate();
        gate.enter(); // binder
        gate.enter(); // posted UI call
        gate.leave(); // timed out binder
        assertFalse(gate.retire());
        gate.leave(); // UI call has actually completed or was removed before running
        assertTrue(gate.retire());
    }
    @Test public void concurrentRequestCannotBeRetiredMidCall() throws Exception {
        ReloadGate gate = new ReloadGate();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            gate.enter(); entered.countDown();
            try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { gate.leave(); }
        });
        t.start();
        try { assertTrue(entered.await(2, TimeUnit.SECONDS)); assertFalse(gate.retire()); }
        finally { release.countDown(); t.join(2000); }
        assertFalse(t.isAlive()); assertTrue(gate.retire()); assertFalse(gate.enter());
    }
    private static boolean confirmed(String a, String b, String c, String op, int r, long seq, long base) {
        return SelectionEvidence.nativeConfirmed(a, b, c, op, r, seq, base);
    }
}
