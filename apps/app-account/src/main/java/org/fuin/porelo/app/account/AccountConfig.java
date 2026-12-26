package org.fuin.porelo.app.account;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

/**
 * The account's own settings, from {@code $XDG_CONFIG_HOME/porelo/config.yml}: the four factors
 * every time limit follows, and the settings that are a person's decision about how long something
 * holds.
 *
 * <p>A missing file is every default. An unknown key or a bad value is refused by its name, so a
 * misspelt setting never silently stays at its default; {@code porelod} reads the file at its start
 * and does not start on a refusal.
 *
 * @param limits The four factors.
 * @param certificateDays How long the person's certification of a task holds.
 * @param cardDays How long a card holds from the day it is made.
 * @param renewNoticeDays How many days before its end a card is said to be due.
 * @param askedAboutDays How long a sent message is asked about.
 * @param keptDays How long a task's run records are kept.
 * @param signInClients The client id a forge instance's sign-in is made with, by the instance's
 *     address, where an administrator registered an app there: {@code sign_in.clients}.
 * @param checkouts The folder a new checkout is made in when its start names none, an absolute
 *     path: {@code checkouts.dir}. {@code null} for the account's own place.
 */
public record AccountConfig(
        LimitFactors limits,
        int certificateDays,
        int cardDays,
        int renewNoticeDays,
        int askedAboutDays,
        int keptDays,
        Map<String, String> signInClients,
        @Nullable Path checkouts) {

    /** The file's name in the account's configuration directory. */
    public static final String FILE = "config.yml";

    /** Every setting at its default. */
    public static final AccountConfig DEFAULT =
            new AccountConfig(LimitFactors.DEFAULT, 7, 30, 7, 7, 30, Map.of(), null);

    private static final int MOST_DAYS = 3650;

    // Each section and the keys it may hold; anything else is refused by name.
    private static final Map<String, Set<String>> KEYS =
            Map.of(
                    "limits", Set.of("services", "machines", "polling", "retries"),
                    "task", Set.of("certificate_days"),
                    "identity", Set.of("card_days", "renew_notice_days"),
                    "messages", Set.of("asked_about_days"),
                    "records", Set.of("kept_days"),
                    "sign_in", Set.of("clients"),
                    "checkouts", Set.of("dir"));

    /**
     * Constructor for an account that names no sign-in client and no place for checkouts.
     *
     * @param limits The four factors.
     * @param certificateDays How long the person's certification of a task holds.
     * @param cardDays How long a card holds from the day it is made.
     * @param renewNoticeDays How many days before its end a card is said to be due.
     * @param askedAboutDays How long a sent message is asked about.
     * @param keptDays How long a task's run records are kept.
     */
    public AccountConfig(
            LimitFactors limits,
            int certificateDays,
            int cardDays,
            int renewNoticeDays,
            int askedAboutDays,
            int keptDays) {
        this(
                limits,
                certificateDays,
                cardDays,
                renewNoticeDays,
                askedAboutDays,
                keptDays,
                Map.of(),
                null);
    }

    /**
     * Constructor with checks.
     *
     * @param limits The four factors.
     * @param certificateDays How long the person's certification of a task holds.
     * @param cardDays How long a card holds from the day it is made.
     * @param renewNoticeDays How many days before its end a card is said to be due.
     * @param askedAboutDays How long a sent message is asked about.
     * @param keptDays How long a task's run records are kept.
     * @param signInClients The client id of a sign-in by instance address.
     * @param checkouts The folder a new checkout is made in, or {@code null}.
     * @throws IllegalArgumentException When a number of days lies outside 1 to 3650, or the folder
     *     is no absolute path.
     */
    public AccountConfig {
        signInClients = Map.copyOf(signInClients);
        days("task.certificate_days", certificateDays);
        days("identity.card_days", cardDays);
        days("identity.renew_notice_days", renewNoticeDays);
        days("messages.asked_about_days", askedAboutDays);
        days("records.kept_days", keptDays);
        if (checkouts != null && !checkouts.isAbsolute()) {
            throw new IllegalArgumentException("checkouts.dir is no absolute path");
        }
    }

    /**
     * Returns the folder a new checkout is made in when its start names none.
     *
     * @param home The account's home.
     * @return The account's own choice, else a folder of its own in the home.
     */
    public Path checkoutsFolder(final Path home) {
        return checkouts != null ? checkouts : home.resolve("porelo-checkouts");
    }

    /**
     * Returns what reads the settings once, when first asked, so a command that needs none never
     * fails on the file.
     *
     * @param file The settings file.
     * @return The settings' reader.
     */
    public static Supplier<AccountConfig> once(final Path file) {
        final AtomicReference<@Nullable AccountConfig> read = new AtomicReference<>();
        return () -> {
            final AccountConfig known = read.get();
            if (known != null) {
                return known;
            }
            try {
                read.compareAndSet(null, AccountConfig.read(file));
            } catch (IOException ex) {
                throw new UncheckedIOException("Cannot read " + file, ex);
            }
            return Objects.requireNonNull(read.get(), "set just above");
        };
    }

    /**
     * Reads the account's file, or every default when there is none.
     *
     * @param file Where {@code config.yml} lies.
     * @return The settings.
     * @throws IOException When the file is there but cannot be read.
     * @throws IllegalArgumentException Naming the key, for an unknown key or a bad value.
     */
    public static AccountConfig read(Path file) throws IOException {
        final String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException absent) {
            return DEFAULT;
        }
        return read(new StringReader(text), file.toString());
    }

    /**
     * Reads settings from YAML.
     *
     * @param reader The YAML.
     * @param origin Where it came from, for the refusal.
     * @return The settings; an empty document is every default.
     * @throws IllegalArgumentException Naming the key, for an unknown key or a bad value.
     */
    public static AccountConfig read(Reader reader, String origin) {
        final LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        final Object loaded;
        try {
            loaded =
                    new Yaml(
                                    new SafeConstructor(options),
                                    new Representer(new DumperOptions()),
                                    new DumperOptions(),
                                    options,
                                    new PlainNumbers())
                            .load(reader);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(
                    "Cannot read " + origin + ": " + ex.getMessage(), ex);
        }
        if (loaded == null) {
            return DEFAULT;
        }
        if (!(loaded instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException(origin + " is no YAML mapping");
        }
        final Map<String, Map<?, ?>> sections = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> each : root.entrySet()) {
            final String section = String.valueOf(each.getKey());
            final Set<String> keys = KEYS.get(section);
            if (keys == null) {
                throw new IllegalArgumentException(
                        origin + ": '" + section + "' is no setting; the settings are " + names());
            }
            if (each.getValue() == null) {
                // A section written with nothing under it is every default of that section.
                continue;
            }
            if (!(each.getValue() instanceof Map<?, ?> values)) {
                throw new IllegalArgumentException(origin + ": '" + section + "' is no mapping");
            }
            for (final Object key : values.keySet()) {
                if (!keys.contains(String.valueOf(key))) {
                    throw new IllegalArgumentException(
                            origin + ": '" + section + "." + key + "' is no setting");
                }
            }
            sections.put(section, values);
        }
        try {
            return new AccountConfig(
                    limits(sections.get("limits")),
                    days(sections, "task", "certificate_days", DEFAULT.certificateDays),
                    days(sections, "identity", "card_days", DEFAULT.cardDays),
                    days(sections, "identity", "renew_notice_days", DEFAULT.renewNoticeDays),
                    days(sections, "messages", "asked_about_days", DEFAULT.askedAboutDays),
                    days(sections, "records", "kept_days", DEFAULT.keptDays),
                    clients(sections.get("sign_in")),
                    folder(sections.get("checkouts")));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(origin + ": " + ex.getMessage(), ex);
        }
    }

    private static @Nullable Path folder(final @Nullable Map<?, ?> given) {
        if (given == null || given.get("dir") == null) {
            return null;
        }
        if (!(given.get("dir") instanceof String named)
                || named.chars().anyMatch(Character::isISOControl)
                || !Path.of(named).isAbsolute()) {
            throw new IllegalArgumentException(
                    "checkouts.dir is a folder's absolute path, written out in full");
        }
        return Path.of(named).normalize();
    }

    private static Map<String, String> clients(@Nullable Map<?, ?> given) {
        if (given == null || given.get("clients") == null) {
            return Map.of();
        }
        if (!(given.get("clients") instanceof Map<?, ?> named)) {
            throw new IllegalArgumentException(
                    "sign_in.clients is a mapping from an instance's address to a client id");
        }
        final Map<String, String> clients = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> each : named.entrySet()) {
            final String address;
            try {
                address =
                        new org.fuin.porelo.core.credential.Credential.Instance(
                                        "forge", String.valueOf(each.getKey()), null)
                                .address();
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException(
                        "sign_in.clients names '"
                                + each.getKey()
                                + "', which is no instance address: https, host and a closing /",
                        ex);
            }
            if (!(each.getValue() instanceof String id)
                    || id.isBlank()
                    || id.length() > 256
                    || id.chars().anyMatch(c -> Character.isISOControl(c) || c == ' ')) {
                throw new IllegalArgumentException(
                        "sign_in.clients."
                                + address
                                + " is a client id: plain text without spaces");
            }
            if (clients.put(address, id) != null) {
                throw new IllegalArgumentException("sign_in.clients names " + address + " twice");
            }
        }
        return clients;
    }

    private static LimitFactors limits(@Nullable Map<?, ?> given) {
        // A section that names no factor leaves each at 1.0; a factor named is read as a line.
        if (given == null || given.isEmpty()) {
            return LimitFactors.DEFAULT;
        }
        final StringBuilder line = new StringBuilder();
        for (final Map.Entry<?, ?> each : given.entrySet()) {
            final String key = String.valueOf(each.getKey());
            final String value =
                    switch (each.getValue()) {
                        case Integer whole -> whole.toString();
                        case Double decimal when Double.isFinite(decimal) ->
                                BigDecimal.valueOf(decimal).stripTrailingZeros().toPlainString();
                        case null, default ->
                                throw new IllegalArgumentException(
                                        "limits."
                                                + key
                                                + " is no decimal from 0.1 to 100, but "
                                                + each.getValue());
                    };
            line.append(line.isEmpty() ? "" : ",").append(key).append('=').append(value);
        }
        try {
            return LimitFactors.parse(line.toString());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("limits: " + ex.getMessage(), ex);
        }
    }

    private static int days(
            Map<String, Map<?, ?>> sections, String section, String key, int otherwise) {
        final Map<?, ?> values = sections.get(section);
        final Object given = values == null ? null : values.get(key);
        if (given == null && (values == null || !values.containsKey(key))) {
            return otherwise;
        }
        if (!(given instanceof Integer whole)) {
            throw new IllegalArgumentException(
                    section + "." + key + " is a whole number of days, not " + given);
        }
        return whole;
    }

    private static void days(String name, int value) {
        if (value < 1 || value > MOST_DAYS) {
            throw new IllegalArgumentException(
                    name + " is from 1 to " + MOST_DAYS + " days, not " + value);
        }
    }

    private static String names() {
        return String.join(
                ", ", List.of("limits", "task", "identity", "messages", "records", "sign_in"));
    }

    /**
     * Resolves a number only when it is written as a plain decimal: YAML 1.1 would read {@code 010}
     * as 8, {@code 0x1E} as 30, {@code 1_0} as 10 and {@code 1:30} as 90, which then arrive as text
     * and are refused by their key. Booleans and null resolve as YAML 1.1 has them.
     */
    private static final class PlainNumbers extends Resolver {
        private static final Pattern INTEGER = Pattern.compile("^-?(0|[1-9][0-9]*)$");
        private static final Pattern DECIMAL = Pattern.compile("^-?(0|[1-9][0-9]*)\\.[0-9]+$");

        @Override
        protected void addImplicitResolvers() {
            addImplicitResolver(Tag.BOOL, BOOL, "yYnNtTfFoO", 10);
            // INTEGER before DECIMAL, as the first that matches decides.
            addImplicitResolver(Tag.INT, INTEGER, "-0123456789");
            addImplicitResolver(Tag.FLOAT, DECIMAL, "-0123456789");
            addImplicitResolver(Tag.MERGE, MERGE, "<", 10);
            addImplicitResolver(Tag.NULL, NULL, "~nN\0", 10);
            addImplicitResolver(Tag.NULL, EMPTY, null, 10);
            addImplicitResolver(Tag.TIMESTAMP, TIMESTAMP, "0123456789", 50);
        }
    }
}
