package org.fuin.porelo.app.messaging;

import static org.fuin.porelo.app.messaging.TransportLifecycle.badMembers;
import static org.fuin.porelo.app.messaging.TransportLifecycle.echoesCredential;
import static org.fuin.porelo.app.messaging.TransportRoster.entry;
import static org.fuin.porelo.app.messaging.TransportSettingsCheck.borrows;
import static org.fuin.porelo.app.messaging.TransportSettingsCheck.shut;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.account.CredentialAdapters;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.TransportLifecycle.Refused;
import org.fuin.porelo.app.messaging.TransportSettingsCheck.SettingsCheck;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.messaging.transport.SetupAnswer;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.ChosenEnvironment;
import org.jspecify.annotations.Nullable;

/** Runs lifecycle verbs and keeps their secrets out of what is said. */
final class TransportRun {
    private final TransportLifecycle.Parts parts;
    private final TransportDirectory transports;
    private final TransportVerbs verbs;
    private final Settings settingsReader;

    @FunctionalInterface
    interface Settings {
        @Nullable SettingsCheck read(String scheme, Map<String, Object> settings) throws Refused;
    }

    /** Where an answer holds secrets to keep, named by the record that reads it afterwards. */
    static final String SECRETS = member(SetupAnswer.builder().secrets(Map.of()));

    /** Where an answer holds the account the transport made. */
    static final String ACCOUNT = member(SetupAnswer.builder().account(Map.of()));

    private static final String SAID_LOGIN = member(SetupAnswer.builder().login(""));

    private static String member(final SetupAnswer.Builder only) {
        return only.build().toDocument().keySet().iterator().next();
    }

    TransportRun(
            TransportLifecycle.Parts parts,
            TransportDirectory transports,
            TransportVerbs verbs,
            Settings settings) {
        this.parts = parts;
        this.transports = transports;
        this.verbs = verbs;
        this.settingsReader = settings;
    }

    TransportDescription description(Path adapter) {
        return TransportDescription.of(verbs, adapter);
    }

    TransportDescription named(Path adapter) {
        return TransportDescription.named(verbs, adapter);
    }

    TransportDescription required(Path adapter) {
        return TransportDescription.required(verbs, adapter);
    }

    Optional<String> refusal(Path adapter) {
        return TransportDescription.refusal(verbs, adapter);
    }

    void retainAccountReaches() {
        for (final String scheme : transports.byName().keySet()) {
            retainedAccounts.put(scheme, parts.account(verbs, scheme));
        }
    }

    private final Map<String, TransportVerbs> retainedAccounts = new LinkedHashMap<>();

    /**
     * Runs the clear of one project that the account's clear asks for, fenced by the reaches the
     * account's projects had when they were retained, since a project cleared before has left none
     * of its own.
     */
    Map<?, ?> accountClear(
            String scheme, Map<String, Object> settings, Map<String, String> kept, String project)
            throws Refused {
        final Path adapter = transports.find(scheme);
        if (adapter == null) {
            throw new Refused("no transport for '" + scheme + "' is installed", 0);
        }
        return run(
                scheme,
                TransportDescription.of(verbs, adapter),
                settings,
                kept,
                retainedAccounts.get(scheme),
                "clear",
                "--project",
                project);
    }

    /**
     * Runs an offline project's setup behind the offline fence, which reaches nothing beyond the
     * namespace's own loopback, as every other verb of that project runs.
     */
    Map<?, ?> offlineSetup(
            String scheme, Map<String, Object> settings, Map<String, String> kept, String... verb)
            throws Refused {
        final Path adapter = transports.find(scheme);
        if (adapter == null) {
            throw new Refused("no transport for '" + scheme + "' is installed", 0);
        }
        return run(
                scheme,
                TransportDescription.of(verbs, adapter),
                settings,
                kept,
                verbs.reaching(List.of(), true),
                verb);
    }

    /** From this length a value is withheld inside a word too. */
    private static final int WHOLE_ANYWHERE = 8;

    private java.util.function.Consumer<String> saying =
            line -> {
                if (Offer.atTerminal()) {
                    System.err.println("porelo: " + line);
                }
            };

