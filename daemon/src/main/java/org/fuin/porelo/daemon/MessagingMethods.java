package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.conversational;
import static org.fuin.porelo.daemon.PoreloDaemon.messageKey;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.AdmitMachineRequest;
import org.fuin.porelo.app.messaging.DismissMachineRequest;
import org.fuin.porelo.app.messaging.HeldRequest;
import org.fuin.porelo.app.messaging.JoinMessagesRequest;
import org.fuin.porelo.app.messaging.MessageMembersRequest;
import org.fuin.porelo.app.messaging.ModerateRequest;
import org.fuin.porelo.app.messaging.PeersRequest;
import org.fuin.porelo.app.messaging.ReadHeldRequest;
import org.fuin.porelo.app.messaging.ReleaseRequest;
import org.fuin.porelo.app.messaging.RemoveMessageMemberRequest;
import org.fuin.porelo.app.messaging.RoomMembersPageRequest;
import org.fuin.porelo.app.messaging.RoomMembersRequest;
import org.fuin.porelo.app.messaging.SayRequest;
import org.fuin.porelo.app.messaging.SetUpMessagesRequest;
import org.fuin.porelo.app.messaging.TellRequest;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.Allowed;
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
            PoreloContext context, RoomMemberPages pages, RoomMembersRequest request) {
        final String name = request.project();
        final org.fuin.porelo.core.project.Project project;
        try {
            project = org.fuin.porelo.app.model.GateSupport.byName(context, name);
        } catch (RuntimeException ex) {
            throw MessagingRefusals.noSuchProject(name);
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
            throw MessagingRefusals.room(name, ex);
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

        TypedMethods.register(
                server,
                MessagingRequests.MESSAGE_KEY,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(messageKey(context)));

        // One daemon's readings: a page is of the membership its first reply read.
        final RoomMemberPages roomMemberPages = new RoomMemberPages(java.time.Instant::now);

        sweep.add(roomMemberPages::release);

        TypedMethods.register(
                server,
                MessagingRequests.ROOM_MEMBERS,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(roomMembers(context, roomMemberPages, request)));

        TypedMethods.register(
                server,
                MessagingRequests.ROOM_MEMBERS_PAGE,
                Allowed.OWNER,
                (caller, request, replies) ->
                        handleRoomMembersPage(roomMemberPages, request, replies));

        // The five message verbs. They are the same objects 'porelo talk' shows, through the same
        // classes, so an interface and a terminal cannot disagree about what a mailbox holds.
        TypedMethods.register(
                server,
                MessagingRequests.PEERS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handlePeers(context, request, replies));

        TypedMethods.register(
                server,
                MessagingRequests.TALK,
                Allowed.OWNER,
                (caller, request, replies) -> handleTalk(context, replies));

        TypedMethods.register(
                server,
                MessagingRequests.SAY,
                Allowed.OWNER,
                (caller, request, replies) -> handleSay(context, request, replies));

        TypedMethods.register(
                server,
                MessagingRequests.TELL,
                Allowed.OWNER,
                (caller, request, replies) -> handleTell(context, request, replies));

        TypedMethods.register(
                server,
                MessagingRequests.READ_HELD,
                Allowed.OWNER,
                (caller, request, replies) -> handleReadHeld(context, request, replies));

        TypedMethods.register(
                server,
                MessagingRequests.HELD,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleHeld(context, request, replies));

        TypedMethods.register(
                server,
                MessagingRequests.RELEASE,
                Allowed.OWNER,
                (caller, request, replies) ->
                        handleRelease(
                                context,
                                request,
                                replies,
                                org.fuin.porelo.app.base.AccountOwner.current()));

        // A person grants an authorization once, in a browser somewhere else. The stream says
        // "needed" with the link, then how it ended: no client polls a consent flow, so no question
        // gets two grants. A person joins a project's conversation with an account made for them.
        // Answered once: the login is in this reply and nowhere else, never kept.
        TypedMethods.register(
                server,
                MessagingRequests.SET_UP_MESSAGES,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(setUpMessages(context, request)));

        TypedMethods.register(
                server,
                MessagingRequests.JOIN_MESSAGES,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(joinMessages(context, request)));
    }

    private static void registerMessagesAndModeration(VarlinkServer server, PoreloContext context) {

        // Answered once: the admitted machine's secret is in this reply and nowhere else.
        TypedMethods.register(
                server,
                MessagingRequests.ADMIT_MACHINE,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(admitMachine(context, request)));

        TypedMethods.register(
                server,
                MessagingRequests.DISMISS_MACHINE,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(dismissMachine(context, request)));

        TypedMethods.register(
                server,
                MessagingRequests.REMOVE_MESSAGE_MEMBER,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(removeMessageMember(context, request)));

        TypedMethods.register(
                server,
                MessagingRequests.MESSAGE_MEMBERS,
                Allowed.OWNER,
                (caller, request, replies) -> handleMessageMembers(context, request, replies));

        TypedMethods.register(
                server,
                MessagingRequests.MODERATE,
                Allowed.OWNER,
                (caller, request, replies) -> handleModerate(context, request, replies));
    }

    /** Answers {@code RoomMembersPage}. */
    private static void handleRoomMembersPage(
            RoomMemberPages roomMemberPages,
            RoomMembersPageRequest request,
            VarlinkServer.Replies replies)
            throws java.io.IOException {
        replies.last(roomMemberPages.page(request.project(), request.reading(), request.from()));
    }

    /** Answers {@code Peers}. */
    private static void handlePeers(
            PoreloContext context, PeersRequest request, VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.mailbox.Mailbox mailbox = mailboxOf(context, request.task());
        // A project nobody can name is refused as every project method refuses it.
        final java.nio.file.Path named = projectFile(request.project(), context);
        // With the project's other tasks, as the pass delivers to them: the contract
        // says whom this task may address, and listing only the file's peers hid the
        // tasks it reaches by name.
        final org.fuin.porelo.app.messaging.MessageRelease.ProjectPeers owned =
                org.fuin.porelo.app.messaging.MessageRelease.projectPeersOf(context, request.task())
                        .orElseThrow(() -> MessagingRefusals.noSuchTask(request.task()));
        // The decisions are read from the project the peers are, never from the one the call
        // names: another project's would show a peer held here as free.
        if (!owned.project().equals(request.project())) {
            throw new org.fuin.porelo.wire.varlink.VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "project"));
        }
        // The file the peers were read from decides about them; one that could not be read there
        // is read here, so its failure is answered as every project method answers it.
        final org.fuin.porelo.core.project.@org.jspecify.annotations.Nullable Project read =
                owned.file();
        final org.fuin.porelo.core.project.Project project =
                read != null ? read : context.projectReader().read(named);
        final org.fuin.porelo.app.messaging.Moderation moderation =
                org.fuin.porelo.app.messaging.Moderation.of(context, project);
        final java.util.List<Map<String, Object>> peers = new java.util.ArrayList<>();
        final org.fuin.porelo.core.project.Mail mail = owned.mail();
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
    private static void handleTalk(PoreloContext context, VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            throw MessagingRefusals.streamRequired("Talk");
        }
        // Every mailbox on the machine, from the records themselves: what happened to a
        // message is written down as it happens, so following the record is following
        // the conversation without a second copy of it that could disagree.
        final Map<String, Integer> seen = new java.util.HashMap<>();
        boolean first = true;
        try {
            while (replies.open()) {
                for (final org.fuin.porelo.app.mailbox.Mailbox mailbox :
                        new org.fuin.porelo.app.mailbox.Mailboxes(context.paths()).all()) {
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
            PoreloContext context, SayRequest request, VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A name that is no task's, or a task without a mailbox, is answered as one.
        mailboxOf(context, request.task());
        final String said =
                switch (org.fuin.porelo.app.messaging.Talking.of(context)
                        .say(
                                request.task(),
                                request.peer(),
                                request.kind(),
                                request.context(),
                                request.text())) {
                    case org.fuin.porelo.app.messaging.Talking.Gone gone ->
                            throw MessagingRefusals.noSuchTask(gone.container());
                    case org.fuin.porelo.app.messaging.Talking.NoSuchPeer refused ->
                            throw MessagingRefusals.noSuchPeer(refused.peer(), refused.detail());
                    case org.fuin.porelo.app.messaging.Talking.Written written -> written.message();
                };
        // Written, not sent: the next pass puts it through the filter like any other
        // message, and saying "sent" here would promise something this step does not
        // do.
        replies.last(Map.of("message", said, "outcome", "WRITTEN"));
    }

    /** Answers {@code Tell}. */
    private static void handleTell(
            PoreloContext context, TellRequest request, VarlinkServer.Replies replies)
            throws java.io.IOException {

        mailboxOf(context, request.task());
        final String said = request.text().strip();
        if (said.isEmpty()) {
            throw MessagingRefusals.failed("nothing to tell");
        }
        // A person's word to this one task: its agent at rest is told it is there.
        if (!(org.fuin.porelo.app.messaging.Talking.of(context).tell(request.task(), said)
                instanceof org.fuin.porelo.app.messaging.Talking.Delivered told)) {
            throw MessagingRefusals.noSuchTask(request.task());
        }
        replies.last(Map.of("message", told.message()));
    }

    /** Answers {@code ReadHeld}. */
    private static void handleReadHeld(
            PoreloContext context, ReadHeldRequest request, VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.messaging.MessageRead.Held held =
                new org.fuin.porelo.app.messaging.MessageRead()
                        .read(mailboxOf(context, request.task()), request.id());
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
            PoreloContext context, HeldRequest request, VarlinkServer.Replies replies)
            throws java.io.IOException {

        // One task's mailbox when one is named - an unknown name is NoSuchTask, as
        // everywhere - or every mailbox on the machine.
        final String task = request.task();
        final java.util.List<org.fuin.porelo.app.mailbox.Mailbox> mailboxes =
                task == null
                        ? new org.fuin.porelo.app.mailbox.Mailboxes(context.paths()).all()
                        : java.util.List.of(mailboxOf(context, task));
        final java.util.List<Map<String, Object>> messages = new java.util.ArrayList<>();
        for (final org.fuin.porelo.app.mailbox.Mailbox mailbox : mailboxes) {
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
            ReleaseRequest request,
            VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {

        final org.fuin.porelo.app.messaging.MessageRelease.Result result =
                new org.fuin.porelo.app.messaging.MessageRelease()
                        .because(request.reason())
                        .enrolledIn(
                                org.fuin.porelo.app.messaging.MessageRelease.enrolled(
                                        context, request.task()))
                        .reading(
                                org.fuin.porelo.app.messaging.ReadingTasks.readsAnothersWork(
                                        context, request.task()))
                        .decide(
                                mailboxOf(context, request.task()),
                                request.id(),
                                request.refused(),
                                org.fuin.porelo.app.messaging.MessageRelease.peersOf(
                                        context, request.task()),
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
            PoreloContext context, MessageMembersRequest request, VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.core.project.Project project =
                conversational(context, request.project());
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
            PoreloContext context, ModerateRequest request, VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Per project, for every task of it: 'task' is no longer needed and is ignored.
        final org.fuin.porelo.core.project.Project project =
                context.projectReader().read(projectFile(request.project(), context));
        final org.fuin.porelo.app.messaging.Moderation.Change change =
                org.fuin.porelo.app.messaging.Moderation.of(context, project)
                        .set(request.name(), request.held(), request.mode(), project);
        if (change.peer() == null) {
            throw MessagingRefusals.failed(change.refused());
        }
        replies.last(
                Map.of(
                        "name",
                        request.name(),
                        "mode",
                        change.peer().mode(),
                        "held",
                        change.peer().held()));
    }

    /**
     * Sets up a project's conversation, answering what the transport made.
     *
     * @param context The machine.
     * @param request The call, read.
     * @return {@code messages}.
     */
    static Map<String, Object> setUpMessages(PoreloContext context, SetUpMessagesRequest request) {
        return setUpMessages(
                context,
                request,
                org.fuin.porelo.app.model.OrganizationProjects.of(context),
                org.fuin.porelo.app.task.ProjectTaking::take);
    }

    /**
     * Sets up a project's conversation, taking first a project the host carries for this person and
     * that is not here yet, as its first start would, so its room opens before any task.
     *
     * @param context The machine.
     * @param request The call, read.
     * @param projects What the host carries for this person.
     * @param taker How a carried project is taken.
     * @return {@code messages}.
     */
    static Map<String, Object> setUpMessages(
            PoreloContext context,
            SetUpMessagesRequest request,
            org.fuin.porelo.app.model.OrganizationProjects projects,
            ProjectMethods.Taker taker) {
        final String name = request.project();
        // Taken first when the host carries it and it is not taken here as the organization's,
        // as the listing judges a carried row: a file of the same name written here is not it.
        if (!org.fuin.porelo.app.model.DefaultProject.is(name)
                && org.fuin.porelo.app.model.ProjectSource.resolve(context, name).outcome()
                        != org.fuin.porelo.app.model.ProjectSource.Outcome.ORGANIZATION) {
            final Map<String, Object> took = ProjectMethods.taken(context, name, projects, taker);
            final Object reason = took.get("reason");
            if (!"".equals(reason) && !"not-carried".equals(reason)) {
                throw MessagingRefusals.conversationRefused(String.valueOf(took.get("words")), 69);
            }
        }
        final org.fuin.porelo.core.project.Project project = talking(context, name);
        try {
            return Map.of(
                    "messages",
                    org.fuin.porelo.app.messaging.Conversations.setUp(context, project));
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            throw MessagingRefusals.refused(ex);
        }
    }

    /**
     * Joins a person to a project's conversation, answering the login made for them once.
     *
     * @param context The machine.
     * @param request The call, read.
     * @return {@code transport}, {@code login}, {@code shown} and {@code invited}.
     */
    static Map<String, Object> joinMessages(PoreloContext context, JoinMessagesRequest request) {
        final org.fuin.porelo.core.project.Project project = talking(context, request.project());
        final Map<?, ?> said;
        try {
            said =
                    org.fuin.porelo.app.messaging.Conversations.join(
                            context, project, request.person(), request.resets());
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            if (ex.exists() != null) {
                throw MessagingRefusals.memberExists(request.person(), ex.exists());
            }
            throw MessagingRefusals.refused(ex);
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

    /**
     * Returns the removal outcome or the same transport refusal as joining.
     *
     * @param context The machine.
     * @param request The call, read.
     * @return {@code user}, {@code kept} and {@code why}.
     */
    static Map<String, Object> removeMessageMember(
            PoreloContext context, RemoveMessageMemberRequest request) {
        final org.fuin.porelo.core.project.Project project = talking(context, request.project());
        final org.fuin.porelo.app.messaging.Conversations.Removal removed;
        try {
            removed =
                    org.fuin.porelo.app.messaging.Conversations.remove(
                            context, project, request.person());
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            if (ex.missing() != null) {
                throw MessagingRefusals.noSuchMember(ex.missing());
            }
            throw MessagingRefusals.refused(ex);
        }
        return Map.of("user", removed.user(), "kept", removed.kept(), "why", removed.why());
    }

    /**
     * Lets another machine in, answering its admission and its secrets apart, once.
     *
     * @param context The machine.
     * @param request The call, read.
     * @return {@code admission} and {@code secrets}.
     */
    static Map<String, Object> admitMachine(PoreloContext context, AdmitMachineRequest request) {
        final org.fuin.porelo.core.project.Project project = talking(context, request.project());
        final Map<?, ?> said;
        try {
            said =
                    org.fuin.porelo.app.messaging.MachineTransports.admit(
                            context, project, request.machine());
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            throw MessagingRefusals.refused(ex);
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
     * @param request The call, read.
     * @return {@code removed}.
     */
    static Map<String, Object> dismissMachine(
            PoreloContext context, DismissMachineRequest request) {
        final org.fuin.porelo.core.project.Project project = talking(context, request.project());
        final Map<?, ?> said;
        try {
            said =
                    org.fuin.porelo.app.messaging.MachineTransports.dismiss(
                            context, project, request.machine());
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            throw MessagingRefusals.refused(ex);
        }
        return Map.of("removed", list(said.get("removed")));
    }

    /**
     * Returns the mailbox of the task a call names, refusing a name that is no task's or a task
     * without one.
     *
     * @param context The machine.
     * @param task The task, as the call named it.
     * @return Its mailbox.
     */
    private static org.fuin.porelo.app.mailbox.Mailbox mailboxOf(
            PoreloContext context, String task) {
        if (!org.fuin.porelo.runtime.ContainerName.isTask(task)) {
            // '' and '..' resolved to directories that exist; a name that is no task's is answered
            // as one.
            throw MessagingRefusals.noSuchTask(task);
        }
        final org.fuin.porelo.app.mailbox.Mailbox mailbox =
                new org.fuin.porelo.app.mailbox.Mailbox(context.paths().messaging().mailbox(task));
        if (!mailbox.exists()) {
            throw MessagingRefusals.noSuchTask(task);
        }
        return mailbox;
    }

    /**
     * Returns the project a conversation, a member or a machine is set up for, refusing {@code
     * default} by name before its file is read or any transport runs: it talks to nobody, and the
     * answer names a project repository as the way, as every surface says it.
     */
    private static org.fuin.porelo.core.project.Project talking(
            PoreloContext context, String name) {
        if (org.fuin.porelo.app.model.DefaultProject.is(name)) {
            throw MessagingRefusals.conversationRefused(
                    org.fuin.porelo.app.model.DefaultProject.NO_CONVERSATION, 78);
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

    /** A map of strings from a transport's answer, empty when absent; other values dropped. */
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

    /** A list of strings from a transport's answer, empty when absent. */
    private static java.util.List<String> list(@org.jspecify.annotations.Nullable Object given) {
        return given instanceof java.util.List<?> each
                ? each.stream().map(String::valueOf).toList()
                : java.util.List.of();
    }
}
