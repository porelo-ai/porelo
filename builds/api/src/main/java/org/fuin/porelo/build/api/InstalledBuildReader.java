package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's side of {@link BuildProtocol#INTERFACE}: one reader executable, started, handshaken, and
 * asked.
 *
 * <p>A reader that will not start, speaks another protocol version, or reads another forge than the
 * one asked for is refused here, with its own name in the message, before anything is asked of it.
 * A reader whose process has ended - killed for not answering in time, or gone by itself - is
 * started again at the next question.
 *
 * <p>One caller at a time: a question and its answer share one connection.
 */
public final class InstalledBuildReader implements AutoCloseable {

    /** How long a reader may take to start and to describe itself. */
    static final long READY_SECONDS = 10;

    /**
     * How long one question may take: above the 300 s a reader bounds a whole call by itself, so
     * the reader's own answer, naming why, arrives before Porelo gives up.
     */
    static final long CALL_SECONDS = 330;

    /** How long a reader asked to end, or killed, has to be gone. */
    static final Duration END_WAIT = Duration.ofSeconds(5);

    /**
     * Returns how long a reader may take to start and to describe itself.
     *
     * @param limits The factors.
     * @return {@link #READY_SECONDS} under {@code machines}.
     */
    static Duration readyLimit(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(Duration.ofSeconds(READY_SECONDS));
    }

    /**
     * Returns how long one question may take.
     *
     * @param limits The factors.
     * @return {@link #CALL_SECONDS} under {@code services}.
     */
    static Duration callLimit(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(Duration.ofSeconds(CALL_SECONDS));
    }

    /**
     * Returns how long a reader asked to end, or killed, has to be gone.
     *
     * @param limits The factors.
     * @return {@link #END_WAIT} under {@code machines}.
     */
    static Duration endWait(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(END_WAIT);
    }

    private final Path executable;

    private final String forge;

    private final AdapterProcess process;

    private volatile @Nullable AdapterDescription description;

    /**
     * Returns the reader of a forge, from the first of the directories that holds one.
     *
     * @param forge The forge, as a project file names it.
     * @param directories The adapter directories, in order: the account's own first, then the
     *     packaged one.
     * @return The executable.
     * @throws BuildReaderException When none holds it, naming where it looked.
     */
    public static Path find(final String forge, final List<Path> directories) {
        if (!forge.matches("[a-z][a-z0-9-]{0,62}")) {
            throw new BuildReaderException("'" + forge + "' is not a build reader's name");
        }
        final java.util.Optional<Path> found;
        try {
            found =
                    new org.fuin.porelo.wire.adapter.AdapterDirectory(directories)
                            .executable(forge);
        } catch (java.io.UncheckedIOException ex) {
            throw new BuildReaderException(String.valueOf(ex.getMessage()), ex);
        }
        if (found.isPresent()) {
            return found.get();
        }
        throw new BuildReaderException(
                "No build reader for '"
                        + forge
                        + "' is installed; looked in "
                        + directories
                        + ". Install the package that reads builds from it.");
    }

