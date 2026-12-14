package org.fuin.porelo.app.project;

import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * The projects this machine knows about.
 *
 * <p>The same answer the daemon serves, rendered. What makes it worth a command of its own is the
 * file column: it is where each project's {@code project.yml} was when a task last ran with it,
 * which is the thing nobody can remember across a dozen checkouts.
 *
 * <p><strong>Verbs, like {@code porelo task}.</strong> Deleting a project existed only over the
 * socket - an interface could do it and a terminal could not, so somebody with only a terminal
 * deleted a directory by hand and went around both refusals doing it. Whatever an interface can do,
 * this can do.
 *
 * <p>{@code projects} stays as a spelling, and running it with no verb still lists, because that is
 * what it did and scripts read it.
 */
@Command(
        name = "project",
        aliases = {"projects"},
        mixinStandardHelpOptions = true,
        subcommands = {
            ProjectRemoveCommand.class,
            ProjectClearCommand.class,
            ProjectDefaultCommand.class,
            ProjectSecretKnownCommand.class
        },
        description =
                "Lists, opens and removes the projects of this machine and of the organization.")
public class ProjectsCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        return render(spec.commandLine().getOut());
    }

    /**
     * Renders the listing.
     *
     * <p>Separate from {@link #call()} so the {@code list} verb and the bare command produce the
     * same bytes rather than two renderings that drift.
     *
     * @param out Where to write.
     * @return Exit code.
     */
    Integer render(PrintWriter out) {

        final List<ProjectSummary> projects = new ProjectInventory(context).projects();

        if (projects.isEmpty()) {
            out.println(
                    "No projects yet. One comes through the organization, or a person writes its"
                            + " file: see 'porelo project show'");
            out.flush();
            return 0;
        }

        final int width =
                projects.stream().mapToInt(project -> project.name().length()).max().orElse(0);
        for (final ProjectSummary project : projects) {
            out.printf(
                    "%-" + width + "s  %-8s  %s%n",
                    project.name(),
                    project.securityClass() == null ? "-" : project.securityClass(),
                    project.file() == null ? "(file not recorded)" : project.file());
            if (project.repositories().size() > 1) {
                // Only when there is more than one, because one repository is what the line above
                // already reads as. Naming them rather than counting them: this is the list 'porelo
                // task start --repository' takes, and a number would send somebody to the file to
                // find out what to type.
                out.printf(
                        "%-" + width + "s  %d repositories: %s%n",
                        "",
                        project.repositories().size(),
                        project.repositories().stream()
                                .map(
                                        repository ->
                                                repository.name()
                                                        // Only where there is something to act on,
                                                        // by the same rule the line below follows.
                                                        + (repository.pending() > 0
                                                                ? " ("
                                                                        + repository.pending()
                                                                        + " waiting)"
                                                                : ""))
                                .collect(java.util.stream.Collectors.joining(", ")));
            }
            if (project.pending() > 0 || project.tasks() > 0) {
                // Only when there is something to act on: a line of zeroes under every project is a
                // line nobody reads.
                out.printf(
                        "%-" + width + "s  %s%n",
                        "",
                        (project.tasks() > 0
                                        ? project.tasks()
                                                + " task"
                                                + (project.tasks() == 1 ? "" : "s")
                                                + " ("
                                                + project.running()
                                                + " running)"
                                        : "")
                                + (project.pending() > 0 && project.tasks() > 0 ? ", " : "")
                                + (project.pending() > 0
                                        ? project.pending() + " waiting for review"
                                        : ""));
            }
        }
        out.flush();
        return 0;
    }
}
