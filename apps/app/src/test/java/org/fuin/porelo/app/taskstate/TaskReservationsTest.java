package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.project.ProjectDeletion;
import org.fuin.porelo.app.project.Prune;
import org.fuin.porelo.app.project.VaultClearing;
import org.fuin.porelo.app.task.LaunchExisting;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.PrintingNotices;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Protects another start's policy, mailbox and durable recovery records from replacement. */
class TaskReservationsTest {
    @TempDir Path dir;
    private final FakeCommandRunner runner = new StoppingCommandRunner();

    private PoreloContext context() {
        return new PoreloContext(
                        runner,
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
    }

    // Harm: a stop that comes late ends the next start of the name, or a start that handed over.
    @Test
    void aStopReachesOnlyTheStartThatHoldsTheNameNowAndHasNotSettled() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        final TaskReservations.ServedStart first;
        try (var lease = reservations.start("web", "x", "porelo-web-x")) {
            assertThat(reservations.callOffStart("porelo-web-x"))
                    .as("the start's own clean-up stops it too")
                    .isEmpty();
            assertThat(lease.settle()).as("nobody called it off").isFalse();
            first = calledOffElsewhere(reservations, "porelo-web-x").orElseThrow();
            assertThat(first.calledOff()).as("it was handing its task over").isFalse();
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        }
        assertThat(first.awaitEnd(java.time.Duration.ZERO)).isTrue();
        assertThat(calledOffElsewhere(reservations, "porelo-web-x")).isEmpty();

        try (var next = reservations.start("web", "x", "porelo-web-x");
                var other = reservations.start("api", "x", "porelo-api-x")) {
            first.callOff();
            assertThat(next.calledOff()).isFalse();
            assertThat(Thread.currentThread().isInterrupted()).isFalse();

            calledOffElsewhere(reservations, "porelo-web-x");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(next.settle()).isTrue();
            assertThat(Thread.currentThread().isInterrupted()).as("ended with it").isFalse();
            assertThat(other.calledOff()).as("another project's task of the name").isFalse();
        } finally {
            Thread.interrupted();
        }
    }

