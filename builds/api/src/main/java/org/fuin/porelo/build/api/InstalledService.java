package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * One installed adapter, started for one service: found in Porelo's catalog of installed adapters
 * by the service it offers, started on an owner-only socket, checked only for naming that service,
 * asked, and started again at the next question once its process has ended.
 *
 * <p>One question at a time on its one connection: a caller that asks while another's {@link #call}
 * or {@link #callMore} is out waits until that call has its answer or has failed, and is then
 * asked, on an adapter started again when the call before ended it, as it does while no {@link
 * Line} was opened. The wait has no limit of its own, since the call it waits for is bounded by its
 * own limit; {@link #close()} does not wait, and a caller still waiting then is refused. A caller
 * whose questions must not wait for each other opens a {@link Line} for each row of them ({@link
 * #line()}); from then on a call that breaks off ends its own connection, not the adapter.
 *
 * <p>Lookup: of the usable adapters in the catalog whose describe names the service, the one named
 * by {@code implementation} is taken; with none named, the only one is taken. Refused, before
 * anything starts, with a {@link BuildReaderException}: no usable adapter offers the service (the
 * message names the service and any refused adapter with its refusal); several offer it and none is
 * named (the message lists them, sorted by name, and says to name one); the named one is not
 * installed, is refused, or does not offer the service.
 *
 * <p>Check: the describe passes the catalog's check ({@link AdapterDescription#checkedFor}) and
 * names the service. Nothing else: whether the adapter serves the caller's forge, instance or
 * contract version is the subclass's check, made on {@link #description()} in its constructor; a
 * subclass that refuses there calls {@link #close()} first.
 *
 * <p>The token: each call lends it in that call's parameters ({@link #parameters}) and names it
 * beside them; every message this class or its subclass builds from an adapter's answer has it
 * scrubbed. The last 16 distinct tokens lent are remembered while the adapter runs, and beside them
 * those of questions under way or broken off, only so that each of them in a line the adapter
 * writes reaches the caller's log as {@code [token]}. A call lending a token to a service whose
 * describe names no credential kind {@code token} is refused before it is sent.
 */
public abstract class InstalledService implements AutoCloseable {

    private final String service;

    private final String implementation;

    private final Path executable;

    private final AdapterProcess process;

    private final @Nullable Path ownDirectory;

    private volatile @Nullable AdapterDescription description;

    /**
     * Finds, starts and checks the adapter in the given catalog.
     *
     * @param service The service's name, as describes give it ("directory", "transport").
     * @param implementation The adapter's name, or {@code null} to take the only one offering the
     *     service.
     * @param catalog Where the installed adapters are found.
     * @param socket Where the adapter creates its socket; in an owner-only directory.
     * @param limits The factors the start, call and end limits follow.
     * @throws BuildReaderException When the lookup refuses, the adapter does not start, or its
     *     describe does not name the service.
     */
    protected InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits) {
        this(service, implementation, catalog, socket, limits, null, ForgeContracts.HELD);
    }

    /** Starts with the contracts held by the caller, used by contract compatibility tests. */
    InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final List<ServiceContract> known) {
        this(service, implementation, catalog, socket, limits, null, List.copyOf(known));
    }

    /**
     * Finds, starts and checks the adapter in the running account's catalog ({@link
     * AdapterDirectory#account()}), on a socket in a fresh owner-only directory removed at {@link
     * #close()}.
     *
     * @param service The service's name.
     * @param implementation The adapter's name, or {@code null}.
     * @param limits The factors its limits follow.
     * @throws BuildReaderException As the full constructor.
     */
    protected InstalledService(
            final String service,
            final @Nullable String implementation,
            final LimitFactors limits) {
        this(service, implementation, AdapterDirectory.account(), limits, privateDirectory());
    }

    private InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final LimitFactors limits,
            final Path directory) {
        this(
                service,
                implementation,
                catalog,
                directory.resolve("adapter.sock"),
                limits,
                directory,
                ForgeContracts.HELD);
    }

    private InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final @Nullable Path ownDirectory,
            final List<ServiceContract> known) {
        this.service = Objects.requireNonNull(service, "service");
        this.ownDirectory = ownDirectory;
        try {
            final AdapterDirectory.Found taken =
                    lookup(
                            service,
                            implementation,
                            catalog,
                            InstalledBuildReader.readyLimit(limits),
                            known);
            this.implementation = taken.name();
            this.executable = taken.executable();
            final Duration ready = InstalledBuildReader.readyLimit(limits);
            this.process =
                    new AdapterProcess(
                            taken.executable(),
                            socket,
                            limits,
                            client ->
                                    this.description =
                                            AdapterHandshake.named(
                                                    client,
                                                    taken.executable(),
                                                    taken.name(),
                                                    service,
                                                    ready,
                                                    known));
        } catch (RuntimeException ex) {
            remove(ownDirectory);
            throw ex;
        }
    }

    /**
     * Returns the adapters of a catalog that offer a service, usable or refused, without starting
     * any: what the lookup chooses from, for a caller that lists them.
     *
     * @param service The service's name.
     * @param catalog The catalog.
     * @param wait How long one adapter may take to describe itself.
     * @return The adapters sorted by name; a refused one carries its refusal.
     */
    public static List<AdapterDirectory.Found> offering(
            final String service, final AdapterDirectory catalog, final Duration wait) {
        return AdapterDirectory.serving(catalog.all(wait), service, ForgeContracts.HELD);
    }

    /**
     * Returns the adapter's executable, for a message that names it.
     *
     * @return The path found in the catalog.
     */
    final Path executable() {
        return executable;
    }

    /**
     * Returns the service's name.
     *
     * @return The name, as asked.
     */
    public final String service() {
        return service;
    }

    /**
     * Returns the name of the adapter taken.
     *
     * @return The adapter's name.
     */
    public final String implementation() {
        return implementation;
    }

    /**
     * Returns the adapter's describe.
     *
     * @return The describe as it answered at its last start, checked as {@link
     *     AdapterDescription#checkedFor} says.
     */
    public final AdapterDescription description() {
        return Objects.requireNonNull(description, "described at its start");
    }

    /**
     * Tells whether the adapter serves a function of the service.
     *
     * @param function The function, as the service's contract spells it.
     * @return Whether the describe names it for this service.
     */
    public final boolean serves(final String function) {
        return description().serves(service, function);
    }

    /** Ends the adapter's process and removes its socket. */
    @Override
    public final void close() {
        process.close();
        remove(ownDirectory);
    }

    /**
     * Returns the parameters a call that may lend a token starts with.
     *
     * @param api The instance's API address the call is about.
     * @param token The lent token, or {@code null} for none.
     * @return {@code api}, and {@code token} when one is lent; a mutable map the caller adds to.
     */
    protected static Map<String, Object> parameters(
            final String api, final @Nullable String token) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("api", api);
        if (token != null) {
            parameters.put("token", token);
        }
        return parameters;
    }

    /**
     * Returns a method's name on the wire for a call, refusing it before anything is sent when the
     * describe names no function of the contract covering it: the function is read from the
     * contract, never restated by the caller.
     *
     * @param contract The service's contract.
     * @param method The method's short name.
     * @return The method's name on the wire.
     * @throws FunctionNotSupported Naming the function the call needs.
     */
    protected final String requireCall(final ServiceContract contract, final String method) {
        return description().requireCall(contract, method);
    }

    /**
     * Refuses a function the describe does not name, before anything is sent.
     *
     * @param function The function.
     * @throws FunctionNotSupported When it is not named.
     */
    protected final void requireServes(final String function) {
        description().requireServes(service, function);
    }

    /**
     * Asks once, starting the adapter again first when its process has ended. A write is sent once:
     * a call cut off, or a connection broken with the request out, is {@link #outcomeUnknown()} to
     * the caller.
     *
     * @param method The fully qualified method.
     * @param parameters Its parameters, the lent token among them when there is one.
     * @param token The lent token, so that it is scrubbed from every message, or {@code null}.
     * @param write Whether the call changes something outside.
     * @return The answer's parameters.
     * @throws AdapterRefused {@code CREDENTIAL_KIND_REFUSED} when a token is lent to a service that
     *     takes no credential kind {@code token}; nothing is sent.
     * @throws FunctionNotSupported When the adapter answers its contract's {@code NotSupported}.
     * @throws BuildReaderException When it does not answer in time, fails, or answers out of its
     *     shape; the message names the adapter's executable, never the token.
     */
    protected final Map<String, Object> call(
            final String method,
            final Map<String, Object> parameters,
            final @Nullable String token,
            final boolean write) {
        return call(process.first(), method, parameters, token, write);
    }

    /**
     * Asks once with {@code more}, for an answer the adapter sends in parts, starting the adapter
     * again first when its process has ended. A write is sent once, as {@link #call} sends it.
     *
     * <p>At most {@code mostReplies} replies are taken: at a reply beyond them reading stops and
     * the adapter's process is ended, or the connection alone once a {@link Line} was opened, since
     * the rest of the stream is left unread on it; the next call starts or connects again. For a
     * write, that, a reply that does not come in time and a connection broken with the request out
     * are {@link #outcomeUnknown()}, since the adapter may have acted; an error the adapter named
     * is its refusal, as for a read.
     *
     * @param method The fully qualified method.
     * @param parameters Its parameters, the lent token among them, at the top or nested, when there
     *     is one.
     * @param token The lent token, or {@code null}: checked against the describe, scrubbed from
     *     every message, and kept out of what the adapter writes to the log. A token in {@code
     *     parameters} that is not named here is neither checked nor scrubbed.
     * @param write Whether the call changes something outside.
     * @param eachReply How long each reply may take, counted again after each one; the first
     *     counted from sending the call.
     * @param mostReplies The most replies taken; at least 1.
     * @return Every reply's parameters in the order they came, the last the one that said no more
     *     follow.
     * @throws IllegalArgumentException When {@code mostReplies} is below 1; nothing is sent.
     * @throws AdapterRefused {@code CREDENTIAL_KIND_REFUSED} when a token is lent to a service that
     *     takes no credential kind {@code token}; nothing is sent.
     * @throws FunctionNotSupported When the adapter answers its contract's {@code NotSupported}.
     * @throws BuildReaderException For a read, when a reply does not come in time, more replies
     *     come than {@code mostReplies}, the call fails, or the adapter answers out of its shape;
     *     the message names the adapter's executable, never the token.
     * @throws RuntimeException {@link #outcomeUnknown()}'s exception for a write, when a reply does
     *     not come in time, more replies come than {@code mostReplies}, or the connection breaks.
     */
    protected final List<Map<String, Object>> callMore(
            final String method,
            final Map<String, Object> parameters,
            final @Nullable String token,
            final boolean write,
            final Duration eachReply,
            final int mostReplies) {
        return callMore(
                process.first(), method, parameters, token, write, eachReply, null, mostReplies);
    }

    /**
     * Opens a line of its own to the adapter's one process, for questions that must not wait for
     * those of others. Nothing is sent: the line connects at its first question.
     *
     * <p>From then on a question that breaks off, on this line, another or the service's own {@link
     * #call} and {@link #callMore}, closes the connection it was asked on only and leaves the
     * process and the other lines whole.
     *
     * @return The line; {@link #close()} of this service closes it too.
     */
    protected final Line line() {
        return new Line(this, process.line());
    }

    /**
     * A connection of its own to the adapter's one process. It asks one question at a time, a
     * second caller waiting for the first; questions on different lines do not wait for each other.
     *
     * <p>At its first question, and at the next one after a break, the line connects and asks the
     * adapter's describe. An adapter that does not answer it within the start limit is ended and
     * started again, and questions under way on other lines then fail, a write among them as {@link
     * #outcomeUnknown()}.
     *
     * <p>A question breaks off when its answer does not come in time, has too many replies, cannot
     * be read, or its line is closed. <b>The adapter may go on working on it</b>, beside the line's
     * next question too: the adapter has to bound its own calls and keep apart those that must not
     * run together, and a write repeated after {@link #outcomeUnknown()} may be made twice.
     */
    public static final class Line implements AutoCloseable {

        private final InstalledService service;

        private final AdapterProcess.Line line;

        private Line(final InstalledService service, final AdapterProcess.Line line) {
            this.service = service;
            this.line = line;
        }

        /**
         * Asks once on this line, as {@link InstalledService#call} asks.
         *
         * @param method The fully qualified method.
         * @param parameters Its parameters, the lent token among them when there is one.
         * @param token The lent token, so that it is scrubbed from every message, or {@code null}.
         * @param write Whether the call changes something outside.
         * @return The answer's parameters.
         * @throws AdapterRefused As {@link InstalledService#call}.
         * @throws FunctionNotSupported As {@link InstalledService#call}.
         * @throws BuildReaderException As {@link InstalledService#call}; for a write too when it
         *     was never sent, since the line was closed or the adapter could not be reached.
         * @throws RuntimeException {@link #outcomeUnknown()}'s exception for a write whose answer
         *     did not come.
         */
        public Map<String, Object> call(
                final String method,
                final Map<String, Object> parameters,
                final @Nullable String token,
                final boolean write) {
            return service.call(line, method, parameters, token, write);
        }

        /**
         * Asks once on this line with {@code more}, as {@link InstalledService#callMore} asks, with
         * a limit for the whole answer beside the one for each reply.
         *
         * @param method The fully qualified method.
         * @param parameters Its parameters, as {@link InstalledService#callMore} takes them.
         * @param token The lent token, or {@code null}, as {@link InstalledService#callMore} takes
         *     it.
         * @param write Whether the call changes something outside.
         * @param eachReply How long each reply may take, counted again after each one.
         * @param total How long the replies may take together, counted from sending the call, or
         *     {@code null} for no limit. It is looked at when a reply comes, the last one too, so
         *     the call ends at the latest one {@code eachReply} after it, as one not answered in
         *     time.
         * @param mostReplies The most replies taken; at least 1.
         * @return Every reply's parameters in the order they came.
         * @throws IllegalArgumentException When {@code mostReplies} is below 1 or {@code total} is
         *     not positive; nothing is sent.
         * @throws AdapterRefused As {@link InstalledService#callMore}.
         * @throws FunctionNotSupported As {@link InstalledService#callMore}.
         * @throws BuildReaderException As {@link InstalledService#callMore}; for a write too when
         *     it was never sent, since the line was closed or the adapter could not be reached.
         * @throws RuntimeException {@link #outcomeUnknown()}'s exception for a write whose answer
         *     did not come whole.
         */
        public List<Map<String, Object>> callMore(
                final String method,
                final Map<String, Object> parameters,
                final @Nullable String token,
                final boolean write,
                final Duration eachReply,
                final @Nullable Duration total,
                final int mostReplies) {
            return service.callMore(
                    line, method, parameters, token, write, eachReply, total, mostReplies);
        }

        /**
         * Closes this line's connection alone, without waiting. A question under way on it breaks
         * off; a later one is refused with a {@link BuildReaderException} before it is sent.
         */
        @Override
        public void close() {
            line.close();
        }
    }

    private Map<String, Object> call(
            final AdapterProcess.Line line,
            final String method,
            final Map<String, Object> parameters,
            final @Nullable String token,
            final boolean write) {
        return asked(token, write, () -> line.call(method, parameters, token));
    }

    private List<Map<String, Object>> callMore(
            final AdapterProcess.Line line,
            final String method,
            final Map<String, Object> parameters,
            final @Nullable String token,
            final boolean write,
            final Duration eachReply,
            final @Nullable Duration total,
            final int mostReplies) {
        if (mostReplies < 1) {
            throw new IllegalArgumentException(
                    "At least one reply must be taken, not " + mostReplies);
        }
        if (total != null && !total.isPositive()) {
            throw new IllegalArgumentException("The whole answer needs time, not " + total);
        }
        return asked(
                token,
                write,
                () -> line.callMore(method, parameters, token, eachReply, total, mostReplies));
    }

    /** Checks the token, asks, and gives a question that failed the shape its caller is told. */
    private <T> T asked(
            final @Nullable String token, final boolean write, final Supplier<T> question) {
        if (token != null) {
            description().requireTakes(service, "token");
        }
        try {
            return question.get();
        } catch (AdapterProcess.TooManyReplies ex) {
            if (write) {
                throw outcomeUnknown();
            }
            throw new BuildReaderException(executable + " " + ex.getMessage(), ex);
        } catch (VarlinkTimeoutException ex) {
            if (write) {
                throw outcomeUnknown();
            }
            throw new BuildReaderException(
                    executable
                            + " did not answer within "
                            + AdapterProcess.seconds(ex.getDeadline()),
                    ex);
        } catch (VarlinkException ex) {
            if (write && ex.getErrorName() == null) {
                throw outcomeUnknown();
            }
            throw refusal(ex, token);
        }
    }

    /**
     * Returns what a write whose answer never came is thrown as.
     *
     * @return The exception.
     */
    protected abstract RuntimeException outcomeUnknown();

    /**
     * Returns the contract's refusal for an error the adapter answered, or {@code null} when the
     * error is none of the contract's; any text it carries on is passed through {@link
     * AdapterText#shown(Object, String)} first.
     *
     * @param errorName The error's fully qualified name.
     * @param said Its parameters.
     * @param token The token lent for the call, or {@code null}.
     * @return The refusal, or {@code null}.
     * @throws BuildReaderException For an error of the contract out of its shape.
     */
    protected abstract @Nullable RuntimeException contractRefusal(
            String errorName, Map<String, Object> said, @Nullable String token);

    private RuntimeException refusal(final VarlinkException ex, final @Nullable String token) {
        final Map<String, Object> said = ex.getParameters() == null ? Map.of() : ex.getParameters();
        final String name = ex.getErrorName();
        if (name != null) {
            if (name.endsWith("." + FunctionNotSupported.ERROR)) {
                return new FunctionNotSupported(
                        implementation, service, AdapterText.shown(said.get("function"), token));
            }
            try {
                final RuntimeException refused = contractRefusal(name, said, token);
                if (refused != null) {
                    return refused;
                }
            } catch (BuildReaderException malformed) {
                return new BuildReaderException(
                        executable
                                + " answered "
                                + name
                                + " out of its shape: "
                                + malformed.getMessage());
            }
        }
        return new BuildReaderException(
                executable
                        + " failed: "
                        + AdapterText.shown(
                                name == null ? ex.getMessage() : name + " " + said, token));
    }

    private static AdapterDirectory.Found lookup(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Duration wait,
            final List<ServiceContract> known) {
        if (implementation != null) {
            // Only the named adapter is asked; the others in the catalog are not started.
            return named(service, implementation, catalog, wait, known);
        }
        final List<AdapterDirectory.Found> offering =
                AdapterDirectory.serving(catalog.all(wait), service, known);
        final List<AdapterDirectory.Found> usable = new ArrayList<>();
        final List<AdapterDirectory.Found> refused = new ArrayList<>();
        for (final AdapterDirectory.Found each : offering) {
            (each.usable() ? usable : refused).add(each);
        }
        if (usable.size() == 1) {
            return usable.get(0);
        }
        if (usable.isEmpty()) {
            throw new BuildReaderException(
                    "No installed adapter offers the " + service + " service" + refusals(refused));
        }
        throw new BuildReaderException(
                "Several installed adapters offer the "
                        + service
                        + " service: "
                        + usable.stream()
                                .map(AdapterDirectory.Found::name)
                                .collect(Collectors.joining(", "))
                        + ". Name the one to use.");
    }

    private static AdapterDirectory.Found named(
            final String service,
            final String implementation,
            final AdapterDirectory catalog,
            final Duration wait,
            final List<ServiceContract> known) {
        final java.util.Optional<Path> executable = catalog.executable(implementation);
        if (executable.isEmpty()) {
            throw new BuildReaderException(
                    "The adapter " + implementation + " is not installed or is refused");
        }
        for (final AdapterDirectory.Found each : catalog.one(implementation, wait)) {
            final List<AdapterDirectory.Found> offering =
                    AdapterDirectory.serving(List.of(each), service, known);
            if (offering.isEmpty()) {
                throw new BuildReaderException(
                        "The adapter " + implementation + " offers no " + service + " service");
            }
            if (!offering.get(0).usable()) {
                throw new BuildReaderException(
                        "The adapter "
                                + implementation
                                + " is refused: "
                                + offering.get(0).refusal());
            }
            return offering.get(0);
        }
        throw new BuildReaderException(
                "The adapter " + implementation + " is not installed or is refused");
    }

    private static String refusals(final List<AdapterDirectory.Found> refused) {
        return refused.isEmpty()
                ? ""
                : ", and refused: "
                        + refused.stream()
                                .map(each -> each.name() + " (" + each.refusal() + ")")
                                .collect(Collectors.joining("; "));
    }

    private static Path privateDirectory() {
        try {
            return Files.createTempDirectory(
                    "porelo-service-",
                    java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot create a private directory", ex);
        }
    }

    private static void remove(final @Nullable Path directory) {
        if (directory == null) {
            return;
        }
        try (java.util.stream.Stream<Path> entries = Files.list(directory)) {
            for (final Path each : (Iterable<Path>) entries::iterator) {
                Files.deleteIfExists(each);
            }
            Files.deleteIfExists(directory);
        } catch (IOException ex) {
            // The directory is this adapter's alone and holds nothing but its socket.
        }
    }
}
