package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A pending bundle stays private and cannot bypass the read bound or leave scratch files. */
class PendingBundlingTest {
    @TempDir Path dir;

    @Test
    void thePrivateDirectorySurvivesUntilTheBundleHasBeenRead() throws Exception {
        final AtomicReference<Path> scratch = new AtomicReference<>();
        final var service =
                new PendingBundling(
                        (name, branch, file) -> {
                            scratch.set(file);
                            assertThat(Files.getPosixFilePermissions(file.getParent()))
                                    .as("bundle directory is owner only")
                                    .isEqualTo(PosixFilePermissions.fromString("rwx------"));
                            assertThat(name).as("pending ref").isEqualTo("task");
                            assertThat(branch).as("target branch").isEqualTo("main");
                            Files.writeString(file, "work");
                            return 4;
                        });
        final var result = service.bundle(new PendingBundling.Request("task", "main"));
        assertThat(result.bytes())
                .as("bundle bytes")
                .containsExactly("work".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(scratch.get().getParent()).as("scratch is removed after reading").doesNotExist();
    }

    @Test
    void anOversizedBundleIsRefusedBeforeReadingAndStillCleaned() {
        final AtomicReference<Path> scratch = new AtomicReference<>();
        final var service =
                new PendingBundling(
                        (name, branch, file) -> {
                            scratch.set(file);
                            return org.fuin.porelo.gate.GitGate.BUNDLE_LIMIT + 1;
                        },
                        () -> Files.createTempDirectory(dir, "bundle-"));
        assertThatThrownBy(() -> service.bundle(new PendingBundling.Request("task", "main")))
                .as("a nonexistent oversized file is refused by size before any read")
                .isInstanceOf(PendingBundling.TooLarge.class);
        assertThat(scratch.get().getParent()).as("oversized scratch is removed").doesNotExist();
    }

    @Test
    void writerFailureAlsoRemovesItsPartialBundle() {
        final AtomicReference<Path> scratch = new AtomicReference<>();
        final var service =
                new PendingBundling(
                        (name, branch, file) -> {
                            scratch.set(file);
                            Files.writeString(file, "partial");
                            throw new IOException("failed");
                        },
                        () -> Files.createTempDirectory(dir, "bundle-"));
        assertThatThrownBy(() -> service.bundle(new PendingBundling.Request("task", "main")))
                .as("writer failure remains visible")
                .isInstanceOf(IOException.class);
        assertThat(scratch.get().getParent()).as("partial bundle is removed").doesNotExist();
    }

    @Test
    void scratchAllocationFailureNeverCallsTheWriter() {
        final IOException cause = new IOException("unavailable");
        final var service =
                new PendingBundling(
                        (name, branch, file) -> {
                            throw new AssertionError("write");
                        },
                        () -> {
                            throw cause;
                        });
        assertThatThrownBy(() -> service.bundle(new PendingBundling.Request("task", "main")))
                .as("scratch allocation keeps its distinct failure and cause")
                .isInstanceOf(PendingBundling.NoScratch.class)
                .hasCause(cause)
                .isInstanceOfSatisfying(
                        PendingBundling.NoScratch.class,
                        ex -> assertThat(ex.failure()).as("the failure itself").isSameAs(cause));
    }

    @Test
    void aBundleExactlyAtTheLimitIsAccepted() throws Exception {
        final AtomicReference<Path> scratch = new AtomicReference<>();
        final var service =
                new PendingBundling(
                        (name, branch, file) -> {
                            scratch.set(file);
                            Files.writeString(file, "work");
                            return org.fuin.porelo.gate.GitGate.BUNDLE_LIMIT;
                        },
                        () -> Files.createTempDirectory(dir, "bundle-"));
        final var result = service.bundle(new PendingBundling.Request("task", "main"));
        assertThat(result.size())
                .as("only a size above the limit is refused")
                .isEqualTo(org.fuin.porelo.gate.GitGate.BUNDLE_LIMIT);
        assertThat(result.bytes())
                .as("bundle bytes")
                .containsExactly("work".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(scratch.get().getParent()).as("scratch is removed").doesNotExist();
    }

    @Test
    void aReadFailingAfterAGoodWriteStillRemovesTheScratch() {
        final AtomicReference<Path> scratch = new AtomicReference<>();
        final var service =
                new PendingBundling(
                        (name, branch, file) -> {
                            scratch.set(file);
                            // A directory where the bundle should be: the size is fine, the read
                            // is not.
                            Files.createDirectory(file);
                            return 4;
                        },
                        () -> Files.createTempDirectory(dir, "bundle-"));
        assertThatThrownBy(() -> service.bundle(new PendingBundling.Request("task", "main")))
                .as("the read failure remains visible")
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(PendingBundling.NoScratch.class);
        assertThat(scratch.get().getParent())
                .as("scratch is removed after a failed read")
                .doesNotExist();
    }

    @Test
    void aResultComparesAndPrintsByItsBytesWithoutShowingThem() {
        final var one = new PendingBundling.Result(new byte[] {1, 2, 3}, 3);
        assertThat(one)
                .as("equal bytes and size")
                .isEqualTo(new PendingBundling.Result(new byte[] {1, 2, 3}, 3))
                .hasSameHashCodeAs(new PendingBundling.Result(new byte[] {1, 2, 3}, 3))
                .isNotEqualTo(new PendingBundling.Result(new byte[] {1, 2, 4}, 3))
                .isNotEqualTo(new PendingBundling.Result(new byte[] {1, 2, 3}, 4));
        assertThat(one.toString()).as("only the length").contains("3 bytes").doesNotContain("[1");
    }
}
