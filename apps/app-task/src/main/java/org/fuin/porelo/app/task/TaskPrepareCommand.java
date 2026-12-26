package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Builds a project's task image without starting anything.
 *
 * <p>The first task in a project otherwise spends minutes building before any work begins, and
 * there was no way to pay that cost deliberately - at the end of a day rather than at the start of
 * one.
 */
@Command(
        name = "prepare",
        mixinStandardHelpOptions = true,
        description = "Builds this project's task image without starting a task.")
public class TaskPrepareCommand implements Callable<Integer>, PoreloFactory.ContextAware {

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
                    "Builds the image a task on this repository gets, as a start chooses it. Default:"
                            + " the project's own image.")
    private @Nullable String repositoryName;

    @Option(
            names = "--agent",
            paramLabel = "<name>",
            description =
                    "Whose tooling to install. Default: the agent the project file names for the"
                            + " repository, else the only one installed.")
    private @Nullable String agentName;

    @Option(
            names = "--rebuild",
            paramLabel = "<depth>",
            description =
                    "How much to discard: ${COMPLETION-CANDIDATES}. Default:"
                            + " ${DEFAULT-VALUE}.")
    private org.fuin.porelo.runtime.container.Rebuild rebuild =
            org.fuin.porelo.runtime.container.Rebuild.CACHED;

    @Option(names = "--dry-run", description = "Says what it would do and does nothing.")
    private boolean dryRun;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        if (context.images().isEmpty()) {
            // Asked before the project is taken: an organization's is cloned or fetched and
            // recorded there, for an image this runtime could never build.
            err.println(
                    "porelo: "
                            + org.fuin.porelo.app.base.RuntimeRole.IMAGES.refusal(
                                    "building a project's image"));
            err.flush();
            return 70;
        }
        try {
            ProjectTaking.take(context, projectName);
        } catch (final ProjectTaking.Refused ex) {
            err.println("porelo: " + ex.reason() + ": " + ex.getMessage());
            err.flush();
            return ex.code();
        }
        final Preparation.Result result =
                Preparation.prepare(
                        context,
                        ProjectSource.require(context, projectName),
                        repositoryName,
                        agentName,
                        rebuild,
                        dryRun,
                        out);
        out.flush();

        if (result.outcome() == Preparation.Outcome.PREPARED
                || result.outcome() == Preparation.Outcome.PREVIEWED) {
            return 0;
        }
        err.println("porelo: " + result.detail());
        err.flush();
        return result.outcome() == Preparation.Outcome.NO_SUCH_PROJECT ? 69 : 70;
    }
}
