package io.github.tinelese.nfccardcontrol.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Transient identity for the same raw HCI envelope; not an acceptance or card-state proof. */
public final class HciFingerprint {
    private static final byte[] DOMAIN = "nfc-hci-v1".getBytes(StandardCharsets.US_ASCII);
    private static final String HEX = "0123456789abcdef";
    private HciFingerprint() {}

    public static boolean valid(String value) {
        if (value == null || value.length() != 64) return false;
        for (int i = 0; i < value.length(); i++) if (HEX.indexOf(value.charAt(i)) < 0) return false;
        return true;
    }

    public static String of(byte[] aid, byte[] payload) {
        if (aid == null || aid.length == 0 || aid.length > 32
                || payload == null || payload.length == 0 || payload.length > 8192) return "";
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(DOMAIN);
            digest.update((byte) aid.length); digest.update(aid);
            digest.update((byte) (payload.length >>> 8)); digest.update((byte) payload.length); digest.update(payload);
            byte[] hashed = digest.digest(); char[] text = new char[hashed.length * 2];
            for (int i = 0; i < hashed.length; i++) {
                int value = hashed[i] & 255; text[i * 2] = HEX.charAt(value >>> 4); text[i * 2 + 1] = HEX.charAt(value & 15);
            }
            return new String(text);
        } catch (NoSuchAlgorithmException unavailable) { return ""; }
    }
}
