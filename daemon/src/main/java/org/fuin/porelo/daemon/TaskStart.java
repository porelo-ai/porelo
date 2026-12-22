package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.PoreloDaemon.startLine;
import static org.fuin.porelo.daemon.TaskRequestMapper.on;
import static org.fuin.porelo.daemon.TaskRequestMapper.request;
import static org.fuin.porelo.daemon.TaskRequestMapper.unnamed;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.LaunchExisting;
import org.fuin.porelo.app.task.LaunchOptions;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.Notice;
import org.fuin.porelo.app.task.StartRefusal;
import org.fuin.porelo.app.task.StartRequest;
import org.fuin.porelo.app.task.StartResult;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.app.taskstate.StateScan.UnrecognizedState;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * One {@code Start} call: what it refuses before anything is made, the launch it makes, and the one
 * reply it answers with. Its fields are what the call was given and what its output is written to;
 * everything the call finds out as it goes is passed from one step to the next, except {@code
 * started} and {@code why}, the two fields a step writes for the reply.
 */
final class TaskStart {

    private final PoreloContext context;
    private final org.fuin.porelo.app.vault.AgentSignInRuns signIns;
    private final ReviewParts reviews;
    private final org.fuin.porelo.app.task.CertificateWaits certificates;
    private final StartRequest request;
    private final VarlinkServer.Replies replies;
    private final org.fuin.porelo.wire.varlink.Caller caller;
    private final Runnable begun;
    private final StartReplies progress;
    private final StartAnswer answer;
    private @Nullable StartRefusal why;

    /** The given file a screened start was refused for, or {@code null}. */
    private @Nullable String givenRefused;

    private final AtomicReference<String> started = new AtomicReference<>("");

    /** The launch under way, which knows the addresses its lines name. */
    private final AtomicReference<@Nullable TaskLaunch> launching = new AtomicReference<>();

    private static List<String> addresses(final @Nullable TaskLaunch launch) {
        return launch == null
                ? List.of()
                : launch.sources().stream()
                        .map(org.fuin.porelo.app.task.SourceChecks.Check::address)
                        .filter(java.util.Objects::nonNull)
                        .toList();
    }

    private TaskStart(
            final PoreloContext context,
            final org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            final ReviewParts reviews,
            final org.fuin.porelo.app.task.CertificateWaits certificates,
            final StartRequest request,
            final VarlinkServer.Replies replies,
            final org.fuin.porelo.wire.varlink.Caller caller,
            final Runnable begun) {
        this.context = context;
        this.signIns = signIns;
        this.reviews = reviews;
        this.certificates = certificates;
        this.request = request;
        // A task that starts another is told nothing of where the sources lie, its lines included.
        this.replies =
                caller instanceof org.fuin.porelo.wire.varlink.Caller.Task
                        ? SourceAddresses.hidden(replies, () -> addresses(launching.get()))
                        : replies;
        this.caller = caller;
        this.begun = begun;
        this.progress = new StartReplies(this.replies, on(request.steps()));
        this.answer =
                replies.streaming()
                        // Streamed as it happens: building an image takes minutes, and an
                        // interface showing nothing for that long is indistinguishable from one
                        // that hung.
                        ? StartAnswer.streamed(line -> progress.stream().send(Map.of("line", line)))
                        : StartAnswer.collected();
    }

    /**
     * Answers one {@code Start} call.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     * @param certificates The daemon's one set of certificate waits.
     * @param request What the call asks.
     * @param replies Where the answer goes.
     * @param caller Who asks: a task's start records it as the started task's parent.
     * @throws IOException If a reply cannot be sent.
     */
    static void answer(
            final PoreloContext context,
            final org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            final ReviewParts reviews,
            final org.fuin.porelo.app.task.CertificateWaits certificates,
            final StartRequest request,
            final VarlinkServer.Replies replies,
            final org.fuin.porelo.wire.varlink.Caller caller)
            throws IOException {
        answer(context, signIns, reviews, certificates, request, replies, caller, () -> {});
    }

