package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.ContractMethods;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * The adapter's side: binds the socket, answers {@link AdapterProtocol#INTERFACE} with the
 * adapter's describe, and serves each service the describe names - {@link BuildProtocol#INTERFACE}
 * with a {@link BuildReader}, {@link ReviewProtocol#INTERFACE} when the reader is also a {@link
 * ReviewReader}, {@link DirectoryProtocol#INTERFACE} when it is also a {@link DirectoryReader},
 * {@link AdminProtocol#INTERFACE} when it is also an {@link AdminWriter}, and every {@link
 * ExtraService} the describe names. An adapter that describes no build service is served without
 * {@link BuildProtocol#INTERFACE}, and its {@link BuildReader#head} and {@link BuildReader#build}
 * are never called. A call needing a function the describe does not name is answered {@code
 * NotSupported} without calling the reader.
 */
public class BuildServer implements AutoCloseable {

    private final VarlinkServer server;

    /**
     * Checks the describe against Porelo's contracts, binds the socket and registers the describe
     * and every service it names, with no service beyond Porelo's own.
     *
     * @param reader The adapter to serve.
     * @param socket Where to create the socket.
     * @throws AdapterRefused When the adapter's own describe is not one Porelo would accept.
     * @throws IllegalStateException When the describe names a service the reader does not
     *     implement, or names none.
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
     * @throws AdapterRefused When the describe is not one Porelo would accept.
     * @throws IllegalArgumentException When an extra contract takes the name of one of Porelo's or
     *     of another extra one.
     * @throws IllegalStateException When the describe names none of the services, or one of
     *     Porelo's the reader does not implement.
     */
    public BuildServer(
            final BuildReader reader, final Path socket, final List<ExtraService> extra) {

        final AdapterDescription description = reader.describe().checked(contracts(extra));
        if (description.services().isEmpty()) {
            throw new IllegalStateException(
                    "The adapter " + description.adapter() + " describes no service");
        }
        this.server =
                new VarlinkServer(socket, AdapterProtocol.INTERFACE)
                        .describedBy(idl(AdapterProtocol.INTERFACE));
        server.method(
                "Describe",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(description.asMap()));

        if (description.service(ForgeContracts.BUILD.name()).isPresent()) {
            ContractMethods.of(ForgeContracts.BUILD)
                    .handle(
                            "Head",
                            (caller, parameters, replies) -> {
                                final String branch = required(parameters, "branch");
                                final String commit =
                                        answering(() -> reader.head(target(parameters), branch));
                                replies.last(Map.of("commit", commit));
                            })
                    .handle(
                            "Build",
                            (caller, parameters, replies) -> {
                                final String commit = required(parameters, "commit");
                                final Build.Logs logs = logs(parameters);
                                if (logs != Build.Logs.NONE) {
                                    serving(
                                            description,
                                            ForgeContracts.BUILD,
                                            ForgeContracts.BUILD.functionNamed("read-log"));
                                }
                                replies.last(
                                        answering(
                                                        () ->
                                                                reader.build(
                                                                        target(parameters),
                                                                        commit,
                                                                        logs))
                                                .asMap());
                            })
                    .register(server, idl(BuildProtocol.INTERFACE), description);
        }

        if (description.service(ForgeContracts.REVIEW.name()).isPresent()) {
            if (!(reader instanceof ReviewReader review)) {
                throw new IllegalStateException(
                        "The adapter "
                                + description.adapter()
                                + " describes a review service it does not implement");
            }
            ReviewMethods.register(server, review, description);
        }
        if (description.service(ForgeContracts.DIRECTORY.name()).isPresent()) {
            if (!(reader instanceof DirectoryReader directory)) {
                throw new IllegalStateException(
                        "The adapter "
                                + description.adapter()
                                + " describes a directory service it does not implement");
            }
            DirectoryMethods.register(server, directory, description);
        }
        if (description.service(ForgeContracts.ADMIN.name()).isPresent()) {
            if (!(reader instanceof AdminWriter admin)) {
                throw new IllegalStateException(
                        "The adapter "
                                + description.adapter()
                                + " describes an admin service it does not implement");
            }
            AdminMethods.register(server, admin, description);
        }
        for (final ExtraService each : extra) {
            if (description.service(each.contract().name()).isPresent()) {
                server.serving(each.contract().varlinkInterface(), each.idl());
                each.register(server, description);
            }
        }
        for (final AdapterDescription.Service each : description.services()) {
            if (!ForgeContracts.KNOWN.stream().anyMatch(held -> held.name().equals(each.name()))
                    && extra.stream().noneMatch(one -> one.contract().name().equals(each.name()))) {
                throw new IllegalStateException(
                        "The adapter "
                                + description.adapter()
                                + " describes a "
                                + each.name()
                                + " service it does not implement");
            }
        }
    }

    /**
     * Returns the contracts a describe is held to: Porelo's own and the extra services'.
     *
     * @param extra The extra services.
     * @return Porelo's contracts followed by the extra ones.
     * @throws IllegalArgumentException When an extra contract takes the name of one of Porelo's or
     *     of another extra one.
     */
    static List<ServiceContract> contracts(final List<ExtraService> extra) {
        final List<ServiceContract> all = new ArrayList<>(ForgeContracts.KNOWN);
        for (final ExtraService each : extra) {
            final ServiceContract contract = each.contract();
            if (all.stream().anyMatch(held -> held.name().equals(contract.name()))) {
                throw new IllegalArgumentException(
                        "The extra service "
                                + contract.name()
                                + " has the name of a service already served");
            }
            all.add(contract);
        }
        return List.copyOf(all);
    }

    /**
     * Answers {@code NotSupported} for a function the describe leaves out, before any call.
     *
     * @param description The adapter's describe.
     * @param contract The service's contract.
     * @param function The function the call needs.
     * @throws VarlinkException The contract's {@code NotSupported} when the describe does not name
     *     the function.
     */
    public static void serving(
            final AdapterDescription description,
            final ServiceContract contract,
            final String function) {
        if (!description.serves(contract.name(), function)) {
            throw notSupported(contract, function);
        }
    }

    /**
     * Returns the contract's {@code NotSupported} for a function the describe leaves out.
     *
     * @param contract The service's contract.
     * @param function The function.
     * @return The error to throw from a method.
     */
    public static VarlinkException notSupported(
            final ServiceContract contract, final String function) {
        return ContractMethods.notSupported(contract, function);
    }

    /**
     * Returns the socket path.
     *
     * @return Path Porelo connects to.
     */
    public Path socketPath() {
        return server.socketPath();
    }

    /**
     * Returns the server its methods are registered on, for a test that reads which callers each
     * one answers.
     *
     * @return The server.
     */
    VarlinkServer varlink() {
        return server;
    }

    /**
     * Returns the registered methods for comparison with the published interface.
     *
     * @return Fully qualified names, including the standard service methods.
     */
    Set<String> methodNames() {
        return server.methodNames();
    }

    /** Serves until the process is stopped. */
    public void serve() {
        server.run();
    }

    @Override
    public void close() {
        server.close();
    }

    /**
     * Returns an interface's description, as the jar carries it.
     *
     * @param iface The interface's name.
     * @return The IDL.
     */
    static String idl(final String iface) {
        // The describe contract lies in the wire jar; a service's lies in this one.
        final Class<?> beside =
                AdapterProtocol.INTERFACE.equals(iface) ? AdapterProtocol.class : BuildServer.class;
        try (InputStream in = beside.getResourceAsStream(iface + ".varlink")) {
            if (in == null) {
                throw new IllegalStateException("The jar has no " + iface + ".varlink");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read " + iface + ".varlink", ex);
        }
    }

    /**
     * A refusal travels as the protocol's error of that name, so Porelo tells a rate limit from a
     * failed build.
     */
    private static <T> T answering(final java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (FunctionNotSupported ex) {
            throw notSupported(ForgeContracts.BUILD, ex.function());
        } catch (BuildRefused ex) {
            throw new VarlinkException(
                    BuildProtocol.error(ex.reason()),
                    Map.of(
                            "detail",
                            ex.detail(),
                            "retryAfter",
                            Long.valueOf(ex.retryAfterSeconds())));
        }
    }

    private static Target target(final Map<String, Object> parameters) {
        try {
            return new Target(
                    text(parameters.get("upstream")),
                    text(parameters.get("api")),
                    text(parameters.get("token")));
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter",
                    Map.of("parameter", String.valueOf(ex.getMessage())));
        }
    }

    /** Absent, it is "failure": a Porelo that does not say wants what every Porelo got before. */
    private static Build.Logs logs(final Map<String, Object> parameters) {
        try {
            return parameters.get("logs") == null
                    ? Build.Logs.FAILURE
                    : Build.Logs.of(text(parameters.get("logs")));
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "logs"));
        }
    }

    private static String required(final Map<String, Object> parameters, final String name) {
        final String value = text(parameters.get(name));
        if (value.isBlank()) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", name));
        }
        return value;
    }

    private static String text(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
