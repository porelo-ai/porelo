package org.fuin.porelo.app.task;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.jspecify.annotations.Nullable;

/**
 * How a caller has one {@link TaskLaunch} start: who is asked, what the start is keyed by, where it
 * works and who is told. Settled before the launch is made and never changed after, so a launch is
 * whole from its constructor on.
 *
 * <p>Public, because the command and the daemon build it.
 */
public final class LaunchOptions {

    private final EcosystemDetector adapters;

    private final @Nullable String nameNote;

    private final Offer offer;

    private final boolean uncertifiedYes;

    private final Offer.@Nullable Asker uncertifiedAsker;

    private final @Nullable String callerKey;

    private final @Nullable String readable;

    private final boolean certificateMeantToEnd;

    private final @Nullable String certifiedAhead;

    private final TaskLaunch.RunStarts runStarts;

    private final Runnable runBegins;

    private final boolean recordedLimit;

    private final StartParts startParts;

    private final @Nullable BufferedReader certifyIn;

    private final @Nullable PrintWriter certifyOut;

    private final @Nullable CertificateWaits certificateWaits;

    private final CertificateWaits.@Nullable Asker certificateAsker;

    private final @Nullable AgentSignInRuns signIns;

    private final boolean waitForSignIn;

    private final boolean centralUpToDate;

    private final GivenScreen.@Nullable Filter givenFilter;

    private final @Nullable Consumer<String> runLines;

    private final GoesOnIn.Reader pullRequests;

    /** The task this start brings back and no other, or {@code null}. */
    private final @Nullable CheckedTask again;

    private LaunchOptions(final Builder builder) {
        this.adapters = builder.adapters;
        this.nameNote = builder.nameNote;
        this.offer = builder.offer;
        this.uncertifiedYes = builder.uncertifiedYes;
        this.uncertifiedAsker = builder.uncertifiedAsker;
        this.callerKey = builder.callerKey;
        this.readable = builder.readable;
        this.certificateMeantToEnd = builder.certificateMeantToEnd;
        this.certifiedAhead = builder.certifiedAhead;
        this.runStarts = builder.runStarts;
        this.runBegins = builder.runBegins;
        this.recordedLimit = builder.recordedLimit;
        this.startParts = builder.startParts;
        this.certifyIn = builder.certifyIn;
        this.certifyOut = builder.certifyOut;
        this.certificateWaits = builder.certificateWaits;
        this.certificateAsker = builder.certificateAsker;
        this.signIns = builder.signIns;
        this.waitForSignIn = builder.waitForSignIn;
        this.centralUpToDate = builder.centralUpToDate;
        this.givenFilter = builder.givenFilter;
        this.runLines = builder.runLines;
        this.pullRequests = builder.pullRequests;
        this.again = builder.again;
    }

    /**
     * Starts the options of a launch of a request.
     *
     * @param request What the launch starts; {@link Builder#certifiedAhead} reads whether it names
     *     its task.
     * @return A builder holding what a launch does when nobody says otherwise.
     */
    public static Builder builder(final LaunchRequest request) {
        return new Builder(request.named() != null);
    }

    /** Who asks an installed ecosystem adapter for its tool's settings; a test answers it. */
    EcosystemDetector adapters() {
        return adapters;
    }

    /** The line saying the name asked for was held, or {@code null}. */
    @Nullable String nameNote() {
        return nameNote;
    }

    /** Who is offered a remedy where the start would name a command: nobody by default. */
    Offer offer() {
        return offer;
    }

    /** Whether {@code --yes} answered whether a task starts without a certificate. */
    boolean uncertifiedYes() {
        return uncertifiedYes;
    }

    /**
     * Who answers whether a task starts without a certificate on a host in test mode; {@code null}
     * for a start nobody asked for at the command line, as through the daemon, which refuses.
     */
    Offer.@Nullable Asker uncertifiedAsker() {
        return uncertifiedAsker;
    }

    /** The key the program starting this task gave it, or {@code null} when it gave none. */
    @Nullable String callerKey() {
        return callerKey;
    }

    /** Returns the name its start gave the task for a person, or {@code null} for none. */
    @Nullable String readable() {
        return readable;
    }

    /** Whether the start said that the certificate it draws is meant to end. */
    boolean certificateMeantToEnd() {
        return certificateMeantToEnd;
    }

