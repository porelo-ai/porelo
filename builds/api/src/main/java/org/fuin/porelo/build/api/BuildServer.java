package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import org.fuin.porelo.contracts.adapter.adapter.AdapterContract;
import org.fuin.porelo.contracts.adapter.admin.AdminContract;
import org.fuin.porelo.contracts.adapter.admin.AdminRoutes;
import org.fuin.porelo.contracts.adapter.build.BuildContract;
import org.fuin.porelo.contracts.adapter.build.BuildRoutes;
import org.fuin.porelo.contracts.adapter.directory.DirectoryContract;
import org.fuin.porelo.contracts.adapter.directory.DirectoryRoutes;
import org.fuin.porelo.contracts.adapter.review.ReviewContract;
import org.fuin.porelo.contracts.adapter.review.ReviewRoutes;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.ErrorKind;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.ContractFunctions;
import org.fuin.porelo.wire.adapter.DescribedCalls;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * The adapter's side: binds the socket, answers {@code Describe} with the adapter's describe, and
 * serves each service the describe names: Porelo's own, for which the reader is also a {@link
 * ReviewReader}, a {@link DirectoryReader} or an {@link AdminWriter}, and every {@link
 * ExtraService}. Every call is answered to the socket's owner alone. A call whose function the
 * describe does not name is answered {@code NotSupported} without calling what serves it.
 */
public class BuildServer implements AutoCloseable {

    /** Porelo's own contracts on an adapter's socket, the describe's among them. */
    private static final List<Contract> OWN =
            List.of(
                    AdapterContract.CONTRACT,
                    ReviewContract.CONTRACT,
                    BuildContract.CONTRACT,
                    DirectoryContract.CONTRACT,
                    AdminContract.CONTRACT);

    /** The first letters a service's name takes the article "an" before. */
    private static final String AN = "aeiou";

    private final HttpServer server;

    /**
     * Checks the describe against Porelo's contracts, binds the socket and serves the describe and
     * every service it names, with no service beyond Porelo's own.
     *
     * @param reader The adapter to serve.
     * @param socket Where to create the socket.
     * @throws AdapterRefused When the adapter's own describe is not one Porelo would accept.
     * @throws IllegalStateException When the describe names a service the reader does not
     *     implement, or names none.
     * @throws UncheckedIOException When the socket cannot be created.
     */
    public BuildServer(final BuildReader reader, final Path socket) {
        this(reader, socket, List.of());
    }

    /**
     * Checks the describe against Porelo's contracts and the extra ones, binds the socket, and
     * serves the describe, every one of Porelo's services it names, and every extra service it
     * names.
     *
     * @param reader The adapter.
     * @param socket Where to create the socket.
     * @param extra The services served beyond Porelo's own; empty for none.
     * @throws AdapterRefused When the describe is not one Porelo would accept, or names an extra
     *     service at another version than its contract has.
     * @throws IllegalArgumentException When an extra contract takes the service or contract name of
     *     one of Porelo's or of another extra one.
     * @throws IllegalStateException When the describe names no service or one that is not served,
     *     or the routes of an extra service are of another contract than it names.
     * @throws UncheckedIOException When the socket cannot be created.
     */
    public BuildServer(
            final BuildReader reader, final Path socket, final List<ExtraService> extra) {
        this(reader, socket, extra, UnaryOperator.identity());
    }

