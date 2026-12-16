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
                        "waiting t",
                        "discard t upstream=true force=true",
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
                        "waiting t",
                        "discard t upstream=false force=false",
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
                        "waiting t",
                        "discard t upstream=false force=false",
                        "kept t: discarded; reason=why; by=person");
        assertThat(parts.told)
                .as("the task is told with a review that says it could not be read")
                .isNotNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> parts.told.push("a".repeat(64)))
                .hasMessageContaining("could not be looked up");
    }

    @Test
    void whatWasKeptAndToldIsAnsweredAsTheEndsSaidIt() {
        final java.io.IOException unkept = new java.io.IOException("full");
        parts.outcome = new PushRejection.Outcome(false, unkept, null);

        final GateRejecting.Answer answer =
                new GateRejecting(parts).reject(request(false, GateCaller.TERMINAL));

        assertThat(answer).isEqualTo(new GateRejecting.Discarded(parts.outcome));
    }

    private GateRejecting.Request request(final boolean force, final String through) {
        return new GateRejecting.Request(
                project,
                repository,
                gate,
                "t",
                force,
                "why",
                through,
                new org.fuin.porelo.wire.varlink.Caller.Owner("person"));
    }

    /** Records every call in order; the upstream's answer and the review are set by each test. */
    private static final class Fake implements GateRejecting.Parts {

        private final List<String> calls = new ArrayList<>();
        private boolean upstream;
        private boolean unreadable;
        private PushRejection.@Nullable Outcome outcome;
        private PersonNote.@Nullable Rejected told;

        @Override
        public boolean upstreamHas(
                final Project project, final Repository repository, final String name) {
            calls.add("upstream " + name);
            return upstream;
        }

        @Override
        public PersonNote.Rejected waiting(
                final Project project,
                final Repository repository,
                final GitGate gate,
                final String name) {
            calls.add("waiting " + name);
            if (unreadable) {
                throw new IllegalStateException("no such ref");
            }
            return recorded -> null;
        }

        @Override
        public void discard(
                final GitGate gate,
                final String name,
                final boolean upstreamHas,
                final boolean force) {
            calls.add("discard " + name + " upstream=" + upstreamHas + " force=" + force);
        }

        @Override
        public PushRejection.Outcome kept(
                final Project project,
                final String name,
                final String detail,
                final PersonNote.Rejected rejected,
                final @Nullable String reason,
                final org.fuin.porelo.wire.varlink.Caller by) {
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
