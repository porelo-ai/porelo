package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.conversational;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.NoSuchProject;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.messaging.HeldAnswer;
import org.fuin.porelo.contracts.daemon.messaging.HeldMessage;
import org.fuin.porelo.contracts.daemon.messaging.HeldRequest;
import org.fuin.porelo.contracts.daemon.messaging.JoinMessagesAnswer;
import org.fuin.porelo.contracts.daemon.messaging.JoinMessagesRequest;
import org.fuin.porelo.contracts.daemon.messaging.MemberExists;
import org.fuin.porelo.contracts.daemon.messaging.MessageKeyAnswer;
import org.fuin.porelo.contracts.daemon.messaging.MessageKeyRequest;
import org.fuin.porelo.contracts.daemon.messaging.MessageMember;
import org.fuin.porelo.contracts.daemon.messaging.MessageMembersAnswer;
import org.fuin.porelo.contracts.daemon.messaging.MessageMembersRequest;
import org.fuin.porelo.contracts.daemon.messaging.MessagingRoutes;
import org.fuin.porelo.contracts.daemon.messaging.MessagingServer;
import org.fuin.porelo.contracts.daemon.messaging.ModerateAnswer;
import org.fuin.porelo.contracts.daemon.messaging.ModerateRequest;
import org.fuin.porelo.contracts.daemon.messaging.NoSuchPeer;
import org.fuin.porelo.contracts.daemon.messaging.Operation;
import org.fuin.porelo.contracts.daemon.messaging.PeersAnswer;
import org.fuin.porelo.contracts.daemon.messaging.PeersRequest;
import org.fuin.porelo.contracts.daemon.messaging.ReadHeldAnswer;
import org.fuin.porelo.contracts.daemon.messaging.ReadHeldRequest;
import org.fuin.porelo.contracts.daemon.messaging.ReleaseAnswer;
import org.fuin.porelo.contracts.daemon.messaging.ReleaseRequest;
import org.fuin.porelo.contracts.daemon.messaging.RoomMembersAnswer;
import org.fuin.porelo.contracts.daemon.messaging.RoomMembersPageAnswer;
import org.fuin.porelo.contracts.daemon.messaging.RoomMembersPageRequest;
import org.fuin.porelo.contracts.daemon.messaging.RoomMembersRequest;
import org.fuin.porelo.contracts.daemon.messaging.SayAnswer;
import org.fuin.porelo.contracts.daemon.messaging.SayRequest;
import org.fuin.porelo.contracts.daemon.messaging.TalkAnswer;
import org.fuin.porelo.contracts.daemon.messaging.TalkPeer;
import org.fuin.porelo.contracts.daemon.messaging.TalkRequest;
import org.fuin.porelo.contracts.daemon.messaging.TellAnswer;
import org.fuin.porelo.contracts.daemon.messaging.TellRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.jspecify.annotations.Nullable;

/** The Messaging contract: messages, their conversation and their moderation. */
final class MessagingMethods implements MessagingServer {

    private final PoreloContext context;

    /** One daemon's readings: a page is of the membership its first reply read. */
    private final RoomMemberPages roomMemberPages;

    private MessagingMethods(final PoreloContext context, final RoomMemberPages roomMemberPages) {
        this.context = context;
        this.roomMemberPages = roomMemberPages;
    }

    /**
     * Adds this area's contract.
     *
     * @param contracts Where.
     * @param context The machine.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     */
    static void add(
            final DaemonContracts contracts,
            final PoreloContext context,
            final ReadingSweep sweep) {
        final RoomMemberPages pages = new RoomMemberPages(java.time.Instant::now);
        sweep.add(pages::release);
        final MessagingMethods methods = new MessagingMethods(context, pages);
        contracts.<Operation>add(
                guard ->
                        MessagingRoutes.of(
                                methods,
                                operation ->
                                        switch (operation) {
                                            case HELD, PEERS -> Allowed.OWNER_OR_TASK;
                                            case JOIN_MESSAGES,
                                                    MESSAGE_KEY,
                                                    MESSAGE_MEMBERS,
                                                    MODERATE,
                                                    READ_HELD,
                                                    RELEASE,
                                                    ROOM_MEMBERS,
                                                    ROOM_MEMBERS_PAGE,
                                                    SAY,
                                                    TALK,
                                                    TELL ->
                                                    Allowed.OWNER;
                                        },
                                guard));
    }

