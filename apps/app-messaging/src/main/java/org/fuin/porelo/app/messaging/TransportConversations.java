package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.MessageFile;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * What the host does once per pass for every transport that keeps a conversation of its own - a
 * room - before each mailbox is moved along: fetches what arrived in each project's conversation,
 * hands each message to the task it names, and tells the conversation which messages a task's agent
 * has taken.
 *
 * <p><strong>One poll per project's conversation, not per task</strong>, with the project's secrets
 * from {@code setup}: so everything a poll brings is known to be that project's, and a task's short
 * name in {@code metadata.to} is that project's task - never another project's task of the same
 * name. A poll per task would hand each task every other task's messages. A message for a task on
 * another machine is not this machine's, and is dropped here: the conversation is shared, this
 * machine's inbox is only the part of it that names one of its tasks.
 *
 * <p><strong>Read is when the agent takes it</strong> (decided 2026-09-29): a message that has
 * moved from the task's {@code inbox/new} to {@code inbox/cur} gets the transport's {@code read}
 * with that task's secrets, once, for a transport that confirms reading.
 */
public final class TransportConversations {

    /**
     * Beside a mailbox's record: messages that came through a conversation, one file name per line.
     */
    public static final String ARRIVED = "conversation-arrived";

    /** Beside a mailbox's record: those already marked read, one file name per line. */
    static final String MARKED = "conversation-read";

    /**
     * Beside a mailbox's record: those the transport refused to mark read, never asked about again.
     */
    static final String MARK_REFUSED = "conversation-read-refused";

    /**
     * Beside a mailbox's record: what this task sent that was read where it went, one file name per
     * line.
     */
    static final String ANSWERED = "conversation-sent-read";

    /**
     * How long what a task sent is asked about when the account's settings name no other time: a
     * message nobody read in a week is not waited on.
     */
    static final java.time.Duration DEFAULT_ASKED_FOR = java.time.Duration.ofDays(7);

    /**
     * A task that takes part in a conversation on this machine.
     *
     * @param container The task.
     * @param mailbox Its mailbox.
     * @param chat The conversation its start named.
     * @param scheme The transport whose conversation it is in.
     * @param display The display to match, {@code null} to derive it, or empty when none may match.
     * @param task The verified logical task, or {@code null} before verification.
     */
    public record Member(
            String container,
            Mailbox mailbox,
            Chat chat,
            String scheme,
            @Nullable String display,
            @Nullable String task) {
        Member(
                String container,
                Mailbox mailbox,
                Chat chat,
                String scheme,
                @Nullable String display) {
            this(container, mailbox, chat, scheme, display, null);
        }

        Member(String container, Mailbox mailbox, Chat chat, String scheme) {
            this(container, mailbox, chat, scheme, null, null);
        }

        /** Returns its project. */
        String project() {
            return chat.project();
        }
    }

    /**
     * What one pass did.
     *
     * @param handed Message file name to the task it was handed to.
     * @param dropped How many were for no task on this machine.
     * @param marked Message file names marked read.
     * @param failures What could not be done.
     */
    public record Outcome(
            Map<String, String> handed, int dropped, List<String> marked, List<String> failures) {}

    private final Parts parts;

    private final TransportLifecycle.Parts transport;

    private final TransportDirectory transports;

    private final TransportLifecycle lifecycle;

    private final TransportVerbs verbs;

    /**
     * Creates conversations with readers and transport execution supplied by the composition.
     * Package-private, so main code of another module cannot hand it a stand-in vault or runner.
     */
    TransportConversations(final Parts parts, final TransportDirectory transports) {
        this.parts = java.util.Objects.requireNonNull(parts, "parts");
        this.transport = parts.lifecycle();
        this.transports = transports;
        this.lifecycle = TransportLifecycle.of(transport, transports);
        this.verbs =
                new TransportVerbs(
                        transport.runner(), transport.programs(), transport.limits().get());
    }

    /** Creates a command's conversations. */
    TransportConversations(final PoreloContext context, final TransportDirectory transports) {
        this(Parts.of(context), transports);
    }

    /** Creates conversations for the machine's installed transports. */
    public static TransportConversations of(final PoreloContext context) {
        final Parts parts = Parts.of(context);
        return new TransportConversations(
                parts, TransportDirectory.of(parts.lifecycle().paths().get().messaging()));
    }

