package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.PersonNote;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Test for {@link GateRejecting} over fakes: the rule of a reject, without git, files or a
 * transport.
 */
class GateRejectingTest {

    /** The commit the fakes say waits. */
    private static final String READ = "a".repeat(40);

    /** The commit the person reviewed. */
    private static final String REVIEWED = READ;

    @TempDir Path dir;

    private Project project;
    private Repository repository;
    private GitGate gate;
    private final Fake parts = new Fake();

    @BeforeEach
    void setUp() throws Exception {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  backend:
                    upstream: "%s"
                """
                        .formatted(dir.resolve("backend.git")));
        project = GateSupport.project(ProjectReader.plain(), file);
        repository = java.util.Objects.requireNonNull(project.repository("backend"), "backend");
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        // Only to name the gate the fake is handed; nothing runs.
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);
        gate = GateSupport.gate(context, project, repository, null, null);
    }

    @Test
    void workTheUpstreamHasIsRefusedWithoutForceAndNothingIsDiscarded() {
        parts.upstream = true;

        final GateRejecting.Answer answer =
                new GateRejecting(parts).reject(request(false, GateCaller.DAEMON));

        assertThat(answer).isEqualTo(new GateRejecting.AlreadyUpstream());
        assertThat(parts.calls).as("only the upstream was asked").containsExactly("upstream t");
    }

    @Test
    void aForcedDiscardOfWorkTheUpstreamHasIsRecordedAsAlreadyUpstream() {
        // The daemon's reject recorded "discarded" of work the upstream had, as if it never went;
        // the terminal's said "already upstream". One answer for both now.
        parts.upstream = true;

        final GateRejecting.Answer answer =
                new GateRejecting(parts).reject(request(true, GateCaller.DAEMON));

        assertThat(answer).isInstanceOf(GateRejecting.Discarded.class);
        assertThat(parts.calls)
                .containsExactly(
                        "upstream t",
                        "read t",
                        "waiting t " + READ,
                        "discard t " + READ + " upstream=true force=true",
                        "kept t: discarded, already upstream, through the daemon; reason=why;"
                                + " by=person");
    }

    @Test
    void workTheUpstreamLacksIsDiscardedAndRecordedPlainAtTheTerminal() {
        final GateRejecting.Answer answer =
                new GateRejecting(parts).reject(request(false, GateCaller.TERMINAL));

        assertThat(answer).isInstanceOf(GateRejecting.Discarded.class);
        assertThat(parts.calls)
                .containsExactly(
                        "upstream t",
                        "read t",
                        "waiting t " + READ,
                        "discard t " + READ + " upstream=false force=false",
                        "kept t: discarded; reason=why; by=person");
    }

    @Test
    void aReviewThatCannotBeLookedUpNeverStopsTheDiscard() {
        parts.unreadable = true;

        final GateRejecting.Answer answer =
                new GateRejecting(parts).reject(request(false, GateCaller.TERMINAL));

        assertThat(answer).isInstanceOf(GateRejecting.Discarded.class);
        assertThat(parts.calls)
                .containsExactly(
                        "upstream t",
                        "read t",
                        "waiting t " + READ,
                        "discard t " + READ + " upstream=false force=false",
                        "kept t: discarded; reason=why; by=person");
        assertThat(parts.told)
                .as("the task is told with a review that says it could not be read")
                .isNotNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> parts.told.push("a".repeat(64)))
                .hasMessageContaining("could not be looked up");
    }

    @Test
    void aReviewedCommitOlderThanWhatWaitsIsRefusedBeforeTheThreadsAreRead() {
        // Discarded as reviewed, a push nobody saw went with the threads of another.
        final String now = "b".repeat(40);
        parts.waits = new GitGate.Waiting(now, "pushed after the review");

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new GateRejecting(parts).reject(request(false, GateCaller.DAEMON)))
                .isInstanceOf(org.fuin.porelo.gate.GateException.NewerPushWaits.class)
                .satisfies(
                        thrown -> {
                            final var waits =
                                    (org.fuin.porelo.gate.GateException.NewerPushWaits) thrown;
                            assertThat(waits.reviewed()).isEqualTo(REVIEWED);
                            assertThat(waits.now()).isEqualTo(now);
                        });
        assertThat(parts.calls)
                .as("no threads read, nothing discarded, recorded or told")
                .containsExactly("upstream t", "read t");
        assertThat(parts.told).isNull();
    }

    @Test
    void aReviewedCommitWithNothingWaitingIsRefusedWithNothingDone() {
        parts.waits = null;

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new GateRejecting(parts).reject(request(false, GateCaller.DAEMON)))
                .isInstanceOf(org.fuin.porelo.gate.GateException.NewerPushWaits.class)
                .hasMessageContaining("nothing waits under it now");
        assertThat(parts.calls).containsExactly("upstream t", "read t");
    }

    @Test
    void aShortReviewedCommitIsRefusedBeforeAnythingIsAsked() {
        // git would resolve a short id to whatever it matches.
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                new GateRejecting(parts)
                                        .reject(
                                                new GateRejecting.Request(
                                                        project,
                                                        repository,
                                                        gate,
                                                        "t",
                                                        REVIEWED.substring(0, 7),
                                                        false,
                                                        "why",
                                                        GateCaller.TERMINAL,
                                                        new org.fuin.porelo.contracts.http.Caller
                                                                .Owner("person"))))
                .isInstanceOf(org.fuin.porelo.gate.GateException.class)
                .hasMessageContaining("in full");
        assertThat(parts.calls).isEmpty();
    }

    @Test
    void whatWasKeptAndToldIsAnsweredAsTheEndsSaidIt() {
        final java.io.IOException unkept = new java.io.IOException("full");
        parts.outcome = new PushRejection.Outcome(false, unkept, null);

        final GateRejecting.Answer answer =
                new GateRejecting(parts).reject(request(false, GateCaller.TERMINAL));

        assertThat(answer).isEqualTo(new GateRejecting.Discarded(parts.outcome));
    }

    @Test
    void aPushLandingBetweenTheReviewsReadAndTheRejectStaysAndNothingIsRecordedOrTold()
            throws Exception {
        // Read apart from what was deleted, the threads of one commit went to the task while
        // the newer one was deleted unseen.
        final Path mirror = dir.resolve("mirror.git");
        final Path work = dir.resolve("work");
        git(dir, "init", "-q", "--bare", mirror.toString());
        git(dir, "init", "-q", work.toString());
        git(work, "commit", "--allow-empty", "-q", "-m", "the work");
        git(work, "push", "-q", mirror.toString(), "HEAD:" + GitGate.INCOMING + "t");
        final String read = git(work, "rev-parse", "HEAD");
        final String[] newer = {null};
        final org.fuin.porelo.core.process.CommandRunner racing =
                command -> {
                    final var result = processes.run(command.withEnvironment(GIT));
                    if (newer[0] == null && command.arguments().contains("--format=%H%n%s")) {
                        // Right after the reject read the commit it discards.
                        git(work, "commit", "--allow-empty", "-q", "-m", "pushed meanwhile");
                        git(
                                work,
                                "push",
                                "-q",
                                "-f",
                                mirror.toString(),
                                "HEAD:" + GitGate.INCOMING + "t");
                        newer[0] = git(work, "rev-parse", "HEAD");
                    }
                    return result;
                };
        final GitGate real =
                new GitGate(racing, mirror, org.fuin.porelo.gate.GateMode.GATEKEEPING, null);
        parts.real = true;

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                new GateRejecting(parts)
                                        .reject(
                                                new GateRejecting.Request(
                                                        project,
                                                        repository,
                                                        real,
                                                        "t",
                                                        read,
                                                        false,
                                                        "why",
                                                        GateCaller.TERMINAL,
                                                        new org.fuin.porelo.contracts.http.Caller
                                                                .Owner("person"))))
                .isInstanceOf(org.fuin.porelo.gate.GateException.NewerPushWaits.class)
                .hasMessageContaining(read)
                .hasMessageContaining("Nothing was discarded");

        assertThat(newer[0]).as("the newer push really arrived").isNotNull();
        assertThat(real.waiting("t")).isNotNull();
        assertThat(java.util.Objects.requireNonNull(real.waiting("t")).commit())
                .as("the newer push waits")
                .isEqualTo(newer[0]);
        assertThat(parts.calls)
                .as("nothing recorded, nobody told")
                .noneMatch(call -> call.startsWith("kept"));
        assertThat(parts.told).isNull();
    }

    @Test
    void aRefHoldingNoCommitIsRefusedAndNothingIsRecordedOrTold() throws Exception {
        // Read as nothing waiting, it was recorded as discarded and the task told while the ref
        // stayed. The commit the person reviewed cannot be what it holds.
        final Path mirror = dir.resolve("mirror.git");
        git(dir, "init", "-q", "--bare", mirror.toString());
        final String blob =
                processes
                        .runOrFail(
                                org.fuin.porelo.core.process.Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "hash-object",
                                                "-w",
                                                "--stdin")
                                        .withEnvironment(GIT)
                                        .withInput("echo marker\n"))
                        .standardOutput()
                        .strip();
        git(dir, "--git-dir", mirror.toString(), "update-ref", GitGate.INCOMING + "t", blob);
        final GitGate real =
                new GitGate(
                        command -> processes.run(command.withEnvironment(GIT)),
                        mirror,
                        org.fuin.porelo.gate.GateMode.GATEKEEPING,
                        null);
        parts.real = true;

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                new GateRejecting(parts)
                                        .reject(
                                                new GateRejecting.Request(
                                                        project,
                                                        repository,
                                                        real,
                                                        "t",
                                                        REVIEWED,
                                                        false,
                                                        "why",
                                                        GateCaller.TERMINAL,
                                                        new org.fuin.porelo.contracts.http.Caller
                                                                .Owner("person"))))
                .isInstanceOf(org.fuin.porelo.gate.GateException.class)
                .isNotInstanceOf(org.fuin.porelo.gate.GateException.NewerPushWaits.class);

        assertThat(git(dir, "--git-dir", mirror.toString(), "rev-parse", GitGate.INCOMING + "t"))
                .as("the ref stays")
                .isEqualTo(blob);
        assertThat(parts.calls)
                .as("nothing recorded, nobody told")
                .noneMatch(call -> call.startsWith("kept"));
        assertThat(parts.told).isNull();
    }

    /** Without the machine's own configuration, as every git a test runs. */
    private static final java.util.Map<String, String> GIT =
            java.util.Map.of(
                    "GIT_CONFIG_GLOBAL",
                    "/dev/null",
                    "GIT_CONFIG_NOSYSTEM",
                    "1",
                    "GIT_AUTHOR_NAME",
                    "T",
                    "GIT_AUTHOR_EMAIL",
                    "t@example.com",
                    "GIT_COMMITTER_NAME",
                    "T",
                    "GIT_COMMITTER_EMAIL",
                    "t@example.com");

    private final org.fuin.porelo.core.process.ProcessCommandRunner processes =
            new org.fuin.porelo.core.process.ProcessCommandRunner();

    private String git(final Path in, final String... args) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(args));
        return processes
                .runOrFail(new org.fuin.porelo.core.process.Command(all, in, GIT, null))
                .standardOutput()
                .strip();
    }

    private GateRejecting.Request request(final boolean force, final String through) {
        return new GateRejecting.Request(
                project,
                repository,
                gate,
                "t",
                REVIEWED,
                force,
                "why",
                through,
                new org.fuin.porelo.contracts.http.Caller.Owner("person"));
    }

    /** Records every call in order; the upstream's answer and the review are set by each test. */
    private static final class Fake implements GateRejecting.Parts {

        private final List<String> calls = new ArrayList<>();
        private boolean real;
        private boolean upstream;
        private boolean unreadable;
        private GitGate.@Nullable Waiting waits = new GitGate.Waiting(READ, "the work");
        private PushRejection.@Nullable Outcome outcome;
        private PersonNote.@Nullable Rejected told;

        @Override
        public boolean upstreamHas(
                final Project project, final Repository repository, final String name) {
            calls.add("upstream " + name);
            return upstream;
        }

        @Override
        public GitGate.@Nullable Waiting read(final GitGate gate, final String name) {
            calls.add("read " + name);
            return real ? gate.waiting(name) : waits;
        }

        @Override
        public PersonNote.Rejected waiting(
                final Project project,
                final Repository repository,
                final GitGate gate,
                final String name,
                final GitGate.Waiting waiting) {
            calls.add("waiting " + name + " " + waiting.commit());
            if (unreadable) {
                throw new IllegalStateException("no such ref");
            }
            return recorded -> null;
        }

        @Override
        public void discard(
                final GitGate gate,
                final String name,
                final String commit,
                final boolean upstreamHas,
                final boolean force) {
            calls.add(
                    "discard "
                            + name
                            + " "
                            + commit
                            + " upstream="
                            + upstreamHas
                            + " force="
                            + force);
            if (real) {
                gate.reject(name, commit, upstreamHas, force);
            }
        }

        @Override
        public PushRejection.Outcome kept(
                final Project project,
                final String name,
                final String detail,
                final PersonNote.Rejected rejected,
                final @Nullable String reason,
                final org.fuin.porelo.contracts.http.Caller by) {
            calls.add(
                    "kept "
                            + name
                            + ": "
                            + detail
                            + "; reason="
                            + reason
                            + "; by="
                            + org.fuin.porelo.app.base.EventLog.by(by));
            told = rejected;
            return outcome != null ? outcome : new PushRejection.Outcome(true, null, null);
        }
    }
}
