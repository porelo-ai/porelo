package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.PoreloDaemon.startLine;
import static org.fuin.porelo.daemon.TaskRequestMapper.request;
import static org.fuin.porelo.daemon.TaskRequestMapper.unnamed;
import static org.fuin.porelo.daemon.VarlinkParameters.address;
import static org.fuin.porelo.daemon.VarlinkParameters.credentials;
import static org.fuin.porelo.daemon.VarlinkParameters.empty;
import static org.fuin.porelo.daemon.VarlinkParameters.flag;
import static org.fuin.porelo.daemon.VarlinkParameters.text;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.LaunchExisting;
import org.fuin.porelo.app.task.LaunchOptions;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.Notice;
import org.fuin.porelo.app.task.StartRefusal;
import org.fuin.porelo.app.task.StartResult;
import org.fuin.porelo.app.task.TaskLaunch;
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
    private final Map<String, Object> parameters;
    private final VarlinkServer.Replies replies;
    private final org.fuin.porelo.wire.varlink.Caller caller;
    private final Runnable begun;
    private final StartReplies progress;
    private final StartAnswer answer;
    private @Nullable StartRefusal why;

    /** The given file a screened start was refused for, or {@code null}. */
    private @Nullable String givenRefused;

    private final AtomicReference<String> started = new AtomicReference<>("");

    private TaskStart(
            final PoreloContext context,
            final org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            final ReviewParts reviews,
            final org.fuin.porelo.app.task.CertificateWaits certificates,
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies,
            final org.fuin.porelo.wire.varlink.Caller caller,
            final Runnable begun) {
        this.context = context;
        this.signIns = signIns;
        this.reviews = reviews;
        this.certificates = certificates;
        this.parameters = parameters;
        this.replies = replies;
        this.caller = caller;
        this.begun = begun;
        this.progress = new StartReplies(replies, flag(parameters, "steps"));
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
     * @param parameters The call's parameters.
     * @param replies Where the answer goes.
     * @param caller Who asks: a task's start records it as the started task's parent.
     * @throws IOException If a reply cannot be sent.
     */
    static void answer(
            final PoreloContext context,
            final org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            final ReviewParts reviews,
            final org.fuin.porelo.app.task.CertificateWaits certificates,
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies,
            final org.fuin.porelo.wire.varlink.Caller caller)
            throws IOException {
        answer(context, signIns, reviews, certificates, parameters, replies, caller, () -> {});
    }

    /**
     * Answers one {@code Start} call, telling when a run of its agent begins, so a caller that does
     * not wait for the run's end knows the task works again.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     * @param certificates The daemon's one set of certificate waits.
     * @param parameters The call's parameters.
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
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies,
            final org.fuin.porelo.wire.varlink.Caller caller,
            final Runnable begun)
            throws IOException {
        new TaskStart(context, signIns, reviews, certificates, parameters, replies, caller, begun)
                .run();
    }

    private void run() throws IOException {
        if (refusedAsWrongUse()) {
            return;
        }
        // Every start of an organization's project reads it anew, before anything else asks for
        // its file.
        final org.fuin.porelo.app.task.TaskStarting starting =
                org.fuin.porelo.app.task.TaskStarting.of(context);
        if (projectRefused(starting)) {
            return;
        }
        final @Nullable String callerKey = callerKey(parameters);
        // Chosen once: the name the task runs under and the note about it are one value.
        final org.fuin.porelo.app.model.TaskNames.Chosen unnamed = unnamed(parameters, context);
        final LaunchRequest asked = request(parameters, context, unnamed, caller);
        final TaskLaunch launch = launchOf(asked, unnamed, callerKey);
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
        String wrongUse =
                org.fuin.porelo.core.project.ShortName.refusal(
                                VarlinkParameters.shortName(parameters))
                        .map(reason -> "short: " + reason)
                        .orElse(null);
        if (wrongUse == null) wrongUse = TaskRequestMapper.noAgentRefused(parameters);
        if (wrongUse == null) wrongUse = TaskRequestMapper.subagentsRefused(parameters);
        if (wrongUse == null) wrongUse = TaskRequestMapper.minutesRefused(parameters);
        if (wrongUse == null) wrongUse = certifiedAheadRefused(parameters);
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
            starting.take(text(parameters, "project"));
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
        System.out.println(startLine(text(parameters, "task"), "", code));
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
            final org.fuin.porelo.app.model.TaskNames.@Nullable Chosen unnamed,
            final @Nullable String callerKey) {
        // Checked before anything is made, whether the task runs or not.
        final org.fuin.porelo.app.model.StartParts runPlace =
                RunPlaces.taken(
                        context,
                        parameters,
                        asked.projectFile(),
                        asked.task(),
                        asked.repository(),
                        org.fuin.porelo.app.gate.RunPlaceCheck.Forges.of(context),
                        reviews.checked());
        final LaunchOptions.Builder options =
                LaunchOptions.builder(asked)
                        .waitingForSignIn(signIns, flag(parameters, "waitForSignIn"))
                        .keyedBy(callerKey)
                        .certifiedAhead(certifiedAhead(parameters))
                        .at(runPlace)
                        .startingRuns(reviews::begin)
                        .whenRunBegins(begun)
                        .nameHeld(nameNote(unnamed));
        if (parameters.get("minutes") == null) {
            // A task brought back from its inbox keeps the limit its own start recorded.
            options.keepingRecordedLimit();
        }
        if (replies.streaming()) {
            // The run's own lines as it writes them, apart from Porelo's.
            options.followRun(line -> progress.stream().send(Map.of("runLine", line)));
        }
        if (flag(parameters, "certify") && replies.streaming()) {
            options.certifyingBy(certificates, certificateAsker());
        }
        return new TaskLaunch(
                context,
                asked,
                new org.fuin.porelo.app.model.StartSteps(progress, answer.writer()),
                options.build());
    }

    private @Nullable String nameNote(
            final org.fuin.porelo.app.model.TaskNames.@Nullable Chosen unnamed) {
        if (unnamed != null) {
            return unnamed.note();
        }
        return parameters.get(TaskRequestMapper.NAME_NOTE)
                        instanceof TaskRequestMapper.Own(String said)
                ? said
                : null;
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
        if (existing != null && empty(parameters, "prompt") != null) {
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
        if (asked.allRepositoriesRefusal() != null
                || asked.readOnlyRefusal() != null
                || asked.resultRefusal() != null
                || asked.givenRefusal() != null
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
                        projectFile(parameters, context),
                        empty(parameters, "repository"),
                        address(parameters, "upstream"),
                        credentials(parameters),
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
        if (empty(parameters, "prompt") != null) {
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
        // runs now.
        if (launch.opening() != null) {
            opened(context, running.container(), launch);
            return 0;
        }
        // With a prompt this is an unattended run and has to actually run: a task started over the
        // socket is as unattended as one started at a terminal, and a client that got "started"
        // for a run nobody performed would wait for output that was never going to come. Without
        // one, there is no terminal on the far end of a socket, so the task is up and that is all.
        if (empty(parameters, "prompt") == null) {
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

    /** Typed, so an interface offers a way on in the same dialog; nothing was made. */
    private void refuseTyped(final TaskLaunch launch, final int code) {
        final org.fuin.porelo.gate.GitGate.Waiting earlier = launch.earlierWork();
        if (earlier != null) {
            System.out.println(startLine(text(parameters, "task"), "", code));
            throw new VarlinkException(
                    INTERFACE + ".EarlierWorkWaits",
                    Map.of(
                            "task",
                            text(parameters, "task"),
                            "commit",
                            earlier.commit(),
                            "subject",
                            earlier.subject()));
        }
        final org.fuin.porelo.app.task.TaskLaunch.BranchTaken taken = launch.branchTaken();
        if (taken != null) {
            System.out.println(startLine(text(parameters, "task"), "", code));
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
        final org.fuin.porelo.app.model.UpstreamProbe.Answer unreadable =
                launch.unreadableUpstream();
        if (unreadable != null) {
            System.out.println(startLine(text(parameters, "task"), "", code));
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

    /**
     * What Start did, or the refusal it answered with - on the final reply, as the contract says.
     */
    private void reply(
            final @Nullable LaunchExisting existing, final int code, final TaskLaunch launch)
            throws IOException {
        // The one trace a start leaves on the machine: what was output went to the caller only.
        final String container = java.util.Objects.requireNonNullElse(started.get(), "");
        System.out.println(
                startLine(text(parameters, "task"), container, code, launch.hostRefusal()));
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
     * The key a start's caller gives it, taken as given: none when not given, refused when no
     * listing could give it back as it was given.
     */
    static @Nullable String callerKey(final Map<String, Object> parameters) {
        final Object given = parameters.get("callerKey");
        if (given == null) {
            return null;
        }
        if (given instanceof String key && TaskLaunch.callerKeyRefusal(key) == null) {
            return key;
        }
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "callerKey"));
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

    /**
     * The purpose a start draws its key for from the project's stock, or none: taken as given, and
     * refused when it is no text.
     */
    static @Nullable String certifiedAhead(final Map<String, Object> parameters) {
        final Object given = parameters.get("certifiedAhead");
        if (given == null) {
            return null;
        }
        if (given instanceof String purpose) {
            return purpose;
        }
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "certifiedAhead"));
    }

    /** Why a start that draws its key from a stock is refused as wrong use, or {@code null}. */
    static @Nullable String certifiedAheadRefused(final Map<String, Object> parameters) {
        final @Nullable String purpose = certifiedAhead(parameters);
        if (purpose == null || purpose.isEmpty()) {
            return null;
        }
        final @Nullable String callerKey = callerKey(parameters);
        final String refusal =
                TaskLaunch.certifiedAheadRefusal(
                        purpose, callerKey, !text(parameters, "task").isEmpty());
        return refusal == null ? null : "certifiedAhead: " + refusal;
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

    /** Maps the common start gate to the daemon's typed refusals. */
    static void containerNameRefused(
            org.fuin.porelo.app.base.TaskReservations.@Nullable ContainerNameTaken taken) {
        if (taken == null) return;
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("container", taken.container);
        fields.put("project", taken.project);
        fields.put("task", taken.task);
        if (taken.ownerProject != null) fields.put("ownerProject", taken.ownerProject);
        if (taken.ownerTask != null) fields.put("ownerTask", taken.ownerTask);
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
