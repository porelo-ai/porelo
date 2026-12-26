package org.fuin.porelo.app.messaging;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.kernel.LentEntry;
import org.fuin.porelo.app.messaging.TransportLifecycle.Refused;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.messaging.transport.SettingsAnswer;
import org.jspecify.annotations.Nullable;

/** Validates transport settings and capabilities without running a transport. */
public final class TransportSettingsCheck {
    private final TransportLifecycle.Parts parts;

    TransportSettingsCheck(TransportLifecycle.Parts parts) {
        this.parts = parts;
    }

    /**
     * What a transport says of the settings a project gives it.
     *
     * @param refused What it would refuse wherever it runs.
     * @param warnings What only this machine lacks, or what is allowed but not advised.
     * @param lent For each credential the transport borrows (empty when it refuses the settings),
     *     by the name its describe gives, the instance it is borrowed at: a plain https address or
     *     plain http on this machine's loopback, as {@link LentEntry} reads one. Empty when it
     *     names none.
     * @param person The instance a person registers at, or {@code null} when it names none.
     * @param account The name, one vault path segment, under which the account the transport
     *     registers at that instance is kept: the host and a port that is not the scheme's own,
     *     encoded so that no two servers share one; {@code null} when it names no instance.
     * @param feature The part of the installation the conversation needs, by its feature name, as
     *     {@code doc/feature-locks.md} names them; {@code null} when it needs none.
     */
    public record SettingsCheck(
            List<String> refused,
            List<String> warnings,
            Map<String, String> lent,
            @Nullable String person,
            @Nullable String account,
            @Nullable String feature) {}

    /**
     * The feature a settings answer names, or {@code null} when it has no such key.
     *
     * @throws Refused When its value is no feature's name; the value is not repeated, as the
     *     transport chose it.
     */
    private static @Nullable String feature(String scheme, @Nullable String named) throws Refused {
        if (named == null) {
            return null;
        }
        if (!org.fuin.porelo.core.feature.Features.NAME.matcher(named).matches()) {
            throw noFeature(scheme);
        }
        return named;
    }

    private static Refused noFeature(String scheme) {
        return new Refused(
                "the "
                        + scheme
                        + " transport's settings answer gives 'feature' a value that is no"
                        + " feature's name, "
                        + org.fuin.porelo.core.feature.Features.NAME.pattern(),
                70);
    }

    /**
     * Names where the account for one server is kept: the address's host and its port when that is
     * not the scheme's own, lower-cased, and every character outside letters, digits, dot and
     * hyphen as its percent-encoded bytes, so that two servers never share a name and a name reads
     * back as its server.
     */
    static @Nullable String accountName(String scheme, SettingsAnswer said) throws Refused {
        final String named = said.instance();
        if (named != null) {
            if (named.isEmpty()
                    || named.length() > MAX_INSTANCE
                    || named.chars().anyMatch(Character::isISOControl)) {
                throw noInstance(scheme);
            }
            // Its own prefix, so no name the transport chooses is a person-derived one.
            return "i-" + encoded(named);
        }
        final String person = personInstance(scheme, said.person());
        if (person == null) {
            return null;
        }
        final String address = said.person();
        final String scoped = address == null ? null : GitCredentialNames.helperScopeOf(address);
        String key = (scoped == null ? person : scoped).toLowerCase(java.util.Locale.ROOT);
        if (key.startsWith("https://") && key.endsWith(":443")) {
            key = key.substring(0, key.length() - ":443".length());
        }
        return encoded(key);
    }

    private static Refused noInstance(String scheme) {
        return new Refused(
                "the "
                        + scheme
                        + " transport's instance is not a text of 1 to "
                        + MAX_INSTANCE
                        + " characters without control characters",
                70);
    }

    /** The longest instance a transport may name. */
    private static final int MAX_INSTANCE = 128;

