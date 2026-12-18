package io.github.tinelese.nfccardcontrol.core;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

/** Padding is outside the parsed NCI envelope and cannot distinguish callback observations. */
public class PollingEnvelopeIdentityTest {
    private static byte[] packet() {
        return NativeReaderObservationsTest.packet(7, 500, 2, new byte[]{1, 2});
    }
    private static byte[] padded(byte[] packet, int extra, int value) {
        byte[] copy = Arrays.copyOf(packet, packet.length + extra);
        Arrays.fill(copy, packet.length, copy.length, (byte) value);
        return copy;
    }
    private static void observe(NativeReaderObservations observer, byte[] packet, long contact, long at) {
        observer.polling(packet.length, packet, contact, at, at);
    }
    @Test public void unusedPaddingBytesDoNotHideAnAdjacentDuplicate() {
        var observer = new NativeReaderObservations();
        observe(observer, padded(packet(), 8, 17), 1, 1000);
        observe(observer, padded(packet(), 8, 99), 1, 1001);
        assertEquals(1, observer.snapshot().duplicates());
        assertEquals(2, observer.snapshot().pollingFrames()); assertEquals(0, observer.snapshot().malformed());
    }
    @Test public void bufferCapacityDoesNotChangeTheParsedEnvelopeIdentity() {
        var observer = new NativeReaderObservations();
        observe(observer, packet(), 1, 1000);
        observe(observer, padded(packet(), 128, 32), 1, 1001);
        assertEquals(1, observer.snapshot().duplicates());
    }
    @Test public void aRealPayloadChangeIsStillADifferentObservation() {
        var observer = new NativeReaderObservations();
        byte[] changed = packet(); changed[12]++;
        observe(observer, padded(packet(), 8, 17), 1, 1000);
        observe(observer, padded(changed, 8, 17), 1, 1001);
        assertEquals(0, observer.snapshot().duplicates()); assertEquals(2, observer.snapshot().pollingFrames());
    }
    @Test public void contactAndTimeStillBoundDuplicateDiagnostics() {
        var observer = new NativeReaderObservations();
        observe(observer, packet(), 1, 1000); observe(observer, packet(), 2, 1001);
        observe(observer, packet(), 2, 1052);
        assertEquals(0, observer.snapshot().duplicates());
        observe(observer, padded(packet(), 16, 1), 2, 1102);
        assertEquals(1, observer.snapshot().duplicates());
    }
    @Test public void invalidTailInsideTheEnvelopeCannotBecomeAPartialObservation() {
        var observer = new NativeReaderObservations();
        byte[] invalid = padded(packet(), 1, 0); invalid[2]++;
        observe(observer, invalid, 1, 1000);
        assertEquals(1, observer.snapshot().malformed()); assertEquals(0, observer.snapshot().pollingFrames());
        observe(observer, packet(), 1, 1001); assertEquals(0, observer.snapshot().duplicates());
    }
    @Test public void diagnosticLabelDoesNotCallPollingDuplicatesCardSelections() {
        var observer = new NativeReaderObservations();
        observe(observer, packet(), 1, 1000); observe(observer, packet(), 1, 1001);
        assertEquals(0, observer.snapshot().selections()); assertEquals(1, observer.snapshot().duplicates());
        assertTrue(observer.snapshot().status().contains("相邻重复回调=1"));
    }
}
