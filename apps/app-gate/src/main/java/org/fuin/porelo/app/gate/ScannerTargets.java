package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.core.process.BoundedCommandRunner;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.gate.review.ScannerTarget;

/** Verifies a caller's host-selected root against the pinned commit, outside request threads. */
public final class ScannerTargets {
    private ScannerTargets() {}

    /**
     * Checks the canonical working-tree root and its current head with configuration-free Git. The
     * caller must obtain the root/pin association from its host-owned pin record.
     *
     * @param target The host's target, never a report's provenance.
     * @throws IOException When the root or pinned head cannot be verified.
     */
    public static void verify(ScannerTarget target) throws IOException {
        for (Path path = target.root(); path != null; path = path.getParent()) {
            if (Files.isSymbolicLink(path)) {
                throw new IOException("scanner root is linked");
            }
        }
        if (!Files.isDirectory(target.root())
                || !target.root().toRealPath().equals(target.root())) {
            throw new IOException("scanner root is unavailable");
        }
        try {
            final var runner = new BoundedCommandRunner(Duration.ofSeconds(5));
            final Command base =
                    HelperEnvironment.chosen(
                                    Command.of(
                                            "git",
                                            "-c",
                                            "core.fsmonitor=false",
                                            "-C",
                                            target.root().toString(),
                                            "rev-parse"))
                            .withEnvironment(
                                    java.util.Map.of(
                                            "GIT_CONFIG_GLOBAL",
                                            "/dev/null",
                                            "GIT_CONFIG_NOSYSTEM",
                                            "1"));
            final var head =
                    runner.run(
                            Command.of(append(base.arguments(), "--verify", "HEAD"))
                                    .withChosenEnvironment(base.environment()));
            final var root =
                    runner.run(
                            Command.of(append(base.arguments(), "--show-toplevel"))
                                    .withChosenEnvironment(base.environment()));
            if (!head.successful()
                    || !root.successful()
                    || !target.head().equals(head.standardOutput().strip())
                    || !target.root().toString().equals(root.standardOutput().strip())) {
                throw new IOException("scanner pin changed or is unknown");
            }
        } catch (org.fuin.porelo.core.process.CommandException ex) {
            throw new IOException("scanner pin could not be read");
        }
    }

    private static java.util.List<String> append(java.util.List<String> base, String... arguments) {
        final var all = new java.util.ArrayList<>(base);
        all.addAll(java.util.List.of(arguments));
        return all;
    }
}