    /**
     * Says where what a transport says while it runs goes: a line each, cleaned and with what it
     * was handed withheld. By default a person at a terminal reads it, and nobody else.
     *
     * @param lines Takes each line.
     * @return What took them until now.
     */
    java.util.function.Consumer<String> saying(final java.util.function.Consumer<String> lines) {
        final java.util.function.Consumer<String> before = this.saying;
        this.saying = lines;
        return before;
    }

    /**
     * What the command runner puts before the end of an output too long to keep whole: an answer
     * that opens with it lost its start and is never read in part.
     */
    private static final java.util.regex.Pattern CUT =
            java.util.regex.Pattern.compile("\\[([0-9]+) bytes cut before this\\]\\n");

    /**
     * Reads what a verb borrows from the person's vault, for this one run: the credential that
     * answers the need the borrowed name states - a registration token, {@code chat} function
     * {@code register}, of the person's, at the instance of the server the settings name - and
     * nothing else, since a project's file names that server and any other credential would go to
     * whatever it chose. Not found, it goes without and the transport refuses for itself. Handed
     * back by no verb and kept by none: {@link #own} takes it out of what a verb prints.
     *
     * @return Name to value, as the transport named them.
     * @throws Refused If the vault is shut or cannot be read, which is not the same as not holding
     *     it, or if two credentials answer the need equally.
     */
    private Map<String, String> borrowed(
            String scheme,
            TransportDescription described,
            String verb,
            Map<String, Object> settings)
            throws Refused {
        final List<String> names = borrows(scheme, described, verb);
        if (names.isEmpty() || !parts.vault().get().exists()) {
            return Map.of();
        }
        final VaultFile.Opener opener = parts.opener().get().orElseThrow(() -> shut(scheme, verb));
        // Asked first, for what only the transport can say: which instance each name is lent at.
        // A transport that lends and offers no settings is lent nothing for it.
        final SettingsCheck said = settingsReader.read(scheme, settings);
        if (said == null) {
            return Map.of();
        }
        final Map<String, String> found = new LinkedHashMap<>();
        for (final String name : names) {
            final String address = said.lent().get(name);
            if (address == null) {
                continue;
            }
            final String lent = lentAt(scheme, verb, opener, address);
            if (lent != null) {
                found.put(name, lent);
            }
        }
        return found;
    }

