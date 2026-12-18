package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Xiaomi ST envelope. Retain metadata and whitelisted request shapes, never UID/key/challenge data. */
public final class NativeLx {
    public record Batch(boolean recognized, boolean malformed, List<ReaderProfileMatcher.Event> events) {}
    /** Only these ST RX values identify a reader technology: 1/3=Type A,
     * 7=Type B and 9=Type F. STLogParser maps every other receive value to
     * unknown technology, including 4 seen immediately after access requests.
     * Keep its raw event/timestamp, but do not treat it as a competing technology.
     * TX and activation metadata never provide a newly received reader identity. */
    public static boolean hasKnownReceivedTechnology(ReaderProfileMatcher.Event event) {
        return (event.kind() == 9 || event.kind() == 25)
            && (event.technology() == 101 || event.technology() == 103
                || event.technology() == 107 || event.technology() == 109);
    }
    /** A well-formed unrelated envelope cannot contribute NFC reader evidence. */
    public static boolean unrelated(int declaredLength, byte[] packet) {
        return packet != null && packet.length == declaredLength && packet.length >= 6 && packet.length <= 4096
            && !recognized(packet);
    }
    private static boolean recognized(byte[] packet) {
        return (packet[3] & 255) == 49 && (packet[4] & 255) == 32 && packet[5] == 0;
    }
    public static Batch parse(int declaredLength, byte[] packet) {
        if (packet == null || packet.length != declaredLength || packet.length < 6 || packet.length > 4096)
            return new Batch(false, true, List.of());
        if (!recognized(packet))
            return new Batch(false, false, List.of());
        List<ReaderProfileMatcher.Event> events = new ArrayList<>();
        for (int offset = 6; offset < packet.length;) {
            if (offset + 2 > packet.length) return new Batch(true, true, List.of());
            int kind = packet[offset] & 255, length = (packet[offset + 1] & 255) + 2, end = offset + length;
            if (end > packet.length) return new Batch(true, true, List.of());
            if (kind == 8 || kind == 9 || kind == 12 || kind == 16 || kind == 17 || kind == 24 || kind == 25) {
                if (length < 6) return new Batch(true, true, List.of());
                // ST kind 12 is fixed Type A layer-3 activation. Its body is not
                // the RX/TX technology field; reading it splits identical
                // activations into arbitrary technologies and false conflicts.
                int technology = kind == 12 ? 1
                    : (kind == 8 || kind == 9 || kind == 25) && length >= 7 ? packet[offset + 2] & 15 : 0;
                long micros = 0; for (int i = end - 4; i < end; i++) micros = (micros << 8) | (packet[i] & 255L);
                // Separate raw ST metadata from Xiaomi's normalized event namespace.
                events.add(new ReaderProfileMatcher.Event(100 + technology, kind, micros,
                    readerCommand(packet, offset, end, kind, technology)));
            }
            offset = end;
        }
        return new Batch(true, false, List.copyOf(events));
    }
    // Xiaomi STLogParser: 8=transmit, 9/25=receive, 12=activation. These are NOT NXP tags.
    // Only the documented receive layout [6:7]=data length, [8:]=data is decoded.
    // A short metadata-only TLV stays opaque; timestamp bytes must never become a command.
    private static int readerCommand(byte[] bytes, int start, int end, int kind, int technology) {
        if (kind != 9 && kind != 25 || start + 8 >= end - 4) return 0;
        int size = (bytes[start + 6] & 255) << 8 | (bytes[start + 7] & 255);
        if (size < 1 || start + 8 + size > end - 4) return 0;
        int command = bytes[start + 8] & 255;
        if (technology == 1 || technology == 3) {
            if (size == 1 && (command == 0x26 || command == 0x52)) return command;
            if (size >= 2 && (command == 0x93 || command == 0x95 || command == 0x97)) {
                int mode = bytes[start + 9] & 255;
                if (mode == 0x20 && size == 2) return command * 256 + mode;
                if (mode == 0x70 && size >= 7) return command * 256 + mode;
            }
            // This is only a two-byte request shape. ST's clear/authentication/CRC
            // status is not established here: this is not authentication success or
            // a sector number. Only a separately labelled, strictly matched template
            // may later use this request shape as reader evidence.
            if (size == 2 && start + 8 + size == end - 4 && (command == 0x60 || command == 0x61))
                return 0x10000 | command << 8 | (bytes[start + 9] & 255);
            if (size == 2 && command == 0xe0) return command;
            if (size == 2 && command == 0x50 && bytes[start + 9] == 0) return command;
        } else if (technology == 7) {
            if (size == 3 && command == 0x05) return (bytes[start + 10] & 8) == 0 ? 0x10005 : 0x10006;
            if (size >= 9 && command == 0x1d) return 0x1001d;
        }
        return 0;
    }
    private NativeLx() {}
}
