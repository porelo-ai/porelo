package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.conversational;
import static org.fuin.porelo.daemon.PoreloDaemon.mailboxOf;
import static org.fuin.porelo.daemon.PoreloDaemon.messageKey;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.TaskRequestMapper.key;
import static org.fuin.porelo.daemon.VarlinkParameters.empty;
import static org.fuin.porelo.daemon.VarlinkParameters.flag;
import static org.fuin.porelo.daemon.VarlinkParameters.text;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The daemon's methods for messages, their conversation and their moderation.
 *
 * <p>One class per area, so a change to one area's methods is a change to its own file; {@link
 * PoreloDaemon} only says which areas there are.
 */
final class MessagingMethods {

    private MessagingMethods() {}

    /**
     * Reads the project's live room membership: whole when it fits one message, else its first
     * members and what pages the rest.
     */
    static Map<String, Object> roomMembers(
            PoreloContext context, RoomMemberPages pages, Map<String, Object> parameters) {
        final String name = text(parameters, "project");
        final org.fuin.porelo.core.project.Project project;
        try {
            project = org.fuin.porelo.app.model.GateSupport.byName(context, name);
        } catch (RuntimeException ex) {
            throw new VarlinkException(INTERFACE + ".NoSuchProject", Map.of("project", name));
        }
        try {
            final org.fuin.porelo.app.messaging.RoomMembers members =
                    org.fuin.porelo.app.messaging.RoomMembers.read(context, project);
            return pages.first(
                    name,
                    members.room(),
                    members.members().stream()
                            .map(org.fuin.porelo.app.messaging.RoomMembers.Member::asMap)
                            .toList());
        } catch (org.fuin.porelo.app.messaging.RoomMembers.Refused ex) {
            throw switch (ex.failure()) {
                case NO_TRANSPORT ->
                        new VarlinkException(
                                INTERFACE + ".NoTransport",
                                Map.of("project", name, "transport", ex.transport()));
                case NO_ROOM ->
                        new VarlinkException(INTERFACE + ".NoRoom", Map.of("project", name));
                case UNREACHABLE ->
                        new VarlinkException(
                                INTERFACE + ".HomeserverUnreachable",
                                Map.of(
                                        "project",
                                        name,
                                        "transport",
                                        ex.transport(),
                                        "message",
                                        String.valueOf(ex.getMessage()),
                                        "code",
                                        ex.code()));
                case REFUSED ->
                        new VarlinkException(
                                INTERFACE + ".ConversationRefused",
                                Map.of(
                                        "message",
                                        String.valueOf(ex.getMessage()),
                                        "code",
                                        ex.code()));
            };
        }
    }

