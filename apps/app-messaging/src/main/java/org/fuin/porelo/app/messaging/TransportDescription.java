package org.fuin.porelo.app.messaging;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.app.mailbox.TransportContracts;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.AdapterWords;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.jspecify.annotations.Nullable;

/**
 * What a transport says about itself.
 *
 * <p>Asked rather than configured: an adapter is a package that arrives without Porelo being
 * rebuilt, so anything Porelo needs to know about it has to come from the adapter. Everything here
 * is a claim, and the two the host acts on are checked against what actually happens - a transport
 * that says it polls and fetches nothing has fetched nothing, and one that says it attests an owner
 * and does not write the file has its messages held.
 *
 * @param polls Whether {@code poll} is worth calling at all.
 * @param attests What it proves about a message it hands over. Empty for one that carries bytes.
 * @param confirms How far it can confirm a message: {@code handover}, {@code receipt} or {@code
 *     read}.
 * @param lifecycle The lifecycle verbs it offers - {@code setup}, {@code enroll}, {@code retire},
 *     {@code join}, {@code part}, {@code members} - empty for a transport that keeps no
 *     conversation of its own.
 * @param waitsOn What its setup waits on, or empty.
 * @param takes The options it takes beyond the ones every transport does - {@code login} for the
 *     person's login on its lifecycle verbs. An option it does not list is never passed: an unknown
 *     one is its 64. {@link TransportInput#INPUT} when it takes its secrets on its standard input.
 * @param lent The credentials it borrows from the person's vault, by name, with the verbs it
 *     borrows each for. Porelo keeps no list of verbs: only this says which.
 */
