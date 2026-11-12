package io.github.itsshahvez.warden.compress;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * "Same failure" key for de-duplicating test failures (e.g. one broken ApplicationContext failing
 * twenty tests), and the evidence-vault reference derived from it: {@code WARDEN-<8 hex>}.
 */
public final class FailureFingerprint {

    public static final String REF_PREFIX = "WARDEN-";

    private static final Pattern LINE_NO = Pattern.compile(":\\d+\\)");
    private static final Pattern HEX_ID = Pattern.compile("@[0-9a-fA-F]{4,}");
    private static final Pattern NUMBER = Pattern.compile("\\d+");

    private FailureFingerprint() {
    }

    /** Key from the root cause line and the top app frame; numbers, hash codes and line numbers ignored. */
    public static String key(String rootCause, String topAppFrame) {
        String cause = NUMBER.matcher(HEX_ID.matcher(nullToEmpty(rootCause)).replaceAll("@#")).replaceAll("#");
        String frame = LINE_NO.matcher(nullToEmpty(topAppFrame)).replaceAll(")");
        return cause + "\n" + frame;
    }

    /** Vault ref for arbitrary content identity: {@code WARDEN-} + first 8 hex chars of SHA-256. */
    public static String ref(String identity) {
        return REF_PREFIX + sha256Hex(identity).substring(0, 8);
    }

    static String sha256Hex(String s) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
