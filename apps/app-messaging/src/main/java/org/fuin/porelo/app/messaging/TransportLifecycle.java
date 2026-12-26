package org.fuin.porelo.app.messaging;

import static org.fuin.porelo.app.messaging.TransportRoster.entry;
import static org.fuin.porelo.app.messaging.TransportRun.LOGIN;
import static org.fuin.porelo.app.messaging.TransportRun.LOGIN_NAME;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.TransportSettingsCheck.SettingsCheck;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.messaging.transport.ClearAnswer;
import org.fuin.porelo.contracts.messaging.transport.EnrollAnswer;
import org.fuin.porelo.contracts.messaging.transport.Member;
import org.fuin.porelo.contracts.messaging.transport.MembersAnswer;
import org.fuin.porelo.contracts.messaging.transport.SettingsAnswer;
import org.fuin.porelo.contracts.messaging.transport.SetupAnswer;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Runs a transport's lifecycle - including {@code setup}, {@code enroll}, {@code retire}, {@code
 * close}, {@code join}, {@code part} and {@code members} - for a transport that keeps a
 * conversation of its own, and keeps what it hands back.
 *
 * <p><strong>Porelo knows no transport here.</strong> What a room is, how an account is made, which
 * server runs where: all the transport's, behind its lifecycle verbs. Porelo hands each verb the
 * project's settings for it as JSON on stdin, exactly as {@code mail.transports.<scheme>} says
 * them, and the secrets it kept as environment variables; it keeps the {@code secrets} and {@code
 * account} a verb prints in the account's vault, opaque, and hands them back as they were printed.
 *
 * <p><strong>Three scopes, three entries, none ever in a task:</strong> the account's ({@code
 * transport/<scheme>/account}, only for the lifecycle verbs), a conversation's ({@code
 * transport/<scheme>/project/<p>/<conversation>}, what {@code poll} reads), and a task's ({@code
 * transport/<scheme>/task/<t>}, what {@code send}, {@code read} and {@code receipt} read).
 *
 * <p><strong>A fourth thing is only borrowed:</strong> a secret of the person's that {@code
 * describe} says a verb needs is read from their vault for that one run and kept nowhere of the
 * transport's. See {@link TransportRun}.
 */
public final class TransportLifecycle {
    private final TransportRoster roster;
    private final TransportSettingsCheck checks;
    private final TransportRun execution;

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
     * @param admitted Whether this machine is in the conversation. False until a person there has
     *     let this machine's account in; absent from what the transport said means true.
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
         * Constructor for a conversation this machine is in, as a transport that lets nobody in
         * says it.
         *
         * @param conversation What a peer address stands for.
         * @param reaches The hosts the project's messages reach.
         */
        Conversation(String conversation, List<String> reaches) {
            this(conversation, reaches, "", true, "", "");
        }

        /** Reads what the roster kept of it, which is Porelo's own file. */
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

        private static Conversation of(SetupAnswer said) {
            final List<String> hosts = said.reaches();
            return new Conversation(
                    text(said.conversation()),
                    hosts == null ? List.of() : hosts,
                    text(said.login()),
                    !Boolean.FALSE.equals(said.admitted()),
                    text(said.address()),
                    text(said.room()));
        }

