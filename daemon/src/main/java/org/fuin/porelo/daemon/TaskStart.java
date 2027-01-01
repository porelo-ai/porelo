package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.startLine;
import static org.fuin.porelo.daemon.TaskRequestMapper.on;
import static org.fuin.porelo.daemon.TaskRequestMapper.projectFile;
import static org.fuin.porelo.daemon.TaskRequestMapper.request;
import static org.fuin.porelo.daemon.TaskRequestMapper.unnamed;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.task.KeyStock;
import org.fuin.porelo.app.task.LaunchExisting;
import org.fuin.porelo.app.task.LaunchOptions;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.Notice;
import org.fuin.porelo.app.task.OnlineChoice;
import org.fuin.porelo.app.task.StartAsked;
import org.fuin.porelo.app.task.StartNeeds;
import org.fuin.porelo.app.task.StartRefusal;
import org.fuin.porelo.app.task.StartResult;
import org.fuin.porelo.app.task.StartTold;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused;
import org.fuin.porelo.app.taskstate.StateScan.UnrecognizedState;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.NoSuchDestination;
import org.fuin.porelo.contracts.daemon.common.Subtree;
import org.fuin.porelo.contracts.daemon.common.UnknownHostKey;
import org.fuin.porelo.contracts.daemon.common.UpstreamUnreadable;
import org.fuin.porelo.contracts.daemon.common.VaultLocked;
import org.fuin.porelo.contracts.daemon.taskcontrol.BranchTaken;
import org.fuin.porelo.contracts.daemon.taskcontrol.CallerKeyUsed;
import org.fuin.porelo.contracts.daemon.taskcontrol.CertificateAsk;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutRefused;
import org.fuin.porelo.contracts.daemon.taskcontrol.ContainerNameTaken;
import org.fuin.porelo.contracts.daemon.taskcontrol.EarlierWorkWaits;
import org.fuin.porelo.contracts.daemon.taskcontrol.NoCertifiedKey;
import org.fuin.porelo.contracts.daemon.taskcontrol.NotReleased;
import org.fuin.porelo.contracts.daemon.taskcontrol.RightsChanged;
import org.fuin.porelo.contracts.daemon.taskcontrol.SignInNeeded;
import org.fuin.porelo.contracts.daemon.taskcontrol.SourcesRefused;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRuleBroken;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartsHeld;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.ProjectException;
import org.jspecify.annotations.Nullable;

/**
 * One {@code Start} call: what it refuses before anything is made, the launch it makes, and the one
 * reply it answers with. Its fields are what the call was given and what its output is written to;
 * everything the call finds out as it goes is passed from one step to the next, except {@code
 * started} and {@code why}, the two fields a step writes for the reply.
 */
final class TaskStart {

    /** The machine; an online start's reads 'default' as that one task runs it. */
    private PoreloContext context;

    private final org.fuin.porelo.app.vault.AgentSignInRuns signIns;
    private final ReviewParts reviews;
    private final org.fuin.porelo.app.task.CertificateWaits certificates;
    private StartRequest request;
    private final StartTold told;
    private StartAsked start;
    private final Answers<? super StartAnswer> replies;
    private final org.fuin.porelo.contracts.http.Caller caller;
    private final Runnable begun;
    private final StartReplies progress;
    private final StartOutput answer;
    private @Nullable StartRefusal why;

    /** This start in the account's list; {@code null} for a dry run and before it is accepted. */
    private org.fuin.porelo.app.task.@Nullable StartUnderWay listed;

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

    /** Answers that name no address of a source, one a line carries in its words among them. */
    private static Answers<StartAnswer> withoutAddresses(
            final Answers<? super StartAnswer> answers, final Supplier<List<String>> known) {
        return new Answers<>() {
            @Override
            public boolean streaming() {
                return answers.streaming();
            }

            @Override
            public void more(final StartAnswer answer) throws IOException {
                answers.more(SourceAddresses.hidden(answer, known.get()));
            }

            @Override
            public void last(final StartAnswer answer) throws IOException {
                answers.last(SourceAddresses.hidden(answer, known.get()));
            }

            @Override
            public boolean open() {
                return answers.open();
            }
        };
    }