    /** The person's credential at one instance, or {@code null} when they hold none there. */
    private @Nullable String lentAt(
            String scheme, String verb, VaultFile.Opener opener, String address) throws Refused {
        final CredentialNeed need;
        try {
            need =
                    new CredentialNeed(
                            Credential.Instance.at(scheme, address),
                            CredentialAdapters.CHAT,
                            CredentialAdapters.REGISTER,
                            NeedCredentials.PERSON,
                            null,
                            "token");
        } catch (CredentialException ex) {
            return null;
        }
        final Credential answering;
        try {
            answering = parts.credentials().get().answerKinds(need, Set.of("token"));
        } catch (NoCredential none) {
            return null;
        } catch (CredentialRefusal ex) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport borrows a credential for "
                            + need.words()
                            + ": "
                            + ex.getMessage(),
                    77);
        }
        if (!answering.instance().address().equals(need.instance().address())) {
            // One origin or none: a record that names no port stands for its host on any port, and
            // another port of a loopback host is another listener.
            return null;
        }
        try {
            return parts.credentials().get().value(answering, opener);
        } catch (org.fuin.porelo.vault.VaultException ex) {
            throw shut(scheme, verb);
        }
    }

    /**
     * What a verb printed, less anything holding what it borrowed: what it prints under {@code
     * secrets} and {@code account} is kept, and a credential that was only lent must not be, nested
     * or inside a longer value either.
     */
    private static Map<?, ?> own(Map<?, ?> said, Map<String, String> borrowed) {
        if (borrowed.isEmpty()) {
            return said;
        }
        final Map<Object, Object> kept = new LinkedHashMap<>(said);
        for (final String key : List.of(SECRETS, ACCOUNT)) {
            if (said.get(key) instanceof Map<?, ?> held) {
                final Map<Object, Object> rest = new LinkedHashMap<>(held);
                rest.entrySet()
                        .removeIf(
                                each ->
                                        borrowed.containsKey(String.valueOf(each.getKey()))
                                                || borrowed.values().stream()
                                                        .anyMatch(
                                                                String.valueOf(each.getValue())
                                                                        ::contains));
                kept.put(key, rest);
            }
        }
        return kept;
    }

    Map<?, ?> run(
            String scheme, Map<String, Object> settings, Map<String, String> kept, String... verb)
            throws Refused {
        final Path adapter = transports.find(scheme);
        if (adapter == null) {
            throw new Refused("no transport for '" + scheme + "' is installed", 0);
        }
        return run(scheme, TransportDescription.of(verbs, adapter), settings, kept, verb);
    }

    /** Keeps invocation and judgment on one capability snapshot. */
    Map<?, ?> run(
            String scheme,
            TransportDescription described,
            Map<String, Object> settings,
            Map<String, String> kept,
            String... verb)
            throws Refused {
        return run(scheme, described, settings, kept, (TransportVerbs) null, verb);
    }

    /** Retains an already-read project policy without changing how any verb is executed. */
    Map<?, ?> run(
            final String scheme,
            final TransportDescription described,
            final Map<String, Object> settings,
            final Map<String, String> kept,
            final @Nullable TransportVerbs scoped,
            final String... verb)
            throws Refused {
        final Path adapter = transports.find(scheme);
        if (adapter == null) {
            throw new Refused("no transport for '" + scheme + "' is installed", 0);
        }
        final List<String> arguments = new java.util.ArrayList<>();
        arguments.add(adapter.toString());
        arguments.addAll(List.of(verb));
        // The person's login, to a transport that takes it: every account it makes is suffixed by
        // it, so two persons' tasks of the same name never share one.
        // Never what setup answered, and never a machine's name: a person reaches the host from any
        // machine, and their Porelo runs once, in their own account there.
        // close names the login whose setup made the conversation itself.
        if ("members".equals(verb[0])
                && (!described.offers("members") || !described.takes(TransportInput.INPUT))) {
            throw new Refused(
                    "the " + scheme + " transport must offer members with secrets on stdin", 78);
        }
        final Map<String, String> borrowed = borrowed(scheme, described, verb[0], settings);
        final Map<String, String> secrets = new LinkedHashMap<>(kept);
        secrets.putAll(borrowed);
        if (!"settings".equals(verb[0])
                && !"part".equals(verb[0])
                && !"close".equals(verb[0])
                && described.takes(LOGIN)) {
            arguments.add("--" + LOGIN);
            arguments.add(login());
        }
        final CommandResult result;
        try {
            final TransportVerbs execution =
                    scoped != null ? scoped : parts.forCommand(verbs, scheme, List.of(verb));
            result =
                    execution.run(
                            TransportInput.handed(
                                    Command.of(arguments), described, settings, secrets),
                            line -> say(scheme, line, secrets));
        } catch (org.fuin.porelo.core.process.CommandException ex) {
            final @Nullable String unfenced = TransportFence.reachRefusal(ex);
            if (unfenced != null) {
                throw new Refused(
                        "the "
                                + scheme
                                + " transport could not run fenced: "
                                + StartStep.cleanLines(unfenced),
                        77);
            }
            throw ex.withStandardError(withheld(StartStep.cleanLines(ex.standardError()), secrets));
        } catch (final IllegalArgumentException ex) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport could not run fenced: "
                            + StartStep.cleanLines(String.valueOf(ex.getMessage())),
                    77);
        }
        if (!result.successful()) {
            // What it printed before failing may hold secrets it made; they are withheld too.
            // Cleaned first: a secret split by an escape sequence would be whole again once
            // cleaned.
            final Map<String, String> withheld = new LinkedHashMap<>(secrets);
            withheld.putAll(printed(result.standardOutput()));
            final String said =
                    withheld(StartStep.cleanLines(result.standardError()), withheld).strip();
            throw new Refused(
                    "the "
                            + scheme
                            + " transport could not "
                            + verb[0]
                            + " (exit "
                            + result.exitCode()
                            + (BoundedCommand.exhausted(result.standardError())
                                    ? ", it " + BoundedCommand.reached(BoundedCommand.ADAPTER)
                                    : "")
                            + ")"
                            + (said.isEmpty() ? "" : ": " + said),
                    result.exitCode(),
                    StartStep.cleanCause(said));
        }
        final java.util.regex.Matcher cut = CUT.matcher(result.standardOutput());
        if (cut.lookingAt()) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport answered "
                            + verb[0]
                            + " with more than the command runner keeps whole: "
                            + cut.group(1)
                            + " bytes were cut before the rest, which is not read in part",
                    76);
        }
        try {
            if (Json.parse(result.standardOutput()) instanceof Map<?, ?> said) {
                if ("members".equals(verb[0])
                        && echoesCredential(said, unspoken(described, secrets))) {
                    throw badMembers("answer containing a supplied credential");
                }
                return own(said, borrowed);
            }
        } catch (RuntimeException ex) {
            // Falls through to the refusal below; what it printed is never repeated - it may hold a
            // secret.
        }
        throw new Refused(
                "the "
                        + scheme
                        + " transport answered "
                        + verb[0]
                        + " with something that is not a"
                        + " JSON object",
                76);
    }

    /** What a setting kept among the secrets says when it only switches something. */
    private static final Set<String> SWITCHES = Set.of("on", "off");

    /**
     * What no answer may repeat: every value handed over but a switch's, which is a common word of
     * a name a person chose, and the login, which this call names openly in {@code --login} and a
     * list of members names as the person's own account.
     */
    private static Map<String, String> unspoken(
            final TransportDescription described, final Map<String, String> secrets)
            throws Refused {
        final Map<String, String> unspoken = new LinkedHashMap<>(secrets);
        unspoken.values().removeIf(SWITCHES::contains);
        if (described.takes(LOGIN)) {
            unspoken.values().removeIf(login()::equals);
        }
        return unspoken;
    }

    /** What a transport that takes this account's login lists in its {@code takes}. */
    static final String LOGIN = "login";

    /**
     * What a login looks like, as every other login rule of Porelo and the transports' own take it:
     * never an option, never blank, no dot and no upper case.
     */
    static final java.util.regex.Pattern LOGIN_NAME =
            java.util.regex.Pattern.compile("[a-z][a-z0-9-]{0,31}");

    /**
     * Returns this account's login on this host, which is the person's, as a transport that takes
     * it is given it.
     *
     * @return The login.
     * @throws Refused If it is no name a transport takes.
     */
    public static String login() throws Refused {
        return login(System.getProperty("user.name", ""));
    }

    /**
     * Refuses a person who would be shown as a task's agent: a line headed by that name would then
     * be read as the task's own words.
     *
     * @param person Whom the account is for.
     * @throws Refused If it begins with "Agent " or "agent-", in any case.
     */
    static void notAnAgent(final String person) throws Refused {
        if (agentLike(person)) {
            throw new Refused(
                    "'"
                            + person.replaceAll("\\p{Cntrl}", "?")
                            + "' is no name a person may join under: a name beginning with"
                            + " 'Agent ' or 'agent-' is a task's in the room",
                    64);
        }
    }

    /** Anything a room may show as nothing or as a space: separators, controls and formats. */
    private static final java.util.regex.Pattern INVISIBLE =
            java.util.regex.Pattern.compile("[\\s\\p{Z}\\p{Cc}\\p{Cf}]");

    /**
     * Returns whether a name would read as an agent's in the room: "agent" alone, or followed by a
     * space, a hyphen, an underscore or a dot, past anything invisible, in any case and width.
     */
    private static boolean agentLike(final String name) {
        final String seen =
                INVISIBLE
                        .matcher(
                                java.text.Normalizer.normalize(
                                        name, java.text.Normalizer.Form.NFKC))
                        .replaceAll(" ")
                        .stripLeading()
                        .toLowerCase(java.util.Locale.ROOT);
        return seen.equals("agent") || seen.matches("agent[ ._-].*");
    }

    /**
     * Returns a login as a transport is given it.
     *
     * @param login The account's login.
     * @return The login.
     * @throws Refused If it is no name a transport takes.
     */
    static String login(final String login) throws Refused {
        if (!LOGIN_NAME.matcher(login).matches()) {
            throw new Refused(
                    "'"
                            + login.replaceAll("\\p{Cntrl}", "?")
                            + "' is no login a transport takes: a lowercase letter, then lowercase"
                            + " letters, digits or '-', at most 32",
                    78);
        }
        return login;
    }

    /**
     * The secrets a verb printed on its standard output, under {@code secrets}, {@code account} or
     * {@code login}.
     */
    private static Map<String, String> printed(String stdout) {
        final Map<String, String> found = new LinkedHashMap<>();
        try {
            if (Json.parse(stdout) instanceof Map<?, ?> said) {
                for (final String key : List.of(SECRETS, ACCOUNT, SAID_LOGIN)) {
                    if (said.get(key) instanceof Map<?, ?> held) {
                        held.forEach(
                                (name, value) -> {
                                    if (value instanceof String text) {
                                        found.put(key + "." + name, text);
                                    }
                                });
                    }
                }
            }
        } catch (RuntimeException ex) {
            // Nothing readable was printed, so nothing printed can be withheld by its value.
        }
        return found;
    }

    private void say(final String scheme, final String line, final Map<String, String> secrets) {
        String safe = withheld(StartStep.cleanLines(line), secrets);
        safe = safe.strip();
        if (!safe.isEmpty()) {
            saying.accept(scheme + ": " + safe);
        }
    }

    /**
     * Takes every value a transport was handed out of what it said, line by line, as a key of many
     * lines comes back a line at a time, and in one pass, so a value is not looked for inside the
     * mark that replaced another.
     *
     * <p>A short value only where it stands alone: one short password is as much a secret as a long
     * one, and a value of one letter must not take that letter out of every word of the refusal.
     *
     * @param text What it said.
     * @param secrets What it was handed.
     * @return The text without them.
     */
    static String withheld(final String text, final Map<String, String> secrets) {
        final String values =
                secrets.values().stream()
                        .flatMap(String::lines)
                        .map(String::strip)
                        .filter(part -> !part.isEmpty())
                        .distinct()
                        .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                        .map(
                                part ->
                                        part.length() >= WHOLE_ANYWHERE
                                                ? java.util.regex.Pattern.quote(part)
                                                : "(?<![\\p{L}\\p{N}])"
                                                        + java.util.regex.Pattern.quote(part)
                                                        + "(?![\\p{L}\\p{N}])")
                        .collect(java.util.stream.Collectors.joining("|"));
        return values.isEmpty()
                ? text
                : java.util.regex.Pattern.compile(values).matcher(text).replaceAll("[withheld]");
    }

    void keep(String scheme, String scope, Map<?, ?> secrets) throws Refused {
        final Map<String, String> kept = new LinkedHashMap<>();
        secrets.forEach((name, value) -> kept.put(String.valueOf(name), String.valueOf(value)));
        for (final String name : kept.keySet()) {
            if (ChosenEnvironment.ofTelemetry(name)) {
                throw new Refused(
                        "the "
                                + scheme
                                + " transport hands back "
                                + name
                                + " to keep, which Porelo alone sets; nothing of it is kept",
                        76);
            }
        }
        final VaultEntry entry =
                new VaultEntry(Json.write(kept), "transport-secrets", Map.of("transport", scheme));
        update(scheme, all -> all.put(entry(scheme, scope), entry));
    }

    void forget(String scheme, String scope) throws Refused {
        update(scheme, all -> all.remove(entry(scheme, scope)));
    }

    void update(String scheme, java.util.function.Consumer<Map<String, VaultEntry>> change)
            throws Refused {
        final Optional<VaultFile.Opener> opener = parts.opener().get();
        if (opener.isEmpty()) {
            throw new Refused(
                    "the vault is locked, and what the "
                            + scheme
                            + " transport handed back goes into it;"
                            + " 'porelo vault unlock' at the machine",
                    0);
        }
        try {
            parts.vault()
                    .get()
                    .update(
                            opener.get(),
                            all -> {
                                change.accept(all);
                                return all;
                            });
        } catch (org.fuin.porelo.vault.VaultException ex) {
            throw new Refused("the vault cannot be written: " + ex.getMessage(), 0);
        }
    }
}
