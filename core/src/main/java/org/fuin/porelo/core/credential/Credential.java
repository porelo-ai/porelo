package org.fuin.porelo.core.credential;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * A readable credential record, bound to its separately encrypted secret.
 *
 * <p>A {@code token} that a sign-in renews names where, as the parameters {@value #CLIENT_ID} and
 * {@value #TOKEN_URL} together; its refresh token is a part of its secret, never of the record.
 */
public record Credential(
        String id,
        Instance instance,
        @Nullable Scope exception,
        Holder holder,
        @Nullable Account account,
        String kind,
        Map<String, String> parameters,
        Map<String, String> carried,
        Source source,
        @Nullable String location,
        @Nullable String expires,
        boolean confirmed) {

    /** The parameter naming the client a renewable token was granted to. */
    public static final String CLIENT_ID = "client_id";

    /** The parameter naming where a renewable token is renewed. */
    public static final String TOKEN_URL = "token_url";

    /** What a record's id is: a lower-case letter, then letters, digits and hyphens. */
    public static final java.util.regex.Pattern ID =
            java.util.regex.Pattern.compile("[a-z][a-z0-9-]{0,62}");

    /** Checks the record without depending on an installed adapter. */
    public Credential {
        if (!ID.matcher(id).matches()) {
            throw new CredentialRefusal(
                    "ID_INVALID", "credential id must match [a-z][a-z0-9-]{0,62}");
        }
        if (!kind.matches("[a-z][a-z0-9-]*")) {
            throw new CredentialRefusal(
                    "KIND_REFUSED", "credential kind must be a lower-case name");
        }
        parameters = Map.copyOf(parameters);
        final java.util.Set<String> allowed =
                switch (kind) {
                    case "token" -> java.util.Set.of(CLIENT_ID, TOKEN_URL);
                    case "ssh-key" -> java.util.Set.of();
                    case "basic" -> java.util.Set.of("user");
                    case "header" -> java.util.Set.of("header");
                    default -> null;
                };
        if (allowed != null && !allowed.containsAll(parameters.keySet())
                || "header".equals(kind) && !parameters.containsKey("header")
                || "token".equals(kind)
                        && !parameters.isEmpty()
                        && !parameters.keySet().equals(java.util.Set.of(CLIENT_ID, TOKEN_URL))) {
            throw new CredentialRefusal(
                    "KIND_REFUSED",
                    "a "
                            + kind
                            + " credential's parameters are "
                            + (allowed == null || allowed.isEmpty()
                                    ? "none"
                                    : "token".equals(kind)
                                            ? "none, or "
                                                    + CLIENT_ID
                                                    + " and "
                                                    + TOKEN_URL
                                                    + " together"
                                            : String.join(", ", allowed)));
        }
        carried = Map.copyOf(carried);
        if (source == Source.VAULT && location != null
                || (source == Source.FILE || source == Source.ENVIRONMENT)
                        && (location == null || location.isBlank())) {
            throw new CredentialException("a credential's source and location disagree");
        }
        if ("basic".equals(kind) && account == null) {
            throw new CredentialRefusal(
                    "KIND_REFUSED", "basic needs an account login and a password alone");
        }
        if (expires != null) {
            try {
                Instant.parse(expires);
            } catch (java.time.format.DateTimeParseException ex) {
                throw new CredentialException("expires must be an RFC 3339 instant");
            }
        }
    }

    /** An adapter's instance, optionally narrowed to a path below its address. */
    public record Instance(String adapter, String address, @Nullable String path) {
        /** Refuses user information, query, fragment and a path in the address. */
        public Instance {
            final URI uri = parsed(address);
            if (!adapter.matches("[a-z][a-z0-9-]*")
                    || uri.getScheme() == null
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || !"/".equals(uri.getRawPath())) {
                throw new CredentialException(
                        "instance address needs a scheme, host and optional port ending in /");
            }
            // As a project file's instance: https, or http on this machine's loopback; Porelo's own
            // git also reaches a host over ssh.
            final boolean ssh = "git".equals(adapter) && "ssh".equalsIgnoreCase(uri.getScheme());
            if (!ssh && !org.fuin.porelo.core.project.ServiceInstance.isInstanceAddress(address)) {
                throw new CredentialException(
                        "instance address is https, or http on this machine's loopback");
            }
            address =
                    uri.getScheme().toLowerCase(Locale.ROOT)
                            + "://"
                            + uri.getRawAuthority().toLowerCase(Locale.ROOT)
                            + "/";
            if (path != null
                    && (path.isBlank()
                            || path.startsWith("/")
                            || path.contains("?")
                            || path.contains("#")
                            || path.contains("\\")
                            || path.chars().anyMatch(Character::isISOControl)
                            || java.util.Arrays.asList(path.split("/")).contains(".."))) {
                throw new CredentialException(
                        "instance path must be below its address without a leading /");
            }
        }

        private static URI parsed(String address) {
            try {
                return URI.create(address);
            } catch (IllegalArgumentException ex) {
                throw new CredentialException("invalid instance address");
            }
        }

        /** Returns the instance with its part as the compatibility lookup prefix. */
        public String prefix() {
            return address + (path == null ? "" : path);
        }

        /** Returns the public fields. */
        public Map<String, Object> asMap() {
            final Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("adapter", adapter);
            fields.put("address", address);
            if (path != null) fields.put("path", path);
            return fields;
        }

        /** Splits an adapter and address, with an optional part. */
        public static Instance parse(String given) {
            final int at = given.indexOf('@');
            if (at < 1) throw new CredentialException("instance must be ADAPTER@ADDRESS[/PATH]");
            return at(given.substring(0, at), given.substring(at + 1));
        }

        /** Splits a normalized address from its path. */
        public static Instance at(String adapter, String given) {
            final String normalized = CredentialRegistry.normalise(given);
            final int scheme = normalized.indexOf("://");
            if (scheme < 1) throw new CredentialException("instance needs an address");
            final int slash = normalized.indexOf('/', scheme + 3);
            return slash < 0
                    ? new Instance(adapter, normalized + "/", null)
                    : new Instance(
                            adapter,
                            normalized.substring(0, slash + 1),
                            slash + 1 == normalized.length()
                                    ? null
                                    : normalized.substring(slash + 1));
        }
    }

    /** A single service and optionally a set of its functions. */
    public record Scope(String service, List<String> functions) {
        /** Functions form a set, with one canonical ordering. */
        public Scope {
            functions = functions.stream().distinct().sorted().toList();
        }

        /** Returns the fields as the file and wire carry them. */
        public Map<String, Object> asMap() {
            // In a fixed order: the checksum hashes this document, and a map of fixed contents
            // iterates in another order in each process.
            final Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("service", service);
            fields.put("functions", functions);
            return fields;
        }
    }

    /** Whose credential it is; task and project identities distinguish their needs. */
    public record Holder(String kind, @Nullable String identity) {
        /** Checks the identities required by task and project holders. */
        public Holder {
            kind = kind.toUpperCase(Locale.ROOT);
            if (!List.of("PERSON", "TASK", "PROJECT", "HOST", "ORGANIZATION").contains(kind)
                    || (("TASK".equals(kind) || "PROJECT".equals(kind))
                            != (identity != null && !identity.isBlank()))) {
                throw new CredentialException(
                        "holder is PERSON, TASK:id, PROJECT:name, HOST or ORGANIZATION");
            }
        }

        /** Returns its public fields. */
        public Map<String, Object> asMap() {
            final Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("kind", kind);
            if (identity != null) fields.put("identity", identity);
            return fields;
        }

        /** Parses a command's KIND[:IDENTITY]. */
        public static Holder parse(String given) {
            final int colon = given.indexOf(':');
            return colon < 0
                    ? new Holder(given, null)
                    : new Holder(given.substring(0, colon), given.substring(colon + 1));
        }
    }

    /** The instance's account id, when known, and its login. */
    public record Account(@Nullable String id, String login) {
        /** Refuses a blank login. */
        public Account {
            if (login.isBlank()) throw new CredentialException("account login is empty");
        }

        /** Returns its public fields. */
        public Map<String, Object> asMap() {
            final Map<String, Object> fields = new LinkedHashMap<>();
            if (id != null) fields.put("id", id);
            fields.put("login", login);
            return fields;
        }
    }

    /** Where the value lives; a vault value is always under credential/id. */
    public enum Source {
        VAULT,
        FILE,
        ENVIRONMENT,
        AGENT
    }

    /** Returns the whole destination prefix for the transitional URL lookup. */
    public String prefix() {
        return instance.prefix();
    }

    /** Returns the login, when one was named or confirmed. */
    public @Nullable String login() {
        return account == null ? null : account.login();
    }

    /**
     * Returns what finds its value outside the vault - path, variable or fingerprint - else its id.
     */
    public String valueAt() {
        return location == null ? id : location;
    }

    /** Returns the reserved name holding this record's secret. */
    public String vaultName() {
        return "credential/" + id;
    }

    /** Tells whether the machine encrypts this value. */
    public boolean protectedHere() {
        return source == Source.VAULT;
    }

    /** Tells whether the credential is no longer usable at an instant. */
    public boolean expiredAt(Instant now) {
        return expires != null && !Instant.parse(expires).isAfter(now);
    }

    /** Tells whether a normalized URL is under the exact host and path. */
    public boolean covers(String url) {
        final String prefix = prefix();
        if ((url + "/").equals(prefix)) return true;
        if (!url.startsWith(prefix)) return false;
        return url.length() == prefix.length()
                || prefix.endsWith("/")
                || "/:?#".indexOf(url.charAt(prefix.length())) >= 0;
    }

    /** Returns this record after asking its instance about the account. */
    public Credential withAccount(@Nullable Account found, boolean verified) {
        return new Credential(
                id,
                instance,
                exception,
                holder,
                found,
                kind,
                parameters,
                carried,
                source,
                location,
                expires,
                verified);
    }

    private static boolean sameLogin(@Nullable String one, @Nullable String other) {
        return one == null ? other == null : one.equalsIgnoreCase(other);
    }

    /** Compares the specificity dimensions for which two ids would answer equally. */
    public boolean collides(Credential other) {
        return instance.equals(other.instance)
                && Objects.equals(exception, other.exception)
                && holder.equals(other.holder)
                && sameLogin(login(), other.login())
                && kind.equals(other.kind);
    }

    /** Returns the readable file fields; it holds no secret. */
    public Map<String, Object> asMap() {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("id", id);
        fields.put("instance", instance.asMap());
        if (exception != null) fields.put("exception", exception.asMap());
        fields.put("holder", holder.asMap());
        if (account != null) fields.put("account", account.asMap());
        fields.put("kind", kind);
        fields.put("parameters", new TreeMap<>(parameters));
        // Names only: what a call sends beside the secret is kept where the secret is.
        fields.put("carried", carried.keySet().stream().sorted().toList());
        fields.put("source", source.name());
        if (location != null) fields.put("location", location);
        if (expires != null) fields.put("expires", expires);
        fields.put("confirmed", confirmed);
        return fields;
    }

    /**
     * Returns the versioned SHA-256 binding of the fields that decide where the secret goes, as
     * whom and how it is presented: the id, the instance, the exception, the holder, the account's
     * id and login, the kind, the parameters, the names of the carried values and, for a vault
     * record, its source. The end, whether the instance confirmed the account and, outside the
     * vault, the location are not bound: a renewal rewrites the end, and the secret of a record
     * outside the vault is not kept here.
     */
    public String checksum() {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("version", 1);
        fields.put("id", id);
        fields.put("instance", instance.asMap());
        fields.put("exception", exception == null ? null : exception.asMap());
        fields.put("holder", holder.asMap());
        fields.put("account", account == null ? null : account.asMap());
        fields.put("kind", kind);
        fields.put("parameters", new TreeMap<>(parameters));
        fields.put("carried", carried.keySet().stream().sorted().toList());
        if (source == Source.VAULT) fields.put("source", source.name());
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(Json.write(fields).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required", ex);
        }
    }
}
