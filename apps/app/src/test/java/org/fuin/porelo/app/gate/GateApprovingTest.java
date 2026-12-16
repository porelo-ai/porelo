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
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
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

        assertThat(approved).isEqualTo(new GateApproving.Approved(parts.pullRequest, null));
        assertThat(parts.calls)
                .containsExactly(
                        "forward t onto porelo/t at c0ffee signed=false",
                        "recorded uc t: forwarded onto porelo/t, reviewed at c0ffee, through the"
                                + " daemon, by person",
                        "ended uc t c0ffee porelo/t");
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

    private GateApproving.Request request(final boolean signed, final String through) {
        return new GateApproving.Request(
                "uc",
                gate,
                "t",
                "porelo/t",
                "c0ffee",
                signed,
                through,
                new org.fuin.porelo.wire.varlink.Caller.Owner("person"));
    }

    /** Records every call in order. */
    private static final class Fake implements GateApproving.Parts {

        private final List<String> calls = new ArrayList<>();
        private @Nullable String pullRequest;
        private @Nullable IOException unkept;
        private @Nullable GateException refused;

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
                final org.fuin.porelo.wire.varlink.Caller by) {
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
