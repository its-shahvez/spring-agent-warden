package io.github.itsshahvez.warden.loop;

import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.TreeSet;

/**
 * Identity of "the same problem" across Stop attempts: hash of the sorted, de-duplicated
 * {@code ruleId|symbol} pairs of the BLOCK findings. Line numbers and messages are excluded, so
 * shuffling code around without fixing anything keeps the fingerprint.
 */
public final class Fingerprint {

    private Fingerprint() {
    }

    public static String of(Collection<Finding> findings) {
        TreeSet<String> keys = new TreeSet<>();
        for (Finding f : findings) {
            if (f.severity() == Severity.BLOCK) {
                keys.add(f.ruleId() + "|" + f.symbol());
            }
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(String.join("\n", keys).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
