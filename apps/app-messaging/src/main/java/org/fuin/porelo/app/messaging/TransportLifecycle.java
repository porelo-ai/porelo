package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.base.CredentialAdapters;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.GitCredentialNames;
import org.fuin.porelo.app.base.LentEntry;
import org.fuin.porelo.app.base.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.base.TaskReservations;
import org.fuin.porelo.app.base.TransportDirectory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;

/**
 * Runs a transport's lifecycle - including {@code setup}, {@code enroll}, {@code retire}, {@code
 * join}, {@code part} and {@code members} - for a transport that keeps a conversation of its own,
 * and keeps what it hands back.
 *
 * <p><strong>Porelo knows no transport here.</strong> What a room is, how an account is made, which
 * server runs where: all the transport's, behind its lifecycle verbs. Porelo hands each verb the
 * project's settings for it as JSON on stdin, exactly as {@code mail.transports.<scheme>} says
 * them, and the secrets it kept as environment variables; it keeps the {@code secrets} and {@code
 * account} a verb prints in the account's vault, opaque, and hands them back as they were printed.
 *
 * <p><strong>Three scopes, three entries, none ever in a task:</strong> the account's ({@code
 * transport/<scheme>/account}, only for the lifecycle verbs), a project's ({@code
 * transport/<scheme>/project/<p>}, what {@code poll} reads), and a task's ({@code
 * transport/<scheme>/task/<t>}, what {@code send}, {@code read} and {@code receipt} read).
 *
 * <p><strong>A fourth thing is only borrowed:</strong> a secret of the person's that {@code
 * describe} says a verb needs is read from their vault for that one run and kept nowhere of the
 * transport's. See {@link #borrowed}.
 */
public final class TransportLifecycle {

    /** What a transport could not do, said in its own words and with its exit code. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final int code;

        private final String cause;

        private final boolean vaultShut;

        private final boolean beingTakenOut;

        Refused(String message, int code) {
            this(message, code, StartStep.cleanCause(message));
        }

        Refused(String message, int code, String cause) {
            this(message, code, cause, false);
        }

        private Refused(String message, int code, String cause, boolean vaultShut) {
            this(message, code, cause, vaultShut, false);
        }

        private Refused(
                String message, int code, String cause, boolean vaultShut, boolean beingTakenOut) {
            super(message);
            this.code = code;
            this.cause = cause;
            this.vaultShut = vaultShut;
            this.beingTakenOut = beingTakenOut;
        }

        /**
         * A part of the installation the conversation needs is being taken out, so the transport
         * was never run; answers 75.
         */
        private static Refused takenOut(String message) {
            return new Refused(message, 75, StartStep.cleanCause(message), false, true);
        }

        /**
         * Says whether a part of the installation the conversation needs is being taken out, which
         * a 75 of the transport's own, a temporary failure, is not.
         *
         * @return {@code true} when the transport was not run for that reason.
         */
        boolean beingTakenOut() {
            return beingTakenOut;
        }

        /** The vault could not lend what a verb borrows, so the transport was never run. */
        private static Refused lendingShut(String message) {
            return new Refused(message, 77, StartStep.cleanCause(message), true);
        }

        /**
         * Returns the transport's exit code: 75 temporary, 77 refused, 78 configuration missing.
         *
         * @return The code, or 0 when it never ran; 77 too when it never ran because the vault
         *     could not lend it what it borrows, which {@link #vaultShut()} tells apart.
         */
        public int code() {
            return code;
        }

        /**
         * Says whether the vault could not lend what the verb borrows. A command that answers every
         * refusal of the transport alike still answers this one as itself.
         *
         * @return {@code true} when the transport was not run for that reason.
         */
        boolean vaultShut() {
            return vaultShut;
        }

