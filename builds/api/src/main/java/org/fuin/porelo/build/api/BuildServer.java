package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * The adapter's side: binds the socket, answers {@link AdapterProtocol#INTERFACE} with the
 * adapter's describe, and serves each service the describe names - {@link BuildProtocol#INTERFACE}
 * with a {@link BuildReader}, {@link ReviewProtocol#INTERFACE} when the reader is also a {@link
 * ReviewReader}, {@link DirectoryProtocol#INTERFACE} when it is also a {@link DirectoryReader},
 * {@link AdminProtocol#INTERFACE} when it is also an {@link AdminWriter} and {@link
 * IssuesProtocol#INTERFACE} when it is also an {@link IssuesReader}. An adapter that describes no
 * build service, such as an issue tracker's, is served without {@link BuildProtocol#INTERFACE}, and
 * its {@link BuildReader#head} and {@link BuildReader#build} are never called. A call needing a
 * function the describe does not name is answered {@code NotSupported} without calling the reader.
 */
public class BuildServer implements AutoCloseable {

    private final VarlinkServer server;

    /**
     * Checks the describe, binds the socket and registers the describe and every service it names.
     *
     * @param reader The adapter to serve.
     * @param socket Where to create the socket.
     * @throws AdapterRefused When the adapter's own describe is not one Porelo would accept.
     * @throws IllegalStateException When the describe names a service the reader does not
     *     implement, or names none.
     */
    public BuildServer(final BuildReader reader, final Path socket) {

        final AdapterDescription description = reader.describe().checked(ForgeContracts.KNOWN);
        if (description.services().isEmpty()) {
            throw new IllegalStateException(
                    "The adapter " + description.adapter() + " describes no service");
        }
        this.server =
                new VarlinkServer(socket, AdapterProtocol.INTERFACE)
                        .describedBy(idl(AdapterProtocol.INTERFACE));
        server.method("Describe", (parameters, replies) -> replies.last(description.asMap()));

        if (description.service(ForgeContracts.BUILD.name()).isPresent()) {
            server.serving(BuildProtocol.INTERFACE, idl(BuildProtocol.INTERFACE));

            server.method(
                    BuildProtocol.INTERFACE,
                    "Head",
                    (parameters, replies) -> {
                        final String branch = required(parameters, "branch");
                        final String commit =
                                answering(() -> reader.head(target(parameters), branch));
                        replies.last(Map.of("commit", commit));
                    });

            server.method(
                    BuildProtocol.INTERFACE,
                    "Build",
                    (parameters, replies) -> {
                        final String commit = required(parameters, "commit");
                        final Build.Logs logs = logs(parameters);
                        if (logs != Build.Logs.NONE) {
                            serving(description, ForgeContracts.BUILD.name(), "read-log");
                        }
                        replies.last(
                                answering(() -> reader.build(target(parameters), commit, logs))
                                        .asMap());
                    });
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
        if (description.service(ForgeContracts.ISSUES.name()).isPresent()) {
            if (!(reader instanceof IssuesReader issues)) {
                throw new IllegalStateException(
                        "The adapter "
                                + description.adapter()
                                + " describes an issues service it does not implement");
            }
            IssuesMethods.register(server, issues, description);
        }
    }

    /**
     * Answers {@code NotSupported} for a function the describe leaves out, before any call.
     *
     * @param description The adapter's describe.
     * @param service The service's name.
     * @param function The function the call needs.
     */
    static void serving(
            final AdapterDescription description, final String service, final String function) {
        if (!description.serves(service, function)) {
            throw notSupported(service, function);
        }
    }

    /**
     * Returns the contract's error for a function not served.
     *
     * @param service The service's name.
     * @param function The function.
     * @return The error to throw.
     */
    static VarlinkException notSupported(final String service, final String function) {
        final ServiceContract contract =
                ServiceContract.named(ForgeContracts.KNOWN, service)
                        .orElseThrow(() -> new IllegalArgumentException(service));
        return new VarlinkException(
                contract.method(FunctionNotSupported.ERROR), Map.of("function", function));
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
            throw notSupported(ForgeContracts.BUILD.name(), ex.function());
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
