package org.fuin.porelo.app.project;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Keeps on this machine where a checkout's subtrees come from. */
@Command(
        name = "subtree-source",
        mixinStandardHelpOptions = true,
        description = "Confirms where a subtree comes from, on this machine alone, or forgets it.",
        subcommands = {SubtreeSourceCommand.Keep.class, SubtreeSourceCommand.Forget.class})
public final class SubtreeSourceCommand implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getErr());
        return 64;
    }

    /** Keeps one. */
    @Command(
            name = "keep",
            mixinStandardHelpOptions = true,
            description =
                    "Confirms the address a subtree comes from, once it holds the commit the subtree"
                            + " was taken at.")
    public static final class Keep implements Callable<Integer>, PoreloFactory.ContextAware {

        @Parameters(
                index = "0",
                paramLabel = "DIRECTORY",
                description = "The subtree's directory, as 'porelo task subtrees' shows it.")
        private String directory;

        @Option(
                names = "--address",
                required = true,
                paramLabel = "ADDRESS",
                description =
                        "An https or ssh address without a credential, or an absolute path on this"
                                + " machine.")
        private String address;

        @Option(
                names = "--branch",
                paramLabel = "BRANCH",
                description =
                        "The branch it is pulled from; without it, the address's default branch.")
        private @Nullable String branch;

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
            return SubtreesCommand.answered(
                    spec,
                    () -> {
                        SubtreesCommand.print(
                                out,
                                new Subtrees(context)
                                        .keep(
                                                SubtreePlace.checkout(path),
                                                directory,
                                                address,
                                                branch,
                                                null));
                        out.flush();
                        return 0;
                    });
        }
    }

    /** Forgets one. */
    @Command(
            name = "forget",
            mixinStandardHelpOptions = true,
            description = "Forgets where a subtree comes from; nothing in the checkout changes.")
    public static final class Forget implements Callable<Integer>, PoreloFactory.ContextAware {

        @Parameters(index = "0", paramLabel = "DIRECTORY", description = "The subtree's directory.")
        private String directory;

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
            return SubtreesCommand.answered(
                    spec,
                    () -> {
                        final boolean forgotten =
                                new Subtrees(context)
                                        .forget(SubtreePlace.checkout(path), directory);
                        out.println(
                                (forgotten ? "forgotten  " : "nothing was kept for  ")
                                        + TerminalText.line(directory));
                        out.flush();
                        return 0;
                    });
        }
    }
}
