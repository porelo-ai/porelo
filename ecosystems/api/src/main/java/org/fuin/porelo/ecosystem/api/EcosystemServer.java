package org.fuin.porelo.ecosystem.api;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The plugin's side of {@link EcosystemProtocol#INTERFACE}: binds the socket and answers Porelo
 * with an {@link Ecosystem}.
 */
public class EcosystemServer implements AutoCloseable {

    private final VarlinkServer server;

    /**
     * Binds the socket and registers the protocol.
     *
     * @param ecosystem The plugin to serve.
     * @param socket Where to create the socket.
     */
    public EcosystemServer(final Ecosystem ecosystem, final Path socket) {

        final AdapterDescription description =
                ecosystem.describe().checked(EcosystemContracts.KNOWN);
        this.server =
                new VarlinkServer(socket, AdapterProtocol.INTERFACE)
                        .describedBy(idl(AdapterProtocol.class, AdapterProtocol.INTERFACE));

        server.method(
                "Describe",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(description.asMap()));
        server.serving(EcosystemProtocol.INTERFACE, idl());

        method(
                description,
                "detect",
                "Detect",
                (caller, parameters, replies) -> {
                    final Path directory = path(parameters, "directory");
                    final Path home = path(parameters, "home");
                    replies.last(answering(() -> ecosystem.detect(directory, home)).asMap());
                });

        method(
                description,
                "resolve",
                "Resolve",
                (caller, parameters, replies) -> {
                    final Path directory = path(parameters, "directory");
                    final Path home = path(parameters, "home");
                    final List<Finding> findings = findings(parameters);
                    final List<Finding> resolved =
                            answering(() -> ecosystem.resolve(directory, home, findings));
                    replies.last(
                            Map.of("findings", resolved.stream().map(Finding::asMap).toList()));
                });

        method(
                description,
                "offered-credentials",
                "OfferedCredentials",
                (caller, parameters, replies) -> {
                    final Path directory = path(parameters, "directory");
                    final Path home = path(parameters, "home");
                    final Offers offers =
                            answering(() -> ecosystem.offeredCredentials(directory, home));
                    replies.last(
                            Map.of(
                                    "offers",
                                    offers.offers().stream().map(Offer::asMap).toList(),
                                    "notOffered",
                                    offers.notOffered().stream().map(NotOffered::asMap).toList()));
                });

        method(
                description,
                "offered-secret",
                "OfferedSecret",
                (caller, parameters, replies) -> {
                    final Path directory = path(parameters, "directory");
                    final Path home = path(parameters, "home");
                    final String id = id(parameters);
                    final String value =
                            answering(() -> ecosystem.offeredSecret(directory, home, id));
                    replies.last(Map.of("value", value));
                });

        method(
                description,
                "configure",
                "Configure",
                (caller, parameters, replies) -> {
                    final List<Repository> repositories = repositories(parameters);
                    final Extension extension = extension(parameters);
                    final List<File> files =
                            answering(() -> ecosystem.configure(repositories, extension));
                    replies.last(Map.of("files", files.stream().map(File::asMap).toList()));
                });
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
     * Returns what {@code Describe} answers, which {@code describe} on the command line prints too.
     *
     * @param ecosystem The plugin.
     * @return The adapter's common describe answer.
     */
    static Map<String, Object> description(final Ecosystem ecosystem) {
        return ecosystem.describe().checked(EcosystemContracts.KNOWN).asMap();
    }

    /**
     * Returns the interface description, as the jar carries it.
     *
     * @return The IDL.
     */
    static String idl() {
        return idl(EcosystemServer.class, EcosystemProtocol.INTERFACE);
    }

    private static String idl(final Class<?> owner, final String iface) {
        try (InputStream in = owner.getResourceAsStream(iface + ".varlink")) {
            if (in == null) {
                throw new IllegalStateException("The jar has no " + iface + ".varlink");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read " + iface + ".varlink", ex);
        }
    }

    private void method(
            final AdapterDescription description,
            final String function,
            final String name,
            final VarlinkServer.Method method) {
        server.method(
                EcosystemProtocol.INTERFACE,
                name,
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    try {
                        description.requireServes(EcosystemContracts.BUILD_TOOL.name(), function);
                        method.call(caller, parameters, replies);
                    } catch (FunctionNotSupported ex) {
                        throw new VarlinkException(
                                EcosystemProtocol.NOT_SUPPORTED, Map.of("function", ex.function()));
                    }
                });
    }

    /** A refusal travels as the contract's error of that name, never as an empty answer. */
    private static <T> T answering(final Supplier<T> call) {
        try {
            return call.get();
        } catch (OfferGone ex) {
            throw new VarlinkException(EcosystemProtocol.OFFER_GONE, Map.of("id", ex.id()));
        } catch (EcosystemRefused ex) {
            throw new VarlinkException(
                    EcosystemProtocol.error(ex.reason()),
                    ex.reason() == EcosystemRefused.Reason.UNREADABLE
                            ? Map.of("detail", ex.detail())
                            : Map.of());
        }
    }

    private static Path path(final Map<String, Object> parameters, final String name) {
        try {
            return Path.of(Wire.required(parameters, name));
        } catch (IllegalArgumentException ex) {
            // InvalidPathException is one too: a name no path can hold.
            throw invalid(name);
        }
    }

    private static String id(final Map<String, Object> parameters) {
        try {
            return Wire.required(parameters, "id");
        } catch (IllegalArgumentException ex) {
            throw invalid("id");
        }
    }

    private static List<Finding> findings(final Map<String, Object> parameters) {
        try {
            return Wire.list(parameters, "findings", Finding::of);
        } catch (IllegalArgumentException ex) {
            throw invalid("findings");
        }
    }

    private static List<Repository> repositories(final Map<String, Object> parameters) {
        try {
            return Wire.list(parameters, "repositories", Repository::of);
        } catch (IllegalArgumentException ex) {
            throw invalid("repositories");
        }
    }

    private static Extension extension(final Map<String, Object> parameters) {
        try {
            return Extension.of(parameters);
        } catch (IllegalArgumentException ex) {
            throw invalid("extension");
        }
    }

    private static VarlinkException invalid(final String parameter) {
        return new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", parameter));
    }
}