public record TransportDescription(
        boolean polls,
        List<String> attests,
        String confirms,
        List<String> lifecycle,
        List<String> takes,
        String waitsOn,
        Map<String, List<String>> lent,
        @Nullable AdapterDescription description) {

    /** What is assumed of a transport that cannot be asked: the least, so nothing is granted. */
    public static final TransportDescription UNKNOWN =
            new TransportDescription(false, List.of(), "", List.of(), List.of(), "");

    /** Constructs trusted local transport data without a borrowed credential. */
    public TransportDescription(
            boolean polls,
            List<String> attests,
            String confirms,
            List<String> lifecycle,
            List<String> takes,
            String waitsOn,
            Map<String, List<String>> lent) {
        this(polls, attests, confirms, lifecycle, takes, waitsOn, lent, null);
    }

    /** Refuses a function before a transport verb is launched. */
    public void requireServes(String function) {
        if (description == null) {
            throw new FunctionNotSupported("unreadable transport", "transport", function);
        }
        description.requireServes("transport", function);
    }

    /** What a socket's role is called: a short lower-case word, printed back to a person. */
    private static final Pattern ROLE = Pattern.compile("[a-z][a-z0-9-]{0,31}");

    /** What a credential a transport borrows is called: a variable's name, and nothing else. */
    private static final Pattern LENT_NAME = Pattern.compile("[A-Z][A-Z0-9_]*");

    /**
     * Constructor for a transport that borrows nothing from the person's vault.
     *
     * @param polls Whether {@code poll} is worth calling at all.
     * @param attests What it proves about a message it hands over.
     * @param confirms How far it can confirm a message.
     * @param lifecycle The lifecycle verbs it offers.
     * @param takes The options it takes beyond the common ones.
     * @param waitsOn What its setup waits on, or empty.
     */
    public TransportDescription(
            boolean polls,
            List<String> attests,
            String confirms,
            List<String> lifecycle,
            List<String> takes,
            String waitsOn) {
        this(polls, attests, confirms, lifecycle, takes, waitsOn, Map.of());
    }

    /**
     * Constructor for a transport with no lifecycle, the shape before transports kept a
     * conversation.
     *
     * @param polls Whether {@code poll} is worth calling at all.
     * @param attests What it proves about a message it hands over.
     */
    public TransportDescription(boolean polls, List<String> attests) {
        this(polls, attests, "", List.of(), List.of(), "");
    }

    /**
     * Constructor for a transport that takes no options beyond the common ones.
     *
     * @param polls Whether {@code poll} is worth calling at all.
     * @param attests What it proves about a message it hands over.
     * @param confirms How far it can confirm a message.
     * @param lifecycle The lifecycle verbs it offers.
     */
    public TransportDescription(
            boolean polls, List<String> attests, String confirms, List<String> lifecycle) {
        this(polls, attests, confirms, lifecycle, List.of(), "");
    }

    /**
     * Asks a transport to describe itself.
     *
     * @param runner How commands are run.
     * @param adapter The transport's executable.
     * @param limits The factors of the account that asks, which the transport is handed.
     * @return What it said, or {@link #UNKNOWN} when it could not be asked or did not answer with
     *     an object. An unreadable description grants no capabilities.
     */
    public static TransportDescription of(
            final CommandRunner runner,
            final Path adapter,
            final org.fuin.porelo.wire.LimitFactors limits) {
        try {
            return required(runner, adapter, limits);
        } catch (final RuntimeException ex) {
            return UNKNOWN;
        }
    }

    /**
     * Says why a transport's description cannot be used, for a feature that needs a function of it.
     *
     * @param verbs How the transport is run.
     * @param adapter The transport's executable.
     * @return The refusal, bounded and naming the program, or empty when the description is not
     *     refused (it could not be run, or it is fine and simply leaves the function out).
     */
    static java.util.Optional<String> refusal(final TransportVerbs verbs, final Path adapter) {
        try {
            named(verbs, adapter);
            return java.util.Optional.empty();
        } catch (final AdapterRefused ex) {
            return java.util.Optional.of(shown(ex, adapter));
        }
    }

    /**
     * Asks a transport to describe itself and refuses one that cannot be used, by name.
     *
     * @param verbs How the transport is run.
     * @param adapter The transport's executable.
     * @return What it said, checked against the transport contract, or {@link #UNKNOWN} when it
     *     could not be run.
     * @throws AdapterRefused When its description names no service, an unknown contract or version,
     *     an unknown function, or lacks the mandatory one.
     */
    static TransportDescription named(final TransportVerbs verbs, final Path adapter) {
        try {
            return required(verbs, adapter, verbs.limits());
        } catch (final AdapterRefused ex) {
            throw ex;
        } catch (final RuntimeException ex) {
            // It could not be run at all: nothing is granted, and the verb's own failure says why.
            return UNKNOWN;
        }
    }

    /**
     * Asks a transport to describe itself through verbs that carry their starter's factors.
     *
     * @param verbs How the transport is run.
     * @param adapter The transport's executable.
     * @return What it said, or {@link #UNKNOWN}, as {@link #of(CommandRunner, Path,
     *     org.fuin.porelo.wire.LimitFactors)}.
     */
    static TransportDescription of(final TransportVerbs verbs, final Path adapter) {
        return of(verbs, adapter, verbs.limits());
    }

    /** As {@link #required(CommandRunner, Path, org.fuin.porelo.wire.LimitFactors)}, by verbs. */
    static TransportDescription required(final TransportVerbs verbs, final Path adapter) {
        return required(verbs, adapter, verbs.limits());
    }

    /** Cleanup and live reads must distinguish execution failure from an unsupported verb. */
    static TransportDescription required(
            final CommandRunner runner,
            final Path adapter,
            final org.fuin.porelo.wire.LimitFactors limits) {
        return required(runner, adapter, limits, TransportContracts.KNOWN);
    }

    /** Asks and checks against the contracts the caller holds. */
    static TransportDescription required(
            final CommandRunner runner,
            final Path adapter,
            final org.fuin.porelo.wire.LimitFactors limits,
            final List<ServiceContract> known) {
        final String said;
        try {
            said = describeText(runner, adapter, limits);
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            throw ex;
        } catch (final RuntimeException ex) {
            return UNKNOWN;
        }
        return read(adapter, said, known);
    }

    private static String describeText(
            final CommandRunner runner,
            final Path adapter,
            final org.fuin.porelo.wire.LimitFactors limits) {
        final CommandResult result =
                TransportVerbs.of(runner, limits)
                        .reaching(List.of(), true)
                        .run(Command.of(adapter.toString(), "describe"));
        if (!result.successful()) {
            throw new org.fuin.porelo.core.process.CommandException(result.command(), result);
        }
        return result.standardOutput();
    }

    /**
     * Asks a transport for the sockets it reports as serving on, by role.
     *
     * @param runner How commands are run.
     * @param adapter The transport's executable.
     * @param limits The factors of the account that asks.
     * @return Each role's absolute path, in the order reported; empty when it reports none.
     * @throws AdapterRefused When its description is refused, so a socket it names is never taken
     *     from a description Porelo does not accept.
     * @throws org.fuin.porelo.core.process.CommandException When it cannot be asked.
     */
    public static Map<String, Path> socketsOf(
            final CommandRunner runner,
            final Path adapter,
            final org.fuin.porelo.wire.LimitFactors limits) {
        final String said = describeText(runner, adapter, limits);
        read(adapter, said);
        return sockets(said);
    }

    /**
     * Reads the sockets a description reports; its shape was checked when it was read.
     *
     * @param json The description.
     * @return Each role's absolute path, in the order reported.
     */
    static Map<String, Path> sockets(final String json) {
        final Map<String, Path> reported = new LinkedHashMap<>();
        if (Json.parseExact(json) instanceof Map<?, ?> said
                && said.get("sockets") instanceof List<?> listed) {
            for (final Object each : listed) {
                if (each instanceof Map<?, ?> row
                        && row.get("role") instanceof String role
                        && row.get("path") instanceof String path) {
                    reported.putIfAbsent(role, Path.of(path));
                }
            }
        }
        return reported;
    }

    /** Reads the executable's description before any capability is granted. */
    public static TransportDescription read(Path adapter, String json) {
        return read(adapter, json, TransportContracts.KNOWN);
    }

    /** Reads against the contracts the caller holds, including a later minor in contract tests. */
    static TransportDescription read(Path adapter, String json, List<ServiceContract> known) {
        try {
            if (Json.parseExact(json) instanceof Map<?, ?> said) {
                final Map<String, Object> common = new LinkedHashMap<>();
                said.forEach((key, value) -> common.put(String.valueOf(key), value));
                final AdapterDescription description =
                        AdapterDescription.parse(common, adapter.toString()).checked(known);
                requireNamedByFile(adapter, description);
                final List<String> attests =
                        said.get("attests") instanceof List<?> listed
                                ? listed.stream().map(String::valueOf).toList()
                                : List.of();
                final List<String> lifecycle =
                        said.get("lifecycle") instanceof List<?> verbs
                                ? verbs.stream().map(String::valueOf).toList()
                                : List.of();
                final List<String> takes =
                        said.get("takes") instanceof List<?> options
                                ? new java.util.ArrayList<>(
                                        options.stream().map(String::valueOf).toList())
                                : new java.util.ArrayList<>();
                // Announced as its own field: it shows a person a line of Porelo's, passed as
                // --shown.
                if (Boolean.TRUE.equals(said.get(TransportSend.SHOWN))) {
                    takes.add(TransportSend.SHOWN);
                }
                // Its secrets on its input rather than in its environment.
                if (TransportInput.ON_INPUT.equals(said.get("secrets"))) {
                    takes.add(TransportInput.INPUT);
                }
                // And a person's words in the room, and a task's direct chats.
                for (final String flag :
                        List.of(
                                TransportConversations.PERSONS,
                                TransportConversations.DIRECT,
                                TransportSend.MENTION,
                                TransportConversations.WAITS,
                                TransportConversations.CONVERSATIONS,
                                TransportLifecycle.DISPLAY)) {
                    if (Boolean.TRUE.equals(said.get(flag))) {
                        takes.add(flag);
                    }
                }
                final boolean polls = Boolean.TRUE.equals(said.get("poll"));
                final String confirms = said.get("confirms") instanceof String c ? c : "";
                requireAgreement(adapter, description, polls, confirms, lifecycle);
                requireShapes(adapter, said);
                return new TransportDescription(
                        polls,
                        attests,
                        confirms,
                        lifecycle,
                        takes,
                        said.get("waitsOn") instanceof String wait
                                ? StartStep.cleanWaitingOn(wait)
                                : "",
                        lent(said.get("credentials")),
                        description);
            }
        } catch (final AdapterRefused ex) {
            throw ex;
        } catch (final RuntimeException ex) {
            throw new AdapterRefused(
                    AdapterRefused.Reason.DESCRIBE_MALFORMED,
                    "The transport " + adapter + " did not describe itself as a JSON object");
        }
        throw new AdapterRefused(
                AdapterRefused.Reason.DESCRIBE_MALFORMED,
                "The transport " + adapter + " did not describe itself as a JSON object");
    }

    /**
     * Refuses a description whose {@code sockets} or {@code keeps} are misshapen. Porelo runs
     * neither; the host's connect command takes a socket from {@code sockets} and a backup reads
     * {@code keeps}, so their shape is held here before either is used.
     */
    private static void requireShapes(final Path adapter, final Map<?, ?> said) {
        final Object sockets = said.get("sockets");
        if (sockets != null) {
            boolean shaped = sockets instanceof List<?> listed && listed.size() <= 16;
            if (shaped) {
                final java.util.Set<String> roles = new java.util.HashSet<>();
                for (final Object each : (List<?>) sockets) {
                    shaped =
                            shaped
                                    && each instanceof Map<?, ?> row
                                    && row.get("role") instanceof String role
                                    && ROLE.matcher(role).matches()
                                    && roles.add(role)
                                    && row.get("path") instanceof String path
                                    && path.startsWith("/")
                                    && path.chars().noneMatch(Character::isISOControl)
                                    && Path.of(path).equals(Path.of(path).normalize());
                }
            }
            if (!shaped) {
                throw malformed(adapter, "sockets");
            }
        }
        final Object keeps = said.get("keeps");
        if (keeps != null) {
            boolean shaped = keeps instanceof Map<?, ?> map && map.size() <= 8;
            if (shaped) {
                for (final Map.Entry<?, ?> each : ((Map<?, ?>) keeps).entrySet()) {
                    shaped =
                            shaped
                                    && each.getKey() instanceof String
                                    && each.getValue() instanceof List<?> arguments
                                    && !arguments.isEmpty()
                                    && arguments.size() <= 16
                                    && arguments.stream().allMatch(String.class::isInstance);
                }
            }
            if (!shaped) {
                throw malformed(adapter, "keeps");
            }
        }
    }

    private static AdapterRefused malformed(final Path adapter, final String member) {
        return new AdapterRefused(
                AdapterRefused.Reason.DESCRIBE_MALFORMED,
                AdapterWords.shown("The transport " + adapter + " gives a misshapen " + member));
    }

    /** Refuses a description that calls the transport by another name than its directory's. */
    private static void requireNamedByFile(
            final Path adapter, final AdapterDescription description) {
        final String name = TransportDirectory.name(adapter);
        if (!name.equals(description.adapter())) {
            throw new AdapterRefused(
                    AdapterRefused.Reason.DESCRIBE_MALFORMED,
                    AdapterWords.shown(
                            "The transport "
                                    + adapter
                                    + " calls itself '"
                                    + description.adapter()
                                    + "', and its directory is named '"
                                    + name
                                    + "'"));
        }
    }

    /**
     * Says a refusal in words a person can read: the program's own text made plain and bounded.
     *
     * @param ex The refusal.
     * @return Its message, as one bounded printable line.
     */
    static String shown(final RuntimeException ex) {
        return AdapterWords.shown(String.valueOf(ex.getMessage()));
    }

    /**
     * Says a refusal as {@link #shown(RuntimeException)} does, naming the program it is about.
     *
     * @param ex The refusal.
     * @param program The transport's executable.
     * @return Its message and the program, as one bounded printable line.
     */
    public static String shown(final RuntimeException ex, final Path program) {
        return AdapterWords.shown(ex.getMessage() + " (" + program + ")");
    }

    /**
     * Refuses a description whose transport-specific members claim what its functions leave out.
     */
    private static void requireAgreement(
            final Path adapter,
            final AdapterDescription description,
            final boolean polls,
            final String confirms,
            final List<String> lifecycle) {
        final List<String> missing = new java.util.ArrayList<>();
        if (polls && !description.serves("transport", "poll")) {
            missing.add("poll");
        }
        if (("receipt".equals(confirms) || "read".equals(confirms))
                && !description.serves("transport", "receipt")) {
            missing.add("receipt");
        }
        if ("read".equals(confirms) && !description.serves("transport", "read")) {
            missing.add("read");
        }
        for (final String verb : lifecycle) {
            if (!description.serves("transport", verb)) {
                missing.add(verb);
            }
        }
        if (!missing.isEmpty()) {
            throw new AdapterRefused(
                    AdapterRefused.Reason.DESCRIBE_MALFORMED,
                    "The transport "
                            + adapter
                            + " announces "
                            + String.join(", ", missing)
                            + " without naming the function in its transport service");
        }
    }

    /**
     * Reads which credentials a transport borrows. An entry with no {@code lent}, one that is not a
     * list of strings, or one whose name is no variable's lends nothing.
     */
    private static Map<String, List<String>> lent(final @Nullable Object credentials) {
        final Map<String, List<String>> lent = new LinkedHashMap<>();
        if (credentials instanceof List<?> listed) {
            for (final Object each : listed) {
                if (each instanceof Map<?, ?> credential
                        && credential.get("name") instanceof String name
                        && LENT_NAME.matcher(name).matches()
                        && credential.get("lent") instanceof List<?> verbs
                        && verbs.stream().allMatch(String.class::isInstance)) {
                    lent.put(name, verbs.stream().map(String.class::cast).toList());
                }
            }
        }
        return lent;
    }

    /**
     * Says what this transport borrows from the person's vault for a verb. Only a transport that
     * takes its secrets on its input is lent anything: in its environment, another process of the
     * account would read the person's credential too.
     *
     * @param verb The verb.
     * @return The names it gave; empty when it borrows nothing for this verb.
     */
    List<String> lentOn(final String verb) {
        if (!takes(TransportInput.INPUT)) {
            return List.of();
        }
        return lent.entrySet().stream()
                .filter(credential -> credential.getValue().contains(verb))
                .map(Map.Entry::getKey)
                .toList();
    }

    /**
     * Says whether this transport promised to prove who owned a message.
     *
     * @return {@code true} when {@code attests} lists it.
     */
    public boolean attestsOwner() {
        return attests.contains(OwnerAttestation.ATTESTS);
    }

    /**
     * Says whether this transport keeps a conversation of its own - a room - that Porelo sets up
     * and enrolls tasks into.
     *
     * @return {@code true} when it offers {@code setup}.
     */
    public boolean keepsConversation() {
        return offers("setup");
    }

    /**
     * Says whether this transport offers a lifecycle verb.
     *
     * @param verb A lifecycle verb, including {@code members} for a live room read.
     * @return {@code true} when it listed it.
     */
    public boolean offers(String verb) {
        return lifecycle.contains(verb)
                && (description == null || description.serves("transport", verb));
    }

    /**
     * Says whether this transport takes an option beyond the common ones.
     *
     * @param option {@code login}.
     * @return {@code true} when it listed it.
     */
    public boolean takes(String option) {
        return takes.contains(option);
    }
}