    /**
     * Answers one {@code Start} call, telling when a run of its agent begins, so a caller that does
     * not wait for the run's end knows the task works again.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     * @param certificates The daemon's one set of certificate waits.
     * @param request What the call asks.
     * @param replies Where the answer goes.
     * @param caller Who asks: a task's start records it as the started task's parent.
     * @param begun Called on the run's own thread each time a run begins.
     * @throws IOException If a reply cannot be sent.
     */
    static void answer(
            final PoreloContext context,
            final org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            final ReviewParts reviews,
            final org.fuin.porelo.app.task.CertificateWaits certificates,
            final StartRequest request,
            final VarlinkServer.Replies replies,
            final org.fuin.porelo.wire.varlink.Caller caller,
            final Runnable begun)
            throws IOException {
        try {
            new TaskStart(context, signIns, reviews, certificates, request, replies, caller, begun)
                    .run();
        } catch (final BadRequest bad) {
            // A field judged on the way, where the start judged it before it read records.
            throw TypedMethods.invalid(bad);
        }
    }

    private void run() throws IOException {
        if (refusedAsWrongUse()) {
            return;
        }
        // Before an organization's project is taken, a host key probed or the vault asked: a
        // start that cannot enter its task is refused as the launch refuses it.
        final java.util.Optional<StartResult.Refused> noProcesses =
                TaskLaunch.startWithoutProcesses(context, on(request.dryRun()));
        if (noProcesses.isPresent()) {
            nothingMade(noProcesses.orElseThrow(), noProcesses.orElseThrow().exitCode());
            return;
        }
        // Every start of an organization's project reads it anew, before anything else asks for
        // its file.
        final org.fuin.porelo.app.task.TaskStarting starting =
                org.fuin.porelo.app.task.TaskStarting.of(context);
        if (projectRefused(starting)) {
            return;
        }
        final @Nullable String callerKey = request.callerKeyGiven();
        // Chosen once: the name the task runs under and the note about it are one value.
        final org.fuin.porelo.app.task.TaskNames.Chosen unnamed = unnamed(request, context);
        final LaunchRequest asked = request(request, context, unnamed, caller);
        final TaskLaunch launch = launchOf(asked, unnamed, callerKey);
        launching.set(launch);
        // A task that already exists is brought back, not created again - the same call the CLI
        // makes first, so a stopped task answers the same over the socket as at a terminal.
        final LaunchExisting existing = launch.startExisting(answer, false);
        startsHeld(launch);
        // A new task's hold before the host keys, the vault and the credentials are asked.
        if (existing == null && launch.heldBeforeAnything()) {
            startsHeld(launch);
        }
        refuseBroughtBack(existing, launch);
        if (existing == null && refusedBeforeAnythingIsMade(starting, asked, launch)) {
            return;
        }
        credentialRefused(launch.credentialRefusal());
        final int code = existing != null ? runExisting(existing, launch) : launchNew(launch);
        containerNameRefused(launch.containerNameTaken());
        callerKeyRefused(launch.callerKeyUsed());
        noCertifiedKeyRefused(launch.noCertifiedKey());
        notReleasedRefused(launch.notReleased());
        credentialRefused(launch.credentialRefusal());
        startsHeld(launch);
        if (existing == null && code != 0) {
            refuseTyped(launch, code);
        }
        reply(existing, code, launch);
    }

    /** Wrong use, as at the command line, before anything is asked or made. */
    private boolean refusedAsWrongUse() throws IOException {
        // A value read as a lower number, or dropped, would bound the agent to something nobody
        // asked for, and a host or a task looked up for it reached the network and the runtime
        // for a start that was going to be refused.
        final @Nullable String wrongUse = request.wrongUse();
        if (wrongUse == null) {
            return false;
        }
        final StartResult.Refused refused =
                new StartResult.Refused(StartRefusal.WRONG_USE, List.of(wrongUse), true);
        nothingMade(refused, refused.exitCode());
        return true;
    }