    /** The purpose whose stock this start draws its key from, or {@code null} for none. */
    @Nullable String certifiedAhead() {
        return certifiedAhead;
    }

    /** What starts a task's run at its place. */
    TaskLaunch.RunStarts runStarts() {
        return runStarts;
    }

    /** Called once each time a run begins; nothing by default. */
    Runnable runBegins() {
        return runBegins;
    }

    /** Whether a run of a task from its inbox keeps the limit its start recorded. */
    boolean recordedLimit() {
        return recordedLimit;
    }

    /** The parts and place the start took, checked: own work at its own push by default. */
    StartParts startParts() {
        return startParts;
    }

    /** The place the start named, with its parts, or {@code null} where it named none. */
    @Nullable RunPlace runPlace() {
        return startParts.place();
    }

    /** The tasks whose landed work this task was started to read; none for every other task. */
    List<String> reads() {
        return startParts.parts().readLanded();
    }

    /** Where a start from the person's machine asks for its certificate, or {@code null}. */
    @Nullable BufferedReader certifyIn() {
        return certifyIn;
    }

    /** Where a start from the person's machine sends its certificate request, or {@code null}. */
    @Nullable PrintWriter certifyOut() {
        return certifyOut;
    }

    /** Where a start through the daemon asks for its certificate, or {@code null}. */
    @Nullable CertificateWaits certificateWaits() {
        return certificateWaits;
    }

    /** How a start through the daemon asks for its certificate, or {@code null}. */
    CertificateWaits.@Nullable Asker certificateAsker() {
        return certificateAsker;
    }

    /** The daemon's shared sign-in registry, or {@code null} for none. */
    @Nullable AgentSignInRuns signIns() {
        return signIns;
    }

    /** Whether the start waits for a sign-in that runs. */
    boolean waitForSignIn() {
        return waitForSignIn;
    }

    /** Whether a test takes the host's copy as current, so nothing of it is checked. */
    boolean centralUpToDate() {
        return centralUpToDate;
    }

    /** The message filter's check of a given file; {@code null} for the installed one. */
    GivenScreen.@Nullable Filter givenFilter() {
        return givenFilter;
    }

    /** Where the lines of the start's run go as it writes them, or {@code null} for nowhere. */
    @Nullable Consumer<String> runLines() {
        return runLines;
    }

    /** Reads the open pull request a start goes on in. */
    GoesOnIn.Reader pullRequests() {
        return pullRequests;
    }

    /** The task this start brings back and no other, or {@code null} for the one of its name. */
    @Nullable CheckedTask again() {
        return again;
    }

    /** Collects a launch's options, checking each as it is given. */
    public static final class Builder {

        private final boolean taskNamed;

        private EcosystemDetector adapters = EcosystemDetector.INSTALLED;

        private @Nullable String nameNote;

        private Offer offer = Offer.NOBODY;

        private boolean uncertifiedYes;

        private Offer.@Nullable Asker uncertifiedAsker;

        private @Nullable String callerKey;

        private @Nullable String readable;

        private boolean certificateMeantToEnd;

        private @Nullable String certifiedAhead;

        private TaskLaunch.RunStarts runStarts = TaskLaunch.RunStarts.NONE;

        private Runnable runBegins = () -> {};

        private boolean recordedLimit;

        private StartParts startParts = StartParts.ownWork();

        private @Nullable BufferedReader certifyIn;

        private @Nullable PrintWriter certifyOut;

        private @Nullable CertificateWaits certificateWaits;

        private CertificateWaits.@Nullable Asker certificateAsker;

        private @Nullable AgentSignInRuns signIns;

        private boolean waitForSignIn;

        private boolean centralUpToDate;

        private GivenScreen.@Nullable Filter givenFilter;

        private @Nullable Consumer<String> runLines;

        private GoesOnIn.Reader pullRequests =
                (project, repository, address) -> {
                    throw new IllegalStateException("nothing reads pull requests for this launch");
                };

        private @Nullable CheckedTask again;

        private Builder(final boolean taskNamed) {
            this.taskNamed = taskNamed;
        }

        /**
         * Asks the ecosystem adapters through another.
         *
         * @param asking Who asks an installed adapter.
         * @return This builder.
         */
        public Builder configuringWith(final EcosystemDetector asking) {
            this.adapters = asking;
            return this;
        }

