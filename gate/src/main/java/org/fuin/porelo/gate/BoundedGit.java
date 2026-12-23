package org.fuin.porelo.gate;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;

/**
 * Runs git on another machine's content under a limit of memory and of time, both the system's to
 * keep. Work that takes more is refused, never read on.
 */
final class BoundedGit {

    /** Git's own options under a limit of memory: a large repository's packs are read in parts. */
    private static final List<String> FRUGAL =
            List.of(
                    "-c",
                    "pack.threads=2",
                    "-c",
                    "core.packedGitWindowSize=32m",
                    "-c",
                    "core.packedGitLimit=256m");

    /** What git says, in lower case, where the system gave it no more memory. */
    private static final List<String> EXHAUSTED =
            List.of("out of memory", "malloc failed", "mmap failed", "cannot allocate memory");

    /**
     * What one git may take.
     *
     * @param memory The most bytes of memory.
     * @param time How long it may run, where its command names no limit of its own.
     * @param prlimit The program that sets the limit of memory; without it no git runs.
     */
    record Limit(long memory, Duration time, Path prlimit) {

        /** The most bytes of memory where nothing else is said. */
        static final long MEMORY = 2_000_000_000L;

        /** The program, as util-linux installs it. */
        static final Path PRLIMIT = Path.of("/usr/bin/prlimit");
    }

    /** The work takes more than the limit. */
    static final class Exceeded extends GateException {

        private static final long serialVersionUID = 1L;

        private final long bytes;

        private final long limit;

        Exceeded(final long bytes, final long limit) {
            super("this takes git more than the limit of " + limit + " bytes");
            this.bytes = bytes;
            this.limit = limit;
        }

        /** What was counted when it passed the limit. */
        long bytes() {
            return bytes;
        }

        /** The limit. */
        long limit() {
            return limit;
        }
    }

    private final CommandRunner runner;

    private final Limit limit;

    BoundedGit(final CommandRunner runner, final Limit limit) {
        if (!Files.isExecutable(limit.prlimit())) {
            throw new GateException(
                    "git is not run on this work without "
                            + limit.prlimit()
                            + ", which holds it to its memory: install util-linux");
        }
        this.runner = runner;
        this.limit = limit;
    }

    /**
     * Returns git under the limit of memory, for a command of another limit of time.
     *
     * <p>The limit counts what a program writes to, not the addresses it reserves: git starts
     * Porelo's own program for a token, which holds to the limit too and reserves far more than it
     * uses.
     *
     * @return The words before git's arguments, to be added to.
     */
    List<String> program() {
        final List<String> program =
                new ArrayList<>(
                        List.of(
                                limit.prlimit().toString(),
                                "--data=" + limit.memory(),
                                "--",
                                "git"));
        program.addAll(FRUGAL);
        return program;
    }

    /**
     * Runs a git under the limit, without the account's and the system's configuration.
     *
     * @param command The command, {@code git} its program.
     * @return How it ended.
     * @throws Exceeded When it took more than the limit.
     */
    CommandResult run(final Command command) {
        if (!command.program().equals("git")) {
            throw new IllegalArgumentException("only git is run here");
        }
        final List<String> held = program();
        held.addAll(command.arguments().subList(1, command.arguments().size()));
        final CommandResult result;
        try {
            result =
                    runner.run(
                            new Command(
                                            held,
                                            command.workingDirectory(),
                                            command.environment(),
                                            command.input(),
                                            command.inheritsEnvironment())
                                    .withEnvironment(RemoteBranches.UNATTENDED)
                                    .withTimeout(limit.time()));
        } catch (final CommandException ex) {
            if (ex.timedOut()) {
                throw exceeded();
            }
            throw ex;
        }
        judge(result);
        return result;
    }

    /**
     * Refuses a git that ended for want of memory.
     *
     * @param result How it ended.
     * @throws Exceeded When it did.
     */
    void judge(final CommandResult result) {
        if (!result.successful() && exhausted(result.standardError())) {
            throw exceeded();
        }
    }

    private static boolean exhausted(final String said) {
        final String lower = said.toLowerCase(Locale.ROOT);
        return EXHAUSTED.stream().anyMatch(lower::contains);
    }

    /** The refusal of work that met the limit of memory or of time. */
    Exceeded exceeded() {
        return new Exceeded(limit.memory(), limit.memory());
    }

    /**
     * Reads what a git prints in bytes, for one whose output is small.
     *
     * @param arguments Git's arguments.
     * @return Its output.
     * @throws IOException When it failed.
     */
    byte[] bytes(final List<String> arguments) throws IOException {
        return streaming().runOrFail(arguments, new byte[0]);
    }

    /**
     * Counts what a git prints as it prints it, keeps none of it, and ends git past the limit.
     *
     * @param most The most bytes it may print.
     * @param arguments Git's arguments.
     * @return How many it printed.
     * @throws Exceeded When it printed more, or took more than the limit of memory or of time.
     * @throws IOException When it failed.
     */
    long count(final long most, final List<String> arguments) throws IOException {
        final Counted counted = new Counted(most);
        try {
            streaming().streamOrFail(arguments, counted);
        } catch (final PastLimit ex) {
            throw new Exceeded(most + 1, most);
        } catch (final GitSubprocess.Failed ex) {
            if (ex.timedOut() || exhausted(ex.said())) {
                throw exceeded();
            }
            throw ex;
        }
        return most - counted.left;
    }

    private GitSubprocess streaming() {
        return GitSubprocess.withoutConfig(program(), limit.time());
    }

    /** More was printed than is taken. */
    private static final class PastLimit extends IOException {

        private static final long serialVersionUID = 1L;
    }

    /** Counts what is written, and ends the writer past the limit. */
    private static final class Counted extends OutputStream {

        private long left;

        private Counted(final long most) {
            this.left = most;
        }

        @Override
        public void write(final int one) throws IOException {
            counted(1);
        }

        @Override
        public void write(final byte[] bytes, final int from, final int length) throws IOException {
            counted(length);
        }

        private void counted(final int length) throws IOException {
            left -= length;
            if (left < 0) {
                throw new PastLimit();
            }
        }
    }
}