    // Harm: a stop is told to choose another task name while a terminal starts the task.
    @Test
    void aStopOfATaskThatAnotherProcessStartsSaysThatItIsStillBeingStarted() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        // As a claim of another process: live, and none of the starts this one serves.
        try (var lease =
                reservations.reserve("web", "x", "porelo-web-x", UUID.randomUUID().toString())) {
            assertThat(calledOffElsewhere(reservations, "porelo-web-x")).isEmpty();
            assertThatThrownBy(
                            () ->
                                    elsewhere(
                                            () ->
                                                    reservations.mutate(
                                                            "porelo-web-x", () -> Boolean.TRUE)))
                    .hasRootCauseInstanceOf(TaskReservations.ContainerNameTaken.class)
                    .hasRootCauseMessage(
                            "task porelo-web-x is still being started; try again once its start"
                                    + " has ended");
        }
    }

    // Harm: Stop says that the task is stopped while its container runs on.
    @Test
    void aStopOfAStartThatCouldNotLetGoOfTheNameSaysThatTheTaskMayStillRun() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        final CountDownLatch held = new CountDownLatch(1);
        final var start =
                new java.util.concurrent.FutureTask<Void>(
                        () -> {
                            final var lease = reservations.start("web", "x", "porelo-web-x");
                            held.countDown();
                            assertThatThrownBy(() -> new CountDownLatch(1).await())
                                    .isInstanceOf(InterruptedException.class);
                            lease.settle();
                            final Path claim = reservations.claim("porelo-web-x");
                            return reservations.locked(
                                    () -> {
                                        final byte[] live = Files.readAllBytes(claim);
                                        Files.writeString(claim, "{");
                                        assertThatThrownBy(lease::close)
                                                .isInstanceOf(Exception.class);
                                        Files.write(claim, live);
                                        return null;
                                    });
                        });
        Thread.ofPlatform().start(start);
        assertThat(held.await(60, TimeUnit.SECONDS)).isTrue();
        final List<TaskControl.Stopped> told = new java.util.ArrayList<>();

        final TaskControl.Stopped stopped =
                new TaskControl(context()).stopStarting("porelo-web-x", told::add);

        start.get(60, TimeUnit.SECONDS);
        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STILL_RUNNING);
        assertThat(stopped.detail()).contains("may still run", "could not let go of it");
        assertThat(told).isEmpty();
    }

    // Harm: a later start's task is stopped, since the first one's release was written but failed.
    @Test
    void aStopLeavesALaterStartAloneThoughTheFirstOnesReleaseEndedInAFault() throws Exception {
        leavesTheLaterStartAlone(
                (reservations, lease, claim) -> {
                    final String live = Files.readString(claim);
                    Files.writeString(claim, "{");
                    assertThatThrownBy(lease::close).isInstanceOf(Exception.class);
                    Files.writeString(
                            claim,
                            live.replaceAll("\"pid\": ?\"[0-9]+\"", "\"pid\":\"0\"")
                                    .replaceAll("\"started\": ?\"[^\"]*\"", "\"started\":\"\""));
                    reservations.start("web", "x", "porelo-web-x").close();
                });
    }

    // Harm: the same, on a file system that gives the later claim the first one's file and time.
    @Test
    void aStopLeavesALaterStartAloneThoughItsClaimsFileIsTheFirstOnes() throws Exception {
        leavesTheLaterStartAlone(
                (reservations, lease, claim) -> {
                    lease.close();
                    final var at = Files.getLastModifiedTime(claim);
                    final Path first = Files.createLink(dir.resolve("first"), claim);
                    reservations.start("web", "x", "porelo-web-x").close();
                    Files.write(first, Files.readAllBytes(claim));
                    Files.move(first, claim, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                    Files.setLastModifiedTime(claim, at);
                });
    }

    /** What lets go of the first start's name and has a later one take it, under the name lock. */
    @FunctionalInterface
    private interface Replacing {
        void replace(TaskReservations reservations, TaskReservations.Lease first, Path claim)
                throws Exception;
    }

    private void leavesTheLaterStartAlone(final Replacing replacing) throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        final CountDownLatch held = new CountDownLatch(1);
        final var start =
                new java.util.concurrent.FutureTask<Void>(
                        () -> {
                            final var lease = reservations.start("web", "x", "porelo-web-x");
                            held.countDown();
                            assertThatThrownBy(() -> new CountDownLatch(1).await())
                                    .isInstanceOf(InterruptedException.class);
                            lease.settle();
                            return reservations.locked(
                                    () -> {
                                        try {
                                            replacing.replace(
                                                    reservations,
                                                    lease,
                                                    reservations.claim("porelo-web-x"));
                                        } catch (final RuntimeException | java.io.IOException ex) {
                                            throw ex;
                                        } catch (final Exception ex) {
                                            throw new IllegalStateException(ex);
                                        }
                                        return null;
                                    });
                        });
        Thread.ofPlatform().start(start);
        assertThat(held.await(60, TimeUnit.SECONDS)).isTrue();
        final List<TaskControl.Stopped> told = new java.util.ArrayList<>();

        final TaskControl.Stopped stopped =
                new TaskControl(context()).stopStarting("porelo-web-x", told::add);

        start.get(60, TimeUnit.SECONDS);
        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(told).as("nothing was done to what the later start made").isEmpty();
    }

    private static java.util.Optional<TaskReservations.ServedStart> calledOffElsewhere(
            final TaskReservations reservations, final String container) throws Exception {
        return elsewhere(() -> reservations.callOffStart(container));
    }

    /** Does it on a thread of its own, uninterrupted by what it does to this one. */
    private static <T> T elsewhere(final java.util.concurrent.Callable<T> work) throws Exception {
        final var task = new java.util.concurrent.FutureTask<>(work);
        Thread.ofPlatform().start(task);
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return task.get(60, TimeUnit.SECONDS);
                } catch (final InterruptedException ex) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void aLockedVaultRefusesTheClaimInTheWordsEveryStartUses() throws Exception {
        // The start's refusal says "the vault is locked", as every other locked-vault answer does.
        final PoreloContext context = context();
        context.vault().write(java.util.Map.of(), "fixture passphrase".toCharArray());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new TaskReservations(context).start("web", "x", "porelo-web-x"))
                .hasMessageStartingWith("the vault is locked; run 'porelo vault unlock'");
    }

    /** Harm: the person is sent to a command that cannot open a host's vault. */
    @Test
    void aShutHostVaultNamesTheCommandThatOpensIt() throws Exception {
        final PoreloContext context = context();
        context.vault().write(java.util.Map.of(), new byte[32]);
        for (final boolean reserve : new boolean[] {false, true}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> {
                                if (reserve)
                                    new TaskReservations(context)
                                            .reserve("web", "x", "porelo-web-x", "first")
                                            .close();
                                else
                                    new TaskReservations(context).start("web", "x", "porelo-web-x");
                            })
                    .hasMessage(
                            "the vault is locked; run 'porelo host unlock <host>' and start again");
        }
    }

    @Test
    void aReservationWithoutAContainerRefusesBeforeCredentialPreflight() throws Exception {
        final PoreloContext context = context();
        try (var claim =
                new TaskReservations(context).reserve("web", "x", "porelo-w_x", "first")) {}
        final Path project =
                Files.writeString(
                        dir.resolve("project.yml"),
                        "project: {name: web-app, short: w, security_class: guarded}\nimage: {from: 'ubuntu:24.04'}\n");
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("x")
                                .projectFile(project)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .mode(org.fuin.porelo.wire.TaskMode.AGENT)
                                .minutes(1)
                                .repository("web-app")
                                .build());
        final var sink = new java.io.PrintWriter(java.io.Writer.nullWriter());
        final LaunchExisting refused = launch.startExisting(new PrintingNotices(sink, sink), false);
        assertThat(refused).isNotNull();
        assertThat(refused.code()).isEqualTo(64);
        assertThat(launch.containerNameTaken().ownerProject).isEqualTo("web");
        assertThat(context.paths().tasks().containerState("porelo-w_x")).doesNotExist();
    }

    @Test
    void removalCanFinishWhenOnlyItsCreatedClaimSurvived() throws Exception {
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        try (var claim = new TaskReservations(context).reserve("web", "x", container, "first")) {
            record(context, container, id);
            claim.created(id);
        }
        runner.answering("ps", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        runner.runOrFail(org.fuin.porelo.core.process.Command.of("podman", "rm", id));
        new TaskState(context).forget(container);
        try (var files = Files.walk(context.paths().tasks().containerState(container))) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList())
                Files.delete(file);
        }
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new java.io.PrintWriter(java.io.Writer.nullWriter()));
        cli.setErr(new java.io.PrintWriter(java.io.Writer.nullWriter()));
        assertThat(cli.execute("task", "remove", container, "--no-input")).isZero();
        assertThat(new VaultClearing(context).clear(false, true).refused()).isFalse();
    }

    @Test
    void removingAfterIdRecordingDoesNotRequireAnotherStartFirst() throws Exception {
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        try (var claim = new TaskReservations(context).reserve("web", "x", container, "first")) {
            record(context, container, id);
        }
        runner.answering("ps", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        runner.answering("{{.Names}}", container + "\n");
        assertThat(new TaskControl(context).remove(container, false, true).removed()).isTrue();
        assertThat(context.paths().tasks().containerState(container)).doesNotExist();
        assertThat(context.paths().tasks().taskRecord(container)).doesNotExist();
    }

    @Test
    void removingAReviewersTaskDeletesTheRepositoryItsGateServed() throws Exception {
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        try (var claim = new TaskReservations(context).reserve("web", "x", container, "first")) {
            record(context, container, id);
        }
        final Path served = context.paths().tasks().pinnedRepository(container);
        Files.createDirectories(served.resolve("objects"));
        Files.createDirectories(served.resolveSibling(served.getFileName() + ".old"));
        runner.answering("ps", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        runner.answering("{{.Names}}", container + "\n");
        assertThat(new TaskControl(context).remove(container, false, true).removed())
                .as("the task removed")
                .isTrue();
        try (var left = Files.list(served.getParent())) {
            assertThat(left).as("what is left of the served repository").isEmpty();
        }
    }

    @Test
    void aServedRepositoryLeftByAnUnknownTaskKeepsItsName() throws Exception {
        final PoreloContext context = context();
        Files.createDirectories(context.paths().tasks().pinnedRepository("porelo-web-x"));
        assertThatThrownBy(
                        () ->
                                new TaskReservations(context)
                                        .reserve("web", "x", "porelo-web-x", "first"))
                .as("a start over another task's served repository")
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
    }

    @Test
    void aRemovalWhoseMailboxStaysStillRetiresTheNameAndSaysSo() throws Exception {
        // The daemon wrote into the mailbox while it was deleted: the delete failed, the claim
        // stayed created with its container gone, and its project could no longer be removed.
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("web", "x", container, "first")) {
            record(context, container, id);
        }
        runner.answering("ps", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        final Path stuck = undeletable(context, container);
        try {
            assertThatThrownBy(() -> new TaskControl(context).remove(container, false, true))
                    .as("the mailbox that stayed is still said")
                    .hasMessageContaining("could not delete its mailbox");
            assertThat(reservations.locked(() -> reservations.projectBusy("web")))
                    .as("the removed task's name is no unfinished start of its project")
                    .isNull();
            assertThat(reservations.protectedNames()).doesNotContain(container);
        } finally {
            Files.setPosixFilePermissions(
                    stuck, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void aRemovalOfAnUnmadeStartWhoseMailboxStaysStillRetiresTheNameAndSaysSo() throws Exception {
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("web", "x", container, "first")) {}
        final Path stuck = undeletable(context, container);
        try {
            final var cli = PoreloCli.commandLine(context);
            final java.io.StringWriter said = new java.io.StringWriter();
            cli.setOut(new java.io.PrintWriter(java.io.Writer.nullWriter()));
            cli.setErr(new java.io.PrintWriter(said, true));
            assertThat(cli.execute("task", "remove", container, "--no-input", "--force"))
                    .as("a removal that left a directory is no success: %s", said)
                    .isEqualTo(70);
            assertThat(reservations.locked(() -> reservations.projectBusy("web")))
                    .as("the removed start's name is no unfinished start of its project")
                    .isNull();
            assertThat(reservations.protectedNames()).doesNotContain(container);
            assertThat(said.toString())
                    .as("it says what stayed")
                    .contains("could not delete its mailbox: " + container);
        } finally {
            Files.setPosixFilePermissions(
                    stuck, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void aRemovalWhoseGuideCannotBeWalkedStillRetiresTheNameAndSaysSo() throws Exception {
        // A walk that meets an unreadable directory throws unchecked: caught as an IOException
        // only, it skipped the retire, the claim stayed created, and the project was busy.
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("web", "x", container, "first")) {
            record(context, container, id);
        }
        runner.answering("ps", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        final Path stuck = unwalkable(context.paths().tasks().guide(container));
        try {
            assertThatThrownBy(() -> new TaskControl(context).remove(container, false, true))
                    .as("what stayed is still said")
                    .hasRootCauseInstanceOf(java.nio.file.AccessDeniedException.class);
            assertThat(reservations.locked(() -> reservations.projectBusy("web")))
                    .as("the removed task's name is no unfinished start of its project")
                    .isNull();
            assertThat(reservations.protectedNames()).doesNotContain(container);
        } finally {
            Files.setPosixFilePermissions(
                    stuck, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    /**
     * Makes a directory whose walk throws {@link java.io.UncheckedIOException}: a directory in it
     * that cannot be read. Root reads it all the same.
     */
    private static Path unwalkable(Path directory) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")),
                "root reads an unreadable directory, so the walk cannot be made to fail");
        final Path closed = Files.createDirectories(directory.resolve("closed"));
        Files.setPosixFilePermissions(
                closed, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        return closed;
    }

    @Test
    void anUnfinishedStartsRefusalNamesTheRemovalThatTakesIt() throws Exception {
        // On a VM a start refused at the gate left its claim, and project clear said
        // "retry it or remove that task first" without naming what 'task remove' takes.
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("web", "x", container, "first")) {}
        assertThat(reservations.locked(() -> reservations.projectBusy("web")))
                .as("the refusal names the removal by the name it takes")
                .contains("porelo task remove " + container);
    }

    @Test
    void anUnfinishedStartIsRemovedByTheTasksOwnName() throws Exception {
        // 'porelo task remove cnt --yes --force' found nothing: only the container's name was
        // taken for a start that never made its container.
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("web", "x", container, "first")) {}
        final var cli = PoreloCli.commandLine(context);
        final java.io.StringWriter said = new java.io.StringWriter();
        cli.setOut(new java.io.PrintWriter(said, true));
        cli.setErr(new java.io.PrintWriter(said, true));
        assertThat(cli.execute("task", "remove", "x", "--no-input", "--force"))
                .as("the task's own name takes its unfinished start: %s", said)
                .isZero();
        assertThat(said.toString()).contains("removed   " + container);
        assertThat(reservations.locked(() -> reservations.projectBusy("web")))
                .as("its project can be cleared")
                .isNull();
        assertThat(reservations.protectedNames()).doesNotContain(container);
    }

    @Test
    void unfinishedStartsOfOneNameInSeveralProjectsAreNamedNotGuessed() throws Exception {
        final PoreloContext context = context().recognizingTasks();
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("web", "x", "porelo-web-x", "first")) {}
        try (var claim = reservations.reserve("api", "x", "porelo-api-x", "first")) {}
        final var cli = PoreloCli.commandLine(context);
        final java.io.StringWriter said = new java.io.StringWriter();
        cli.setOut(new java.io.PrintWriter(said, true));
        cli.setErr(new java.io.PrintWriter(said, true));
        assertThat(cli.execute("task", "remove", "x", "--no-input", "--force"))
                .as("which one is not guessed: %s", said)
                .isEqualTo(TaskTarget.SEVERAL);
        assertThat(said.toString()).contains("porelo-web-x").contains("porelo-api-x");
        assertThat(reservations.protectedNames()).contains("porelo-web-x", "porelo-api-x");
    }

    /**
     * Makes a mailbox whose delete fails: one of its directories holds a file and is read-only. Not
     * its record, which the removal copies under a lock it takes inside it. Root deletes it all the
     * same.
     */
    private static Path undeletable(PoreloContext context, String container) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")),
                "root deletes from a read-only directory, so the delete cannot be made to fail");
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        Files.writeString(mailbox.accepted().resolve("entry"), "kept");
        Files.setPosixFilePermissions(
                mailbox.accepted(),
                java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        return mailbox.accepted();
    }

    @Test
    void aRemovedTasksRecordedMailIsArchivedAndItsNameIsFree() throws Exception {
        // On the upgrade VM a removed task's record outlived it and its next start was refused.
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        try (var claim = new TaskReservations(context).reserve("web", "x", container, "first")) {
            record(context, container, id);
        }
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        new MessageRecord(mailbox).append(MessageRecord.TAKEN, "m-1.json", "m-1", "signed");
        final String recorded = Files.readString(mailbox.record().resolve(MessageRecord.FILE));
        runner.answering("ps", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        runner.answering("{{.Names}}", container + "\n");

        assertThat(new TaskControl(context).remove(container, false, true).removed()).isTrue();

        assertThat(mailbox.root()).as("the mailbox went with the task").doesNotExist();
        final List<Path> archived;
        try (var found = Files.list(context.paths().messaging().archive())) {
            archived = found.toList();
        }
        assertThat(archived)
                .as("one archive of the removed task's record")
                .singleElement()
                .satisfies(
                        kept -> {
                            assertThat(kept.getFileName().toString()).startsWith(container + "-");
                            assertThat(kept.resolve(MessageRecord.FILE)).hasContent(recorded);
                        });
        runner.answering("ps", "");
        runner.answering("{{.Names}}", "");
        try (var again = new TaskReservations(context).reserve("web", "x", container, "second")) {
            assertThat(again).as("the name is free for the next start").isNotNull();
        }
    }

    @Test
    void aRecordThatCannotBeCopiedLeavesTheTaskRemovableAgain() throws Exception {
        // The copy failed after the task's records were forgotten: the mailbox and the name stayed,
        // and a second 'task remove' answered that it was no task.
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        try (var claim = new TaskReservations(context).reserve("web", "x", container, "first")) {
            record(context, container, id);
        }
        final Mailbox mailbox = recorded(context, container);
        final Path unreadable = mailbox.record().resolve("zz-unreadable");
        Files.writeString(unreadable, "kept\n");
        Files.setPosixFilePermissions(
                unreadable, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        runner.answering("ps", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        runner.answering("{{.Names}}", container + "\n");

        assertThatThrownBy(() -> new TaskControl(context).remove(container, false, true))
                .as("the words name the copy")
                .hasMessageContaining("Could not copy the mail record of " + container);

        assertThat(mailbox.record()).as("the mailbox is kept").isDirectory();
        assertThat(archived(context)).as("no half of a copy is left").isEmpty();
        assertThat(context.paths().tasks().taskRecord(container))
                .as("nothing of the task was forgotten")
                .isDirectory();

        Files.setPosixFilePermissions(
                unreadable, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        assertThat(new TaskControl(context).remove(container, false, true).removed())
                .as("removing it again tries the copy once more")
                .isTrue();
        assertThat(mailbox.root()).doesNotExist();
        assertThat(archived(context))
                .singleElement()
                .satisfies(kept -> assertThat(kept.resolve("zz-unreadable")).hasContent("kept\n"));
        runner.answering("ps", "");
        runner.answering("{{.Names}}", "");
        try (var again = new TaskReservations(context).reserve("web", "x", container, "second")) {
            assertThat(again).as("the name is free for the next start").isNotNull();
        }
    }

    @Test
    void anUnfinishedStartsRecordThatCannotBeCopiedLeavesItRemovableAgain() throws Exception {
        // A start that made no container yet: its records were forgotten before the copy failed,
        // and a second removal no longer found it unfinished.
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        try (var claim = new TaskReservations(context).reserve("web", "x", container, "first")) {}
        final Mailbox mailbox = recorded(context, container);
        final Path unreadable = mailbox.record().resolve("zz-unreadable");
        Files.writeString(unreadable, "kept\n");
        Files.setPosixFilePermissions(
                unreadable, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        runner.answering("ps", "");
        runner.answering("{{.Names}}", "");

        assertThatThrownBy(() -> new TaskControl(context).remove(container, false, true))
                .hasMessageContaining("Could not copy the mail record of " + container);
        assertThat(mailbox.record()).as("the mailbox is kept").isDirectory();
        assertThat(archived(context)).as("no half of a copy is left").isEmpty();

        Files.setPosixFilePermissions(
                unreadable, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        assertThat(new TaskControl(context).remove(container, false, true).removed())
                .as("still unfinished, and removed this time")
                .isTrue();
        assertThat(mailbox.root()).doesNotExist();
        assertThat(archived(context)).hasSize(1);
        try (var again = new TaskReservations(context).reserve("web", "x", container, "second")) {
            assertThat(again).as("the name is free for the next start").isNotNull();
        }
    }

    @Test
    void theArchiveIsTheAccountsAloneFromItsMaking() throws Exception {
        // Made with the umask's modes and closed afterwards, other accounts could list which tasks
        // were removed, and read in the moment between.
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        try (var claim = new TaskReservations(context).reserve("web", "x", container, "first")) {
            record(context, container, id);
        }
        final Mailbox mailbox = recorded(context, container);
        final Path answers = Files.createDirectories(mailbox.record().resolve("answers"));
        Files.writeString(answers.resolve("a-1.json"), "{}");
        Files.setPosixFilePermissions(
                answers.resolve("a-1.json"),
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        runner.answering("ps", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        runner.answering("{{.Names}}", container + "\n");

        assertThat(new TaskControl(context).remove(container, false, true).removed()).isTrue();

        final Path archive = context.paths().messaging().archive();
        final Path kept = archived(context).getFirst();
        assertThat(kept.resolve("answers/a-1.json")).as("its answers kept too").hasContent("{}");
        for (final Path directory : List.of(archive, kept, kept.resolve("answers"))) {
            assertThat(modes(directory)).as(directory.toString()).isEqualTo("rwx------");
        }
        for (final Path file :
                List.of(kept.resolve(MessageRecord.FILE), kept.resolve("answers/a-1.json"))) {
            assertThat(modes(file)).as(file.toString()).isEqualTo("rw-------");
        }
    }

    private static Mailbox recorded(PoreloContext context, String container) throws Exception {
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        new MessageRecord(mailbox).append(MessageRecord.TAKEN, "m-1.json", "m-1", "signed");
        return mailbox;
    }

    private static List<Path> archived(PoreloContext context) throws Exception {
        final Path archive = context.paths().messaging().archive();
        if (!Files.isDirectory(archive)) {
            return List.of();
        }
        try (var found = Files.list(archive)) {
            return found.toList();
        }
    }

    private static String modes(Path path) throws Exception {
        return java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(path, java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void resumeCannotBypassContradictoryLegacyOwnership() throws Exception {
        final PoreloContext context = context().recognizingTasks();
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        record(context, container, id);
        runner.answering(
                "--no-trunc", container + "\tExited (0)\t\t\tother\tguarded\tr\t\t" + id + "\n");
        assertThatThrownBy(() -> new TaskControl(context).resume(container))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman start") || line.contains("shield watch"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void cliRemovalCancelsAnAttemptWithNoContainer(boolean partialState) throws Exception {
        final PoreloContext context = context().recognizingTasks();
        try (var claim =
                new TaskReservations(context).reserve("web", "x", "porelo-web-x", "first")) {}
        final Path state = context.paths().tasks().containerState("porelo-web-x");
        if (partialState) {
            Files.createDirectories(state);
            Files.writeString(state.resolve("sentinel"), "the failed start's state");
        }
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new java.io.PrintWriter(java.io.Writer.nullWriter()));
        cli.setErr(new java.io.PrintWriter(java.io.Writer.nullWriter()));
        assertThat(cli.execute("task", "remove", "porelo-web-x", "--no-input")).isZero();
        assertThat(state).doesNotExist();
        assertThat(new VaultClearing(context).clear(false, true).refused()).isFalse();
    }

    @Test
    void recoveryAfterIdRecordingCompletesTheAttemptBeforeAdministrativeClearing()
            throws Exception {
        final PoreloContext context = context();
        final TaskReservations reservations = new TaskReservations(context);
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        try (var first = reservations.reserve("web", "x", container, "first")) {
            record(context, container, id);
        }
        runner.answering(
                "--no-trunc", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        runner.answering("{{.Names}}", container + "\n");
        try (var retry = reservations.resume(container).orElseThrow()) {}
        assertThat(new ProjectDeletion(context).delete("web", true, false).outcome())
                .isNotEqualTo(ProjectDeletion.Outcome.FAILED);
    }

    @Test
    void removalCannotDeleteAnActiveStartsState() throws Exception {
        final PoreloContext context = context();
        try (var claim =
                new TaskReservations(context).reserve("web", "x", "porelo-web-x", "first")) {
            final Path sentinel =
                    context.paths().tasks().containerState("porelo-web-x").resolve("sentinel");
            Files.createDirectories(sentinel.getParent());
            Files.writeString(sentinel, "kept");
            try (var pool = Executors.newSingleThreadExecutor()) {
                pool.submit(
                                () -> {
                                    assertThatThrownBy(
                                                    () ->
                                                            new TaskControl(context)
                                                                    .remove(
                                                                            "porelo-web-x",
                                                                            false,
                                                                            true))
                                            .isInstanceOf(
                                                    TaskReservations.ContainerNameTaken.class);
                                })
                        .get(5, TimeUnit.SECONDS);
            }
            assertThat(sentinel).exists();
        }
    }

    @Test
    void retiringReleasesTheAttemptButKeepsHistoricalOwnership() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        try (var claim = reservations.reserve("web", "x", "porelo-web-x", "first")) {}
        reservations.retire("porelo-web-x");
        assertThat(reservations.protectedNames()).doesNotContain("porelo-web-x");
        assertThatThrownBy(() -> reservations.start("other", "x", "porelo-web-x"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        try (var next = reservations.start("web", "x", "porelo-web-x")) {
            assertThat(next.attempt()).isNotEqualTo("first");
        }
    }

    @Test
    void aFreshClaimWithdrawnLeavesTheNameFreeForItsOwnTask() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        try (var claim = reservations.start("web", "x", "porelo-web-x")) {
            assertThat(claim.withdraw()).as("nothing was made under it").isTrue();
        }
        assertThat(reservations.locked(() -> reservations.projectBusy("web"))).isNull();
        assertThat(reservations.protectedNames()).doesNotContain("porelo-web-x");
        try (var next = reservations.start("web", "x", "porelo-web-x")) {
            assertThat(next.attempt()).isNotBlank();
        }
    }

    // Harm: two starts at once both find the branch free, and their tasks move it against each
    // other.
    @Test
    void aBranchIsClaimedOnceAndFreedAsTheNameIs() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        try (var first = reservations.start("web", "x", "porelo-web-x");
                var second = reservations.start("web", "y", "porelo-web-y");
                var elsewhere = reservations.start("api", "z", "porelo-api-z")) {
            assertThat(first.claimBranch("shop", "porelo/old", "https://forge.example/uc/shop.git"))
                    .isEmpty();
            assertThat(first.claimBranch("shop", "porelo/old", "https://forge.example/uc/shop.git"))
                    .as("its own again")
                    .isEmpty();
            assertThat(
                            second.claimBranch(
                                    "shop", "porelo/old", "https://forge.example/uc/shop.git"))
                    .contains("porelo-web-x");
            assertThat(
                            second.claimBranch(
                                    "docs", "porelo/old", "https://forge.example/uc/docs.git"))
                    .as("the same name in another repository")
                    .isEmpty();
            assertThat(
                            elsewhere.claimBranch(
                                    "shop", "porelo/old", "https://forge.example/uc/shop.git"))
                    .as("in another project")
                    .isEmpty();

            assertThat(first.withdraw()).isTrue();
            assertThat(
                            second.claimBranch(
                                    "shop", "porelo/old", "https://forge.example/uc/shop.git"))
                    .as("freed with the name")
                    .isEmpty();
        }
        try (var again = reservations.start("web", "x", "porelo-web-x")) {
            assertThat(again.claimBranch("shop", "porelo/old", "https://forge.example/uc/shop.git"))
                    .as("a start that ended without its container keeps it, as it keeps its name")
                    .contains("porelo-web-y");
            reservations.retire("porelo-web-y");
            assertThat(again.claimBranch("shop", "porelo/old", "https://forge.example/uc/shop.git"))
                    .isEmpty();
        }
    }

    // Harm: a guarded and an online task of two entries both push onto one branch of one forge.
    @Test
    void aBranchIsClaimedOnceAtItsAddressWhateverTheRepositoryIsCalled() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        try (var byAddress = reservations.start("default", "x", "porelo-default-x");
                var online = reservations.start("default", "y", "porelo-default-y");
                var checkout = reservations.start("default", "z", "porelo-default-z")) {
            assertThat(byAddress.claimBranch("shop", "fix", "https://forge.example/uc/shop.git"))
                    .isEmpty();
            assertThat(online.claimBranch("shop-2", "fix", "git@forge.example:uc/shop.git"))
                    .as("the same repository by its other address")
                    .contains("porelo-default-x");
            assertThat(checkout.claimBranch("shop-3", "fix", "/home/you/shop"))
                    .as("the same name, brought back into a checkout")
                    .isEmpty();
        }
    }

    // Harm: the claim that cannot be read is the one that holds the branch.
    @Test
    void aClaimThatDoesNotReadRefusesTheBranch() throws Exception {
        final PoreloContext context = context();
        final TaskReservations reservations = new TaskReservations(context);
        try (var other = reservations.start("web", "x", "porelo-web-x")) {}
        Files.writeString(context.paths().tasks().identity("porelo-web-x"), "{}");

        try (var claim = reservations.start("web", "y", "porelo-web-y")) {
            assertThatThrownBy(
                            () ->
                                    claim.claimBranch(
                                            "shop",
                                            "porelo/old",
                                            "https://forge.example/uc/shop.git"))
                    .isInstanceOfSatisfying(
                            TaskReservations.ContainerNameTaken.class,
                            taken -> assertThat(taken.container).isEqualTo("porelo-web-x"));
        }
    }

    @Test
    void aRecoveredAttemptIsNeverWithdrawnByTheStartThatTookItBack() throws Exception {
        // An earlier start that died may have made state and secrets its claim still protects.
        final TaskReservations reservations = new TaskReservations(context());
        try (var claim = reservations.reserve("web", "x", "porelo-web-x", "first")) {}
        try (var again = reservations.start("web", "x", "porelo-web-x")) {
            assertThat(again.attempt()).isEqualTo("first");
            assertThat(again.withdraw()).isFalse();
        }
        assertThat(reservations.locked(() -> reservations.projectBusy("web")))
                .contains("porelo task remove porelo-web-x");
    }

    @Test
    void reservingARetiredNameDeletesItsLeftoverMailbox() throws Exception {
        final PoreloContext context = context();
        final String container =
                org.fuin.porelo.core.project.ContainerName.encoded("web", "x", 1000);
        final TaskReservations reservations = new TaskReservations(context);
        try (final var original = reservations.reserve("web", "x", container, "first")) {}
        reservations.retire(container);
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        Files.writeString(mailbox.inboxCur().resolve("old-message.json"), "{}");
        Files.writeString(mailbox.rejected().resolve("old-original.json"), "{}");

        try (final var next = reservations.start("web", "x", container)) {
            assertThat(mailbox.root())
                    .as("a new reservation takes none of the removed task's mailbox")
                    .doesNotExist();
            assertThat(next.attempt())
                    .as("the new task holds an attempt of its own")
                    .isNotEqualTo("first");
        }
    }

    @Test
    void reservingARetiredNameDeletesTheRepositoryItsLastReviewerServed() throws Exception {
        final PoreloContext context = context();
        final String container =
                org.fuin.porelo.core.project.ContainerName.encoded("web", "x", 1000);
        final TaskReservations reservations = new TaskReservations(context);
        try (final var original = reservations.reserve("web", "x", container, "first")) {}
        reservations.retire(container);
        final Path served = context.paths().tasks().pinnedRepository(container);
        Files.createDirectories(served.resolve("objects"));

        try (final var next = reservations.start("web", "x", container)) {
            assertThat(served)
                    .as("a new reservation serves none of the removed reviewer's repository")
                    .doesNotExist();
        }
    }

    @Test
    void aRetiredServedRepositoryThatCannotBeDeletedRefusesTheStartWithRecoveryGuidance()
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")),
                "root deletes from a directory without write permission");
        final PoreloContext context = context();
        final String container =
                org.fuin.porelo.core.project.ContainerName.encoded("web", "x", 1000);
        final TaskReservations reservations = new TaskReservations(context);
        try (final var original = reservations.reserve("web", "x", container, "first")) {}
        reservations.retire(container);
        final Path served = context.paths().tasks().pinnedRepository(container);
        Files.createDirectories(served.resolve("objects"));
        final Path stuck = served.getParent();
        Files.setPosixFilePermissions(
                stuck, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        final Path project =
                Files.writeString(
                        dir.resolve("project.yml"),
                        "project: {name: web, security_class: guarded}\nimage: {from: 'ubuntu:24.04'}\n");
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("web", project);
        final var cli = PoreloCli.commandLine(context);
        final java.io.StringWriter said = new java.io.StringWriter();
        cli.setOut(new java.io.PrintWriter(java.io.Writer.nullWriter()));
        cli.setErr(new java.io.PrintWriter(said, true));
        try {
            assertThatThrownBy(() -> reservations.start("web", "x", container))
                    .as("the reservation reports a failed cleanup of the served repository")
                    .isInstanceOf(java.io.IOException.class)
                    .hasMessageContaining("leftover served repository")
                    .hasMessageContaining("start again")
                    .hasMessageNotContaining(served.toString());
            assertThat(
                            cli.execute(
                                    "task",
                                    "start",
                                    "x",
                                    "-p",
                                    "web",
                                    "--repository",
                                    "web",
                                    "--attach",
                                    "shell",
                                    "--no-input"))
                    .as("a leftover served repository refuses before a new task is made: %s", said)
                    .isEqualTo(70);
            assertThat(said.toString())
                    .as("the refusal names the kind without exposing its path")
                    .contains("leftover served repository")
                    .doesNotContain(served.toString());
            assertThat(reservations.removed(container))
                    .as("a failed cleanup leaves the name retired")
                    .isTrue();
        } finally {
            Files.setPosixFilePermissions(
                    stuck, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void aRetiredMailboxThatCannotBeDeletedRefusesTheStartWithRecoveryGuidance() throws Exception {
        final PoreloContext context = context();
        final String container =
                org.fuin.porelo.core.project.ContainerName.encoded("web", "x", 1000);
        final TaskReservations reservations = new TaskReservations(context);
        try (final var original = reservations.reserve("web", "x", container, "first")) {}
        reservations.retire(container);
        final Path stuck = undeletable(context, container);
        final Path project =
                Files.writeString(
                        dir.resolve("project.yml"),
                        "project: {name: web, security_class: guarded}\nimage: {from: 'ubuntu:24.04'}\n");
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("web", project);
        final var cli = PoreloCli.commandLine(context);
        final java.io.StringWriter said = new java.io.StringWriter();
        cli.setOut(new java.io.PrintWriter(java.io.Writer.nullWriter()));
        cli.setErr(new java.io.PrintWriter(said, true));
        try {
            assertThatThrownBy(() -> reservations.start("web", "x", container))
                    .as("the reservation reports a failed mailbox cleanup")
                    .isInstanceOf(java.io.IOException.class)
                    .hasMessageContaining("mailbox")
                    .hasMessageContaining("porelo prune")
                    .hasMessageNotContaining(
                            context.paths().messaging().mailbox(container).toString());
            assertThat(
                            cli.execute(
                                    "task",
                                    "start",
                                    "x",
                                    "-p",
                                    "web",
                                    "--repository",
                                    "web",
                                    "--attach",
                                    "shell",
                                    "--no-input"))
                    .as("a leftover mailbox must refuse before a new task is made: %s", said)
                    .isEqualTo(70);
            assertThat(said.toString())
                    .as("the refusal names the kind and recovery command without exposing paths")
                    .contains("mailbox", "porelo prune")
                    .doesNotContain(context.paths().messaging().mailbox(container).toString())
                    .doesNotContain(stuck.toString());
            assertThat(reservations.removed(container))
                    .as("a failed cleanup leaves the name retired for prune or another start")
                    .isTrue();
            assertThat(runner.lines())
                    .as("a refusal must not build or create a container")
                    .noneMatch(
                            line ->
                                    line.contains("podman create")
                                            || line.contains("podman build"));
        } finally {
            Files.setPosixFilePermissions(
                    stuck, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        try (final var next = reservations.start("web", "x", container)) {
            assertThat(context.paths().messaging().mailbox(container))
                    .as("repairing the leftover lets a later reservation clean it and proceed")
                    .doesNotExist();
        }
    }

    @Test
    void anotherOwnerCannotDeleteARetiredTasksLeftoverMailbox() throws Exception {
        final PoreloContext context = context();
        final String container =
                org.fuin.porelo.core.project.ContainerName.contract("web", "app-x");
        final TaskReservations reservations = new TaskReservations(context);
        try (final var original = reservations.reserve("web", "app-x", container, "first")) {}
        reservations.retire(container);
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        final Path message = Files.writeString(mailbox.inboxCur().resolve("message.json"), "{}");

        assertThatThrownBy(() -> reservations.start("web-app", "x", container))
                .as("historical ownership must be checked before cleanup")
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        assertThat(message).as("another owner's conversation is left alone").hasContent("{}");
    }

    @Test
    void aRetryCannotFollowAReplacedMailboxLink() throws Exception {
        final PoreloContext context = context();
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("web", "x", "porelo-web-x", "first")) {}
        final Path foreign = Files.createDirectories(dir.resolve("foreign-mail"));
        Files.createDirectories(context.paths().messaging().mailboxes());
        Files.createSymbolicLink(context.paths().messaging().mailbox("porelo-web-x"), foreign);
        assertThatThrownBy(() -> reservations.reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        try (var files = Files.list(foreign)) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void transportOnlyOwnershipReservesTheName() throws Exception {
        final PoreloContext context = context();
        final Path addresses =
                context.paths().xdg().state().resolve("transport/room/addresses/web/plan-1.json");
        Files.createDirectories(addresses.getParent());
        Files.writeString(addresses, "{\"porelo-web-x\":\"remote-person\"}");
        assertThatThrownBy(
                        () ->
                                new TaskReservations(context)
                                        .reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOfSatisfying(
                        TaskReservations.ContainerNameTaken.class,
                        taken -> assertThat(taken.blocking).as("a record Porelo knows").isNull())
                .hasMessage(
                        "container porelo-web-x is occupied or unrecognized; choose another task"
                                + " name");
        try (var other =
                new TaskReservations(context).reserve("web", "y", "porelo-web-y", "first")) {
            assertThat(other.attempt()).as("only the name it names is refused").isEqualTo("first");
        }
        assertThat(context.paths().tasks().containerState("porelo-web-x")).doesNotExist();
    }

    @Test
    void anOlderLayoutTransportRecordIsNamedInTheRefusal() throws Exception {
        final PoreloContext context = context();
        final Path old =
                context.paths().xdg().state().resolve("transport/scheme/addresses/web.json");
        Files.createDirectories(old.getParent());
        Files.writeString(old, "{\"porelo-web-y\":\"remote-person\"}");

        assertThatThrownBy(
                        () ->
                                new TaskReservations(context)
                                        .reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOfSatisfying(
                        TaskReservations.ContainerNameTaken.class,
                        taken -> {
                            assertThat(taken.blocking).isEqualTo(old);
                            assertThat(taken.ownerProject).isNull();
                        })
                .hasMessage(
                        "container porelo-web-x is held by "
                                + old
                                + ", which Porelo does not recognize; 'porelo doctor' says how to"
                                + " clear it");
        assertThat(old).hasContent("{\"porelo-web-y\":\"remote-person\"}");
        assertThat(context.paths().tasks().containerState("porelo-web-x")).doesNotExist();
    }

    @Test
    void aTaskStatePathNoTaskOwnsIsNamedInTheRefusal() throws Exception {
        final PoreloContext context = context();
        final Path mailbox = context.paths().messaging().mailbox("porelo-web-x");
        Files.createDirectories(mailbox);

        assertThatThrownBy(
                        () ->
                                new TaskReservations(context)
                                        .reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOfSatisfying(
                        TaskReservations.ContainerNameTaken.class,
                        taken -> assertThat(taken.blocking).isEqualTo(mailbox))
                .hasMessage(
                        "container porelo-web-x is held by "
                                + mailbox
                                + ", which no task of this account owns; remove it or choose"
                                + " another task name");
    }

    @Test
    void aTransportDirectoryThatCannotBeReadIsNamedInTheRefusal() throws Exception {
        final PoreloContext context = context();
        final Path project =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/scheme/addresses/web"));
        Files.writeString(project.resolve("plan-1.json"), "{}");
        assertThat(project.toFile().setReadable(false)).isTrue();
        try {
            // An account that reads everything, as root does, cannot show this.
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(project));
            assertThatThrownBy(
                            () ->
                                    new TaskReservations(context)
                                            .reserve("web", "x", "porelo-web-x", "first"))
                    .isInstanceOfSatisfying(
                            TaskReservations.ContainerNameTaken.class,
                            taken -> assertThat(taken.blocking).isEqualTo(project))
                    .hasMessage(
                            "container porelo-web-x is held by "
                                    + project
                                    + ", which Porelo cannot read; 'porelo doctor' says what to"
                                    + " check");
        } finally {
            assertThat(project.toFile().setReadable(true)).isTrue();
        }
    }

    @Test
    void anOlderLayoutFileRemovedLetsTheSameStartThrough() throws Exception {
        final PoreloContext context = context();
        final Path old =
                context.paths().xdg().state().resolve("transport/scheme/enrolled/web.json");
        Files.createDirectories(old.getParent());
        Files.writeString(old, "{}");
        final TaskReservations reservations = new TaskReservations(context);
        assertThatThrownBy(() -> reservations.reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);

        Files.delete(old);

        try (var claim = reservations.reserve("web", "x", "porelo-web-x", "first")) {
            assertThat(claim.attempt()).isEqualTo("first");
        }
    }

    @Test
    void aTasksOwnRetainedStateComesBackThoughAnOlderLayoutFileIsThere() throws Exception {
        final PoreloContext context = context();
        final Path old =
                context.paths().xdg().state().resolve("transport/scheme/addresses/web.json");
        Files.createDirectories(old.getParent());
        Files.writeString(old, "{}");
        org.fuin.porelo.app.LegacyTaskFixture.record(
                context, "porelo-web-x", "web", "c0ffeec0ffee");

        try (var claim =
                new TaskReservations(context).reserve("web", "x", "porelo-web-x", "first")) {
            assertThat(claim.attempt()).isEqualTo("first");
        }
        assertThat(old).hasContent("{}");
    }

    @Test
    void aLinkUnderTheTransportRecordsIsNamedAndWhatItPointsToIsNeverRead() throws Exception {
        final PoreloContext context = context();
        final Path outside = Files.createDirectories(dir.resolve("outside"));
        Files.writeString(outside.resolve("plan-1.json"), "{\"porelo-web-y\":\"a\"}");
        final Path link = context.paths().xdg().state().resolve("transport/scheme/displays/web");
        Files.createDirectories(link.getParent());
        Files.createSymbolicLink(link, outside);

        assertThatThrownBy(
                        () ->
                                new TaskReservations(context)
                                        .reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOfSatisfying(
                        TaskReservations.ContainerNameTaken.class,
                        taken -> assertThat(taken.blocking).isEqualTo(link));
        assertThat(outside.resolve("plan-1.json")).hasContent("{\"porelo-web-y\":\"a\"}");
    }

    @Test
    void aCreatedAttemptKeepsItsIdAndRefusesEveryOtherAttempt() throws Exception {
        final PoreloContext context = context();
        final TaskReservations reservations = new TaskReservations(context);
        final String container = "porelo-web-x";
        final String id = "a".repeat(64);
        try (var original = reservations.reserve("web", "x", container, "first")) {
            record(context, container, id);
            original.created(id);
        }
        runner.answering(
                "--no-trunc", container + "\tExited (0)\t\t\tweb\tguarded\tr\t\t" + id + "\n");
        runner.answering("{{.Names}}", container + "\n");
        assertThatThrownBy(() -> reservations.reserve("web", "x", container, "other"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        try (var retry = reservations.reserve("web", "x", container, "first")) {
            assertThat(context.recordedId(container)).isEqualTo(id);
            retry.created(id);
        }
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().containerState(container), "b".repeat(64));
        assertThatThrownBy(() -> reservations.reserve("web", "x", container, "first"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
    }

    @Test
    void conflictingIdCopiesRefuseFinalization() throws Exception {
        final PoreloContext context = context();
        try (var claim =
                new TaskReservations(context).reserve("web", "x", "porelo-web-x", "first")) {
            record(context, "porelo-web-x", "a".repeat(64));
            org.fuin.porelo.wire.Sidecar.recordId(
                    context.paths().tasks().containerState("porelo-web-x"), "b".repeat(64));
            assertThatThrownBy(() -> claim.created("a".repeat(64)))
                    .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        }
    }

    private static void record(PoreloContext context, String container, String id)
            throws Exception {
        for (Path directory :
                List.of(
                        context.paths().tasks().containerState(container),
                        context.paths().tasks().taskRecord(container))) {
            org.fuin.porelo.wire.Sidecar.recordId(directory, id);
            new org.fuin.porelo.wire.Sidecar(
                            3,
                            "web",
                            "guarded",
                            "ruleset.nft",
                            "porelo",
                            context.paths().tasks().containerState(container).toString())
                    .writeTo(directory.resolve("sidecar.json"));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(TaskReservations.Publication.class)
    void publicationFailureNeverLendsTheNameToAnotherAttempt(TaskReservations.Publication failure)
            throws Exception {
        final PoreloContext context = context();
        final TaskReservations broken =
                new TaskReservations(
                        context,
                        point -> {
                            if (point == failure)
                                throw new java.io.IOException("injected publication failure");
                        });
        assertThatThrownBy(() -> broken.reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOf(java.io.IOException.class);
        final TaskReservations recovered = new TaskReservations(context);
        if (failure == TaskReservations.Publication.AFTER) {
            assertThatThrownBy(() -> recovered.reserve("web", "x", "porelo-web-x", "second"))
                    .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        }
        try (var retry = recovered.reserve("web", "x", "porelo-web-x", "first")) {
            assertThat(retry.attempt()).isEqualTo("first");
        }
    }

    @Test
    void pruneAndTokenKeepingPreserveBothTaskAndTransportScopesImmediately() throws Exception {
        final PoreloContext context = context().asking(shown -> "test-passphrase".toCharArray());
        context.vault().write(java.util.Map.of(), "test-passphrase".toCharArray());
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .isPresent();
        try {
            try (var claim =
                    new TaskReservations(context).reserve("web", "x", "porelo-web-x", "first")) {}
            context.vault()
                    .update(
                            context.opener().orElseThrow(),
                            entries -> {
                                entries.put(
                                        "task/porelo-web-x/signing-key",
                                        new org.fuin.porelo.vault.VaultEntry("sentinel", null));
                                entries.put(
                                        "transport/room/task/porelo-web-x",
                                        new org.fuin.porelo.vault.VaultEntry("sentinel", null));
                                return entries;
                            });
            new Prune(context).run(true, true);
            new TaskSecrets(context)
                    .keep(
                            "porelo-web-y",
                            new TaskSecrets.Tokens("other", null),
                            java.util.Set.of());
            assertThat(context.vault().read(context.opener().orElseThrow()).keySet())
                    .contains("task/porelo-web-x/signing-key", "transport/room/task/porelo-web-x");
        } finally {
            context.forgetTyped();
        }
    }

    @Test
    void cliAndDaemonCannotBothMakeTheSameTask() throws Exception {
        final PoreloContext context = context();
        final CountDownLatch ready = new CountDownLatch(2);
        final CountDownLatch go = new CountDownLatch(1);
        final CountDownLatch claimed = new CountDownLatch(1);
        final CountDownLatch otherRefused = new CountDownLatch(1);
        final AtomicInteger made = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(2)) {
            final var callers =
                    List.of("cli", "daemon").stream()
                            .map(
                                    caller ->
                                            pool.submit(
                                                    () -> {
                                                        ready.countDown();
                                                        assertThat(go.await(5, TimeUnit.SECONDS))
                                                                .isTrue();
                                                        try (var lease =
                                                                new TaskReservations(context)
                                                                        .reserve(
                                                                                "web",
                                                                                "app-x",
                                                                                "porelo-web-app-x",
                                                                                UUID.randomUUID()
                                                                                        .toString())) {
                                                            made.incrementAndGet();
                                                            final Path policy =
                                                                    context.paths()
                                                                            .tasks()
                                                                            .containerState(
                                                                                    "porelo-web-app-x");
                                                            Files.createDirectories(policy);
                                                            Files.writeString(
                                                                    policy.resolve("policy"),
                                                                    caller,
                                                                    java.nio.file.StandardOpenOption
                                                                            .CREATE_NEW);
                                                            final Path mailbox =
                                                                    context.paths()
                                                                            .messaging()
                                                                            .mailbox(
                                                                                    "porelo-web-app-x");
                                                            Files.createDirectories(mailbox);
                                                            Files.writeString(
                                                                    mailbox.resolve("sentinel"),
                                                                    caller,
                                                                    java.nio.file.StandardOpenOption
                                                                            .CREATE_NEW);
                                                            context.runner()
                                                                    .runOrFail(
                                                                            org.fuin.porelo.core
                                                                                    .process.Command
                                                                                    .of(
                                                                                            "podman",
                                                                                            "create",
                                                                                            "--name",
                                                                                            "porelo-web-app-x"));
                                                            claimed.countDown();
                                                            assertThat(
                                                                            otherRefused.await(
                                                                                    5,
                                                                                    TimeUnit
                                                                                            .SECONDS))
                                                                    .isTrue();
                                                        } catch (
                                                                TaskReservations.ContainerNameTaken
                                                                        ex) {
                                                            assertThat(
                                                                            claimed.await(
                                                                                    5,
                                                                                    TimeUnit
                                                                                            .SECONDS))
                                                                    .isTrue();
                                                            otherRefused.countDown();
                                                        }
                                                        return null;
                                                    }))
                            .toList();
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (var caller : callers) caller.get(10, TimeUnit.SECONDS);
        }
        assertThat(made).hasValue(1);
        assertThat(runner.lines().stream().filter(line -> line.contains("podman create")).count())
                .isEqualTo(1);
    }

    @Test
    void anotherLogicalOwnerCannotTakeAnOverlappingLegacyName() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        try (var original = reservations.reserve("web", "app-x", "porelo-web-app-x", "first")) {
            assertThatThrownBy(
                            () -> reservations.reserve("web-app", "x", "porelo-web-app-x", "other"))
                    .isInstanceOfSatisfying(
                            TaskReservations.ContainerNameTaken.class,
                            taken -> {
                                assertThat(taken.ownerProject).isEqualTo("web");
                                assertThat(taken.ownerTask).isEqualTo("app-x");
                            });
        }
        assertThat(context().paths().tasks().containerState("porelo-web-app-x")).doesNotExist();
        assertThat(context().paths().messaging().mailbox("porelo-web-app-x")).doesNotExist();
    }

    @Test
    void onlyTheOriginalAttemptCanContinueAfterPublication() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        try (var original = reservations.reserve("web", "x", "porelo-web-x", "first")) {}
        assertThatThrownBy(() -> reservations.reserve("web", "x", "porelo-web-x", "second"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        try (var retry = reservations.reserve("web", "x", "porelo-web-x", "first")) {
            assertThat(retry.attempt()).isEqualTo("first");
        }
    }

    @Test
    void anUnrecordedContainerIsNeverAdoptedEvenByTheOriginalAttempt() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        try (var original = reservations.reserve("web", "x", "porelo-web-x", "first")) {}
        runner.answering("{{.Names}}", "porelo-web-x\n");
        assertThatThrownBy(() -> reservations.reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
    }

    @Test
    void aBrokenClaimLinkAndUnownedMailboxBothKeepTheName() throws Exception {
        final TaskReservations reservations = new TaskReservations(context());
        Files.createDirectories(reservations.claim("porelo-web-x").getParent());
        Files.createSymbolicLink(reservations.claim("porelo-web-x"), dir.resolve("absent"));
        assertThatThrownBy(() -> reservations.reserve("web", "x", "porelo-web-x", "first"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        Files.createDirectories(context().paths().messaging().mailbox("porelo-web-y"));
        assertThatThrownBy(() -> reservations.reserve("web", "y", "porelo-web-y", "first"))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        try (var alternative = reservations.reserve("web", "z", "porelo-web-z", "alternative")) {
            assertThat(context().paths().tasks().containerState("porelo-web-z")).doesNotExist();
        }
    }
}