        /**
         * Says, before the task line and in the reply, that an unnamed task took another name than
         * its repository's because something held that one.
         *
         * @param note The line, or {@code null} when the first name was free.
         * @return This builder.
         */
        public Builder nameHeld(final @Nullable String note) {
            this.nameNote = note;
            return this;
        }

        /**
         * Offers what a refusal would name, through the given helper: at a terminal, a person is
         * asked and the remedy run.
         *
         * @param given The helper.
         * @return This builder.
         */
        public Builder offering(final Offer given) {
            this.offer = given;
            return this;
        }

        /**
         * Lets a start on a host whose root switched on {@code start-uncertified} go on without a
         * certificate, after a warning and a yes. The host alone decides whether it may: no answer
         * here starts a task uncertified on a host that is not in test mode.
         *
         * @param yes Whether {@code --yes} answers the question.
         * @param asker Who is asked; {@link Offer.Asker#NOBODY} without a terminal or with {@code
         *     --no-input}, which refuses unless {@code yes}.
         * @return This builder.
         */
        public Builder startingUncertified(final boolean yes, final Offer.Asker asker) {
            this.uncertifiedYes = yes;
            this.uncertifiedAsker = asker;
            return this;
        }

        /**
         * Starts this task with a key of its caller's own, which List and Watch give back on its
         * row from then on: after a restart of the caller, of the daemon or of the machine, and
         * after a start that failed once its container was made. A label never changes it, and a
         * resume keeps it.
         *
         * @param key The key, or {@code null} or {@code ""} for none.
         * @return This builder.
         * @throws IllegalArgumentException When the key cannot be kept.
         */
        public Builder keyedBy(final @Nullable String key) {
            if (key == null || key.isEmpty()) {
                this.callerKey = null;
                return this;
            }
            final String refused = TaskLaunch.callerKeyRefusal(key);
            if (refused != null) {
                throw new IllegalArgumentException("the caller's key " + refused);
            }
            this.callerKey = key;
            return this;
        }

        /**
         * Gives this task a name for a person, which its listed start and its row show. No call
         * takes it and nothing is derived from it, so two tasks may have the same; a task brought
         * back keeps its own.
         *
         * @param name The name, or {@code null} for none.
         * @return This builder.
         * @throws IllegalArgumentException When the name cannot be shown as it is.
         */
        public Builder shownAs(final @Nullable String name) {
            final String refused = name == null ? null : ReadableName.refusal(name);
            if (refused != null) {
                throw new IllegalArgumentException("the readable name " + refused);
            }
            this.readable = name;
            return this;
        }

        /**
         * Says that the task's work is meant to end with the time its key was released for. Given
         * after {@link #certifiedAhead}, which it reads.
         *
         * @param meant Whether it is.
         * @return This builder.
         * @throws IllegalArgumentException When the start draws no certified key.
         */
        public Builder certificateMeantToEnd(final boolean meant) {
            if (meant && certifiedAhead == null) {
                throw new IllegalArgumentException(
                        "only a certificate of a key certified ahead has a released time to end"
                                + " with");
            }
            this.certificateMeantToEnd = meant;
            return this;
        }

        /**
         * Starts this task from the oldest certified key of a purpose in the project's stock: the
         * key names the task and leaves the stock, and the task starts certified, with no ssh agent
         * asked, attended or not, with a workspace or without one. It always creates a new task.
         * The caller's key is claimed before a key is drawn, and a start refused before its
         * container is begun gives its key back. Given after {@link #keyedBy}, which it reads.
         *
         * @param purpose The purpose, or {@code null} or {@code ""} for none.
         * @return This builder.
         * @throws IllegalArgumentException When the purpose cannot name a stock, there is no caller
         *     key or the start names its task.
         */
        public Builder certifiedAhead(final @Nullable String purpose) {
            if (purpose == null || purpose.isEmpty()) {
                this.certifiedAhead = null;
                return this;
            }
            final String refused = TaskLaunch.certifiedAheadRefusal(purpose, callerKey, taskNamed);
            if (refused != null) {
                throw new IllegalArgumentException(refused);
            }
            this.certifiedAhead = purpose;
            return this;
        }

        /**
         * Says what starts a task's run at its place, for this launch.
         *
         * @param starts The review's run start.
         * @return This builder.
         */
        public Builder startingRuns(final TaskLaunch.RunStarts starts) {
            this.runStarts = Objects.requireNonNull(starts, "starts");
            return this;
        }

