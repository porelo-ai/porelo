package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Discards a pending push without forwarding it. */
@Command(
        name = "reject",
        mixinStandardHelpOptions = true,
        description = "Discards a pending push without forwarding it.")
public class GateRejectCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = {"-p", "--project"},
            paramLabel = "<name>",
            required = true,
            description = "Project name, as 'porelo project list' prints it.")
    private String projectName;

    @Option(
            names = {"-r", "--repository"},
            paramLabel = "<name>",
            description =
                    "Which of the project's repositories. Default: the one the task worked on.")
    private @Nullable String repository;

    @Option(
            names = "--upstream",
            paramLabel = "<url>",
            description = "Upstream repository to forward approved pushes to.")
    private @Nullable String upstream;

    @Parameters(index = "0", paramLabel = "<name>", description = "Name of the pending push.")
    private String name;

    @Option(
            names = "--commit",
            paramLabel = "<id>",
            required = true,
            description =
                    "The commit you reviewed, as 'gate review' shows it; required. Only it is"
                            + " discarded: refused when the push has moved since, so what goes is"
                            + " what you read.")
    private String commit;

    @Option(
            names = "--reason",
            description =
                    "Why, in your words, read from standard input - a process list is"
                            + " world-readable. The task the work came from is told them in its inbox.")
    private boolean reason;

    @Option(
            names = "--force",
            description =
                    "Discards a push the upstream already has, which somebody pushed there"
                            + " by hand; without it such a push is refused, since discarding it would record the opposite of what"
                            + " happened.")
    private boolean force;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        try {
            final Project project = GateSupport.byName(context, projectName);
            final GitGate gate =
                    GateSupport.gate(
                            context,
                            project,
                            GateSupport.repository(context, project, repository, name),
                            upstream,
                            null);
            GateSupport.held(gate);
            final String said =
                    reason
                            ? new String(
                                            System.in.readAllBytes(),
                                            java.nio.charset.StandardCharsets.UTF_8)
                                    .strip()
                            : null;
            final org.fuin.porelo.core.project.Repository chosen =
                    GateSupport.repository(context, project, repository, name);
            final CommentIntake.Parts review = CommentIntake.Parts.of(context);
            final GateRejecting.Answer answer =
                    GateRejecting.of(context, review.store(), review.writer())
                            .reject(
                                    new GateRejecting.Request(
                                            project,
                                            chosen,
                                            gate,
                                            name,
                                            commit.strip(),
                                            force,
                                            said,
                                            GateCaller.TERMINAL,
                                            AccountOwner.current()));
            if (!(answer instanceof GateRejecting.Discarded discarded)) {
                err.println(
                        "porelo: '"
                                + name
                                + "' is already on the upstream: somebody pushed it there by hand,"
                                + " past the gate, so discarding it would record the opposite of what happened. Nothing was"
                                + " discarded; 'porelo gate reject --force --commit "
                                + commit.strip()
                                + " "
                                + name
                                + "' clears the ref anyway.");
                err.flush();
                return 1;
            }
            out.println("discarded " + name);
            final PushRejection.Outcome outcome = discarded.outcome();
            final java.io.IOException untold = outcome.untold();
            if (untold != null) {
                throw untold;
            }
            out.println(
                    outcome.told()
                            ? "told      the task it came from"
                            : "not told  no task named '" + name + "' has a mailbox here any more");
            out.flush();
            final java.io.IOException unkept = outcome.unkept();
            return unkept == null ? 0 : unkept(err, name, unkept);
        } catch (java.io.IOException ex) {
            err.println(
                    "porelo: discarded "
                            + name
                            + ", and the task could not be told: "
                            + ex.getMessage());
            err.flush();
            return 70;
        } catch (GateException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return ex.exitCode();
        } catch (RuntimeException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 2;
        }
    }

    // The push is discarded either way; the end the task's review reads is said missing, loud.
    private static int unkept(
            final PrintWriter err, final String name, final java.io.IOException ex) {
        err.println(
                "porelo: discarded "
                        + TerminalText.line(name)
                        + ", and its end could not be kept for the task: "
                        + TerminalText.line(String.valueOf(ex.getMessage())));
        err.flush();
        return GateEnds.UNKEPT;
    }
}
