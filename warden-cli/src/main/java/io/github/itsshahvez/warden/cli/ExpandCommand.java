package io.github.itsshahvez.warden.cli;

import io.github.itsshahvez.warden.git.GitClient;
import io.github.itsshahvez.warden.git.GitException;
import io.github.itsshahvez.warden.scrub.SecretScrubber;
import io.github.itsshahvez.warden.vault.EvidenceVault;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code warden expand <ref>}: prints the full scrubbed evidence behind a fix-pack ref. */
@Command(name = "expand", description = "Print the full (scrubbed) evidence for a fix-pack ref, e.g. WARDEN-1a2b3c4d.")
final class ExpandCommand implements Callable<Integer> {

    @ParentCommand
    WardenCli parent;

    @Parameters(index = "0", paramLabel = "<ref>", description = "Evidence ref from a fix-pack (WARDEN-<hex>).")
    String ref;

    @Option(names = "--dir", paramLabel = "<dir>", description = "Repository directory (default: current directory).")
    Path dir;

    @Override
    public Integer call() {
        if (!EvidenceVault.isValidRef(ref)) {
            parent.err.println("warden expand: invalid ref '" + ref + "' (expected WARDEN-<hex>)");
            parent.err.flush();
            return WardenCli.EXIT_ERROR;
        }
        Path start = dir != null ? dir : Path.of(System.getProperty("user.dir"));
        Path root;
        try {
            root = GitClient.open(start).root();
        } catch (GitException e) {
            root = start;
        }
        try {
            Optional<String> content = new EvidenceVault(root).read(ref);
            if (content.isEmpty()) {
                parent.err.println("warden expand: no evidence for " + ref + " in " + root.resolve(EvidenceVault.RELATIVE_DIR));
                parent.err.flush();
                return WardenCli.EXIT_ERROR;
            }
            parent.out.print(SecretScrubber.scrub(content.get()));
            parent.out.flush();
            return 0;
        } catch (RuntimeException e) {
            parent.err.println("warden expand: " + e.getMessage());
            parent.err.flush();
            return WardenCli.EXIT_ERROR;
        }
    }
}