    /** The organization's project this start reads anew, or the refusal it answers with. */
    private boolean projectRefused(final org.fuin.porelo.app.task.TaskStarting starting)
            throws IOException {
        try {
            starting.take(request.projectNamed());
            return false;
        } catch (final org.fuin.porelo.app.task.ProjectTaking.Refused ex) {
            // The organization's own code, which names which of its answers it was.
            nothingMade(
                    new StartResult.Refused(
                            StartRefusal.ORGANIZATION_REFUSED,
                            List.of(ex.reason() + ": " + ex.getMessage()),
                            true),
                    ex.code());
            return true;
        }
    }

    /** Says why nothing was created and answers as a start that would have created. */
    private void nothingMade(final StartResult.Refused refused, final int code) throws IOException {
        answer.ended(refused);
        why = refused.reason();
        givenRefused = refused.given();
        System.out.println(startLine(request.named(), "", code));
        answerNothingMade(code, answer.output());
    }

    /**
     * The answer of a start refused before anything was made: refused as a start that would have
     * created, as every refusal before one.
     */
    private void answerNothingMade(final int code, final List<String> output) throws IOException {
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("container", "");
        reply.put("exitCode", code);
        putReason(reply);
        reply.put("action", "CREATE");
        reply.put("output", output);
        answer.close();
        progress.finish(reply);
        replies.last(reply);
    }

    /**
     * Into the domain, not out to a subprocess: the CLI and this call the same object, so neither
     * can grow a behavior the other lacks.
     */
    private TaskLaunch launchOf(
            final LaunchRequest asked,
            final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed,
            final @Nullable String callerKey) {
        // Checked before anything is made, whether the task runs or not.
        final org.fuin.porelo.app.model.StartParts runPlace =
                RunPlaces.taken(
                        context,
                        request,
                        asked.projectFile(),
                        asked.task(),
                        asked.repository(),
                        org.fuin.porelo.app.gate.RunPlaceCheck.Forges.of(context),
                        reviews.checked());
        final LaunchOptions.Builder options =
                LaunchOptions.builder(asked)
                        .waitingForSignIn(signIns, on(request.waitForSignIn()))
                        .keyedBy(callerKey)
                        .certifiedAhead(request.certifiedAheadGiven())
                        .at(runPlace)
                        .readingPullRequests(RunPlaces.pullRequests(context))
                        .startingRuns(reviews::begin)
                        .whenRunBegins(begun)
                        .nameHeld(nameNote(unnamed));
        if (!request.minutesGiven()) {
            // A task brought back from its inbox keeps the limit its own start recorded.
            options.keepingRecordedLimit();
        }
        if (replies.streaming()) {
            // The run's own lines as it writes them, apart from Porelo's.
            options.followRun(line -> progress.stream().send(Map.of("runLine", line)));
        }
        if (on(request.certify()) && replies.streaming()) {
            options.certifyingBy(certificates, certificateAsker());
        }
        return new TaskLaunch(
                context,
                asked,
                new org.fuin.porelo.app.model.StartSteps(progress, answer.writer()),
                options.build());
    }

    private @Nullable String nameNote(
            final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed) {
        if (unnamed != null) {
            return unnamed.note();
        }
        return request.nameNote();
    }

    private org.fuin.porelo.app.task.CertificateWaits.Asker certificateAsker() {
        return new org.fuin.porelo.app.task.CertificateWaits.Asker() {
            @Override
            public void ask(final Map<String, Object> request) {
                progress.stream().send(request);
            }

            @Override
            public boolean open() {
                return replies.open();
            }
        };
    }

