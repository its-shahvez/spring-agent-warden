package io.github.itsshahvez.warden.vault;

import io.github.itsshahvez.warden.io.AtomicFiles;
import io.github.itsshahvez.warden.scrub.SecretScrubber;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Full (scrubbed) evidence behind a fix-pack: {@code <repo>/.warden/vault/WARDEN-<hex>.txt}.
 * The fix-pack carries only compressed text plus the ref; {@code warden expand <ref>} prints the file.
 * Content is always run through {@link SecretScrubber} before it touches disk. The directory is
 * gitignored.
 */
public final class EvidenceVault {

    public static final String RELATIVE_DIR = ".warden/vault";
    private static final Pattern REF = Pattern.compile("WARDEN-[0-9a-f]{8,16}");

    private final Path dir;

    public EvidenceVault(Path repoRoot) {
        this.dir = repoRoot.resolve(RELATIVE_DIR);
    }

    public Path dir() {
        return dir;
    }

    public static boolean isValidRef(String ref) {
        return ref != null && REF.matcher(ref).matches();
    }

    /** Scrubs {@code content} and stores it under {@code ref}; returns the file written. */
    public Path write(String ref, String content) {
        Path file = fileFor(ref);
        try {
            AtomicFiles.write(file, SecretScrubber.scrub(content).getBytes(StandardCharsets.UTF_8));
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write vault entry " + file, e);
        }
    }

    /** Stored content, or empty when no such entry exists. Invalid refs are rejected (no path tricks). */
    public Optional<String> read(String ref) {
        Path file = fileFor(ref);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read vault entry " + file, e);
        }
    }

    private Path fileFor(String ref) {
        if (!isValidRef(ref)) {
            throw new IllegalArgumentException("invalid evidence ref '" + ref + "' (expected WARDEN-<hex>)");
        }
        return dir.resolve(ref + ".txt");
    }
}