    private TaskStart(
            final PoreloContext context,
            final org.fuin.porelo.app.vault.AgentSignInRuns signIns,
            final ReviewParts reviews,
            final org.fuin.porelo.app.task.CertificateWaits certificates,
            final StartRequest request,
            final StartTold told,
            final Answers<? super StartAnswer> replies,
            final org.fuin.porelo.contracts.http.Caller caller,
            final Runnable begun) {
        this.context = context;
        this.signIns = signIns;
        this.reviews = reviews;
        this.certificates = certificates;
        this.request = request;
        this.told = told;
        this.start = StartAsked.of(request);
        // A task that starts another is told nothing of where the sources lie, its lines included.
        this.replies =
                caller instanceof org.fuin.porelo.contracts.http.Caller.Task
                        ? withoutAddresses(replies, () -> addresses(launching.get()))
                        : replies;
        this.caller = caller;
        this.begun = begun;
        this.progress = new StartReplies(this.replies, on(request.steps()));
        this.answer =
                replies.streaming()
                        // Streamed as it happens: building an image takes minutes, and an
                        // interface showing nothing for that long is indistinguishable from one
                        // that hung.
                        ? StartOutput.streamed(
                                line -> progress.send(StartAnswer.builder().line(line).build()))
                        : StartOutput.collected();
    }

    /**
     * Answers one {@code Start} call.
     *
     * @param context The machine.
     * @param signIns The daemon's one sign-in registry.
     * @param reviews The daemon's one set of the review's parts.
     * @param certificates The daemon's one set of certificate waits.
     * @param request What the call asks.
     * @param told What the admission of a task's start settled beside the request.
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
            final StartTold told,
            final Answers<? super StartAnswer> replies,
            final org.fuin.porelo.contracts.http.Caller caller)
            throws IOException {
        answer(
                context,
                signIns,
                reviews,
                certificates,
                request,
                StartTold.NOTHING,
                replies,
                caller,
                () -> {});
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
     * @param told What the admission of a task's start settled beside the request.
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
            final StartTold told,
            final Answers<? super StartAnswer> replies,
            final org.fuin.porelo.contracts.http.Caller caller,
            final Runnable begun)
            throws IOException {
        try (UncutAnswers<StartAnswer> uncut =
                new UncutAnswers<>(replies, context.limits().services(UncutAnswers.UNREAD))) {
            new TaskStart(
                            context,
                            signIns,
                            reviews,
                            certificates,
                            request,
                            told,
                            uncut,
                            caller,
                            begun)
                    .run();
        } catch (final BadRequest bad) {
            // A field judged on the way, where the start judged it before it read records.
            throw new InvalidParameter(bad.field());
        }
    }

    private void run() throws IOException {
        final LaunchRequest.HostDirectoryAsked directory = start.hostDirectoryGiven();
        if (directory != null) {
            try {
                directory.refuseUnaccepted();
            } catch (final HostDirectoryRefused ex) {
                throw typed(ex);
            }
        }
        if (refusedAsWrongUse()) {
            return;
        }
        try (org.fuin.porelo.app.task.StartUnderWay accepted =
                        on(request.dryRun())
                                ? null
                                : org.fuin.porelo.app.task.StartsUnderWay.of(context)
                                        .begin(
                                                described(),
                                                start.asks().newCheckout() == null
                                                        ? StartStep.Step.SOURCE
                                                        : StartStep.Step.CHECKOUT);
                org.fuin.porelo.app.model.StartSteps.Whole whole =
                        org.fuin.porelo.app.model.StartSteps.Whole.begin().listedAt(accepted)) {
            listed = accepted;
            if (accepted == null) {
                run(whole);
            } else {
                runListed(accepted, whole);
            }
        }
    }

    /** Runs a start that is listed, which keeps what it was refused with and can be stopped. */
    private void runListed(
            final org.fuin.porelo.app.task.StartUnderWay accepted,
            final org.fuin.porelo.app.model.StartSteps.Whole whole)
            throws IOException {
        try {
            run(whole);
        } catch (final IOException | RuntimeException ex) {
            if (accepted.settle()) {
                // Called off before anything of the task was made: the launch answers its own.
                final StartResult.Refused stopped = stoppedByItsId();
                nothingMade(stopped, stopped.exitCode());
                return;
            }
            if (ex instanceof org.fuin.porelo.contracts.http.ContractException named) {
                accepted.refused(
                        named.error(),
                        named.parameters(),
                        java.util.Objects.requireNonNullElse(named.getMessage(), named.error()));
            } else {
                accepted.broke(ex);
            }
            overBeforeItsAnswer();
            throw ex;
        }
    }

