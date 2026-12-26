package org.fuin.porelo.app.vault;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/**
 * One entry of a listing of what this machine connects out with, as the data both listings give:
 * the vault's own entries and the credential records. It holds no secret and no length of one, and
 * writes itself as the JSON object of the listing's JSON form.
 *
 * @param name The entry's or record's name.
 * @param type The kind, {@code unknown} for an entry that names none.
 * @param adapter The record's adapter, or {@code null} for an entry.
 * @param address The record's address with its path, or {@code null} for an entry.
 * @param only The record's exception, a service and its functions, or {@code null}.
 * @param holder Whose it is, or {@code null} for an entry.
 * @param account The login on the instance, or {@code null}.
 * @param confirmed Whether the instance confirmed the account, or {@code null} for an entry.
 * @param source Where the value lies: {@code place} and what names it more closely.
 * @param expires The end as a date, or as it was written when it is no instant; {@code null} when
 *     nothing ends it.
 * @param expired Whether the end has passed, or {@code null} when there is no date to judge.
 * @param parameters The non-secret values by name.
 * @param carried The names of the values a call sends beside the secret.
 * @param recordGone Whether the entry is a record's secret that the vault still holds after the
 *     record went; it says nothing else of the secret.
 */
record ListingEntry(
        String name,
        String type,
        @Nullable String adapter,
        @Nullable String address,
        @Nullable String only,
        @Nullable String holder,
        @Nullable String account,
        @Nullable Boolean confirmed,
        Map<String, Object> source,
        @Nullable String expires,
        @Nullable Boolean expired,
        Map<String, String> parameters,
        List<String> carried,
        boolean recordGone) {

    /**
     * Reads an entry the vault keeps under a name: a plain entry, or a provider's record as the
     * entry its readers know.
     *
     * @param name The name.
     * @param entry The entry; its value is never read.
     * @param now The instant an end is judged against.
     * @return The entry.
     */
    static ListingEntry of(final String name, final VaultEntry entry, final Instant now) {
        final Map<String, String> parameters = cleaned(entry.settings());
        final String end = parameters.remove(ProviderViews.EXPIRES_AT);
        return new ListingEntry(
                clean(name),
                entry.type() == null ? "unknown" : clean(entry.type()),
                null,
                null,
                null,
                null,
                null,
                null,
                Map.of("place", "vault"),
                date(end),
                expired(end, now),
                parameters,
                List.of(),
                false);
    }

    /**
     * Reads the secret of a credential record that is gone: only its name, its kind and its end,
     * never its value, its length or the record's own fields.
     *
     * @param name The secret's name in the vault, {@code credential/} and the record's id.
     * @param entry The entry; its value is never read.
     * @param now The instant an end is judged against.
     * @return The entry.
     */
    static ListingEntry ofGoneRecord(final String name, final VaultEntry entry, final Instant now) {
        final String end = recordEnd(entry);
        return new ListingEntry(
                clean(name),
                entry.type() == null ? "unknown" : clean(entry.type()),
                null,
                null,
                null,
                null,
                null,
                null,
                Map.of("place", "vault"),
                date(end),
                expired(end, now),
                Map.of(),
                List.of(),
                true);
    }

    private static @Nullable String recordEnd(final VaultEntry entry) {
        final String record = entry.settings().get(CredentialSecrets.RECORD);
        if (record == null) {
            return null;
        }
        try {
            return Json.parseExact(record) instanceof Map<?, ?> fields
                            && fields.get("expires") instanceof String end
                    ? end
                    : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Reads a model provider's record as the entry its readers know, with the parameter names the
     * record itself carries.
     *
     * @param name The record's id.
     * @param entry The entry; its value is never read.
     * @param now The instant an end is judged against.
     * @return The entry.
     */
    static ListingEntry ofProvider(final String name, final VaultEntry entry, final Instant now) {
        final ListingEntry plain = of(name, entry, now);
        final Map<String, String> parameters = new TreeMap<>(plain.parameters());
        rename(parameters, ProviderViews.SETTING_TOKEN_URL, ProviderViews.TOKEN_URL);
        rename(parameters, ProviderViews.SETTING_CLIENT_ID, ProviderViews.CLIENT_ID);
        return new ListingEntry(
                plain.name(),
                plain.type(),
                null,
                null,
                null,
                null,
                null,
                null,
                plain.source(),
                plain.expires(),
                plain.expired(),
                parameters,
                List.of(),
                false);
    }

    private static void rename(
            final Map<String, String> parameters, final String from, final String to) {
        final String value = parameters.remove(from);
        if (value != null) {
            parameters.put(to, value);
        }
    }

    /**
     * Reads a credential record.
     *
     * @param record The record.
     * @param missing Whether the vault was read and holds no secret for a record that says it does.
     * @param now The instant an end is judged against.
     * @return The entry.
     */
    static ListingEntry of(final Credential record, final boolean missing, final Instant now) {
        final Map<String, Object> source = new LinkedHashMap<>();
        switch (record.source()) {
            case VAULT -> {
                source.put("place", "vault");
                if (missing) {
                    source.put("missing", true);
                }
            }
            case AGENT -> {
                source.put("place", "ssh-agent");
                if (record.location() != null) {
                    source.put("fingerprint", clean(record.location()));
                }
            }
            case FILE -> {
                source.put("place", "file");
                source.put("path", clean(record.valueAt()));
            }
            case ENVIRONMENT -> {
                source.put("place", "environment");
                source.put("variable", clean(record.valueAt()));
            }
        }
        final Credential.Holder holder = record.holder();
        final String kind =
                holder.kind().charAt(0) + holder.kind().substring(1).toLowerCase(Locale.ROOT);
        final Credential.Scope exception = record.exception();
        return new ListingEntry(
                clean(record.id()),
                clean(record.kind()),
                clean(record.instance().adapter()),
                clean(record.prefix()),
                exception == null
                        ? null
                        : clean(
                                exception.functions().isEmpty()
                                        ? exception.service()
                                        : exception.service()
                                                + ": "
                                                + String.join(", ", exception.functions())),
                holder.identity() == null ? kind : kind + " " + clean(holder.identity()),
                record.login() == null ? null : clean(record.login()),
                record.confirmed(),
                source,
                date(record.expires()),
                expired(record.expires(), now),
                cleaned(record.parameters()),
                record.carried().keySet().stream().sorted().map(ListingEntry::clean).toList(),
                false);
    }

    /** Replaces what a terminal would act on, so that no name or value can steer it. */
    private static String clean(final String text) {
        return text.replaceAll("\\p{Cntrl}", "?");
    }

    private static Map<String, String> cleaned(final Map<String, String> values) {
        final Map<String, String> cleaned = new TreeMap<>();
        values.forEach((key, value) -> cleaned.put(key, clean(value)));
        return cleaned;
    }

    private static @Nullable String date(final @Nullable String instant) {
        if (instant == null) {
            return null;
        }
        try {
            return Instant.parse(instant).atZone(ZoneOffset.UTC).toLocalDate().toString();
        } catch (DateTimeParseException ex) {
            return clean(instant);
        }
    }

    private static @Nullable Boolean expired(final @Nullable String instant, final Instant now) {
        if (instant == null) {
            return null;
        }
        try {
            return !Instant.parse(instant).isAfter(now);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    /**
     * Returns the entry as the section of the text listing: its name, then one {@code Key: value}
     * line per field that has a value, the keys padded to one width.
     *
     * @param utf8 Whether the terminal shows UTF-8; without it the symbols are left out and the
     *     words stand alone.
     * @return The section's lines.
     */
    List<String> lines(final boolean utf8) {
        final List<String> lines = new java.util.ArrayList<>();
        lines.add(name);
        line(lines, "Type", type);
        line(lines, "For", adapter == null || address == null ? null : adapter + " " + address);
        line(lines, "Only", only);
        line(lines, "Holder", holder);
        line(lines, "Account", account);
        line(lines, "Confirmed", confirmed == null ? null : confirmed ? "yes" : "no");
        line(lines, "Source", sourceText(utf8));
        line(
                lines,
                "Expires",
                expires == null
                        ? null
                        : expires + (utf8 && Boolean.TRUE.equals(expired) ? " \u26A0" : ""));
        line(
                lines,
                "Parameters",
                parameters.entrySet().stream()
                        .map(each -> each.getKey() + " = " + each.getValue())
                        .collect(java.util.stream.Collectors.joining(", ")));
        line(lines, "Carried", String.join(", ", carried));
        if (recordGone) {
            line(lines, "Record", "gone; 'porelo vault remove " + name + "' removes this secret");
        }
        return lines;
    }

    private String sourceText(final boolean utf8) {
        final Object place = source.get("place");
        if ("vault".equals(place)) {
            return (utf8 ? "\uD83D\uDD12 " : "")
                    + "Vault"
                    + (source.containsKey("missing") ? (utf8 ? " \u26A0 " : " ") + "missing" : "");
        }
        if ("ssh-agent".equals(place)) {
            final Object fingerprint = source.get("fingerprint");
            return "ssh-agent" + (fingerprint == null ? "" : " " + fingerprint);
        }
        return String.valueOf("file".equals(place) ? source.get("path") : source.get("variable"));
    }

    private static void line(
            final List<String> lines, final String key, final @Nullable String value) {
        if (value != null && !value.isEmpty()) {
            lines.add("  " + String.format("%-12s", key + ":") + value);
        }
    }

    /**
     * Returns the entry as the JSON object of the listing's JSON form: a field without a value is
     * left out.
     *
     * @return The object, in the form's field order.
     */
    Map<String, Object> asMap() {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("name", name);
        fields.put("type", type);
        if (adapter != null && address != null) {
            final Map<String, Object> destination = new LinkedHashMap<>();
            destination.put("adapter", adapter);
            destination.put("address", address);
            fields.put("for", destination);
        }
        put(fields, "only", only);
        put(fields, "holder", holder);
        put(fields, "account", account);
        put(fields, "confirmed", confirmed);
        fields.put("source", source);
        put(fields, "expires", expires);
        put(fields, "expired", expired);
        if (recordGone) {
            fields.put("recordGone", true);
        }
        if (!parameters.isEmpty()) {
            fields.put("parameters", parameters);
        }
        if (!carried.isEmpty()) {
            fields.put("carried", carried);
        }
        return fields;
    }

    private static void put(
            final Map<String, Object> fields, final String key, final @Nullable Object value) {
        if (value != null) {
            fields.put(key, value);
        }
    }

    /**
     * Writes entries as the one JSON document of the listing's JSON form: an array, one object per
     * entry, in the order given.
     *
     * @param entries The entries.
     * @return The document, without a trailing newline.
     */
    static String json(final List<ListingEntry> entries) {
        return Json.write(entries.stream().map(ListingEntry::asMap).toList());
    }
}
