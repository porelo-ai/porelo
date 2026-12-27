package org.fuin.porelo.app.base;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.agent.api.ProviderDirectory;
import org.fuin.porelo.agent.api.RefusedDeclaration;
import org.fuin.porelo.agent.api.UserInformation;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.app.account.RecordLoan;
import org.fuin.porelo.supervisor.UnixUpstream;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * A service a task's credential is for, when it is not a model provider: a forge, a search
 * endpoint, an MCP server.
 *
 * <p><strong>A second kind, not a widened provider.</strong> A provider is which models it serves
 * and in which wire format; a forge or a search endpoint has no wire format in that sense, and
 * widening the provider would leave half its fields meaningless for half its instances. Decided
 * 2026-09-09. What the two share is how a key reaches the service - the header, the prefix, or the
 * URL parameter - and that is all a destination declares beside where it is.
 *
 * <p>A provider is then one kind of destination: a credential may name a provider, and it is
 * reached as the provider declares.
 *
 * @param name Short name, and the key a project and a run name it by.
 * @param label Human-readable name.
 * @param upstream Where requests go: https, or {@code unix:<path>} for an endpoint on this host
 *     that the gateway reaches over its socket - see {@link UnixUpstream}.
 * @param authHeader The header the key goes in.
 * @param authPrefix Text before the key in that header, for example {@code "Bearer "}.
 * @param authQuery The URL parameter the key goes in instead, or {@code null} for the header.
 * @param mcp Whether it is an MCP server ({@code kind: mcp}), which the gateway reads and which may
 *     take no key: its header is then empty.
 * @param loan What of a person's credential record is lent for it, for reading alone; {@code null}
 *     for a declared one, whose key is a vault entry.
 */