    private StartResult.Refused stoppedByItsId() {
        return new StartResult.Refused(
                StartRefusal.START_STOPPED,
                List.of(shown() + " was stopped while it was being started"),
                false);
    }

    /** What a person is shown for this start's task, as far as it is known. */
    private String shown() {
        return java.util.stream.Stream.of(
                        start.asks().named(),
                        start.asks().repositoryNamed(),
                        start.asks().projectNamed())
                .filter(name -> !name.isEmpty())
                .findFirst()
                .orElse("the task");
    }

    /** What is started, as the call asks it; its task may not be named yet. */
    private org.fuin.porelo.app.task.StartEntry.Described described() {
        final org.fuin.porelo.wire.TaskMode mode = start.mode();
        return new org.fuin.porelo.app.task.StartEntry.Described(
                start.asks().projectNamed(),
                start.asks().named(),
                java.util.Objects.requireNonNullElse(start.readableNameGiven(), ""),
                java.util.Objects.requireNonNullElse(request.agent(), ""),
                (mode != null
                                ? mode
                                : start.asks().noAgent()
                                        ? org.fuin.porelo.wire.TaskMode.SHELL
                                        : start.promptGiven() != null
                                                ? org.fuin.porelo.wire.TaskMode.UNATTENDED
                                                : org.fuin.porelo.wire.TaskMode.AGENT)
                        .name(),
                java.util.Objects.requireNonNullElse(start.callerKeyGiven(), ""));
    }

    /** Lists the start as its launch is asked: by the task's name and the mode it has now. */
    private void named(final LaunchRequest asked) {
        final org.fuin.porelo.app.task.StartUnderWay to = listed;
        if (to == null) {
            return;
        }
        final org.fuin.porelo.app.task.StartEntry.Described before = described();
        // A start that draws a certified key is named by it, and says so once it has it.
        final String purpose = request.certifiedAhead();
        final String task = purpose == null || purpose.isEmpty() ? asked.task() : "";
        to.accepted(
                new org.fuin.porelo.app.task.StartEntry.Described(
                        before.project(),
                        task,
                        before.readable(),
                        before.agent(),
                        asked.mode().name(),
                        before.callerKey()));
        to.endIfCalledOff();
    }

    /** Ends a start in the list before its caller hears of the end and asks for the list. */
    private void overBeforeItsAnswer() {
        final org.fuin.porelo.app.task.StartUnderWay to = listed;
        if (to != null) {
            to.over();
        }
    }

    private void endIfStopped() {
        final org.fuin.porelo.app.task.StartUnderWay to = listed;
        if (to != null) {
            to.endIfCalledOff();
        }
    }

    private void refused(final StartResult.Refused refused, final int code) {
        final org.fuin.porelo.app.task.StartUnderWay to = listed;
        if (to != null) {
            to.failed(refused.reason().word(), code, refused.detail());
        }
    }

    private void run(final org.fuin.porelo.app.model.StartSteps.Whole whole) throws IOException {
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
        if (on(request.online()) && !start.asks().projectNamed().isEmpty()) {
            try {
                OnlineStart.refuseProject(start.asks().projectNamed());
            } catch (final OnlineStart.Refused ex) {
                nothingMadeOnline(ex);
                return;
            }
        }
        noKeyLeftRefused();
        if (projectRefused(org.fuin.porelo.app.task.TaskStarting.of(context))) {
            return;
        }
        endIfStopped();
        final @Nullable String callerKey = start.callerKeyGiven();
        // Chosen once: the name the task runs under and the note about it are one value.
        final org.fuin.porelo.app.task.TaskNames.Chosen unnamed = unnamed(start.asks(), context);
        if (lacksWhatItsPlaceNeeds(unnamed) || on(request.online()) && onlineRefused(unnamed)) {
            return;
        }
        final org.fuin.porelo.app.task.TaskStarting starting =
                org.fuin.porelo.app.task.TaskStarting.of(context);
        final LaunchRequest asked = request(request, context, unnamed, caller, told);
        named(asked);
        final TaskLaunch launch = launchOf(asked, unnamed, callerKey, whole);
        launching.set(launch);
        // A task that already exists is brought back, not created again - the same call the CLI
        // makes first, so a stopped task answers the same over the socket as at a terminal.
        final LaunchExisting existing = launch.startExisting(answer, false);
        if (existing != null) {
            whole.found(existing.container());
            if (existing.code() == 0) {
                whole.done();
            }
        }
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
        if (existing == null) {
            endIfStopped();
        }
        final int code = existing != null ? runExisting(existing, launch) : launchNew(launch);
        containerNameRefused(launch.containerNameTaken());
        callerKeyRefused(launch.callerKeyUsed());
        noCertifiedKeyRefused(launch.noCertifiedKey());
        notReleasedRefused(launch.notReleased());
        credentialRefused(launch.credentialRefusal());
        startsHeld(launch);
        // Of a new task and of one brought back alike: only the error names the path and the
        // reason.
        final HostDirectoryRefused directory = launch.hostDirectoryRefused();
        if (directory != null) {
            System.out.println(startLine(start.asks().named(), "", code));
            throw typed(directory);
        }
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
        final @Nullable String wrongUse = start.wrongUse();
        if (wrongUse == null) {
            return false;
        }
        final StartResult.Refused refused =
                new StartResult.Refused(StartRefusal.WRONG_USE, List.of(wrongUse), true);
        nothingMade(refused, refused.exitCode());
        return true;
    }

