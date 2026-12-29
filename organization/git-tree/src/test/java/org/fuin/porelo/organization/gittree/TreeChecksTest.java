package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.OptionalLong;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A waiter must not mistake an older, failed, foreign or damaged check for its own answer. */
class TreeChecksTest {
    @TempDir Path dir;

    private TreeChecks checks() {
        return new TreeChecks(dir, "scope", Clock.systemDefaultZone());
    }

    @Test
    void anAbsentCounterForcesTheReaderToCheckEvenIfAnotherFinishes() throws Exception {
        final TreeChecks checks = checks();
        final OptionalLong before = checks.before();
        final long first = checks.begin();
        checks.done(first, "question", "record");
        assertThat(before).isEmpty();
        assertThat(checks.take(before, "question")).isEmpty();
    }

    @Test
    void twoWaitersBehindARunningCheckTakeOnlyTheNextCheck() throws Exception {
        final TreeChecks checks = checks();
        final long running = checks.begin();
        final OptionalLong one = checks.before();
        final OptionalLong two = checks.before();
        checks.done(running, "question", "old-record");
        assertThat(checks.take(one, "question")).isEmpty();
        final long next = checks.begin();
        checks.done(next, "question", "new-record");
        assertThat(checks.take(one, "question")).contains("new-record");
        assertThat(checks.take(two, "question")).contains("new-record");
    }

    @Test
    void failureOrDeathAfterBeginningRemovesTheEarlierSuccess() throws Exception {
        final TreeChecks checks = checks();
        final long first = checks.begin();
        final OptionalLong before = checks.before();
        checks.done(first, "question", "old");
        checks.begin();
        assertThat(checks.take(before, "question")).isEmpty();
        assertThat(Files.readString(dir.resolve("checks.json"))).doesNotContain("done");
    }

    @Test
    void aDifferentQuestionScopeOrDayCannotTakeTheResult() throws Exception {
        final Clock clock = Clock.systemDefaultZone();
        final TreeChecks checks = new TreeChecks(dir, "scope", clock);
        checks.begin();
        final OptionalLong before = checks.before();
        checks.done(checks.begin(), "question", "record");
        assertThat(checks.take(before, "other-question")).isEmpty();
        assertThat(new TreeChecks(dir, "foreign", clock).before()).isEmpty();
        assertThat(
                        new TreeChecks(
                                        dir,
                                        "scope",
                                        Clock.offset(clock, java.time.Duration.ofDays(1)))
                                .take(before, "question"))
                .isEmpty();
        assertThat(
                        new TreeChecks(
                                        dir,
                                        "scope",
                                        Clock.offset(clock, java.time.Duration.ofDays(-1)))
                                .take(before, "question"))
                .isEmpty();
    }

    @Test
    void malformedLargeOpenAndLinkedCountersForceASeparateCheck() throws Exception {
        final Path file = dir.resolve("checks.json");
        OwnerOnlyPaths.create(file);
        for (String text :
                java.util.List.of(
                        "not json",
                        "{}",
                        "x".repeat(20000),
                        "{\"scope\":\"scope\",\"began\":-1}")) {
            Files.writeString(file, text);
            assertThat(checks().before()).isEmpty();
        }
        Files.delete(file);
        Files.createSymbolicLink(file, dir.resolve("absent"));
        assertThat(checks().before()).isEmpty();
    }

    @Test
    void overflowAndBackwardsNumbersAreNeverTaken() throws Exception {
        final Path file = dir.resolve("checks.json");
        OwnerOnlyPaths.create(file);
        Files.writeString(file, "{\"scope\":\"scope\",\"began\":9223372036854775807}");
        assertThat(checks().begin()).as("no file stops every later read").isEqualTo(1);
        checks().done(1, "question", "record");
        assertThat(checks().take(OptionalLong.of(Long.MAX_VALUE), "question")).isEmpty();
        Files.writeString(file, "{\"scope\":\"scope\",\"began\":1}");
        checks().done(1, "question", "record");
        assertThat(checks().take(OptionalLong.of(3), "question")).isEmpty();
    }

    @Test
    void completedFilesAreClosedAndMatchOnlyTheirOwnGeneration() throws Exception {
        final TreeChecks checks = checks();
        final long began = checks.begin();
        checks.done(began, "question", "record");
        assertThat(OwnerOnlyPaths.holds(dir.resolve("checks.json"))).isTrue();
        assertThatThrownBy(() -> checks.done(began + 1, "question", "record"))
                .isInstanceOf(java.io.IOException.class);
    }

    @Test
    void aCheckCrossingADayBoundaryAndAnOpenCounterCannotBeShared() throws Exception {
        final TreeChecks checks = checks();
        final long number = checks.begin();
        checks.done(
                number, "question", "record", java.time.LocalDate.now().minusDays(1).toString());
        assertThat(Files.readString(dir.resolve("checks.json"))).doesNotContain("done");
        Files.setPosixFilePermissions(
                dir.resolve("checks.json"),
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        assertThat(checks.before()).isEmpty();
    }

    @Test
    void aKilledProcessReleasesTheLockButLeavesNoCompletion() throws Exception {
        final TreeChecks checks = checks();
        checks.done(checks.begin(), "question", "old-record");
        final Process holder =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-Xmx1g",
                                "-cp",
                                System.getProperty("java.class.path"),
                                Holder.class.getName(),
                                dir.toString())
                        .redirectError(dir.resolve("holder.err").toFile())
                        .start();
        try {
            final var signal =
                    java.util.concurrent.CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return holder.inputReader().readLine();
                                } catch (java.io.IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                            });
            assertThat(signal.get(15, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("began");
            final OptionalLong before = checks.before();
            assertThat(before).hasValue(2);
            holder.destroyForcibly();
            assertThat(holder.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            TreeReadLock.holding(
                    dir,
                    () -> {
                        assertThat(checks.take(before, "question")).isEmpty();
                        assertThat(checks.begin()).isEqualTo(3);
                        return Boolean.TRUE;
                    });
        } finally {
            holder.destroyForcibly();
        }
    }

    /** A separate JVM holds the same transaction lock until the test kills it. */
    public static final class Holder {
        public static void main(String[] args) throws Exception {
            final Path state = Path.of(args[0]);
            TreeReadLock.holding(
                    state,
                    () -> {
                        new TreeChecks(state, "scope", Clock.systemDefaultZone()).begin();
                        System.out.println("began");
                        System.out.flush();
                        System.in.read();
                        return Boolean.TRUE;
                    });
        }
    }
}