    /**
     * As {@link #BuildServer(BuildReader, Path, List)}, with something around each call of every
     * service, the extra ones among them.
     *
     * @param reader The adapter.
     * @param socket Where to create the socket.
     * @param extra The services served beyond Porelo's own; empty for none.
     * @param around Gives a service's routes with what stands around each call, such as a span.
     */
    public BuildServer(
            final BuildReader reader,
            final Path socket,
            final List<ExtraService> extra,
            final UnaryOperator<ContractRoutes> around) {
        final HttpServer.Settings settings = settings(reader, socket, extra, around);
        try {
            this.server = HttpServer.bind(settings);
        } catch (IOException ex) {
            throw new UncheckedIOException(
                    "Cannot serve on " + socket + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Returns the adapter's describe, checked against Porelo's contracts and the extra services',
     * without serving any.
     *
     * @param reader The adapter.
     * @param extra The extra services.
     * @return The describe.
     * @throws AdapterRefused As the constructor.
     * @throws IllegalArgumentException As the constructor.
     */
    static AdapterDescription described(final BuildReader reader, final List<ExtraService> extra) {
        return described(reader, byContract(extra));
    }

    private static AdapterDescription described(
            final BuildReader reader, final Map<Contract, ExtraService> extra) {
        final List<Contract> held = new ArrayList<>(ForgeContracts.KNOWN);
        held.addAll(extra.keySet());
        final AdapterDescription description = reader.describe().checked(held);
        for (final Contract contract : extra.keySet()) {
            // A caller takes an older minor; what is served here is one version, so it is named.
            description
                    .service(contract.service())
                    .filter(service -> service.minor() != contract.minor())
                    .ifPresent(
                            service -> {
                                throw new AdapterRefused(
                                        AdapterRefused.Reason.VERSION_UNKNOWN,
                                        "The adapter "
                                                + description.adapter()
                                                + " describes its "
                                                + service.name()
                                                + " service as "
                                                + service.contract()
                                                + " "
                                                + service.version()
                                                + "."
                                                + service.minor()
                                                + " and serves "
                                                + contract.contract()
                                                + " "
                                                + contract.version());
                            });
        }
        return description;
    }

    /**
     * Returns what is served: the describe, and each service it names.
     *
     * @param reader The adapter.
     * @param socket Where to create the socket.
     * @param extra The extra services.
     * @param around Gives a service's routes with what stands around each call.
     * @return The server's settings, each call held to the functions the describe names.
     */
    static HttpServer.Settings settings(
            final BuildReader reader,
            final Path socket,
            final List<ExtraService> extra,
            final UnaryOperator<ContractRoutes> around) {
        final Map<Contract, ExtraService> extras = byContract(extra);
        final AdapterDescription description = described(reader, extras);
        return AdapterHttp.serving(
                socket,
                description,
                routes(reader, description, extras).stream().map(around).toList());
    }

    /** Returns the routes of each service the describe names. */
    private static List<ContractRoutes> routes(
            final BuildReader reader,
            final AdapterDescription description,
            final Map<Contract, ExtraService> extras) {
        if (description.services().isEmpty()) {
            throw new IllegalStateException(
                    "The adapter " + description.adapter() + " describes no service");
        }
        final Map<String, ContractRoutes> services = new LinkedHashMap<>();
        put(
                services,
                BuildRoutes.of(
                        new BuildAnswers(reader, description),
                        BuildServer::owner,
                        DescribedCalls.guard(
                                BuildContract.CONTRACT,
                                description,
                                org.fuin.porelo.contracts.adapter.build.NotSupported::new)));
        if (reader instanceof ReviewReader review) {
            put(
                    services,
                    ReviewRoutes.of(
                            new ReviewAnswers(review, description),
                            BuildServer::owner,
                            DescribedCalls.guard(
                                    ReviewContract.CONTRACT,
                                    description,
                                    org.fuin.porelo.contracts.adapter.review.NotSupported::new)));
        }
        if (reader instanceof DirectoryReader directory) {
            put(
                    services,
                    DirectoryRoutes.of(
                            new DirectoryAnswers(directory),
                            BuildServer::owner,
                            DescribedCalls.guard(
                                    DirectoryContract.CONTRACT,
                                    description,
                                    org.fuin.porelo.contracts.adapter.directory.NotSupported
                                            ::new)));
        }
        if (reader instanceof AdminWriter admin) {
            put(
                    services,
                    AdminRoutes.of(
                            new AdminAnswers(admin),
                            BuildServer::owner,
                            DescribedCalls.guard(
                                    AdminContract.CONTRACT,
                                    description,
                                    org.fuin.porelo.contracts.adapter.admin.NotSupported::new)));
        }
        extras.forEach(
                (contract, service) -> {
                    if (description.service(contract.service()).isPresent()) {
                        put(services, heldTo(routes(contract, service, description), description));
                    }
                });

        final List<ContractRoutes> served = new ArrayList<>();
        for (final AdapterDescription.Service each : description.services()) {
            final ContractRoutes found = services.get(each.name());
            if (found == null) {
                throw new IllegalStateException(
                        "The adapter "
                                + description.adapter()
                                + (AN.indexOf(each.name().charAt(0)) < 0
                                        ? " describes a "
                                        : " describes an ")
                                + each.name()
                                + " service it does not implement");
            }
            served.add(found);
        }
        return List.copyOf(served);
    }

    private static void put(
            final Map<String, ContractRoutes> services, final ContractRoutes routes) {
        services.put(routes.contract().service(), routes);
    }

    private static ContractRoutes routes(
            final Contract contract,
            final ExtraService service,
            final AdapterDescription description) {
        final ContractRoutes routes =
                Objects.requireNonNull(
                        service.routes(description), "an extra service returns its routes");
        if (!routes.contract().equals(contract)) {
            throw new IllegalStateException(
                    "The extra service "
                            + contract.service()
                            + " names the contract "
                            + contract.contract()
                            + " "
                            + contract.version()
                            + " and has routes of "
                            + routes.contract().contract()
                            + " "
                            + routes.contract().version());
        }
        return routes;
    }

    /** Every call is answered to the socket's owner alone. */
    private static Allowed owner(final ContractOperation operation) {
        return Allowed.OWNER;
    }

    /**
     * Answers {@code NotSupported} for a function of an extra service the describe leaves out,
     * before any handler, so an adapter that does not guard its routes itself is held to it too.
     */
    private static ContractRoutes heldTo(
            final ContractRoutes routes, final AdapterDescription description) {
        final Contract contract = routes.contract();
        return routes.wrapped(
                (route, handler) -> {
                    final List<Function> covering =
                            ContractFunctions.covering(contract, route.operation().call());
                    final boolean served =
                            covering.stream()
                                    .anyMatch(
                                            each ->
                                                    description.serves(
                                                            contract.service(), each.name()));
                    return (call, answers) -> {
                        if (!served) {
                            throw notSupported(covering.getFirst().name());
                        }
                        try {
                            handler.handle(call, answers);
                        } catch (FunctionNotSupported ex) {
                            throw notSupported(ex.function());
                        }
                    };
                });
    }

    /**
     * Returns the extra services by the contract each names, asked once.
     *
     * @throws IllegalArgumentException When a service or contract name is taken already.
     */
    private static Map<Contract, ExtraService> byContract(final List<ExtraService> extra) {
        final List<Contract> taken = new ArrayList<>(OWN);
        final Map<Contract, ExtraService> found = new LinkedHashMap<>();
        for (final ExtraService each : extra) {
            final Contract contract = each.contract();
            for (final Contract other : taken) {
                if (other.service().equals(contract.service())
                        || other.contract().equals(contract.contract())) {
                    throw new IllegalArgumentException(
                            "The extra service "
                                    + contract.service()
                                    + " ("
                                    + contract.contract()
                                    + ") has the name of a service already served");
                }
            }
            taken.add(contract);
            found.put(contract, each);
        }
        return found;
    }

    /**
     * The error of a call needing a function the adapter does not serve, as every contract has it.
     */
    private static ContractException notSupported(final String function) {
        return new ContractException(
                FunctionNotSupported.ERROR,
                ErrorKind.NOT_SUPPORTED.status(),
                Map.of("function", function));
    }

    /**
     * Returns the socket path.
     *
     * @return Path Porelo connects to.
     */
    public Path socketPath() {
        return server.socket();
    }

    /** Serves until the process is stopped. */
    public void serve() {
        server.run();
    }

    @Override
    public void close() {
        server.close();
    }
}