    /** Refuses a start whose stock holds no certified key, before its project is taken. */
    private void noKeyLeftRefused() {
        final String purpose = request.certifiedAhead();
        final String project = start.asks().projectNamed();
        if (purpose == null || purpose.isEmpty() || on(request.dryRun())) {
            return;
        }
        final boolean none;
        try {
            none = KeyStock.of(context).left(project, purpose).isEmpty();
        } catch (final KeyStock.BadParameter ex) {
            // No project's name: the launch refuses it in its own words.
            return;
        }
        if (none) {
            // The draw has the last word on the keys that are left.
            noCertifiedKeyRefused(new TaskLaunch.NoCertifiedKey(project, purpose));
        }
    }

    /** The organization's project this start reads anew, or the refusal it answers with. */
    private boolean projectRefused(final org.fuin.porelo.app.task.TaskStarting starting)
            throws IOException {
        try {
            starting.take(start.asks().projectNamed());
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

    /**
     * Settles an online start, its address said before its entry is made: from here on the start is
     * made on that entry.
     *
     * @return Whether it was answered, because it cannot be online.
     */
    private boolean onlineRefused(final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed)
            throws IOException {
        refuseDirectoryAhead();
        final OnlineStart.Made made;
        try {
            made =
                    OnlineChoice.settled(
                            context,
                            request(request, context, unnamed, caller, told),
                            start.asks().parts().rights(),
                            answer);
        } catch (final StartNeeds.Missing ex) {
            nothingMade(ex);
            return true;
        } catch (final ProjectException ex) {
            nothingMadeOnline(ex);
            return true;
        }
        if (made != null) {
            context = made.context();
            request = request.toBuilder().repository(made.repository()).build();
            start = StartAsked.of(request);
        }
        return false;
    }

    /** Checks the directory before an online start's entry is made; the launch checks it again. */
    private void refuseDirectoryAhead() throws IOException {
        final LaunchRequest.HostDirectoryAsked directory = start.hostDirectoryGiven();
        if (directory == null) {
            return;
        }
        try {
            HostDirectories.of(context).open(directory.path()).close();
        } catch (final HostDirectoryRefused ex) {
            throw typed(ex);
        }
    }

    /** The contract's error for a directory of this machine that is not mounted. */
    private static org.fuin.porelo.contracts.daemon.taskcontrol.HostDirectoryRefused typed(
            final HostDirectoryRefused refused) {
        return new org.fuin.porelo.contracts.daemon.taskcontrol.HostDirectoryRefused(
                refused.path(), refused.reason().name());
    }

    /**
     * Refuses a start at a pull request that lacks the person's key or a credential, before its
     * entry is made and its place is asked.
     */
    private boolean lacksWhatItsPlaceNeeds(
            final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed) throws IOException {
        final String url = RunPlaces.pullRequestNamed(start.asks());
        if (url == null) {
            return false;
        }
        final LaunchRequest asked = request(request, context, unnamed, caller, told);
        final java.nio.file.Path file = asked.projectFile();
        if (file == null) {
            return false;
        }
        try {
            StartNeeds.refuseAt(
                    context,
                    file,
                    on(request.online()),
                    asked.repository(),
                    url,
                    asked.task(),
                    start.asks().parts().rights());
        } catch (final StartNeeds.Missing ex) {
            nothingMade(ex);
            return true;
        }
        if (on(request.online())) {
            refuseItsPlace(file, asked);
        }
        return false;
    }

    /** Asks an online start's place before its entry is made, so a refusal leaves none behind. */
    private void refuseItsPlace(final java.nio.file.Path file, final LaunchRequest asked) {
        final OnlineStart online;
        try {
            online =
                    OnlineStart.of(
                            context, context.projectReader().read(file).name(), asked.repository());
        } catch (final ProjectException ex) {
            // Settling it refuses it in its own words.
            return;
        }
        online.asked(
                (viewed, name) -> RunPlaces.taken(viewed, start.asks(), file, asked.task(), name));
    }

    private void nothingMade(final StartNeeds.Missing missing) throws IOException {
        final StartResult.Refused refused =
                new StartResult.Refused(
                        missing.reason(), List.of(String.valueOf(missing.getMessage())), true);
        nothingMade(refused, refused.exitCode());
    }

    private void nothingMadeOnline(final ProjectException why) throws IOException {
        final StartResult.Refused refused =
                new StartResult.Refused(
                        StartRefusal.ONLINE_REFUSED,
                        List.of(String.valueOf(why.getMessage())),
                        true);
        nothingMade(refused, refused.exitCode());
    }

    /** Says why nothing was created and answers as a start that would have created. */
    private void nothingMade(final StartResult.Refused given, final int exit) throws IOException {
        final org.fuin.porelo.app.task.StartUnderWay to = listed;
        // An interrupt left on the thread would break the answer off too.
        final boolean stopped = to != null && to.settle();
        final StartResult.Refused refused = stopped ? stoppedByItsId() : given;
        final int code = stopped ? refused.exitCode() : exit;
        refused(refused, code);
        answer.ended(refused);
        why = refused.reason();
        givenRefused = refused.given();
        System.out.println(startLine(start.asks().named(), "", code));
        answerNothingMade(code, answer.output());
    }

    /**
     * The answer of a start refused before anything was made: refused as a start that would have
     * created, as every refusal before one.
     */
    private void answerNothingMade(final int code, final List<String> output) throws IOException {
        final StartAnswer.Builder reply = StartAnswer.builder();
        reply.container("");
        reply.exitCode((long) code);
        putReason(reply);
        reply.action("CREATE");
        reply.output(output);
        answer.close();
        overBeforeItsAnswer();
        progress.finish(reply);
        replies.last(reply.build());
    }

    /**
     * Into the domain, not out to a subprocess: the CLI and this call the same object, so neither
     * can grow a behavior the other lacks.
     */
    private TaskLaunch launchOf(
            final LaunchRequest asked,
            final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed,
            final @Nullable String callerKey,
            final org.fuin.porelo.app.model.StartSteps.Whole whole) {
        // Checked before anything is made, whether the task runs or not.
        final org.fuin.porelo.app.model.StartParts runPlace =
                RunPlaces.taken(
                        context,
                        start.asks(),
                        asked.projectFile(),
                        asked.task(),
                        asked.repository(),
                        org.fuin.porelo.app.gate.RunPlaceCheck.Forges.of(context),
                        reviews.checked());
        final LaunchOptions.Builder options =
                LaunchOptions.builder(asked)
                        .waitingForSignIn(signIns, on(request.waitForSignIn()))
                        .keyedBy(callerKey)
                        .certifiedAhead(request.certifiedAhead())
                        .shownAs(start.readableNameGiven())
                        .certificateMeantToEnd(start.certificateMeantToEnd())
                        .at(runPlace)
                        .readingPullRequests(RunPlaces.pullRequests(context))
                        .startingRuns(reviews::begin)
                        .whenRunBegins(begun)
                        .bringingBack(told.again())
                        .nameHeld(nameNote(unnamed));
        if (!start.minutesGiven()) {
            // A task brought back from its inbox keeps the limit its own start recorded.
            options.keepingRecordedLimit();
        }
        if (replies.streaming()) {
            // The run's own lines as it writes them, apart from Porelo's.
            options.followRun(line -> progress.send(StartAnswer.builder().runLine(line).build()));
        }
        if (on(request.certify()) && replies.streaming()) {
            options.certifyingBy(certificates, certificateAsker());
        }
        return new TaskLaunch(
                context,
                asked,
                new org.fuin.porelo.app.model.StartSteps(progress, answer.writer()).within(whole),
                options.build());
    }

    private @Nullable String nameNote(
            final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed) {
        if (unnamed != null) {
            return unnamed.note();
        }
        return told.nameNote();
    }

    private org.fuin.porelo.app.task.CertificateWaits.Asker certificateAsker() {
        return new org.fuin.porelo.app.task.CertificateWaits.Asker() {
            @Override
            public void ask(final CertificateAsk request) {
                progress.send(StartAnswer.builder().certify(request).build());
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
        if (existing != null && start.promptGiven() != null) {
            org.fuin.porelo.app.model.NoAgent.requireAgent(context, existing.container());
        }
        final TaskLaunch.PartsRefused partsRefused = launch.partsRefused();
        if (existing != null && partsRefused != null) {
            final org.fuin.porelo.gate.review.TaskParts.Broken rule = partsRefused.rule();
            if (rule == null) {
                throw new RightsChanged();
            }
            throw new StartRuleBroken(rule.rule(), rule.detail());
        }
    }

    /**
     * Options that cannot go together are refused by the launch, first, as at the command line: no
     * host is looked up and no credential checked for a start that was never going to be made.
     *
     * @return Whether the start was answered, because it does not fit the person's memory or its
     *     credentials were not ready.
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
        // Before the hosts and the credentials, as CanStart answers it: a start told of a shut
        // vault first would be refused for the memory once the vault is open.
        final java.util.Optional<StartResult.Refused> memory = launch.memoryRefusal();
        if (memory.isPresent()) {
            nothingMade(memory.orElseThrow(), memory.orElseThrow().exitCode());
            return true;
        }
        // Refused as itself before anything is launched, the credentials too: a destination
        // nobody declared is a typed answer an interface can show, not a launch line among
        // others. A host never met is a typed refusal, before anything is made. The host the start
        // will fetch from: the upstream it was given, as the launch asks it. Not for a task that
        // reads every repository: each one's gate names a host it never met, and only that
        // repository is left out.
        refuseUnmet(
                starting.refusal(
                        projectFile(start.asks().projectNamed(), context),
                        TaskRequestMapper.orNull(request.repository()),
                        start.upstreamAddress(),
                        start.credentialsGiven(),
                        asked.allRepositories()));
        final java.util.Optional<StartResult.Refused> refused = launch.credentialsReady(answer);
        if (refused.isEmpty()) {
            return false;
        }
        endIfStopped();
        refused(refused.orElseThrow(), launch.credentialCheckCode());
        why = refused.orElseThrow().reason();
        givenRefused = refused.orElseThrow().given();
        containerNameRefused(launch.containerNameTaken());
        credentialRefused(launch.credentialRefusal());
        final StartAnswer.Builder reply = StartAnswer.builder();
        reply.container("");
        reply.exitCode((long) launch.credentialCheckCode());
        putReason(reply);
        reply.action("CREATE");
        reply.output(answer.lines());
        answer.close();
        overBeforeItsAnswer();
        progress.finish(reply);
        replies.last(reply.build());
        return true;
    }

    private void refuseUnmet(
            final org.fuin.porelo.app.task.TaskStarting.@Nullable Refusal refusal) {
        if (refusal instanceof org.fuin.porelo.app.task.TaskStarting.UnknownHost(String unmet)) {
            throw new UnknownHostKey(
                    unmet,
                    TaskAnswers.hostKeys(context, PublishedHostKeys.asking(context), unmet),
                    "this machine has never met "
                            + unmet
                            + "; confirm its key with TrustHostKey"
                            + " against what its owner publishes, and start again");
        }
        if (refusal
                instanceof org.fuin.porelo.app.task.TaskStarting.Undeclared(String undeclared)) {
            throw new NoSuchDestination(undeclared);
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
        if (start.promptGiven() != null) {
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
    private void putReason(final StartAnswer.Builder reply) {
        if (why != null) {
            reply.reason(word(why));
        }
        if (givenRefused != null) {
            reply.givenRefused(givenRefused);
        }
    }

    /**
     * The contract's word for a reason: its name in lower case.
     *
     * @param reason The reason.
     * @return The word.
     */
    static String word(final StartRefusal reason) {
        return reason.word();
    }

    /** Keeps that the person was shown this start's runtime notice, now that it went ahead. */
    private void noticeShown(final org.fuin.porelo.core.project.TaskRuntime runtime) {
        final String shown = request.runtimeNoticeShown();
        if (shown == null) {
            return;
        }
        try {
            org.fuin.porelo.app.task.RuntimeNotice.shown(
                    context.paths(),
                    caller,
                    shown,
                    runtime.word(),
                    org.fuin.porelo.app.taskstate.TaskLacks.lacking(runtime, context.facts()));
        } catch (final IOException ex) {
            org.fuin.porelo.core.process.ProgramLog.failed(
                    "porelo: could not keep that a runtime's notice was shown, so it is shown"
                            + " again: "
                            + ex.getMessage(),
                    "a shown runtime notice could not be kept",
                    ex);
        }
    }

    private int afterLaunch(final TaskLaunch launch, final TaskLaunch.Running running) {
        started.set(running.container());
        noticeShown(running.project().runtime());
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
        if (start.promptGiven() == null) {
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
        if (!on(request.openSession())) {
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
            System.out.println(startLine(start.asks().named(), "", code));
            throw new EarlierWorkWaits(
                    launch.earlierRescued()
                            ? start.asks().named() + org.fuin.porelo.gate.GitGate.RESCUED
                            : start.asks().named(),
                    earlier.commit(),
                    earlier.subject());
        }
        final org.fuin.porelo.app.task.TaskLaunch.BranchTaken taken = launch.branchTaken();
        if (taken != null) {
            System.out.println(startLine(start.asks().named(), "", code));
            throw new BranchTaken(taken.task(), taken.branch(), taken.detail());
        }
        if (!org.fuin.porelo.app.task.SourceChecks.ready(launch.sources())) {
            System.out.println(startLine(start.asks().named(), "", code));
            // The guard of a task's socket takes the addresses out of a refusal as of an answer.
            throw new SourcesRefused(
                    TaskAnswers.sourceChecks(
                            context, PublishedHostKeys.asking(context), launch.sources()));
        }
        final TaskLaunch.CheckoutRefused unmade = launch.checkoutRefused();
        if (unmade != null) {
            System.out.println(startLine(start.asks().named(), "", code));
            throw new CheckoutRefused(unmade.reason(), unmade.detail());
        }
        final org.fuin.porelo.app.model.UpstreamProbe.Answer unreadable =
                launch.unreadableUpstream();
        if (unreadable != null) {
            System.out.println(startLine(start.asks().named(), "", code));
            throw new UpstreamUnreadable(
                    unreadable.cause().name(), unreadable.detail(), unreadable.fix());
        }
    }

    /**
     * A source a task works on as the contract's {@code Subtree}; the start used the address kept
     * for its checkout, which a checkout Porelo made has from its making.
     */
    private static Subtree subtree(
            final org.fuin.porelo.app.task.SourceChecks.Check source, final boolean made) {
        final Subtree.Builder subtree =
                Subtree.builder()
                        .directory(source.directory())
                        .split(source.split())
                        .squashed(true);
        final String address = source.address();
        if (address != null) {
            subtree.address(address).addressFrom(made ? "made" : "kept");
        }
        final String branch = source.branch();
        if (branch != null) {
            subtree.branch(branch);
        }
        return subtree.build();
    }

    /**
     * What Start did, or the refusal it answered with - on the final reply, as the contract says.
     */
    private void reply(
            final @Nullable LaunchExisting existing, final int code, final TaskLaunch launch)
            throws IOException {
        // The one trace a start leaves on the machine: what was output went to the caller only.
        final String container = java.util.Objects.requireNonNullElse(started.get(), "");
        System.out.println(startLine(start.asks().named(), container, code, launch.hostRefusal()));
        final StartAnswer.Builder reply = StartAnswer.builder();
        reply.container(container);
        reply.exitCode((long) code);
        putReason(reply);
        if (launch.nameNote() != null) {
            reply.nameNote(launch.nameNote());
        }
        if (launch.startingBranch() != null) {
            reply.baseBranch(launch.startingBranch().branch());
            // The branch the work goes to was named with the start, as one of 'from' is.
            final String source = launch.startingBranch().source();
            reply.baseSource(
                    org.fuin.porelo.app.model.TaskBase.BRANCH.equals(source) ? "FROM" : source);
        }
        final String baseCommit = launch.baseCommit();
        if (existing == null && baseCommit != null) {
            reply.baseCommit(baseCommit);
            final org.fuin.porelo.gate.GitGate.Behind behind = launch.baseBehind();
            if (behind != null && behind.commits() != null) {
                reply.baseBehind(behind.commits().longValue());
            } else if (behind != null) {
                reply.baseBehindWhy(behind.why());
            }
        }
        if (existing == null && code == 0 && !launch.sources().isEmpty()) {
            final boolean made = launch.checkoutMade() != null;
            reply.sources(launch.sources().stream().map(source -> subtree(source, made)).toList());
        }
        final org.fuin.porelo.app.model.MadeCheckouts.Made made = launch.checkoutMade();
        if (made != null) {
            reply.checkoutMade(TaskAnswers.madeCheckout(made));
        }
        reply.output(answer.output());
        final String action = existing == null ? "CREATE" : existing.action();
        if (action != null) {
            // A run again is answered only when the agent's run began: a start refused before it
            // (its opening text, no agent installed, its binary refused) left the task as it was.
            final boolean ranAgain = existing == null || launch.runBegun();
            reply.action(
                    !ranAgain && org.fuin.porelo.app.task.TaskLaunch.RERUN.equals(action)
                            ? "RUNNING"
                            : action);
        }
        final org.fuin.porelo.app.task.RunResult result = launch.runResult();
        if (result != null) {
            reply.result(result.text());
            reply.resultKind(result.kind().name());
            reply.resultCut(result.cut());
        }
        if (replies.streaming() && launch.runLinesDropped() > 0) {
            // Of the run, so it goes where the run's lines go and nowhere else.
            progress.send(
                    StartAnswer.builder()
                            .runLine(
                                    "porelo: "
                                            + launch.runLinesDropped()
                                            + " of the run's lines were not sent,"
                                            + " read too slowly; Logs has them all")
                            .build());
        }
        answer.close();
        overBeforeItsAnswer();
        progress.finish(reply);
        replies.last(reply.build());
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
        throw new StartsHeld(holds.stream().map(TaskAnswers::startsHold).toList());
    }

    /** A purpose whose stock holds no key is the contract's error. */
    static void noCertifiedKeyRefused(final TaskLaunch.@Nullable NoCertifiedKey none) {
        if (none == null) {
            return;
        }
        throw new NoCertifiedKey(none.project, none.purpose);
    }

    /**
     * A stock whose keys left are released for none of what the start needs is the contract's
     * error.
     */
    static void notReleasedRefused(final TaskLaunch.@Nullable NotReleased refused) {
        if (refused == null) {
            return;
        }
        throw new NotReleased(refused.project, refused.purpose, refused.repository);
    }

    /** Maps the common start gate to the daemon's typed refusals. */
    static void containerNameRefused(
            org.fuin.porelo.app.taskstate.TaskReservations.@Nullable ContainerNameTaken taken) {
        if (taken == null) {
            return;
        }
        final Path blocking = taken.blocking;
        throw new ContainerNameTaken(
                taken.container,
                taken.project,
                taken.task,
                taken.ownerProject,
                taken.ownerTask,
                // As shown, so a name never steers the window or a terminal that prints it.
                blocking == null ? null : UnrecognizedState.shown(blocking));
    }

    /** A key a task of the project has or had is the contract's error, naming that task. */
    static void callerKeyRefused(
            final org.fuin.porelo.app.task.CallerKeyClaims.@Nullable Used used) {
        if (used == null) {
            return;
        }
        throw new CallerKeyUsed(used.task, used.startedAt, used.ended);
    }

    static void credentialRefused(TaskLaunch.@Nullable CredentialRefusal refused) {
        if (refused == null) {
            return;
        }
        if (refused.locked()) {
            throw new VaultLocked();
        }
        throw new SignInNeeded(refused.agent(), refused.running());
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
            throw new Failed(
                    FileFailure.said(
                            "the session of task "
                                    + org.fuin.porelo.core.project.ContainerName.unprefixed(
                                            container)
                                    + " cannot be opened",
                            ex));
        }
    }
}
