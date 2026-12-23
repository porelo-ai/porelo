package org.fuin.porelo.app;

import java.util.Map;
import org.fuin.porelo.core.credential.Credential;
import org.jspecify.annotations.Nullable;

/** Builds credential records for tests from the few things a test is about. */
public final class TestCredentials {

    private TestCredentials() {}

    /**
     * A person's record for a git destination: a vault record is named by {@code id}, any other
     * source finds its value at {@code id}, which is its location.
     *
     * @param id The record's id for a vault source, else the path, variable or fingerprint.
     * @param kind The kind, as an adapter spells it.
     * @param match The destination's address, with a path for a part.
     * @param login The account's login, or {@code null}.
     * @param purpose The service it is restricted to, or {@code any}.
     * @param source Where its value lives.
     * @return The record.
     */
    public static Credential of(
            final String id,
            final String kind,
            final String match,
            final @Nullable String login,
            final String purpose,
            final Credential.Source source,
            final String expires) {
        final Credential base = of(id, kind, match, login, purpose, source);
        return new Credential(
                base.id(),
                base.instance(),
                base.exception(),
                base.holder(),
                base.account(),
                base.kind(),
                base.parameters(),
                base.carried(),
                base.source(),
                base.location(),
                expires,
                false);
    }

    /** Public for the tests that use it, which live in another package. */
    public static Credential of(
            final String id,
            final String kind,
            final String match,
            final @Nullable String login,
            final String purpose,
            final Credential.Source source) {
        final boolean vault = source == Credential.Source.VAULT;
        final String name =
                vault ? id : "record-" + Integer.toHexString(id.hashCode() & 0x7fffffff);
        return new Credential(
                name.toLowerCase(java.util.Locale.ROOT)
                        .replaceAll("[^a-z0-9-]", "-")
                        .replaceAll("^[^a-z]+", "r-"),
                Credential.Instance.at("git", match),
                "any".equals(purpose) ? null : new Credential.Scope(purpose, java.util.List.of()),
                new Credential.Holder("PERSON", null),
                login == null ? null : new Credential.Account(null, login),
                kind,
                Map.of(),
                Map.of(),
                source,
                vault ? null : id,
                null,
                false);
    }

    /**
     * Returns the text of a credentials file holding one person's record for a git destination.
     *
     * @param match The destination, with a path for a part.
     * @param kind The kind.
     * @param source {@code env}, {@code file}, {@code agent} or {@code vault}.
     * @param value The variable, the path or the fingerprint; for the vault the record's id.
     * @return The file's text.
     */
    public static String yaml(
            final String match, final String kind, final String source, final String value) {
        final boolean vault = "vault".equals(source);
        final Credential record =
                of(
                        value.isEmpty() ? "agent-key" : value,
                        kind,
                        match,
                        // A token states its user, so that no forge's adapter need name one.
                        "token".equals(kind) ? "alice" : null,
                        "any",
                        vault
                                ? Credential.Source.VAULT
                                : "env".equals(source)
                                        ? Credential.Source.ENVIRONMENT
                                        : "agent".equals(source)
                                                ? Credential.Source.AGENT
                                                : Credential.Source.FILE);
        final Credential kept =
                value.isEmpty() && !vault
                        ? new Credential(
                                record.id(),
                                record.instance(),
                                null,
                                record.holder(),
                                null,
                                record.kind(),
                                Map.of(),
                                Map.of(),
                                record.source(),
                                null,
                                null,
                                false)
                        : record;
        return org.fuin.porelo.contracts.base.Json.write(
                        Map.of("credentials", java.util.List.of(kept.asMap())))
                + "\n";
    }

    /**
     * The registry of {@link #yaml(String, String, String, String)}, its record declared for git's
     * admin function, as an organization owner's admin token is.
     */
    @SuppressWarnings("unchecked")
    public static String adminYaml(
            final String match, final String kind, final String source, final String value) {
        final Map<String, Object> root =
                (Map<String, Object>)
                        org.fuin.porelo.contracts.base.Json.parse(yaml(match, kind, source, value));
        final Map<String, Object> record =
                new java.util.LinkedHashMap<>(
                        (Map<String, Object>)
                                ((java.util.List<Object>) root.get("credentials")).get(0));
        record.put("exception", Map.of("service", "git", "functions", java.util.List.of("admin")));
        return org.fuin.porelo.contracts.base.Json.write(
                        Map.of("credentials", java.util.List.of(record)))
                + "\n";
    }
}
