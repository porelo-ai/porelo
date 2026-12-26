package org.fuin.porelo.app.project;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.WorkOrigin;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Lists the repositories of the project {@code default}, adds one by its address, or takes one out.
 *
 * <p>A repository usually comes into {@code default} by starting a task in its checkout with no
 * project named. Adding one by address is the same for a repository not checked out here; taking
 * one out leaves its mirror, so nothing waiting for review is lost.
 */
@Command(
        name = "default",
        mixinStandardHelpOptions = true,
        description =
                "Lists the repositories of the project 'default', adds one by address, or takes one out.")
public class ProjectDefaultCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** What an empty 'default' says: on standard output in print, on standard error with --json. */
    private static final String EMPTY =
            "'"
                    + DefaultProject.NAME
                    + "' has no repository yet: start a task in a checkout, or"
                    + " 'porelo project default add <address>'";

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "<action>",
            description = "list (the default), add or" + " remove.")
    private String action = "list";

    @Parameters(
            index = "1",
            arity = "0..1",
            paramLabel = "<address-or-name>",
            description = "With add, the repository's address; with remove, its name in 'default'.")
    private @Nullable String argument;

    @Option(
            names = "--name",
            paramLabel = "<name>",
            description = "With add: what to call it. Default: after its" + " address.")
    private @Nullable String name;

    @Option(
            names = "--json",
            description =
                    "With list: prints one JSON array, an entry per repository with its name,"
                            + " upstream, whether a task can use it and what already claims it.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final DefaultProject project = new DefaultProject(context);
        if (json && !"list".equals(action)) {
            err.println("porelo: --json goes with list only");
            err.flush();
            return 64;
        }
        switch (action) {
            case "list" -> {
                if (json) {
                    return listJson(project, out, err);
                }
                if (project.entries().isEmpty()) {
                    out.println(EMPTY);
                }
                for (final DefaultProject.Entry entry : project.entries()) {
                    if (!project.usableEntries().contains(entry)) {
                        out.println(
                                org.fuin.porelo.contracts.base.Json.write(entry.name())
                                        + "  (no task can use it, by its name or its upstream:"
                                        + " take it out with 'porelo project default remove')");
                        continue;
                    }
                    final WorkOrigin.Choice claimed =
                            WorkOrigin.placedNaming(context, entry.upstream());
                    out.printf(
                            "%-20s %s%s%n",
                            entry.name(),
                            entry.upstream(),
                            claimed == null
                                    ? ""
                                    : "  ("
                                            + claimed.said()
                                            + "; its tasks start there - remove it here)");
                }
                out.flush();
                return 0;
            }
            case "add" -> {
                if (argument == null) {
                    err.println("porelo: add needs the repository's address");
                    err.flush();
                    return 64;
                }
                try {
                    final DefaultProject.Entry entry = project.add(argument, name, "");
                    out.println(
                            "in '"
                                    + DefaultProject.NAME
                                    + "' as "
                                    + entry.name()
                                    + "  "
                                    + entry.upstream());
                    out.flush();
                    return 0;
                } catch (DefaultProject.Refused ex) {
                    err.println("porelo: " + ex.getMessage());
                    err.flush();
                    return 64;
                }
            }
            case "remove" -> {
                if (argument == null) {
                    err.println(
                            "porelo: remove needs the repository's name in '"
                                    + DefaultProject.NAME
                                    + "'");
                    err.flush();
                    return 64;
                }
                // The rule the daemon's LeaveDefault takes: a task of 'default' on it keeps it.
                final DefaultNamed.Removal removal;
                try {
                    removal =
                            DefaultNamed.remove(
                                    context, new TaskInventory(context).tasks(), argument);
                } catch (java.io.UncheckedIOException ex) {
                    err.println("porelo: " + ex.getMessage());
                    err.flush();
                    return 74;
                }
                return switch (removal) {
                    case DefaultNamed.Removal.Removed removed -> {
                        out.println(
                                "removed  "
                                        + argument
                                        + " from '"
                                        + DefaultProject.NAME
                                        + "'; its mirror and anything"
                                        + " waiting in it stay");
                        removed.keys()
                                .forEach(
                                        key ->
                                                out.println(
                                                        "forgot   deploy key '"
                                                                + key.title()
                                                                + "' "
                                                                + key.fingerprint()
                                                                + " - remove it at the forge"));
                        out.flush();
                        yield 0;
                    }
                    case DefaultNamed.Removal.InUse used -> {
                        // 70, as 'project remove' refuses a project whose tasks are still up.
                        err.println(
                                "porelo: '"
                                        + argument
                                        + "' stays in '"
                                        + DefaultProject.NAME
                                        + "' while "
                                        + String.join(", ", used.tasks())
                                        + " works on it; remove that task first");
                        err.flush();
                        yield 70;
                    }
                    case DefaultNamed.Removal.NotThere missing -> {
                        // Wrong use, 64: a name that is not there is no failure of Porelo's.
                        final java.util.List<String> held =
                                project.entries().stream().map(DefaultProject.Entry::name).toList();
                        err.println(
                                "porelo: '"
                                        + DefaultProject.NAME
                                        + "' has no repository called '"
                                        + missing.repository()
                                        + "'; it holds "
                                        + (held.isEmpty() ? "none" : String.join(", ", held))
                                        + " - see 'porelo project default list'");
                        err.flush();
                        yield 64;
                    }
                };
            }
            default -> {
                err.println("porelo: '" + action + "' is not one of list, add or remove");
                err.flush();
                return 64;
            }
        }
    }

    /** The list as one array, its fields the facts the printed lines give a person. */
    private int listJson(
            final DefaultProject project, final PrintWriter out, final PrintWriter err) {
        final List<DefaultProject.Entry> entries = project.entries();
        if (entries.isEmpty()) {
            err.println(EMPTY);
            err.flush();
        }
        final List<DefaultProject.Entry> usable = project.usableEntries();
        final List<Map<String, @Nullable Object>> rows = new ArrayList<>();
        for (final DefaultProject.Entry entry : entries) {
            final boolean fits = usable.contains(entry);
            // As the printed list: an entry no task can use is claimed by nothing it names.
            final WorkOrigin.Choice claimed =
                    fits ? WorkOrigin.placedNaming(context, entry.upstream()) : null;
            final Map<String, @Nullable Object> row = new LinkedHashMap<>();
            row.put("name", entry.name());
            row.put("upstream", DefaultProject.unclear(entry) ? null : entry.upstream());
            row.put("usable", fits);
            row.put("claimedBy", claimed == null ? null : claimed.said());
            rows.add(row);
        }
        out.println(org.fuin.porelo.contracts.base.Json.write(rows));
        out.flush();
        return 0;
    }
}