        private static String text(@org.jspecify.annotations.Nullable Object value) {
            return value instanceof String said ? said : "";
        }
    }

    private final Parts parts;

    private final TransportDirectory transports;

    private final TransportVerbs verbs;

    static Refused lendingShut(String message) {
        return Refused.lendingShut(message);
    }

    /**
     * Returns a lifecycle made of the given parts. Package-private, so main code of another module
     * cannot hand it a stand-in vault, opener, runner or feature hold.
     *
     * @param parts The parts, fakes in a test.
     * @param transports Where the adapters are.
     * @return The lifecycle.
     */
    static TransportLifecycle of(final Parts parts, final TransportDirectory transports) {
        return new TransportLifecycle(parts, transports);
    }

    private TransportLifecycle(final Parts parts, final TransportDirectory transports) {
        this.parts = java.util.Objects.requireNonNull(parts, "parts");
        this.transports = transports;
        this.verbs = new TransportVerbs(parts.runner(), parts.programs(), parts.limits().get());
        this.checks = new TransportSettingsCheck(parts);
        this.execution = new TransportRun(parts, transports, verbs, this::settings);
        this.roster = new TransportRoster(parts, transports, execution);
    }

    /** Creates a lifecycle for a command's transport directory. */
    public TransportLifecycle(final PoreloContext context, final TransportDirectory transports) {
        this(Parts.of(context), transports);
    }

    /** Creates a lifecycle for the machine's transport directory. */
    public static TransportLifecycle of(final PoreloContext context) {
        final Parts parts = Parts.of(context);
        return TransportLifecycle.of(parts, TransportDirectory.of(parts.paths().get().messaging()));
    }

    /** Looks up verified task identities, including a pass's existing container snapshot. */
    @FunctionalInterface
    public interface Recipients {
        /** Resolves a name within the named project, or all projects when none is given. */
        TaskIdentities.Result lookup(String container, @Nullable String project);

        /** Returns the verified identity, or none. */
        default org.fuin.porelo.app.kernel.@Nullable TaskIdentity identity(
                String container, @Nullable String project) {
            return lookup(container, project) instanceof TaskIdentities.Found found
                    ? found.identity()
                    : null;
        }

        /** Returns the verified logical task name, or none. */
        default @Nullable String task(String container, String project) {
            final var identity = identity(container, project);
            return identity == null ? null : identity.task();
        }
    }

    /** Chooses the transport's existing account or project network policy. */
    @FunctionalInterface
    public interface Scope {
        /** Applies the saved reaches and the current project policy to a runner. */
        org.fuin.porelo.core.process.CommandRunner in(
                org.fuin.porelo.core.process.CommandRunner runner,
                String scheme,
                @Nullable String project,
                boolean offline,
                boolean known);
    }

    /** Holds a feature for the duration of one transport request. */
    @FunctionalInterface
    public interface Features {
        /** Checks and holds the requested feature. */
        org.fuin.porelo.core.feature.FeatureLocks.RequestOutcome forRequest(String feature)
                throws IOException;
    }

    /** Reads who is admitted, failing closed when the placed project cannot be read. */
    @FunctionalInterface
    public interface Admitted {
        /** Returns the current admitted host accounts. */
        java.util.Set<String> apply(String project)
                throws org.fuin.porelo.app.model.ProjectMembers.Withheld;
    }

    /** Checks whether the project has an organization's placed record. */
    @FunctionalInterface
    public interface Listed {
        /** Returns whether the project is placed. */
        boolean test(String project) throws org.fuin.porelo.app.model.ProjectMembers.Withheld;
    }

    /** Reads the conversation a task's start named. */
    @FunctionalInterface
    public interface Chats {
        /** Returns it, or {@code null} for a task that takes part in none. */
        @Nullable Chat of(String project, String container);
    }

    /** The files, readers and execution policies used by a lifecycle and its helpers. */
    public record Parts(
            Supplier<org.fuin.porelo.app.kernel.PoreloPaths> paths,
            org.fuin.porelo.core.process.CommandRunner runner,
            Supplier<org.fuin.porelo.wire.LimitFactors> limits,
            Supplier<VaultFile> vault,
            Supplier<Optional<VaultFile.Opener>> opener,
            Recipients recipients,
            Supplier<TaskReservations> reservations,
            Supplier<List<TaskInventory.Task>> tasks,
            Scope scope,
            java.util.function.Function<String, Path> programs,
            Supplier<Path> hostFiles,
            org.fuin.porelo.app.account.VaultEntries cache,
            Features features,
            Supplier<org.fuin.porelo.app.account.NeedCredentials> credentials,
            Admitted admitted,
            Listed listed,
            java.util.function.Function<String, org.fuin.porelo.core.project.Project> project,
            Chats chats) {

        /** Requires every reader and action at the composition boundary. */
        public Parts {
            java.util.Objects.requireNonNull(paths, "paths");
            java.util.Objects.requireNonNull(runner, "runner");
            java.util.Objects.requireNonNull(limits, "limits");
            java.util.Objects.requireNonNull(vault, "vault");
            java.util.Objects.requireNonNull(opener, "opener");
            java.util.Objects.requireNonNull(recipients, "recipients");
            java.util.Objects.requireNonNull(reservations, "reservations");
            java.util.Objects.requireNonNull(tasks, "tasks");
            java.util.Objects.requireNonNull(scope, "scope");
            java.util.Objects.requireNonNull(programs, "programs");
            java.util.Objects.requireNonNull(hostFiles, "hostFiles");
            java.util.Objects.requireNonNull(cache, "cache");
            java.util.Objects.requireNonNull(features, "features");
            java.util.Objects.requireNonNull(credentials, "credentials");
            java.util.Objects.requireNonNull(admitted, "admitted");
            java.util.Objects.requireNonNull(listed, "listed");
            java.util.Objects.requireNonNull(project, "project");
            java.util.Objects.requireNonNull(chats, "chats");
        }

        /**
         * Reads the machine's dependencies, keeping vault and opener reads fresh and sharing the
         * context's cache of decrypted entries.
         */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    context::paths,
                    context.runner(),
                    context::limits,
                    () -> new VaultFile(context.paths().vault().vaultFile()),
                    context::opener,
                    (container, project) -> TaskRecipients.lookup(context, container, project),
                    () -> new TaskReservations(context),
                    () -> new TaskInventory(context).tasks(),
                    (runner, scheme, project, offline, known) -> {
                        final TransportVerbs verbs = TransportVerbs.of(runner, context.limits());
                        return project == null
                                ? verbs.account(context, scheme)
                                : known
                                        ? verbs.knownProject(context, scheme, project, offline)
                                        : verbs.project(context, scheme, project, offline);
                    },
                    TransportVerbs.programs(context.runner()),
                    () -> OrganizationProjects.HOST_FILES,
                    context.vaultEntries(),
                    org.fuin.porelo.core.feature.FeatureLocks.system()::forRequest,
                    () -> new org.fuin.porelo.app.account.NeedCredentials(context),
                    project -> org.fuin.porelo.app.model.ProjectMembers.admitted(context, project),
                    project -> org.fuin.porelo.app.model.ProjectMembers.listed(context, project),
                    project -> org.fuin.porelo.app.model.GateSupport.byName(context, project),
                    (project, container) -> TaskChats.of(context, project, container));
        }

        /** Uses explicit file and program locations without changing the other readers. */
        Parts withFilesAndPrograms(
                final Path files, final java.util.function.Function<String, Path> programs) {
            return new Parts(
                    paths,
                    runner,
                    limits,
                    vault,
                    opener,
                    recipients,
                    reservations,
                    tasks,
                    scope,
                    programs,
                    () -> files,
                    cache,
                    features,
                    credentials,
                    admitted,
                    listed,
                    project,
                    chats);
        }

        /** Uses the feature holds supplied by the composition. */
        Parts withFeatures(final Features features) {
            return new Parts(
                    paths,
                    runner,
                    limits,
                    vault,
                    opener,
                    recipients,
                    reservations,
                    tasks,
                    scope,
                    programs,
                    hostFiles,
                    cache,
                    features,
                    credentials,
                    admitted,
                    listed,
                    project,
                    chats);
        }

        TransportVerbs project(
                final TransportVerbs verbs,
                final String scheme,
                final String project,
                final boolean offline) {
            return TransportVerbs.of(
                    scope.in(verbs, scheme, project, offline, false), limits.get());
        }

        TransportVerbs knownProject(
                final TransportVerbs verbs,
                final String scheme,
                final String project,
                final boolean offline) {
            return TransportVerbs.of(scope.in(verbs, scheme, project, offline, true), limits.get());
        }

        TransportVerbs account(final TransportVerbs verbs, final String scheme) {
            return TransportVerbs.of(scope.in(verbs, scheme, null, false, false), limits.get());
        }

        /** Fences a verb by its project, whose own security class says whether it is offline. */
        TransportVerbs forCommand(
                final TransportVerbs verbs, final String scheme, final List<String> arguments) {
            if ("setup".equals(arguments.getFirst()) || "settings".equals(arguments.getFirst()))
                return verbs;
            final int project = arguments.indexOf("--project");
            return project < 0
                    ? account(verbs, scheme)
                    : project(verbs, scheme, arguments.get(project + 1), false);
        }
    }

    java.util.function.Consumer<String> saying(final java.util.function.Consumer<String> lines) {
        return execution.saying(lines);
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
    public Conversation setup(String scheme, Chat chat, Map<String, Object> settings)
            throws Refused {
        return setup(scheme, chat, settings, false);
    }

    /**
     * Sets up a project's conversation, refusing one of an offline project that reaches beyond this
     * machine.
     *
     * <p>The verb runs fenced by the project's own security class; what the transport says it
     * reaches is checked before anything it answered is kept.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param settings What the project says to this transport.
     * @param offline Whether the project is offline.
     * @return What the conversation is and what it reaches.
     * @throws Refused If the transport refused, or its secrets cannot be kept.
     */
    Conversation setup(String scheme, Chat chat, Map<String, Object> settings, boolean offline)
            throws Refused {
        lendable(scheme, "setup");
        writable(scheme);
        // One setup of the account at a time, its secrets read inside: a start that gives the
        // transport none has it make an account of its own, and starts at once each did.
        final Conversation[] found = new Conversation[1];
        final Refused[] refused = new Refused[1];
        try {
            FileLocks.holding(
                    TransportRoster.lockOf(accountFile(scheme)),
                    () -> {
                        try {
                            found[0] = setupHeld(scheme, chat, settings, offline);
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
        return parts.paths()
                .get()
                .xdg()
                .state()
                .resolve("transport")
                .resolve(scheme)
                .resolve("account");
    }

    /** Runs the transport's setup and keeps what it said; under the account's lock. */
    private Conversation setupHeld(
            String scheme, Chat chat, Map<String, Object> settings, boolean offline)
            throws Refused {
        ended(scheme, chat);
        // The account's and the project's, as they were printed: so it keeps what it made - the
        // project's relay
        // - rather than making it again (asked on 2026-09-30).
        final String accountScope = accountScope(scheme, settings);
        final Map<String, String> given = given(scheme, chat, accountScope);
        final String[] verb = chat.verb("setup").toArray(String[]::new);
        final Map<?, ?> said =
                offline
                        ? execution.offlineSetup(scheme, settings, given, verb)
                        : execution.run(scheme, settings, given, verb);
        if (offline) {
            // What it says it reaches is checked here, after every setup, not only before a task
            // enrolls: a setup through the daemon or a join is checked nowhere else. Before
            // anything is kept: the project's secrets in the vault would start polling a server
            // elsewhere.
            final List<String> away =
                    offlineReaches(scheme, said).stream()
                            .filter(reach -> !TaskConversations.onThisMachine(reach))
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
        // Kept from the raw answer before it is read: refused for another member, an account the
        // transport just made would be lost.
        if (said.get(TransportRun.ACCOUNT) instanceof Map<?, ?> account && !account.isEmpty()) {
            execution.keep(scheme, accountScope, account);
        }
        if (said.get(TransportRun.SECRETS) instanceof Map<?, ?> secrets && !secrets.isEmpty()) {
            execution.keep(scheme, chat.scope(), secrets);
        }
        final Reading<SetupAnswer> reading = SetupAnswer.read(said);
        final SetupAnswer answer = reading.value();
        if (answer == null) {
            endedSince(scheme, chat);
            throw new Refused(AnswerMembers.wrong(scheme, "setup", reading), 76);
        }
        final Conversation found = Conversation.of(answer);
        // Kept even when this machine is not admitted yet: the account the transport registered is
        // in the vault by now, and the name a person needs to let it in is in what is remembered.
        roster.remember(scheme, chat, found, ownLogin());
        endedSince(scheme, chat);
        return found;
    }

    /** What an offline project's setup says it reaches, judged before the rest of its answer. */
    private static List<String> offlineReaches(String scheme, Map<?, ?> said) throws Refused {
        final Reading<SetupAnswer> reading = SetupAnswer.read(AnswerMembers.only(said, "reaches"));
        final SetupAnswer answer = reading.value();
        if (answer == null) {
            throw new Refused(
                    "an offline project's messages never leave this machine, and "
                            + AnswerMembers.wrong(scheme, "setup", reading),
                    77);
        }
        final List<String> reaches = answer.reaches();
        return reaches == null ? List.of() : reaches;
    }

    /**
     * Refuses a setup whose conversation a removal closed while the transport set it up: asked
     * again under the lock a close records the name under, since a setup runs under the account's
     * lock alone. What the setup kept of the conversation then goes, as the close took it down.
     */
    private void endedSince(String scheme, Chat chat) throws Refused {
        final Refused[] refused = new Refused[1];
        try {
            FileLocks.holding(
                    TransportRoster.lockOf(roster.addressesFile(scheme, chat)),
                    () -> {
                        try {
                            ended(scheme, chat);
                        } catch (Refused ex) {
                            refused[0] = ex;
                            Files.deleteIfExists(roster.state(scheme, chat));
                            try {
                                execution.forget(scheme, chat.scope());
                            } catch (Refused notForgotten) {
                                refused[0] =
                                        new Refused(
                                                ex.getMessage()
                                                        + "; and what its setup kept in the vault"
                                                        + " is still there: "
                                                        + notForgotten.getMessage(),
                                                78);
                            }
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            throw new Refused(
                    "what this machine keeps of the "
                            + chat
                            + " could not be read or kept: "
                            + ex.getMessage(),
                    78);
        }
        if (refused[0] != null) {
            throw refused[0];
        }
    }

    /** This account's login, or "" when it is none a transport takes. */
    private static String ownLogin() {
        try {
            return login();
        } catch (Refused ex) {
            return "";
        }
    }

    /**
     * Refuses a conversation that was closed when its last task was removed: its name is never
     * taken again in its project.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @throws Refused If it was closed, or the record of closed names cannot be read.
     */
    void ended(String scheme, Chat chat) throws Refused {
        final Set<String> retired;
        try {
            retired = roster.retired(scheme, chat.project());
        } catch (IOException ex) {
            throw new Refused(
                    "the closed conversations of "
                            + chat.project()
                            + " cannot be read, so no name is taken: "
                            + ex.getMessage(),
                    78);
        }
        if (retired.contains(chat.name())) {
            throw new Refused(
                    "the "
                            + chat
                            + " has ended: its room was closed when its last task was removed, and"
                            + " its name is not used again; name another conversation",
                    78);
        }
    }

    /**
     * Closes a conversation once its last task is removed: the room becomes read-only on the
     * transport, the conversation's relay secrets go, and its name is recorded as closed, so no
     * start takes it again. Asked under the lock {@link #retire} releases a task's name under and
     * {@link #enrollHeld} enrolls one under: a task that still holds a name in it, or that is still
     * recorded on this machine as one of it, stopped ones included, keeps it open, and a start
     * after the close is refused.
     *
     * <p>Only the account's secrets of the login whose setup made the conversation are handed to
     * the transport. A transport that answers 75 is asked again at a later removal; until then the
     * name is not recorded. Any other refusal records nothing. A close the transport answered 0
     * whose record could not be finished is finished at a later removal, and its name is refused
     * meanwhile.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @param removed The task being removed, which counts as gone already.
     * @param settings What the project says to this transport.
     * @return Whether it was closed now; {@code false} while a task still holds a name in it.
     * @throws Refused If the transport offers no close, or refused it.
     */
    boolean close(String scheme, Chat chat, String removed, Map<String, Object> settings)
            throws Refused {
        final boolean[] closed = new boolean[1];
        final Refused[] refused = new Refused[1];
        try {
            FileLocks.holding(
                    TransportRoster.lockOf(roster.addressesFile(scheme, chat)),
                    () -> {
                        try {
                            closed[0] = closeHeld(scheme, chat, removed, settings);
                        } catch (Refused ex) {
                            refused[0] = ex;
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            throw new Refused(
                    "what this machine keeps of the "
                            + chat
                            + " could not be read or kept: "
                            + ex.getMessage(),
                    0);
        }
        if (refused[0] != null) {
            throw refused[0];
        }
        return closed[0];
    }

    /** Closes a conversation no task holds a name in; under the addresses file's lock. */
    private boolean closeHeld(
            String scheme, Chat chat, String removed, Map<String, Object> settings)
            throws Refused, IOException {
        if (roster.closed(scheme, chat.project()).contains(chat.name())) {
            // The transport closed it already; only what Porelo keeps of it is still to go.
            finishClose(scheme, chat);
            return true;
        }
        if (roster.retired(scheme, chat.project()).contains(chat.name())) {
            roster.closing(scheme, chat, false);
            return false;
        }
        if (roster.held(scheme, chat)) {
            // A task is in it again: its own removal closes it.
            roster.closing(scheme, chat, false);
            return false;
        }
        final boolean recorded;
        try {
            recorded = recorded(chat, removed);
        } catch (Refused ex) {
            roster.closing(scheme, chat, true);
            throw ex;
        }
        if (recorded) {
            // A stopped task that left its room holds no name, but is still one of it: the close
            // waits for its removal, which finds the conversation here as it holds no name.
            roster.closing(scheme, chat, true);
            return false;
        }
        offered(scheme, "close");
        if (parts.vault().get().exists() && parts.opener().get().isEmpty()) {
            roster.closing(scheme, chat, true);
            throw new Refused(
                    "the vault is locked, and closing the " + chat + " needs the account's secrets",
                    75);
        }
        final List<String> verb = chat.verb("close");
        final Path adapter = transports.find(scheme);
        if (adapter != null && execution.description(adapter).takes(LOGIN)) {
            final String made = roster.madeBy(scheme, chat);
            verb.add("--" + LOGIN);
            verb.add(made.isEmpty() ? login() : login(made));
        }
        try {
            // The account's secrets alone: neither the relay's nor any task's.
            execution.run(
                    scheme,
                    settings,
                    secrets(scheme, accountScope(scheme, settings)),
                    verb.toArray(String[]::new));
        } catch (Refused ex) {
            if (ex.code() == 75) {
                roster.closing(scheme, chat, true);
            }
            throw ex;
        }
        // Closed on the transport: from here its name is refused, whatever of the rest fails.
        roster.closed(scheme, chat, true);
        roster.closing(scheme, chat, false);
        finishClose(scheme, chat);
        return true;
    }

    /**
     * Takes down what Porelo keeps of a conversation the transport closed: its relay's secrets,
     * then its name is recorded as closed. Whatever fails leaves it to be finished at the next
     * removal, its name refused meanwhile.
     */
    private void finishClose(String scheme, Chat chat) throws Refused, IOException {
        execution.forget(scheme, chat.scope());
        roster.retire(scheme, chat);
        roster.closed(scheme, chat, false);
    }

    /**
     * Says whether a task of the conversation other than the one being removed is still recorded on
     * this machine: its name is claimed and its record names the conversation, whether it runs or
     * was stopped.
     */
    private boolean recorded(Chat chat, String removed) throws Refused {
        final TaskReservations reservations = parts.reservations().get();
        final java.util.Set<String> names;
        try {
            names = reservations.protectedNames();
        } catch (IOException ex) {
            throw new Refused(
                    "the tasks of "
                            + chat.project()
                            + " cannot be read, so whether the "
                            + chat
                            + " still has one is not known: "
                            + ex.getMessage(),
                    75);
        }
        for (final String name : names) {
            if (name.equals(removed)) {
                continue;
            }
            final TaskReservations.Owner owner = reservations.owner(name);
            if (owner != null
                    && chat.project().equals(owner.project())
                    && chat.equals(parts.chats().of(chat.project(), name))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the conversations of a project whose close the transport could not do yet, or whose
     * record is still to be finished.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Them, to be closed at the next removal of a task of it.
     * @throws Refused If the record of them cannot be read, naming its file.
     */
    List<Chat> closing(String scheme, String project) throws Refused {
        try {
            return roster.closing(scheme, project);
        } catch (IOException ex) {
            throw new Refused(
                    "the conversations of "
                            + project
                            + " still to be closed are not known: "
                            + ex.getMessage(),
                    75);
        }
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
    public void enroll(String scheme, Chat chat, String task, Map<String, Object> settings)
            throws Refused {
        enroll(scheme, chat, task, null, settings);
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
     * @throws Refused If the transport refused, or its secrets or its name cannot be kept.
     */
    public void enroll(
            String scheme,
            Chat chat,
            String task,
            @Nullable String agent,
            Map<String, Object> settings)
            throws Refused {
        lendable(scheme, "enroll");
        writable(scheme);
        try (FeatureHeld _ = featureHeld(scheme, settings)) {
            enrollHeld(scheme, chat, task, agent, settings);
        }
    }

    /**
     * Enrolls a task as {@link #enroll(String, Chat, String, String, Map)} does, for a caller that
     * holds the conversation's feature already, from before its setup on.
     */
    void enrollHeld(
            String scheme,
            Chat chat,
            String task,
            @Nullable String agent,
            Map<String, Object> settings)
            throws Refused {
        lendable(scheme, "enroll");
        writable(scheme);
        final Map<String, String> given = given(scheme, chat, settings);
        final Path adapter = transports.find(scheme);
        final boolean shows = adapter != null && execution.description(adapter).takes(DISPLAY);
        final Path file = roster.addressesFile(scheme, chat);
        final Path shown = roster.displaysFile(scheme, chat);
        final Refused[] refused = new Refused[1];
        try {
            FileLocks.holding(
                    TransportRoster.lockOf(file),
                    () -> {
                        try {
                            enrolled(
                                    scheme, chat, task, agent, settings, given, shows, file, shown);
                        } catch (Refused ex) {
                            refused[0] = ex;
                        }
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            // A name nobody recorded could be handed to the next task as well.
            throw new Refused(
                    "the names of "
                            + chat.project()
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
            Chat chat,
            String task,
            @Nullable String agent,
            Map<String, Object> settings,
            Map<String, String> given,
            boolean shows,
            Path file,
            Path shownFile)
            throws Refused, IOException {
        // Under the lock a close records the name under: a start never lands in a closed room.
        ended(scheme, chat);
        final String project = chat.project();
        final Map<String, String> held = new LinkedHashMap<>(TransportRoster.names(shownFile));
        final String shown =
                shows
                        ? display(
                                enrollmentTask(project, task),
                                task,
                                agent,
                                roster.heldWithEarlier(project, held, file))
                        : null;
        final String named = contractName(project, task);
        final List<String> verb = chat.verb("enroll", "--task", named);
        if (shown != null) {
            verb.add("--display");
            verb.add(shown);
        }
        final Map<?, ?> said = execution.run(scheme, settings, given, verb.toArray(String[]::new));
        Directories.create(file.getParent());
        final Path enrolledFile = roster.enrolledFile(scheme, chat);
        final Map<String, String> enrolledAs =
                new LinkedHashMap<>(TransportRoster.names(enrolledFile));
        if (!named.equals(enrolledAs.get(task))) {
            // Retire must give the transport the name the account was made under, and find the
            // conversation it is in when the task's own record is gone.
            Directories.create(enrolledFile.getParent());
            enrolledAs.put(task, named);
            TransportRoster.whole(enrolledFile, Json.write(enrolledAs));
        }
        // After the record: secrets no record names would be found by no retire.
        if (said.get(TransportRun.SECRETS) instanceof Map<?, ?> secrets && !secrets.isEmpty()) {
            execution.keep(scheme, "task/" + task, secrets);
        }
        // Read last, so that a retire finds the name and the secrets of an account this refuses.
        final Reading<EnrollAnswer> reading = EnrollAnswer.read(said);
        final EnrollAnswer answer = reading.value();
        if (answer == null) {
            throw new Refused(AnswerMembers.wrong(scheme, "enroll", reading), 76);
        }
        final Path leavesFile = roster.leavesFile(scheme, chat);
        final Map<String, String> leaving = new LinkedHashMap<>(TransportRoster.names(leavesFile));
        final boolean leavesNow = Boolean.TRUE.equals(answer.leaves());
        if (leavesNow != "true".equals(leaving.get(task))) {
            Directories.create(leavesFile.getParent());
            if (leavesNow) {
                leaving.put(task, "true");
            } else {
                leaving.remove(task);
            }
            TransportRoster.whole(leavesFile, Json.write(leaving));
        }
        if (shown != null && !shown.equals(held.get(task))) {
            Directories.create(shownFile.getParent());
            held.put(task, shown);
            TransportRoster.whole(shownFile, Json.write(held));
        }
        final String address = answer.address();
        if (address != null && !address.isBlank()) {
            // How the task is named in the conversation - not a secret - so what is sent to it can
            // be asked about: 'receipt --by' takes it. Under the lock: two tasks of a project
            // started at once each wrote the file as it read it, and one task's address was lost.
            try {
                final Map<String, String> addresses =
                        new LinkedHashMap<>(TransportRoster.names(file));
                addresses.put(task, address);
                TransportRoster.whole(file, Json.write(addresses));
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
        final String logical = parts.recipients().task(container, project);
        if (logical != null) return logical;
        if (!container.matches(ContainerName.NAME_PATTERN)) return null;
        final var pending = parts.reservations().get().unmade(container);
        return pending != null && project.equals(pending.project()) ? pending.task() : null;
    }

    static final String DISPLAY = TransportRoster.DISPLAY;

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
        return TransportRoster.display(task, container, agent, held);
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
        return TransportRoster.earlierForm(task, agent, own);
    }

    /** Returns the room name for a verified logical task, without decoding a container. */
    static @Nullable String agentName(final @Nullable String task) {
        return TransportRoster.agentName(task);
    }

    /**
     * Returns the names the room shows for a project's enrolled tasks, as their enroll chose them.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Task container to its name; empty when none was given one.
     */
    Map<String, String> displays(String scheme, Chat chat) {
        return roster.displays(scheme, chat);
    }

    /**
     * Returns the recorded room displays a wake can use without asking a transport or the vault.
     */
    List<String> displayNames(
            final String project, final @Nullable Chat chat, final String container)
            throws IOException {
        return roster.displayNames(project, chat, container);
    }

    /**
     * Returns how each enrolled task of a project is named in its conversation, as {@code enroll}
     * said.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Task container to its address; empty when the transport named none.
     */
    Map<String, String> addresses(String scheme, Chat chat) {
        return roster.addresses(scheme, chat);
    }

    /**
     * Returns who has joined a project's conversation, as {@code join} named their account.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Person to their account.
     */
    Map<String, String> people(String scheme, Chat chat) {
        return roster.people(scheme, chat);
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
        return roster.persons(scheme, project);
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
    Map<String, String> heard(String scheme, Chat chat, java.util.Set<String> persons) {
        return roster.heard(scheme, chat, persons);
    }

    /**
     * Returns who is heard in a project's conversation, reading the persons only when somebody was
     * taken by their host account: a listing of who joined never runs the transport.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Person to their account.
     */
    Map<String, String> heard(String scheme, Chat chat) {
        return roster.heard(scheme, chat);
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
    void remember(String scheme, Chat chat, String person, String user) {
        roster.remember(scheme, chat, person, user);
    }

    /** Whether the transport's enroll said this task leaves its room when it stops. */
    private boolean leaves(String scheme, Chat chat, String task) {
        // And holds secrets to retire it with: a locked vault shows none, and a task is never
        // released while its account could not be taken out.
        return "true".equals(TransportRoster.names(roster.leavesFile(scheme, chat)).get(task))
                && !secrets(scheme, "task/" + task).isEmpty();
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
    boolean leave(String scheme, Chat chat, String task, Map<String, Object> settings)
            throws Refused {
        // The enroll's own answer for this task alone: another setup's may not have said it, and a
        // retire there would end the account for good.
        if (!leaves(scheme, chat, task)) {
            return false;
        }
        retire(scheme, chat, task, settings);
        return true;
    }

    java.util.Set<String> enrolled(String scheme, Chat chat) {
        // By its own record too: another conversation's task of this project is not this one's.
        return roster.enrolled(
                scheme,
                chat,
                container ->
                        owns(chat.project(), container)
                                && chat.equals(parts.chats().of(chat.project(), container)));
    }

    /** Returns the conversations of a project this machine keeps something of. */
    List<Chat> chats(String scheme, String project) {
        return roster.chats(scheme, project);
    }

    /** Returns the conversation a task is enrolled in, or {@code null} when it is in none. */
    @Nullable Chat enrolledIn(String scheme, String project, String task) {
        return roster.enrolledIn(scheme, project, task);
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
            Chat chat,
            Map<String, Object> settings,
            java.util.function.Predicate<String> here,
            java.util.function.BiConsumer<String, String> failed) {
        final List<String> left = new java.util.ArrayList<>();
        for (final String task : enrolled(scheme, chat)) {
            // The cheap question first, from the record already read: a task whose enroll did not
            // say it leaves never does, so it costs no look at the containers.
            if (!leaves(scheme, chat, task)) {
                continue;
            }
            final Refused[] refused = new Refused[1];
            try {
                // Looked at and left under the name's lock a start takes too: a start that began
                // after the look would have its fresh account forgotten by this retire.
                final boolean gone =
                        parts.reservations()
                                .get()
                                .mutate(
                                        task,
                                        () -> {
                                            if (here.test(task)) {
                                                return Boolean.FALSE;
                                            }
                                            try {
                                                return leave(scheme, chat, task, settings);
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
    public void retire(String scheme, Chat chat, String task, Map<String, Object> settings)
            throws Refused {
        lendable(scheme, "retire");
        final Map<String, String> own = secrets(scheme, "task/" + task);
        if (!own.isEmpty()) {
            final Map<String, String> given = given(scheme, chat, settings);
            given.putAll(own);
            final String named =
                    TransportRoster.names(roster.enrolledFile(scheme, chat))
                            .getOrDefault(task, task);
            execution.run(
                    scheme,
                    settings,
                    given,
                    chat.verb("retire", "--task", named).toArray(String[]::new));
            execution.forget(scheme, "task/" + task);
        }
        // Only once its account is gone: until then a head of its name still reaches it.
        roster.release(scheme, chat, task);
    }

    /** The transports whose clear of a project this lifecycle ran, handing it the account. */
    private final java.util.Set<String> projectCleared = new java.util.HashSet<>();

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
                    adapter == null ? TransportDescription.UNKNOWN : execution.required(adapter);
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
                // The transport's clear names its project, so a whole clear is one for each project
                // this machine keeps a conversation of. Every account kept for the transport, the
                // one made before there was one per server included, is handed to each and
                // forgotten only once they have succeeded; no settings are asked.
                final List<String> projects = roster.projects(scheme);
                final Map<String, Map<String, String>> kept = accountRecords(scheme);
                if (projects.isEmpty() && !kept.isEmpty() && !projectCleared.contains(scheme)) {
                    // Only a project's clear reaches what the account made: forgotten before any
                    // was handed it, it would be left on its server with nobody able to remove it.
                    throw new Refused(
                            "the "
                                    + scheme
                                    + " transport keeps an account, and no project is left whose"
                                    + " clear it could be handed to; the account is kept",
                            0);
                }
                if (kept.isEmpty()) {
                    for (final String each : projects) {
                        clearOnce(scheme, settings, Map.of(), each, true, removed);
                    }
                }
                for (final Map.Entry<String, Map<String, String>> each : kept.entrySet()) {
                    for (final String named : projects) {
                        clearOnce(scheme, settings, each.getValue(), named, true, removed);
                    }
                    execution.forget(scheme, each.getKey());
                }
            } else {
                // The account's alone: each conversation's relay names its secrets alike, so no
                // one map could hold them all.
                clearOnce(
                        scheme,
                        settings,
                        secrets(scheme, accountScope(scheme, settings)),
                        project,
                        false,
                        removed);
                projectCleared.add(scheme);
            }
        }
        if (!parts.vault().get().exists() || parts.opener().get().isEmpty()) {
            return removed;
        }
        if (project == null) {
            forgetAccounts(scheme);
            return removed;
        }
        try {
            parts.reservations()
                    .get()
                    .locked(
                            () -> {
                                final String chats = entry(scheme, Chat.scopes(project));
                                final String tasks =
                                        TaskSecrets.TRANSPORT_PREFIX + scheme + "/task/";
                                parts.vault()
                                        .get()
                                        .update(
                                                parts.opener().get().orElseThrow(),
                                                all -> {
                                                    all.keySet()
                                                            .removeIf(
                                                                    name -> name.startsWith(chats));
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
            roster.forget(scheme, project);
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
        execution.retainAccountReaches();
    }

    /**
     * A closed conversation, which a clear leaves on its transport.
     *
     * @param project Its project.
     * @param conversation Its name; "" for an entry that says why its project's could not be read.
     * @param room The room its setup named; "" where no record names one.
     * @param why Why its project's closed conversations could not be read; "" when they were.
     */
    public record Closed(String project, String conversation, String room, String why) {}

    /**
     * Returns each of a project's closed conversations, with the room its setup named, which a
     * clear of the project leaves on the transport: read before {@link #clear} forgets the record
     * that names it.
     *
     * @param scheme The transport.
     * @param project The project.
     * @return Them; empty when none was closed.
     * @throws Refused If the record of closed names cannot be read.
     */
    public List<Closed> closedRooms(String scheme, String project) throws Refused {
        try {
            return roster.closedRooms(scheme, project);
        } catch (IOException ex) {
            throw new Refused(
                    "the closed conversations of "
                            + project
                            + " cannot be read: "
                            + ex.getMessage(),
                    0);
        }
    }

    /**
     * Returns every closed conversation on a transport, as {@link #closedRooms(String, String)}
     * does for one project: read before an account's clear takes the records that name them. A
     * project whose record cannot be read gives one entry that says why, and the others are read
     * all the same.
     *
     * @param scheme The transport.
     * @return Them, by project.
     * @throws Refused If the projects that have one cannot be listed.
     */
    public List<Closed> closedRooms(String scheme) throws Refused {
        final List<String> projects;
        try {
            projects = roster.closedProjects(scheme);
        } catch (IOException ex) {
            throw new Refused(
                    "the closed conversations of the "
                            + scheme
                            + " transport cannot be read: "
                            + ex.getMessage(),
                    0);
        }
        final List<Closed> rooms = new java.util.ArrayList<>();
        for (final String project : projects) {
            try {
                rooms.addAll(closedRooms(scheme, project));
            } catch (Refused ex) {
                rooms.add(new Closed(project, "", "", String.valueOf(ex.getMessage())));
            }
        }
        return rooms;
    }

    /**
     * The folders under a transport's records that keep the names of its closed conversations,
     * which a clear leaves, since a closed name is never free again.
     *
     * @return Their names.
     */
    public static List<String> closedRecords() {
        return TransportRoster.CLOSED;
    }

    /**
     * Lets a person into a project's conversation, and returns what they are to be shown, once.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @param person Whom the account is for.
     * @param settings What the project says to this transport.
     * @return What the transport printed: {@code where}, {@code user}, {@code room} and {@code
     *     shown}. Never kept.
     * @throws Refused If the transport refused.
     */
    Map<?, ?> join(String scheme, Chat chat, String person, Map<String, Object> settings)
            throws Refused {
        notAnAgent(person);
        final Map<String, String> given = given(scheme, chat, settings);
        return execution.run(
                scheme,
                settings,
                given,
                chat.verb("join", "--person", person).toArray(String[]::new));
    }

    /**
     * Removes a person from a conversation, with the same secrets and settings as join.
     *
     * @param scheme The transport.
     * @param chat The conversation.
     * @param person Whom to remove.
     * @param settings What the project says to this transport.
     * @return What the transport removed, or an empty object when nothing remained.
     * @throws Refused If part is not offered or the transport refused.
     */
    public Map<?, ?> part(String scheme, Chat chat, String person, Map<String, Object> settings)
            throws Refused {
        // Listed by a join before persons were checked, a name read as an option is one.
        login(person);
        final Path adapter = transports.find(scheme);
        if (adapter == null || !execution.description(adapter).offers("part")) {
            throw new Refused(
                    adapter == null
                            ? "the " + scheme + " transport does not offer part"
                            : execution
                                    .refusal(adapter)
                                    .map(why -> "the " + scheme + " transport was refused: " + why)
                                    .orElse("the " + scheme + " transport does not offer part"),
                    0);
        }
        final Map<String, String> given = given(scheme, chat, settings);
        return execution.run(
                scheme,
                settings,
                given,
                chat.verb("part", "--person", person).toArray(String[]::new));
    }

    private static final int ROOM_ID_LENGTH = 1024;

    private static final int SHOWN_LENGTH = 256;

    /**
     * Reads current membership without making a room or keeping any of the transport's answer.
     *
     * @param scheme The transport.
     * @param project The project.
     * @param settings What the project says to this transport.
     * @param offline Whether the project is offline, which fences the verb to this machine.
     * @return The judged room and its members, with an empty room before setup.
     * @throws Refused If the verb is unsupported, the transport refuses or its answer is invalid.
     */
    RoomMembers members(String scheme, Chat chat, Map<String, Object> settings, boolean offline)
            throws Refused {
        final Path adapter = TransportSettingsCheck.installed(scheme, transports.find(scheme));
        final TransportDescription described = execution.description(adapter);
        if (!described.offers("members") || !described.takes(TransportInput.INPUT)) {
            throw new Refused(
                    execution
                            .refusal(adapter)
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
                    execution.run(
                            scheme,
                            described,
                            settings,
                            given(scheme, chat, settings),
                            parts.knownProject(verbs, scheme, chat.project(), offline),
                            chat.verb("members").toArray(String[]::new));
        } catch (final IllegalArgumentException
                | org.fuin.porelo.core.process.CommandException ex) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport's members could not run fenced: "
                            + StartStep.cleanLines(String.valueOf(ex.getMessage())),
                    77);
        }
        return judgedMembers(said, chat, described.takes(LOGIN), containersOf(scheme, chat));
    }

    /** Each name a task was enrolled under, to the container it is. */
    private Map<String, String> containersOf(String scheme, Chat chat) {
        final Map<String, String> containers = new LinkedHashMap<>();
        TransportRoster.names(roster.enrolledFile(scheme, chat))
                .forEach((container, named) -> containers.put(named, container));
        return containers;
    }

    private RoomMembers judgedMembers(
            Map<?, ?> said, Chat chat, boolean takesLogin, Map<String, String> enrolledAs)
            throws Refused {
        final Reading<MembersAnswer> reading = MembersAnswer.read(said);
        final MembersAnswer answer = reading.value();
        if (answer == null) {
            throw badMembers(AnswerMembers.unread(reading));
        }
        final List<Member> listed = answer.members();
        final String named = answer.room();
        final String room = named == null ? "" : memberText(named, "room", ROOM_ID_LENGTH, true);
        if (room.isEmpty() && !listed.isEmpty()) {
            throw badMembers("room is absent for a nonempty members list");
        }
        final List<RoomMembers.Member> members = new java.util.ArrayList<>();
        final java.util.Set<String> ids = new java.util.HashSet<>();
        final java.util.Set<String> tasks = new java.util.HashSet<>();
        final String ownLogin = takesLogin ? login() : "";
        java.util.@Nullable Set<String> containers = null;
        for (final Member row : listed) {
            final String id = memberText(row.id(), "id", ROOM_ID_LENGTH, false);
            final String shown = memberText(row.shown(), "shown", SHOWN_LENGTH, true);
            final String state = memberText(row.state(), "state", 6, false);
            final String kind = memberText(row.kind(), "kind", 6, false);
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
                if (row.task() != null) {
                    throw badMembers("task is allowed only on kind task");
                }
                members.add(new RoomMembers.Member(id, shown, state, kind, null));
                continue;
            }
            final String enrolled = memberText(row.task(), "task", ContainerName.MAX_LENGTH, false);
            final String task = enrolledAs.getOrDefault(enrolled, enrolled);
            if (takesLogin) {
                final String owner = memberText(row.login(), LOGIN, 32, false);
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
                        parts.tasks().get().stream()
                                .filter(eachTask -> chat.project().equals(eachTask.project()))
                                .map(TaskInventory.Task::name)
                                .filter(name -> chat.equals(parts.chats().of(chat.project(), name)))
                                .collect(java.util.stream.Collectors.toSet());
            }
            if (!containers.contains(task)) {
                throw badMembers("task is not a recorded container of " + chat);
            }
            if (!tasks.add(task)) {
                throw badMembers("duplicate task container");
            }
            members.add(new RoomMembers.Member(id, shown, state, kind, task));
        }
        return new RoomMembers(room, members);
    }

    private static String memberText(
            @Nullable String text, String field, int longest, boolean empty) throws Refused {
        if (text == null
                || text.length() > longest
                || !empty && text.isBlank()
                || text.codePoints().anyMatch(Character::isISOControl)) {
            throw badMembers(
                    field + " must be a control-free string of at most " + longest + " characters");
        }
        return text;
    }

    static Refused badMembers(String detail) {
        return new Refused("the transport answered members with an invalid " + detail, 76);
    }

    /** Even a successful display field must not carry a credential supplied on this invocation. */
    static boolean echoesCredential(@Nullable Object value, Map<String, String> secrets) {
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
    @Nullable Conversation conversation(String scheme, Chat chat) {
        final Path file = roster.state(scheme, chat);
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

    /**
     * Returns every host a project's conversations reach, as their setups said: they share the
     * project's settings, so a verb for one of them goes nowhere another would not.
     */
    List<String> reaches(String scheme, String project) {
        return chats(scheme, project).stream()
                .map(chat -> conversation(scheme, chat))
                .filter(java.util.Objects::nonNull)
                .flatMap(conversation -> conversation.reaches().stream())
                .distinct()
                .toList();
    }

    private boolean owns(String project, String container) {
        if (!container.matches(ContainerName.NAME_PATTERN)) return false;
        final var identity = parts.recipients().lookup(container, null);
        if (identity instanceof TaskIdentities.Found found) {
            return project.equals(found.identity().project());
        }
        if (identity instanceof TaskIdentities.Refused refused
                && refused.reason() == TaskIdentities.Reason.MISSING) {
            final var owner = parts.reservations().get().owner(container);
            return owner != null && project.equals(owner.project());
        }
        return false;
    }

    /**
     * Returns the secrets kept for a scope.
     *
     * @param scheme The transport.
     * @param scope {@code account}, a conversation's {@link Chat#scope} or {@code task/<t>}.
     * @return The variables, empty when nothing is kept or the vault is locked.
     */
    public Map<String, String> secrets(String scheme, String scope) {
        final Optional<VaultFile.Opener> opener = parts.opener().get();
        if (opener.isEmpty() || !parts.vault().get().exists()) {
            // Locked: nothing read before may be used any longer.
            parts.cache().drop();
            return Map.of();
        }
        final VaultEntry entry;
        try {
            entry = parts.cache().read(parts.vault().get(), opener.get()).get(entry(scheme, scope));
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
        final SettingsAnswer answer = TransportSettingsCheck.answer(scheme, said);
        if (!TransportSettingsCheck.refused(answer).isEmpty()) {
            // Settings it refuses name no instance to lend at or register at, whatever else it
            // said.
            return checks.settings(scheme, answer, Map.of(), null);
        }
        final String person = TransportSettingsCheck.personInstance(scheme, answer.person());
        final Map<String, String> lent = lentInstances(scheme, adapter, answer.lent());
        return checks.settings(scheme, answer, lent, person);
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
            outcome = parts.features().forRequest(feature);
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
        if (adapter == null || !execution.description(adapter).offers("settings")) {
            return null;
        }
        return execution.run(scheme, settings, Map.of(), "settings");
    }

    /** Refuses a verb the transport does not list: a verb it does not list is never run. */
    private void offered(String scheme, String verb) throws Refused {
        final Path adapter = TransportSettingsCheck.installed(scheme, transports.find(scheme));
        final TransportDescription description;
        try {
            description = execution.named(adapter);
            checks.offered(scheme, verb, description);
        } catch (final org.fuin.porelo.wire.adapter.AdapterRefused
                | org.fuin.porelo.wire.adapter.FunctionNotSupported ex) {
            throw new Refused(TransportDescription.shown(ex, adapter), 69);
        }
    }

    private void writable(String scheme) throws Refused {
        checks.writable(scheme);
    }

    private void readable(String scheme) throws Refused {
        checks.readable(scheme);
    }

    public static List<String> borrows(String scheme, TransportDescription described, String verb) {
        return TransportSettingsCheck.borrows(scheme, described, verb);
    }

    /**
     * Refuses before a verb's other checks when it borrows from a vault that is shut: those answer
     * for what the transport hands back, and this says what it needs first. The transport is asked
     * only when the vault is shut, so a transport that borrows nothing runs as it always did.
     */
    private void lendable(String scheme, String verb) throws Refused {
        if (!parts.vault().get().exists() || parts.opener().get().isPresent()) {
            return;
        }
        final Path adapter = transports.find(scheme);
        if (adapter != null) {
            checks.lendable(scheme, verb, execution.description(adapter));
        }
    }

    /**
     * Returns this account's login on this host, which is the person's, as a transport that takes
     * it is given it.
     *
     * @return The login.
     * @throws Refused If it is no name a transport takes.
     */
    public static String login() throws Refused {
        return TransportRun.login();
    }

    /**
     * Refuses a person who would be shown as a task's agent: a line headed by that name would then
     * be read as the task's own words.
     *
     * @param person Whom the account is for.
     * @throws Refused If it begins with "Agent " or "agent-", in any case.
     */
    static void notAnAgent(final String person) throws Refused {
        TransportRun.notAnAgent(person);
    }

    /**
     * Returns a login as a transport is given it.
     *
     * @param login The account's login.
     * @return The login.
     * @throws Refused If it is no name a transport takes.
     */
    static String login(final String login) throws Refused {
        return TransportRun.login(login);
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
        return TransportRun.withheld(text, secrets);
    }

    /**
     * Runs the transport's clear of a project once with these secrets, adding what it says it
     * removed; as part of the account's clear, fenced by the account's retained reaches.
     */
    private void clearOnce(
            String scheme,
            Map<String, Object> settings,
            Map<String, String> given,
            String project,
            boolean account,
            List<String> removed)
            throws Refused {
        final Map<?, ?> said =
                account
                        ? execution.accountClear(scheme, settings, given, project)
                        : execution.run(scheme, settings, given, "clear", "--project", project);
        final Reading<ClearAnswer> reading = ClearAnswer.read(said);
        final ClearAnswer answer = reading.value();
        if (answer == null) {
            // Never refused: the transport has cleared, and a refusal would keep the account and
            // the secrets of a conversation that is gone.
            removed.add(
                    "the "
                            + scheme
                            + " transport's "
                            + AnswerMembers.unread(reading)
                            + " cannot be read");
            return;
        }
        final List<String> listed = answer.removed();
        if (listed != null) {
            removed.addAll(listed);
        }
    }

    /**
     * Every account kept for a transport, by its scope: {@code account} for one made for the whole
     * transport, {@code account/<server>} for one made for a server. Empty when the vault is
     * locked.
     */
    private Map<String, Map<String, String>> accountRecords(String scheme) {
        final Optional<VaultFile.Opener> opener = parts.opener().get();
        if (opener.isEmpty() || !parts.vault().get().exists()) {
            return Map.of();
        }
        final String own = entry(scheme, "account");
        final Map<String, Map<String, String>> found = new java.util.TreeMap<>();
        try {
            parts.cache()
                    .read(parts.vault().get(), opener.get())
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
        execution.update(
                scheme,
                all -> all.keySet().removeIf(key -> key.equals(own) || key.startsWith(own + "/")));
    }

    /** The secrets a verb about a conversation is given: the account's and its relay's. */
    private Map<String, String> given(String scheme, Chat chat, Map<String, Object> settings)
            throws Refused {
        return given(scheme, chat, accountScope(scheme, settings));
    }

    private Map<String, String> given(String scheme, Chat chat, String accountScope) {
        return roster.given(scheme, chat, accountScope, this::secrets);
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
        final SettingsAnswer answer = TransportSettingsCheck.answer(scheme, said);
        final List<String> refused = TransportSettingsCheck.refused(answer);
        if (!refused.isEmpty()) {
            throw new Refused(
                    "the "
                            + scheme
                            + " transport refused the project's settings, so no account is chosen"
                            + " for them: "
                            + String.join("; ", refused),
                    70);
        }
        final String name = TransportSettingsCheck.accountName(scheme, answer);
        return name == null ? "account" : "account/" + name;
    }

    private Map<String, String> lentInstances(
            String scheme, Path adapter, @Nullable Map<String, String> said) throws Refused {
        if (said == null) {
            return Map.of();
        }
        return checks.lentInstances(scheme, said, execution.description(adapter).lent().keySet());
    }
}