    /**
     * Registers this area's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     */
    @SuppressWarnings("unused")
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            ReadingSweep sweep) {
        registerRoomMembersAndReadings(server, context, sweep);
        registerMessagesAndModeration(server, context);
    }

    private static void registerRoomMembersAndReadings(
            VarlinkServer server, PoreloContext context, ReadingSweep sweep) {

        server.method(
                "MessageKey",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(messageKey(context)));

        // One daemon's readings: a page is of the membership its first reply read.
        final RoomMemberPages roomMemberPages = new RoomMemberPages(java.time.Instant::now);

        sweep.add(roomMemberPages::release);

        server.method(
                "RoomMembers",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(roomMembers(context, roomMemberPages, parameters)));

        server.method(
                "RoomMembersPage",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleRoomMembersPage(roomMemberPages, parameters, replies));

        // The five message verbs. They are the same objects 'porelo talk' shows, through the same
        // classes, so an interface and a terminal cannot disagree about what a mailbox holds.
        server.method(
                "Peers",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handlePeers(context, parameters, replies));

        server.method(
                "Talk",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleTalk(context, parameters, replies));

        server.method(
                "Say",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleSay(context, parameters, replies));

        server.method(
                "Tell",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleTell(context, parameters, replies));

        server.method(
                "ReadHeld",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleReadHeld(context, parameters, replies));

        server.method(
                "Held",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handleHeld(context, parameters, replies));

        server.method(
                "Release",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleRelease(
                                context,
                                parameters,
                                replies,
                                org.fuin.porelo.app.base.AccountOwner.current()));

        // A person grants an authorization once, in a browser somewhere else. The stream says
        // "needed" with the link, then how it ended: no client polls a consent flow, so no question
        // gets two grants. A person joins a project's conversation with an account made for them.
        // Answered once: the login is in this reply and nowhere else, never kept.
        server.method(
                "SetUpMessages",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(setUpMessages(context, parameters)));

        server.method(
                "JoinMessages",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(joinMessages(context, parameters)));
    }

    private static void registerMessagesAndModeration(VarlinkServer server, PoreloContext context) {

        // Answered once: the admitted machine's secret is in this reply and nowhere else.
        server.method(
                "AdmitMachine",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(admitMachine(context, parameters)));

        server.method(
                "DismissMachine",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(dismissMachine(context, parameters)));

        server.method(
                "RemoveMessageMember",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(removeMessageMember(context, parameters)));

        server.method(
                "MessageMembers",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleMessageMembers(context, parameters, replies));

        server.method(
                "Moderate",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleModerate(context, parameters, replies));
    }

    /** Answers {@code RoomMembersPage}. */
    private static void handleRoomMembersPage(
            RoomMemberPages roomMemberPages,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {
        replies.last(
                roomMemberPages.page(
                        text(parameters, "project"),
                        text(parameters, "reading"),
                        org.fuin.porelo.wire.varlink.VarlinkNumbers.longParameter(
                                parameters, "from")));
    }

    /** Answers {@code Peers}. */
    private static void handlePeers(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.base.Mailbox mailbox = mailboxOf(context, parameters);
        final org.fuin.porelo.core.project.Project project =
                org.fuin.porelo.core.project.ProjectReader.read(projectFile(parameters, context));
        final org.fuin.porelo.app.messaging.Moderation moderation =
                org.fuin.porelo.app.messaging.Moderation.of(context, project);
        final java.util.List<Map<String, Object>> peers = new java.util.ArrayList<>();
        // With the project's other tasks, as the pass delivers to them: the contract
        // says whom this task may address, and listing only the file's peers hid the
        // tasks it reaches by name.
        final org.fuin.porelo.core.project.Mail mail =
                org.fuin.porelo.app.messaging.MessageRelease.peersOf(
                        context, text(parameters, "task"));
        // Counted the way the budget counts, so what a client shows is what the next
        // pass enforces.
        final org.fuin.porelo.app.messaging.MessageBudget budget =
                new org.fuin.porelo.app.messaging.MessageBudget(
                        new org.fuin.porelo.app.messaging.MessageRecord(mailbox), mail);
        for (final org.fuin.porelo.core.project.Mail.Peer peer : mail.peers()) {
            final org.fuin.porelo.app.messaging.Moderation.Peer state =
                    moderation.peer(peer.name());
            final Map<String, Object> each = new LinkedHashMap<>();
            each.put("name", peer.name());
            each.put("address", peer.address());
            each.put("trust", peer.trust());
            each.put("perDay", peer.perDay());
            each.put("sentToday", budget.sentToday(peer.name()));
            each.put("receivedToday", budget.receivedToday(peer.name()));
            each.put("mode", state.mode());
            each.put("held", state.held());
            peers.add(each);
        }
        replies.last(Map.of("peers", peers));
    }

    /** Answers {@code Talk}. */
    private static void handleTalk(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            throw new VarlinkException(INTERFACE + ".StreamRequired", Map.of("method", "Talk"));
        }
        // Every mailbox on the machine, from the records themselves: what happened to a
        // message is written down as it happens, so following the record is following
        // the conversation without a second copy of it that could disagree.
        final Map<String, Integer> seen = new java.util.HashMap<>();
        boolean first = true;
        try {
            while (replies.open()) {
                for (final org.fuin.porelo.app.base.Mailbox mailbox :
                        new org.fuin.porelo.app.base.Mailboxes(context.paths()).all()) {
                    final String task = mailbox.root().getFileName().toString();
                    final java.util.List<Map<String, Object>> lines =
                            new org.fuin.porelo.app.messaging.MessageRecord(mailbox).entries();
                    if (first) {
                        // Live only, as the contract says: what was there before a
                        // client listened is not news.
                        seen.put(task, lines.size());
                        continue;
                    }
                    for (int i = seen.getOrDefault(task, 0); i < lines.size(); i++) {
                        replies.more(talkEvent(task, lines.get(i)));
                    }
                    seen.put(task, lines.size());
                }
                first = false;
                Thread.sleep(PoreloDaemon.talkInterval(context.limits()));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Answers {@code Say}. */
    private static void handleSay(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A name that is no task's, or a task without a mailbox, is answered as one.
        mailboxOf(context, parameters);
        final String said =
                switch (org.fuin.porelo.app.messaging.Talking.of(context)
                        .say(
                                text(parameters, "task"),
                                text(parameters, "peer"),
                                text(parameters, "kind"),
                                empty(parameters, "context"),
                                text(parameters, "text"))) {
                    case org.fuin.porelo.app.messaging.Talking.Gone gone ->
                            throw new VarlinkException(
                                    INTERFACE + ".NoSuchTask", Map.of("task", gone.container()));
                    case org.fuin.porelo.app.messaging.Talking.NoSuchPeer refused ->
                            throw new VarlinkException(
                                    INTERFACE + ".NoSuchPeer",
                                    Map.of("peer", refused.peer(), "detail", refused.detail()));
                    case org.fuin.porelo.app.messaging.Talking.Written written -> written.message();
                };
        // Written, not sent: the next pass puts it through the filter like any other
        // message, and saying "sent" here would promise something this step does not
        // do.
        replies.last(Map.of("message", said, "outcome", "WRITTEN"));
    }

    /** Answers {@code Tell}. */
    private static void handleTell(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        mailboxOf(context, parameters);
        final String said = text(parameters, "text").strip();
        if (said.isEmpty()) {
            throw new VarlinkException(INTERFACE + ".Failed", Map.of("message", "nothing to tell"));
        }
        // A person's word to this one task: its agent at rest is told it is there.
        if (!(org.fuin.porelo.app.messaging.Talking.of(context).tell(text(parameters, "task"), said)
                instanceof org.fuin.porelo.app.messaging.Talking.Delivered told)) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchTask", Map.of("task", text(parameters, "task")));
        }
        replies.last(Map.of("message", told.message()));
    }

    /** Answers {@code ReadHeld}. */
    private static void handleReadHeld(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.messaging.MessageRead.Held held =
                new org.fuin.porelo.app.messaging.MessageRead()
                        .read(mailboxOf(context, parameters), text(parameters, "id"));
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome", held.outcome().name());
        answer.put("standing", held.standing());
        answer.put("message", held.message());
        answer.put("id", held.id());
        answer.put("role", held.role());
        answer.put("peer", held.peer());
        answer.put("kind", held.kind());
        answer.put("at", held.at());
        answer.put("text", held.text());
        answer.put("reason", held.reason());
        answer.put("direction", held.direction());
        answer.put("mark", held.mark());
        replies.last(answer);
    }

    /** Answers {@code Held}. */
    private static void handleHeld(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // One task's mailbox when one is named - an unknown name is NoSuchTask, as
        // everywhere - or every mailbox on the machine.
        final java.util.List<org.fuin.porelo.app.base.Mailbox> mailboxes =
                empty(parameters, "task") == null
                        ? new org.fuin.porelo.app.base.Mailboxes(context.paths()).all()
                        : java.util.List.of(mailboxOf(context, parameters));
        final java.util.List<Map<String, Object>> messages = new java.util.ArrayList<>();
        for (final org.fuin.porelo.app.base.Mailbox mailbox : mailboxes) {
            for (final org.fuin.porelo.app.messaging.MessageRead.Held held :
                    new org.fuin.porelo.app.messaging.MessageRead().list(mailbox)) {
                final Map<String, Object> message = new LinkedHashMap<>();
                message.put("task", mailbox.root().getFileName().toString());
                message.put("standing", held.standing());
                message.put("message", held.message());
                message.put("id", held.id());
                message.put("role", held.role());
                message.put("peer", held.peer());
                message.put("kind", held.kind());
                message.put("at", held.at());
                message.put("reason", held.reason());
                message.put("direction", held.direction());
                message.put("mark", held.mark());
                messages.add(message);
            }
        }
        replies.last(Map.of("messages", messages));
    }

    /** Answers {@code Release}, recording the decision as the account's owner's. */
    private static void handleRelease(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {

        final org.fuin.porelo.app.messaging.MessageRelease.Result result =
                new org.fuin.porelo.app.messaging.MessageRelease()
                        .because(empty(parameters, "reason"))
                        .enrolledIn(
                                org.fuin.porelo.app.messaging.MessageRelease.enrolled(
                                        context, text(parameters, "task")))
                        .reading(
                                org.fuin.porelo.app.messaging.ReadingTasks.readsAnothersWork(
                                        context, text(parameters, "task")))
                        .decide(
                                mailboxOf(context, parameters),
                                text(parameters, "id"),
                                flag(parameters, "refuse"),
                                org.fuin.porelo.app.messaging.MessageRelease.peersOf(
                                        context, text(parameters, "task")),
                                caller);
        final Map<String, Object> reply = new java.util.LinkedHashMap<>();
        reply.put("outcome", result.outcome().name());
        reply.put("message", result.message());
        reply.put("id", result.id());
        reply.put("detail", result.detail());
        final org.fuin.porelo.app.messaging.MessageRelease.NotDeliverable code = result.code();
        if (code != null) {
            // Absent otherwise: a client that does not read it sees no change.
            reply.put("code", code.name());
        }
        replies.last(reply);
    }

    /** Answers {@code MessageMembers}. */
    private static void handleMessageMembers(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.core.project.Project project =
                conversational(context, text(parameters, "project"));
        replies.last(
                Map.of(
                        "members",
                        org.fuin.porelo.app.messaging.Conversations.members(context, project)
                                .entrySet()
                                .stream()
                                .map(
                                        member ->
                                                Map.of(
                                                        "person",
                                                        member.getKey(),
                                                        "user",
                                                        member.getValue()))
                                .toList()));
    }

    /** Answers {@code Moderate}. */
    private static void handleModerate(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Per project, for every task of it: 'task' is no longer needed and is ignored.
        final org.fuin.porelo.core.project.Project project =
                org.fuin.porelo.core.project.ProjectReader.read(projectFile(parameters, context));
        final org.fuin.porelo.app.messaging.Moderation.Change change =
                org.fuin.porelo.app.messaging.Moderation.of(context, project)
                        .set(
                                text(parameters, "name"),
                                parameters.get("held") instanceof Boolean held ? held : null,
                                empty(parameters, "mode"),
                                project);
        if (change.peer() == null) {
            throw new VarlinkException(INTERFACE + ".Failed", Map.of("message", change.refused()));
        }
        replies.last(
                Map.of(
                        "name",
                        text(parameters, "name"),
                        "mode",
                        change.peer().mode(),
                        "held",
                        change.peer().held()));
    }

    /**
     * Sets up a project's conversation, answering what the transport made.
     *
     * @param context The machine.
     * @param parameters {@code project}.
     * @return {@code messages}.
     */
    static Map<String, Object> setUpMessages(
            PoreloContext context, Map<String, Object> parameters) {
        return setUpMessages(
                context,
                parameters,
                org.fuin.porelo.app.model.OrganizationProjects.of(context),
                org.fuin.porelo.app.task.ProjectTaking::take);
    }

    /**
     * Sets up a project's conversation, taking first a project the host carries for this person and
     * that is not here yet, as its first start would, so its room opens before any task.
     *
     * @param context The machine.
     * @param parameters {@code project}.
     * @param projects What the host carries for this person.
     * @param taker How a carried project is taken.
     * @return {@code messages}.
     */
    static Map<String, Object> setUpMessages(
            PoreloContext context,
            Map<String, Object> parameters,
            org.fuin.porelo.app.model.OrganizationProjects projects,
            ProjectMethods.Taker taker) {
        final String name = text(parameters, "project");
        // Taken first when the host carries it and it is not taken here as the organization's,
        // as the listing judges a carried row: a file of the same name written here is not it.
        if (!org.fuin.porelo.app.model.DefaultProject.is(name)
                && org.fuin.porelo.app.model.ProjectSource.resolve(context, name).outcome()
                        != org.fuin.porelo.app.model.ProjectSource.Outcome.ORGANIZATION) {
            final Map<String, Object> took = ProjectMethods.taken(context, name, projects, taker);
            final Object reason = took.get("reason");
            if (!"".equals(reason) && !"not-carried".equals(reason)) {
                throw new VarlinkException(
                        INTERFACE + ".ConversationRefused",
                        Map.of("message", String.valueOf(took.get("words")), "code", 69));
            }
        }
        final org.fuin.porelo.core.project.Project project = talking(context, name);
        try {
            return Map.of(
                    "messages",
                    org.fuin.porelo.app.messaging.Conversations.setUp(context, project));
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            throw new VarlinkException(
                    INTERFACE + ".ConversationRefused",
                    Map.of("message", String.valueOf(ex.getMessage()), "code", ex.code()));
        }
    }

    /**
     * Joins a person to a project's conversation, answering the login made for them once.
     *
     * @param context The machine.
     * @param parameters {@code project}, {@code person}, {@code reset}.
     * @return {@code transport}, {@code login}, {@code shown} and {@code invited}.
     */
    static Map<String, Object> joinMessages(PoreloContext context, Map<String, Object> parameters) {
        final org.fuin.porelo.core.project.Project project =
                talking(context, text(parameters, "project"));
        final Map<?, ?> said;
        try {
            said =
                    org.fuin.porelo.app.messaging.Conversations.join(
                            context,
                            project,
                            text(parameters, "person"),
                            flag(parameters, "reset"));
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            if (ex.exists() != null) {
                throw new VarlinkException(
                        INTERFACE + ".MemberExists",
                        Map.of("person", text(parameters, "person"), "user", ex.exists()));
            }
            throw new VarlinkException(
                    INTERFACE + ".ConversationRefused",
                    Map.of("message", String.valueOf(ex.getMessage()), "code", ex.code()));
        }
        final Map<String, String> login = new LinkedHashMap<>();
        if (said.get("login") instanceof Map<?, ?> given) {
            given.forEach((key, value) -> login.put(String.valueOf(key), String.valueOf(value)));
        }
        return Map.of(
                "transport",
                project.mail().conversations().iterator().next(),
                "login",
                login,
                "shown",
                said.get("shown") instanceof String shown ? shown : "",
                // An account the person has already is invited, not made: no password to show.
                "invited",
                Boolean.TRUE.equals(said.get("invited")));
    }

    /** Returns the removal outcome or the same transport refusal as joining. */
    static Map<String, Object> removeMessageMember(
            PoreloContext context, Map<String, Object> parameters) {
        final org.fuin.porelo.core.project.Project project =
                talking(context, text(parameters, "project"));
        final org.fuin.porelo.app.messaging.Conversations.Removal removed;
        try {
            removed =
                    org.fuin.porelo.app.messaging.Conversations.remove(
                            context, project, text(parameters, "person"));
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            if (ex.missing() != null) {
                throw new VarlinkException(
                        INTERFACE + ".NoSuchMember", Map.of("person", ex.missing()));
            }
            throw new VarlinkException(
                    INTERFACE + ".ConversationRefused",
                    Map.of("message", String.valueOf(ex.getMessage()), "code", ex.code()));
        }
        return Map.of("user", removed.user(), "kept", removed.kept(), "why", removed.why());
    }

    /**
     * Lets another machine in, answering its admission and its secrets apart, once.
     *
     * @param context The machine.
     * @param parameters {@code project}, {@code machine}.
     * @return {@code admission} and {@code secrets}.
     */
    static Map<String, Object> admitMachine(PoreloContext context, Map<String, Object> parameters) {
        final org.fuin.porelo.core.project.Project project =
                talking(context, text(parameters, "project"));
        final Map<?, ?> said;
        try {
            said =
                    org.fuin.porelo.app.messaging.MachineTransports.admit(
                            context, project, text(parameters, "machine"));
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            throw refused(ex);
        }
        return Map.of(
                "admission",
                strings(said.get("admission")),
                "secrets",
                strings(said.get("secrets")));
    }

    /**
     * Takes another machine out.
     *
     * @param context The machine.
     * @param parameters {@code project}, {@code machine}.
     * @return {@code removed}.
     */
    static Map<String, Object> dismissMachine(
            PoreloContext context, Map<String, Object> parameters) {
        final org.fuin.porelo.core.project.Project project =
                talking(context, text(parameters, "project"));
        final Map<?, ?> said;
        try {
            said =
                    org.fuin.porelo.app.messaging.MachineTransports.dismiss(
                            context, project, text(parameters, "machine"));
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            throw refused(ex);
        }
        return Map.of("removed", list(said.get("removed")));
    }

    /**
     * Returns the project a conversation, a member or a machine is set up for, refusing {@code
     * default} by name before its file is read or any transport runs: it talks to nobody, and the
     * answer names a project repository as the way, as every surface says it.
     */
    private static org.fuin.porelo.core.project.Project talking(
            PoreloContext context, String name) {
        if (org.fuin.porelo.app.model.DefaultProject.is(name)) {
            throw new VarlinkException(
                    INTERFACE + ".ConversationRefused",
                    Map.of(
                            "message",
                            org.fuin.porelo.app.model.DefaultProject.NO_CONVERSATION,
                            "code",
                            78));
        }
        return conversational(context, name);
    }

    /**
     * Returns one record line as the Talk event a client is sent.
     *
     * @param task The mailbox's task.
     * @param line The line, as the record holds it.
     * @return The event; its {@code mark} is the pass's own verdict, never the message's word.
     */
    static Map<String, Object> talkEvent(final String task, final Map<String, Object> line) {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("task", task);
        for (final String key :
                java.util.List.of("at", "event", "message", "id", "peer", "detail")) {
            event.put(key, String.valueOf(line.getOrDefault(key, "")));
        }
        event.put("mark", line.get("mark") instanceof String mark ? mark : "");
        return event;
    }

    private static VarlinkException refused(
            org.fuin.porelo.app.messaging.Conversations.Refused ex) {
        return new VarlinkException(
                INTERFACE + ".ConversationRefused",
                Map.of("message", String.valueOf(ex.getMessage()), "code", ex.code()));
    }

    /** A map of strings from a parameter or an answer, empty when absent; other values dropped. */
    private static Map<String, String> strings(@org.jspecify.annotations.Nullable Object given) {
        final Map<String, String> found = new LinkedHashMap<>();
        if (given instanceof Map<?, ?> map) {
            map.forEach(
                    (key, value) -> {
                        if (value instanceof String text) {
                            found.put(String.valueOf(key), text);
                        }
                    });
        }
        return found;
    }

    /** A list of strings from a parameter or an answer, empty when absent. */
    private static java.util.List<String> list(@org.jspecify.annotations.Nullable Object given) {
        return given instanceof java.util.List<?> each
                ? each.stream().map(String::valueOf).toList()
                : java.util.List.of();
    }
}