    /**
     * A task brought back with other parts, or whose parts break a rule with this start, is the
     * contract's error rather than a line among others.
     */
    private void refuseBroughtBack(
            final @Nullable LaunchExisting existing, final TaskLaunch launch) {
        if (existing != null && request.promptGiven() != null) {
            org.fuin.porelo.app.model.NoAgent.requireAgent(context, existing.container());
        }
        final TaskLaunch.PartsRefused partsRefused = launch.partsRefused();
        if (existing != null && partsRefused != null) {
            final org.fuin.porelo.gate.review.TaskParts.Broken rule = partsRefused.rule();
            if (rule == null) {
                throw new VarlinkException(INTERFACE + ".RightsChanged", Map.of());
            }
            throw new VarlinkException(
                    INTERFACE + ".StartRuleBroken",
                    Map.of("rule", rule.rule(), "detail", rule.detail()));
        }
    }

    /**
     * Options that cannot go together are refused by the launch, first, as at the command line: no
     * host is looked up and no credential checked for a start that was never going to be made.
     *
     * @return Whether the start was answered, because its credentials were not ready.
     */
    private boolean refusedBeforeAnythingIsMade(
            final org.fuin.porelo.app.task.TaskStarting starting,
            final LaunchRequest asked,
            final TaskLaunch launch)
            throws IOException {
        if (asked.landedRefusal() != null
                || asked.goesOnInRefusal() != null
                || asked.allRepositoriesRefusal() != null
                || asked.readOnlyRefusal() != null
                || asked.resultRefusal() != null
                || asked.givenRefusal() != null
                || asked.checkoutRefusal() != null
                || asked.sessionEndRefusal() != null) {
            return false;
        }
        // Refused as itself before anything is launched, the credentials too: a destination
        // nobody declared is a typed answer an interface can show, not a launch line among
        // others. A host never met is a typed refusal, before anything is made. The host the start
        // will fetch from: the upstream it was given, as the launch asks it. Not for a task that
        // reads every repository: each one's gate names a host it never met, and only that
        // repository is left out.
        refuseUnmet(
                starting.refusal(
                        projectFile(request.projectNamed(), context),
                        TaskRequestMapper.orNull(request.repository()),
                        request.upstreamAddress(),
                        request.credentialsGiven(),
                        asked.allRepositories()));
        final java.util.Optional<StartResult.Refused> refused = launch.credentialsReady(answer);
        if (refused.isEmpty()) {
            return false;
        }
        why = refused.orElseThrow().reason();
        givenRefused = refused.orElseThrow().given();
        containerNameRefused(launch.containerNameTaken());
        credentialRefused(launch.credentialRefusal());
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("container", "");
        reply.put("exitCode", launch.credentialCheckCode());
        putReason(reply);
        reply.put("action", "CREATE");
        reply.put("output", answer.lines());
        answer.close();
        progress.finish(reply);
        replies.last(reply);
        return true;
    }