        /** Public for the tests that use it, which live in another package. */
        public String cause() {
            return cause;
        }
    }

    /**
     * What {@code setup} said of a project's conversation.
     *
     * @param conversation What a peer address {@code <scheme>:} stands for, handed to {@code send}
     *     as {@code --to}.
     * @param reaches The hosts the project's messages reach through this transport.
     * @param login The person's login this account goes by there, as the transport kept it, or "".
     * @param admitted Whether this machine is in the conversation. False on a shared server until a
     *     person there has let this machine's account in; absent from what the transport said means
     *     true.
     * @param address This machine's account there, as the server names it, or "".
     * @param room The conversation as a person names it - an alias or the id the settings give - or
     *     "".
     */
    record Conversation(
            String conversation,
            List<String> reaches,
            String login,
            boolean admitted,
            String address,
            String room) {

        /**
         * Constructor for a conversation this machine is in, as a transport without a shared server
         * says it.
         *
         * @param conversation What a peer address stands for.
         * @param reaches The hosts the project's messages reach.
         */
        Conversation(String conversation, List<String> reaches) {
            this(conversation, reaches, "", true, "", "");
        }

        private static Conversation of(Map<?, ?> said) {
            return new Conversation(
                    text(said.get("conversation")),
                    said.get("reaches") instanceof List<?> hosts
                            ? hosts.stream().map(String::valueOf).toList()
                            : List.of(),
                    text(said.get("login")),
                    !Boolean.FALSE.equals(said.get("admitted")),
                    text(said.get("address")),
                    text(said.get("room")));
        }

        private static String text(@org.jspecify.annotations.Nullable Object value) {
            return value instanceof String said ? said : "";
        }
    }

    private final PoreloContext context;

    private final TransportDirectory transports;

    /** Where a host's files are; another place only in a test. */
    private final Path hostFiles;

    private final TransportVerbs verbs;

    private final Map<String, TransportVerbs> retainedAccounts = new LinkedHashMap<>();

    /** From this length a value is withheld inside a word too. */
    private static final int WHOLE_ANYWHERE = 8;

    private java.util.function.Consumer<String> saying =
            line -> {
                if (Offer.atTerminal()) {
                    System.err.println("porelo: " + line);
                }
            };

    /**
     * Constructor.
     *
     * @param context Where the vault and the state are, and how commands run.
     * @param transports Where the adapters are.
     */
    public TransportLifecycle(PoreloContext context, TransportDirectory transports) {
        this(context, transports, OrganizationProjects.HOST_FILES);
    }

    /**
     * Constructor with the host's files elsewhere, for a test.
     *
     * @param context Where the vault and the state are, and how commands run.
     * @param transports Where the adapters are.
     * @param hostFiles Where a host's files are.
     */
    TransportLifecycle(PoreloContext context, TransportDirectory transports, Path hostFiles) {
        this(context, transports, hostFiles, TransportVerbs.programs(context.runner()));
    }

    /**
     * Resolves namespace tools separately from launching them, so tests need no installed tools.
     */
    TransportLifecycle(
            final PoreloContext context,
            final TransportDirectory transports,
            final Path hostFiles,
            final java.util.function.Function<String, Path> programs) {
        this.context = context;
        this.transports = transports;
        this.hostFiles = hostFiles;
        this.verbs = new TransportVerbs(context.runner(), programs, context.limits());
    }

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
     * Sets up a project's conversation on a transport, or confirms it: run every time, it keeps
     * what exists.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param settings What the project says to this transport, or an empty map.
     * @return What the conversation is and what it reaches.
     * @throws Refused If the transport refused, or its secrets cannot be kept.
     */
    public Conversation setup(String scheme, String project, Map<String, Object> settings)
            throws Refused {
        return setup(scheme, project, settings, false);
    }

    /**
     * Sets up a project's conversation, telling the transport when it may reach nothing beyond this
     * machine.
     *
     * <p><strong>{@code --loopback-only}</strong> for an offline project: the transport refuses
     * (78) before it contacts anything but this machine's loopback. Checking {@code reaches}
     * afterwards alone came too late - the transport had already reached out (found on 2026-09-30).
     * Both hold: the transport is told, and what it says it reaches is still checked.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param settings What the project says to this transport.
     * @param loopbackOnly Whether the project is offline.
     * @return What the conversation is and what it reaches.
     * @throws Refused If the transport refused, or its secrets cannot be kept.
     */
    Conversation setup(
            String scheme, String project, Map<String, Object> settings, boolean loopbackOnly)
            throws Refused {
        lendable(scheme, "setup");
        writable(scheme);
        // One setup of the account at a time, its secrets read inside: a start that gives the
        // transport none has it make an account of its own, and starts at once each did.
        final Conversation[] found = new Conversation[1];
        final Refused[] refused = new Refused[1];
        try {
            FileLocks.holding(
                    lockOf(accountFile(scheme)),
                    () -> {
                        try {
                            found[0] = setupHeld(scheme, project, settings, loopbackOnly);
                        } catch (Refused ex) {
                            refused[0] = ex;
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport's account could not be set up alone: "
                            + ex.getMessage(),
                    0);
        }
        if (refused[0] != null) {
            throw refused[0];
        }
        return java.util.Objects.requireNonNull(found[0], "a setup that was not refused answers");
    }

    /** Where the account's lock lies, beside the transport's state. */
    private Path accountFile(String scheme) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("account");
    }

    /** Runs the transport's setup and keeps what it said; under the account's lock. */
    private Conversation setupHeld(
            String scheme, String project, Map<String, Object> settings, boolean loopbackOnly)
            throws Refused {
        // The account's and the project's, as they were printed: so it keeps what it made - the
        // project's relay
        // - rather than making it again (asked on 2026-09-30).
        final String accountScope = accountScope(scheme, settings);
        final Map<String, String> given = given(scheme, project, accountScope);
        final Map<?, ?> said =
                run(scheme, settings, given, loopbackOnly, "setup", "--project", project);
        final Conversation found = Conversation.of(said);
        if (loopbackOnly) {
            // What it says it reaches is checked here, after every setup, not only before a task
            // enrolls: a setup through the daemon or a join is checked nowhere else. Before
            // anything
            // is kept: the project's secrets in the vault would start polling a server elsewhere.
            final List<String> away =
                    found.reaches().stream()
                            .filter(host -> !TaskConversations.loopback(host))
                            .toList();
            if (!away.isEmpty()) {
                throw new Refused(
                        "an offline project's messages never leave this machine, and its "
                                + scheme
                                + " conversation reaches "
                                + String.join(", ", away)
                                + "; give it a conversation on this machine's loopback",
                        77);
            }
        }
        if (said.get("account") instanceof Map<?, ?> account && !account.isEmpty()) {
            keep(scheme, accountScope, account);
        }
        if (said.get("secrets") instanceof Map<?, ?> secrets && !secrets.isEmpty()) {
            keep(scheme, "project/" + project, secrets);
        }
        // Kept even when this machine is not admitted yet: the account the transport registered is
        // in the vault by now, and the name a person needs to let it in is in what is remembered.
        remember(scheme, project, found);
        return found;
    }

    /**
     * Enrolls a task into its project's conversation, or confirms it.
     *
     * @param scheme The transport.
     * @param project The task's project.
     * @param task The task's container.
     * @param settings What the project says to this transport.
     * @throws Refused If the transport refused, or its secrets cannot be kept.
     */
    public void enroll(String scheme, String project, String task, Map<String, Object> settings)
            throws Refused {
        enroll(scheme, project, task, settings, false);
    }

    /**
     * Enrolls a task, telling the transport when it may reach nothing beyond this machine, shown by
     * its short name.
     *
     * @param scheme The transport.
     * @param project The task's project.
     * @param task The task's container.
     * @param settings What the project says to this transport.
     * @param loopbackOnly Whether the project is offline.
     * @throws Refused If the transport refused, or its secrets cannot be kept.
     */
    void enroll(
            String scheme,
            String project,
            String task,
            Map<String, Object> settings,
            boolean loopbackOnly)
            throws Refused {
        enroll(scheme, project, task, null, settings, loopbackOnly);
    }

    /**
     * Enrolls a task under its agent's name in the room, where the transport shows one.
     *
     * <p>The name is chosen and recorded under the addresses file's lock, around the transport's
     * enroll: two starts at once would otherwise both take one agent's name, and a head would name
     * two tasks. A name a task of the project holds stays its own until it is retired.
     *
     * @param scheme The transport.
     * @param project The task's project.
     * @param task The task's container.
     * @param agent The task's agent, or {@code null} to show it by its short name.
     * @param settings What the project says to this transport.
     * @param loopbackOnly Whether the project is offline.
     * @throws Refused If the transport refused, or its secrets or its name cannot be kept.
     */
    public void enroll(
            String scheme,
            String project,
            String task,
            @Nullable String agent,
            Map<String, Object> settings,
            boolean loopbackOnly)
            throws Refused {
        lendable(scheme, "enroll");
        writable(scheme);
        try (FeatureHeld _ = featureHeld(scheme, settings)) {
            enrollHeld(scheme, project, task, agent, settings, loopbackOnly);
        }
    }

    /**
     * Enrolls a task as {@link #enroll(String, String, String, String, Map, boolean)} does, for a
     * caller that holds the conversation's feature already, from before its setup on.
     */
    void enrollHeld(
            String scheme,
            String project,
            String task,
            @Nullable String agent,
            Map<String, Object> settings,
            boolean loopbackOnly)
            throws Refused {
        lendable(scheme, "enroll");
        writable(scheme);
        final Map<String, String> given = given(scheme, project, settings);
        final Path adapter = transports.find(scheme);
        final boolean shows =
                adapter != null && TransportDescription.of(verbs, adapter).takes(DISPLAY);
        final Path file = addressesFile(scheme, project);
        final Path shown = displaysFile(scheme, project);
        final Refused[] refused = new Refused[1];
        try {
            FileLocks.holding(
                    lockOf(file),
                    () -> {
                        try {
                            enrolled(
                                    scheme,
                                    project,
                                    task,
                                    agent,
                                    settings,
                                    loopbackOnly,
                                    given,
                                    shows,
                                    file,
                                    shown);
                        } catch (Refused ex) {
                            refused[0] = ex;
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            // A name nobody recorded could be handed to the next task as well.
            throw new Refused(
                    "the names of "
                            + project
                            + "'s tasks in its "
                            + scheme
                            + " conversation could not be kept: "
                            + ex.getMessage(),
                    0);
        }
        if (refused[0] != null) {
            throw refused[0];
        }
    }

    /** Runs the transport's enroll and records what it said; under the addresses file's lock. */
    private void enrolled(
            String scheme,
            String project,
            String task,
            @Nullable String agent,
            Map<String, Object> settings,
            boolean loopbackOnly,
            Map<String, String> given,
            boolean shows,
            Path file,
            Path shownFile)
            throws Refused, IOException {
        final Map<String, String> held = new LinkedHashMap<>(names(shownFile));
        final String shown =
                shows
                        ? display(
                                enrollmentTask(project, task),
                                task,
                                agent,
                                heldWithEarlier(project, held, file))
                        : null;
        final String named = contractName(project, task);
        final List<String> verb =
                new java.util.ArrayList<>(List.of("enroll", "--project", project, "--task", named));
        if (shown != null) {
            verb.add("--display");
            verb.add(shown);
        }
        final Map<?, ?> said =
                run(scheme, settings, given, loopbackOnly, verb.toArray(String[]::new));
        if (said.get("secrets") instanceof Map<?, ?> secrets && !secrets.isEmpty()) {
            keep(scheme, "task/" + task, secrets);
        }
        Directories.create(file.getParent());
        final Path enrolledFile = enrolledFile(scheme, project);
        final Map<String, String> enrolledAs = new LinkedHashMap<>(names(enrolledFile));
        if (!named.equals(task) && !named.equals(enrolledAs.get(task))) {
            // Retire must give the transport the name the account was made under.
            Directories.create(enrolledFile.getParent());
            enrolledAs.put(task, named);
            whole(enrolledFile, Json.write(enrolledAs));
        }
        final Path leavesFile = leavesFile(scheme, project);
        final Map<String, String> leaving = new LinkedHashMap<>(names(leavesFile));
        final boolean leavesNow = Boolean.TRUE.equals(said.get("leaves"));
        if (leavesNow != "true".equals(leaving.get(task))) {
            Directories.create(leavesFile.getParent());
            if (leavesNow) {
                leaving.put(task, "true");
            } else {
                leaving.remove(task);
            }
            whole(leavesFile, Json.write(leaving));
        }
        if (shown != null && !shown.equals(held.get(task))) {
            Directories.create(shownFile.getParent());
            held.put(task, shown);
            whole(shownFile, Json.write(held));
        }
        if (said.get("address") instanceof String address && !address.isBlank()) {
            // How the task is named in the conversation - not a secret - so what is sent to it can
            // be asked about: 'receipt --by' takes it. Under the lock: two tasks of a project
            // started at once each wrote the file as it read it, and one task's address was lost.
            try {
                final Map<String, String> addresses = new LinkedHashMap<>(names(file));
                addresses.put(task, address);
                whole(file, Json.write(addresses));
            } catch (IOException ex) {
                // The task takes part all the same; only whether it read something cannot be asked.
            }
        }
    }

    /**
     * Returns the name a task has in a transport's contract: {@code porelo-<project>-<task>} from
     * the task its identity names, so a room reads it as the project's task; the container itself
     * where no identity names one.
     */
    private String contractName(String project, String container) throws IOException {
        // Never from the name's beginning: porelo-<project>-a_x is project <project>'s task x
        // under the short name <project>-a, not its task a_x.
        final String own = enrollmentTask(project, container);
        return own == null ? container : ContainerName.contract(project, own);
    }

    private @Nullable String enrollmentTask(String project, String container) throws IOException {
        final String logical = TaskRecipients.task(context, container, project);
        if (logical != null) return logical;
        if (!container.matches(ContainerName.NAME_PATTERN)) return null;
        final var pending = new TaskReservations(context).unmade(container);
        return pending != null && project.equals(pending.project()) ? pending.task() : null;
    }

    /**
     * Returns the names held, with each task enrolled before names were recorded holding the one
     * its enroll was given then, "Agent" and its short name: the room still shows it so.
     */
    private Map<String, String> heldWithEarlier(
            String project, Map<String, String> held, Path addresses) {
        final Map<String, String> all = new LinkedHashMap<>(held);
        for (final String enrolled : names(addresses).keySet()) {
            final String then = agentName(TaskRecipients.task(context, enrolled, project));
            if (then != null) {
                all.putIfAbsent(enrolled, then);
            }
        }
        return all;
    }

    /** What a transport announces when its enroll takes the name the room shows for a task. */
    static final String DISPLAY = "display";

    /** The most characters a name the room shows may have. */
    private static final int DISPLAY_LENGTH = 64;

    /** An agent's name as a room may show it: lowercase words joined by hyphens. */
    private static final java.util.regex.Pattern AGENT =
            java.util.regex.Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");

    /**
     * Returns the name a task is to be shown by in its project's room: "Agent" and its own name
     * ("Agent Pi" for the task {@code pi}, whatever agent runs it), the name a line headed for it
     * reaches; the agent's name follows in brackets only where another task of the project holds
     * the first. A task that holds a name keeps it, unless it is the agent-name form it was given
     * before the room showed tasks by their own names.
     *
     * @param task The verified logical task.
     * @param container The actual container.
     * @param agent The task's agent, or {@code null} when it is not known.
     * @param held The names the project's enrolled tasks hold, by container.
     * @return It, or {@code null} when no name fits that no other task holds.
     */
    static @Nullable String display(
            final @Nullable String task,
            final String container,
            final @Nullable String agent,
            final Map<String, String> held) {
        final String agentForm =
                agent != null && AGENT.matcher(agent).matches() ? capitalized(agent) : null;
        final String named = agentName(task);
        final java.util.Set<String> others = new java.util.HashSet<>();
        held.forEach(
                (other, name) -> {
                    if (!other.equals(container)) {
                        others.add(name.toLowerCase(java.util.Locale.ROOT));
                    }
                });
        final String own = held.get(container);
        // A name the task holds stays, unless another task holds it too or it is the agent's form
        // the room gave before it showed tasks by their own names.
        if (own != null
                && !others.contains(own.toLowerCase(java.util.Locale.ROOT))
                && !earlierForm(task, agent, own)) {
            return own;
        }
        // A container of another form has no name of its own to show: then its agent's, as before.
        final String first = named != null ? named : agentForm;
        if (first == null || first.length() > DISPLAY_LENGTH) {
            return null;
        }
        if (!others.contains(first.toLowerCase(java.util.Locale.ROOT))) {
            return first;
        }
        final String within =
                named != null && agentForm != null
                        ? agentForm.substring("Agent ".length())
                        : task == null || task.isEmpty() ? container : task;
        // Numbered where two short names cut to one: a task shown by no name of its own is shown
        // by its account, which no head names.
        for (int number = 1; number <= held.size() + 1; number++) {
            final String suffix = number == 1 ? "" : "-" + number;
            final String before =
                    ContainerName.shortened(
                            first, DISPLAY_LENGTH - " ()".length() - suffix.length() - 1);
            final int room = DISPLAY_LENGTH - before.length() - " ()".length();
            final String cut = ContainerName.shortened(within, room - suffix.length());
            if (cut.isEmpty()) {
                return null;
            }
            final String second = before + " (" + cut + suffix + ")";
            if (!others.contains(second.toLowerCase(java.util.Locale.ROOT))) {
                return second;
            }
        }
        return null;
    }

    /**
     * Says whether a name a task holds is the agent's form the room gave it before it showed tasks
     * by their own names: "Agent Scout" for a task not called scout, or "Agent Scout (fix)" with
     * its short name in lower case. A name the room gives now, or one a person chose, is not.
     *
     * @param task The verified logical task.
     * @param agent The task's agent, or {@code null} when it is not known.
     * @param own The name it holds.
     * @return {@code true} when the task is to be given its own name instead.
     */
    static boolean earlierForm(
            final @Nullable String task, final @Nullable String agent, final String own) {
        final String agentForm =
                agent != null && AGENT.matcher(agent).matches() ? capitalized(agent) : null;
        final String named = agentName(task);
        if (agentForm == null || named == null) {
            return false;
        }
        if (own.equals(agentForm)) {
            return !own.equals(named);
        }
        final String start = agentForm + " (";
        return own.startsWith(start)
                && own.length() > start.length()
                && !Character.isUpperCase(own.charAt(start.length()));
    }

    /** Returns the room name for a verified logical task, without decoding a container. */
    static @Nullable String agentName(final @Nullable String task) {
        if (task == null || !task.matches(org.fuin.porelo.core.project.Project.TASK_NAME_PATTERN)) {
            return null;
        }
        final String shown = capitalized(task);
        return shown.length() <= DISPLAY_LENGTH ? shown : null;
    }

    /** Returns "Agent" and a hyphenated name with each word capitalized, preserving empty words. */
    private static String capitalized(final String name) {
        final StringBuilder shown = new StringBuilder("Agent ");
        final String[] words = name.split("-", -1);
        for (int i = 0; i < words.length; i++) {
            if (i > 0) {
                shown.append('-');
            }
            if (!words[i].isEmpty()) {
                shown.append(Character.toUpperCase(words[i].charAt(0)))
                        .append(words[i], 1, words[i].length());
            }
        }
        return shown.toString();
    }

    /**
     * Returns the names the room shows for a project's enrolled tasks, as their enroll chose them.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Task container to its name; empty when none was given one.
     */
    Map<String, String> displays(String scheme, String project) {
        return names(displaysFile(scheme, project));
    }

    /**
     * Returns the recorded room displays a wake can use without asking a transport or the vault.
     */
    List<String> displayNames(final String project, final String container) throws IOException {
        final Path directory = context.paths().xdg().state().resolve("transport");
        if (!Files.isDirectory(directory)) {
            return TaskRecipients.displays(
                    TaskRecipients.task(context, container, project), container, Map.of());
        }
        try (var schemes = Files.list(directory)) {
            final List<Map<String, String>> rooms =
                    schemes.filter(Files::isDirectory)
                            .map(path -> path.getFileName().toString())
                            .filter(
                                    scheme ->
                                            Files.isRegularFile(state(scheme, project))
                                                    || Files.isRegularFile(
                                                            displaysFile(scheme, project))
                                                    || Files.isRegularFile(
                                                            addressesFile(scheme, project)))
                            .map(scheme -> displays(scheme, project))
                            .toList();
            return rooms.isEmpty()
                    ? TaskRecipients.displays(
                            TaskRecipients.task(context, container, project), container, Map.of())
                    : rooms.stream()
                            .flatMap(
                                    room ->
                                            TaskRecipients.displays(
                                                    TaskRecipients.task(
                                                            context, container, project),
                                                    container,
                                                    room)
                                                    .stream())
                            .distinct()
                            .toList();
        }
    }

    /**
     * Returns how each enrolled task of a project is named in its conversation, as {@code enroll}
     * said.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Task container to its address; empty when the transport named none.
     */
    Map<String, String> addresses(String scheme, String project) {
        return names(addressesFile(scheme, project));
    }

    /**
     * Returns who has joined a project's conversation, as {@code join} named their account.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Person to their account.
     */
    Map<String, String> people(String scheme, String project) {
        return names(peopleFile(scheme, project));
    }

    /**
     * Returns the members of an organization's project, where the transport hands over persons'
     * words and they are kept in the room: by its members verb, or by the host on its own server.
     * Their words are then taken without a join.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Their host accounts; empty where the transport hands over no persons' words, or the
     *     project is no organization's placed here.
     */
    java.util.Set<String> persons(String scheme, String project) {
        final Path adapter = transports.find(scheme);
        if (adapter == null) {
            return java.util.Set.of();
        }
        final TransportDescription described = TransportDescription.of(verbs, adapter);
        if (!described.takes(TransportConversations.PERSONS)) {
            return java.util.Set.of();
        }
        try {
            if (described.offers("members")) {
                return ProjectMembers.admitted(context, project);
            }
            // Kept in the room by the host on its own server, where the transport offers no
            // members verb: asking for one there heard nobody.
            // Only the host's file says so, never this account's own record, which it may write
            // and which a lock-out leaves behind.
            return ProjectMembers.admittedOnTheHost(
                    new OrganizationProjects(
                            context.paths().projects().organizationProjects(), hostFiles),
                    GateSupport.byName(context, project),
                    scheme);
        } catch (ProjectMembers.Withheld | RuntimeException ex) {
            // An unreadable admission decision grants nobody access by their host account.
            return java.util.Set.of();
        }
    }

    /**
     * Returns who is heard in a project's conversation now: who joined, and each person taken by
     * their host account while the project's members still names them. Who was taken is kept apart
     * from who joined, so a person the file drops is heard no more and answered no more at once,
     * and a later join is never undone by it.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param persons The project's admitted members, as {@link #persons} read them.
     * @return Person to their account.
     */
    Map<String, String> heard(String scheme, String project, java.util.Set<String> persons) {
        final Map<String, String> people = admittedJoins(scheme, project);
        // Unreadable, it names nobody: only admitted joins are heard.
        names(takenFile(scheme, project))
                .forEach(
                        (person, user) -> {
                            if (persons.contains(person)
                                    && !people.containsKey(person)
                                    && !people.containsValue(user)) {
                                people.put(person, user);
                            }
                        });
        return people;
    }

    /** A join counts only while admitted; its record stays for a later unlock. */
    private Map<String, String> admittedJoins(String scheme, String project) {
        final Map<String, String> people = new LinkedHashMap<>(people(scheme, project));
        if (people.isEmpty()) {
            return people;
        }
        try {
            if (ProjectMembers.listed(context, project)) {
                people.keySet().retainAll(ProjectMembers.admitted(context, project));
            }
            return people;
        } catch (ProjectMembers.Withheld | RuntimeException ex) {
            // An unreadable access decision cannot count as permission to hear a joined account.
            return new LinkedHashMap<>();
        }
    }

    /**
     * Returns who is heard in a project's conversation, reading the persons only when somebody was
     * taken by their host account: a listing of who joined never runs the transport.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Person to their account.
     */
    Map<String, String> heard(String scheme, String project) {
        if (!Files.exists(takenFile(scheme, project))) {
            return admittedJoins(scheme, project);
        }
        return heard(scheme, project, persons(scheme, project));
    }

    /**
     * Keeps the account a person writes under, the first time they are taken by their host account,
     * so a task can answer them; apart from who joined, under a lock of its own.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param person Their host account.
     * @param user The account the conversation knows them by.
     */
    void remember(String scheme, String project, String person, String user) {
        final Path taken = takenFile(scheme, project);
        try {
            Directories.create(taken.getParent());
            FileLocks.holding(
                    lockOf(taken),
                    () -> {
                        final Map<String, String> kept = new LinkedHashMap<>(names(taken));
                        if (!kept.containsKey(person) && !kept.containsValue(user)) {
                            kept.put(person, user);
                            whole(taken, Json.write(kept));
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            // Taken all the same; only answering them by name waits for the next time.
        }
    }

    private static Path lockOf(Path file) {
        return file.resolveSibling("." + file.getFileName() + ".lock");
    }

    private Path takenFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("taken")
                .resolve(project + ".json");
    }

    private Path peopleFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("members")
                .resolve(project + ".json");
    }

    private Path displaysFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("displays")
                .resolve(project + ".json");
    }

    /** Whether the transport's enroll said this task leaves its room when it stops. */
    private boolean leaves(String scheme, String project, String task) {
        // And holds secrets to retire it with: a locked vault shows none, and a task is never
        // released while its account could not be taken out.
        return "true".equals(names(leavesFile(scheme, project)).get(task))
                && !secrets(scheme, "task/" + task).isEmpty();
    }

    /** Each task whose enroll said it leaves its room when it stops. */
    private Path leavesFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("leaves")
                .resolve(project + ".json");
    }

    /** Each task's container and the name it was enrolled under, where the two differ. */
    private Path enrolledFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("enrolled")
                .resolve(project + ".json");
    }

    private Path addressesFile(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("addresses")
                .resolve(project + ".json");
    }

    private static Map<String, String> names(Path file) {
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                    instanceof Map<?, ?> read) {
                final Map<String, String> names = new LinkedHashMap<>();
                read.forEach((key, value) -> names.put(String.valueOf(key), String.valueOf(value)));
                return names;
            }
        } catch (IOException | RuntimeException ex) {
            // Unreadable: nobody is named.
        }
        return Map.of();
    }

    /**
     * Retires a task from its project's conversation and forgets its secrets. A task the transport
     * holds nothing for is left as it is.
     *
     * @param scheme The transport.
     * @param project The task's project.
     * @param task The task's container.
     * @param settings What the project says to this transport.
     * @throws Refused If the transport refused; its secrets are then kept, so it can be retried.
     */
    /**
     * Takes a stopped task out of its room where its next enroll brings it back: where the
     * transport's enroll said the task {@code leaves}, by its retire. Elsewhere nothing is asked,
     * since a retire there may end the account for good.
     *
     * @param scheme The transport.
     * @param project The task's project.
     * @param task The task.
     * @param settings The transport's settings in the project.
     * @return Whether the task left.
     * @throws Refused When the transport refused.
     */
    boolean leave(String scheme, String project, String task, Map<String, Object> settings)
            throws Refused {
        // The enroll's own answer for this task alone: another setup's may not have said it, and a
        // retire there would end the account for good.
        if (!leaves(scheme, project, task)) {
            return false;
        }
        retire(scheme, project, task, settings);
        return true;
    }

    /**
     * Returns the tasks enrolled at a transport in a project: those this machine keeps a name, an
     * address or secrets for.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return The tasks' containers, sorted.
     */
    java.util.Set<String> enrolled(String scheme, String project) {
        final java.util.Set<String> tasks =
                new java.util.TreeSet<>(names(addressesFile(scheme, project)).keySet());
        tasks.addAll(names(displaysFile(scheme, project)).keySet());
        tasks.addAll(names(enrolledFile(scheme, project)).keySet());
        final Optional<VaultFile.Opener> opener = context.opener();
        if (opener.isPresent() && context.vault().exists()) {
            final String prefix = entry(scheme, "task/");
            try {
                for (final String name : VaultCache.read(context.vault(), opener.get()).keySet()) {
                    if (name.startsWith(prefix) && owns(project, name.substring(prefix.length()))) {
                        tasks.add(name.substring(prefix.length()));
                    }
                }
            } catch (org.fuin.porelo.vault.VaultException ex) {
                // What the files name is still swept; the secrets' own are at the next sweep.
            }
        }
        return tasks;
    }

    /**
     * Has each task enrolled in a project that is not here any more leave its room, as {@link
     * #leave} has a stopped one: its container ended without a stop - it exited, crashed, or the
     * machine was off. A task left is released, so the next sweep finds it no more.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param settings The transport's settings in the project.
     * @param here Whether a task is here still: it runs, or a start of it has not finished. Asked
     *     again for each task right before it leaves, so a start begun since is not taken out.
     * @param failed Told each task the transport could not take out now, and why; it is tried again
     *     at the next sweep.
     * @return The tasks that left.
     */
    List<String> leaveEnded(
            String scheme,
            String project,
            Map<String, Object> settings,
            java.util.function.Predicate<String> here,
            java.util.function.BiConsumer<String, String> failed) {
        final List<String> left = new java.util.ArrayList<>();
        for (final String task : enrolled(scheme, project)) {
            // The cheap question first, from the record already read: a task whose enroll did not
            // say it leaves never does, so it costs no look at the containers.
            if (!leaves(scheme, project, task)) {
                continue;
            }
            final Refused[] refused = new Refused[1];
            try {
                // Looked at and left under the name's lock a start takes too: a start that began
                // after the look would have its fresh account forgotten by this retire.
                final boolean gone =
                        new TaskReservations(context)
                                .mutate(
                                        task,
                                        () -> {
                                            if (here.test(task)) {
                                                return Boolean.FALSE;
                                            }
                                            try {
                                                return leave(scheme, project, task, settings);
                                            } catch (Refused ex) {
                                                refused[0] = ex;
                                                return Boolean.FALSE;
                                            }
                                        });
                if (gone) {
                    left.add(task);
                } else if (refused[0] != null) {
                    failed.accept(task, refused[0].getMessage());
                }
            } catch (TaskReservations.ContainerNameTaken ex) {
                // A start of it holds the name: it is here.
            } catch (IOException ex) {
                failed.accept(task, "its name could not be locked: " + ex.getMessage());
            } catch (RuntimeException ex) {
                // Its words are not passed on: a process's output may quote what it was lent.
                failed.accept(task, "the transport could not be run");
            }
        }
        return left;
    }

    /** Public for the tests that use it, which live in another package. */
    public void retire(String scheme, String project, String task, Map<String, Object> settings)
            throws Refused {
        lendable(scheme, "retire");
        final Map<String, String> own = secrets(scheme, "task/" + task);
        if (!own.isEmpty()) {
            final Map<String, String> given = given(scheme, project, settings);
            given.putAll(own);
            final String named = names(enrolledFile(scheme, project)).getOrDefault(task, task);
            run(scheme, settings, given, false, "retire", "--project", project, "--task", named);
            forget(scheme, "task/" + task);
        }
        // Only once its account is gone: until then a head of its name still reaches it.
        release(scheme, project, task);
        // What its direct chats were polled into ends with its account, held secrets or not.
        final Path direct =
                context.paths()
                        .xdg()
                        .state()
                        .resolve("transport")
                        .resolve(scheme)
                        .resolve("direct")
                        .resolve(task);
        try {
            if (Files.exists(direct, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                // Not following links: a link in it is removed, never what it points to.
                try (var walk = Files.walk(direct)) {
                    for (final Path path :
                            walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        } catch (IOException | java.io.UncheckedIOException ex) {
            throw new Refused(
                    "what its direct chats left, "
                            + direct
                            + ", could not be removed: "
                            + ex.getMessage(),
                    0);
        }
    }

    /** Frees the name a retired task held in the room, under the addresses file's lock. */
    private void release(String scheme, String project, String task) {
        final Path shown = displaysFile(scheme, project);
        if (!Files.isRegularFile(shown)
                && !Files.isRegularFile(addressesFile(scheme, project))
                && !Files.isRegularFile(enrolledFile(scheme, project))) {
            return;
        }
        try {
            FileLocks.holding(
                    lockOf(addressesFile(scheme, project)),
                    () -> {
                        final Map<String, String> held = new LinkedHashMap<>(names(shown));
                        if (held.remove(task) != null) {
                            whole(shown, Json.write(held));
                        }
                        // Its address too: a task enrolled before names were recorded holds by it.
                        final Path file = addressesFile(scheme, project);
                        final Map<String, String> addresses = new LinkedHashMap<>(names(file));
                        if (addresses.remove(task) != null) {
                            whole(file, Json.write(addresses));
                        }
                        final Path enrolled = enrolledFile(scheme, project);
                        final Map<String, String> named = new LinkedHashMap<>(names(enrolled));
                        if (named.remove(task) != null) {
                            whole(enrolled, Json.write(named));
                        }
                        final Path leaving = leavesFile(scheme, project);
                        final Map<String, String> leavers = new LinkedHashMap<>(names(leaving));
                        if (leavers.remove(task) != null) {
                            whole(leaving, Json.write(leavers));
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            // Held a while longer: a name kept too long is shown with the short name, never twice.
        }
    }

    /**
     * Clears a project's conversation, or with no project the account's, and forgets what Porelo
     * kept for it.
     *
     * <p>The transport's {@code clear} runs where its {@code describe} offers it; Porelo's own
     * entries go either way: kept, a task started again after the transport had cleared ran no
     * {@code setup} and stayed outside a conversation that was gone. A project's are its own and
     * its tasks'; the account's is cleared only with no project, after the last.
     *
     * @param scheme The transport.
     * @param project The project, or {@code null} for the account.
     * @param settings What the project says to this transport; empty for the account.
     * @return What the transport said it removed.
     * @throws Refused If the transport refused; what Porelo kept is then kept too, so it can be
     *     retried.
     */
    public List<String> clear(String scheme, @Nullable String project, Map<String, Object> settings)
            throws Refused {
        final List<String> removed = new java.util.ArrayList<>();
        final Path adapter = transports.find(scheme);
        final TransportDescription described;
        try {
            described =
                    adapter == null
                            ? TransportDescription.UNKNOWN
                            : TransportDescription.required(verbs, adapter);
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport's description could not run fenced; "
                            + "check pasta, nftables and the transport, then retry cleanup",
                    77);
        } catch (final org.fuin.porelo.wire.adapter.AdapterRefused ex) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport's description was refused: "
                            + TransportDescription.shown(ex, adapter)
                            + "; fix the transport, then retry cleanup",
                    77);
        }
        if (adapter != null && described == TransportDescription.UNKNOWN) {
            throw new Refused(
                    "the " + scheme + " transport's description could not be read; retry cleanup",
                    77);
        }
        if (adapter != null && described.offers("clear")) {
            if (project == null) {
                // Every account kept for the transport, the one made before there was one per
                // server included, is handed to the transport's own clear and forgotten only once
                // that has succeeded; no settings are asked, a whole clear names no project.
                final Map<String, Map<String, String>> kept = accountRecords(scheme);
                if (kept.isEmpty()) {
                    clearOnce(scheme, settings, Map.of(), null, removed);
                }
                for (final Map.Entry<String, Map<String, String>> each : kept.entrySet()) {
                    clearOnce(scheme, settings, each.getValue(), null, removed);
                    forget(scheme, each.getKey());
                }
            } else {
                final Map<String, String> given =
                        new LinkedHashMap<>(secrets(scheme, accountScope(scheme, settings)));
                given.putAll(secrets(scheme, "project/" + project));
                clearOnce(scheme, settings, given, project, removed);
            }
        }
        if (!context.vault().exists() || context.opener().isEmpty()) {
            return removed;
        }
        if (project == null) {
            forgetAccounts(scheme);
            return removed;
        }
        try {
            new TaskReservations(context)
                    .locked(
                            () -> {
                                final String tasks =
                                        TaskSecrets.TRANSPORT_PREFIX + scheme + "/task/";
                                context.vault()
                                        .update(
                                                context.opener().orElseThrow(),
                                                all -> {
                                                    all.remove(entry(scheme, "project/" + project));
                                                    all.keySet()
                                                            .removeIf(
                                                                    name ->
                                                                            name.startsWith(tasks)
                                                                                    && owns(
                                                                                            project,
                                                                                            name
                                                                                                    .substring(
                                                                                                            tasks
                                                                                                                    .length())));
                                                    return all;
                                                });
                                return Boolean.TRUE;
                            });
        } catch (IOException | org.fuin.porelo.vault.VaultException ex) {
            throw new Refused("Task credentials could not be cleared: " + ex.getMessage(), 0);
        }
        try {
            Files.deleteIfExists(state(scheme, project));
            Files.deleteIfExists(addressesFile(scheme, project));
            Files.deleteIfExists(displaysFile(scheme, project));
            Files.deleteIfExists(takenFile(scheme, project));
            Files.deleteIfExists(
                    context.paths()
                            .xdg()
                            .state()
                            .resolve("transport")
                            .resolve(scheme)
                            .resolve("members")
                            .resolve(project + ".json"));
        } catch (IOException ex) {
            throw new Refused(
                    "what this machine kept of the "
                            + scheme
                            + " conversation of "
                            + project
                            + " could not be removed: "
                            + ex.getMessage(),
                    0);
        }
        return removed;
    }

    /** Holds setup-derived endpoints in memory while an account clear removes its projects. */
    public void retainAccountReaches() {
        for (final String scheme : transports.byName().keySet()) {
            retainedAccounts.put(scheme, verbs.account(context, scheme));
        }
    }

    /**
     * Lets a person into a project's conversation, and returns what they are to be shown, once.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param person Whom the account is for.
     * @param reset Whether to give an existing one a new password.
     * @param settings What the project says to this transport.
     * @return What the transport printed: {@code login} and {@code shown}. Never kept.
     * @throws Refused If the transport refused.
     */
    Map<?, ?> join(
            String scheme,
            String project,
            String person,
            boolean reset,
            Map<String, Object> settings)
            throws Refused {
        return join(scheme, project, person, reset, settings, false);
    }

    /**
     * Lets a person in, telling the transport when it may reach nothing beyond this machine.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param person Whom the account is for.
     * @param reset Whether to give an existing one a new password.
     * @param settings What the project says to this transport.
     * @param loopbackOnly Whether the project is offline.
     * @return What the transport printed.
     * @throws Refused If the transport refused.
     */
    Map<?, ?> join(
            String scheme,
            String project,
            String person,
            boolean reset,
            Map<String, Object> settings,
            boolean loopbackOnly)
            throws Refused {
        return join(scheme, project, person, reset, settings, loopbackOnly, false);
    }

    /**
     * Lets a person in, asking for the person's access token instead of a password when asked to.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param person Whom the account is for.
     * @param reset Whether to give an existing one a new password.
     * @param settings What the project says to this transport.
     * @param loopbackOnly Whether the project is offline.
     * @param token Whether the transport answers the access token in {@code secrets}, and no
     *     password anywhere.
     * @return What the transport printed.
     * @throws Refused If the transport refused.
     */
    Map<?, ?> join(
            String scheme,
            String project,
            String person,
            boolean reset,
            Map<String, Object> settings,
            boolean loopbackOnly,
            boolean token)
            throws Refused {
        return join(scheme, project, person, reset, settings, loopbackOnly, token, null);
    }

    /**
     * Lets a person in under the name the conversation shows for them.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param person Whom the account is for.
     * @param reset Whether to give an existing one a new password.
     * @param settings What the project says to this transport.
     * @param loopbackOnly Whether the project is offline.
     * @param token Whether the transport answers the access token in {@code secrets}, and no
     *     password anywhere.
     * @param display The name shown for the person, checked by the transport, or {@code null} for
     *     the transport's own.
     * @return What the transport printed.
     * @throws Refused If the transport refused.
     */
    Map<?, ?> join(
            String scheme,
            String project,
            String person,
            boolean reset,
            Map<String, Object> settings,
            boolean loopbackOnly,
            boolean token,
            @Nullable String display)
            throws Refused {
        notAnAgent(person, display);
        final Map<String, String> given = given(scheme, project, settings);
        final java.util.List<String> verb =
                new java.util.ArrayList<>(
                        java.util.List.of("join", "--project", project, "--person", person));
        if (reset) {
            verb.add("--reset");
        }
        if (token) {
            verb.add("--token");
        }
        if (display != null) {
            verb.add("--display");
            verb.add(display);
        }
        return run(scheme, settings, given, loopbackOnly, verb.toArray(String[]::new));
    }

    /**
     * Removes a person from a conversation, with the same secrets and settings as join.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param person Whom to remove.
     * @param settings What the project says to this transport.
     * @param loopbackOnly Whether the project is offline.
     * @return What the transport removed or kept, or an empty object when nothing remained.
     * @throws Refused If part is not offered or the transport refused.
     */
    public Map<?, ?> part(
            String scheme,
            String project,
            String person,
            Map<String, Object> settings,
            boolean loopbackOnly)
            throws Refused {
        // Listed by a join before persons were checked, a name read as an option is one.
        login(person);
        final Path adapter = transports.find(scheme);
        if (adapter == null || !TransportDescription.of(verbs, adapter).offers("part")) {
            throw new Refused(
                    adapter == null
                            ? "the " + scheme + " transport does not offer part"
                            : TransportDescription.refusal(verbs, adapter)
                                    .map(why -> "the " + scheme + " transport was refused: " + why)
                                    .orElse("the " + scheme + " transport does not offer part"),
                    0);
        }
        final Map<String, String> given = given(scheme, project, settings);
        return run(
                scheme,
                settings,
                given,
                loopbackOnly,
                "part",
                "--project",
                project,
                "--person",
                person);
    }

    /**
     * What the command runner puts before the end of an output too long to keep whole: an answer
     * that opens with it lost its start and is never read in part.
     */
    private static final java.util.regex.Pattern CUT =
            java.util.regex.Pattern.compile("\\[([0-9]+) bytes cut before this\\]\\n");

    private static final int ROOM_ID_LENGTH = 1024;

    private static final int SHOWN_LENGTH = 256;

    /**
     * Reads current membership without making a room or keeping any of the transport's answer.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param settings What the project says to this transport.
     * @param loopbackOnly Whether the project is offline.
     * @return The judged room and its members, with an empty room before setup.
     * @throws Refused If the verb is unsupported, the transport refuses or its answer is invalid.
     */
    RoomMembers members(
            String scheme, String project, Map<String, Object> settings, boolean loopbackOnly)
            throws Refused {
        final Path adapter = transports.find(scheme);
        if (adapter == null) {
            throw new Refused("no transport for '" + scheme + "' is installed", 0);
        }
        final TransportDescription described = TransportDescription.of(verbs, adapter);
        if (!described.offers("members") || !described.takes(TransportInput.INPUT)) {
            throw new Refused(
                    TransportDescription.refusal(verbs, adapter)
                            .map(why -> "the " + scheme + " transport was refused: " + why)
                            .orElse(
                                    "the "
                                            + scheme
                                            + " transport must offer members with secrets on"
                                            + " stdin"),
                    78);
        }
        final Map<?, ?> said;
        try {
            said =
                    run(
                            scheme,
                            described,
                            settings,
                            given(scheme, project, settings),
                            loopbackOnly,
                            verbs.knownProject(context, scheme, project, loopbackOnly),
                            "members",
                            "--project",
                            project);
        } catch (final IllegalArgumentException
                | org.fuin.porelo.core.process.CommandException ex) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport's members could not run fenced: "
                            + StartStep.cleanLines(String.valueOf(ex.getMessage())),
                    77);
        }
        return judgedMembers(said, project, described.takes(LOGIN), containersOf(scheme, project));
    }

    /** Each name a task was enrolled under, to the container it is. */
    private Map<String, String> containersOf(String scheme, String project) {
        final Map<String, String> containers = new LinkedHashMap<>();
        names(enrolledFile(scheme, project))
                .forEach((container, named) -> containers.put(named, container));
        return containers;
    }

    private RoomMembers judgedMembers(
            Map<?, ?> said, String project, boolean takesLogin, Map<String, String> enrolledAs)
            throws Refused {
        if (!(said.get("members") instanceof List<?> listed)) {
            throw badMembers("members must be a list");
        }
        final String room =
                said.containsKey("room") ? memberText(said, "room", ROOM_ID_LENGTH, true) : "";
        if (room.isEmpty() && !listed.isEmpty()) {
            throw badMembers("room is absent for a nonempty members list");
        }
        final List<RoomMembers.Member> members = new java.util.ArrayList<>();
        final java.util.Set<String> ids = new java.util.HashSet<>();
        final java.util.Set<String> tasks = new java.util.HashSet<>();
        final String ownLogin = takesLogin ? login() : "";
        java.util.@Nullable Set<String> containers = null;
        for (final Object each : listed) {
            if (!(each instanceof Map<?, ?> row)) {
                throw badMembers("member must be an object");
            }
            final String id = memberText(row, "id", ROOM_ID_LENGTH, false);
            final String shown = memberText(row, "shown", SHOWN_LENGTH, true);
            final String state = memberText(row, "state", 6, false);
            final String kind = memberText(row, "kind", 6, false);
            if (!java.util.Set.of("join", "invite").contains(state)) {
                throw badMembers("state must be join or invite");
            }
            if (!java.util.Set.of("task", "person", "helper", "other").contains(kind)) {
                throw badMembers("kind must be task, person, helper or other");
            }
            if (!ids.add(id)) {
                throw badMembers("duplicate member id");
            }
            if (!"task".equals(kind)) {
                if (row.containsKey("task")) {
                    throw badMembers("task is allowed only on kind task");
                }
                members.add(new RoomMembers.Member(id, shown, state, kind, null));
                continue;
            }
            final String named = memberText(row, "task", ContainerName.MAX_LENGTH, false);
            final String task = enrolledAs.getOrDefault(named, named);
            if (takesLogin) {
                final String owner = memberText(row, LOGIN, 32, false);
                if (!LOGIN_NAME.matcher(owner).matches()) {
                    throw badMembers("login is not a login name");
                }
                if (!ownLogin.equals(owner)) {
                    continue;
                }
            }
            if (containers == null) {
                // One host snapshot, only when a task of this account needs verification.
                containers =
                        new TaskInventory(context)
                                .tasks().stream()
                                        .filter(eachTask -> project.equals(eachTask.project()))
                                        .map(TaskInventory.Task::name)
                                        .collect(java.util.stream.Collectors.toSet());
            }
            if (!containers.contains(task)) {
                throw badMembers("task is not a recorded container of project " + project);
            }
            if (!tasks.add(task)) {
                throw badMembers("duplicate task container");
            }
            members.add(new RoomMembers.Member(id, shown, state, kind, task));
        }
        return new RoomMembers(room, members);
    }

    private static String memberText(Map<?, ?> row, String field, int longest, boolean empty)
            throws Refused {
        if (!(row.get(field) instanceof String text)
                || text.length() > longest
                || !empty && text.isBlank()
                || text.codePoints().anyMatch(Character::isISOControl)) {
            throw badMembers(
                    field + " must be a control-free string of at most " + longest + " characters");
        }
        return text;
    }

    private static Refused badMembers(String detail) {
        return new Refused("the transport answered members with an invalid " + detail, 76);
    }

    /** Even a successful display field must not carry a credential supplied on this invocation. */
    private static boolean echoesCredential(@Nullable Object value, Map<String, String> secrets) {
        return switch (value) {
            case String text -> !withheld(text, secrets).equals(text);
            case Map<?, ?> map ->
                    map.entrySet().stream()
                            .anyMatch(
                                    entry ->
                                            echoesCredential(entry.getKey(), secrets)
                                                    || echoesCredential(entry.getValue(), secrets));
            case List<?> list -> list.stream().anyMatch(each -> echoesCredential(each, secrets));
            case null -> false;
            default -> false;
        };
    }

    /**
     * Returns what {@code setup} said last of a project's conversation.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return It, or {@code null} when it was never set up.
     */
    @Nullable Conversation conversation(String scheme, String project) {
        final Path file = state(scheme, project);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                    instanceof Map<?, ?> read) {
                return Conversation.of(read);
            }
        } catch (IOException | RuntimeException ex) {
            // Unreadable: set up again.
        }
        return null;
    }

    private boolean owns(String project, String container) {
        if (!container.matches(ContainerName.NAME_PATTERN)) return false;
        final var identity = TaskRecipients.lookup(context, container, null);
        if (identity instanceof TaskIdentities.Found found) {
            return project.equals(found.identity().project());
        }
        if (identity instanceof TaskIdentities.Refused refused
                && refused.reason() == TaskIdentities.Reason.MISSING) {
            final var owner = new TaskReservations(context).owner(container);
            return owner != null && project.equals(owner.project());
        }
        return false;
    }

    /**
     * Returns the secrets kept for a scope.
     *
     * @param scheme The transport.
     * @param scope {@code account}, {@code project/<p>} or {@code task/<t>}.
     * @return The variables, empty when nothing is kept or the vault is locked.
     */
    public Map<String, String> secrets(String scheme, String scope) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty() || !context.vault().exists()) {
            // Locked: nothing read before may be used any longer.
            VaultCache.drop();
            return Map.of();
        }
        final VaultEntry entry;
        try {
            entry = VaultCache.read(context.vault(), opener.get()).get(entry(scheme, scope));
        } catch (org.fuin.porelo.vault.VaultException ex) {
            return Map.of();
        }
        if (entry == null) {
            return Map.of();
        }
        return parsed(entry);
    }

    /** What an entry holds, empty when it is damaged: the verb that made it is run again. */
    private static Map<String, String> parsed(VaultEntry entry) {
        try {
            if (Json.parse(entry.value()) instanceof Map<?, ?> read) {
                final Map<String, String> secrets = new LinkedHashMap<>();
                read.forEach(
                        (name, value) -> secrets.put(String.valueOf(name), String.valueOf(value)));
                return secrets;
            }
        } catch (RuntimeException ex) {
            // A damaged entry holds nothing usable.
        }
        return Map.of();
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

    /** The machine's feature locks; another only in a test. */
    private org.fuin.porelo.core.feature.FeatureLocks features =
            org.fuin.porelo.core.feature.FeatureLocks.system();

    /**
     * Uses other feature locks than the machine's, for a test.
     *
     * @param locks The feature locks.
     * @return This.
     */
    TransportLifecycle featuresAt(final org.fuin.porelo.core.feature.FeatureLocks locks) {
        this.features = locks;
        return this;
    }

    /**
     * Asks a transport what it makes of the settings a project gives it, without the network, the
     * vault or any secret - so a draft is checked before it is committed rather than refused at the
     * first task start. Only a transport whose {@code describe} lists {@code settings} is asked.
     *
     * @param scheme The transport.
     * @param settings What the project says to it.
     * @return What it said, or {@code null} when it is not installed here or does not offer the
     *     check.
     * @throws Refused If it offers the check and could not answer it.
     */
    @org.jspecify.annotations.Nullable
    public SettingsCheck settings(String scheme, Map<String, Object> settings) throws Refused {
        final Map<?, ?> said = settingsSaid(scheme, settings);
        if (said == null) {
            return null;
        }
        final Path adapter =
                java.util.Objects.requireNonNull(
                        transports.find(scheme), "a transport that answered is installed");
        final List<String> refused = strings(said.get("refused"));
        if (!refused.isEmpty()) {
            // Settings it refuses name no instance to lend at or register at, whatever else it
            // said.
            return new SettingsCheck(
                    refused, strings(said.get("warnings")), Map.of(), null, null, null);
        }
        final String person = personInstance(scheme, said.get("person"));
        return new SettingsCheck(
                refused,
                strings(said.get("warnings")),
                lentInstances(scheme, adapter, said.get("lent")),
                person,
                accountName(scheme, said),
                feature(scheme, said.get("feature")));
    }

    /**
     * The feature a settings answer names, or {@code null} when it has no such key.
     *
     * @throws Refused When its value is no feature's name; the value is not repeated, as the
     *     transport chose it.
     */
    private static @Nullable String feature(String scheme, @Nullable Object named) throws Refused {
        if (named == null) {
            return null;
        }
        if (!(named instanceof String text)
                || !org.fuin.porelo.core.feature.Features.NAME.matcher(text).matches()) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport's settings answer gives 'feature' a value that is no"
                            + " feature's name, "
                            + org.fuin.porelo.core.feature.Features.NAME.pattern(),
                    70);
        }
        return text;
    }

    /** A conversation's feature held for one request; closing it lets the feature go. */
    interface FeatureHeld extends AutoCloseable {

        /** Lets the feature go; closing the descriptor does so whatever it says. */
        @Override
        void close();
    }

    /**
     * Holds the installation feature a conversation needs, as the transport's settings answer names
     * it, for one request, writing no record: what takes a task into the conversation runs under
     * it, so the feature is not taken out between its check and its use. The daemon holds it for
     * the conversation from its next pass on.
     *
     * @param scheme The transport.
     * @param settings What the project says to it.
     * @return The hold; one that holds nothing when the conversation names no feature.
     * @throws Refused 75 while the feature is being taken out, 69 when it is not installed or
     *     cannot be checked.
     */
    FeatureHeld featureHeld(String scheme, Map<String, Object> settings) throws Refused {
        final SettingsCheck said = settings(scheme, settings);
        final String feature = said == null ? null : said.feature();
        if (feature == null) {
            return () -> {};
        }
        final org.fuin.porelo.core.feature.FeatureLocks.RequestOutcome outcome;
        try {
            outcome = features.forRequest(feature);
        } catch (IOException ex) {
            throw new Refused(
                    "whether this installation's "
                            + feature
                            + ", which the "
                            + scheme
                            + " conversation needs, is being taken out cannot be checked: "
                            + ex.getMessage(),
                    69);
        }
        switch (outcome) {
            case org.fuin.porelo.core.feature.FeatureLocks.ForRequest held -> {
                return () -> {
                    try {
                        held.lock().close();
                    } catch (Exception ex) {
                        // Closing the descriptor lets the lock go whatever it says.
                    }
                };
            }
            case org.fuin.porelo.core.feature.FeatureLocks.BeingTakenOut _ ->
                    throw Refused.takenOut(
                            "this installation's "
                                    + feature
                                    + " is being taken out, which the "
                                    + scheme
                                    + " conversation needs; start the task again once that"
                                    + " removal has ended");
            case org.fuin.porelo.core.feature.FeatureLocks.NotInstalled _ ->
                    throw new Refused(
                            "this installation's "
                                    + feature
                                    + " is not installed, which the "
                                    + scheme
                                    + " conversation needs",
                            69);
        }
    }

    /** The transport's raw answer to a settings call, or {@code null} if it offers none. */
    private @Nullable Map<?, ?> settingsSaid(String scheme, Map<String, Object> settings)
            throws Refused {
        final Path adapter = transports.find(scheme);
        if (adapter == null || !TransportDescription.of(verbs, adapter).offers("settings")) {
            return null;
        }
        return run(scheme, settings, Map.of(), false, "settings");
    }

    /**
     * Names where the account for one server is kept: the address's host and its port when that is
     * not the scheme's own, lower-cased, and every character outside letters, digits, dot and
     * hyphen as its percent-encoded bytes, so that two servers never share a name and a name reads
     * back as its server.
     */
    private static @Nullable String accountName(String scheme, Map<?, ?> said) throws Refused {
        final Object named = said.get("instance");
        if (named != null) {
            if (!(named instanceof String text)
                    || text.isEmpty()
                    || text.length() > MAX_INSTANCE
                    || text.chars().anyMatch(Character::isISOControl)) {
                throw new Refused(
                        "the "
                                + scheme
                                + " transport's instance is not a text of 1 to "
                                + MAX_INSTANCE
                                + " characters without control characters",
                        70);
            }
            // Its own prefix, so no name the transport chooses is a person-derived one.
            return "i-" + encoded(text);
        }
        final String person = personInstance(scheme, said.get("person"));
        if (person == null) {
            return null;
        }
        final String scoped =
                said.get("person") instanceof String address
                        ? GitCredentialNames.helperScopeOf(address)
                        : null;
        String key = (scoped == null ? person : scoped).toLowerCase(java.util.Locale.ROOT);
        if (key.startsWith("https://") && key.endsWith(":443")) {
            key = key.substring(0, key.length() - ":443".length());
        }
        return encoded(key);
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
    private Map<String, String> lentInstances(String scheme, Path adapter, @Nullable Object said)
            throws Refused {
        if (said == null) {
            return Map.of();
        }
        if (!(said instanceof Map<?, ?> named)) {
            throw new Refused("the " + scheme + " transport's lent is not an object", 70);
        }
        final java.util.Set<String> lendable =
                TransportDescription.of(verbs, adapter).lent().keySet();
        final Map<String, String> found = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> each : named.entrySet()) {
            final String name = String.valueOf(each.getKey());
            final String instance = LentEntry.instance(each.getValue());
            if (!lendable.contains(name) || instance == null) {
                throw new Refused(
                        "the "
                                + scheme
                                + " transport names no instance it may be lent at for a"
                                + " credential it did not describe",
                        70);
            }
            found.put(name, instance);
        }
        return found;
    }

    /** Reads the instance a person registers at, as {@link LentEntry} reads an address. */
    private static @Nullable String personInstance(String scheme, @Nullable Object said)
            throws Refused {
        if (said == null) {
            return null;
        }
        final String instance = LentEntry.invitationInstance(said);
        if (instance == null) {
            throw new Refused("the " + scheme + " transport's person is no instance", 70);
        }
        return instance;
    }

    /**
     * Lets another machine into a project's conversation on this machine's server.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param machine The machine let in, by the name its transport goes by.
     * @param settings What the project says to this transport.
     * @return What the transport printed: {@code admission}, and {@code secrets} holding what the
     *     other machine needs and nobody else may see. Never kept here.
     * @throws Refused If the transport does not offer it, or refused.
     */
    public Map<?, ?> admit(
            String scheme, String project, String machine, Map<String, Object> settings)
            throws Refused {
        offered(scheme, "admit");
        lendable(scheme, "admit");
        readable(scheme);
        return run(
                scheme,
                settings,
                given(scheme, project, settings),
                false,
                "admit",
                "--project",
                project,
                "--machine",
                machine);
    }

    /**
     * Takes another machine off this machine's conversation server, asked through one project.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param machine The machine taken out.
     * @param settings What the project says to this transport.
     * @return What the transport printed: what it removed.
     * @throws Refused If the transport does not offer it, or refused.
     */
    public Map<?, ?> dismiss(
            String scheme, String project, String machine, Map<String, Object> settings)
            throws Refused {
        offered(scheme, "dismiss");
        lendable(scheme, "dismiss");
        readable(scheme);
        return run(
                scheme,
                settings,
                given(scheme, project, settings),
                false,
                "dismiss",
                "--project",
                project,
                "--machine",
                machine);
    }

    /** Refuses a verb the transport does not list: a verb it does not list is never run. */
    private void offered(String scheme, String verb) throws Refused {
        final Path adapter = transports.find(scheme);
        if (adapter == null) {
            throw new Refused("no transport for '" + scheme + "' is installed", 0);
        }
        final TransportDescription description;
        try {
            description = TransportDescription.named(verbs, adapter);
            if (description != TransportDescription.UNKNOWN) {
                description.requireServes(verb);
            }
        } catch (final org.fuin.porelo.wire.adapter.AdapterRefused
                | org.fuin.porelo.wire.adapter.FunctionNotSupported ex) {
            throw new Refused(TransportDescription.shown(ex, adapter), 69);
        }
        if (!description.offers(verb)) {
            throw new Refused("the " + scheme + " transport does not offer " + verb, 69);
        }
    }

    private static List<String> strings(@org.jspecify.annotations.Nullable Object listed) {
        return listed instanceof List<?> each
                ? each.stream().map(String::valueOf).toList()
                : List.of();
    }

    /**
     * Refuses before a verb runs when what it hands back could not be kept: a transport that made
     * an account whose token is then dropped has an account nobody can use or remove (found on
     * 2026-09-30, with a locked vault: the server's administrator registered and lost).
     *
     * @param scheme The transport.
     * @throws Refused If the vault is locked or does not exist.
     */
    private void writable(String scheme) throws Refused {
        if (!context.vault().exists()) {
            throw new Refused(
                    "there is no vault, and what the "
                            + scheme
                            + " transport hands back has to be kept in"
                            + " one; 'porelo vault init' at the machine",
                    0);
        }
        if (context.opener().isEmpty()) {
            throw new Refused(
                    "the vault is locked, and what the "
                            + scheme
                            + " transport hands back has to be kept"
                            + " in it; 'porelo vault unlock' at the machine",
                    0);
        }
    }

    /** Refuses a verb that needs the secrets the vault keeps while there is none or it is shut. */
    private void readable(String scheme) throws Refused {
        if (!context.vault().exists()) {
            throw new Refused(
                    "there is no vault, and the "
                            + scheme
                            + " transport needs the secrets it keeps; 'porelo vault init' at the"
                            + " machine",
                    0);
        }
        if (context.opener().isEmpty()) {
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

    /**
     * Refuses before a verb's other checks when it borrows from a vault that is shut: those answer
     * for what the transport hands back, and this says what it needs first. The transport is asked
     * only when the vault is shut, so a transport that borrows nothing runs as it always did.
     */
    private void lendable(String scheme, String verb) throws Refused {
        if (!context.vault().exists() || context.opener().isPresent()) {
            return;
        }
        final Path adapter = transports.find(scheme);
        if (adapter != null
                && !borrows(scheme, TransportDescription.of(verbs, adapter), verb).isEmpty()) {
            throw shut(scheme, verb);
        }
    }

    private static Refused shut(String scheme, String verb) {
        return Refused.lendingShut(
                "the vault is shut, and the "
                        + scheme
                        + " transport borrows from it what it needs to "
                        + verb
                        + "; 'porelo vault unlock' at the machine");
    }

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
        if (names.isEmpty() || !context.vault().exists()) {
            return Map.of();
        }
        final VaultFile.Opener opener = context.opener().orElseThrow(() -> shut(scheme, verb));
        // Asked first, for what only the transport can say: which instance each name is lent at.
        // A transport that lends and offers no settings is lent nothing for it.
        final SettingsCheck said = settings(scheme, settings);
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
            answering = new NeedCredentials(context).answerKinds(need, Set.of("token"));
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
            return new NeedCredentials(context).value(answering, opener);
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
        for (final String key : List.of("secrets", "account")) {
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

    private Map<?, ?> run(
            String scheme,
            Map<String, Object> settings,
            Map<String, String> kept,
            boolean loopbackOnly,
            String... verb)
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
                loopbackOnly,
                verb);
    }

    /** Keeps invocation and judgment on one capability snapshot. */
    private Map<?, ?> run(
            String scheme,
            TransportDescription described,
            Map<String, Object> settings,
            Map<String, String> kept,
            boolean loopbackOnly,
            String... verb)
            throws Refused {
        return run(scheme, described, settings, kept, loopbackOnly, null, verb);
    }

    /** Retains an already-read project policy without changing how any verb is executed. */
    private Map<?, ?> run(
            final String scheme,
            final TransportDescription described,
            final Map<String, Object> settings,
            final Map<String, String> kept,
            final boolean loopbackOnly,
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
        if (loopbackOnly) {
            arguments.add("--loopback-only");
        }
        // The person's login, to a transport that takes it: every account it makes on a shared
        // server is suffixed by it, so two persons' tasks of the same name never share one.
        // Never what setup answered, and never a machine's name: a person reaches the host from any
        // machine, and their Porelo runs once, in their own account there.
        // admit and dismiss name the other machine themselves, so no login is added.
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
                && !"admit".equals(verb[0])
                && !"dismiss".equals(verb[0])
                && described.takes(LOGIN)) {
            arguments.add("--" + LOGIN);
            arguments.add(login());
        }
        final CommandResult result;
        try {
            final @Nullable TransportVerbs retained =
                    "clear".equals(verb[0]) && !List.of(verb).contains("--project")
                            ? retainedAccounts.get(scheme)
                            : null;
            final TransportVerbs execution =
                    scoped != null
                            ? scoped
                            : retained != null
                                    ? retained
                                    : verbs.forCommand(
                                            context, scheme, List.of(verb), loopbackOnly);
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
                if ("members".equals(verb[0]) && echoesCredential(said, secrets)) {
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

    /** What a transport that takes this account's login lists in its {@code takes}. */
    static final String LOGIN = "login";

    /** The verbs that register an account, the only ones a registration token is lent to. */
    private static final Set<String> LENDING_VERBS = Set.of("setup", "enroll");

    /** What a borrowed credential's name begins with, which its vault entry does not. */
    private static final String LENT_PREFIX = "porelo_";

    /**
     * What a login looks like, as every other login rule of Porelo and the transports' own take it:
     * never an option, never blank, no dot and no upper case.
     */
    private static final java.util.regex.Pattern LOGIN_NAME =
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
     * @param display The name shown for them, or {@code null} for the transport's own.
     * @throws Refused If either begins with "Agent " or "agent-", in any case.
     */
    static void notAnAgent(final String person, final @Nullable String display) throws Refused {
        for (final String name : java.util.Arrays.asList(person, display)) {
            if (name != null && agentLike(name)) {
                throw new Refused(
                        "'"
                                + name.replaceAll("\\p{Cntrl}", "?")
                                + "' is no name a person may join under: a name beginning with"
                                + " 'Agent ' or 'agent-' is a task's in the room",
                        64);
            }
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
                for (final String key : List.of("secrets", "account", "login")) {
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

    private void keep(String scheme, String scope, Map<?, ?> secrets) throws Refused {
        final Map<String, String> kept = new LinkedHashMap<>();
        secrets.forEach((name, value) -> kept.put(String.valueOf(name), String.valueOf(value)));
        final VaultEntry entry =
                new VaultEntry(Json.write(kept), "transport-secrets", Map.of("transport", scheme));
        update(scheme, all -> all.put(entry(scheme, scope), entry));
    }

    /** Runs the transport's clear once with these secrets, adding what it says it removed. */
    private void clearOnce(
            String scheme,
            Map<String, Object> settings,
            Map<String, String> given,
            @Nullable String project,
            List<String> removed)
            throws Refused {
        final Map<?, ?> said =
                project == null
                        ? run(scheme, settings, given, false, "clear")
                        : run(scheme, settings, given, false, "clear", "--project", project);
        if (said.get("removed") instanceof List<?> listed) {
            listed.forEach(each -> removed.add(String.valueOf(each)));
        }
    }

    /**
     * Every account kept for a transport, by its scope: {@code account} for one made for the whole
     * transport, {@code account/<server>} for one made for a server. Empty when the vault is
     * locked.
     */
    private Map<String, Map<String, String>> accountRecords(String scheme) {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty() || !context.vault().exists()) {
            return Map.of();
        }
        final String own = entry(scheme, "account");
        final Map<String, Map<String, String>> found = new java.util.TreeMap<>();
        try {
            VaultCache.read(context.vault(), opener.get())
                    .forEach(
                            (name, held) -> {
                                if (name.equals(own) || name.startsWith(own + "/")) {
                                    found.put(
                                            name.substring(entry(scheme, "").length()),
                                            parsed(held));
                                }
                            });
        } catch (org.fuin.porelo.vault.VaultException ex) {
            return Map.of();
        }
        return found;
    }

    /** Forgets every account kept for a transport, whatever the instance. */
    private void forgetAccounts(String scheme) throws Refused {
        final String own = entry(scheme, "account");
        update(
                scheme,
                all -> all.keySet().removeIf(key -> key.equals(own) || key.startsWith(own + "/")));
    }

    private void forget(String scheme, String scope) throws Refused {
        update(scheme, all -> all.remove(entry(scheme, scope)));
    }

    private void update(String scheme, java.util.function.Consumer<Map<String, VaultEntry>> change)
            throws Refused {
        final Optional<VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty()) {
            throw new Refused(
                    "the vault is locked, and what the "
                            + scheme
                            + " transport handed back goes into it;"
                            + " 'porelo vault unlock' at the machine",
                    0);
        }
        try {
            context.vault()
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

    private void remember(String scheme, String project, Conversation conversation) throws Refused {
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("conversation", conversation.conversation());
        written.put("reaches", conversation.reaches());
        written.put("login", conversation.login());
        written.put("admitted", conversation.admitted());
        written.put("address", conversation.address());
        written.put("room", conversation.room());
        try {
            final Path file = state(scheme, project);
            Directories.create(file.getParent());
            whole(file, Json.write(written));
        } catch (IOException ex) {
            throw new Refused(
                    "the conversation of " + project + " cannot be recorded: " + ex.getMessage(),
                    0);
        }
    }

    /**
     * Writes a file beside itself and renames it in: a pass reading it while a task's start writes
     * it would find it half written, and read it as no conversation and nobody's address.
     */
    private static void whole(final Path file, final String text) throws IOException {
        final Path staged =
                Files.createTempFile(file.getParent(), "." + file.getFileName(), ".tmp");
        try {
            Files.writeString(staged, text, StandardCharsets.UTF_8);
            Files.move(
                    staged,
                    file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private Path state(String scheme, String project) {
        return context.paths()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve(project + ".json");
    }

    /** The secrets a lifecycle verb about a project is given: the account's and the project's. */
    private Map<String, String> given(String scheme, String project, Map<String, Object> settings)
            throws Refused {
        return given(scheme, project, accountScope(scheme, settings));
    }

    /** The same, for an account scope that was already worked out. */
    private Map<String, String> given(String scheme, String project, String accountScope) {
        final Map<String, String> given = new LinkedHashMap<>(secrets(scheme, accountScope));
        given.putAll(secrets(scheme, "project/" + project));
        return given;
    }

    /**
     * Where the account a transport registered is kept: one per instance the settings name, so a
     * project on another server is never handed the account of the first. A transport that names no
     * instance keeps one for all.
     */
    private String accountScope(String scheme, Map<String, Object> settings) throws Refused {
        final Map<?, ?> said = settingsSaid(scheme, settings);
        if (said == null) {
            return "account";
        }
        final List<String> refused = strings(said.get("refused"));
        if (!refused.isEmpty()) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport refused the project's settings, so no account is chosen"
                            + " for them: "
                            + String.join("; ", refused),
                    70);
        }
        final String name = accountName(scheme, said);
        return name == null ? "account" : "account/" + name;
    }

    private static String entry(String scheme, String scope) {
        return TaskSecrets.TRANSPORT_PREFIX + scheme + "/" + scope;
    }
}