    /** The lifecycle readers and current project policies used by conversation passes. */
    public record Parts(
            TransportLifecycle.Parts lifecycle,
            java.util.function.Predicate<String> offline,
            java.util.function.IntSupplier askedAboutDays) {
        /** Requires every reader and action at the composition boundary. */
        public Parts {
            java.util.Objects.requireNonNull(lifecycle, "lifecycle");
            java.util.Objects.requireNonNull(offline, "offline");
            java.util.Objects.requireNonNull(askedAboutDays, "askedAboutDays");
        }

        /** Reads the machine's dependencies, sharing the context's cache of decrypted entries. */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    TransportLifecycle.Parts.of(context),
                    project -> TransportVerbs.offline(context, project),
                    () -> context.account().askedAboutDays());
        }

        /** Supplies explicit file and program locations to the lifecycle's parts. */
        Parts withFilesAndPrograms(
                final Path files, final java.util.function.Function<String, Path> programs) {
            return new Parts(
                    lifecycle.withFilesAndPrograms(files, programs), offline, askedAboutDays);
        }
    }

    /**
     * Returns what a transport needs to act as a task: that task's secrets, and the project's
     * conversation as the destination.
     *
     * @param scheme The transport.
     * @param chat The conversation the task takes part in.
     * @param container The task.
     * @return What it is given, or {@code null} when the task holds nothing for this transport.
     */
    public TransportSend.@Nullable Acting acting(String scheme, Chat chat, String container)
            throws java.io.IOException {
        final String project = chat.project();
        final TransportLifecycle.Conversation conversation = lifecycle.conversation(scheme, chat);
        if (conversation == null) return null;
        if (transport.recipients().identity(container, project) == null) {
            throw new IOException(
                    "The sending task has no verified identity in project " + project);
        }
        final Map<String, String> secrets = lifecycle.secrets(scheme, "task/" + container);
        if (secrets.isEmpty()) {
            // Its project's conversation is there and its account is not: run without it, the
            // transport refused, and the message came back held with the transport's words about a
            // variable. It waits instead, and goes once the account can be read - an unlocked vault
            // - or the task is taken in by starting it again.
            throw new java.io.IOException(
                    "this task has no account in the project's "
                            + scheme
                            + " conversation that"
                            + " can be read here: the vault is locked, or the task was never taken in");
        }
        // Each task of the project by its name and its short name, to its account: whom a message
        // to a task mentions.
        final Map<String, String> accounts = new LinkedHashMap<>();
        lifecycle
                .addresses(scheme, chat)
                .forEach(
                        (task, account) -> {
                            final TaskIdentity identity =
                                    transport.recipients().identity(task, project);
                            if (identity != null) accounts.put(task, account);
                        });
        final Map<String, String> aliases = new LinkedHashMap<>(accounts);
        accounts.forEach(
                (task, account) -> {
                    final String logical = transport.recipients().task(task, project);
                    if (logical != null
                            && transport.recipients().lookup(logical, project)
                                    instanceof TaskIdentities.Found found
                            && task.equals(found.identity().container())) {
                        aliases.putIfAbsent(logical, account);
                    }
                });
        return new TransportSend.Acting(
                secrets,
                conversation.conversation(),
                aliases,
                conversation.reaches(),
                parts.offline().test(project));
    }

    /**
     * Runs one pass: polls each project's conversation, hands out what arrived, marks what was
     * taken.
     *
     * @param members The tasks on this machine that take part in a conversation.
     * @return What happened.
     */
    public Outcome pass(List<Member> members) {
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> marked = new ArrayList<>();
        final List<String> failures = new ArrayList<>();
        int dropped = 0;
        final Map<String, List<Member>> byConversation = new LinkedHashMap<>();
        members.forEach(
                member ->
                        byConversation
                                .computeIfAbsent(
                                        key(member.scheme(), member.chat()),
                                        key -> new ArrayList<>())
                                .add(member));
        for (final List<Member> group : byConversation.values()) {
            final String scheme = group.getFirst().scheme();
            final Chat chat = group.getFirst().chat();
            final String project = chat.project();
            final Path adapter = transports.find(scheme);
            final Map<String, String> secrets = lifecycle.secrets(scheme, chat.scope());
            if (adapter == null || secrets.isEmpty()) {
                // Not installed, or never set up: the task's start says so; nothing to poll with
                // here.
                continue;
            }
            try {
                final Path inbound =
                        transport
                                .paths()
                                .get()
                                .xdg()
                                .state()
                                .resolve("transport")
                                .resolve(scheme)
                                .resolve("inbound")
                                .resolve(project)
                                .resolve(chat.name());
                Directories.create(inbound);
                final TransportDescription described = TransportDescription.of(verbs, adapter);
                if (described == TransportDescription.UNKNOWN) {
                    // A refused description is said once per pass, by name, rather than the
                    // conversation going quiet.
                    TransportDescription.refusal(verbs, adapter)
                            .ifPresent(
                                    why ->
                                            failures.add(
                                                    "the "
                                                            + scheme
                                                            + " transport was refused: "
                                                            + why));
                }
                // Where a waiting poll runs for this conversation, it fetches; here only what it
                // left is handed out.
                if (!WAITING.contains(key(scheme, chat))) {
                    poll(adapter, described, secrets, inbound, scheme, project, 0, failures);
                }
                final Map<String, String> accounts = lifecycle.addresses(scheme, chat);
                final java.util.Set<String> persons = lifecycle.persons(scheme, project);
                final TransportLifecycle.Conversation conversation =
                        lifecycle.conversation(scheme, chat);
                dropped +=
                        handOut(
                                inbound,
                                withDisplays(group),
                                accounts,
                                lifecycle.heard(scheme, chat, persons),
                                persons,
                                ours(conversation),
                                (person, user) -> lifecycle.remember(scheme, chat, person, user),
                                handed,
                                failures,
                                new HelperAnswer(
                                        adapter,
                                        secrets,
                                        conversation,
                                        transport.project(verbs, scheme, project, false)));
                if (described.takes(DIRECT)) {
                    for (final Member member : group) {
                        if (!WAITING.contains(key(member.scheme(), member.container()))) {
                            dropped += direct(adapter, member, handed, failures, 0);
                        }
                    }
                }
                if ("read".equals(TransportDescription.of(verbs, adapter).confirms())) {
                    for (final Member member : group) {
                        try {
                            marked.addAll(markRead(adapter, member, failures));
                            askRead(adapter, member, failures);
                        } catch (final java.nio.file.NoSuchFileException ex) {
                            if (!member.mailbox().gone()) {
                                throw ex;
                            }
                            // Removed while its transport was asked: the others go on.
                        }
                    }
                }
            } catch (IOException ex) {
                failures.add(String.valueOf(ex.getMessage()));
            } catch (final CommandException ex) {
                // This project's alone: the others' conversations are still asked.
                failures.add(unfenced(scheme, project, ex));
            }
        }
        return new Outcome(handed, dropped, marked, failures);
    }

    /**
     * Marks what the tasks took as read, and asks what the people read, for a transport that
     * confirms by reading: right after a delivery, so the person sees it read then and not at the
     * next timed pass.
     *
     * @param members The tasks something was delivered to.
     * @return What could not be done.
     */
    List<String> confirm(final List<Member> members) {
        final List<String> failures = new ArrayList<>();
        for (final Member member : members) {
            final Path adapter = transports.find(member.scheme());
            if (adapter == null
                    || !"read".equals(TransportDescription.of(verbs, adapter).confirms())) {
                continue;
            }
            try {
                markRead(adapter, member, failures);
                askRead(adapter, member, failures);
            } catch (IOException ex) {
                if (!(ex instanceof java.nio.file.NoSuchFileException && member.mailbox().gone())) {
                    // A task removed while its transport was asked is no failure.
                    failures.add(String.valueOf(ex.getMessage()));
                }
            } catch (final CommandException ex) {
                failures.add(unfenced(member.scheme(), member.project(), ex));
            }
        }
        return failures;
    }

    /**
     * Hands arriving task messages to the task they name, with what came beside them.
     *
     * @param inbound Where the transport put them.
     * @param members The project's tasks on this machine.
     * @param handed Filled with message to task.
     * @param said Filled with refusals of a person's words; an unmatched task recipient is silent.
     * @return How many were for no task here, and were dropped.
     * @throws IOException If a file cannot be moved.
     */
    static int handOut(
            Path inbound, List<Member> members, Map<String, String> handed, List<String> said)
            throws IOException {
        return handOut(inbound, members, Map.of(), Map.of(), handed, said);
    }

    /** What a transport announces when its poll hands over a person's words in the room. */
    static final String PERSONS = "persons";

    /**
     * The conversations, and the tasks' direct chats, whose polls wait on the server now, by {@link
     * #key}.
     */
    static final Set<String> WAITING = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** How long a waiting poll holds the server's answer open, at most. */
    static final int WAIT_SECONDS = 30;

    /**
     * Returns how long a waiting poll holds the server's answer open here.
     *
     * @return {@link #WAIT_SECONDS} times the services factor, in whole seconds rounded up.
     */
    int waitSeconds() {
        return Math.toIntExact(
                Math.ceilDiv(
                        transport
                                .limits()
                                .get()
                                .services(java.time.Duration.ofSeconds(WAIT_SECONDS))
                                .toMillis(),
                        1000));
    }

    static String key(final String scheme, final String name) {
        return scheme + "\n" + name;
    }

    /** Never equal to a task's key: no container's name holds a slash. */
    static String key(final String scheme, final Chat chat) {
        return key(scheme, chat.scope());
    }

    /**
     * Asks a conversation's transport once what arrived, as its relay.
     *
     * @param wait How long the server may hold the answer open for something to arrive; 0 to answer
     *     at once.
     */
    private void poll(
            final Path adapter,
            final TransportDescription described,
            final Map<String, String> secrets,
            final Path inbound,
            final String scheme,
            final String project,
            final int wait,
            final List<String> failures) {
        // A person's words in the room as well, from a transport that says it hands them over.
        final List<String> poll =
                new ArrayList<>(List.of(adapter.toString(), "poll", "--into", inbound.toString()));
        if (described.takes(PERSONS)) {
            poll.add("--" + PERSONS);
        }
        if (wait > 0) {
            poll.addAll(List.of("--wait", String.valueOf(wait)));
        }
        final CommandResult polled =
                transport
                        .project(verbs, scheme, project, false)
                        .run(TransportInput.handed(Command.of(poll), described, null, secrets));
        said(polled, "what arrived for " + project, scheme, failures);
    }

    /**
     * Says what a poll said: its failure, and what it skipped and why even when it succeeded, so a
     * message a transport would not hand over is never lost without a word (walk 10, 2026-10-04).
     */
    private static void said(
            final CommandResult polled,
            final String what,
            final String scheme,
            final List<String> failures) {
        if (!polled.successful()) {
            failures.add(
                    "the "
                            + scheme
                            + " transport could not be asked "
                            + what
                            + " (exit "
                            + polled.exitCode()
                            + "): "
                            + polled.standardError().strip());
        } else if (!polled.standardError().isBlank()) {
            failures.add(
                    "the "
                            + scheme
                            + " transport, asked "
                            + what
                            + ": "
                            + polled.standardError().strip());
        }
    }

    /**
     * Fetches a conversation and its tasks' direct chats once, each poll waiting on the server up
     * to {@link #waitSeconds} for something to arrive, and hands out what came - for a loop that
     * keeps a person's word seconds from the task rather than a pass's minute.
     *
     * @param group The project's tasks on this machine that take part in it.
     * @return What happened.
     */
    Outcome waitOnce(final List<Member> group) {
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> failures = new ArrayList<>();
        if (group.isEmpty()) {
            return new Outcome(handed, 0, List.of(), failures);
        }
        final String scheme = group.getFirst().scheme();
        final Chat chat = group.getFirst().chat();
        final String project = chat.project();
        final Path adapter = transports.find(scheme);
        final Map<String, String> secrets = lifecycle.secrets(scheme, chat.scope());
        int dropped = 0;
        if (adapter != null && !secrets.isEmpty()) {
            try {
                final TransportDescription described = TransportDescription.of(verbs, adapter);
                final Path inbound =
                        transport
                                .paths()
                                .get()
                                .xdg()
                                .state()
                                .resolve("transport")
                                .resolve(scheme)
                                .resolve("inbound")
                                .resolve(project)
                                .resolve(chat.name());
                Directories.create(inbound);
                poll(
                        adapter,
                        described,
                        secrets,
                        inbound,
                        scheme,
                        project,
                        waitSeconds(),
                        failures);
                final Map<String, String> accounts = lifecycle.addresses(scheme, chat);
                final java.util.Set<String> persons = lifecycle.persons(scheme, project);
                final TransportLifecycle.Conversation conversation =
                        lifecycle.conversation(scheme, chat);
                dropped +=
                        handOut(
                                inbound,
                                withDisplays(group),
                                accounts,
                                lifecycle.heard(scheme, chat, persons),
                                persons,
                                ours(conversation),
                                (person, user) -> lifecycle.remember(scheme, chat, person, user),
                                handed,
                                failures,
                                new HelperAnswer(
                                        adapter,
                                        secrets,
                                        conversation,
                                        transport.project(verbs, scheme, project, false)));
            } catch (IOException ex) {
                failures.add(String.valueOf(ex.getMessage()));
            } catch (final CommandException ex) {
                failures.add(unfenced(scheme, project, ex));
            }
        }
        return new Outcome(handed, dropped, List.of(), failures);
    }

    /**
     * Fetches what people said to one task in its direct chats, waiting on the server for it, and
     * hands it to that task: a loop of its own per task, so no other poll of its account runs
     * beside it (2026-10-04).
     *
     * @param member The task.
     * @return What happened.
     */
    Outcome waitDirect(final Member member) {
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> failures = new ArrayList<>();
        final Path adapter = transports.find(member.scheme());
        if (adapter != null) {
            try {
                direct(adapter, member, handed, failures, waitSeconds());
            } catch (IOException ex) {
                failures.add(String.valueOf(ex.getMessage()));
            } catch (final CommandException ex) {
                failures.add(unfenced(member.scheme(), member.project(), ex));
            }
        }
        return new Outcome(handed, 0, List.of(), failures);
    }

    /**
     * Says why a project's verb was refused before it ran, as one failure of the pass; a verb that
     * ran and failed is not this pass's to judge.
     */
    private static String unfenced(
            final String scheme, final String project, final CommandException ex) {
        final @Nullable String refusal = TransportFence.refusal(ex);
        if (refusal == null) {
            throw ex;
        }
        return "the " + scheme + " transport could not run fenced for " + project + ": " + refusal;
    }

    /** What a transport announces when its poll can wait on the server for something to arrive. */
    static final String WAITS = "waits";

    /** What a transport announces when it keeps several conversations of one project apart. */
    static final String CONVERSATIONS = "conversations";

    /** What a transport announces when it reads a task's direct chats and sends into them. */
    static final String DIRECT = "direct";

    /**
     * Fetches what people said to one task in its direct chats, with the task's own account, and
     * hands it to that task alone.
     */
    private int direct(
            final Path adapter,
            final Member member,
            final Map<String, String> handed,
            final List<String> failures,
            final int wait)
            throws IOException {
        final Map<String, String> secrets =
                lifecycle.secrets(member.scheme(), "task/" + member.container());
        if (secrets.isEmpty()) {
            return 0;
        }
        final Path into =
                transport
                        .paths()
                        .get()
                        .xdg()
                        .state()
                        .resolve("transport")
                        .resolve(member.scheme())
                        .resolve("direct")
                        .resolve(member.container());
        Directories.create(into);
        final List<String> poll =
                new ArrayList<>(
                        List.of(
                                adapter.toString(),
                                "poll",
                                "--into",
                                into.toString(),
                                "--" + DIRECT));
        if (wait > 0) {
            poll.addAll(List.of("--wait", String.valueOf(wait)));
        }
        final CommandResult polled =
                transport
                        .project(verbs, member.scheme(), member.project(), false)
                        .run(
                                TransportInput.handed(
                                        Command.of(poll),
                                        TransportDescription.of(verbs, adapter),
                                        null,
                                        secrets));
        said(
                polled,
                "what was said to " + member.container() + " directly",
                member.scheme(),
                failures);
        // Who is heard, and which accounts are tasks', are read after the poll: a wait may outlast
        // a join, a remembered person, a reading that dropped one or a task enrolled.
        final Map<String, String> accounts = lifecycle.addresses(member.scheme(), member.chat());
        final java.util.Set<String> persons = lifecycle.persons(member.scheme(), member.project());
        final TransportLifecycle.Conversation conversation =
                lifecycle.conversation(member.scheme(), member.chat());
        return handOut(
                into,
                withDisplays(List.of(member)),
                accounts,
                lifecycle.heard(member.scheme(), member.chat(), persons),
                persons,
                ours(conversation),
                (person, user) -> lifecycle.remember(member.scheme(), member.chat(), person, user),
                handed,
                failures,
                new HelperAnswer(
                        adapter,
                        lifecycle.secrets(member.scheme(), member.chat().scope()),
                        conversation,
                        transport.project(verbs, member.scheme(), member.project(), false)));
    }

    /**
     * A person's words as a transport hands them over: {@code
     * <time>--<transport>-person-<id>.json}, unsigned.
     */
    static final java.util.regex.Pattern PERSON =
            java.util.regex.Pattern.compile(".*--[a-z0-9-]+-person-[^/]*\\.json");

    /** Beside a message a transport handed over: the account that posted it in the conversation. */
    static final String SENDER_SUFFIX = ".sender";

    /**
     * Hands a task's message to the local task of this project named by its {@code metadata.to}.
     *
     * <p>The container name, short task name and {@code Agent <Name>} display name match exactly. A
     * message to {@code people}, or to nobody here, reaches no task; the persons still see it in
     * the room. A message never goes back to its posting account. A person's words in the room
     * still go to every task, and in a direct chat to the one task it is with, without filtering.
     *
     * @param inbound Where the transport put them.
     * @param members The project's tasks on this machine.
     * @param accounts Each task's account in the conversation, as {@code enroll} named it.
     * @param people Each person who joined, to their account.
     * @param handed Filled with message to the tasks it was handed to.
     * @param said Filled with refusals of a person's words; an unmatched task recipient is silent.
     * @return How many reached no task here.
     * @throws IOException If a file cannot be written or moved.
     */
    static int handOut(
            Path inbound,
            List<Member> members,
            Map<String, String> accounts,
            Map<String, String> people,
            Map<String, String> handed,
            List<String> said)
            throws IOException {
        return handOut(
                inbound,
                members,
                accounts,
                people,
                java.util.Set.of(),
                java.util.Set.of(),
                (person, user) -> {},
                handed,
                said,
                null);
    }

    /** Uses the room's assigned names, which can differ from the names of the tasks. */
    private List<Member> withDisplays(final List<Member> members) {
        if (members.isEmpty()) {
            return members;
        }
        final Member first = members.getFirst();
        final Map<String, String> displays = lifecycle.displays(first.scheme(), first.chat());
        final List<Member> verified = new ArrayList<>();
        for (Member member : members) {
            final TaskIdentity identity =
                    transport.recipients().identity(member.container(), member.project());
            if (identity == null) continue;
            verified.add(
                    new Member(
                            member.container(),
                            member.mailbox(),
                            member.chat(),
                            member.scheme(),
                            TaskRecipients.displays(identity.task(), member.container(), displays)
                                    .stream()
                                    .findFirst()
                                    .orElse(""),
                            identity.task()));
        }
        return List.copyOf(verified);
    }

    /** This machine's own account in the conversation, which is never a person's. */
    private static java.util.Set<String> ours(
            final TransportLifecycle.@Nullable Conversation conversation) {
        return conversation == null || conversation.address().isEmpty()
                ? java.util.Set.of()
                : java.util.Set.of(conversation.address());
    }

    private static int handOut(
            Path inbound,
            List<Member> found,
            Map<String, String> accounts,
            Map<String, String> heard,
            java.util.Set<String> persons,
            java.util.Set<String> ours,
            java.util.function.BiConsumer<String, String> learned,
            Map<String, String> handed,
            List<String> said,
            @Nullable HelperAnswer answer)
            throws IOException {
        final String project =
                found.isEmpty() ? "this project" : "'" + found.getFirst().project() + "'";
        // A task removed since the members were found is none: what came for it went into a
        // mailbox made again, and its retired name stayed taken.
        final List<Member> members =
                found.stream().filter(member -> member.mailbox().exists()).toList();
        final Map<String, String> displays = new LinkedHashMap<>();
        members.stream()
                .filter(member -> member.display() != null)
                .forEach(
                        member ->
                                displays.put(
                                        member.container(),
                                        java.util.Objects.requireNonNull(
                                                member.display(),
                                                "filtered for a recorded display")));
        int dropped = 0;
        // Each person taken is heard by the next file at once, so a second sender cannot claim
        // the same host account in the same batch.
        final Map<String, String> people = new LinkedHashMap<>(heard);
        for (final Path message : messages(inbound)) {
            final String name = message.getFileName().toString();
            final Path signature = message.resolveSibling(name + ".sig");
            final Path sender = message.resolveSibling(name + SENDER_SUFFIX);
            final boolean taskMessage =
                    Files.isRegularFile(signature)
                            && !MessageSay.ROLE.equals(MessageFile.role(message));
            final List<Member> readers;
            final @Nullable String person;
            final byte @Nullable [] bytes;
            if (!Files.isRegularFile(signature) && PERSON.matcher(name).matches()) {
                final PersonsWords words =
                        PersonsWords.read(message, members, accounts, people, persons, ours);
                if (words.refused() != null) {
                    said.add("dropped " + name + ": " + words.refused());
                    Files.deleteIfExists(message);
                    dropped++;
                    continue;
                }
                final String newcomer = words.person();
                final String learnedAs = words.learned();
                if (newcomer != null && learnedAs != null) {
                    // Kept as join keeps a person, so a task can answer them by name.
                    learned.accept(newcomer, learnedAs);
                    people.put(newcomer, learnedAs);
                }
                if (words.answerTo() != null) {
                    try {
                        final String why =
                                answer == null
                                        ? "the project's transport is unavailable"
                                        : answer.send(inbound, words.answerTo());
                        said.add(
                                why == null
                                        ? "answered " + name + ": it named only the room's helpers"
                                        : "could not answer " + name + ": " + why);
                    } catch (final IOException ex) {
                        said.add(
                                "could not answer "
                                        + name
                                        + ": the answer could not be written or removed");
                    } finally {
                        Files.deleteIfExists(message);
                        Files.deleteIfExists(signature);
                        Files.deleteIfExists(sender);
                    }
                    dropped++;
                    continue;
                }
                readers = words.readers();
                person = words.person();
                bytes = words.message();
            } else if (taskMessage && forPeopleAlone(message)) {
                // Meant for the persons, who read it in the room: handed to another task, each
                // agent's answer to them woke every other one, who answered in turn.
                Files.deleteIfExists(message);
                Files.deleteIfExists(signature);
                Files.deleteIfExists(sender);
                continue;
            } else {
                final String posted =
                        Files.isRegularFile(sender)
                                ? Files.readString(sender, StandardCharsets.UTF_8).strip()
                                : "";
                final List<String> addressed = taskMessage ? recipients(message) : List.of();
                readers =
                        members.stream()
                                .filter(
                                        member ->
                                                !taskMessage || names(member, addressed, displays))
                                .filter(
                                        member ->
                                                posted.isEmpty()
                                                        || !posted.equals(
                                                                accounts.get(member.container())))
                                .toList();
                person = null;
                bytes = null;
            }
            if (readers.isEmpty() && !taskMessage) {
                said.add(
                        "dropped "
                                + name
                                + ": no task of "
                                + project
                                + " on this machine is to read it");
            }
            int reached = 0;
            for (final Member to : readers) {
                try {
                    to.mailbox().ensure(to.mailbox().inbound());
                    if (person != null) {
                        Files.writeString(
                                to.mailbox()
                                        .inbound()
                                        .resolve(name + MessageDelivery.PERSON_SUFFIX),
                                person,
                                StandardCharsets.UTF_8);
                    } else if (Files.isRegularFile(signature)) {
                        Files.copy(
                                signature,
                                to.mailbox().inbound().resolve(name + ".sig"),
                                StandardCopyOption.REPLACE_EXISTING);
                    }
                    // The message last, through a neighbour and a rename, so a task's pass never
                    // sees a
                    // message whose companion is still on its way, nor half of one.
                    final Path staged = to.mailbox().inbound().resolve("." + name + ".tmp");
                    if (bytes != null) {
                        Files.write(staged, bytes);
                    } else {
                        Files.copy(message, staged, StandardCopyOption.REPLACE_EXISTING);
                    }
                    Files.move(
                            staged,
                            to.mailbox().inbound().resolve(name),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                    to.mailbox().ensure(to.mailbox().record());
                    Files.writeString(
                            to.mailbox().record().resolve(ARRIVED),
                            name + "\n",
                            StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.APPEND);
                    handed.merge(name, to.container(), (was, also) -> was + ", " + also);
                    reached++;
                } catch (final java.nio.file.NoSuchFileException ex) {
                    if (!to.mailbox().gone()) {
                        throw ex;
                    }
                    // Removed since the members were found: that reader is none, and the others
                    // still get it - the group's pass goes on.
                }
            }
            if (reached == 0) {
                dropped++;
            }
            Files.deleteIfExists(message);
            Files.deleteIfExists(signature);
            Files.deleteIfExists(sender);
        }
        return dropped;
    }

    private List<String> markRead(Path adapter, Member member, List<String> failures)
            throws IOException {
        if (!member.mailbox().exists()) {
            // Removed since the members were found: nothing of it is marked or written.
            return List.of();
        }
        final Set<String> taken = taken(member.mailbox());
        if (taken.isEmpty()) {
            return List.of();
        }
        final Map<String, String> secrets =
                lifecycle.secrets(member.scheme(), "task/" + member.container());
        if (secrets.isEmpty()) {
            return List.of();
        }
        final List<String> marked = new ArrayList<>();
        final TransportDescription described = TransportDescription.of(verbs, adapter);
        for (final String name : taken) {
            final CommandResult result =
                    transport
                            .project(verbs, member.scheme(), member.project(), false)
                            .run(
                                    TransportInput.handed(
                                            Command.of(adapter.toString(), "read", reference(name)),
                                            described,
                                            null,
                                            secrets));
            if (result.successful()) {
                Files.writeString(
                        member.mailbox().record().resolve(MARKED),
                        name + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
                marked.add(name);
            } else if (result.exitCode() != TransportSend.TEMPORARY) {
                // Refused (77: a token rejected, or no room of the account holds it): asked again
                // it stays refused.
                Files.writeString(
                        member.mailbox().record().resolve(MARK_REFUSED),
                        name + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
                failures.add(
                        "the "
                                + member.scheme()
                                + " transport refused to mark a message to "
                                + member.container()
                                + " read (exit "
                                + result.exitCode()
                                + "): "
                                + result.standardError().strip());
            }
        }
        return marked;
    }

    /**
     * Asks, for what this task sent through the conversation in the last week and nobody has read
     * yet, whether it has been read where it went - {@code receipt <reference> --by <address>} -
     * and records it as read when it has. The address is the recipient's as the transport named it:
     * a task's from {@code enroll}, a person's from {@code join}. One the transport never named is
     * not asked about.
     *
     * @param adapter The transport.
     * @param member The task that sent.
     * @param failures Filled with what could not be asked.
     * @throws IOException If a record cannot be read or written.
     */
    private void askRead(Path adapter, Member member, List<String> failures) throws IOException {
        final Path sent = member.mailbox().sent();
        if (!member.mailbox().exists() || !Files.isDirectory(sent)) {
            return;
        }
        final Set<String> answered = lines(member.mailbox().record().resolve(ANSWERED));
        final Map<String, String> tasks = lifecycle.addresses(member.scheme(), member.chat());
        final Map<String, String> people = lifecycle.heard(member.scheme(), member.chat());
        final Map<String, String> secrets =
                lifecycle.secrets(member.scheme(), "task/" + member.container());
        if (secrets.isEmpty() || tasks.isEmpty() && people.isEmpty()) {
            return;
        }
        final java.time.Instant since =
                java.time.Instant.now()
                        .minus(java.time.Duration.ofDays(parts.askedAboutDays().getAsInt()));
        final List<Path> receipts;
        try (Stream<Path> listed = Files.list(sent)) {
            receipts =
                    listed.filter(path -> path.getFileName().toString().endsWith(".receipt.json"))
                            .sorted()
                            .toList();
        }
        final TransportDescription described = TransportDescription.of(verbs, adapter);
        for (final Path receipt : receipts) {
            final String name = receipt.getFileName().toString().replace(".receipt.json", "");
            final Path message = sent.resolve(name);
            if (answered.contains(name)
                    || !Files.isRegularFile(message)
                    || Files.getLastModifiedTime(receipt).toInstant().isBefore(since)) {
                continue;
            }
            final String reference = text(receipt, null, "reference");
            final String to = recipient(message);
            final String address =
                    to == null
                            ? null
                            : addressOf(
                                    transport.recipients(), to, member.project(), tasks, people);
            if (reference == null || address == null || to == null) {
                continue;
            }
            final CommandResult result =
                    transport
                            .project(verbs, member.scheme(), member.project(), false)
                            .run(
                                    TransportInput.handed(
                                            Command.of(
                                                    adapter.toString(),
                                                    "receipt",
                                                    reference,
                                                    "--by",
                                                    address),
                                            described,
                                            null,
                                            secrets));
            if (!result.successful()) {
                if (result.exitCode() != TransportSend.TEMPORARY) {
                    failures.add(
                            "whether "
                                    + to
                                    + " read a message from "
                                    + member.container()
                                    + " could not be asked (exit "
                                    + result.exitCode()
                                    + "): "
                                    + result.standardError().strip());
                }
                continue;
            }
            final Object answer;
            try {
                answer = org.fuin.porelo.wire.Json.parse(result.standardOutput());
            } catch (RuntimeException ex) {
                continue;
            }
            if (answer instanceof Map<?, ?> said && "read".equals(said.get("state"))) {
                new MessageRecord(member.mailbox())
                        .append(
                                MessageRecord.READ,
                                name,
                                MessageFile.id(message),
                                to,
                                said.get("at") instanceof String at ? "read at " + at : "",
                                MessageRecord.OUT);
                Files.writeString(
                        member.mailbox().record().resolve(ANSWERED),
                        name + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            }
        }
    }

    /**
     * Returns the address a peer name stands for in a project's conversation.
     *
     * @param to The name a message addressed.
     * @param project The project.
     * @param tasks Task container to address.
     * @param people Person to address.
     * @return The address, or {@code null} when the transport named none for it.
     */
    static @Nullable String addressOf(
            TransportLifecycle.Recipients recipients,
            String to,
            String project,
            Map<String, String> tasks,
            Map<String, String> people) {
        final var selected = recipients.lookup(to, project);
        if (selected instanceof TaskIdentities.Found found) {
            final String address = tasks.get(found.identity().container());
            if (address != null) return address;
        }
        return people.get(to);
    }

    private static @Nullable String text(Path file, @Nullable String section, String key) {
        try {
            if (org.fuin.porelo.wire.Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> document
                    && document.get(key) instanceof String value) {
                return value;
            }
        } catch (IOException | RuntimeException ex) {
            // Unreadable: nothing to ask about.
        }
        return null;
    }

    /**
     * Returns the messages that came through a conversation which this task's agent has taken -
     * moved into {@code inbox/cur} - and that are neither marked read nor refused that by the
     * transport.
     *
     * @param mailbox The task's mailbox.
     * @return Their file names.
     * @throws IOException If a record cannot be read.
     */
    static Set<String> taken(Mailbox mailbox) throws IOException {
        final Set<String> arrived = lines(mailbox.record().resolve(ARRIVED));
        if (arrived.isEmpty() || !Files.isDirectory(mailbox.inboxCur())) {
            return Set.of();
        }
        arrived.removeAll(lines(mailbox.record().resolve(MARKED)));
        arrived.removeAll(lines(mailbox.record().resolve(MARK_REFUSED)));
        final Set<String> taken = new LinkedHashSet<>();
        try (Stream<Path> current = Files.list(mailbox.inboxCur())) {
            // A file of that name the container wrote tells the transport nothing was read.
            current.filter(mailbox::delivered)
                    .map(path -> path.getFileName().toString())
                    // A maildir reader may append flags to the name it moves into cur
                    // ("<name>:2,S").
                    .map(name -> name.contains(":") ? name.substring(0, name.indexOf(':')) : name)
                    .filter(arrived::contains)
                    .forEach(taken::add);
        }
        return taken;
    }

    /**
     * Returns the reference a message's file name stands for: the name {@code poll} gave it, less
     * {@code .json}.
     *
     * @param name The file name.
     * @return The reference.
     */
    static String reference(String name) {
        return name.endsWith(".json") ? name.substring(0, name.length() - ".json".length()) : name;
    }

    /**
     * Whether a task's own signed message is for the persons alone: its one recipient, in any form
     * a dispatch takes - a word with spaces, a list of one beside blanks - is {@code people}. A
     * person's words to {@code people} are not: they reach the tasks as a person's always do.
     */
    private static boolean forPeopleAlone(final Path message) {
        try {
            if (MessageSay.ROLE.equals(MessageFile.role(message))
                    || !(org.fuin.porelo.wire.Json.parse(
                                    Files.readString(message, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> document)
                    || !(document.get("metadata") instanceof Map<?, ?> metadata)) {
                return false;
            }
            final List<String> named =
                    switch (metadata.get("to")) {
                        case String one -> List.of(one.strip());
                        case List<?> many ->
                                many.stream()
                                        .filter(String.class::isInstance)
                                        .map(each -> ((String) each).strip())
                                        .filter(each -> !each.isEmpty())
                                        .toList();
                        case null, default -> List.of();
                    };
            return named.equals(List.of(org.fuin.porelo.core.project.Mail.PEOPLE));
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * Uses this member's recorded project, so a shared container prefix never chooses a project.
     */
    private static boolean names(
            final Member member, final List<String> addressed, final Map<String, String> displays) {
        final List<String> shown =
                TaskRecipients.displays(member.task(), member.container(), displays);
        return addressed.stream()
                .anyMatch(to -> TaskRecipients.names(member.container(), member.task(), shown, to));
    }

    private static @Nullable String recipient(Path message) {
        final List<String> named = recipients(message);
        return named.size() == 1 ? named.getFirst() : null;
    }

    /**
     * Returns whom a message's {@code metadata.to} names: one string, or a list of strings, blank
     * ones left out; anything else names nobody.
     */
    private static List<String> recipients(Path message) {
        try {
            if (org.fuin.porelo.wire.Json.parse(Files.readString(message, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> document
                    && document.get("metadata") instanceof Map<?, ?> metadata) {
                return switch (metadata.get("to")) {
                    case String one -> one.isBlank() ? List.of() : List.of(one);
                    case List<?> many ->
                            many.stream()
                                    .filter(String.class::isInstance)
                                    .map(String.class::cast)
                                    .filter(each -> !each.isBlank())
                                    .toList();
                    case null, default -> List.of();
                };
            }
        } catch (IOException | RuntimeException ex) {
            // Not a message this can read: it names nobody here.
        }
        return List.of();
    }

    private static List<Path> messages(Path inbound) throws IOException {
        try (Stream<Path> entries = Files.list(inbound)) {
            return entries.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }

    private static Set<String> lines(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return new LinkedHashSet<>();
        }
        final Set<String> lines = new LinkedHashSet<>();
        for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                lines.add(line.strip());
            }
        }
        return lines;
    }
}
