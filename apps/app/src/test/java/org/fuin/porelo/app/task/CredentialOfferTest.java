package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a task's start refused for a missing credential offers the very command it would name
 * - a grant, a sign-in or a key typed without echo - runs it on this terminal, and checks again
 * before it goes on.
 */
class CredentialOfferTest {

    @TempDir private Path dir;

    private final List<List<String>> ran = new ArrayList<>();

    private final boolean[] stored = {false};

    private TaskLaunch launch() {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        command -> {
                            ran.add(command);
                            stored[0] = true;
                            return 0;
                        });
        return new TaskLaunch(
                context,
                LaunchRequest.builder()
                        .task("t")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("prompt")
                        .keep(true)
                        .minutes(60)
                        .build());
    }

    @Test
    void theCommandIsTheOneTheRefusalNames() {
        assertThat(StartCredentialRefusals.nextCommand("agent-a", true, null, "provider-a"))
                .containsExactly("vault", "login", "agent-a");
        assertThat(StartCredentialRefusals.nextCommand("pi", false, null, "openrouter"))
                .containsExactly("vault", "put", "openrouter");
        assertThat(StartCredentialRefusals.nextCommand(null, false, null, "")).isEmpty();
        assertThat(StartCredentialRefusals.nextStep("pi", false, null, "openrouter"))
                .contains(
                        "'porelo "
                                + String.join(
                                        " ",
                                        StartCredentialRefusals.nextCommand(
                                                "pi", false, null, "openrouter"))
                                + "'");
    }

    @Test
    void atATerminalTheCommandRunsHereAndTheStartGoesOnOnceTheCredentialIsThere() {
        final StringWriter err = new StringWriter();
        final TaskLaunch launch = launch();
        final Offer.Remedy remedy =
                launch.credentialRemedy(
                        "no credential for 'openrouter'",
                        List.of("vault", "put", "openrouter"),
                        () -> stored[0]);

        assertThat(
                        new Offer(question -> "", false, false, null)
                                .resolve(remedy, new PrintWriter(err, true)))
                .isTrue();
        assertThat(ran)
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(command.subList(1, command.size()))
                                        .containsExactly("vault", "put", "openrouter"));
    }

    @Test
    void withoutATerminalNothingRunsAndTheCommandIsNamed() {
        final StringWriter err = new StringWriter();
        final Offer.Remedy remedy =
                launch().credentialRemedy(
                                "no credential for 'openrouter'",
                                List.of("vault", "put", "openrouter"),
                                () -> stored[0]);

        assertThat(
                        new Offer(Offer.Asker.NOBODY, false, false, null)
                                .resolve(remedy, new PrintWriter(err, true)))
                .isFalse();
        assertThat(ran).isEmpty();
        assertThat(err.toString()).contains("'porelo vault put openrouter'");
    }

    @Test
    void withoutATerminalOrWithNoInputNothingIsOfferedAndTheRefusalIsTodays() {
        final java.io.PrintWriter err = new java.io.PrintWriter(new java.io.StringWriter());

        // Offered without anybody to ask, the helper said its own line instead of the refusal a
        // script reads.
        assertThat(TaskRunCommand.offer(false, false, false, err)).isSameAs(Offer.NOBODY);
        assertThat(TaskRunCommand.offer(true, false, true, err)).isSameAs(Offer.NOBODY);
        assertThat(TaskRunCommand.offer(false, false, true, err)).isNotSameAs(Offer.NOBODY);
    }
}
