package org.fuin.porelo.core.credential;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * What credentials this machine has, and which one a destination gets.
 *
 * <p><strong>Readable with the vault shut</strong>, which is the whole reason it is a file of its
 * own. A machine that keeps its only record of a credential inside the encrypted thing cannot tell
 * <em>"a credential for this host is configured, unlock the vault"</em> from <em>"nothing is
 * configured, store one"</em> - and those two send a person to opposite places. Nothing secret is
 * in here: names, kinds, destinations, usernames.
 *
 * <p><strong>The longest match wins.</strong> A URL is normalised - {@code git@host:path} is {@code
 * ssh://host/path} - and the record whose instance prefix is the longest prefix of it is the one
 * used. That is how one credential covers a forge and another covers one group on it, without an
 * ordering rule nobody can remember.
 *
 * <p><strong>A missing file is not an error.</strong> A machine that has never needed one has none,
 * and callers fall back to what they did before.
 */
public final class CredentialRegistry {

    private final List<Credential> credentials;

    /**
     * Constructor with what was read.
     *
     * @param credentials The records.
     */
    public CredentialRegistry(final List<Credential> credentials) {
        this.credentials = List.copyOf(credentials);
    }

    /**
     * Reads the registry, or an empty one.
     *
     * @param file Where it lives, usually {@code ~/.config/porelo/credentials.yml}.
     * @return What it holds.
     * @throws CredentialException If the file is there and cannot be read as one.
     */
    public static CredentialRegistry read(final Path file) {
        if (!Files.isRegularFile(file)) {
            return new CredentialRegistry(List.of());
        }
        final Object loaded;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
        } catch (final IOException ex) {
            throw new CredentialException("cannot read " + file + ": " + ex.getMessage());
        } catch (final RuntimeException ex) {
            throw new CredentialException(file + " is not readable as YAML: " + ex.getMessage());
        }
        if (loaded == null) {
            return new CredentialRegistry(List.of());
        }
        if (!(loaded instanceof Map<?, ?> root)) {
            throw new CredentialException(file + " should hold a 'credentials:' list");
        }
        final Object list = root.get("credentials");
        if (list == null) {
            return new CredentialRegistry(List.of());
        }
        if (!(list instanceof List<?> entries)) {
            throw new CredentialException("'credentials:' in " + file + " should be a list");
        }
        final List<Credential> read = new ArrayList<>();
        for (final Object entry : entries) {
            if (!(entry instanceof Map<?, ?> fields)) {
                throw new CredentialException("every entry in " + file + " should be a mapping");
            }
            read.add(one(file, fields));
        }
        return new CredentialRegistry(read);
    }

    /** Reads one record from its public fields, refusing the old destination form. */
    public static Credential fromMap(final Map<?, ?> fields) {
        final Map<?, ?> instance = mapping(fields, "instance");
        final Map<?, ?> holder = mapping(fields, "holder");
        final Map<?, ?> scope = fields.get("exception") instanceof Map<?, ?> map ? map : null;
        final Map<?, ?> account = fields.get("account") instanceof Map<?, ?> map ? map : null;
        return new Credential(
                required(fields, "id"),
                new Credential.Instance(
                        required(instance, "adapter"),
                        required(instance, "address"),
                        text(instance, "path")),
                scope == null
                        ? null
                        : new Credential.Scope(
                                required(scope, "service"), strings(scope.get("functions"))),
                new Credential.Holder(required(holder, "kind"), text(holder, "identity")),
                account == null
                        ? null
                        : new Credential.Account(text(account, "id"), required(account, "login")),
                required(fields, "kind"),
                values(fields.get("parameters")),
                names(fields.get("carried")),
                source(text(fields, "source")),
                text(fields, "location"),
                text(fields, "expires"),
                Boolean.TRUE.equals(fields.get("confirmed")));
    }

    private static Credential one(final Path file, final Map<?, ?> fields) {
        if (!fields.containsKey("instance")
                && (fields.containsKey("match") || fields.containsKey("vault"))) {
            throw new CredentialException(
                    file
                            + " was written by an older Porelo: its entries name 'match' and"
                            + " 'vault', which no credential is found by any more; move it aside"
                            + " and declare the credentials again with 'porelo credentials"
                            + " declare'");
        }
        try {
            return fromMap(fields);
        } catch (CredentialException ex) {
            throw new CredentialException(file + ": " + ex.getMessage());
        }
    }

    /** Reads a mapping of non-secret string values. */
    public static Map<String, String> values(final @Nullable Object raw) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> map))
            throw new CredentialException("credential values must be a mapping");
        final Map<String, String> result = new java.util.LinkedHashMap<>();
        for (final var entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)
                    || !(entry.getValue() instanceof String value))
                throw new CredentialException("credential values must be strings");
            result.put(key, value);
        }
        return result;
    }

    /** Reads the names of the values carried beside a secret; their values are not in the file. */
    public static Map<String, String> names(final @Nullable Object raw) {
        if (raw == null) return Map.of();
        if (!(raw instanceof List<?>))
            throw new CredentialException("carried must be a list of names");
        final Map<String, String> result = new java.util.LinkedHashMap<>();
        for (final String name : strings(raw)) result.put(name, "");
        return result;
    }

    /** Reads a function list. */
    public static List<String> strings(final @Nullable Object raw) {
        if (!(raw instanceof List<?> list))
            throw new CredentialException("functions must be a list");
        final List<String> result = new ArrayList<>();
        for (final Object value : list) {
            if (!(value instanceof String text))
                throw new CredentialException("functions must be strings");
            result.add(text);
        }
        return List.copyOf(result);
    }

    private static Map<?, ?> mapping(Map<?, ?> fields, String name) {
        if (fields.get(name) instanceof Map<?, ?> map) return map;
        throw new CredentialException("credential names no " + name);
    }

    private static String required(Map<?, ?> fields, String name) {
        final String text = text(fields, name);
        if (text == null || text.isBlank())
            throw new CredentialException("credential names no " + name);
        return text;
    }

    private static Credential.Source source(@Nullable String said) {
        try {
            return said == null
                    ? Credential.Source.VAULT
                    : Credential.Source.valueOf(said.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new CredentialException("source is VAULT, FILE, ENVIRONMENT or AGENT");
        }
    }

    private static @Nullable String text(Map<?, ?> fields, String name) {
        final Object value = fields.get(name);
        if (value == null) return null;
        if (!(value instanceof String text))
            throw new CredentialException(name + " must be a string");
        return text;
    }

    /**
     * Answers a need from the records of its instance.
     *
     * <p>A candidate is of the need's adapter and address, below no path the need is not at, held
     * by the holder and, when the need names one, the account, of a kind the service takes (and the
     * one the need names), and either for the whole instance or an exception for the need's service
     * that names the need's function or none. A need naming no function takes only a credential for
     * the whole service. An exception naming the function wins over one for the whole service, that
     * over one for the whole instance, then the longer path wins. Nothing is read of a secret.
     *
     * @param need What is needed.
     * @param kindsTaken The kinds of credential the need's service takes.
     * @return The one credential that answers it.
     * @throws NoCredential When none does.
     * @throws CredentialsCollide When two answer equally.
     * @throws CredentialKindUnsaid When the need names no kind and the narrowest of two kinds
     *     answer.
     */
    public Credential answer(final CredentialNeed need, final Set<String> kindsTaken) {
        final List<Credential> best = new ArrayList<>();
        int bestRank = -1;
        for (final Credential candidate : credentials) {
            final int rank = rank(candidate, need, kindsTaken);
            if (rank < 0) {
                continue;
            }
            if (rank > bestRank) {
                best.clear();
                bestRank = rank;
            }
            if (rank == bestRank) {
                best.add(candidate);
            }
        }
        if (best.isEmpty()) {
            throw new NoCredential(need);
        }
        final Credential first = best.get(0);
        for (final Credential other : best.subList(1, best.size())) {
            if (!first.kind().equals(other.kind()) && need.kind() == null) {
                throw new CredentialKindUnsaid(need, first, other);
            }
        }
        if (best.size() > 1) {
            throw new CredentialsCollide(need, first.id(), best.get(1).id());
        }
        return first;
    }

    /**
     * Compares two instance addresses: 1 when they are one origin, for https port 443 as good as
     * none, while plain http has no default port that stands for one it names; 0 when the
     * credential's names no port and the need's another, so that it stands for its host on any
     * port, which holds for every scheme but plain http: a portless http credential stands for no
     * address with a port; negative otherwise.
     */
    private static int origin(final String held, final String wanted) {
        final java.net.URI own = java.net.URI.create(held);
        final java.net.URI asked = java.net.URI.create(wanted);
        if (!own.getScheme().equalsIgnoreCase(asked.getScheme())
                || !own.getHost().equalsIgnoreCase(asked.getHost())) {
            return -1;
        }
        final int fallback = "https".equalsIgnoreCase(own.getScheme()) ? 443 : -2;
        final int ownPort = own.getPort() < 0 || own.getPort() == fallback ? -1 : own.getPort();
        final int askedPort =
                asked.getPort() < 0 || asked.getPort() == fallback ? -1 : asked.getPort();
        if (ownPort == askedPort) {
            return 1;
        }
        // Plain http has no port of its own to stand for: anybody on the machine may listen on
        // another, so a portless http credential stands for no address that names one.
        return ownPort < 0 && !"http".equalsIgnoreCase(own.getScheme()) ? 0 : -1;
    }

    /**
     * How narrowly a credential answers a need: negative when it does not, else the function
     * exception, the service exception or the whole instance, below the path's length.
     */
    private static int rank(
            final Credential candidate, final CredentialNeed need, final Set<String> kindsTaken) {
        final Credential.Instance own = candidate.instance();
        final Credential.Instance wanted = need.instance();
        final int origin = origin(own.address(), wanted.address());
        if (!own.adapter().equals(wanted.adapter())
                || origin < 0
                || !candidate.holder().equals(need.holder())
                || !kindsTaken.contains(candidate.kind())
                || need.kind() != null && !need.kind().equals(candidate.kind())
                || need.account() != null && !need.account().equals(candidate.login())) {
            return -1;
        }
        final String below = own.path() == null ? "" : own.path().replaceAll("/+$", "");
        final int length = below.isEmpty() ? 0 : below.length() + 1;
        if (!below.isEmpty()) {
            final String at = wanted.path() == null ? "" : wanted.path();
            if (!at.equals(below) && !at.startsWith(below + "/")) {
                return -1;
            }
        }
        final Credential.Scope scope = candidate.exception();
        final int standing;
        if (scope == null) {
            standing = 0;
        } else if (!scope.service().equals(need.service())) {
            return -1;
        } else if (scope.functions().isEmpty()) {
            standing = 1;
        } else if (need.function() != null && scope.functions().contains(need.function())) {
            standing = 2;
        } else {
            return -1;
        }
        return standing * 100_000 + origin * 50_000 + length;
    }

    /**
     * Returns every record, in the order the file gives them.
     *
     * @return The credentials.
     */
    public List<Credential> all() {
        return credentials;
    }

    /**
     * Writes a URL the way the instance prefix is compared against.
     *
     * <p>{@code git@forge.example:acme/x.git} and {@code ssh://git@forge.example/acme/x.git} are
     * the same destination written two ways, and a person should not have to write a record for
     * each.
     *
     * <p>A user part is dropped only inside the authority, up to its last {@code @}: an http(s)
     * authority ends at the first {@code /}, {@code ?} or {@code #}, where libcurl ends it, and any
     * other at the first {@code /}, where git ends what it hands to ssh. So {@code
     * https://evil.example#@forge.example/x} stays an address on evil.example.
     *
     * @param url Any git-style URL.
     * @return The normalised form, lower-cased in its host.
     */
    public static String normalise(final String url) {
        final String trimmed = url.strip();
        final int scheme = trimmed.indexOf("://");
        if (scheme >= 0) {
            final String protocol = trimmed.substring(0, scheme).toLowerCase(Locale.ROOT);
            String rest = trimmed.substring(scheme + 3);
            final boolean http = "http".equals(protocol) || "https".equals(protocol);
            int end = 0;
            while (end < rest.length() && (http ? "/?#" : "/").indexOf(rest.charAt(end)) < 0) {
                end++;
            }
            final int at = rest.lastIndexOf('@', end - 1);
            if (at >= 0) {
                // The user in a URL is not part of the destination: one record should cover
                // 'https://me@forge' and 'https://forge'.
                rest = rest.substring(at + 1);
            }
            return protocol + "://" + rest;
        }
        if (trimmed.matches("^[^/@]+@[^/:]+:.*")) {
            final String hostAndPath = trimmed.substring(trimmed.indexOf('@') + 1);
            // An IPv6 host keeps its colons: its path begins after the closing bracket.
            final int close = hostAndPath.startsWith("[") ? hostAndPath.indexOf(']') : -1;
            final int colon = hostAndPath.indexOf(':', Math.max(close, 0));
            return colon < 0
                    ? "ssh://" + hostAndPath
                    : "ssh://"
                            + hostAndPath.substring(0, colon)
                            + "/"
                            + hostAndPath.substring(colon + 1);
        }
        return trimmed;
    }
}