    /**
     * Starts a reader and completes its handshake, every time limit at its default.
     *
     * @param executable The reader.
     * @param forge The forge it must read.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @throws BuildReaderException When it does not start, speaks another protocol, or reads
     *     another forge.
     */
    public InstalledBuildReader(final Path executable, final String forge, final Path socket) {
        this(executable, forge, socket, org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Starts a reader and completes its handshake.
     *
     * @param executable The reader.
     * @param forge The forge it must read.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When it does not start, speaks another protocol, or reads
     *     another forge.
     */
    public InstalledBuildReader(
            final Path executable,
            final String forge,
            final Path socket,
            final org.fuin.porelo.wire.LimitFactors limits) {
        this.executable = executable;
        this.forge = forge;
        final Duration ready = readyLimit(limits);
        this.process =
                new AdapterProcess(
                        executable,
                        socket,
                        limits,
                        client ->
                                this.description =
                                        AdapterHandshake.describe(
                                                client,
                                                executable,
                                                forge,
                                                ForgeContracts.BUILD.name(),
                                                ready));
    }

    /**
     * Returns the adapter's describe, as it answered at its last start.
     *
     * @return The checked describe.
     */
    public AdapterDescription description() {
        return java.util.Objects.requireNonNull(description, "described at its start");
    }

    /**
     * Returns the forge the reader reads.
     *
     * @return Its name.
     */
    public String forge() {
        return forge;
    }

    /**
     * Asks where a branch points.
     *
     * @param target Where and with what.
     * @param branch The branch's name.
     * @return The full sha; "" when the forge has no such branch.
     * @throws BuildRefused When the forge would not answer.
     * @throws BuildReaderException When the reader failed.
     */
    public String head(final Target target, final String branch) {
        final Map<String, Object> parameters = parameters(target);
        parameters.put("branch", branch);
        final Object commit = call(BuildProtocol.HEAD, parameters, target.token()).get("commit");
        return commit == null ? "" : String.valueOf(commit);
    }

    /**
     * Asks what the build of a commit did.
     *
     * @param target Where and with what.
     * @param commit The full sha.
     * @param logs Which jobs' logs to hand over.
     * @return The build.
     * @throws BuildRefused When the forge would not answer.
     * @throws BuildReaderException When the reader failed, or answered something that is not a
     *     build.
     */
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        final Map<String, Object> parameters = parameters(target);
        parameters.put("commit", commit);
        // A call to an optional function the adapter does not serve is not made: without read-log
        // the build is asked for with no logs.
        final Build.Logs asked =
                description().serves(ForgeContracts.BUILD.name(), "read-log")
                        ? logs
                        : Build.Logs.NONE;
        parameters.put("logs", asked.wire());
        try {
            final Build answered = Build.of(call(BuildProtocol.BUILD, parameters, target.token()));
            if (asked == logs || logs == Build.Logs.NONE) {
                return answered;
            }
            // Asked for logs and answered without: said in the verdict's detail, naming both.
            final String said =
                    "the adapter "
                            + description().adapter()
                            + " does not serve read-log, so the logs asked for were not read";
            return new Build(
                    answered.verdict(),
                    answered.jobs(),
                    answered.detail().isEmpty() ? said : answered.detail() + "; " + said,
                    answered.runs());
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(
                    executable + " answered something that is not a build: " + ex.getMessage(), ex);
        }
    }

    @Override
    public void close() {
        process.close();
    }

    private static Map<String, Object> parameters(final Target target) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("upstream", target.upstream());
        parameters.put("api", target.api());
        parameters.put("token", target.token());
        return parameters;
    }

    /**
     * Returns the command that starts a reader: the one place it is said.
     *
     * @param executable The reader.
     * @param socket Its socket.
     * @param limits The factors its starter holds, handed on before the mode.
     * @return The command.
     */
    static List<String> command(
            final Path executable,
            final Path socket,
            final org.fuin.porelo.wire.LimitFactors limits) {
        return List.of(
                executable.toString(),
                org.fuin.porelo.wire.LimitFactors.OPTION,
                limits.line(),
                "serve",
                socket.toString());
    }

    private Map<String, Object> call(
            final String method, final Map<String, Object> parameters, final String token) {
        try {
            return process.call(method, parameters);
        } catch (VarlinkTimeoutException ex) {
            throw new BuildReaderException(
                    executable
                            + " did not answer within "
                            + AdapterProcess.seconds(process.callLimit()),
                    ex);
        } catch (VarlinkException ex) {
            final BuildRefused.Reason reason = BuildRefused.Reason.of(ex.getErrorName());
            final Map<String, Object> said =
                    ex.getParameters() == null ? Map.of() : ex.getParameters();
            if (BuildProtocol.NOT_SUPPORTED.equals(ex.getErrorName())) {
                // The describe named the function and the adapter still refuses it: said by name.
                throw new FunctionNotSupported(
                        forge,
                        ForgeContracts.BUILD.name(),
                        AdapterText.shown(said.get("function"), token));
            }
            if (reason != null) {
                throw new BuildRefused(
                        reason,
                        AdapterText.shown(said.getOrDefault("detail", ""), token),
                        retryAfter(said));
            }
            // Not chained: what was answered may hold the adapter's text, and the token,
            // unscrubbed.
            throw new BuildReaderException(
                    executable
                            + " failed: "
                            + AdapterText.shown(
                                    ex.getErrorName() == null
                                            ? ex.getMessage()
                                            : ex.getErrorName() + " " + said,
                                    token));
        }
    }

    /**
     * When a refusing reader said to ask again, in whole seconds.
     *
     * @param said The refusal's parameters.
     * @return The seconds, 0 when it said none.
     * @throws BuildReaderException When it said a fraction or anything but a whole number.
     */
    static long retryAfter(final Map<String, ?> said) {
        final Object given = said.get("retryAfter");
        if (given == null) {
            return 0;
        }
        return org.fuin.porelo.wire.varlink.VarlinkNumbers.whole(given)
                .orElseThrow(
                        () -> new BuildReaderException("retryAfter is a whole number of seconds"));
    }
}
