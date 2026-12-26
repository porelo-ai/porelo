package org.fuin.porelo.app.account;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Where the {@code porelo} binary is, for the helpers a task starts.
 *
 * <p>A task's gate, credential broker and clearance watcher are all {@code porelo} running with
 * different arguments, and until now each one asked {@code ProcessHandle.current()} for the path to
 * re-execute. That is right in the CLI and wrong everywhere else: measured, a task started through
 * the daemon tried to run {@code porelod gate serve}, which is a binary with no such command, so
 * the container came up with **no gate and no clearance watcher** and nothing said so - the task
 * looked like it had started.
 *
 * <p>The current process wins when it is itself {@code porelo}, which keeps the property that a
 * local build shadows a packaged one: a developer testing a build must get their own helpers, not
 * the installed ones. Otherwise the answer is the {@code porelo} beside whatever is running, and
 * only then the one on the path.
 *
 * <p><strong>A test names its own.</strong> Under a JVM the running program is {@code java}, so the
 * answer fell through to the {@code porelo} on the path: the developer's installed one, not the
 * build under test, and none at all in a Porelo task. {@value #NAMED} names the program instead,
 * which a test sets to a launcher of its own classes.
 */
public final class PoreloBinary {

    /** Name of the CLI, which is also what every helper is started as. */
    private static final String NAME = "porelo";

    /** Name of the daemon, which has no command line of its own. */
    private static final String DAEMON = "porelod";

    /** The system property that names the program outright, for a test. */
    public static final String NAMED = "porelo.binary";

    private PoreloBinary() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns what to run to start a helper.
     *
     * @return Path to the CLI, or its bare name when nothing better can be found.
     */
    public static String path() {
        final String named = System.getProperty(NAMED);
        if (named != null && !named.isBlank()) {
            return named;
        }
        final Optional<String> self = ProcessHandle.current().info().command();
        if (self.isEmpty()) {
            return onThePath();
        }
        final Path running = Path.of(self.get());
        if (NAME.equals(running.getFileName().toString())) {
            return running.toString();
        }
        final Path beside =
                running.toAbsolutePath().getParent() == null
                        ? null
                        : running.toAbsolutePath().getParent().resolve(NAME);
        if (beside != null && Files.isExecutable(beside)) {
            return beside.toString();
        }
        return onThePath();
    }

    /**
     * Returns the program to run for a command that every program of Porelo with a command line
     * answers itself, such as git's credential helper: the running one, whatever it is installed
     * as, and the {@code porelo} beside the daemon, which answers no commands. Never one from the
     * path, which may be missing or another installation's.
     *
     * @return Path to the program.
     */
    public static String itself() {
        final String named = System.getProperty(NAMED);
        if (named != null && !named.isBlank()) {
            return named;
        }
        if (org.fuin.porelo.core.config.RealAccount.refused()) {
            return onThePath();
        }
        return itself(
                Path.of(
                        ProcessHandle.current()
                                .info()
                                .command()
                                .orElseThrow(
                                        () ->
                                                new IllegalStateException(
                                                        "cannot tell which program is running"))));
    }

    static String itself(final Path running) {
        return DAEMON.equals(String.valueOf(running.getFileName()))
                ? running.resolveSibling(NAME).toString()
                : running.toString();
    }

    /** In a test's JVM the one on the path is the person's own, and would run on their account. */
    private static String onThePath() {
        return org.fuin.porelo.core.config.RealAccount.refused()
                ? "/nonexistent/porelo-refused/" + NAME
                : NAME;
    }
}
