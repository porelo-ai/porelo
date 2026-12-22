package org.fuin.porelo.agent.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Reads a provider declaration into a {@link ProviderDefinition}.
 *
 * <p>Loaded as plain maps and mapped by hand, for the same reason as the agent reader: binding onto
 * records would need reflection metadata in a native image, and would let a declaration name any
 * class on the classpath.
 */
public final class ProviderDefinitionReader {

    private ProviderDefinitionReader() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads a declaration from a file.
     *
     * @param file The file.
     * @return The definition.
     * @throws AgentException If the file is missing or unusable.
     */
    public static ProviderDefinition fromFile(Path file) {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return read(reader, file.toString());
        } catch (IOException ex) {
            throw new AgentException("Cannot read " + file, ex);
        }
    }

    /**
     * Reads a declaration from a classpath resource.
     *
     * @param loader Loader of the module carrying the resource.
     * @param resource Resource path, for example {@code /providers/anthropic.yaml}.
     * @return The definition.
     * @throws AgentException If the resource is missing or unusable.
     */
    public static ProviderDefinition fromResource(Class<?> loader, String resource) {
        try (InputStream in = loader.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AgentException(
                        "No provider declaration at " + resource + " in " + loader.getName());
            }
            return read(new InputStreamReader(in, StandardCharsets.UTF_8), resource);
        } catch (IOException ex) {
            throw new AgentException("Cannot read " + resource, ex);
        }
    }

    /**
     * Reads a declaration.
     *
     * @param reader Source of the YAML.
     * @param origin Name used in error messages.
     * @return The definition.
     * @throws AddressRefused If its upstream holds user information, whatever else is wrong with
     *     it.
     * @throws AgentException If the content does not describe a usable provider.
     */
    public static ProviderDefinition read(Reader reader, String origin) {

        final LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);

        final Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor(options)).load(reader);
        } catch (RuntimeException ex) {
            throw new AgentException("Cannot parse " + origin + ": " + ex.getMessage(), ex);
        }
        if (!(loaded instanceof Map<?, ?> root)) {
            throw new AgentException(origin + " is empty or is not a YAML mapping");
        }

        if (UserInformation.in(String.valueOf(root.get("upstream")))) {
            // Before anything else, so a file with a second fault is reported and keeps its name.
            final String declared =
                    root.get("name") == null ? "" : String.valueOf(root.get("name"));
            throw new AddressRefused(
                    declared, origin + ": " + ProviderDefinition.holdsUserInformation(declared));
        }
        final String name = required(root, "name", origin);
        return new ProviderDefinition(
                name,
                root.get("label") == null ? name : String.valueOf(root.get("label")),
                required(root, "upstream", origin),
                // Ordered, because the dialect a provider declares first is the one it is, and that
                // is what an agent asking for 'native' gets.
                ordered(root.get("dialects"), origin),
                ordered(root.get("auth_header"), origin),
                ordered(root.get("auth_prefix"), origin),
                ordered(root.get("unbrokerable"), origin),
                ordered(root.get("token_env"), origin),
                ordered(root.get("auth_query"), origin),
                // What a person grants once, as everyone does: the kind of flow, its URLs and
                // scopes. The client id is not here; it is the agent's that signs in, in its own
                // definition.
                ordered(root.get("grant"), origin),
                // Header to the setting of the stored credential its value comes from: what a
                // provider wants on each request beside the token, such as an account's id.
                ordered(root.get("credential_headers"), origin),
                // Where and in which shape it lists its models to a key; absent, it lists none.
                models(root.get("models"), origin));
    }

    private static @Nullable ModelListing models(@Nullable Object value, String origin) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Map<?, ?> section)) {
            throw new AgentException(origin + ": 'models' must be a mapping");
        }
        final Map<String, Map<String, String>> headers = new LinkedHashMap<>();
        if (section.get("headers") != null) {
            if (!(section.get("headers") instanceof Map<?, ?> byType)) {
                throw new AgentException(origin + ": 'models.headers' must be a mapping");
            }
            byType.forEach(
                    (type, named) -> headers.put(String.valueOf(type), ordered(named, origin)));
        }
        try {
            return new ModelListing(
                    required(section, "path", origin),
                    ModelListing.Format.of(required(section, "format", origin), origin),
                    headers);
        } catch (AgentException ex) {
            throw ex.getMessage() != null && ex.getMessage().startsWith(origin)
                    ? ex
                    : new AgentException(origin + ": " + ex.getMessage());
        }
    }

    private static String required(Map<?, ?> section, String key, String origin) {
        final Object value = section.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new AgentException(origin + ": '" + key + "' is required");
        }
        return String.valueOf(value);
    }

    private static Map<String, String> ordered(@Nullable Object value, String origin) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> source)) {
            throw new AgentException(
                    origin + ": expected a mapping but found " + value.getClass().getSimpleName());
        }
        final Map<String, String> result = new LinkedHashMap<>();
        // Not Map.copyOf: that loses insertion order, and the first dialect is meaningful.
        source.forEach(
                (key, item) ->
                        result.put(String.valueOf(key), item == null ? "" : String.valueOf(item)));
        return result;
    }
}
