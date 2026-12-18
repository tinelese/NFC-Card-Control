package io.github.tinelese.nfccardcontrol.core;

import java.util.Arrays;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic callback envelopes, not evidence that a physical reader emitted them. */
public class NativeReaderObservationsTest {
    private static final byte[] AID = {1, 2, 3, 4, 5};
    public static byte[] packet(int type, long ticks, int gain, byte[] data) {
        byte[] out = new byte[12 + data.length]; out[2] = (byte)(out.length - 3); out[3] = 3;
        out[4] = (byte)type; out[6] = (byte)(5 + data.length);
        for (int i = 0; i < 4; i++) out[7 + i] = (byte)(ticks >> (24 - i * 8));
        out[11] = (byte)gain; System.arraycopy(data, 0, out, 12, data.length); return out;
    }
    @Test public void callbackAvailabilityDoesNotInventAnyObservation() {
        var s = new NativeReaderObservations().snapshot();
        assertEquals(0, s.eeActions()); assertEquals(0, s.selections()); assertEquals(0, s.pollingFrames());
        assertTrue(s.status().contains("尚未收到"));
    }
    @Test public void eeMetadataContainsLengthsAndKnownSetMatchButNoRawAidOrData() {
        var observer = new NativeReaderObservations();
        observer.eeAction(0xc0, 0xf0, AID, new byte[]{(byte)0xf2, 2, (byte)0x90, 0}, 1, 1000, 1000, Set.of("0102030405"));
        var s = observer.snapshot(); assertEquals(1, s.eeActions()); assertEquals(0, s.malformed());
        assertTrue(s.status().contains("访问集匹配=1")); assertTrue(s.status().contains("数据长度=4"));
        assertFalse(s.status().contains("0102030405")); assertFalse(s.status().contains("9000"));
        assertFalse(s.status().contains("成功"));
    }
    @Test public void actualStJniMasksNfceeTriggerAndSelectionValuesToUnsignedBytes() {
        var observer = new NativeReaderObservations();
        observer.eeAction(255, 255, null, null, 1, 1000, 1000, Set.of());
        observer.selected(2, 255, null, 1, 1000, 1000, Set.of());
        observer.selected(4, 255, null, 1, 1000, 1000, Set.of());
        observer.eeAction(0x4c0, 0, null, null, 1, 1000, 1000, Set.of());
        assertEquals(1, observer.snapshot().eeActions()); assertEquals(2, observer.snapshot().selections());
        assertEquals(1, observer.snapshot().malformed());
    }
    @Test public void adjacentSelectedAndEeCallbacksOnlyCountAnOverlapInsideTheSameContact() {
        var observer = new NativeReaderObservations();
        observer.selected(1, -1, AID, 1, 1000, 1001, Set.of());
        observer.eeAction(134, 0, AID, null, 1, 1001, 1001, Set.of());
        assertEquals(1, observer.snapshot().duplicates());
        observer.selected(1, -1, AID, 2, 1002, 1002, Set.of());
        observer.eeAction(134, 0, AID, null, 2, 2000, 2000, Set.of());
        assertEquals(1, observer.snapshot().duplicates()); assertEquals(2, observer.snapshot().eeActions());
        assertEquals(2, observer.snapshot().selections());
    }
    @Test public void oversizedAndFutureInputsAreRejectedWithoutKeepingRawContent() {
        var observer = new NativeReaderObservations();
        observer.eeAction(134, 0, new byte[33], null, 1, 1000, 1000, Set.of());
        observer.eeAction(134, 0, AID, new byte[513], 1, 1000, 1000, Set.of());
        observer.selected(1, -1, AID, 1, 1001, 1000, Set.of());
        observer.selected(4, 256, null, 1, 1000, 1000, Set.of());
        assertEquals(4, observer.snapshot().malformed()); assertEquals(0, observer.snapshot().eeActions());
        assertEquals(0, observer.snapshot().selections());
    }
    @Test public void pollingTicksRemainRelativeMetadataAndUnknownGainIsNotInvented() {
        var observer = new NativeReaderObservations(); byte[] packet = packet(1, 0xffffffffL, 255, new byte[]{0x26});
        observer.polling(packet.length, packet, 1, 1000, 1000);
        assertEquals(1, observer.snapshot().pollingFrames()); assertEquals(0, observer.snapshot().malformed());
        assertTrue(observer.snapshot().status().contains("相对tick=4294967295")); assertTrue(observer.snapshot().status().contains("增益=-1"));
        assertFalse(observer.snapshot().status().contains("26"));
    }
    @Test public void malformedPollingBatchDoesNotPartiallyPublishFrames() {
        var observer = new NativeReaderObservations();
        for (byte[] packet : new byte[][]{packet(6, 1000, 1, new byte[0]), packet(0, 1000, 1, new byte[0]), new byte[4097]})
            observer.polling(packet.length, packet, 1, 1000, 1000);
        byte[] valid = packet(1, 1000, 1, new byte[]{0x26}); valid[6] = 100;
        observer.polling(valid.length, valid, 1, 1000, 1000);
        assertEquals(4, observer.snapshot().malformed()); assertEquals(0, observer.snapshot().pollingFrames());
    }
    @Test public void paddedPollingBufferUsesItsDeclaredEnvelopeAndReplayIsOnlyDiagnostic() {
        var observer = new NativeReaderObservations(); byte[] packet = packet(7, 500, 2, new byte[]{1, 2});
        byte[] padded = Arrays.copyOf(packet, packet.length + 3); padded[packet.length] = 127;
        observer.polling(padded.length, padded, 1, 1000, 1000); observer.polling(padded.length, padded, 1, 1001, 1001);
        observer.polling(padded.length, padded, 2, 1002, 1002);
        assertEquals(3, observer.snapshot().pollingFrames()); assertEquals(1, observer.snapshot().duplicates());
        assertEquals(0, observer.snapshot().malformed());
    }
}