        /**
         * Says what is called once each time a run begins, so a caller that does not wait for the
         * run's end knows when the task works again.
         *
         * @param begins Called on the run's own thread, once its limit is recorded and its log is
         *     its own.
         * @return This builder.
         */
        public Builder whenRunBegins(final Runnable begins) {
            this.runBegins = Objects.requireNonNull(begins, "begins");
            return this;
        }

        /**
         * Has a run of a task from its inbox keep the limit its start recorded, when none was given
         * now.
         *
         * @return This builder.
         */
        public Builder keepingRecordedLimit() {
            this.recordedLimit = true;
            return this;
        }

        /**
         * Starts this task with the parts and at the place its start checked: a gated task that
         * names no place works at its own gate push, and the landed work of the tasks its parts
         * name is shown to it, read only, as {@code origin/landed/<task>/<branch>}. A task brought
         * back keeps what it recorded, held to the parts its start named.
         *
         * @param taken The checked parts and place.
         * @return This builder.
         * @throws IllegalArgumentException When a task it reads is named by no task's name.
         */
        public Builder at(final StartParts taken) {
            final String refused = TaskLaunch.unreadable(taken.parts().readLanded());
            if (refused != null) {
                throw new IllegalArgumentException("'" + refused + "' is no task's name");
            }
            this.startParts = taken;
            return this;
        }

        /**
         * Has the starting person's machine certify the task's key over this start's own input and
         * output, as a start through SSH from there does.
         *
         * @param in Where the certificate comes from.
         * @param out Where the request goes.
         * @return This builder.
         */
        public Builder certifyingOver(final BufferedReader in, final PrintWriter out) {
            this.certifyIn = in;
            this.certifyOut = out;
            return this;
        }

        /**
         * Has the person's computer certify the task's key through an interface, as the daemon's
         * {@code Start} does when it is asked to.
         *
         * @param waits Where the answer arrives.
         * @param asker How this start asks.
         * @return This builder.
         */
        public Builder certifyingBy(
                final CertificateWaits waits, final CertificateWaits.Asker asker) {
            this.certificateWaits = waits;
            this.certificateAsker = asker;
            return this;
        }

        /**
         * Uses the daemon's shared sign-in registry; a wait has the registry's own time limit.
         *
         * @param runs The registry.
         * @param wait Whether the start waits for a sign-in that runs.
         * @return This builder.
         */
        public Builder waitingForSignIn(final AgentSignInRuns runs, final boolean wait) {
            this.signIns = runs;
            this.waitForSignIn = wait;
            return this;
        }

        /**
         * Takes the host's central state as holding the newest main, so a launch checks nothing of
         * the host's copy; a test puts this in where it measures something else.
         *
         * @return This builder.
         */
        Builder centralUpToDate() {
            this.centralUpToDate = true;
            return this;
        }

        /**
         * Screens given files by this instead of the installed message filter.
         *
         * @param filter The check.
         * @return This builder.
         */
        Builder screeningGivenBy(final GivenScreen.Filter filter) {
            this.givenFilter = Objects.requireNonNull(filter, "filter");
            return this;
        }

        /**
         * Has the lines of this start's run sent as it writes them, as the agent shows them.
         *
         * @param lines Where each line goes; may block, which never holds the run.
         * @return This builder.
         */
        public Builder followRun(final Consumer<String> lines) {
            this.runLines = Objects.requireNonNull(lines, "lines");
            return this;
        }

        /**
         * Says who reads the open pull request the request names to go on in.
         *
         * @param reader The reader.
         * @return This builder.
         */
        public Builder readingPullRequests(final GoesOnIn.Reader reader) {
            this.pullRequests = Objects.requireNonNull(reader, "reader");
            return this;
        }

        /**
         * Brings back one checked task or nothing: neither another of its name nor a new one.
         *
         * @param checked The task, or {@code null} for the one of the request's name.
         * @return This builder.
         */
        public Builder bringingBack(final @Nullable CheckedTask checked) {
            this.again = checked;
            return this;
        }

        /**
         * Makes the options.
         *
         * @return Them, never changed after.
         */
        public LaunchOptions build() {
            return new LaunchOptions(this);
        }
    }
}