    /** Every character outside letters, digits, dot and hyphen as its percent-encoded bytes. */
    private static String encoded(String text) {
        final StringBuilder name = new StringBuilder();
        for (final byte each : text.getBytes(StandardCharsets.UTF_8)) {
            final char one = (char) (each & 0xff);
            if (one >= 'a' && one <= 'z'
                    || one >= 'A' && one <= 'Z'
                    || one >= '0' && one <= '9'
                    || one == '.'
                    || one == '-') {
                name.append(one);
            } else {
                name.append('%').append(String.format("%02X", each & 0xff));
            }
        }
        return name.toString();
    }

    /**
     * Reads the instances a transport says it borrows at: each key one of the names its describe
     * lends, each value an instance Porelo would lend at. Anything else refuses the whole answer,
     * so a misread address never sends a credential to another server.
     */
    Map<String, String> lentInstances(
            String scheme, @Nullable Object said, java.util.Set<String> lendable) throws Refused {
        if (said == null) {
            return Map.of();
        }
        if (!(said instanceof Map<?, ?> named)) {
            throw noLent(scheme);
        }
        final Map<String, String> found = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> each : named.entrySet()) {
            final String name = String.valueOf(each.getKey());
            final String instance = LentEntry.instance(each.getValue());
            if (!lendable.contains(name) || instance == null) {
                throw notLendable(scheme);
            }
            found.put(name, instance);
        }
        return found;
    }

    private static Refused noLent(String scheme) {
        return new Refused("the " + scheme + " transport's lent is not an object", 70);
    }

    private static Refused notLendable(String scheme) {
        return new Refused(
                "the "
                        + scheme
                        + " transport names no instance it may be lent at for a credential it did"
                        + " not describe",
                70);
    }

    private static Refused noPerson(String scheme) {
        return new Refused("the " + scheme + " transport's person is no instance", 70);
    }

    /** Reads the instance a person registers at, as {@link LentEntry} reads an address. */
    static @Nullable String personInstance(String scheme, @Nullable String said) throws Refused {
        if (said == null) {
            return null;
        }
        final String instance = LentEntry.invitationInstance(said);
        if (instance == null) {
            throw noPerson(scheme);
        }
        return instance;
    }

    /**
     * Reads a settings answer. One that refuses the settings is taken for its words alone, since
     * settings it refuses name nothing else Porelo would use.
     *
     * @param scheme The transport.
     * @param said Its answer.
     * @return What it says.
     * @throws Refused 70 for a member of a wrong type, by its name and never its value.
     */
    static SettingsAnswer answer(String scheme, Map<?, ?> said) throws Refused {
        final SettingsAnswer words = read(scheme, AnswerMembers.only(said, "refused", "warnings"));
        return refused(words).isEmpty() ? read(scheme, said) : words;
    }

    private static SettingsAnswer read(String scheme, Map<?, ?> said) throws Refused {
        final Reading<SettingsAnswer> reading = SettingsAnswer.read(said);
        final SettingsAnswer answer = reading.value();
        if (answer != null) {
            return answer;
        }
        // A member with a rule of its own is refused in that rule's words, whatever is wrong.
        switch (AnswerMembers.unread(reading)) {
            case "feature" -> throw noFeature(scheme);
            case "instance" -> throw noInstance(scheme);
            case "person" -> throw noPerson(scheme);
            case "lent" ->
                    throw said.get("lent") instanceof Map<?, ?>
                            ? notLendable(scheme)
                            : noLent(scheme);
            default -> throw new Refused(AnswerMembers.wrong(scheme, "settings", reading), 70);
        }
    }

    /** What a settings answer refuses; empty when it refuses nothing. */
    static List<String> refused(SettingsAnswer answer) {
        final List<String> refused = answer.refused();
        return refused == null ? List.of() : refused;
    }

    /**
     * Refuses before a verb runs when what it hands back could not be kept: a transport that made
     * an account whose token is then dropped has an account nobody can use or remove (found on
     * 2026-09-30, with a locked vault: the server's administrator registered and lost).
     *
     * @param scheme The transport.
     * @throws Refused If the vault is locked or does not exist.
     */
    void writable(String scheme) throws Refused {
        if (!parts.vault().get().exists()) {
            throw new Refused(
                    "there is no vault, and what the "
                            + scheme
                            + " transport hands back has to be kept in"
                            + " one; 'porelo vault init' at the machine",
                    0);
        }
        if (parts.opener().get().isEmpty()) {
            throw new Refused(
                    "the vault is locked, and what the "
                            + scheme
                            + " transport hands back has to be kept"
                            + " in it; 'porelo vault unlock' at the machine",
                    0);
        }
    }

    /** Refuses a verb that needs the secrets the vault keeps while there is none or it is shut. */
    void readable(String scheme) throws Refused {
        if (!parts.vault().get().exists()) {
            throw new Refused(
                    "there is no vault, and the "
                            + scheme
                            + " transport needs the secrets it keeps; 'porelo vault init' at the"
                            + " machine",
                    0);
        }
        if (parts.opener().get().isEmpty()) {
            throw new Refused(
                    "the vault is locked, and the "
                            + scheme
                            + " transport needs the secrets it keeps; 'porelo vault unlock' at the"
                            + " machine",
                    0);
        }
    }

    /**
     * What a verb borrows, of what this transport names: only what is named for its own scheme. The
     * person's other credentials - {@code porelo vault put provider-a} - are simple names too, and
     * naming one in {@code describe} must not be enough to be handed it.
     */
    public static List<String> borrows(String scheme, TransportDescription described, String verb) {
        // The registration token is what a transport registers an account with, and only setup and
        // enroll do: whatever else its describe lists, no other verb is lent it.
        if (!LENDING_VERBS.contains(verb)) {
            return List.of();
        }
        return described.lentOn(verb).stream()
                .filter(name -> lentEntry(name).startsWith(scheme + "-"))
                .toList();
    }

    /**
     * The vault entry a borrowed credential is looked for under: its name, as a person types it.
     */
    private static String lentEntry(String name) {
        final String lower = name.toLowerCase(java.util.Locale.ROOT);
        return (lower.startsWith(LENT_PREFIX) ? lower.substring(LENT_PREFIX.length()) : lower)
                .replace('_', '-');
    }

    static Refused shut(String scheme, String verb) {
        return TransportLifecycle.lendingShut(
                "the vault is shut, and the "
                        + scheme
                        + " transport borrows from it what it needs to "
                        + verb
                        + "; 'porelo vault unlock' at the machine");
    }

    /** The verbs that register an account, the only ones a registration token is lent to. */
    private static final Set<String> LENDING_VERBS = Set.of("setup", "enroll");

    /** What a borrowed credential's name begins with, which its vault entry does not. */
    private static final String LENT_PREFIX = "porelo_";

    SettingsCheck settings(
            String scheme, Map<?, ?> said, Map<String, String> lent, @Nullable String person)
            throws Refused {
        return settings(scheme, answer(scheme, said), lent, person);
    }

    SettingsCheck settings(
            String scheme, SettingsAnswer said, Map<String, String> lent, @Nullable String person)
            throws Refused {
        final List<String> refused = refused(said);
        final List<String> warned = said.warnings();
        final List<String> warnings = warned == null ? List.of() : warned;
        if (!refused.isEmpty()) {
            return new SettingsCheck(refused, warnings, Map.of(), null, null, null);
        }
        return new SettingsCheck(
                refused,
                warnings,
                lent,
                person,
                accountName(scheme, said),
                feature(scheme, said.feature()));
    }

    static Path installed(String scheme, @Nullable Path adapter) throws Refused {
        if (adapter == null) {
            throw new Refused("no transport for '" + scheme + "' is installed", 0);
        }
        return adapter;
    }

    void offered(String scheme, String verb, TransportDescription description) throws Refused {
        if (description != TransportDescription.UNKNOWN) {
            description.requireServes(verb);
        }
        if (!description.offers(verb)) {
            throw new Refused("the " + scheme + " transport does not offer " + verb, 69);
        }
    }

    /**
     * Refuses a verb that borrows from the vault; the caller asks only once it has found the vault
     * there and shut, so a transport that borrows nothing for the verb passes.
     */
    void lendable(String scheme, String verb, TransportDescription described) throws Refused {
        if (!borrows(scheme, described, verb).isEmpty()) {
            throw shut(scheme, verb);
        }
    }
}
