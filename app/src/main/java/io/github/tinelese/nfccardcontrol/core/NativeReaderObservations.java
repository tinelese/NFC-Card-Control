package io.github.tinelese.nfccardcontrol.core;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Set;

/** Diagnostic counters only. Nothing from this class is a reader fingerprint, label or decision. */
public final class NativeReaderObservations {
    public static final int MAX_AID = 32, MAX_DATA = 512, MAX_POLLING_PACKET = 4096, MAX_POLLING_FRAMES = 32;
    public record Snapshot(long eeActions, long selections, long pollingFrames, long malformed, long duplicates, String status) {}
    private long actions, selections, frames, malformed, duplicates, lastAt = -1;
    private String last = "尚未收到额外回调";
    // One ephemeral digest detects adjacent duplicate selection notifications. It is
    // never exposed, serialized, or used by any matching/learning component.
    private byte[] lastSelectionDigest;
    private long selectionContact = -1, selectionAt = -1;
    private int selectionEntry;
    private byte[] lastPollingDigest;
    private long pollingContact = -1, pollingAt = -1;

    public void malformed() { malformed++; }
    public void eeAction(int nfcee, int trigger, byte[] aid, byte[] data, long contact, long at, long now, Set<String> eligible) {
        if (!clock(at, now) || nfcee < 0 || nfcee > 255 || trigger < 0 || trigger > 255
                || length(aid) > MAX_AID || length(data) > MAX_DATA) { malformed++; return; }
        actions++;
        if (trigger == 0) selection(aid, contact, at, 1);
        String meaning=switch(trigger) {
            case 0 -> "SELECT"; case 1 -> "RF协议变化"; case 2 -> "RF技术变化";
            case 16 -> "应用发起"; default -> "厂商/未知";
        };
        latest(at, "EEAction 触发=" + trigger + "（" + meaning + "，非门控结果） · AID长度=" + length(aid) + " · 数据长度=" + length(data)
            + " · 访问集匹配=" + known(aid, eligible));
    }
    public void selected(int type, int value, byte[] aid, long contact, long at, long now, Set<String> eligible) {
        if (!clock(at, now) || length(aid) > MAX_AID || type != 1 && type != 2 && type != 4
                || type == 1 && value != -1 || type != 1 && (value < 0 || value > 255 || length(aid) != 0)) { malformed++; return; }
        selections++;
        if (type == 1) selection(aid, contact, at, 2);
        latest(at, type == 1 ? "SE AID选择 · AID长度=" + length(aid) + " · 访问集匹配=" + known(aid, eligible)
            : "SE " + (type == 2 ? "技术" : "协议") + "选择 · 类型值=" + value);
    }
    /** Xiaomi's notifyPollingLoopFrame buffer, not the ST LX TLV layout. Controller
     * ticks stay relative metadata and never become RF/contact elapsed time.
     */
    public void polling(int declaredLength, byte[] packet, long contact, long at, long now) {
        if (!clock(at, now) || packet == null || declaredLength != packet.length || packet.length < 4
                || packet.length > MAX_POLLING_PACKET || (packet[3] & 255) != 3
                || (packet[2] & 255) + 3 > packet.length) { malformed++; return; }
        // The OEM callback caps a padded native buffer at the NCI length byte.
        int limit = (packet[2] & 255) + 3;
        int count = 0, type = -1, payloadLength = 0, gain = -1; long ticks = 0;
        for (int offset = 4; offset < limit;) {
            if (offset + 3 > limit || ++count > MAX_POLLING_FRAMES) { malformed++; return; }
            type = packet[offset] & 255; int length = packet[offset + 2] & 255, end = offset + 3 + length;
            if (length < 5 || end > limit || type != 0 && type != 1 && type != 2 && type != 3 && type != 7
                    || type == 0 && length < 6) { malformed++; return; }
            ticks = 0; for (int i = offset + 3; i < offset + 7; i++) ticks = ticks << 8 | (packet[i] & 255L);
            gain = packet[offset + 7] & 255; if (gain == 255) gain = -1;
            payloadLength = length - 5;
            if (type == 0) type = packet[offset + 8] == 0 ? 88 : 79;
            offset = end;
        }
        if (count == 0) { malformed++; return; }
        // Parsing ignores native-buffer padding; duplicate identity must use that
        // same envelope. Padding contents/capacity are not another controller event.
        byte[] digest = digest(packet, limit);
        if (digest != null && contact > 0 && contact == pollingContact && at >= pollingAt && at - pollingAt <= 50
                && Arrays.equals(digest, lastPollingDigest)) duplicates++;
        if (at >= pollingAt || contact != pollingContact) { lastPollingDigest = digest; pollingContact = contact; pollingAt = at; }
        frames += count;
        latest(at, "Polling 帧数=" + count + " · 类型=" + type + " · 数据长度=" + payloadLength + " · 增益=" + gain + " · 相对tick=" + ticks);
    }
    private void selection(byte[] aid, long contact, long at, int entry) {
        if (length(aid) == 0 || contact <= 0) return;
        byte[] digest = digest(aid); if (digest == null) return;
        if (contact == selectionContact && at >= selectionAt && at - selectionAt <= 50 && entry != selectionEntry
                && Arrays.equals(digest, lastSelectionDigest)) duplicates++;
        if (at < selectionAt && contact == selectionContact) return;
        lastSelectionDigest = digest; selectionContact = contact; selectionAt = at; selectionEntry = entry;
    }
    private static byte[] digest(byte[] data) {
        return digest(data, data.length);
    }
    private static byte[] digest(byte[] data, int length) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(data, 0, length);
            return digest.digest();
        }
        catch (NoSuchAlgorithmException unavailable) { return null; }
    }
    private static int known(byte[] aid, Set<String> eligible) {
        if (length(aid) == 0 || eligible == null) return 0;
        StringBuilder value = new StringBuilder(aid.length * 2);
        for (byte b : aid) value.append("0123456789ABCDEF".charAt((b & 255) >> 4)).append("0123456789ABCDEF".charAt(b & 15));
        return eligible.contains(value.toString()) ? 1 : 0;
    }
    private static int length(byte[] value) { return value == null ? 0 : value.length; }
    private static boolean clock(long at, long now) { return at >= 0 && at <= now; }
    private void latest(long at, String text) { if (at >= lastAt) { lastAt = at; last = text; } }
    public Snapshot snapshot() {
        return new Snapshot(actions, selections, frames, malformed, duplicates,
            last + "；仅回调观察，未用于选卡或学习；相邻重复回调=" + duplicates);
    }
}