public record Destination(
        String name,
        String label,
        String upstream,
        String authHeader,
        String authPrefix,
        @Nullable String authQuery,
        boolean mcp,
        @Nullable RecordLoan loan) {

    /** What {@code kind} says of an MCP server, its only value. */
    private static final String MCP = "mcp";

    /** Where a package installs destination declarations. */
    public static final Path PACKAGED = Path.of("/usr/share/porelo/destinations");

    /**
     * Constructor.
     *
     * @param name Short name.
     * @param label Human-readable name.
     * @param upstream Where requests go.
     * @param authHeader The header the key goes in.
     * @param authPrefix Text before the key.
     * @param authQuery The URL parameter instead, or {@code null}.
     */
    public Destination(
            String name,
            String label,
            String upstream,
            String authHeader,
            String authPrefix,
            @Nullable String authQuery) {
        this(name, label, upstream, authHeader, authPrefix, authQuery, false);
    }

    /**
     * Constructor.
     *
     * @param name Short name.
     * @param label Human-readable name.
     * @param upstream Where requests go.
     * @param authHeader The header the key goes in.
     * @param authPrefix Text before the key.
     * @param authQuery The URL parameter instead, or {@code null}.
     * @param mcp Whether it is an MCP server.
     */
    public Destination(
            String name,
            String label,
            String upstream,
            String authHeader,
            String authPrefix,
            @Nullable String authQuery,
            boolean mcp) {
        this(name, label, upstream, authHeader, authPrefix, authQuery, mcp, null);
    }

    /**
     * Returns the destination of a loan of a person's credential record.
     *
     * @param loan The loan.
     * @return Its destination, whose key is the record's token.
     */
    public static Destination lent(RecordLoan loan) {
        return new Destination(
                loan.adapter(),
                loan.instance(),
                loan.destination(),
                "Authorization",
                "Bearer ",
                null,
                false,
                loan);
    }

    /**
     * Returns what a run or a project names it by, for a record or a line a person reads.
     *
     * @return The instance of a loan, else the name.
     */
    public String named() {
        return loan == null ? name : loan.instance();
    }

    /**
     * Constructor.
     *
     * @param name Short name.
     * @param label Human-readable name.
     * @param upstream Where requests go.
     * @param authHeader The header the key goes in.
     * @param authPrefix Text before the key.
     * @param authQuery The URL parameter instead, or {@code null}.
     * @param mcp Whether it is an MCP server.
     * @param loan What of a credential record is lent for it, or {@code null}.
     * @throws AddressRefused If the upstream holds user information.
     */
    public Destination {
        if (!name.matches("[a-z0-9][a-z0-9-]{0,30}")) {
            // The name becomes part of a variable's name and reaches command lines.
            throw new IllegalArgumentException(
                    "Invalid destination name '"
                            + name
                            + "', expected lower-case letters, digits and hyphens");
        }
        if (UserInformation.in(upstream)) {
            throw new AddressRefused(name, holdsUserInformation(name));
        }
        if (mcp && UnixUpstream.is(upstream)) {
            throw new IllegalArgumentException(
                    "Destination '" + name + "' is an MCP server, which is reached over https");
        }
        if (UnixUpstream.is(upstream)) {
            // Its form wherever it is read; where it is, against the person's runtime directory,
            // in reachableUnder, since a declaration is read without one.
            named(name, () -> UnixUpstream.path(upstream));
        } else if (!isHttps(parsed(name, upstream))) {
            // A key sent in the clear is a key given away, whatever the broker does before it.
            throw new IllegalArgumentException(
                    "Destination '" + name + "' must be reached over https");
        }
        if (authHeader.isBlank() && !mcp) {
            throw new IllegalArgumentException(
                    "Destination '" + name + "' names no header for its key");
        }
    }

    /**
     * Says whether requests to it carry a key; only an MCP server may take none.
     *
     * @return Whether it takes one.
     */
    public boolean takesKey() {
        return !authHeader.isBlank() || authQuery != null;
    }

    /**
     * A destination is refused because its address holds user information.
     *
     * <p>Its message never repeats the address. It carries the name, so that a refused file can be
     * named and keeps its name.
     */
    public static final class AddressRefused extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        /** The destination's name as declared. */
        private final String name;

        /**
         * Constructor.
         *
         * @param name The destination's name as declared, {@code ""} when it declares none.
         * @param message What is wrong and what to do, without the address.
         */
        AddressRefused(String name, String message) {
            super(message);
            this.name = name;
        }

        /**
         * Returns the destination's name.
         *
         * @return The name as declared, {@code ""} when it declares none.
         */
        public String name() {
            return name;
        }
    }

    private static String holdsUserInformation(String name) {
        return "Destination '"
                + name
                + "': its upstream holds a user name or password, which is kept unencrypted; leave"
                + " it out and store the credential in the vault";
    }

    /**
     * Returns the socket an endpoint on this host is reached over.
     *
     * @return The socket, or {@code null} for an https destination.
     */
    public @Nullable Path socket() {
        return UnixUpstream.is(upstream) ? UnixUpstream.path(upstream) : null;
    }

    /**
     * Refuses a {@code unix:} destination whose socket is not directly in the person's own {@code
     * $XDG_RUNTIME_DIR/porelo/mcp}, or passes a symbolic link; an https destination is taken as it
     * is.
     *
     * @param runtime The person's runtime directory, {@code $XDG_RUNTIME_DIR/porelo}.
     * @return This destination.
     * @throws UnixUpstream.Refused If it is refused, with the reason.
     */
    public Destination reachableUnder(Path runtime) {
        if (UnixUpstream.is(upstream)) {
            named(name, () -> UnixUpstream.checked(upstream, runtime));
        }
        return this;
    }

    /** Runs a check, naming the destination in its refusal. */
    private static void named(String name, java.util.function.Supplier<Path> check) {
        try {
            check.get();
        } catch (UnixUpstream.Refused refused) {
            throw new UnixUpstream.Refused(
                    refused.reason(), "Destination '" + name + "': " + refused.getMessage());
        }
    }

    private static boolean isHttps(URI uri) {
        return uri.getHost() != null && "https".equals(uri.getScheme());
    }

    private static URI parsed(String name, String upstream) {
        try {
            return URI.create(upstream);
        } catch (IllegalArgumentException ex) {
            // Neither the address nor the parser's words, which repeat it: it may hold a password.
            throw new IllegalArgumentException(
                    "Destination '" + name + "': its upstream is not a URL");
        }
    }

    /**
     * Returns the host the broker talks to, or the socket of an endpoint on this host.
     *
     * @return The host, or the socket's path.
     */
    public String host() {
        final Path socket = socket();
        if (socket != null) {
            return socket.toString();
        }
        return java.util.Objects.requireNonNull(URI.create(upstream).getHost());
    }

    /**
     * Returns a provider as the destination it also is, for a credential of the given kind.
     *
     * @param provider The provider.
     * @param credentialType The credential's kind.
     * @return The destination.
     */
    public static Destination of(ProviderDefinition provider, String credentialType) {
        return new Destination(
                provider.name(),
                provider.label(),
                provider.upstream(),
                provider.authHeaderFor(credentialType),
                provider.authPrefixFor(credentialType),
                provider.authQueryFor(credentialType));
    }

    /**
     * Reads a destination's declaration.
     *
     * @param reader The YAML.
     * @param origin Where it came from, for messages.
     * @return The destination.
     * @throws AddressRefused If its upstream holds user information, whatever else is wrong with
     *     it.
     * @throws IllegalArgumentException If it declares no valid destination.
     */
    public static Destination read(Reader reader, String origin) {
        final LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        final Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor(options)).load(reader);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(
                    "Cannot parse " + origin + ": " + ex.getMessage(), ex);
        }
        if (!(loaded instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException(origin + " is empty or is not a YAML mapping");
        }
        final String name = text(root, "name");
        final String upstream = text(root, "upstream");
        if (upstream != null && UserInformation.in(upstream)) {
            // Before anything else, so a file with a second fault is reported and keeps its name.
            final String declared = name == null ? "" : name;
            throw new AddressRefused(declared, origin + ": " + holdsUserInformation(declared));
        }
        if (name == null || upstream == null) {
            throw new IllegalArgumentException(origin + ": 'name' and 'upstream' are required");
        }
        final String label = text(root, "label");
        final String header = text(root, "auth_header");
        final String prefix = text(root, "auth_prefix");
        final String query = text(root, "auth_query");
        final String kind = text(root, "kind");
        if (kind != null && !MCP.equals(kind)) {
            throw new IllegalArgumentException(
                    origin + ": 'kind' is mcp or left out, for any other service");
        }
        final boolean keyless = kind != null && header == null && query == null;
        if (keyless && prefix != null) {
            throw new IllegalArgumentException(
                    origin
                            + ": 'auth_prefix' stands before a key, and neither 'auth_header' nor"
                            + " 'auth_query' says where the key goes");
        }
        try {
            return new Destination(
                    name,
                    label == null ? name : label,
                    upstream,
                    header != null ? header : keyless ? "" : "Authorization",
                    prefix == null ? "" : prefix,
                    query,
                    kind != null);
        } catch (UnixUpstream.Refused refused) {
            // Kept named, so a reader can tell why without parsing the sentence.
            throw new UnixUpstream.Refused(refused.reason(), origin + ": " + refused.getMessage());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(origin + ": " + ex.getMessage(), ex);
        }
    }

    private static @Nullable String text(Map<?, ?> root, String key) {
        final Object value = root.get(key);
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value);
    }

    private static List<Path> files(Path location) {
        if (!Files.isDirectory(location)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(location)) {
            return new ArrayList<>(
                    entries.filter(Files::isRegularFile)
                            .filter(path -> path.getFileName().toString().endsWith(".yaml"))
                            .sorted()
                            .toList());
        } catch (IOException ex) {
            return List.of();
        }
    }

    /**
     * A declared destination and where it was found.
     *
     * @param destination The destination.
     * @param file The file that declares it.
     * @param packaged Whether a package installed it, which a person cannot edit or remove here - a
     *     file of their own under the same name takes its place instead.
     * @param inForce Whether it is the one its name stands for, not one another file shadows.
     */
    public record Declared(Destination destination, Path file, boolean packaged, boolean inForce) {}

    /**
     * What one reading of a user's and the packaged destinations found.
     *
     * @param declared Every valid declaration, the user's own first.
     * @param refused The declarations refused because their address holds user information.
     */
    public record Found(List<Declared> declared, List<RefusedDeclaration> refused) {

        /**
         * Returns the destination each name stands for.
         *
         * @return By name.
         */
        public Map<String, Destination> inForce() {
            final Map<String, Destination> named = new LinkedHashMap<>();
            for (final Declared each : declared) {
                if (each.inForce()) {
                    named.put(each.destination().name(), each.destination());
                }
            }
            return named;
        }

        /**
         * Resolves what a credential names: a declared destination, or a provider as the
         * destination it is. A name whose destination file is refused resolves to nothing, never to
         * a provider of that name.
         *
         * @param name What the credential names.
         * @param providers The declared providers.
         * @param credentialType The credential's kind, for a provider's header.
         * @return The destination, or {@code null} when nothing usable by that name is declared.
         */
        public @Nullable Destination resolve(
                String name, ProviderDirectory.Found providers, @Nullable String credentialType) {
            final Destination named = inForce().get(name);
            if (named != null || isRefused(name)) {
                return named;
            }
            final ProviderDefinition provider = providers.providers().get(name);
            return provider == null
                    ? null
                    : of(
                            provider,
                            credentialType == null
                                    ? AgentDefinition.DEFAULT_TOKEN_KEY
                                    : credentialType);
        }

        /**
         * Says why a name resolves to nothing although a file declares it.
         *
         * @param name What the credential names.
         * @param providers The declared providers.
         * @return That the file is refused and what to run, or {@code null} when the name resolves
         *     or nothing declares it.
         */
        public @Nullable String refusal(String name, ProviderDirectory.Found providers) {
            if (inForce().containsKey(name)) {
                return null;
            }
            return isRefused(name)
                    ? "the file that declares the destination '"
                            + name
                            + "' is refused, since its address holds a user name or password;"
                            + " 'porelo doctor' names it"
                    : providers.refusal(name);
        }

        /**
         * Says why a name stands under the wrong key of a project file: an MCP server is named
         * under {@code mcp_servers} alone, and nothing else is.
         *
         * @param credentials Each credential's name with what it is for.
         * @param mcpServers Each MCP server's name with its destination.
         * @param providers The declared providers.
         * @return The name, a newline and why; {@code null} when each stands where it belongs or is
         *     not declared here.
         */
        public @Nullable String misplaced(
                Map<String, String> credentials,
                Map<String, String> mcpServers,
                ProviderDirectory.Found providers) {
            for (final Map.Entry<String, String> named : credentials.entrySet()) {
                final Destination destination = resolve(named.getValue(), providers, null);
                if (destination != null && destination.mcp()) {
                    return named.getKey()
                            + "\n'credentials."
                            + named.getKey()
                            + "' is for '"
                            + named.getValue()
                            + "', which is an MCP server; the project file names it under"
                            + " 'mcp_servers'";
                }
            }
            for (final Map.Entry<String, String> named : mcpServers.entrySet()) {
                final Destination destination = resolve(named.getValue(), providers, null);
                if (destination != null && !destination.mcp()) {
                    return named.getKey()
                            + "\n'mcp_servers."
                            + named.getKey()
                            + "' is for '"
                            + named.getValue()
                            + "', which is no MCP server: its declaration does not say 'kind: mcp'";
                }
            }
            return null;
        }

        private boolean isRefused(String name) {
            return refused.stream().anyMatch(each -> each.name().equals(name));
        }
    }

    /**
     * Reads every declaration for one user once, their own before the packaged ones.
     *
     * <p>A file refused for the user information in its address keeps its name from the packaged
     * ones: a stored key is never sent to another address because the person's own file is refused.
     * A valid file of their own is in force.
     *
     * @param dataHome The user's data directory, {@code $XDG_DATA_HOME/porelo}.
     * @return The valid declarations and the refused ones; other unreadable files are left out.
     */
    public static Found found(Path dataHome) {
        final List<Declared> declared = new ArrayList<>();
        final List<RefusedDeclaration> refused = new ArrayList<>();
        final Set<String> taken = new HashSet<>();
        read(dataHome.resolve("destinations"), false, taken, declared, refused);
        refused.forEach(each -> taken.add(each.name()));
        read(AccountPaths.packaged(PACKAGED), true, taken, declared, refused);
        return new Found(List.copyOf(declared), List.copyOf(refused));
    }

    private static void read(
            Path location,
            boolean packaged,
            Set<String> taken,
            List<Declared> declared,
            List<RefusedDeclaration> refused) {
        for (final Path file : files(location)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                final Destination destination = read(reader, file.toString());
                declared.add(
                        new Declared(destination, file, packaged, taken.add(destination.name())));
            } catch (AddressRefused ex) {
                refused.add(new RefusedDeclaration(ex.name(), file, packaged));
            } catch (IOException | IllegalArgumentException ex) {
                // One unreadable declaration hides itself, never the others.
            }
        }
    }

    /**
     * Returns the declaration as a destination file holds it.
     *
     * @return YAML.
     */
    public String yaml() {
        final StringBuilder out = new StringBuilder();
        out.append("name: ").append(name).append('\n');
        out.append("label: ").append(quoted(label)).append('\n');
        out.append("upstream: ").append(upstream).append('\n');
        if (mcp) {
            out.append("kind: ").append(MCP).append('\n');
        }
        if (!authHeader.isBlank()) {
            out.append("auth_header: ").append(quoted(authHeader)).append('\n');
            out.append("auth_prefix: ").append(quoted(authPrefix)).append('\n');
        }
        if (authQuery != null) {
            out.append("auth_query: ").append(quoted(authQuery)).append('\n');
        }
        return out.toString();
    }

    private static String quoted(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /**
     * Writes a destination into the user's own directory, where it takes the place of a packaged
     * one of the same name.
     *
     * @param dataHome The user's data directory.
     * @param destination What to write.
     * @return The file written.
     * @throws IOException If it cannot be written.
     */
    public static Path write(Path dataHome, Destination destination) throws IOException {
        final Path directory = Directories.create(dataHome.resolve("destinations"));
        final Path file = directory.resolve(destination.name() + ".yaml");
        final Path staged = directory.resolve("." + destination.name() + ".yaml.tmp");
        Files.writeString(staged, destination.yaml(), StandardCharsets.UTF_8);
        Files.move(
                staged,
                file,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        return file;
    }

    /**
     * Removes the user's own declaration of a destination: the valid one, or else one refused for
     * the user information in its address.
     *
     * @param dataHome The user's data directory.
     * @param name The destination, as the file declares it.
     * @return The file removed, or {@code null} when the user declares none by that name.
     * @throws IOException If it cannot be removed.
     */
    public static @Nullable Path remove(Path dataHome, String name) throws IOException {
        final Found found = found(dataHome);
        final Path file =
                Stream.concat(
                                found.declared().stream()
                                        .filter(each -> !each.packaged())
                                        .filter(each -> each.destination().name().equals(name))
                                        .map(Declared::file),
                                found.refused().stream()
                                        .filter(each -> !each.packaged())
                                        .filter(each -> each.name().equals(name))
                                        .map(RefusedDeclaration::file))
                        .findFirst()
                        .orElse(null);
        if (file != null) {
            Files.delete(file);
        }
        return file;
    }

    /**
     * Reads a declaration from text, for tests and for a declaration handed over whole.
     *
     * @param yaml The YAML.
     * @return The destination.
     */
    static Destination parse(String yaml) {
        return read(new StringReader(yaml), "text");
    }
}
