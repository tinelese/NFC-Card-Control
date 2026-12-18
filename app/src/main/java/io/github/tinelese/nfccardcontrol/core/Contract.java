package io.github.tinelese.nfccardcontrol.core;

public final class Contract {
    public static final String APP = "io.github.tinelese.nfccardcontrol";
    public static final String WALLET = "com.miui.tsmclient";
    public static final String NFC = "com.android.nfc";
    // Modern LSPosed distinguishes injection scope from the Android system Context package.
    public static final String SYSTEM_SCOPE = "system";
    public static final String SYSTEM_CONTEXT_PACKAGE = "android";
    public static java.util.List<String> requiredScopes() { return java.util.List.of(WALLET, SYSTEM_SCOPE, NFC); }
    public static boolean hasRequiredScopes(java.util.Collection<String> granted) { return granted.containsAll(requiredScopes()); }
    public static boolean isSystemTarget(int uid, String processName) {
        return uid == 1000 && ("system".equals(processName) || "system_server".equals(processName));
    }
    public static final String AUTHORITY = WALLET + ".provider.public";
    public static final String RPC = APP + ".CONTROL_V1";
    public static final String WALLET_VERSION = "26.10.09.4.f";
    public static final long WALLET_CODE = 4230;
    public static final int PROTOCOL = 1;
    public static final String EXPECTED_WALLET = "expectedWalletGeneration";
    public static final String EXPECTED_ARCHIVE = "expectedLearningGeneration";
    private Contract() {}

    public static boolean authorized(int caller, int owner) {
        return owner >= 10000 && caller == owner;
    }
    public static boolean compatible(String name, long code) {
        return WALLET_VERSION.equals(name) && code == WALLET_CODE;
    }
    public static String normalizeAid(String aid) {
        if (aid == null || aid.isEmpty() || aid.length() > 64 || (aid.length() & 1) != 0)
            throw new IllegalArgumentException("无效的卡片 AID");
        for (int i = 0; i < aid.length(); i++) {
            char c = aid.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'A' && c <= 'F' || c >= 'a' && c <= 'f'))
                throw new IllegalArgumentException("无效的卡片 AID");
        }
        return aid.toUpperCase(java.util.Locale.ROOT);
    }
    public static String hex(byte[] value) {
        if (value.length == 0) return "";
        char[] text = new char[value.length * 2];
        String digits = "0123456789ABCDEF";
        for (int i = 0; i < value.length; i++) {
            text[i * 2] = digits.charAt((value[i] >>> 4) & 15);
            text[i * 2 + 1] = digits.charAt(value[i] & 15);
        }
        return new String(text);
    }
}
