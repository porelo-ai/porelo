package org.fuin.porelo.app.project;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.SubtreeSources.SubtreeRow;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Shows the repositories a checkout holds as subtrees, and pulls them. */
@Command(
        name = "subtrees",
        mixinStandardHelpOptions = true,
        description =
                "Shows the subtrees of a checkout: where each comes from and whether its source moved.",
        subcommands = SubtreesCommand.Pull.class)
public final class SubtreesCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** What was asked for cannot be done, as it was given. */
    static final int REFUSED = 65;

    /** It was begun and did not end well. */
    static final int FAILED = 70;

    @Option(
            names = "-C",
            paramLabel = "PATH",
            defaultValue = ".",
            description = "A path in the checkout; without it, the current directory.")
    private Path path;

    @Option(names = "--json", description = "Answers a program as the daemon's Subtrees does.")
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
        return answered(
                spec,
                () -> {
                    final Subtrees.Listed listed =
                            new Subtrees(context).list(SubtreePlace.checkout(path));
                    if (json) {
                        out.println(Json.write(listed.asMap()));
                    } else if (listed.subtrees().isEmpty()) {
                        out.println("the checkout holds no subtrees");
                    } else {
                        listed.subtrees().forEach(each -> print(out, each));
                    }
                    out.flush();
                    return 0;
                });
    }

    /** Prints one subtree: its directory, its address, and what to do about it. */
    static void print(final PrintWriter out, final SubtreeRow subtree) {
        final String directory = TerminalText.line(subtree.directory());
        final String address = subtree.address();
        out.println(directory);
        if (address == null) {
            out.println("    address    none is known: porelo task subtree-source keep");
        } else {
            out.println(
                    "    address    " + TerminalText.line(address) + " (" + from(subtree) + ")");
        }
        final String branch = subtree.branch();
        if (branch != null) {
            out.println("    branch     " + TerminalText.line(branch));
        }
        out.println(
                "    commit     "
                        + subtree.split()
                        + (subtree.squashed() ? "" : ", with its whole history: not squashed"));
        if (address != null) {
            final Boolean moved = subtree.moved();
            final String state;
            if (moved == null) {
                state = "not known: " + TerminalText.line(String.valueOf(subtree.movedWhy()));
            } else {
                state = moved ? "its branch moved: porelo task subtrees pull" : "up to date";
            }
            out.println("    source     " + state);
        }
    }

    private static String from(final SubtreeRow subtree) {
        return switch (String.valueOf(subtree.addressFrom())) {
            case "kept" -> "confirmed by you";
            case "made" -> "Porelo made the checkout with it";
            case "remote" ->
                    "suggested by the remote '"
                            + TerminalText.line(String.valueOf(subtree.remote()))
                            + "', not confirmed";
            default -> "suggested by the project, not confirmed";
        };
    }

    /** What a command does, which may be refused. */
    @FunctionalInterface
    interface Doing {
        Integer run() throws Subtrees.Refused, java.io.IOException;
    }

    /** Runs it, and says a refusal in its own words. */
    static Integer answered(final CommandSpec spec, final Doing doing) {
        final PrintWriter err = spec.commandLine().getErr();
        try {
            return doing.run();
        } catch (final Subtrees.NotClean ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())) + ":");
            ex.files().forEach(file -> err.println("    " + TerminalText.line(file)));
            err.println("       commit or stash them first; nothing was pulled");
            err.flush();
            return REFUSED;
        } catch (final Subtrees.NotThatSource ex) {
            err.println(
                    "porelo: "
                            + TerminalText.line(ex.address())
                            + " was not kept: "
                            + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return REFUSED;
        } catch (final Subtrees.Refused ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return REFUSED;
        } catch (final SubtreeSources.Unusable ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return FAILED;
        } catch (final java.io.IOException ex) {
            err.println("porelo: " + ex.getClass().getSimpleName() + " while pulling");
            err.flush();
            return FAILED;
        }
    }

    /** Brings subtrees up to their sources' branches. */
    @Command(
            name = "pull",
            mixinStandardHelpOptions = true,
            description =
                    "Brings subtrees up to their confirmed sources, squashed and without the sources'"
                            + " commit messages.")
    public static final class Pull implements Callable<Integer>, PoreloFactory.ContextAware {

        @Parameters(
                arity = "1..*",
                paramLabel = "DIRECTORY",
                description = "The subtrees' directories, as 'porelo task subtrees' shows them.")
        private List<String> directories;

        @Option(
                names = "-C",
                paramLabel = "PATH",
                defaultValue = ".",
                description = "A path in the checkout; without it, the current directory.")
        private Path path;

        @Spec private CommandSpec spec;

        private PoreloContext context = PoreloContext.UNSET;

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            final PrintWriter out = spec.commandLine().getOut();
            return answered(
                    spec,
                    () -> {
                        final List<Subtrees.Progress> ended =
                                new Subtrees(context)
                                        .pull(
                                                SubtreePlace.checkout(path),
                                                directories,
                                                each -> {
                                                    out.println(said(each));
                                                    out.flush();
                                                });
                        return ended.stream()
                                        .anyMatch(each -> each.state() == Subtrees.State.FAILED)
                                ? FAILED
                                : 0;
                    });
        }

        private static String said(final Subtrees.Progress progress) {
            final String directory = TerminalText.line(progress.directory());
            final @Nullable String detail = progress.detail();
            return switch (progress.state()) {
                case PULLING -> "pulling    " + directory;
                case PULLED -> "pulled     " + directory + " in " + progress.commit();
                case UNCHANGED -> "unchanged  " + directory;
                case FAILED ->
                        "failed     "
                                + directory
                                + ": "
                                + TerminalText.line(String.valueOf(detail));
            };
        }
    }
}
