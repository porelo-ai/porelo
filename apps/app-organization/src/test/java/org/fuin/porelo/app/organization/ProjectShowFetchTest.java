package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** An abandoned speculative fetch must disclose nothing and leave no worker or directory. */
class ProjectShowFetchTest {
    @TempDir Path directory;

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new IOException("latch was not released");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CalledOff(ex);
        }
    }

    private static ProjectFiles.Fetched copy(
            Path scratch, AtomicReference<List<SigningKey>> judged) {
        return new ProjectFiles.Fetched() {
            public ProjectFiles.Read judge(List<SigningKey> keys) {
                judged.set(keys);
                return new ProjectFiles.Read(ProjectFiles.REFUSED, null, null, "withdrawn key");
            }

            public void close() throws IOException {
                Files.delete(scratch);
            }
        };
    }

    @Test
    void fetchAndCheckOverlapButOnlyTheCompletedChecksKeysJudge() throws Exception {
        final CountDownLatch fetching = new CountDownLatch(1);
        final CountDownLatch checked = new CountDownLatch(1);
        final AtomicReference<List<SigningKey>> judged = new AtomicReference<>();
        final Path scratch = directory.resolve("scratch");
        try (ProjectShowFetch early =
                new ProjectShowFetch(
                        () -> {
                            Files.createDirectory(scratch);
                            fetching.countDown();
                            await(checked);
                            return copy(scratch, judged);
                        })) {
            await(fetching);
            assertThat(judged.get()).as("an unchecked copy is not judged or remembered").isNull();
            checked.countDown();
            assertThat(early.read(List.of()))
                    .as("a copy as old as the check's start refuses nobody: it is fetched again")
                    .isNull();
            assertThat(scratch).doesNotExist();
            assertThat(judged.get())
                    .as("withdrawn keys from the kept state are not reused")
                    .isEmpty();
        } finally {
            checked.countDown();
        }
        assertThat(scratch).doesNotExist();
    }

    @Test
    void aRefusingCheckInterruptsTheFetchAndWaitsForItsCleanup() throws Exception {
        final CountDownLatch fetching = new CountDownLatch(1);
        final CountDownLatch never = new CountDownLatch(1);
        final AtomicBoolean stopped = new AtomicBoolean();
        final Path scratch = directory.resolve("scratch");
        assertThatThrownBy(
                        () -> {
                            try (ProjectShowFetch early =
                                    new ProjectShowFetch(
                                            () -> {
                                                Files.createDirectory(scratch);
                                                fetching.countDown();
                                                try {
                                                    await(never);
                                                    throw new AssertionError(
                                                            "fetch must be stopped");
                                                } finally {
                                                    Files.delete(scratch);
                                                    stopped.set(true);
                                                }
                                            })) {
                                await(fetching);
                                throw new org.fuin.porelo.organization.OrganizationQuestions
                                        .Refused("refused-state", "check refused", null);
                            }
                        })
                .isInstanceOf(org.fuin.porelo.organization.OrganizationQuestions.Refused.class)
                .hasMessage("check refused");
        assertThat(stopped).isTrue();
        assertThat(scratch).doesNotExist();
    }

    @Test
    void aCompletedCopyDiscardedWithoutJudgingIsClosed() throws Exception {
        final AtomicReference<List<SigningKey>> judged = new AtomicReference<>();
        final Path scratch = Files.createDirectory(directory.resolve("scratch"));
        try (ProjectShowFetch early = new ProjectShowFetch(() -> copy(scratch, judged))) {}
        assertThat(judged.get()).isNull();
        assertThat(scratch).doesNotExist();
    }

    @Test
    void anEarlyFetchFailureLeavesTheOrdinaryReadToDecide() throws Exception {
        final Path scratch = directory.resolve("scratch");
        try (ProjectShowFetch early =
                new ProjectShowFetch(
                        () -> {
                            Files.createDirectory(scratch);
                            try {
                                throw new IOException("early network failure");
                            } finally {
                                Files.delete(scratch);
                            }
                        })) {
            assertThat(early.read(List.of())).isNull();
        }
        assertThat(scratch).doesNotExist();
    }

    @Test
    void anExpiredEarlyFetchIsStoppedBeforeTheOrdinaryRead() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final Path scratch = directory.resolve("scratch");
        try (ProjectShowFetch early =
                new ProjectShowFetch(
                        () -> {
                            Files.createDirectory(scratch);
                            started.countDown();
                            try {
                                await(new CountDownLatch(1));
                                throw new AssertionError("expired fetch was left running");
                            } finally {
                                Files.delete(scratch);
                            }
                        },
                        java.time.Duration.ZERO)) {
            await(started);
            assertThat(early.read(List.of())).isNull();
            assertThat(scratch).doesNotExist();
        }
    }

    /** A real child that stays alive until its runner is interrupted. */
    public static final class Waiting {
        public static void main(String[] args) throws InterruptedException {
            System.err.println(ProcessHandle.current().pid());
            new CountDownLatch(1).await();
        }
    }

    @Test
    void abandoningTheCheckEndsTheRunningProcessBeforeReturning() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicLong pid =
                new java.util.concurrent.atomic.AtomicLong();
        final Path scratch = directory.resolve("scratch");
        try (ProjectShowFetch early =
                new ProjectShowFetch(
                        () -> {
                            Files.createDirectory(scratch);
                            try {
                                new org.fuin.porelo.core.process.ProcessCommandRunner()
                                        .run(
                                                org.fuin.porelo.core.process.Command.of(
                                                                Path.of(
                                                                                System.getProperty(
                                                                                        "java.home"),
                                                                                "bin",
                                                                                "java")
                                                                        .toString(),
                                                                "-cp",
                                                                System.getProperty(
                                                                        "java.class.path"),
                                                                Waiting.class.getName())
                                                        .withTimeout(
                                                                java.time.Duration.ofSeconds(15)),
                                                line -> {
                                                    pid.set(Long.parseLong(line));
                                                    started.countDown();
                                                });
                                throw new AssertionError("the child must be interrupted");
                            } finally {
                                Files.delete(scratch);
                            }
                        })) {
            await(started);
            assertThat(ProcessHandle.of(pid.get()).orElseThrow().isAlive()).isTrue();
        }
        assertThat(ProcessHandle.of(pid.get()).map(ProcessHandle::isAlive).orElse(false)).isFalse();
        assertThat(scratch).doesNotExist();
    }

    @Test
    void aStoppedCommandPreservesInterruptionAndClosesItsCopy() throws Exception {
        final Path scratch = Files.createDirectory(directory.resolve("scratch"));
        final AtomicReference<List<SigningKey>> judged = new AtomicReference<>();
        try {
            try (ProjectShowFetch early = new ProjectShowFetch(() -> copy(scratch, judged))) {
                Thread.currentThread().interrupt();
                assertThatThrownBy(() -> early.read(List.of())).isInstanceOf(CalledOff.class);
            }
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(judged.get()).isNull();
        assertThat(scratch).doesNotExist();
    }
}
