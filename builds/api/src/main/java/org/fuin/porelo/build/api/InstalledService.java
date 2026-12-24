package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * One installed adapter, started for one service: found in Porelo's catalog of installed adapters
 * by the service it offers, started on an owner-only socket, checked only for naming that service,
 * asked, and started again at the next question once its process has ended.
 *
 * <p>One question at a time on its one connection: a caller that asks while another's {@link
 * #asked} is out waits until that question has its answer or has failed, and is then asked, on an
 * adapter started again when the question before ended it, as it does while no {@link Line} was
 * opened. The wait has no limit of its own, since a question sets its own; {@link #close()} does
 * not wait, and a caller still waiting then is refused. A caller whose questions must not wait for
 * each other opens a {@link Line} for each row of them ({@link #line()}); from then on a question
 * that breaks off ends its own connection, not the adapter.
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
 * <p>The token: each question lends it in its request and names it beside it; every message this
 * class or its subclass builds from an adapter's answer has it scrubbed. The last 16 distinct
 * tokens lent are remembered while the adapter runs, and beside them those of questions under way
 * or broken off, only so that each of them in a line the adapter writes reaches the caller's log as
 * {@code [token]}. A call lending a token to a service whose describe names no credential kind
 * {@code token} is refused before it is sent.
 *
 * <p>The forge readers of this package lend a token through {@link #lent}, the one place that
 * checks and holds where it goes; {@link #asked} and a {@link Line} hold nothing.
 */
public abstract class InstalledService implements AutoCloseable {

    /**
     * The most bytes of a request to an adapter, and of one answer or one event of it, never of a
     * whole stream: what a question names as the largest answer in its limits.
     */
    public static final int LARGEST_ANSWER = AdapterHttp.LARGEST;

    /**
     * One question, asked on the kept connection a line hands it: one call of a generated client.
     *
     * @param <T> What it gives.
     */
    @FunctionalInterface
    public interface Question<T> {

        /**
         * Asks. The limits of the call are the question's own: for each answer, for the whole
         * stream and for the most answers, with {@link InstalledService#LARGEST_ANSWER} as the
         * largest one.
         *
         * @param client The connection, for this question alone; it is not kept or closed.
         * @return What the answer says.
         * @throws CallFailedException When no whole answer came, as the client throws it.
         */
        T ask(HttpClient client) throws CallFailedException;
    }

    private final String service;

    private final String implementation;

    private final Path executable;

    private final AdapterProcess process;

    private final @Nullable Path ownDirectory;

    private final Limits callLimits;

    /** What holds an address while a token is lent to it; {@code null} when nothing does. */
    private final @Nullable Lending lending;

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
        this(
                service,
                implementation,
                catalog,
                socket,
                limits,
                null,
                ForgeContracts.HELD,
                null,
                null);
    }

    /**
     * Finds, starts and checks the adapter in the given catalog, every call to it traced.
     *
     * @param service The service's name.
     * @param implementation The adapter's name, or {@code null}.
     * @param catalog Where the installed adapters are found.
     * @param socket Where the adapter creates its socket; in an owner-only directory.
     * @param limits The factors the start, call and end limits follow.
     * @param tracer Asked at each call, and gives the trace the adapter's spans continue.
     * @throws BuildReaderException As without a tracer.
     */
    protected InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final ClientTracer tracer) {
        this(
                service,
                implementation,
                catalog,
                socket,
                limits,
                null,
                ForgeContracts.HELD,
                null,
                Objects.requireNonNull(tracer, "tracer"));
    }

    /**
     * Starts a forge reader with what holds each address its token is lent to.
     *
     * @param known The contracts held: {@link ForgeContracts#HELD}, or a compatibility test's own.
     * @param lending What holds the address of each call that lends a token; {@code null} to refuse
     *     every plain http address.
     */
    InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final List<Contract> known,
            final @Nullable Lending lending) {
        this(
                service,
                implementation,
                catalog,
                socket,
                limits,
                null,
                List.copyOf(known),
                lending,
                null);
    }

    /** As with what holds each address, every call traced. */
    InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final ClientTracer tracer,
            final Lending lending) {
        this(
                service,
                implementation,
                catalog,
                socket,
                limits,
                null,
                ForgeContracts.HELD,
                lending,
                Objects.requireNonNull(tracer, "tracer"));
    }

    /** As {@link #InstalledService(String, String, LimitFactors)}, with what holds each address. */
    InstalledService(
            final String service,
            final @Nullable String implementation,
            final LimitFactors limits,
            final Lending lending) {
        this(
                service,
                implementation,
                AdapterDirectory.account(),
                limits,
                privateDirectory(),
                lending,
                null);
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
        this(
                service,
                implementation,
                AdapterDirectory.account(),
                limits,
                privateDirectory(),
                null,
                null);
    }

    /**
     * Finds, starts and checks the adapter in the running account's catalog, every call to it
     * traced.
     *
     * @param service The service's name.
     * @param implementation The adapter's name, or {@code null}.
     * @param limits The factors its limits follow.
     * @param tracer Asked at each call, and gives the trace the adapter's spans continue.
     * @throws BuildReaderException As the full constructor.
     */
    protected InstalledService(
            final String service,
            final @Nullable String implementation,
            final LimitFactors limits,
            final ClientTracer tracer) {
        this(
                service,
                implementation,
                AdapterDirectory.account(),
                limits,
                privateDirectory(),
                null,
                Objects.requireNonNull(tracer, "tracer"));
    }

    private InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final LimitFactors limits,
            final Path directory,
            final @Nullable Lending lending,
            final @Nullable ClientTracer tracer) {
        this(
                service,
                implementation,
                catalog,
                directory.resolve("adapter.sock"),
                limits,
                directory,
                ForgeContracts.HELD,
                lending,
                tracer);
    }

    private InstalledService(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final @Nullable Path ownDirectory,
            final List<Contract> known,
            final @Nullable Lending lending,
            final @Nullable ClientTracer tracer) {
        this.lending = lending;
        this.service = Objects.requireNonNull(service, "service");
        this.ownDirectory = ownDirectory;
        this.callLimits = AdapterHttp.within(InstalledBuildReader.callLimit(limits));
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
                            tracer,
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
     * Refuses a call before anything is sent when the describe names no function of the contract
     * covering it: the function is read from the contract, never restated by the caller.
     *
     * @param contract The service's contract.
     * @param operation The call.
     * @throws FunctionNotSupported Naming the function the call needs.
     */
    protected final void requireCall(final Contract contract, final ContractOperation operation) {
        description().requireCall(contract, operation.call());
    }

    /**
     * Returns the limits of one call of Porelo's own services.
     *
     * @return How long its answer may take, and how large it may be.
     */
    final Limits callLimits() {
        return callLimits;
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
     * Asks one question on the service's own connection, as {@link Line#asked} asks on a line's.
     *
     * @param <T> What the question gives.
     * @param token The lent token, or {@code null}.
     * @param write Whether the call changes something outside.
     * @param question The question.
     * @return What it gave.
     */
    protected final <T> T asked(
            final @Nullable String token, final boolean write, final Question<T> question) {
        return asked(process.first(), token, write, question);
    }

    /**
     * Asks a forge reader's question, every address its token goes to held from before anything is
     * sent until the answer came or the call failed. Without a {@link Lending} no plain http
     * address is asked at all, so a caller that forgets it is refused rather than lending unheld.
     *
     * @param <T> What the question gives.
     * @param api The instance's address as lent; "" for the forge's public one.
     * @param destination The address the call names beside the instance, or {@code null}.
     * @param token The lent token, or {@code null}, which leaves nothing to hold.
     * @param write Whether the call changes something outside.
     * @param question The question.
     * @return What it gave.
     * @throws LendingRefused When an address may not be lent a token now; nothing is sent.
     * @throws IllegalArgumentException When the instance is no address a token may be lent for;
     *     nothing is sent.
     */
    final <T> T lent(
            final String api,
            final @Nullable String destination,
            final @Nullable String token,
            final boolean write,
            final Question<T> question) {
        final Lending holding = lending;
        if (holding == null) {
            requireNoPlainHttp(api);
            requireNoPlainHttp(destination);
        }
        if (token == null) {
            return asked(null, write, question);
        }
        requireLendable(api);
        if (holding == null) {
            return asked(token, write, question);
        }
        try (Lending.Held instance = Objects.requireNonNull(holding.hold(api));
                Lending.Held named =
                        destination == null
                                ? () -> {}
                                : Objects.requireNonNull(holding.hold(destination))) {
            return asked(token, write, question);
        }
    }

    private static void requireNoPlainHttp(final @Nullable String address) {
        if (address != null && plainHttp(address) != null) {
            throw new LendingRefused(
                    "nothing is asked over plain http: this adapter was started without what holds"
                            + " the host's own forge while a token is lent to it",
                    77);
        }
    }

    /**
     * Refuses, before the token goes out, a call lent for an instance that is neither the forge's
     * own public API, nor https, nor this machine's forge.
     *
     * @param api The instance's address as lent.
     */
    static void requireLendable(final String api) {
        if (!ReviewAddress.isLendable(api)) {
            throw new IllegalArgumentException(
                    "a token is lent only to an https instance or at http://127.0.0.1:<port>");
        }
    }

    /**
     * Returns the repository's own address where the instance is named by none: with an empty API
     * the token goes to the host the repository lies at.
     *
     * @param api The instance's address as lent.
     * @param repository The repository's address.
     * @return The repository's address over plain http, or {@code null} when the instance is named
     *     or the repository lies elsewhere, where nothing is held.
     */
    static @Nullable String destination(final String api, final String repository) {
        return api.isEmpty() ? plainHttp(repository) : null;
    }

    /**
     * Returns an address a call names beside the instance when it is over plain http, the only kind
     * that must be held.
     *
     * @param address The address.
     * @return The address, or {@code null} for any other.
     */
    static @Nullable String plainHttp(final String address) {
        return ReviewAddress.isWeb(address) && !ReviewAddress.isSecure(address) ? address : null;
    }

    /**
     * Opens a line of its own to the adapter's one process, for questions that must not wait for
     * those of others. Nothing is sent: the line connects at its first question.
     *
     * <p>From then on a question that breaks off, on this line, another or the service's own
     * connection ({@link #asked}), closes the connection it was asked on only and leaves the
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
     * <p>A question breaks off when its answer does not come in time, has too many parts, cannot be
     * read, or its line is closed. <b>The adapter may go on working on it</b>, beside the line's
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
         * Asks one question on this line, starting the adapter again first when its process has
         * ended. A question is asked once and never repeated.
         *
         * @param <T> What the question gives.
         * @param token The lent token, or {@code null}: checked against the describe before the
         *     question runs, scrubbed from every text of a failure, and kept out of what the
         *     adapter writes to the log. A token in the question's request that is not named here
         *     is neither checked nor scrubbed.
         * @param write Whether the call changes something outside.
         * @param question The question.
         * @return What it gave.
         * @throws AdapterRefused {@code CREDENTIAL_KIND_REFUSED} when a token is lent to a service
         *     that takes no credential kind {@code token}; the question does not run.
         * @throws FunctionNotSupported When the adapter answers {@code NotSupported} and names the
         *     function.
         * @throws BuildReaderException When nothing of the call was sent, for a write too, since
         *     the line was closed or the adapter could not be reached; and for a read when no whole
         *     answer came, or one that cannot be read or is no error of the contract. The message
         *     names the adapter's executable, never the token, and no cause is passed on.
         * @throws RuntimeException {@link #contractRefusal}'s refusal for an error of the contract;
         *     {@link #outcomeUnknown()}'s exception for a write that was sent and has no whole
         *     answer, one that cannot be read, or an error that is none of the contract's.
         */
        public <T> T asked(
                final @Nullable String token, final boolean write, final Question<T> question) {
            return service.asked(line, token, write, question);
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

    /** Checks the token, asks, and gives a question that failed the shape its caller is told. */
    private <T> T asked(
            final AdapterProcess.Line line,
            final @Nullable String token,
            final boolean write,
            final Question<T> question) {
        if (token != null) {
            description().requireTakes(service, "token");
        }
        final AskedFailures failures =
                new AskedFailures(
                        executable,
                        implementation,
                        service,
                        this::contractRefusal,
                        this::outcomeUnknown);
        try {
            return line.asked(token, question);
        } catch (ContractException ex) {
            throw failures.refused(ex, token, write);
        } catch (CallFailedException ex) {
            throw failures.unanswered(ex, token, write);
        } catch (AdapterProcess.QuestionBroke ex) {
            throw failures.unreadable(ex.thrown(), token, write);
        } catch (BuildReaderException ex) {
            // Never asked, so a write did nothing either.
            throw new BuildReaderException(
                    AdapterText.scrubbed(String.valueOf(ex.getMessage()), token), ex.unanswered());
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
     * @param errorName The error's name in the contract, such as {@code RateLimited}.
     * @param said Its parameters, the token already scrubbed and those that are {@code null} left
     *     out.
     * @param token The token lent for the call, or {@code null}.
     * @return The refusal, or {@code null}.
     * @throws BuildReaderException For an error of the contract out of its shape.
     */
    protected abstract @Nullable RuntimeException contractRefusal(
            String errorName, Map<String, Object> said, @Nullable String token);

    private static AdapterDirectory.Found lookup(
            final String service,
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Duration wait,
            final List<Contract> known) {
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
            final List<Contract> known) {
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
