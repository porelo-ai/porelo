package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.SubtreeRelease;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link GateApproving} over fakes: an approval's order and answers, without git. */
class GateApprovingTest {

    @TempDir Path dir;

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
        final Project project = GateSupport.project(ProjectReader.plain(), file);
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
        gate =
                GateSupport.gate(
                        new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0),
                        project,
                        java.util.Objects.requireNonNull(project.repository("backend"), "backend"),
                        null,
                        null);
    }

    @Test
    void anApprovalForwardsThenRecordsThenKeepsTheEnd() {
        parts.pullRequest = "https://forge.example/pr/7";

        final GateApproving.Approved approved =
                new GateApproving(parts).approve(request(false, GateCaller.DAEMON));

        assertThat(approved)
                .isEqualTo(
                        new GateApproving.Approved(
                                parts.pullRequest, null, List.of(), true, List.of()));
        assertThat(parts.calls)
                .containsExactly(
                        "forward t onto porelo/t at c0ffee signed=false",
                        "recorded uc t: forwarded onto porelo/t, reviewed at c0ffee, through the"
                                + " daemon, by person",
                        "ended uc t c0ffee porelo/t");
    }

    @Test
    void workWhosePullRequestIsNoLongerOpenGoesNowhere() {
        parts.closed = new GateException("no pull request is open from porelo/old");
        parts.sources = List.of();

        assertThatThrownBy(
                        () -> new GateApproving(parts).approve(request(false, GateCaller.DAEMON)))
                .isSameAs(parts.closed);

        assertThat(parts.calls).as("neither sent nor recorded").isEmpty();
    }

    @Test
    void thePullRequestIsAskedOfTheGatesOwnRepositoryAndWithNoneOpenTheWorkWaits()
            throws Exception {
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("c"),
                                        dir.resolve("d"),
                                        dir.resolve("s"),
                                        dir.resolve("r"),
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        final Path file = context.paths().projects().defaultProjectFile("uc");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  other:
                    upstream: "https://forge.example.org/uc/other.git"
                  backend:
                    upstream: "https://forge.example.org/uc/backend.git"
                """);
        final Project project = GateSupport.project(ProjectReader.plain(), file);
        final GitGate backend =
                GateSupport.gate(
                        context,
                        project,
                        java.util.Objects.requireNonNull(project.repository("backend"), "backend"),
                        null,
                        null);
        final java.util.concurrent.atomic.AtomicReference<java.util.Optional<String>> open =
                new java.util.concurrent.atomic.AtomicReference<>(
                        java.util.Optional.of("https://forge.example.org/uc/backend/pull/7"));
        final List<String> asked = new ArrayList<>();
        final RunPlaceCheck check =
                new RunPlaceCheck(
                        context,
                        new RunPlaceCheck.Forges() {
                            @Override
                            public java.util.Optional<org.fuin.porelo.gate.review.ForgeInstance> of(
                                    final java.net.URI url,
                                    final org.fuin.porelo.core.project.@Nullable ServiceInstance
                                            named) {
                                return java.util.Optional.of(
                                        new org.fuin.porelo.gate.review.ForgeInstance(
                                                "forge.example.org",
                                                "forge-a",
                                                org.fuin.porelo.gate.review.CommentReading.EXTENDED,
                                                new org.fuin.porelo.core.project.ServiceInstance(
                                                        "forge-a",
                                                        "https://forge.example.org/",
                                                        null)));
                            }

                            @Override
                            public boolean installed(final String adapter) {
                                return true;
                            }

                            @Override
                            public java.util.Optional<Boolean> holds(
                                    final org.fuin.porelo.gate.review.ReviewNeed need) {
                                return java.util.Optional.of(true);
                            }
                        },
                        new OwnPullRequests(
                                (name, api, credential, upstream, branch) -> {
                                    asked.add(upstream + " " + branch);
                                    return open.get();
                                },
                                entry ->
                                        new org.fuin.porelo.gate.review.ForgeCredential(
                                                org.fuin.porelo.app.base.ReviewStandIns.id(entry),
                                                "lent")),
                        RunPlaceCheck.PullRequestStarts.NONE);

        GateApproving.requireOpen(context, check, "uc", backend, "porelo/old");
        open.set(java.util.Optional.empty());
        assertThatThrownBy(
                        () ->
                                GateApproving.requireOpen(
                                        context, check, "uc", backend, "porelo/old"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("no pull request is open from porelo/old")
                .hasMessageContaining("the work still waits");

        assertThat(asked)
                .hasSize(2)
                .allMatch("https://forge.example.org/uc/backend.git porelo/old"::equals);
    }

    @Test
    void aSignedApprovalIsRecordedAsSignedAtTheTerminal() {
        new GateApproving(parts).approve(request(true, GateCaller.TERMINAL));

        assertThat(parts.calls)
                .contains(
                        "recorded uc t: signed and forwarded onto porelo/t, reviewed at c0ffee,"
                                + " by person");
    }

    @Test
    void anEndThatCannotBeKeptIsAnsweredAndThePushStaysForwarded() {
        parts.unkept = new IOException("full");

        final GateApproving.Approved approved =
                new GateApproving(parts).approve(request(false, GateCaller.TERMINAL));

        assertThat(approved.endUnkept()).isSameAs(parts.unkept);
        assertThat(parts.calls).hasSize(3);
    }

    @Test
    void aRefusedForwardRecordsNothing() {
        parts.refused = new GateException("moved");

        assertThatThrownBy(
                        () -> new GateApproving(parts).approve(request(false, GateCaller.TERMINAL)))
                .isSameAs(parts.refused);
        assertThat(parts.calls).containsExactly("forward t onto porelo/t at c0ffee signed=false");
    }

    // Harm: the sources got their part, and only then the approval says that it moved nothing.
    @Test
    void aPlaceTheWorkCannotGoIntoIsRefusedBeforeAnySourceGetsItsPart() {
        parts.misplaced = new GateException.BranchCheckedOut("porelo/t", "/srv/app");
        parts.sources = List.of(source("lib", SubtreeRelease.State.PUSHED));

        assertThatThrownBy(
                        () -> new GateApproving(parts).approve(request(false, GateCaller.DAEMON)))
                .isSameAs(parts.misplaced);
        assertThat(parts.calls).isEmpty();
    }

    @Test
    void theSourcesGetTheirPartBeforeTheCheckoutsOwnBranch() {
        parts.sources = List.of(source("lib", SubtreeRelease.State.PUSHED));

        assertThat(new GateApproving(parts).approve(request(false, GateCaller.DAEMON)).sources())
                .isEqualTo(parts.sources);
        assertThat(parts.calls)
                .startsWith(
                        "sources t at c0ffee", "forward t onto porelo/t at c0ffee signed=false");
    }

    @Test
    void aMadeCheckoutsWorkGoesToItsSourcesAloneAndSaysWhatNoneOfThemGets() {
        parts.alone = true;
        parts.sources = List.of(source("lib", SubtreeRelease.State.PUSHED));

        final GateApproving.Approved approved =
                new GateApproving(parts).approve(request(false, GateCaller.DAEMON));

        assertThat(approved.forwarded()).isFalse();
        assertThat(approved.outside()).containsExactly("notes.txt");
        assertThat(parts.calls)
                .containsExactly(
                        "sources t at c0ffee",
                        "released t on porelo/t at c0ffee",
                        "recorded uc t: released to its sources, reviewed at c0ffee, through the"
                                + " daemon, by person",
                        "ended uc t c0ffee porelo/t");
    }

    @Test
    void aMadeCheckoutHasNoMergeToSign() {
        parts.alone = true;
        parts.sources = List.of(source("lib", SubtreeRelease.State.PUSHED));

        assertThatThrownBy(
                        () -> new GateApproving(parts).approve(request(true, GateCaller.TERMINAL)))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("unsigned");
        assertThat(parts.calls).isEmpty();
    }

    @Test
    void workThatWentOnAlreadyOnlyReachesTheSourcesLeft() {
        parts.left = List.of(source("lib", SubtreeRelease.State.PUSHED));

        assertThat(new GateApproving(parts).approve(request(false, GateCaller.TERMINAL)).sources())
                .isEqualTo(parts.left);
        assertThat(parts.calls).as("its own branch went before").isEmpty();
    }

    @Test
    void aMadeCheckoutsWorkLeftOpenIsNotCalledForwardedEither() {
        parts.alone = true;
        parts.left = List.of(source("lib", SubtreeRelease.State.PUSHED));

        final GateApproving.Approved approved =
                new GateApproving(parts).approve(request(false, GateCaller.DAEMON));

        assertThat(approved.forwarded()).isFalse();
        assertThat(approved.outside()).containsExactly("notes.txt");
        assertThat(approved.sources()).isEqualTo(parts.left);
    }

    @Test
    void aSourceThatDidNotGetItsPartKeepsTheApprovalPending() {
        for (final SubtreeRelease.State state :
                List.of(SubtreeRelease.State.REFUSED, SubtreeRelease.State.UNCERTAIN)) {
            parts.calls.clear();
            parts.sources =
                    List.of(source("lib", SubtreeRelease.State.PUSHED), source("docs", state));

            assertThatThrownBy(
                            () ->
                                    new GateApproving(parts)
                                            .approve(request(false, GateCaller.DAEMON)))
                    .isInstanceOfSatisfying(
                            SourcesNotReleased.class,
                            ex -> assertThat(ex.sources()).isEqualTo(parts.sources))
                    .hasMessageContaining("1 of 2 sources");
            assertThat(parts.calls)
                    .as("nothing forwarded, recorded or ended")
                    .containsExactly("sources t at c0ffee");
        }
    }

    private static SourceReleases.Push source(
            final String directory, final SubtreeRelease.State state) {
        return new SourceReleases.Push(
                directory, "/srv/" + directory + ".git", "porelo/t", state, "", "", "");
    }

    private GateApproving.Request request(final boolean signed, final String through) {
        return new GateApproving.Request(
                "uc",
                gate,
                "t",
                "porelo/t",
                "c0ffee",
                signed,
                through,
                new org.fuin.porelo.contracts.http.Caller.Owner("person"));
    }

    /** Records every call in order. */
    private static final class Fake implements GateApproving.Parts {

        private final List<String> calls = new ArrayList<>();
        private @Nullable String pullRequest;
        private @Nullable IOException unkept;
        private @Nullable GateException refused;
        private @Nullable GateException misplaced;
        private List<SourceReleases.Push> sources = List.of();
        private @Nullable List<SourceReleases.Push> left;
        private boolean alone;
        private @Nullable GateException closed;

        @Override
        public void pullRequestOpen(
                final String project, final GitGate gate, final String name, final String branch) {
            if (closed != null) {
                throw closed;
            }
        }

        @Override
        public boolean sourcesAlone(final String project, final GitGate gate, final String name) {
            return alone;
        }

        @Override
        public List<String> outside(
                final String project, final GitGate gate, final String name, final String commit) {
            return List.of("notes.txt");
        }

        @Override
        public void released(
                final GitGate gate, final String name, final String branch, final String commit) {
            calls.add("released " + name + " on " + branch + " at " + commit);
        }

        @Override
        public @Nullable List<SourceReleases.Push> left(
                final String project,
                final GitGate gate,
                final String name,
                final String commit,
                final org.fuin.porelo.contracts.http.Caller by) {
            return left;
        }

        @Override
        public List<SourceReleases.Push> sources(
                final String project,
                final GitGate gate,
                final String name,
                final String branch,
                final String commit,
                final org.fuin.porelo.contracts.http.Caller by) {
            if (!sources.isEmpty()) {
                calls.add("sources " + name + " at " + commit);
            }
            return sources;
        }

        @Override
        public void placed(
                final GitGate gate, final String name, final String branch, final String commit) {
            if (misplaced != null) {
                throw misplaced;
            }
        }

        @Override
        public @Nullable String forward(
                final GitGate gate,
                final String name,
                final String branch,
                final String commit,
                final boolean signed) {
            calls.add(
                    "forward " + name + " onto " + branch + " at " + commit + " signed=" + signed);
            if (refused != null) {
                throw refused;
            }
            return pullRequest;
        }

        @Override
        public void recorded(
                final String project,
                final String name,
                final String detail,
                final org.fuin.porelo.contracts.http.Caller by) {
            calls.add(
                    "recorded "
                            + project
                            + " "
                            + name
                            + ": "
                            + detail
                            + ", by "
                            + org.fuin.porelo.app.base.EventLog.by(by));
        }

        @Override
        public void ended(
                final String project,
                final GitGate gate,
                final String name,
                final String commit,
                final String branch)
                throws IOException {
            calls.add("ended " + project + " " + name + " " + commit + " " + branch);
            if (unkept != null) {
                throw unkept;
            }
        }
    }
}
