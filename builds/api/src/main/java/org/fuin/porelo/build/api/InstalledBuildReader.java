package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.contracts.adapter.build.BuildAnswer;
import org.fuin.porelo.contracts.adapter.build.BuildClient;
import org.fuin.porelo.contracts.adapter.build.BuildRequest;
import org.fuin.porelo.contracts.adapter.build.HeadRequest;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's side of {@link BuildProtocol}: one reader executable, started, handshaken, and asked.
 *
 * <p>A reader that will not start, speaks another protocol version, or reads another forge than the
 * one asked for is refused here, with its own name in the message, before anything is asked of it.
 * A reader whose process has ended - killed for not answering in time, or gone by itself - is
 * started again at the next question.
 *
 * <p>One caller at a time: a question and its answer share one connection.
 *
 * <p>A call that lends a token over plain http goes only to an address the {@link Lending} given at
 * the start holds for the whole call. Started without one it asks https and the forge's public API
 * alone, and refuses every plain http address with {@link LendingRefused} before anything is sent.
 */
public final class InstalledBuildReader extends InstalledService {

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

    private static final String SERVICE = ForgeContracts.BUILD.service();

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
     * Finds, starts and checks the installed adapter of a forge in the running account's catalog,
     * on a socket in a fresh owner-only directory removed at {@link #close()}.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no build
     *     service or does not start.
     */
    public InstalledBuildReader(final String forge, final LimitFactors limits) {
        super(SERVICE, forge, limits);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in the running account's catalog,
     * on a socket of the caller's.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no build
     *     service or does not start.
     */
    public InstalledBuildReader(final String forge, final Path socket, final LimitFactors limits) {
        super(SERVICE, forge, AdapterDirectory.account(), socket, limits);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog, every time limit at
     * its default.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @throws BuildReaderException As {@link #InstalledBuildReader(String, AdapterDirectory, Path,
     *     LimitFactors)}.
     */
    public InstalledBuildReader(
            final String forge, final AdapterDirectory catalog, final Path socket) {
        this(forge, catalog, socket, LimitFactors.DEFAULT);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no build
     *     service or does not start.
     */
    public InstalledBuildReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits) {
        super(SERVICE, forge, catalog, socket, limits);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog, for an instance that
     * may be the host's own forge over plain http.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call may carry the token.
     * @param limits The factors its time limits follow.
     * @param lending What holds each address while a token is lent to it.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no build
     *     service or does not start.
     */
    public InstalledBuildReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final Lending lending) {
        Objects.requireNonNull(lending);
        super(SERVICE, forge, catalog, socket, limits, ForgeContracts.HELD, lending);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog, every call to it
     * traced.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @param tracer Asked at each call, and gives the trace the adapter's spans continue.
     * @param lending What holds each destination while its token is lent.
     * @throws BuildReaderException As without a tracer.
     */
    public InstalledBuildReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final ClientTracer tracer,
            final Lending lending) {
        Objects.requireNonNull(lending);
        super(SERVICE, forge, catalog, socket, limits, tracer, lending);
    }

    /** Starts with the contracts held by the caller, used by contract compatibility tests. */
    InstalledBuildReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final List<Contract> known) {
        super(SERVICE, forge, catalog, socket, limits, known, null);
    }

    /**
     * Returns the forge's adapter.
     *
     * @return Its name.
     */
    public String forge() {
        return implementation();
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
        return lent(
                        target.api(),
                        destination(target.api(), target.upstream()),
                        target.token(),
                        false,
                        http ->
                                new BuildClient(http)
                                        .head(
                                                new HeadRequest(
                                                        target.upstream(),
                                                        target.api(),
                                                        target.token(),
                                                        branch),
                                                callLimits()))
                .commit();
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
        // A call to an optional function the adapter does not serve is not made: without read-log
        // the build is asked for with no logs.
        final Build.Logs served =
                serves(ForgeContracts.BUILD.function("read-log").name()) ? logs : Build.Logs.NONE;
        final BuildAnswer answer =
                lent(
                        target.api(),
                        destination(target.api(), target.upstream()),
                        target.token(),
                        false,
                        http ->
                                new BuildClient(http)
                                        .build(
                                                new BuildRequest(
                                                        target.upstream(),
                                                        target.api(),
                                                        target.token(),
                                                        commit,
                                                        served.wire()),
                                                callLimits()));
        final Build answered;
        try {
            answered = ForgeMapper.build(answer);
        } catch (IllegalArgumentException ex) {
            // Not chained: what was refused may hold the adapter's text unscrubbed.
            throw new BuildReaderException(
                    executable()
                            + " answered something that is not a build: "
                            + AdapterText.shown(ex.getMessage(), target.token()));
        }
        if (served == logs) {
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

    @Override
    protected RuntimeException outcomeUnknown() {
        throw new UnsupportedOperationException("a build reader writes nothing");
    }

    @Override
    protected @Nullable RuntimeException contractRefusal(
            final String errorName, final Map<String, Object> said, final @Nullable String token) {
        final BuildRefused.Reason reason = BuildRefused.Reason.of(errorName);
        if (reason == null) {
            return null;
        }
        return new BuildRefused(
                reason,
                AdapterText.shown(said.getOrDefault("detail", ""), token),
                retryAfter(said));
    }

    /**
     * Returns when asking again can succeed, as a refusal says it.
     *
     * @param said The refusal's members.
     * @return Seconds; 0 when it does not say.
     * @throws BuildReaderException When it says something that is no whole number.
     */
    static long retryAfter(final Map<String, ?> said) {
        final Object given = said.get("retryAfter");
        if (given == null) {
            return 0;
        }
        if (!(given instanceof Long seconds)) {
            throw new BuildReaderException("retryAfter is a whole number of seconds");
        }
        return seconds;
    }
}