    @Override
    public MessageKeyAnswer messageKey(final Call<MessageKeyRequest> call) throws IOException {
        return MessageKeyAnswer.read(PoreloDaemon.messageKey(context)).orThrow();
    }

    @Override
    public RoomMembersAnswer roomMembers(final Call<RoomMembersRequest> call) throws IOException {
        return roomMembers(context, roomMemberPages, call.request());
    }

    // The message verbs are the same objects 'porelo talk' shows, through the same classes, so an
    // interface and a terminal cannot disagree about what a mailbox holds.

    @Override
    public ReleaseAnswer release(final Call<ReleaseRequest> call) throws IOException {
        // Recorded as the account's owner's decision.
        return release(context, call.request(), org.fuin.porelo.app.base.AccountOwner.current());
    }

    /**
     * Joins a person to a project's conversation with an account made for them. Answered once: the
     * login is in this answer and nowhere else, never kept.
     */
    @Override
    public JoinMessagesAnswer joinMessages(final Call<JoinMessagesRequest> call)
            throws IOException {
        return joinMessages(context, call.request());
    }

    /**
     * Reads the project's live room membership: whole when it fits one message, else its first
     * members and what pages the rest.
     */
    static RoomMembersAnswer roomMembers(
            final PoreloContext context,
            final RoomMemberPages pages,
            final RoomMembersRequest request) {
        final String name = request.project();
        final org.fuin.porelo.core.project.Project project;
        try {
            project = org.fuin.porelo.app.model.GateSupport.byName(context, name);
        } catch (RuntimeException ex) {
            throw new NoSuchProject(name);
        }
        try {
            final org.fuin.porelo.app.messaging.RoomMembers members =
                    org.fuin.porelo.app.messaging.RoomMembers.read(
                            context, project, chat(project, request.conversation()));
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

    @Override
    public RoomMembersPageAnswer roomMembersPage(final Call<RoomMembersPageRequest> call)
            throws IOException {
        final RoomMembersPageRequest request = call.request();
        return roomMemberPages.page(request.project(), request.reading(), request.from());
    }

    @Override
    public PeersAnswer peers(final Call<PeersRequest> call) throws IOException {
        final PeersRequest request = call.request();

        final org.fuin.porelo.app.mailbox.Mailbox mailbox = mailboxOf(context, request.task());
        // A project nobody can name is refused as every project method refuses it.
        final java.nio.file.Path named = projectFile(request.project(), context);
        // With the project's other tasks, as the pass delivers to them: the contract
        // says whom this task may address, and listing only the file's peers hid the
        // tasks it reaches by name.
        final org.fuin.porelo.app.messaging.MessageRelease.ProjectPeers owned =
                org.fuin.porelo.app.messaging.MessageRelease.projectPeersOf(context, request.task())
                        .orElseThrow(() -> new NoSuchTask(request.task()));
        // The decisions are read from the project the peers are, never from the one the call
        // names: another project's would show a peer held here as free.
        if (!owned.project().equals(request.project())) {
            throw new InvalidParameter("project");
        }
        // The file the peers were read from decides about them; one that could not be read there
        // is read here, so its failure is answered as every project method answers it.
        final org.fuin.porelo.core.project.@org.jspecify.annotations.Nullable Project read =
                owned.file();
        final org.fuin.porelo.core.project.Project project =
                read != null ? read : context.projectReader().read(named);
        final org.fuin.porelo.app.messaging.Moderation moderation =
                org.fuin.porelo.app.messaging.Moderation.of(
                        context,
                        project,
                        org.fuin.porelo.app.messaging.TaskChats.of(
                                context, owned.project(), request.task()));
        final List<TalkPeer> peers = new ArrayList<>();
        final org.fuin.porelo.core.project.Mail mail = owned.mail();
        // Counted the way the budget counts, so what a client shows is what the next
        // pass enforces.
        final org.fuin.porelo.app.messaging.MessageBudget budget =
                new org.fuin.porelo.app.messaging.MessageBudget(
                        new org.fuin.porelo.app.messaging.MessageRecord(mailbox), mail);
        for (final org.fuin.porelo.core.project.Mail.Peer peer : mail.peers()) {
            final org.fuin.porelo.app.messaging.Moderation.Peer state =
                    moderation.peer(peer.name());
            peers.add(
                    new TalkPeer(
                            peer.name(),
                            peer.address(),
                            peer.trust(),
                            peer.perDay(),
                            budget.sentToday(peer.name()),
                            budget.receivedToday(peer.name()),
                            state.mode(),
                            state.held()));
        }
        return new PeersAnswer(peers);
    }

    @Override
    public void talk(final Call<TalkRequest> call, final Answers<? super TalkAnswer> answers)
            throws IOException {
        // Every mailbox on the machine, from the records themselves: what happened to a
        // message is written down as it happens, so following the record is following
        // the conversation without a second copy of it that could disagree.
        final Map<String, Integer> seen = new java.util.HashMap<>();
        boolean first = true;
        try {
            while (answers.open()) {
                for (final org.fuin.porelo.app.mailbox.Mailbox mailbox :
                        new org.fuin.porelo.app.mailbox.Mailboxes(context.paths()).all()) {
                    final String task = mailbox.root().getFileName().toString();
                    final List<Map<String, Object>> lines =
                            new org.fuin.porelo.app.messaging.MessageRecord(mailbox).entries();
                    if (first) {
                        // Live only, as the contract says: what was there before a
                        // client listened is not news.
                        seen.put(task, lines.size());
                        continue;
                    }
                    for (int i = seen.getOrDefault(task, 0); i < lines.size(); i++) {
                        answers.more(talkEvent(task, lines.get(i)));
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

    @Override
    public SayAnswer say(final Call<SayRequest> call) throws IOException {
        final SayRequest request = call.request();

        // A name that is no task's, or a task without a mailbox, is answered as one.
        mailboxOf(context, request.task());
        final String said =
                switch (org.fuin.porelo.app.messaging.Talking.of(context)
                        .say(
                                request.task(),
                                request.peer(),
                                request.kind(),
                                given(request.context()),
                                request.text())) {
                    case org.fuin.porelo.app.messaging.Talking.Gone gone ->
                            throw new NoSuchTask(gone.container());
                    case org.fuin.porelo.app.messaging.Talking.NoSuchPeer refused ->
                            throw new NoSuchPeer(refused.peer(), refused.detail());
                    case org.fuin.porelo.app.messaging.Talking.Written written -> written.message();
                };
        // Written, not sent: the next pass puts it through the filter like any other
        // message, and saying "sent" here would promise something this step does not
        // do.
        return new SayAnswer(said, "WRITTEN");
    }

    @Override
    public TellAnswer tell(final Call<TellRequest> call) throws IOException {
        final TellRequest request = call.request();

        mailboxOf(context, request.task());
        final String said = request.text().strip();
        if (said.isEmpty()) {
            throw new Failed("nothing to tell");
        }
        // A person's word to this one task: its agent at rest is told it is there.
        if (!(org.fuin.porelo.app.messaging.Talking.of(context).tell(request.task(), said)
                instanceof org.fuin.porelo.app.messaging.Talking.Delivered told)) {
            throw new NoSuchTask(request.task());
        }
        return new TellAnswer(told.message());
    }

    @Override
    public ReadHeldAnswer readHeld(final Call<ReadHeldRequest> call) throws IOException {
        final ReadHeldRequest request = call.request();

        final org.fuin.porelo.app.messaging.MessageRead.Held held =
                new org.fuin.porelo.app.messaging.MessageRead()
                        .read(mailboxOf(context, request.task()), request.id());
        return new ReadHeldAnswer(
                held.outcome().name(),
                held.standing(),
                held.message(),
                held.id(),
                held.role(),
                held.peer(),
                held.kind(),
                held.at(),
                held.text(),
                held.reason(),
                held.cause(),
                held.explanations(),
                held.direction(),
                held.mark());
    }

    @Override
    public HeldAnswer held(final Call<HeldRequest> call) throws IOException {
        final HeldRequest request = call.request();

        // One task's mailbox when one is named - an unknown name is NoSuchTask, as
        // everywhere - or every mailbox on the machine.
        final String task = given(request.task());
        final List<org.fuin.porelo.app.mailbox.Mailbox> mailboxes =
                task == null
                        ? new org.fuin.porelo.app.mailbox.Mailboxes(context.paths()).all()
                        : List.of(mailboxOf(context, task));
        final List<HeldMessage> messages = new ArrayList<>();
        for (final org.fuin.porelo.app.mailbox.Mailbox mailbox : mailboxes) {
            for (final org.fuin.porelo.app.messaging.MessageRead.Held held :
                    new org.fuin.porelo.app.messaging.MessageRead().list(mailbox)) {
                final TaskProtection sender = held.sender();
                messages.add(
                        new HeldMessage(
                                mailbox.root().getFileName().toString(),
                                held.standing(),
                                held.message(),
                                held.id(),
                                held.role(),
                                held.peer(),
                                held.kind(),
                                held.at(),
                                held.reason(),
                                held.cause(),
                                held.explanations(),
                                held.direction(),
                                held.mark(),
                                sender == null ? null : sender.runtime(),
                                sender == null ? null : sender.lacks(),
                                sender == null ? null : sender.weaker()));
            }
        }
        return new HeldAnswer(messages);
    }

    private static ReleaseAnswer release(
            final PoreloContext context, final ReleaseRequest request, final Caller caller)
            throws IOException {

        final org.fuin.porelo.app.messaging.MessageRelease.Result result =
                new org.fuin.porelo.app.messaging.MessageRelease()
                        .because(given(request.reason()))
                        .enrolledIn(
                                org.fuin.porelo.app.messaging.MessageRelease.enrolled(
                                        context, request.task()))
                        .reading(
                                org.fuin.porelo.app.messaging.ReadingTasks.readsAnothersWork(
                                        context, request.task()))
                        .decide(
                                mailboxOf(context, request.task()),
                                request.id(),
                                Boolean.TRUE.equals(request.refuse()),
                                org.fuin.porelo.app.messaging.MessageRelease.peersOf(
                                        context, request.task()),
                                caller);
        final org.fuin.porelo.app.messaging.MessageRelease.NotDeliverable code = result.code();
        return new ReleaseAnswer(
                result.outcome().name(),
                result.message(),
                result.id(),
                result.detail(),
                // Absent otherwise: a client that does not read it sees no change.
                code == null ? null : code.name());
    }

    @Override
    public MessageMembersAnswer messageMembers(final Call<MessageMembersRequest> call)
            throws IOException {
        final MessageMembersRequest request = call.request();

        final org.fuin.porelo.core.project.Project project =
                conversational(context, request.project());
        return new MessageMembersAnswer(
                org.fuin.porelo.app.messaging.Conversations.members(
                                context, project, chat(project, request.conversation()))
                        .entrySet()
                        .stream()
                        .map(member -> new MessageMember(member.getKey(), member.getValue()))
                        .toList());
    }

    @Override
    public ModerateAnswer moderate(final Call<ModerateRequest> call) throws IOException {
        final ModerateRequest request = call.request();

        final String task = request.task();
        if (task != null && !org.fuin.porelo.core.project.ContainerName.isTask(task)) {
            throw new NoSuchTask(task);
        }
        final org.fuin.porelo.core.project.Project project =
                context.projectReader().read(projectFile(request.project(), context));
        final org.fuin.porelo.app.messaging.Moderation.Change change =
                org.fuin.porelo.app.messaging.Moderation.of(
                                context,
                                project,
                                request.task() == null
                                        ? null
                                        : org.fuin.porelo.app.messaging.TaskChats.of(
                                                context, project.name(), request.task()))
                        .set(request.name(), request.held(), given(request.mode()), project);
        if (change.peer() == null) {
            throw new Failed(change.refused());
        }
        return new ModerateAnswer(request.name(), change.peer().mode(), change.peer().held());
    }

    /**
     * Joins a person to a project's conversation, answering the login made for them once.
     *
     * @param context The machine.
     * @param request The call, read.
     * @return {@code transport}, {@code login} and {@code shown}.
     */
    static JoinMessagesAnswer joinMessages(
            final PoreloContext context, final JoinMessagesRequest request) {
        final org.fuin.porelo.core.project.Project project = talking(context, request.project());
        final Map<?, ?> said;
        try {
            said =
                    org.fuin.porelo.app.messaging.Conversations.join(
                            context,
                            project,
                            chat(project, request.conversation()),
                            request.person());
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            if (ex.exists() != null) {
                throw new MemberExists(request.person(), ex.exists());
            }
            throw MessagingRefusals.refused(ex);
        }
        return new JoinMessagesAnswer(
                org.fuin.porelo.app.messaging.TaskChats.schemes(context, project).getFirst(),
                login(said),
                said.get("shown") instanceof String shown ? shown : "");
    }

    /**
     * Builds the login a client needs from the transport's answer to a join: its {@code user} and
     * {@code room}, the {@code homeserver} its {@code where} names, and that server's {@code port}
     * when it is on this machine's loopback, which a client elsewhere forwards.
     */
    static Map<String, String> login(final Map<?, ?> said) {
        // The join refused an answer without them before anything was recorded.
        return java.util.Objects.requireNonNull(
                org.fuin.porelo.app.messaging.TaskConversations.joinLogin(said),
                "a join's answer is checked when it is made");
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
        if (!org.fuin.porelo.core.project.ContainerName.isTask(task)) {
            // '' and '..' resolved to directories that exist; a name that is no task's is answered
            // as one.
            throw new NoSuchTask(task);
        }
        final org.fuin.porelo.app.mailbox.Mailbox mailbox =
                new org.fuin.porelo.app.mailbox.Mailbox(context.paths().messaging().mailbox(task));
        if (!mailbox.exists()) {
            throw new NoSuchTask(task);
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
        return conversational(context, name);
    }

    /** The conversation a call names, refusing a call that names none. */
    private static org.fuin.porelo.app.messaging.Chat chat(
            final org.fuin.porelo.core.project.Project project, final String name) {
        try {
            return org.fuin.porelo.app.messaging.Conversations.named(project, name);
        } catch (org.fuin.porelo.app.messaging.Conversations.Refused ex) {
            throw MessagingRefusals.refused(ex);
        }
    }

    /**
     * Returns one record line as the Talk event a client is sent.
     *
     * @param task The mailbox's task.
     * @param line The line, as the record holds it.
     * @return The event; its {@code mark} is the pass's own verdict, never the message's word.
     */
    static TalkAnswer talkEvent(final String task, final Map<String, Object> line) {
        final TaskProtection sender = org.fuin.porelo.app.messaging.MessageSenders.said(line);
        return new TalkAnswer(
                task,
                said(line, "at"),
                said(line, "event"),
                said(line, "message"),
                said(line, "id"),
                said(line, "peer"),
                said(line, "detail"),
                line.get("mark") instanceof String mark ? mark : "",
                sender == null ? null : sender.runtime(),
                sender == null ? null : sender.lacks(),
                sender == null ? null : sender.weaker());
    }

    private static String said(final Map<String, Object> line, final String key) {
        return String.valueOf(line.getOrDefault(key, ""));
    }

    /** An optional text, {@code null} when it was not sent or is empty. */
    private static @Nullable String given(final @Nullable String text) {
        return text == null || text.isEmpty() ? null : text;
    }
}
