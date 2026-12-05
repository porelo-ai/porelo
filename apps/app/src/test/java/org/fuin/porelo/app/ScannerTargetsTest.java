package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.fuin.porelo.app.gate.ScannerTargets;
import org.fuin.porelo.gate.review.Scanner;
import org.fuin.porelo.gate.review.ScannerTarget;
import org.junit.jupiter.api.Test;

class ScannerTargetsTest {
    @Test
    void anUnknownRootOrLinkedRootCannotClaimAPin() throws Exception {
        Files.createDirectories(Path.of("target"));
        final Path root =
                Files.createTempDirectory(Path.of("target"), "scanner-root-").toAbsolutePath();
        final var target =
                new ScannerTarget(
                        new Scanner("scanner"),
                        UUID.randomUUID().toString(),
                        "urn:porelo:repository:project:repository",
                        "a".repeat(40),
                        root);
        assertThatThrownBy(() -> ScannerTargets.verify(target))
                .isInstanceOf(java.io.IOException.class);
        final Path linked = root.resolveSibling(root.getFileName() + "-linked");
        Files.createSymbolicLink(linked, root);
        assertThatThrownBy(
                        () ->
                                ScannerTargets.verify(
                                        new ScannerTarget(
                                                target.scanner(),
                                                target.id(),
                                                target.repository(),
                                                target.head(),
                                                linked)))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("linked");
    }
}