    private void refuseUnmet(
            final org.fuin.porelo.app.task.TaskStarting.@Nullable Refusal refusal) {
        if (refusal instanceof org.fuin.porelo.app.task.TaskStarting.UnknownHost(String unmet)) {
            throw new VarlinkException(
                    INTERFACE + ".UnknownHostKey",
                    Map.of(
                            "host",
                            unmet,
                            "hostKeys",
                            org.fuin.porelo.app.model.HostKeys.offeredBy(context, unmet).stream()
                                    .map(org.fuin.porelo.app.model.HostKeys.Offered::asMap)
                                    .toList(),
                            "detail",
                            "this machine has never met "
                                    + unmet
                                    + "; confirm its key with TrustHostKey"
                                    + " against what its owner publishes, and start again"));
        }
        if (refusal
                instanceof org.fuin.porelo.app.task.TaskStarting.Undeclared(String undeclared)) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchDestination", Map.of("name", undeclared));
        }
    }

    /** A task that exists runs again, or only comes back, and its code is the start's. */
    private int runExisting(final LaunchExisting existing, final TaskLaunch launch) {
        started.set(existing.container());
        // Brought back with a prompt, it runs - continuing its session where the agent can - as a
        // new task with a prompt does. A start that ignored it would report a run nobody
        // performed. An opening text is a new attended task's: one that exists has had its first
        // turn, or is of another mode, and would silently drop it.
        if (existing.code() == 0 && launch.opening() != null) {
            answer.notice(
                    Notice.warning(
                            "porelo: "
                                    + existing.container()
                                    + " exists, and only a new attended task takes a"
                                    + " prompt as its first turn: attach to it, or start"
                                    + " a new task"));
        }
        if (existing.code() != 0) {
            why = existing.reason();
            return existing.code();
        }
        if (launch.opening() != null) {
            why = StartRefusal.WRONG_USE;
            return 64;
        }
        if (request.promptGiven() != null) {
            return ended(launch.runAgentInExisting(existing.container(), null, answer));
        }
        return !"RUNNING".equals(existing.action())
                        && launch.continuesFromInbox(existing.container())
                ? ended(launch.runAgentFromInbox(existing.container(), null, answer))
                : 0;
    }

    private int launchNew(final TaskLaunch launch) {
        return ended(launch.launch(answer, running -> afterLaunch(launch, running)));
    }

    /**
     * The code a start ended with, taking its reason when it was refused or failed; a start that
     * ran leaves a reason already taken as it is.
     */
    private int ended(final StartResult result) {
        final @Nullable StartRefusal reason = reasonOf(result);
        if (reason != null) {
            why = reason;
        }
        if (result instanceof StartResult.Refused refused && refused.given() != null) {
            givenRefused = refused.given();
        }
        return result.exitCode();
    }

    /** The reason a start was refused or failed for, or none when it ran. */
    private static @Nullable StartRefusal reasonOf(final StartResult result) {
        return switch (result) {
            case StartResult.Refused refused -> refused.reason();
            case StartResult.Failed failed -> failed.reason();
            default -> null;
        };
    }

    /**
     * Names why the start ended without a task, or a task not brought back or whose run was
     * refused, as the contract's word, when it did.
     *
     * @param reply The final reply.
     */
    private void putReason(final Map<String, Object> reply) {
        if (why != null) {
            reply.put("reason", word(why));
        }
        if (givenRefused != null) {
            reply.put("givenRefused", givenRefused);
        }
    }

    /**
     * The contract's word for a reason: its name in lower case.
     *
     * @param reason The reason.
     * @return The word.
     */
    static String word(final StartRefusal reason) {
        return reason.name().toLowerCase(java.util.Locale.ROOT);
    }

    private int afterLaunch(final TaskLaunch launch, final TaskLaunch.Running running) {
        started.set(running.container());
        // Attended, its prompt is its session's first turn: kept for that session, and nothing
        // runs now unless the session is asked for at once.
        if (launch.opening() != null) {
            opened(context, running.container(), launch);
        }
        // Asked for, the session starts now, detached, as an attach would start it; only an
        // attended start can ask, and none of its runs is limited.
        final @Nullable Integer opened =
                openedAtOnce(
                        context,
                        request,
                        running.container(),
                        running.project().name(),
                        launch.opening(),
                        answer,
                        org.fuin.porelo.app.task.AttendedSessionStart::start,
                        reason -> why = reason);
        if (opened != null) {
            return opened;
        }
        if (launch.opening() != null) {
            return 0;
        }
        // With a prompt this is an unattended run and has to actually run: a task started over the
        // socket is as unattended as one started at a terminal, and a client that got "started"
        // for a run nobody performed would wait for output that was never going to come. Without
        // one, there is no terminal on the far end of a socket, so the task is up and that is all.
        if (request.promptGiven() == null) {
            return 0;
        }
        final StartResult run =
                launch.runAgent(
                        running.runner(),
                        running.selected(),
                        running.container(),
                        running.environment(),
                        answer);
        final int ran = run.exitCode();
        final @Nullable StartRefusal refused = reasonOf(run);
        if (refused != null) {
            why = refused;
        }
        // A task that reads its project is stopped and kept at its run's end, or removed with rm,
        // as at a terminal.
        final int ended = launch.promptEnded(running.container(), ran, answer);
        return ran == TaskLaunch.NO_AGENT ? ran : ended;
    }

    /** Starts a new attended task's session with nobody attached, as the start's own step. */
    @FunctionalInterface
    interface SessionOpener {

        /**
         * Starts it.
         *
         * @param context The machine.
         * @param container The running task.
         * @param project Its project's name.
         * @param opening Its kept opening, or {@code null}.
         * @param notices Where its lines are said.
         * @return {@code null} once it stands, or why it was not started.
         */
        StartResult.@Nullable Failed open(
                PoreloContext context,
                String container,
                String project,
                @Nullable String opening,
                org.fuin.porelo.app.task.StartNotices notices);
    }

    /**
     * Starts the session a start asked for at once, and says its end once when it was refused.
     *
     * @param context The machine.
     * @param request What the start asks.
     * @param container The running task.
     * @param project Its project's name.
     * @param opening Its kept opening, or {@code null}.
     * @param notices Where its lines and a refusal's end are said.
     * @param opener What starts the session.
     * @param refusedFor Takes the reason of a refusal.
     * @return {@code null} when the start did not ask for it, 0 once it stands, or the refusal's
     *     exit code.
     */
    static @Nullable Integer openedAtOnce(
            final PoreloContext context,
            final StartRequest request,
            final String container,
            final String project,
            final @Nullable String opening,
            final org.fuin.porelo.app.task.StartNotices notices,
            final SessionOpener opener,
            final java.util.function.Consumer<StartRefusal> refusedFor) {
        if (!request.openSessionAsked()) {
            return null;
        }
        final StartResult.@Nullable Failed refused =
                opener.open(context, container, project, opening, notices);
        if (refused == null) {
            return 0;
        }
        notices.ended(refused);
        refusedFor.accept(refused.reason());
        return refused.exitCode();
    }

    /** Typed, so an interface offers a way on in the same dialog; nothing was made. */
    private void refuseTyped(final TaskLaunch launch, final int code) {
        final org.fuin.porelo.gate.GitGate.Waiting earlier = launch.earlierWork();
        if (earlier != null) {
            System.out.println(startLine(request.named(), "", code));
            throw new VarlinkException(
                    INTERFACE + ".EarlierWorkWaits",
                    Map.of(
                            "task",
                            launch.earlierRescued()
                                    ? request.named() + org.fuin.porelo.gate.GitGate.RESCUED
                                    : request.named(),
                            "commit",
                            earlier.commit(),
                            "subject",
                            earlier.subject()));
        }
        final org.fuin.porelo.app.task.TaskLaunch.BranchTaken taken = launch.branchTaken();
        if (taken != null) {
            System.out.println(startLine(request.named(), "", code));
            throw new VarlinkException(
                    INTERFACE + ".BranchTaken",
                    Map.of(
                            "task",
                            taken.task(),
                            "branch",
                            taken.branch(),
                            "detail",
                            taken.detail()));
        }
        if (!org.fuin.porelo.app.task.SourceChecks.ready(launch.sources())) {
            System.out.println(startLine(request.named(), "", code));
            throw new VarlinkException(
                    INTERFACE + ".SourcesRefused",
                    caller instanceof org.fuin.porelo.wire.varlink.Caller.Task
                            ? SourceAddresses.hidden(refusedSources(launch))
                            : refusedSources(launch));
        }
        final TaskLaunch.CheckoutRefused unmade = launch.checkoutRefused();
        if (unmade != null) {
            System.out.println(startLine(request.named(), "", code));
            throw new VarlinkException(
                    INTERFACE + ".CheckoutRefused",
                    Map.of("reason", unmade.reason(), "detail", unmade.detail()));
        }
        final org.fuin.porelo.app.model.UpstreamProbe.Answer unreadable =
                launch.unreadableUpstream();
        if (unreadable != null) {
            System.out.println(startLine(request.named(), "", code));
            throw new VarlinkException(
                    INTERFACE + ".UpstreamUnreadable",
                    Map.of(
                            "cause",
                            unreadable.cause().name(),
                            "detail",
                            unreadable.detail(),
                            "fix",
                            unreadable.fix()));
        }
    }

    private Map<String, Object> refusedSources(final TaskLaunch launch) {
        return Map.of("sources", TaskStartMethods.withHostKeys(context, launch.sources()));
    }

    /**
     * A source a task works on as the contract's {@code Subtree}; the start used the address kept
     * for its checkout, which a checkout Porelo made has from its making.
     */
    private static Map<String, Object> subtree(
            final org.fuin.porelo.app.task.SourceChecks.Check source, final boolean made) {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("directory", source.directory());
        if (source.address() != null) {
            fields.put("address", source.address());
            fields.put("addressFrom", made ? "made" : "kept");
        }
        if (source.branch() != null) {
            fields.put("branch", source.branch());
        }
        fields.put("split", source.split());
        fields.put("squashed", true);
        return fields;
    }

    /**
     * What Start did, or the refusal it answered with - on the final reply, as the contract says.
     */
    private void reply(
            final @Nullable LaunchExisting existing, final int code, final TaskLaunch launch)
            throws IOException {
        // The one trace a start leaves on the machine: what was output went to the caller only.
        final String container = java.util.Objects.requireNonNullElse(started.get(), "");
        System.out.println(startLine(request.named(), container, code, launch.hostRefusal()));
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("container", container);
        reply.put("exitCode", code);
        putReason(reply);
        if (launch.nameNote() != null) {
            reply.put("nameNote", launch.nameNote());
        }
        if (launch.startingBranch() != null) {
            reply.put("baseBranch", launch.startingBranch().branch());
            reply.put("baseSource", launch.startingBranch().source());
        }
        final String baseCommit = launch.baseCommit();
        if (existing == null && baseCommit != null) {
            reply.put("baseCommit", baseCommit);
            final org.fuin.porelo.gate.GitGate.Behind behind = launch.baseBehind();
            if (behind != null && behind.commits() != null) {
                reply.put("baseBehind", behind.commits());
            } else if (behind != null) {
                reply.put("baseBehindWhy", behind.why());
            }
        }
        if (existing == null && code == 0 && !launch.sources().isEmpty()) {
            final boolean made = launch.checkoutMade() != null;
            reply.put(
                    "sources",
                    launch.sources().stream().map(source -> subtree(source, made)).toList());
        }
        final org.fuin.porelo.app.model.MadeCheckouts.Made made = launch.checkoutMade();
        if (made != null) {
            reply.put("checkoutMade", made.asMap());
        }
        reply.put("output", answer.output());
        final String action = existing == null ? "CREATE" : existing.action();
        if (action != null) {
            // A run again is answered only when the agent's run began: a start refused before it
            // (its opening text, no agent installed, its binary refused) left the task as it was.
            final boolean ranAgain = existing == null || launch.runBegun();
            reply.put(
                    "action",
                    !ranAgain && org.fuin.porelo.app.task.TaskLaunch.RERUN.equals(action)
                            ? "RUNNING"
                            : action);
        }
        final org.fuin.porelo.app.task.RunResult result = launch.runResult();
        if (result != null) {
            reply.put("result", result.text());
            reply.put("resultKind", result.kind().name());
            reply.put("resultCut", result.cut());
        }
        if (replies.streaming() && launch.runLinesDropped() > 0) {
            // Of the run, so it goes where the run's lines go and nowhere else.
            progress.stream()
                    .send(
                            Map.of(
                                    "runLine",
                                    "porelo: "
                                            + launch.runLinesDropped()
                                            + " of the run's lines were not sent,"
                                            + " read too slowly; Logs has them all"));
        }
        answer.close();
        progress.finish(reply);
        replies.last(reply);
    }

    /**
     * Refuses a start the account's held starts kept back, as the contract's StartsHeld naming the
     * holds; nothing was made of it.
     */
    static void startsHeld(final TaskLaunch launch) {
        final List<org.fuin.porelo.app.task.StartsHolds.Hold> holds = launch.startsHeld();
        if (holds.isEmpty()) {
            return;
        }
        throw new VarlinkException(
                INTERFACE + ".StartsHeld",
                Map.of(
                        "holds",
                        holds.stream()
                                .map(org.fuin.porelo.app.task.StartsHolds.Hold::asMap)
                                .toList()));
    }

    /** A purpose whose stock holds no key is the contract's error. */
    static void noCertifiedKeyRefused(final TaskLaunch.@Nullable NoCertifiedKey none) {
        if (none == null) {
            return;
        }
        throw new VarlinkException(
                INTERFACE + ".NoCertifiedKey",
                Map.of("project", none.project, "purpose", none.purpose));
    }

    /**
     * A stock whose keys left are released for none of what the start needs is the contract's
     * error.
     */
    static void notReleasedRefused(final TaskLaunch.@Nullable NotReleased refused) {
        if (refused == null) {
            return;
        }
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("project", refused.project);
        fields.put("purpose", refused.purpose);
        if (refused.repository != null) {
            fields.put("repository", refused.repository);
        }
        throw new VarlinkException(INTERFACE + ".NotReleased", fields);
    }

    /** Maps the common start gate to the daemon's typed refusals. */
    static void containerNameRefused(
            org.fuin.porelo.app.taskstate.TaskReservations.@Nullable ContainerNameTaken taken) {
        if (taken == null) return;
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("container", taken.container);
        fields.put("project", taken.project);
        fields.put("task", taken.task);
        if (taken.ownerProject != null) fields.put("ownerProject", taken.ownerProject);
        if (taken.ownerTask != null) fields.put("ownerTask", taken.ownerTask);
        final Path blocking = taken.blocking;
        if (blocking != null) {
            // As shown, so a name never steers the window or a terminal that prints it.
            fields.put("blocking", UnrecognizedState.shown(blocking));
        }
        throw new VarlinkException(INTERFACE + ".ContainerNameTaken", fields);
    }

    /** A key a task of the project has or had is the contract's error, naming that task. */
    static void callerKeyRefused(
            final org.fuin.porelo.app.task.CallerKeyClaims.@Nullable Used used) {
        if (used == null) {
            return;
        }
        throw new VarlinkException(
                INTERFACE + ".CallerKeyUsed",
                Map.of("task", used.task, "startedAt", used.startedAt, "ended", used.ended));
    }

    static void credentialRefused(TaskLaunch.@Nullable CredentialRefusal refused) {
        if (refused == null) {
            return;
        }
        if (refused.locked()) {
            throw new VarlinkException(INTERFACE + ".VaultLocked", Map.of());
        }
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("agent", refused.agent());
        if (refused.running() != null) {
            fields.put("running", refused.running());
        }
        throw new VarlinkException(INTERFACE + ".SignInNeeded", fields);
    }

    /** Keeps an attended start's prompt for its session's first turn. */
    private static void opened(
            final org.fuin.porelo.app.base.PoreloContext context,
            final String container,
            final org.fuin.porelo.app.task.TaskLaunch launch) {
        try {
            new org.fuin.porelo.app.model.TaskSession(context)
                    .open(container, java.util.Objects.requireNonNull(launch.opening()));
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.wire.varlink.VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the session of task "
                                            + org.fuin.porelo.runtime.ContainerName.unprefixed(
                                                    container)
                                            + " cannot be opened",
                                    ex)));
        }
    }
}
