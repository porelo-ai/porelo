package org.fuin.porelo.app.model;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.taskstate.HelperEndings;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskLacks;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.app.taskstate.TaskReports;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * What tasks exist on this machine, as data rather than as a printed table.
 *
 * <p>The CLI renders this and the daemon serializes it, so that "what tasks are there" is answered
 * in one place. The interface and the CLI have to reach identical behavior through the same calls;
 * two implementations of the same question are how a feature comes to exist in one and not the
 * other, and how they come to disagree about something an operator is reading to decide what to
 * stop.
 *
 * <p>The container runtime knows the containers; only Porelo knows which project and security class
 * each belongs to. Both come from the task's own state directory rather than from the container
 * name, because a project name may contain the separator that name is built with.
 */
public final class TaskInventory {

    /** What a task's builds say first when the helper that follows them has ended. */
    public static final String BUILDS_GONE = "the helper that follows its builds is not running";

    /** How the work ended, whether declared or derived. */
    public enum EndOutcome {
        /** The task declared its work complete. */
        DONE,
        /** The task declared that its work cannot continue. */
        BLOCKED,
        /** An undeclared run ended unfinished. */
        FAILED
    }

    /** How the work ended, declared by its task or derived from an unfinished run. */
    public record Ended(EndOutcome outcome, String why, String at) {
        /** Returns the outcome as the interface reads it. */
        public Map<String, Object> asMap() {
            return Map.of("outcome", outcome.name(), "why", why, "at", at);
        }
    }

    /**
     * One task, as much as this machine can say about it.
     *
     * @param name Container name, which is what every other command takes.
     * @param project Project the task belongs to, or {@code null} when nothing recorded it.
     * @param securityClass The project's class, or {@code null} when nothing recorded it.
     * @param state {@code done} for declared completion at rest or stopped; otherwise the runtime's
     *     words.
     * @param running Whether the runtime says it is up.
     * @param helpers How many recorded helper processes are alive.
     * @param agent Agent running in it, or {@code null} when it has none or nothing recorded one.
     * @param mode How somebody is meant to be involved, or {@code null} when nothing recorded it.
     * @param prompt What an unattended task was asked to do, or an attended task's first turn, or
     *     {@code null}.
     * @param branch Ref its work goes to, or {@code null} when it has no gate.
     * @param since When its container's current state began, ISO-8601, or empty when the runtime
     *     cannot say.
     * @param activity What the work is doing, as against what the container is doing.
     * @param waitingFor What it is waiting to be told, when it is waiting.
     * @param clearance What it does with a blocked connection, or {@code null} when nothing
     *     recorded it. {@code off} means nobody is asked and what nobody allowed stays blocked,
     *     which is the one state that has to be visible wherever the task is listed.
     * @param label A caption somebody gave it, or {@code null}.
     * @param waiting 1 when its own work is waiting at the gate, 0 otherwise.
     * @param startAction What Start would do to it: RUNNING, RESUME or PREDATES_RESTART.
     * @param startDetail Why, when startAction is a refusal; empty otherwise.
     * @param repository The repository it works on, or {@code null}.
     * @param commit What its configuration was verified at, or {@code null}.
     * @param derived Whether it waits for a person, derived from its agent's own declaration -
     *     never observed.
     * @param credentials What it was given beyond its agent's own credential: entry to destination.
     * @param grants For each credential a person granted: {@code grantedBy} and {@code grantedAt}.
     * @param phase The current start step's text, or empty when no start is active.
     * @param takeOutLimit The bytes one file taken out of it may have; 0 when its limit cannot be
     *     read, since then nothing is taken out.
     * @param builds Which reader follows the builds of its pushes, and what they did, the newest
     *     push first.
     * @param sources The source repositories it works on, as its start settled them.
     * @param lastWrote Last modification time of the agent's log, ISO-8601, or "".
     * @param inboxWaiting New messages waiting in the host-side inbox, including for a stopped
     *     task.
     * @param forgeBranch The branch its work carries beyond the gate, as its start settled it, or
     *     {@code null} when it has no gate.
     * @param certified Whether its commits are signed by its own key, certified at its start, and
     *     judged at its gate.
     * @param certifiedUntil When its current certificate ends, or {@code ""} when it has none.
     * @param model The model its agent runs on, or {@code ""} for the agent's own default.
     * @param modelLabel What a person is shown for it, or {@code ""}.
     * @param modelFrom Where it was settled from: {@code start}, {@code repository}, {@code
     *     project} or {@code agent}; {@code ""} when nothing recorded the task.
     * @param named The name its start was given, or {@code null} when it took its repository's.
     * @param logicalTask Logical task for display, empty when unknown or contradictory, or {@code
     *     null} for a legacy snapshot.
     * @param ended How the work ended, or {@code null} when nothing declared or derived it.
     * @param result What was taken of the file it hands back, or {@code null} when nothing was.
     * @param readOnly Whether it only reads: made read only on its repository, or to read every
     *     repository of its project.
     * @param runtime The word of what its container runs under, or {@code null} when nothing
     *     recorded it.
     * @param lacks The protections it does not have, as its last start recorded them, or {@code
     *     null} when nothing is known.
     * @param weaker Whether it counts as weaker, as {@link TaskLacks#weaker} decides it; a view fed
     *     by a row takes the row's word, and an absent one as {@code true}.
     * @param effort The reasoning effort its agent was started with, or {@code null} when its start
     *     named none.
     * @param conversation The conversation of its project it takes part in, or {@code null} for a
     *     task that takes part in none.
     * @param viewOpen Whether a view of its virtual screen is open, or {@code null} for a task
     *     without a screen.
     * @param helpersEnded The helpers that memory ended and that do not run again, empty when none
     *     is known.
     * @param readable The name its start gave it for a person, or {@code null}; no call takes it,
     *     and two tasks may have the same.
     * @param certificateMeantToEnd Whether its start said that its work is meant to end with the
     *     time its key was released for, and it still holds that certificate.
     * @param hostDirectory The directory of the host that is mounted into it, that it has none, or
     *     that it cannot be told.
     */
    public record Task(
            String name,
            @Nullable String project,
            @Nullable String securityClass,
            String state,
            boolean running,
            long helpers,
            @Nullable String agent,
            @Nullable String mode,
            @Nullable String prompt,
            @Nullable String branch,
            String since,
            Activity activity,
            @Nullable String waitingFor,
            @Nullable String clearance,
            @Nullable String label,
            int waiting,
            String startAction,
            String startDetail,
            @Nullable String repository,
            @Nullable String commit,
            AgentWaiting.Derived derived,
            Map<String, String> credentials,
            Map<String, Map<String, String>> grants,
            @Nullable String provider,
            AgentEnding.@Nullable Ended agentEnded,
            HandIns.Summary handIns,
            long takeOutLimit,
            TaskBuilds.View builds,
            TaskSources sources,
            Map<String, ParameterGiven> parameters,
            String phase,
            String lastWrote,
            int inboxWaiting,
            @Nullable String forgeBranch,
            boolean certified,
            String certifiedUntil,
            String model,
            String modelLabel,
            String modelFrom,
            @Nullable String named,
            @Nullable String logicalTask,
            @Nullable Ended ended,
            TaskResult.@Nullable Taken result,
            boolean readOnly,
            @Nullable String runtime,
            @Nullable List<String> lacks,
            boolean weaker,
            @Nullable String effort,
            @Nullable String conversation,
            @Nullable Boolean viewOpen,
            List<HelperEndings.Ended> helpersEnded,
            @Nullable String readable,
            boolean certificateMeantToEnd,
            HostDirectories.Known hostDirectory) {

        /**
         * Returns the task's name within its project.
         *
         * @return It, or {@code null} when nothing recorded its project or the container is not of
         *     it.
         */
        public @Nullable String shortName() {
            final String within =
                    logicalTask != null
                            ? logicalTask
                            : project == null
                                    ? ""
                                    : org.fuin.porelo.core.project.ContainerName.taskIn(
                                            project, name);
            return within.isEmpty() ? null : within;
        }

        /**
         * Returns the name a client shows for the task: the readable one its start gave it, else
         * the name a command takes.
         *
         * @return The name to show; never the identity a call takes, which is {@link #name()}.
         */
        public String display() {
            return readable != null ? readable : commandName();
        }

        /**
         * Returns the name a person types into the next command: the one its start was given, else
         * its short name, else its container's.
         *
         * @return It, never the readable one, which no command takes.
         */
        public String commandName() {
            final String within = shortName();
            return named != null ? named : within != null ? within : name;
        }

        /**
         * Says whether the task's project file was verified, or needs no verifying.
         *
         * @return {@code false} where nothing verified it - its {@code commit} is empty - and
         *     {@code true} for the project {@code default}, which has no file to verify.
         */
        public boolean verified() {
            return TrustMark.verified(project, commit);
        }

        /**
         * Returns the task's visible mark for what it runs without a check.
         *
         * @return {@code unsigned}, {@code unverified}, both, or "" for a certified task of a
         *     verified project.
         */
        public String mark() {
            return TrustMark.of(certified, verified());
        }

        /**
         * Returns what is known of how the task is held.
         *
         * @return Its runtime, what it lacks and whether it counts as weaker.
         */
        public TaskProtection protection() {
            return new TaskProtection(runtime, lacks, weaker);
        }

        /**
         * Returns this task as plain values, for a caller that has to put it on a wire.
         *
         * @return The task, with {@code null} replaced by an empty string so the map is
         *     representable in every encoding a client might use.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("project", project == null ? "" : project);
            map.put("securityClass", securityClass == null ? "" : securityClass);
            // "" for a container created before the repository was labelled, which is a project's
            // own repository and the only one there was. An interface renders the empty string as
            // the project's own rather than as "unknown".
            map.put("repository", repository == null ? "" : repository);
            // What the task's configuration was verified at. "" when nothing verified it, which is
            // every task of a project this machine does not follow.
            map.put("commit", commit == null ? "" : commit);
            map.put("state", state);
            map.put("running", running);
            map.put("helpers", helpers);
            map.put("agent", agent == null ? "" : agent);
            map.put("provider", provider == null ? "" : provider);
            map.put("mode", mode == null ? "" : mode);
            map.put("prompt", prompt == null ? "" : prompt);
            map.put("branch", branch == null ? "" : branch);
            map.put("forgeBranch", forgeBranch == null ? "" : forgeBranch);
            map.put("certified", certified);
            map.put("certifiedUntil", certifiedUntil);
            map.put("certificateMeantToEnd", certificateMeantToEnd);
            // Beside certified, which it does not replace: false where nothing verified the
            // project's file, and true for the project default, which has none to verify.
            map.put("verified", verified());
            map.put("model", model);
            map.put("modelLabel", modelLabel);
            map.put("modelFrom", modelFrom);
            protection().into(map);
            // Absent where the start named none, as the contract has it.
            if (effort != null) {
                map.put("effort", effort);
            }
            if (viewOpen != null) {
                map.put("view", Map.of("open", viewOpen));
            }
            if (conversation != null) {
                map.put("conversation", conversation);
            }
            map.put("since", since);
            map.put("activity", activity.name());
            map.put("lastWrote", lastWrote);
            map.put("inboxWaiting", inboxWaiting);
            if (agentEnded != null) {
                final Map<String, Object> run = new LinkedHashMap<>(agentEnded.asMap());
                if (result != null) {
                    run.put("result", result.asMap());
                }
                map.put("agentEnded", run);
                if (agentEnded.endedBy() != null) {
                    map.put("endedBy", agentEnded.endedBy());
                }
            }
            // Absent where nothing is known, never empty, as the contract has it.
            if (!helpersEnded.isEmpty()) {
                map.put(
                        "helpersEnded",
                        helpersEnded.stream().map(HelperEndings.Ended::asMap).toList());
            }
            if (ended != null) {
                map.put("ended", ended.asMap());
            }
            if (result != null) {
                map.put("result", result.asMap());
            }
            map.put("waitingFor", waitingFor == null ? "" : waitingFor);
            map.put("clearance", clearance == null ? "" : clearance);
            // Beside the name, never instead of it: the name is what every other call takes and
            // what somebody types at the machine. Empty means the row shows its real name.
            map.put("label", label == null ? "" : label);
            // Whether this task's own work is waiting at the gate. Answered here rather than left
            // as a join: Task.name is a CONTAINER name and PendingPush.name is a TASK name, and
            // several containers over time share one ref - so nothing a client lined up could be
            // right for more than one of them.
            map.put("waiting", waiting);

            // Carried rather than left to the caller: 'name' is a container name, and the rule
            // relating the two belongs here. It changed in this release, which is exactly why an
            // interface must not cut a prefix off the name to get it.
            final String within =
                    logicalTask != null
                            ? logicalTask
                            : project == null
                                    ? ""
                                    : org.fuin.porelo.core.project.ContainerName.taskIn(
                                            project, name);
            map.put("task", within);
            map.put("short", within);
            map.put("named", named == null ? "" : named);
            map.put("display", display());

            // What Start would do to this task, answered before anybody presses it. A listed task
            // exists by definition, so CREATE cannot appear here. Worked out where the state
            // directory is at hand; PREDATES_RESTART comes from there.
            //
            // Two values this does NOT yet produce, and both are absences rather than oversights:
            //
            //   SUPERSEDED_NAME  a container from before one-container-per-task cannot be told
            //                    apart from a task whose name genuinely ends in digits, and
            //                    guessing would refuse to start a task that is perfectly fine.
            //   NEEDS_VAULT      nothing here knows whether the vault is locked, and asking per
            //                    row would make a listing of forty tasks forty questions.
            //
            // A client renders a value it does not know rather than failing on it, so both can
            // start appearing without breaking anything.
            map.put("startAction", startAction);
            map.put("startDetail", startDetail);

            // Whether it waits for a person, as its agent's own declaration reads its output.
            // Derived, and kept apart from 'activity' and 'waitingFor', which are what the runtime
            // and the clearance watcher observed: an interface renders these as a reading, never as
            // a fact.
            map.put("screen", derived.screen().name());
            map.put("screenWaitingFor", derived.waitingFor());
            map.put("screenUnproven", derived.unproven());
            map.put("lastMessage", derived.lastMessage());
            map.put("asked", derived.asked().name());
            map.put("askedFrom", derived.askedFrom());
            // The session the next start continues, so an interface can say so before it is
            // pressed.
            map.put("session", derived.session());
            // Whether the last start continued it, which the start's own line said and nothing
            // after it could ask.
            map.put("sessionContinued", derived.sessionContinued());
            // What it was given beyond its agent's own credential, by name and destination - never
            // a token.
            map.put("credentials", credentials);
            // Whom it acts as, for each of those a person granted: an audit fact, never the grant
            // itself.
            map.put("grants", grants);
            // The values it was started with, each with where it came from; fixed for its life.
            final Map<String, Object> given = new java.util.LinkedHashMap<>();
            parameters.forEach((name, one) -> given.put(name, one.asMap()));
            map.put("parameters", given);

            // The container this task is, so a record entry of a name another task carried before
            // can be told apart; "" for a task with none recorded.
            map.put("run", handIns.run());
            // The bytes one file handed to it may have, fixed when it started: a client refuses a
            // larger file before reading it.
            map.put("handInLimit", handIns.limit());
            // The same for a file taken out of it.
            map.put("takeOutLimit", takeOutLimit);
            // Left out where it cannot be told, which a client never takes for none.
            switch (hostDirectory) {
                case HostDirectories.Known.Mounted(String path, java.time.Instant accepted) ->
                        map.put(
                                "hostDirectory",
                                Map.of(
                                        "path",
                                        path,
                                        "place",
                                        HostDirectories.MOUNT,
                                        "accepted",
                                        accepted.toString()));
                case HostDirectories.Known.None none ->
                        map.put("hostDirectory", Map.of("path", ""));
                case HostDirectories.Known.Unknown unknown -> {}
            }
            // What is in /porelo/files now, as it was handed in by this run.
            map.put("files", handIns.files().stream().map(HandIns.HandedFile::asMap).toList());
            // What the builds of its pushes did, the newest push first: the verdict a person sees
            // without opening it.
            map.put("builds", builds.builds().stream().map(TaskBuilds.Seen::asMap).toList());
            // Which forge follows them, so an empty list reads as "no push yet" rather than as
            // "nothing follows".
            map.put("buildReader", builds.reader());
            // Why a named reader does not follow them; "" while it does.
            map.put("buildProblem", builds.problem());
            if (builds.credential() != null) {
                map.put("buildsCredential", builds.credential().asMap());
            }
            // Where each directory that is a repository of its own sends its changes.
            map.put("sources", sources.listed(Map.of(), Map.of()));

            map.put("phase", phase);
            return map;
        }

        /**
         * Returns a builder that demands every component in {@link Builder#REQUIRED} and gives the
         * others their defaults.
         *
         * @return An empty builder.
         */
        public static Builder builder() {
            return new Builder();
        }

        /**
         * Returns a builder holding every component of this one, the required ones counted as
         * given.
         *
         * @return A builder that builds an equal copy until a setter changes it.
         */
        public Builder toBuilder() {
            final Builder builder = new Builder();
            builder.name = name;
            builder.project = project;
            builder.securityClass = securityClass;
            builder.state = state;
            builder.running = running;
            builder.helpers = helpers;
            builder.agent = agent;
            builder.mode = mode;
            builder.prompt = prompt;
            builder.branch = branch;
            builder.since = since;
            builder.activity = activity;
            builder.waitingFor = waitingFor;
            builder.clearance = clearance;
            builder.label = label;
            builder.waiting = waiting;
            builder.startAction = startAction;
            builder.startDetail = startDetail;
            builder.repository = repository;
            builder.commit = commit;
            builder.derived = derived;
            builder.credentials = credentials;
            builder.grants = grants;
            builder.provider = provider;
            builder.agentEnded = agentEnded;
            builder.handIns = handIns;
            builder.takeOutLimit = takeOutLimit;
            builder.builds = builds;
            builder.sources = sources;
            builder.parameters = parameters;
            builder.phase = phase;
            builder.lastWrote = lastWrote;
            builder.inboxWaiting = inboxWaiting;
            builder.forgeBranch = forgeBranch;
            builder.certified = certified;
            builder.certifiedUntil = certifiedUntil;
            builder.model = model;
            builder.modelLabel = modelLabel;
            builder.modelFrom = modelFrom;
            builder.named = named;
            builder.logicalTask = logicalTask;
            builder.ended = ended;
            builder.result = result;
            builder.readOnly = readOnly;
            builder.runtime = runtime;
            builder.lacks = lacks;
            builder.weaker = weaker;
            builder.effort = effort;
            builder.conversation = conversation;
            builder.viewOpen = viewOpen;
            builder.helpersEnded = helpersEnded;
            builder.readable = readable;
            builder.certificateMeantToEnd = certificateMeantToEnd;
            builder.hostDirectory = hostDirectory;
            builder.supplied.addAll(Builder.REQUIRED);
            return builder;
        }

        /**
         * Builds a {@link Task}: the one way one is made apart from its canonical constructor. A
         * required component left out fails at {@link #build()}, naming it, never later as a value
         * nobody gave.
         */
        public static final class Builder {

            /**
             * The components a build demands; every other one has the default its field starts
             * with.
             */
            static final java.util.List<String> REQUIRED =
                    java.util.List.of(
                            "name",
                            "project",
                            "securityClass",
                            "state",
                            "running",
                            "helpers",
                            "agent",
                            "mode",
                            "prompt",
                            "branch",
                            "since",
                            "activity",
                            "waitingFor",
                            "clearance",
                            "label",
                            "waiting",
                            "startAction",
                            "startDetail");

            private final java.util.Set<String> supplied = new java.util.HashSet<>();

            private @Nullable String name;
            private @Nullable String project;
            private @Nullable String securityClass;
            private @Nullable String state;
            private boolean running;
            private long helpers;
            private @Nullable String agent;
            private @Nullable String mode;
            private @Nullable String prompt;
            private @Nullable String branch;
            private @Nullable String since;
            private @Nullable Activity activity;
            private @Nullable String waitingFor;
            private @Nullable String clearance;
            private @Nullable String label;
            private int waiting;
            private @Nullable String startAction;
            private @Nullable String startDetail;
            private @Nullable String repository;
            private @Nullable String commit;
            private AgentWaiting.Derived derived = AgentWaiting.Derived.NOTHING;
            private Map<String, String> credentials = Map.of();
            private Map<String, Map<String, String>> grants = Map.of();
            private @Nullable String provider;
            private AgentEnding.@Nullable Ended agentEnded;
            private HandIns.Summary handIns = HandIns.Summary.none();
            private long takeOutLimit = org.fuin.porelo.core.project.Limits.DEFAULT_TAKE_OUT;
            private TaskBuilds.View builds = TaskBuilds.View.none();
            private TaskSources sources = TaskSources.NONE;
            private Map<String, ParameterGiven> parameters = Map.of();
            private String phase = "";
            private String lastWrote = "";
            private int inboxWaiting;
            private @Nullable String forgeBranch;
            private boolean certified;
            private String certifiedUntil = "";
            private String model = "";
            private String modelLabel = "";
            private String modelFrom = "";
            private @Nullable String named;
            private @Nullable String logicalTask;
            private @Nullable Ended ended;
            private TaskResult.@Nullable Taken result;
            private boolean readOnly;
            private @Nullable String runtime;
            private @Nullable List<String> lacks;
            // A task nothing was said of is never shown as an ordinary one.
            private boolean weaker = true;
            private @Nullable String effort;
            private @Nullable String conversation;

            private @Nullable Boolean viewOpen;
            private List<HelperEndings.Ended> helpersEnded = List.of();
            private @Nullable String readable;
            private boolean certificateMeantToEnd;
            private HostDirectories.Known hostDirectory = new HostDirectories.Known.Unknown();

            private Builder() {}

            /**
             * Sets {@code name}.
             *
             * @param value Container name, which is what every other command takes.
             * @return This builder.
             */
            public Builder name(final String value) {
                this.name = java.util.Objects.requireNonNull(value, "name");
                supplied.add("name");
                return this;
            }

            /**
             * Sets {@code project}.
             *
             * @param value Project the task belongs to, or {@code null} when nothing recorded it.
             * @return This builder.
             */
            public Builder project(final @Nullable String value) {
                this.project = value;
                supplied.add("project");
                return this;
            }

            /**
             * Sets {@code securityClass}.
             *
             * @param value The project's class, or {@code null} when nothing recorded it.
             * @return This builder.
             */
            public Builder securityClass(final @Nullable String value) {
                this.securityClass = value;
                supplied.add("securityClass");
                return this;
            }

            /**
             * Sets {@code state}.
             *
             * @param value {@code done} for declared completion at rest or stopped; otherwise the
             *     runtime's words.
             * @return This builder.
             */
            public Builder state(final String value) {
                this.state = java.util.Objects.requireNonNull(value, "state");
                supplied.add("state");
                return this;
            }

            /**
             * Sets {@code running}.
             *
             * @param value Whether the runtime says it is up.
             * @return This builder.
             */
            public Builder running(final boolean value) {
                this.running = value;
                supplied.add("running");
                return this;
            }

            /**
             * Sets {@code helpers}.
             *
             * @param value How many recorded helper processes are alive.
             * @return This builder.
             */
            public Builder helpers(final long value) {
                this.helpers = value;
                supplied.add("helpers");
                return this;
            }

            /**
             * Sets {@code agent}.
             *
             * @param value Agent running in it, or {@code null} when it has none or nothing
             *     recorded one.
             * @return This builder.
             */
            public Builder agent(final @Nullable String value) {
                this.agent = value;
                supplied.add("agent");
                return this;
            }

            /**
             * Sets {@code mode}.
             *
             * @param value How somebody is meant to be involved, or {@code null} when nothing
             *     recorded it.
             * @return This builder.
             */
            public Builder mode(final @Nullable String value) {
                this.mode = value;
                supplied.add("mode");
                return this;
            }

            /**
             * Sets {@code prompt}.
             *
             * @param value What an unattended task was asked to do, or an attended task's first
             *     turn, or {@code null}.
             * @return This builder.
             */
            public Builder prompt(final @Nullable String value) {
                this.prompt = value;
                supplied.add("prompt");
                return this;
            }

            /**
             * Sets {@code branch}.
             *
             * @param value Ref its work goes to, or {@code null} when it has no gate.
             * @return This builder.
             */
            public Builder branch(final @Nullable String value) {
                this.branch = value;
                supplied.add("branch");
                return this;
            }

            /**
             * Sets {@code since}.
             *
             * @param value When its container's current state began, ISO-8601, or empty when the
             *     runtime cannot say.
             * @return This builder.
             */
            public Builder since(final String value) {
                this.since = java.util.Objects.requireNonNull(value, "since");
                supplied.add("since");
                return this;
            }

            /**
             * Sets {@code activity}.
             *
             * @param value What the work is doing, as against what the container is doing.
             * @return This builder.
             */
            public Builder activity(final Activity value) {
                this.activity = java.util.Objects.requireNonNull(value, "activity");
                supplied.add("activity");
                return this;
            }

            /**
             * Sets {@code waitingFor}.
             *
             * @param value What it is waiting to be told, when it is waiting.
             * @return This builder.
             */
            public Builder waitingFor(final @Nullable String value) {
                this.waitingFor = value;
                supplied.add("waitingFor");
                return this;
            }

            /**
             * Sets {@code clearance}.
             *
             * @param value What it does with a blocked connection, or {@code null} when nothing
             *     recorded it. {@code off} means nobody is asked and what nobody allowed stays
             *     blocked, which is the one state that has to be visible wherever the task is
             *     listed.
             * @return This builder.
             */
            public Builder clearance(final @Nullable String value) {
                this.clearance = value;
                supplied.add("clearance");
                return this;
            }

            /**
             * Sets {@code label}.
             *
             * @param value A caption somebody gave it, or {@code null}.
             * @return This builder.
             */
            public Builder label(final @Nullable String value) {
                this.label = value;
                supplied.add("label");
                return this;
            }

            /**
             * Sets {@code waiting}.
             *
             * @param value 1 when its own work is waiting at the gate, 0 otherwise.
             * @return This builder.
             */
            public Builder waiting(final int value) {
                this.waiting = value;
                supplied.add("waiting");
                return this;
            }

            /**
             * Sets {@code startAction}.
             *
             * @param value What Start would do to it: RUNNING, RESUME or PREDATES_RESTART.
             * @return This builder.
             */
            public Builder startAction(final String value) {
                this.startAction = java.util.Objects.requireNonNull(value, "startAction");
                supplied.add("startAction");
                return this;
            }

            /**
             * Sets {@code startDetail}.
             *
             * @param value Why, when startAction is a refusal; empty otherwise.
             * @return This builder.
             */
            public Builder startDetail(final String value) {
                this.startDetail = java.util.Objects.requireNonNull(value, "startDetail");
                supplied.add("startDetail");
                return this;
            }

            /**
             * Sets {@code repository}. Defaults to {@code null}.
             *
             * @param value The repository it works on, or {@code null}.
             * @return This builder.
             */
            public Builder repository(final @Nullable String value) {
                this.repository = value;
                supplied.add("repository");
                return this;
            }

            /**
             * Sets {@code commit}. Defaults to {@code null}.
             *
             * @param value What its configuration was verified at, or {@code null}.
             * @return This builder.
             */
            public Builder commit(final @Nullable String value) {
                this.commit = value;
                supplied.add("commit");
                return this;
            }

            /**
             * Sets {@code derived}. Defaults to {@code AgentWaiting.Derived.NOTHING}.
             *
             * @param value Whether it waits for a person, derived from its agent's own declaration
             *     - never observed.
             * @return This builder.
             */
            public Builder derived(final AgentWaiting.Derived value) {
                this.derived = java.util.Objects.requireNonNull(value, "derived");
                supplied.add("derived");
                return this;
            }

            /**
             * Sets {@code credentials}. Defaults to {@code Map.of()}.
             *
             * @param value What it was given beyond its agent's own credential: entry to
             *     destination.
             * @return This builder.
             */
            public Builder credentials(final Map<String, String> value) {
                this.credentials = java.util.Objects.requireNonNull(value, "credentials");
                supplied.add("credentials");
                return this;
            }

            /**
             * Sets {@code grants}. Defaults to {@code Map.of()}.
             *
             * @param value For each credential a person granted: {@code grantedBy} and {@code
             *     grantedAt}.
             * @return This builder.
             */
            public Builder grants(final Map<String, Map<String, String>> value) {
                this.grants = java.util.Objects.requireNonNull(value, "grants");
                supplied.add("grants");
                return this;
            }

            /**
             * Sets {@code provider}. Defaults to {@code null}.
             *
             * @param value The value of {@code provider}.
             * @return This builder.
             */
            public Builder provider(final @Nullable String value) {
                this.provider = value;
                supplied.add("provider");
                return this;
            }

            /**
             * Sets {@code agentEnded}. Defaults to {@code null}.
             *
             * @param value The value of {@code agentEnded}.
             * @return This builder.
             */
            public Builder agentEnded(final AgentEnding.@Nullable Ended value) {
                this.agentEnded = value;
                supplied.add("agentEnded");
                return this;
            }

            /**
             * Sets {@code handIns}. Defaults to {@code HandIns.Summary.none()}.
             *
             * @param value The value of {@code handIns}.
             * @return This builder.
             */
            public Builder handIns(final HandIns.Summary value) {
                this.handIns = java.util.Objects.requireNonNull(value, "handIns");
                supplied.add("handIns");
                return this;
            }

            /**
             * Sets {@code takeOutLimit}. Defaults to what a project that sets none gets.
             *
             * @param value The value of {@code takeOutLimit}.
             * @return This builder.
             */
            public Builder takeOutLimit(final long value) {
                this.takeOutLimit = value;
                supplied.add("takeOutLimit");
                return this;
            }

            /**
             * Sets {@code builds}. Defaults to {@code TaskBuilds.View.none()}.
             *
             * @param value Which reader follows the builds of its pushes, and what they did, the
             *     newest push first.
             * @return This builder.
             */
            public Builder builds(final TaskBuilds.View value) {
                this.builds = java.util.Objects.requireNonNull(value, "builds");
                supplied.add("builds");
                return this;
            }

            /**
             * Sets {@code sources}. Defaults to {@code TaskSources.NONE}.
             *
             * @param value The source repositories it works on.
             * @return This builder.
             */
            public Builder sources(final TaskSources value) {
                this.sources = java.util.Objects.requireNonNull(value, "sources");
                supplied.add("sources");
                return this;
            }

            /**
             * Sets {@code parameters}. Defaults to {@code Map.of()}.
             *
             * @param value The value of {@code parameters}.
             * @return This builder.
             */
            public Builder parameters(final Map<String, ParameterGiven> value) {
                this.parameters = java.util.Objects.requireNonNull(value, "parameters");
                supplied.add("parameters");
                return this;
            }

            /**
             * Sets {@code phase}. Defaults to the empty string.
             *
             * @param value The current start step's text, or empty when no start is active.
             * @return This builder.
             */
            public Builder phase(final String value) {
                this.phase = java.util.Objects.requireNonNull(value, "phase");
                supplied.add("phase");
                return this;
            }

            /**
             * Sets {@code lastWrote}. Defaults to the empty string.
             *
             * @param value Last modification time of the agent's log, ISO-8601, or "".
             * @return This builder.
             */
            public Builder lastWrote(final String value) {
                this.lastWrote = java.util.Objects.requireNonNull(value, "lastWrote");
                supplied.add("lastWrote");
                return this;
            }

            /**
             * Sets {@code inboxWaiting}. Defaults to {@code 0}.
             *
             * @param value New messages waiting in the host-side inbox, including for a stopped
             *     task.
             * @return This builder.
             */
            public Builder inboxWaiting(final int value) {
                this.inboxWaiting = value;
                supplied.add("inboxWaiting");
                return this;
            }

            /**
             * Sets {@code forgeBranch}. Defaults to {@code null}.
             *
             * @param value The branch its work carries beyond the gate, as its start settled it, or
             *     {@code null} when it has no gate.
             * @return This builder.
             */
            public Builder forgeBranch(final @Nullable String value) {
                this.forgeBranch = value;
                supplied.add("forgeBranch");
                return this;
            }

            /**
             * Sets {@code certified}. Defaults to {@code false}.
             *
             * @param value Whether its commits are signed by its own key, certified at its start,
             *     and judged at its gate.
             * @return This builder.
             */
            public Builder certified(final boolean value) {
                this.certified = value;
                supplied.add("certified");
                return this;
            }

            /**
             * Sets {@code certifiedUntil}. Defaults to the empty string.
             *
             * @param value When its current certificate ends, or {@code ""} when it has none.
             * @return This builder.
             */
            public Builder certifiedUntil(final String value) {
                this.certifiedUntil = java.util.Objects.requireNonNull(value, "certifiedUntil");
                supplied.add("certifiedUntil");
                return this;
            }

            /**
             * Sets {@code model}. Defaults to the empty string.
             *
             * @param value The model its agent runs on, or {@code ""} for the agent's own default.
             * @return This builder.
             */
            public Builder model(final String value) {
                this.model = java.util.Objects.requireNonNull(value, "model");
                supplied.add("model");
                return this;
            }

            /**
             * Sets {@code modelLabel}. Defaults to the empty string.
             *
             * @param value What a person is shown for it, or {@code ""}.
             * @return This builder.
             */
            public Builder modelLabel(final String value) {
                this.modelLabel = java.util.Objects.requireNonNull(value, "modelLabel");
                supplied.add("modelLabel");
                return this;
            }

            /**
             * Sets {@code modelFrom}. Defaults to the empty string.
             *
             * @param value Where it was settled from: {@code start}, {@code repository}, {@code
             *     project} or {@code agent}; {@code ""} when nothing recorded the task.
             * @return This builder.
             */
            public Builder modelFrom(final String value) {
                this.modelFrom = java.util.Objects.requireNonNull(value, "modelFrom");
                supplied.add("modelFrom");
                return this;
            }

            /**
             * Sets {@code readable}. Defaults to {@code null}.
             *
             * @param value The name its start gave it for a person, or {@code null}.
             * @return This builder.
             */
            public Builder readable(final @Nullable String value) {
                this.readable = value;
                supplied.add("readable");
                return this;
            }

            /**
             * Sets {@code hostDirectory}. Defaults to not known.
             *
             * @param value The value of {@code hostDirectory}.
             * @return This builder.
             */
            public Builder hostDirectory(final HostDirectories.Known value) {
                this.hostDirectory = java.util.Objects.requireNonNull(value, "hostDirectory");
                supplied.add("hostDirectory");
                return this;
            }

            /**
             * Sets {@code certificateMeantToEnd}. Defaults to {@code false}.
             *
             * @param value Whether its current certificate is meant to end.
             * @return This builder.
             */
            public Builder certificateMeantToEnd(final boolean value) {
                this.certificateMeantToEnd = value;
                supplied.add("certificateMeantToEnd");
                return this;
            }

            /**
             * Sets {@code named}. Defaults to {@code null}.
             *
             * @param value The name its start was given, or {@code null} when it took its
             *     repository's.
             * @return This builder.
             */
            public Builder named(final @Nullable String value) {
                this.named = value;
                supplied.add("named");
                return this;
            }

            /**
             * Sets {@code logicalTask}. Defaults to {@code null}.
             *
             * @param value Logical task for display, empty when unknown or contradictory, or {@code
             *     null} for a legacy snapshot.
             * @return This builder.
             */
            public Builder logicalTask(final @Nullable String value) {
                this.logicalTask = value;
                supplied.add("logicalTask");
                return this;
            }

            /**
             * Sets {@code ended}. Defaults to {@code null}.
             *
             * @param value How the work ended, or {@code null} when nothing declared or derived it.
             * @return This builder.
             */
            public Builder ended(final @Nullable Ended value) {
                this.ended = value;
                supplied.add("ended");
                return this;
            }

            /**
             * Sets {@code result}. Defaults to {@code null}.
             *
             * @param value What was taken of the file it hands back, or {@code null} when nothing
             *     was.
             * @return This builder.
             */
            public Builder result(final TaskResult.@Nullable Taken value) {
                this.result = value;
                supplied.add("result");
                return this;
            }

            /**
             * Sets {@code readOnly}. Defaults to {@code false}.
             *
             * @param value Whether it only reads: made read only on its repository, or to read
             *     every repository of its project.
             * @return This builder.
             */
            public Builder readOnly(final boolean value) {
                this.readOnly = value;
                supplied.add("readOnly");
                return this;
            }

            /**
             * Sets {@code runtime}. Defaults to {@code null}.
             *
             * @param value The word of what its container runs under, or {@code null} when nothing
             *     recorded it.
             * @return This builder.
             */
            public Builder runtime(final @Nullable String value) {
                this.runtime = value;
                supplied.add("runtime");
                return this;
            }

            /**
             * Sets {@code lacks}. Defaults to {@code null}.
             *
             * @param value The protections it does not have, or {@code null} when nothing is known.
             * @return This builder.
             */
            public Builder lacks(final @Nullable List<String> value) {
                this.lacks = value == null ? null : List.copyOf(value);
                supplied.add("lacks");
                return this;
            }

            /**
             * Sets {@code weaker}. Defaults to {@code true}.
             *
             * @param value Whether it counts as weaker.
             * @return This builder.
             */
            public Builder weaker(final boolean value) {
                this.weaker = value;
                supplied.add("weaker");
                return this;
            }

            /**
             * Sets {@code effort}. Defaults to {@code null}.
             *
             * @param value The reasoning effort its agent was started with, or {@code null} when
             *     its start named none.
             * @return This builder.
             */
            public Builder effort(final @Nullable String value) {
                this.effort = value;
                supplied.add("effort");
                return this;
            }

            /**
             * Sets {@code viewOpen}. Defaults to {@code null}.
             *
             * @param value Whether a view of its virtual screen is open, or {@code null} for a task
             *     without a screen.
             * @return This builder.
             */
            public Builder viewOpen(final @Nullable Boolean value) {
                this.viewOpen = value;
                supplied.add("viewOpen");
                return this;
            }

            /**
             * Sets {@code conversation}. Defaults to {@code null}.
             *
             * @param value The conversation of its project it takes part in, or {@code null} for a
             *     task that takes part in none.
             * @return This builder.
             */
            public Builder conversation(final @Nullable String value) {
                this.conversation = value;
                supplied.add("conversation");
                return this;
            }

            /**
             * Sets {@code helpersEnded}. Defaults to none.
             *
             * @param value The helpers that memory ended and that do not run again.
             * @return This builder.
             */
            public Builder helpersEnded(final List<HelperEndings.Ended> value) {
                this.helpersEnded =
                        List.copyOf(java.util.Objects.requireNonNull(value, "helpersEnded"));
                supplied.add("helpersEnded");
                return this;
            }

            /**
             * Builds the TaskInventory.Task.
             *
             * @return The TaskInventory.Task.
             * @throws IllegalStateException When a required component was not given.
             */
            public Task build() {
                final java.util.List<String> missing =
                        REQUIRED.stream().filter(each -> !supplied.contains(each)).toList();
                if (!missing.isEmpty()) {
                    throw new IllegalStateException(
                            "TaskInventory.Task is missing: " + String.join(", ", missing));
                }
                return new Task(
                        java.util.Objects.requireNonNull(name, "name"),
                        project,
                        securityClass,
                        java.util.Objects.requireNonNull(state, "state"),
                        running,
                        helpers,
                        agent,
                        mode,
                        prompt,
                        branch,
                        java.util.Objects.requireNonNull(since, "since"),
                        java.util.Objects.requireNonNull(activity, "activity"),
                        waitingFor,
                        clearance,
                        label,
                        waiting,
                        java.util.Objects.requireNonNull(startAction, "startAction"),
                        java.util.Objects.requireNonNull(startDetail, "startDetail"),
                        repository,
                        commit,
                        derived,
                        credentials,
                        grants,
                        provider,
                        agentEnded,
                        handIns,
                        takeOutLimit,
                        builds,
                        sources,
                        parameters,
                        phase,
                        lastWrote,
                        inboxWaiting,
                        forgeBranch,
                        certified,
                        certifiedUntil,
                        model,
                        modelLabel,
                        modelFrom,
                        named,
                        logicalTask,
                        ended,
                        result,
                        readOnly,
                        runtime,
                        lacks,
                        weaker,
                        effort,
                        conversation,
                        viewOpen,
                        helpersEnded,
                        readable,
                        certificateMeantToEnd,
                        hostDirectory);
            }
        }
    }

    /**
     * What the work in a task is doing, as against what its container is doing.
     *
     * <p>{@code running} answers the container's question. This answers the one an operator
     * actually has, and the two are not the same: a task blocked on a question nobody saw and a
     * task grinding through a build are both running.
     */
    public enum Activity {

        /** Its agent declared completion, and its container is stopped or its activity was idle. */
        DONE,

        /** Its container is not up. Stopped, finished or dead - all three are gone. */
        DEAD,

        /** Waiting for a person to answer something. Said by the thing that asked, not guessed. */
        WAITING,

        /**
         * Producing output, or attached with an agent whose screen, read by its own declaration of
         * rest, shows it not at rest.
         */
        WORKING,

        /** Up, producing nothing, and not waiting for anybody as far as anything can tell. */
        IDLE,

        /**
         * Up and attached, and its agent's screen shows it at rest at its prompt, as its own
         * declaration reads it, on two looks apart.
         *
         * <p>Not idle: idle is inferred from a log that stayed quiet, this is what the agent
         * declares its rest looks like.
         */
        AT_REST,

        /**
         * Up, and its agent's run has ended - finished, or stopped by an error its agent read from
         * its own output.
         *
         * <p>Neither working nor idle: a run that ended on a provider's refusal said "idle", then
         * "working", while nothing would happen any more.
         */
        ENDED,

        /**
         * Up, and nothing here can see what it is doing.
         *
         * <p>A task somebody attached a terminal to writes its work to that terminal, not to a file
         * this can read. Reported as its own value rather than as idle: a state that is silently
         * wrong is worse than one that says it does not know.
         */
        UNKNOWN
    }

    /** How long a task's own log may be quiet before the work is called idle rather than busy. */
    private static final java.time.Duration QUIET = java.time.Duration.ofSeconds(60);

    /**
     * What a task the machine's restart took down says beside {@code RESUME}: not a refusal, but
     * the reason it is down, which a person should not have to read out of a boot log.
     */
    public static final String RESTARTED =
            "the machine restarted; starting it brings it back whole";

    /**
     * What an unattended task the machine's restart took down says beside {@code RESUME} instead of
     * {@link #RESTARTED}: a run nobody watches is never started again on its own, so it stays
     * stopped, and its next start continues its conversation.
     */
    public static final String INTERRUPTED =
            "the machine's restart interrupted its run; it stays stopped with its"
                    + " session kept, and its next start continues it";

    /** Reads claims whose containers have been removed outside Porelo. */
    @FunctionalInterface
    public interface GoneTasks {
        /** Returns each missing container's recorded owner. */
        Map<String, TaskReservations.Owner> read() throws java.io.IOException;
    }

    /** The paths and readers used by a task listing, independent of its composition. */
    public record Parts(
            java.util.function.Supplier<PoreloPaths> paths,
            CommandRunner runner,
            Supplier<List<ContainerSummary>> tasks,
            Supplier<List<String>> containers,
            GoneTasks gone,
            BooleanSupplier vaultLocked,
            Predicate<String> saved,
            Function<String, HandIns.Summary> handIns,
            Function<ContainerSummary, TaskIdentities.Result> identities,
            Function<String, @Nullable Path> projectFile,
            BiFunction<String, @Nullable String, Path> mirror,
            Supplier<ProjectReader> projectReader) {

        /** Requires each dependency at the composition boundary without reading it. */
        public Parts {
            java.util.Objects.requireNonNull(paths, "paths");
            java.util.Objects.requireNonNull(runner, "runner");
            java.util.Objects.requireNonNull(tasks, "tasks");
            java.util.Objects.requireNonNull(containers, "containers");
            java.util.Objects.requireNonNull(gone, "gone");
            java.util.Objects.requireNonNull(vaultLocked, "vaultLocked");
            java.util.Objects.requireNonNull(saved, "saved");
            java.util.Objects.requireNonNull(handIns, "handIns");
            java.util.Objects.requireNonNull(identities, "identities");
            java.util.Objects.requireNonNull(projectFile, "projectFile");
            java.util.Objects.requireNonNull(mirror, "mirror");
            java.util.Objects.requireNonNull(projectReader, "projectReader");
        }

        /** Composes a listing's dependencies without reading the runtime or opening a vault. */
        public static Parts of(final PoreloContext context) {
            final java.util.function.Supplier<PoreloPaths> paths = context::paths;
            final ProjectSource.Parts source = ProjectSource.Parts.of(context);
            final TaskState state = new TaskState(paths);
            return new Parts(
                    paths,
                    context.runner(),
                    () -> context.containers().poreloTasks(),
                    () -> context.containers().poreloContainers(),
                    () -> new TaskReservations(context).goneTasks(),
                    () ->
                            new org.fuin.porelo.vault.VaultFile(paths.get().vault().vaultFile())
                                            .exists()
                                    && context.opener().isEmpty(),
                    state::saved,
                    container -> new HandIns(HandIns.Parts.of(context)).summary(container),
                    summary -> new TaskIdentities(context).read(summary),
                    project -> ProjectSource.resolve(source, project).file(),
                    (project, repository) -> GateSupport.mirror(paths.get(), project, repository),
                    context::projectReader);
        }
    }

    private final Parts parts;

    private final StartStepFile startSteps =
            new StartStepFile(ProgramLog.writer("the step of a start could not be recorded"));

    private final @Nullable AgentWaiting agentWaiting;

    private final @Nullable AgentEnding ending;

    /** The record write time last read per task: a record holds every tool call, a list polls. */
    private final Map<String, RecordRead> recordReads =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** A record's write time, and what its file was when it was read. */
    private record RecordRead(Object stamp, String updatedAt) {}

    /**
     * Constructor for a listing that derives nothing about waiting for a person.
     *
     * <p>What most callers want: deriving starts the installed agents and reads screens, and a
     * command that only needs names and states must not pay for that.
     *
     * @param context Where podman and the paths come from.
     */
    public TaskInventory(PoreloContext context) {
        this(Parts.of(context));
    }

    /** Creates a listing that derives no agent state from the supplied readers. */
    public TaskInventory(final Parts parts) {
        this(parts, null, null);
    }

    /**
     * Constructor for a listing that says whether each task waits for a person.
     *
     * <p>Keep it for as long as the listing is read again - a watch - so what it derives is read at
     * the pace that is cheap rather than on every call.
     *
     * @param context Where podman and the paths come from.
     * @return The inventory.
     */
    public static TaskInventory deriving(PoreloContext context) {
        return new TaskInventory(
                Parts.of(context),
                new AgentWaiting(AgentWaiting.Parts.of(context), java.time.Clock.systemUTC()),
                AgentEnding.of(context));
    }

    /**
     * Constructor for a command asked once, such as {@code task status}: as {@link #deriving}, and
     * an attached agent's screen first seen at rest is looked at again after {@link Rest#LOOK},
     * since there is no earlier read to hold it against.
     *
     * @param context Where podman and the paths come from.
     * @return The inventory.
     */
    public static TaskInventory derivingOnce(PoreloContext context) {
        return new TaskInventory(
                Parts.of(context),
                AgentWaiting.lookingTwice(
                        AgentWaiting.Parts.of(context), java.time.Clock.systemUTC()),
                AgentEnding.once(context));
    }

    /**
     * Constructor with the reader of what an agent waits for.
     *
     * @param context Where podman and the paths come from.
     * @param agentWaiting What derives whether a task waits for a person, or {@code null} for
     *     nothing.
     */
    public TaskInventory(PoreloContext context, @Nullable AgentWaiting agentWaiting) {
        this(Parts.of(context), agentWaiting, null);
    }

    /** Creates a listing with the supplied reader of whether an agent waits for a person. */
    public TaskInventory(final Parts parts, final @Nullable AgentWaiting agentWaiting) {
        this(parts, agentWaiting, null);
    }

    /**
     * Constructor with the readers of what an agent waits for and of how its run ended.
     *
     * @param context Where podman and the paths come from.
     * @param agentWaiting What derives whether a task waits for a person, or {@code null} for
     *     nothing.
     * @param ending What reads how a task's agent ended, or {@code null} for nothing.
     */
    public TaskInventory(
            PoreloContext context,
            @Nullable AgentWaiting agentWaiting,
            @Nullable AgentEnding ending) {
        this(Parts.of(context), agentWaiting, ending);
    }

    /** Creates a listing with explicit readers of agent waiting and run endings. */
    public TaskInventory(
            final Parts parts,
            final @Nullable AgentWaiting agentWaiting,
            final @Nullable AgentEnding ending) {
        this.parts = parts;
        this.agentWaiting = agentWaiting;
        this.ending = ending;
    }

    /**
     * Returns the project a task records on its container.
     *
     * <p>What a command about one task defaults to when no project is named: asking for it again
     * would be asking somebody to repeat what the machine already knows.
     *
     * @param container The task's container name.
     * @return The project, or {@code null} when there is no such task or it records none.
     */
    public @Nullable String projectOf(String container) {
        return tasks().stream()
                .filter(task -> task.name().equals(container))
                .map(Task::project)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the containers named like a task that are not one: no container id Porelo recorded
     * when it made them - made before it recorded one, or by something else. Nothing of Porelo's
     * acts on them, and they are never adopted; they are named so that "no tasks" does not hide a
     * container whose removal removes what is in it.
     *
     * @param listed The tasks there are.
     * @return Their names, in the runtime's order.
     */
    public List<String> unrecognized(final List<Task> listed) {
        final java.util.Set<String> names =
                listed.stream().map(Task::name).collect(java.util.stream.Collectors.toSet());
        return parts.containers().get().stream()
                .map(name -> name.split("\t", 2)[0])
                .filter(org.fuin.porelo.core.project.ContainerName::isTask)
                .filter(name -> !names.contains(name))
                .distinct()
                .toList();
    }

    /**
     * A task whose container was removed outside Porelo while Porelo keeps its record.
     *
     * @param container Its actual name.
     * @param project Its project.
     * @param task Its name in the project.
     */
    public record Gone(String container, String project, String task) {}

    /**
     * Returns the tasks whose container was removed outside Porelo: their name stays taken until
     * {@code porelo task remove} clears their record, so the list names them.
     *
     * @return One each, in the order their claims are read.
     */
    public List<Gone> gone() {
        try {
            return parts.gone().read().entrySet().stream()
                    .map(
                            entry ->
                                    new Gone(
                                            entry.getKey(),
                                            entry.getValue().project(),
                                            entry.getValue().task()))
                    .toList();
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(
                    "Cannot read the task records: " + ex.getMessage(), ex);
        }
    }

    /**
     * Says what a task whose container was removed outside Porelo is, under the list.
     *
     * @param gone The task.
     * @return One line, without the {@code porelo: } prefix.
     */
    public static String goneNote(final Gone gone) {
        return "task "
                + gone.task()
                + " of project "
                + gone.project()
                + ": its container was removed outside Porelo, and Porelo still keeps its record;"
                + " 'porelo task remove "
                + gone.container()
                + "' clears it";
    }

    /**
     * Says what a container named like a task with no recorded id is, where a command was asked
     * about it.
     *
     * @param name The container.
     * @return One line, without the {@code porelo: } prefix.
     */
    public static String unrecognizedNote(final String name) {
        return name
                + " is named like a task, but Porelo holds no container id for it (made before it recorded one,"
                + " or by something else), so nothing of Porelo's acts on it; removing it removes what is in it,"
                + " and 'podman cp' saves its workspace first";
    }

    /**
     * Returns tasks as a client is sent them.
     *
     * @param tasks The tasks, as {@link #tasks()} found them.
     * @return One row each, in the same order.
     */
    public List<Map<String, Object>> rows(List<Task> tasks) {
        return rows(tasks, ProgramLog.lines("", "the hold journal of a task cannot be read"));
    }

    /**
     * Returns tasks as a client is sent them, telling a log of each task whose hold journal cannot
     * be read; that task's row has no {@code held}, and the others are listed all the same.
     *
     * @param tasks The tasks, as {@link #tasks()} found them.
     * @param unreadable Told one line for each task whose hold journal cannot be read: the task and
     *     why.
     * @return One row each, in the same order.
     */
    public List<Map<String, Object>> rows(
            List<Task> tasks, java.util.function.Consumer<String> unreadable) {
        final TaskReports reports = new TaskReports(parts.paths().get());
        final HoldJournal holds = new HoldJournal(parts.paths().get().gate().reviewHolds());
        return tasks.stream()
                .map(task -> row(task, reports.last(task.name()), holds, unreadable))
                .toList();
    }

    /**
     * Counts a task's held items, or tells the log why its journal cannot be read.
     *
     * @param holds The hold store.
     * @param task The task's container name.
     * @param unreadable Told the task and why, when its journal cannot be read.
     * @return The count; {@code null} when the journal cannot be read.
     */
    public static @Nullable Integer held(
            ReviewHolds holds, String task, java.util.function.Consumer<String> unreadable) {
        try {
            return holds.count(task);
        } catch (java.io.UncheckedIOException
                | IllegalStateException
                | IllegalArgumentException ex) {
            unreadable.accept(
                    "the hold journal of task " + task + " cannot be read: " + ex.getMessage());
            return null;
        }
    }

    /** The mark of a task's held items; {@code null} for a journal that stopped being readable. */
    private static @Nullable String heldRevision(final HoldJournal holds, final String task) {
        try {
            return holds.revision(task);
        } catch (java.io.UncheckedIOException
                | IllegalStateException
                | IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Returns one task as a client is sent it: its own fields, where its work landed, its run's
     * role and place, and how many of its items are held, absent while its hold journal cannot be
     * read.
     *
     * <p>Where work landed is the gate's, not the container's, so it is read from the project's
     * mirror here rather than carried on the task: {@code []} while the work waits, for a task that
     * records no project, and for one that never landed anything.
     *
     * @param task The task.
     * @return Its row.
     */
    public Map<String, Object> row(Task task) {
        return rows(List.of(task)).getFirst();
    }

    /** The checkout Porelo made for a task, or none where its record does not read. */
    private MadeCheckouts.@Nullable Made made(
            final String project, final @Nullable String repository) {
        if (repository == null) {
            return null;
        }
        try {
            return new MadeCheckouts(() -> parts.paths().get().projects()).of(project, repository);
        } catch (final org.fuin.porelo.core.project.ProjectException
                | java.io.UncheckedIOException ex) {
            return null;
        }
    }

    /**
     * The class its project has now, or its start chose in {@code default}, which is what starts a
     * helper, or {@code null}.
     */
    private org.fuin.porelo.core.project.@Nullable SecurityClass classNow(
            final @Nullable String project, final String container) {
        final org.fuin.porelo.core.project.Project named = projectNow(project);
        try {
            return named == null
                    ? null
                    : WorkTarget.classedOf(parts.paths().get(), named, container).securityClass();
        } catch (final org.fuin.porelo.core.project.ProjectException
                | java.io.UncheckedIOException ex) {
            return null;
        }
    }

    /**
     * Returns what is known of the builds of each source, with why nothing follows those of one it
     * was released to: its helper did not start, or has ended while the task runs.
     */
    private Map<String, TaskBuilds.SourceView> sourceBuilds(
            final String container,
            final boolean running,
            final TaskSources sources,
            final Map<String, SourceReleases.Push> pushes) {
        final TaskBuilds builds = new TaskBuilds(parts.paths().get().tasks());
        final Path state = parts.paths().get().tasks().containerState(container);
        final Map<String, TaskBuilds.SourceView> views = new LinkedHashMap<>();
        for (final TaskSources.Source source : sources.all()) {
            final TaskBuilds.SourceView view = builds.source(container, source.directory());
            final SourceReleases.Push push = pushes.get(source.directory());
            final boolean expected =
                    running && push != null && push.held() && view.problem().isEmpty();
            views.put(
                    source.directory(),
                    expected
                                    && org.fuin.porelo.wire.HelperPid.verified(
                                                    state.resolve(
                                                            SourceBuilds.helper(sources, source)
                                                                    + ".pid"))
                                            .isEmpty()
                            ? new TaskBuilds.SourceView(
                                    view.reader(),
                                    "the helper that follows its builds is not running; the task's"
                                            + " next push or start brings it back",
                                    false,
                                    view.builds(),
                                    null)
                            : view);
        }
        return views;
    }

    /**
     * Returns the verdict of the newest commit of the checkout's own repository, "" while it has
     * none, or {@code null} where no helper follows its builds.
     */
    private @Nullable String ownVerdict(final Task task, final String within) {
        final TaskPaths tasks = parts.paths().get().tasks();
        final Path live = tasks.containerState(task.name());
        final boolean helped =
                TaskHelpers.readFrom(Files.isDirectory(live) ? live : tasks.taskRecord(task.name()))
                        .helpers()
                        .stream()
                        .anyMatch(helper -> TaskBuilds.HELPER.equals(helper.name()));
        if (!helped) {
            return null;
        }
        final List<TaskBuilds.Seen> builds = task.builds().builds();
        final String branch = task.sources().all().getFirst().branch();
        return landed(task.project(), task.repository(), within).stream()
                .filter(each -> branch.equals(each.get("branch")))
                .map(each -> SourceBuilds.verdict(builds, String.valueOf(each.get("commit"))))
                .findFirst()
                .orElseGet(() -> builds.isEmpty() ? "" : builds.getFirst().verdict());
    }

    private Map<String, Object> row(
            Task task,
            long reports,
            HoldJournal holds,
            java.util.function.Consumer<String> unreadable) {
        final Map<String, Object> row = new LinkedHashMap<>(task.asMap());
        final String within = String.valueOf(row.getOrDefault("task", ""));
        final String project = task.project();
        row.put("landed", landed(project, task.repository(), within));
        if (project != null && !within.isEmpty() && !task.sources().all().isEmpty()) {
            // What each source got is the gate's too.
            final Map<String, SourceReleases.Push> pushes =
                    SourceReleases.kept(
                            parts.mirror().apply(project, task.repository()),
                            within,
                            task.sources());
            final boolean followed = SourceBuilds.follows(classNow(project, task.name()));
            final Map<String, TaskBuilds.SourceView> views =
                    followed
                            ? sourceBuilds(task.name(), task.running(), task.sources(), pushes)
                            : Map.of();
            row.put("sources", task.sources().listed(pushes, views));
            final MadeCheckouts.Made made = made(project, task.repository());
            if (made != null) {
                row.put("checkoutMade", made.asMap());
            }
            final String built =
                    followed
                            ? SourceBuilds.built(
                                    pushes, views, made == null ? ownVerdict(task, within) : null)
                            : null;
            if (built != null) {
                row.put("built", built);
            }
        }
        row.put(
                "minutes",
                RunLimit.minutes(parts.paths().get().tasks().containerState(task.name())));
        row.put("callerKey", callerKey(task.name()));
        final String recordUpdatedAt = recordUpdatedAt(task.name());
        if (recordUpdatedAt != null) {
            row.put("recordUpdatedAt", recordUpdatedAt);
        }
        // The parts its start recorded, each written out; a task with a gate also its place.
        row.putAll(parts(task.name()).document());
        final RunPlace place = runPlace(task.name());
        if (place != null) {
            row.putAll(place.members());
        }
        // Counted where it is held, by the task's container name; a journal that cannot be read
        // leaves this task's count out rather than show nothing held or hide every task.
        final Integer held = held(holds, task.name(), unreadable);
        if (held != null) {
            row.put("held", held);
            // The count stays the same when one item comes back as another goes, so Watch sends the
            // row again for this one.
            final String revision = heldRevision(holds, task.name());
            if (revision != null) {
                row.put("heldRevision", revision);
            }
        }
        // The number of its last report, so Watch sends the row again when one arrives; the
        // reports themselves are read with Reports.
        row.put("reports", reports);
        return row;
    }

    /**
     * Returns when a task's work record was last written, the file read only when it is another
     * than last time.
     *
     * @param container The task's container.
     * @return The time, or {@code null} without a record and for one that cannot be read.
     */
    private @Nullable String recordUpdatedAt(final String container) {
        final Path file = parts.paths().get().tasks().workRecord(container);
        try {
            final var found =
                    Files.readAttributes(
                            file,
                            java.nio.file.attribute.BasicFileAttributes.class,
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (!found.isRegularFile()) {
                return null;
            }
            // Each write is a new file moved into place, so its key and time tell it from the last.
            final Object stamp =
                    List.of(
                            String.valueOf(found.fileKey()),
                            found.lastModifiedTime(),
                            found.size());
            final RecordRead before = recordReads.get(container);
            if (before != null && before.stamp().equals(stamp)) {
                return before.updatedAt();
            }
            if (org.fuin.porelo.contracts.base.Json.parseExact(Files.readString(file))
                            instanceof Map<?, ?> record
                    && record.get("updatedAt") instanceof String updatedAt) {
                recordReads.put(container, new RecordRead(stamp, updatedAt));
                return updatedAt;
            }
            return null;
        } catch (final java.io.IOException | RuntimeException ex) {
            recordReads.remove(container);
            return null;
        }
    }

    /**
     * The file a start writes its caller's key into, before anything else of it can fail; the
     * task's profile carries the same key once it is written.
     */
    static final String CALLER_KEY_FILE = "caller-key";

    /** The file a start writes its readable name into, as it does its caller's key. */
    static final String READABLE_FILE = "readable-name";

    /**
     * Writes the key a start's caller gave it, where its state is made; a start given none leaves
     * none, whatever an earlier task of the name left.
     *
     * @param state The task's state directory.
     * @param key The caller's key, as given, or {@code null} for none.
     * @throws java.io.IOException If it cannot be written.
     */
    public static void writeCallerKey(final Path state, final @Nullable String key)
            throws java.io.IOException {
        writeGiven(state.resolve(CALLER_KEY_FILE), key);
    }

    /**
     * Writes the readable name a start gave its task, where its state is made; a start that gave
     * none leaves none, whatever an earlier task of the name left.
     *
     * @param state The task's state directory.
     * @param readable The name, as given, or {@code null} for none.
     * @throws java.io.IOException If it cannot be written.
     */
    public static void writeReadableName(final Path state, final @Nullable String readable)
            throws java.io.IOException {
        writeGiven(state.resolve(READABLE_FILE), readable);
    }

    private static void writeGiven(final Path file, final @Nullable String given)
            throws java.io.IOException {
        if (given == null) {
            Files.deleteIfExists(file);
            return;
        }
        Files.writeString(file, given, java.nio.charset.StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(
                file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    }

    /**
     * Returns the key the program that started a task gave it.
     *
     * @param container The task's container.
     * @return The key, or {@code ""} when its start was given none.
     */
    String callerKey(final String container) {
        final String key =
                given(container, CALLER_KEY_FILE, org.fuin.porelo.wire.TaskProfile::callerKey);
        return key == null ? "" : key;
    }

    /** Returns the readable name a task's start gave it, or {@code null} for none. */
    private @Nullable String readableName(final String container) {
        return given(container, READABLE_FILE, org.fuin.porelo.wire.TaskProfile::readable);
    }

    /**
     * Returns what a task's start was given: from its state where it runs, else from the record a
     * reboot does not reach; from its profile, else from what its start wrote before the profile
     * existed.
     */
    private @Nullable String given(
            final String container,
            final String early,
            final java.util.function.Function<org.fuin.porelo.wire.TaskProfile, @Nullable String>
                    recorded) {
        final Path runtime = parts.paths().get().tasks().containerState(container);
        // A runtime directory that holds neither says nothing of it: made again after a reboot
        // before its records were put back, it answered "none" for a keyed task.
        final Path state =
                Files.isRegularFile(runtime.resolve(org.fuin.porelo.wire.TaskProfile.FILE))
                                || Files.isRegularFile(runtime.resolve(early))
                        ? runtime
                        : parts.paths().get().tasks().taskRecord(container);
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(state);
        if (profile != null) {
            return recorded.apply(profile);
        }
        try {
            final Path file = state.resolve(early);
            return Files.isRegularFile(file)
                    ? Files.readString(file, java.nio.charset.StandardCharsets.UTF_8)
                    : null;
        } catch (java.io.IOException ex) {
            // A file that cannot be read says nothing; the task is still listed.
            return null;
        }
    }

    /**
     * The parts a task's start recorded, in its state or its saved record; a task that recorded
     * none, or none that read, shows the parts that hold nothing, which is what it is given.
     */
    private org.fuin.porelo.gate.review.TaskParts parts(final String container) {
        try {
            final org.fuin.porelo.gate.review.TaskParts running =
                    RunPlace.partsIn(parts.paths().get().tasks().containerState(container));
            final org.fuin.porelo.gate.review.TaskParts kept =
                    running != null
                            ? running
                            : RunPlace.partsIn(parts.paths().get().tasks().taskRecord(container));
            return kept != null ? kept : org.fuin.porelo.gate.review.TaskParts.unrecorded();
        } catch (IllegalStateException ex) {
            return org.fuin.porelo.gate.review.TaskParts.unrecorded();
        }
    }

    /**
     * Returns the place a task's start recorded: from its state where it runs, else from the record
     * a reboot does not reach.
     *
     * @param container The task's container.
     * @return It, or {@code null} for a task without a gate or one whose start recorded none.
     */
    private @Nullable RunPlace runPlace(final String container) {
        final RunPlace running =
                RunPlace.readFrom(parts.paths().get().tasks().containerState(container));
        return running != null
                ? running
                : RunPlace.readFrom(parts.paths().get().tasks().taskRecord(container));
    }

    /**
     * Returns where a task's reviewed work landed, as a task's row answers it, read from the
     * project's mirror, so it can be read for a task whose container is gone.
     *
     * @param project The project, or {@code null} for a task that records none.
     * @param repository The repository the task worked on, or {@code null}.
     * @param task The task's name in its project, empty when not known.
     * @return One entry per branch; empty while the work waits, for no project and for none landed.
     */
    public List<Map<String, Object>> landed(
            final @Nullable String project, final @Nullable String repository, final String task) {
        if (project == null || task.isEmpty()) {
            return List.of();
        }
        return GitGate.landedIn(parts.mirror().apply(project, repository), task).stream()
                .map(landed -> landed(task, landed))
                .toList();
    }

    /**
     * Returns the source repositories of a task and what each got, as a task's row answers them,
     * read from the project's mirror, so they can be read for a task whose container is gone.
     *
     * @param project The project.
     * @param repository The repository the task worked on, or {@code null}.
     * @param task The task's name in its project.
     * @return One entry for each source; empty for a task without, or whose record does not read.
     */
    public List<Map<String, Object>> sources(
            final String project, final @Nullable String repository, final String task) {
        final java.nio.file.Path mirror = parts.mirror().apply(project, repository);
        final TaskSources sources;
        try {
            sources = TaskSources.waiting(mirror, task);
        } catch (final org.fuin.porelo.core.project.ProjectException
                | java.io.UncheckedIOException ex) {
            return List.of();
        }
        final Map<String, SourceReleases.Push> pushes = SourceReleases.kept(mirror, task, sources);
        return sources.listed(pushes, retained(project, task, sources, pushes));
    }

    /** The builds its record keeps of a task's sources; none where it does not read. */
    private Map<String, TaskBuilds.SourceView> retained(
            final String project,
            final String task,
            final TaskSources sources,
            final Map<String, SourceReleases.Push> pushes) {
        if (sources.all().isEmpty()) {
            return Map.of();
        }
        try {
            final org.fuin.porelo.app.kernel.TaskIdentity found =
                    org.fuin.porelo.app.taskstate.TaskHistory.find(
                            parts.paths().get(), project, task);
            return found == null
                    ? Map.of()
                    : sourceBuilds(found.container(), false, sources, pushes);
        } catch (final org.fuin.porelo.core.project.ProjectException
                | java.io.UncheckedIOException ex) {
            return Map.of();
        }
    }

    private static Map<String, Object> landed(String task, GitGate.Landed landed) {
        final String under = task + "/" + landed.branch();
        return Map.of(
                "branch",
                landed.branch(),
                "ref",
                GitGate.LANDED + under,
                "remote",
                "origin/landed/" + under,
                "commit",
                landed.commit());
    }

    /**
     * Returns every task on this machine, running or stopped.
     *
     * @return Tasks, in the order the runtime lists them.
     */
    public List<Task> tasks() {
        // The refs waiting in each mirror and mode, asked once rather than once per
        // task: this list is read on every change, and a git call per task would make it cost what
        // a listing must not.
        final Map<WaitingMirror, java.util.Set<String>> waiting = new java.util.HashMap<>();
        final List<ContainerSummary> summaries = parts.tasks().get();
        if (agentWaiting != null) {
            // The screens first, several at once; describing each task then reads what was read.
            agentWaiting.readScreens(
                    summaries.stream()
                            .filter(ContainerSummary::running)
                            .map(
                                    summary -> {
                                        final org.fuin.porelo.wire.TaskProfile profile =
                                                org.fuin.porelo.wire.TaskProfile.readFrom(
                                                        parts.paths()
                                                                .get()
                                                                .tasks()
                                                                .containerState(summary.name()));
                                        return new AgentWaiting.Wanted(
                                                summary.name(),
                                                true,
                                                profile == null ? null : profile.agent(),
                                                profile == null ? null : profile.mode().name());
                                    })
                            .toList());
        }
        final Map<String, AgentEnding.Ended> left =
                leftSessions(summaries, AgentEnding.SESSION_ASKED);
        return summaries.stream()
                .map(summary -> describe(summary, waiting, left.get(summary.name())))
                .toList();
    }

    /**
     * What a watch's look at a running task found.
     *
     * @param activity What the work is doing, as a listing says it.
     * @param screen What an attached agent's screen says about waiting for the person.
     * @param undecided Whether a later look decides the activity: the agent showed rest on one look
     *     only, or its screen could not be read and was not tried again.
     */
    public record Looked(Activity activity, AgentWaiting.Screen screen, boolean undecided) {}

    /** The refs a mirror packed, read again when the file changed. */
    record Packed(
            java.nio.file.attribute.FileTime written, long size, java.util.Set<String> refs) {}

    final Map<Path, Packed> packed = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The tasks that have a state directory with a container of Porelo's, by name, each with that
     * container's id. Reads one directory and starts no program.
     *
     * @return Them.
     * @throws java.io.IOException When the directory cannot be read.
     */
    public Map<String, String> held() throws java.io.IOException {
        final Path runtime = parts.paths().get().xdg().runtime();
        final Map<String, String> held = new java.util.TreeMap<>();
        if (!Files.isDirectory(runtime)) {
            return held;
        }
        try (Stream<Path> entries = Files.list(runtime)) {
            for (final Path entry : (Iterable<Path>) entries::iterator) {
                final String name = entry.getFileName().toString();
                final String id = ContainerName.isTask(name) ? Sidecar.recordedId(entry) : null;
                if (id != null) {
                    held.put(name, id);
                }
            }
        }
        return held;
    }

    /**
     * Looks at a running task for its activity and its agent's question alone. Everything comes
     * from files; a program runs only where the task's screen file has no writer, at most once a
     * minute, and once for each log that fell quiet.
     *
     * @param summary The task as the runtime listed it, running.
     * @param sessionEnded Whether {@link #sessionsEnded} named it.
     * @return What was found.
     */
    public Looked look(final ContainerSummary summary, final boolean sessionEnded) {
        final String container = summary.name();
        final Path state = parts.paths().get().tasks().containerState(container);
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(state);
        final String agent = profile == null ? null : profile.agent();
        final AgentWaiting.Glance seen =
                agentWaiting == null
                        ? new AgentWaiting.Glance(
                                AgentWaiting.Screen.UNSEEN,
                                AgentWaiting.Turn.CANNOT_SAY,
                                false,
                                false)
                        : agentWaiting.glance(
                                container,
                                agent,
                                profile == null ? null : profile.mode().name(),
                                state);
        final String question = org.fuin.porelo.wire.Waiting.about(state);
        final String waitingFor =
                question != null ? question : refWaits(summary, profile) ? "gate" : null;
        if (sessionEnded || ending != null && ending.hasEnded(container, agent, state)) {
            return new Looked(Activity.ENDED, seen.screen(), false);
        }
        final Activity observed = activityOf(summary, lastWrote(state), waitingFor, seen.turn());
        return new Looked(
                observed == Activity.IDLE && declaredDone(container) ? Activity.DONE : observed,
                seen.screen(),
                waitingFor == null
                        && (seen.restOnce()
                                || seen.kept() && seen.screen() == AgentWaiting.Screen.UNSEEN));
    }

    /**
     * Says which attended tasks' agents ended while their sessions go on. All are asked together,
     * each at most every {@link AgentEnding#ASKED_AGAIN}, by the reader a listing asks: an end a
     * listing learned is said at once, without a question. No program runs for any other task.
     *
     * @param running The tasks as the runtime listed them, running.
     * @return Their containers.
     */
    public java.util.Set<String> sessionsEnded(final List<ContainerSummary> running) {
        return leftSessions(running, AgentEnding.ASKED_AGAIN).keySet();
    }

    /**
     * What a listing says of a task whose container stopped.
     *
     * @param container The task.
     * @return Dead, or done where it said so.
     */
    public Activity stopped(final String container) {
        return declaredDone(container) ? Activity.DONE : Activity.DEAD;
    }

    /**
     * Forgets what looks kept of a task that is gone.
     *
     * @param container The task.
     */
    public void forget(final String container) {
        if (agentWaiting != null) {
            agentWaiting.forgetGlance(container);
        }
        if (ending != null) {
            ending.forget(container);
        }
        packed.keySet().removeIf(file -> !Files.isRegularFile(file));
    }

    /**
     * Forgets how the agents of tasks that are gone ended, those only a listing ever saw too. A
     * task is gone once its state directory certainly is: one that stopped or is just being made
     * has it, and one that cannot be read may be there.
     */
    public void forgetGone() {
        if (ending != null) {
            ending.forgetGone(
                    container ->
                            Files.notExists(parts.paths().get().tasks().containerState(container)));
        }
    }

    private boolean declaredDone(final String container) {
        final TaskDone.Declared declared = new TaskDone(parts.paths().get()).read(container);
        return declared != null && declared.outcome() == TaskDone.Outcome.DONE;
    }

    /** As {@link #waitingAtGate}, from the mirror's own files. */
    private boolean refWaits(
            final ContainerSummary summary,
            final org.fuin.porelo.wire.@Nullable TaskProfile profile) {
        final String ref = profile == null ? null : profile.branch();
        final String project = summary.project();
        if (ref == null
                || project == null
                || !ref.startsWith(GitGate.INCOMING)
                || GitGate.nameOf(ref) == null
                || "online".equalsIgnoreCase(summary.securityClass())) {
            return false;
        }
        final Path mirror = parts.mirror().apply(project, summary.repository());
        final Path loose = mirror.resolve(ref).normalize();
        return loose.startsWith(mirror.normalize()) && Files.isRegularFile(loose)
                || packedRefs(mirror.resolve("packed-refs")).contains(ref);
    }

    private java.util.Set<String> packedRefs(final Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                packed.remove(file);
                return java.util.Set.of();
            }
            final java.nio.file.attribute.FileTime written = Files.getLastModifiedTime(file);
            final long size = Files.size(file);
            final Packed known = packed.get(file);
            if (known != null && known.size() == size && known.written().equals(written)) {
                return known.refs();
            }
            final java.util.Set<String> refs = new java.util.HashSet<>();
            try (Stream<String> lines = Files.lines(file)) {
                lines.map(line -> line.substring(line.indexOf(' ') + 1))
                        .filter(name -> name.startsWith(GitGate.INCOMING))
                        .forEach(refs::add);
            }
            packed.put(file, new Packed(written, size, java.util.Set.copyOf(refs)));
            return refs;
        } catch (java.io.IOException | java.io.UncheckedIOException ex) {
            return java.util.Set.of();
        }
    }

    private record WaitingMirror(Path path, GateMode mode) {}

    /**
     * Returns the refs waiting for review in the mirror of one repository of a project, reading
     * each mirror once per gate mode.
     *
     * <p>The repository's own mirror, not the project's: a task on another repository - every task
     * of {@code default} - pushes there, and asking the project's said nothing waited.
     *
     * @param cache Filled as mirrors are seen.
     * @param project Project name, or {@code null} when nothing recorded one.
     * @param repository The task's repository, or {@code null} for the project's own.
     * @param securityClass The task's recorded class, or {@code null} when unknown.
     * @return Incoming ref names, without the namespace prefix.
     */
    private java.util.Set<String> waitingIn(
            Map<WaitingMirror, java.util.Set<String>> cache,
            @Nullable String project,
            @Nullable String repository,
            @Nullable String securityClass) {
        if (project == null) {
            return java.util.Set.of();
        }
        return cache.computeIfAbsent(
                new WaitingMirror(
                        parts.mirror().apply(project, repository),
                        "online".equalsIgnoreCase(securityClass)
                                ? GateMode.ONLINE
                                : GateMode.GATEKEEPING),
                key -> {
                    final Path mirror = key.path();
                    if (!java.nio.file.Files.isDirectory(mirror)) {
                        return java.util.Set.of();
                    }
                    try {
                        return java.util.Set.copyOf(
                                new GitGate(parts.runner(), mirror, key.mode(), null).pending());
                    } catch (RuntimeException ex) {
                        // A directory that is not a repository, or a git that would not run.
                        // Neither is worth failing a listing for, and a task that cannot be asked
                        // reads as none waiting rather than as broken.
                        return java.util.Set.of();
                    }
                });
    }

    /** A ref belongs to this task only when its recorded branch names it. */
    private boolean waitingAtGate(
            Map<WaitingMirror, java.util.Set<String>> cache,
            @Nullable String project,
            @Nullable String repository,
            @Nullable String securityClass,
            org.fuin.porelo.wire.@Nullable TaskProfile profile) {
        if (profile == null
                || profile.branch() == null
                || !profile.branch().startsWith(GitGate.INCOMING)) {
            return false;
        }
        // By the ref a name stands for, never the name: a task named like another's rescue is not
        // asked about that task's rescued work.
        final String branch = profile.branch();
        return waitingIn(cache, project, repository, securityClass).stream()
                .anyMatch(name -> GitGate.refOf(name).equals(branch));
    }

    /**
     * Whether a task the restart took down needs its tokens from a vault that is locked right now.
     *
     * <p>Asked only for such a task, and only of the keyring - never by opening the vault - so a
     * listing stays cheap: the answer an interface needs to offer unlocking before anybody presses
     * Start.
     *
     * @param container The task's container.
     * @return true when starting it would be refused until the vault is unlocked
     */
    private boolean needsLockedVault(String container) {
        final boolean needsTokens =
                TaskHelpers.readFrom(parts.paths().get().tasks().taskRecord(container))
                        .helpers()
                        .stream()
                        .anyMatch(
                                helper ->
                                        "gate".equals(helper.name())
                                                || "vault".equals(helper.name())
                                                || "repository".equals(helper.name()));
        return needsTokens && parts.vaultLocked().getAsBoolean();
    }

    private Task describe(
            ContainerSummary summary,
            Map<WaitingMirror, java.util.Set<String>> waitingCache,
            AgentEnding.@Nullable Ended left) {
        final Sidecar sidecar = sidecarOf(summary.name());
        final String project =
                summary.project() != null
                        ? summary.project()
                        : sidecar == null ? null : sidecar.project();
        final String securityClass =
                summary.securityClass() != null
                        ? summary.securityClass()
                        : sidecar == null ? null : sidecar.securityClass();
        final Path state = parts.paths().get().tasks().containerState(summary.name());
        // The saved copy when a restart emptied the runtime directory: which agent and mode are
        // still true of it.
        final boolean restartTookIt =
                !summary.running()
                        && !Files.isDirectory(state)
                        && parts.saved().test(summary.name());
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        restartTookIt
                                ? parts.paths().get().tasks().taskRecord(summary.name())
                                : state);
        final java.time.Instant lastWrote = lastWrote(state);
        final boolean waitingAtGate =
                waitingAtGate(waitingCache, project, summary.repository(), securityClass, profile);
        final AgentWaiting.Derived derived =
                agentWaiting == null
                        ? AgentWaiting.Derived.NOTHING
                        : agentWaiting.about(
                                summary.name(),
                                summary.running(),
                                profile == null ? null : profile.agent(),
                                profile == null ? null : profile.mode().name(),
                                state);
        // Asked after the screen, whose second look pauses: a question put during that pause wins
        // over the rest the screen showed.
        final String question =
                summary.running() ? org.fuin.porelo.wire.Waiting.about(state) : null;
        final String waitingFor =
                question != null
                        ? question
                        : summary.running() && waitingAtGate
                                ? "its commit waits at the gate"
                                : null;
        // Only by the deriving listing, and of a stopped task too while its state is here: an agent
        // whose container stopped with its run said only 'dead'.
        final AgentEnding.Ended byRun =
                ending == null || restartTookIt
                        ? null
                        : ending.about(
                                summary.name(),
                                summary.running(),
                                profile == null ? null : profile.agent(),
                                state);
        final AgentEnding.Ended ended = byRun != null ? byRun : left;
        final Activity observed =
                ended != null && summary.running()
                        ? Activity.ENDED
                        : activityOf(summary, lastWrote, waitingFor, derived.turn());
        final TaskDone.Declared declared = new TaskDone(parts.paths().get()).read(summary.name());
        final Activity activity =
                (observed == Activity.DEAD || observed == Activity.IDLE)
                                && declared != null
                                && declared.outcome() == TaskDone.Outcome.DONE
                        ? Activity.DONE
                        : observed;
        final TaskProtection held =
                TaskProtection.of(
                        summary.runtime(),
                        TaskLacks.read(
                                        restartTookIt
                                                ? parts.paths()
                                                        .get()
                                                        .tasks()
                                                        .taskRecord(summary.name())
                                                : state)
                                .orElse(null));
        return Task.builder()
                .name(summary.name())
                // The container's own label first: it survives a reboot, and the sidecar does not
                // - it lives in the runtime directory, which the system destroys when the user's
                // last session ends. Reported as every surviving task listing "-" for both after
                // the machine came back. The sidecar is the fallback, for containers a Porelo
                // without the labels created.
                .project(project)
                .securityClass(securityClass)
                .state(activity == Activity.DONE ? "done" : summary.state())
                .running(summary.running())
                .helpers(helpersOf(summary.name()))
                .agent(profile == null ? null : profile.agent())
                // The enum's own name, like every other enum on the wire. The lower-case form is
                // the on-disk spelling and stops at the file: a client reading the contract sees
                // SHELL, AGENT, UNATTENDED and must get those.
                .mode(profile == null ? null : profile.mode().name())
                .prompt(profile == null ? null : profile.prompt())
                .branch(profile == null ? null : profile.branch())
                .since(summary.since())
                .activity(activity)
                .waitingFor(waitingFor)
                .clearance(profile == null ? null : profile.clearance())
                .label(profile == null ? null : profile.label())
                .waiting(waitingAtGate ? 1 : 0)
                // The same test resume makes, and a directory check rather than a runtime call: a
                // stopped task with no state directory was started before this machine restarted,
                // and Start would refuse it. Said here so nobody learns it by pressing.
                .startAction(
                        restartTookIt
                                ? (needsLockedVault(summary.name()) ? "NEEDS_VAULT" : "RESUME")
                                : !summary.running() && !Files.isDirectory(state)
                                        ? "PREDATES_RESTART"
                                        : summary.running() ? "RUNNING" : "RESUME")
                .startDetail(
                        restartTookIt
                                ? (profile != null
                                                && profile.mode()
                                                        == org.fuin.porelo.wire.TaskMode.UNATTENDED
                                        ? INTERRUPTED
                                        : RESTARTED)
                                : !summary.running() && !Files.isDirectory(state)
                                        ? "started before this machine restarted; copy the workspace out with"
                                                + " 'podman cp "
                                                + summary.name()
                                                + ":/workspace ./recovered',"
                                                + " then 'porelo task remove "
                                                + summary.name()
                                                + " --force' - or 'porelo task attach "
                                                + summary.name()
                                                + "' at a terminal offers both"
                                        : "")
                // From the container's label, like the project and the class above, and for the
                // same reason: it survives a reboot. There is no sidecar fallback because the
                // sidecar predates repositories - a task without the label worked on the only
                // repository its project had.
                .repository(summary.repository())
                // From the container's label, like the three above. The project moves on; this must
                // not, or a question about a task is answered from a file that has changed.
                .commit(summary.commit())
                .derived(derived)
                .credentials(
                        credentialsGiven(
                                restartTookIt
                                        ? parts.paths().get().tasks().taskRecord(summary.name())
                                        : state))
                .grants(
                        grantsGiven(
                                restartTookIt
                                        ? parts.paths().get().tasks().taskRecord(summary.name())
                                        : state))
                .provider(profile == null ? null : profile.provider())
                .agentEnded(ended)
                .handIns(parts.handIns().apply(summary.name()))
                .takeOutLimit(takeOutLimit(summary.name()))
                .hostDirectory(HostDirectories.known(parts.paths().get().tasks(), summary.id()))
                .builds(
                        buildsOf(
                                summary.name(),
                                summary.project() != null
                                        ? summary.project()
                                        : sidecar == null ? null : sidecar.project(),
                                summary.repository(),
                                summary.securityClass() != null
                                        ? summary.securityClass()
                                        : sidecar == null ? null : sidecar.securityClass(),
                                summary.running()))
                .sources(
                        TaskSources.listed(
                                restartTookIt
                                        ? parts.paths().get().tasks().taskRecord(summary.name())
                                        : state))
                .parameters(
                        parametersGiven(
                                restartTookIt
                                        ? parts.paths().get().tasks().taskRecord(summary.name())
                                        : state))
                .phase(startSteps.phase(state))
                .lastWrote(lastWrote == null ? "" : lastWrote.toString())
                .inboxWaiting(inboxWaiting(summary.name()))
                .forgeBranch(profile == null ? null : profile.forgeBranchOrToday())
                .certified(
                        java.nio.file.Files.isRegularFile(
                                (restartTookIt
                                                ? parts.paths()
                                                        .get()
                                                        .tasks()
                                                        .taskRecord(summary.name())
                                                : state)
                                        .resolve(TaskState.CERTIFIERS)))
                .readable(readableName(summary.name()))
                .certificateMeantToEnd(
                        TaskState.meantToEnd(
                                restartTookIt
                                        ? parts.paths().get().tasks().taskRecord(summary.name())
                                        : state))
                .certifiedUntil(
                        TaskState.certifiedUntil(
                                (restartTookIt
                                        ? parts.paths().get().tasks().taskRecord(summary.name())
                                        : state)))
                .model(profile == null || profile.model() == null ? "" : profile.model())
                .modelLabel(
                        profile == null || profile.modelLabel() == null ? "" : profile.modelLabel())
                .modelFrom(profile == null ? "" : profile.modelFrom())
                .named(profile == null ? null : profile.named())
                .logicalTask(logicalTask(summary))
                .ended(ended(declared, ended))
                .result(resultOf(summary.name(), ended != null || stoppedAfterRunning(summary)))
                // What it reads is there from before its container until its removal.
                .readOnly(new TaskRepositories(parts.paths().get(), summary.name()).exists())
                .runtime(held.runtime())
                .lacks(held.lacks())
                .weaker(held.weaker())
                .effort(profile == null ? null : profile.effort())
                .conversation(profile == null ? null : profile.conversation())
                .viewOpen(
                        profile == null || profile.view() == null
                                ? null
                                : org.fuin.porelo.app.taskstate.OpenView.isOpen(state))
                .helpersEnded(new HelperEndings(state).ended())
                .build();
    }

    /**
     * Tells whether the container stopped after it ran: not running, and not one that was created
     * or initialized and not yet started, in which nothing ran and nothing was handed back yet.
     *
     * @param summary What the runtime says.
     * @return {@code true} once it ran and stopped.
     */
    private static boolean stoppedAfterRunning(final ContainerSummary summary) {
        return !summary.running()
                && !summary.state().isBlank()
                && !summary.state().startsWith("Created")
                && !summary.state().startsWith("Initialized");
    }

    /**
     * Returns what was taken of the file a task hands back, taking it once when its agent ended or
     * its container stopped and nothing was taken yet.
     *
     * @param container The task.
     * @param over Whether its agent ended or its container stopped after it ran.
     * @return What was taken, or {@code null}.
     */
    private TaskResult.@Nullable Taken resultOf(final String container, final boolean over) {
        final TaskResult result = new TaskResult(parts.paths().get());
        if (!over) {
            return result.taken(container);
        }
        try {
            return result.takeOnce(container);
        } catch (java.io.IOException ex) {
            // Taken at the next listing, or at the task's removal; nothing is said that is not so.
            return result.taken(container);
        }
    }

    private static @Nullable Ended ended(
            TaskDone.@Nullable Declared declared, AgentEnding.@Nullable Ended run) {
        if (declared != null) {
            return new Ended(
                    EndOutcome.valueOf(declared.outcome().name()), declared.why(), declared.at());
        }
        return run != null && !run.finished()
                ? new Ended(EndOutcome.FAILED, run.error(), run.at())
                : null;
    }

    /** A legacy project's label scopes its display name even when no id authorizes an action. */
    private String logicalTask(ContainerSummary summary) {
        final TaskIdentities.Result result = parts.identities().apply(summary);
        if (result instanceof TaskIdentities.Found found) {
            return found.identity().task();
        }
        final String project = summary.project();
        if (result instanceof TaskIdentities.Refused refused
                && refused.reason() == TaskIdentities.Reason.MISSING_RECORD
                && summary.task() == null
                && project != null
                && project.matches(Project.NAME_PATTERN)) {
            final String task = ContainerName.taskIn(project, summary.name());
            return task.matches(Project.TASK_NAME_PATTERN) ? task : "";
        }
        return "";
    }

    /**
     * Returns what a person sees of a task's builds, with why nothing follows them where something
     * should: an online task whose project names a forge, and no helper that follows them - its
     * launch stopped before it, or it ended.
     */
    private TaskBuilds.View buildsOf(
            final String container,
            final @Nullable String project,
            final @Nullable String repository,
            final @Nullable String securityClass,
            final boolean running) {
        final TaskBuilds.View view = new TaskBuilds(parts.paths().get().tasks()).view(container);
        // Only for online tasks: the project file is read for them alone, and only they can follow
        // a build.
        if (!"online".equalsIgnoreCase(String.valueOf(securityClass))
                || !view.problem().isEmpty()) {
            return view;
        }
        if (view.reader().isEmpty()) {
            final org.fuin.porelo.core.project.Builds named = buildsNamedBy(project);
            // A checkout Porelo made is no repository a forge builds: its sources are.
            return named == null || project == null || made(project, repository) != null
                    ? view
                    : new TaskBuilds.View(
                            named.adapter(),
                            "the helper that follows its builds has"
                                    + " not started: the task's launch has not reached it, or stopped before it; start the task again",
                            view.builds(),
                            view.pullRequest(),
                            view.pullRequestProblem());
        }
        final java.nio.file.Path pid =
                parts.paths()
                        .get()
                        .tasks()
                        .containerState(container)
                        .resolve(TaskBuilds.HELPER + ".pid");
        if (running && org.fuin.porelo.wire.HelperPid.verified(pid).isEmpty()) {
            final HelperEndings.Ended ended =
                    new HelperEndings(parts.paths().get().tasks().containerState(container))
                            .builds();
            return new TaskBuilds.View(
                    view.reader(),
                    BUILDS_GONE
                            + (ended == null ? "" : ": " + ended.reason())
                            + "; stop the task and start it again to bring it back",
                    view.builds(),
                    view.pullRequest(),
                    view.pullRequestProblem());
        }
        return view;
    }

    /**
     * What a project's file in force names under builds; {@code null} when nothing, or it cannot be
     * read.
     */
    private org.fuin.porelo.core.project.@Nullable Builds buildsNamedBy(
            final @Nullable String project) {
        final org.fuin.porelo.core.project.Project named = projectNow(project);
        return named == null ? null : named.builds();
    }

    /** A project as its file reads now, or {@code null} when there is none that does. */
    private org.fuin.porelo.core.project.@Nullable Project projectNow(
            final @Nullable String project) {
        if (project == null) {
            return null;
        }
        try {
            final java.nio.file.Path file = parts.projectFile().apply(project);
            return file == null ? null : parts.projectReader().get().read(file);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** What a task was given beyond its agent's own credential, written when it is launched. */
    public static final String CREDENTIALS_FILE = "credentials.json";

    /** The most bytes of a file out of a task; 0 where it cannot be read, as nothing comes out. */
    private long takeOutLimit(final String container) {
        try {
            return TakeOuts.limit(parts.paths().get().tasks(), container);
        } catch (final java.io.IOException ex) {
            return 0;
        }
    }

    /**
     * Whom a task acts as: for each credential a person granted, who and when, written when it is
     * launched.
     */
    public static final String GRANTS_FILE = "grants.json";

    private static Map<String, Map<String, String>> grantsGiven(Path directory) {
        final Path file = directory.resolve(GRANTS_FILE);
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }
        try {
            if (org.fuin.porelo.contracts.base.Json.parse(
                            Files.readString(file, java.nio.charset.StandardCharsets.UTF_8))
                    instanceof Map<?, ?> named) {
                final Map<String, Map<String, String>> given = new java.util.LinkedHashMap<>();
                named.forEach(
                        (name, grant) -> {
                            if (grant instanceof Map<?, ?> fields) {
                                given.put(
                                        String.valueOf(name),
                                        Map.of(
                                                "grantedBy",
                                                String.valueOf(fields.get("grantedBy")),
                                                "grantedAt",
                                                String.valueOf(fields.get("grantedAt"))));
                            }
                        });
                return given;
            }
        } catch (java.io.IOException | RuntimeException ex) {
            // A file that cannot be read says nothing; the task is still listed.
        }
        return Map.of();
    }

    /**
     * What a task was started with for one parameter, and where it came from.
     *
     * @param values The values in the order given: one unless the parameter is a list.
     * @param origin Where they came from.
     */
    public record ParameterGiven(List<String> values, String origin) {

        /**
         * Constructor.
         *
         * @param values The values.
         * @param origin Where they came from.
         */
        public ParameterGiven {
            values = List.copyOf(values);
        }

        /**
         * The row as the daemon's contract names it.
         *
         * @return {@code values} and {@code origin}.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new java.util.LinkedHashMap<>();
            map.put("values", values);
            map.put("origin", origin);
            return map;
        }
    }

    /** The values a task was started with, each with its origin, written when it is launched. */
    public static final String PARAMETERS_FILE = "parameters.json";

    /**
     * Reads the values a task was started with from its record.
     *
     * @param directory The task's state directory.
     * @return Each parameter by its name, with its values and origin; empty when there is no record
     *     or it cannot be read.
     */
    public static Map<String, ParameterGiven> parametersGiven(Path directory) {
        final Path file = directory.resolve(PARAMETERS_FILE);
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }
        try {
            if (org.fuin.porelo.contracts.base.Json.parse(
                            Files.readString(file, java.nio.charset.StandardCharsets.UTF_8))
                    instanceof Map<?, ?> named) {
                final Map<String, ParameterGiven> given = new java.util.LinkedHashMap<>();
                named.forEach(
                        (name, value) -> {
                            if (value instanceof Map<?, ?> fields
                                    && fields.get("values") instanceof List<?> listed) {
                                given.put(
                                        String.valueOf(name),
                                        new ParameterGiven(
                                                listed.stream().map(String::valueOf).toList(),
                                                String.valueOf(fields.get("origin"))));
                            }
                        });
                return given;
            }
        } catch (java.io.IOException | RuntimeException ex) {
            // A file that cannot be read says nothing; the task is still listed.
        }
        return Map.of();
    }

    /**
     * Says how the agents of attended tasks ended whose sessions go on without them. What the
     * screen shows does not count: the last prompt or question of a program that ended can still
     * stand on it.
     *
     * @param apart How long after the last question a session is asked again.
     */
    private Map<String, AgentEnding.Ended> leftSessions(
            final List<ContainerSummary> summaries, final java.time.Duration apart) {
        if (ending == null) {
            return Map.of();
        }
        final List<AgentEnding.Attended> asked = new java.util.ArrayList<>();
        for (final ContainerSummary summary : summaries) {
            if (!summary.running() || !ending.asksSession(summary.name(), apart)) {
                continue;
            }
            final Path state = parts.paths().get().tasks().containerState(summary.name());
            final org.fuin.porelo.wire.TaskProfile profile =
                    org.fuin.porelo.wire.TaskProfile.readFrom(state);
            if (profile == null
                    || profile.agent() == null
                    || profile.mode() != org.fuin.porelo.wire.TaskMode.AGENT) {
                continue;
            }
            final java.time.Instant since;
            try {
                since = java.time.Instant.parse(summary.since());
            } catch (final java.time.format.DateTimeParseException ex) {
                // Without the start, an end from an earlier run could not be told apart.
                continue;
            }
            asked.add(new AgentEnding.Attended(summary.name(), profile.agent(), since, state));
        }
        return ending.ofSessions(asked, apart);
    }

    private static Map<String, String> credentialsGiven(Path directory) {
        final Path file = directory.resolve(CREDENTIALS_FILE);
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }
        try {
            if (org.fuin.porelo.contracts.base.Json.parse(
                            Files.readString(file, java.nio.charset.StandardCharsets.UTF_8))
                    instanceof Map<?, ?> named) {
                final Map<String, String> given = new java.util.LinkedHashMap<>();
                named.forEach(
                        (name, destination) ->
                                given.put(String.valueOf(name), String.valueOf(destination)));
                return given;
            }
        } catch (java.io.IOException | RuntimeException ex) {
            // A file that cannot be read says nothing; the task is still listed.
        }
        return Map.of();
    }

    /**
     * Works out what the task's work is doing.
     *
     * <p>In this order on purpose. A container that is down is dead whatever else is lying about in
     * its directory; a task that says it is waiting is waiting, because the thing that asked said
     * so; and only then does anything look at output, which is the one signal that needs a clock -
     * so it decides between working and idle and never between waiting and anything. An attached
     * agent that declares its rest is read from its screen before that: it writes no log.
     *
     * @param summary What the runtime says.
     * @param lastWrote Last observed log write time, or {@code null} without a readable log.
     * @param waitingFor What it is waiting to be told, or {@code null}.
     * @param turn Whether its attached agent's screen shows it at rest or at work.
     * @return What the work is doing.
     */
    private static Activity activityOf(
            ContainerSummary summary,
            java.time.@Nullable Instant lastWrote,
            @Nullable String waitingFor,
            AgentWaiting.Turn turn) {
        if (!summary.running()) {
            return Activity.DEAD;
        }
        if (waitingFor != null) {
            return Activity.WAITING;
        }
        if (turn == AgentWaiting.Turn.AT_REST) {
            return Activity.AT_REST;
        }
        if (turn == AgentWaiting.Turn.WORKING) {
            return Activity.WORKING;
        }
        if (lastWrote == null) {
            return Activity.UNKNOWN;
        }
        return lastWrote.isAfter(java.time.Instant.now().minus(QUIET))
                ? Activity.WORKING
                : Activity.IDLE;
    }

    /** Reads the log's write time once so its timestamp and activity agree. */
    private static java.time.@Nullable Instant lastWrote(Path state) {
        final Path log = state.resolve("task.log");
        if (!Files.isRegularFile(log)) {
            return null;
        }
        try {
            return Files.getLastModifiedTime(log).toInstant();
        } catch (java.io.IOException ex) {
            return null;
        }
    }

    /** Counts waiting files without entering the container or creating a mailbox. */
    private int inboxWaiting(String container) {
        final Mailbox mailbox = new Mailbox(parts.paths().get().messaging().mailbox(container));
        final Path inbox = mailbox.inboxNew();
        if (!Files.isDirectory(inbox)) {
            return 0;
        }
        try (java.util.stream.Stream<Path> files = Files.list(inbox)) {
            return Math.toIntExact(
                    files.filter(mailbox::delivered)
                            .filter(path -> path.getFileName().toString().endsWith(".json"))
                            .count());
        } catch (java.io.IOException | java.io.UncheckedIOException ex) {
            return 0;
        }
    }

    /** Reads what Porelo recorded for a container, or {@code null} when nothing is left. */
    private @Nullable Sidecar sidecarOf(String container) {
        try {
            final Path file =
                    parts.paths().get().tasks().containerState(container).resolve("sidecar.json");
            return Files.isRegularFile(file) ? Sidecar.readFrom(file) : null;
        } catch (java.io.IOException | RuntimeException ex) {
            // A task whose sidecar cannot be read is still worth listing, just with less detail.
            return null;
        }
    }

    /**
     * One log a task has written.
     *
     * @param name File name, which is what {@code Tail} takes.
     * @param bytes How large it is now.
     * @param at When it was last written, ISO-8601.
     */
    public record Log(String name, long bytes, String at, @Nullable String what) {

        /**
         * Returns this log as plain values, for a caller that has to put it on a wire.
         *
         * @return The log.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("bytes", bytes);
            map.put("at", at);
            // Left out rather than sent empty. A client draws absent as nothing; an empty string
            // under a name reads as a description that failed instead of one nobody gave.
            if (what != null && !what.isBlank()) {
                map.put("what", what);
            }
            return map;
        }
    }

    /**
     * Returns the logs one task has, newest content first.
     *
     * <p><strong>Listed rather than guessed.</strong> Which files a task has depends on what it
     * started - a task with no gate has no {@code gate.log}, one run with {@code --clearance off}
     * has no {@code clearance.log} - so a client that knew the names would be showing an empty
     * viewer for a file that was never going to exist, and would never show one added by a later
     * release. Same rule as the prompt key: derive nothing at the far end that this end knows.
     *
     * @param container Container name.
     * @return The logs, alphabetical, empty when the task has no state directory left.
     */
    /**
     * Tells whether a file in a task's state directory is one somebody may read.
     *
     * <p><strong>An allow-list, and it stays one.</strong> That directory also holds {@code
     * vault.token} - the live phantom token for the task - beside the sockets, the pid files, the
     * ruleset and the sidecar. "Everything that is not a secret" is a rule that has to be right
     * forever, including about files a later release adds; "these names" is a rule that fails
     * closed when somebody adds one.
     *
     * <p><strong>Two files are logs without saying so in their name.</strong> {@code events.jsonl}
     * is what the firewall blocked, which is exactly what somebody debugging a task that started
     * and did nothing needs, and {@code reader.err} is where the reader hook's own failures go. The
     * suffix rule quietly hid both - reported by an operator who noticed the list was short.
     *
     * <p>Used by the daemon's {@code Tail} as well, so that what a listing offers is what a read
     * accepts. They were separate rules, which is a listing that names a file the reader refuses.
     *
     * @param name File name, not a path.
     * @return {@code true} if it may be listed and read.
     */
    public static boolean isLog(String name) {
        return name.endsWith(".log")
                || name.equals(org.fuin.porelo.wire.ReaderEvents.FILE)
                || name.equals("reader.err");
    }

    public List<Log> logs(String container) {
        final Path state = parts.paths().get().tasks().containerState(container);
        if (!org.fuin.porelo.core.project.ContainerName.isTask(container)
                || !Files.isDirectory(state)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(state)) {
            return files.filter(file -> isLog(file.getFileName().toString()))
                    .filter(Files::isRegularFile)
                    .sorted()
                    .map(TaskInventory::describe)
                    .filter(java.util.Objects::nonNull)
                    .toList();
        } catch (java.io.IOException ex) {
            // A directory that vanished while being read is a task somebody removed, which is not
            // this method's problem to report.
            return List.of();
        }
    }

    /**
     * Returns what a log holds, for the ones whose name does not say.
     *
     * <p><strong>Two files, and both of them are the ones somebody needs.</strong> {@code
     * events.jsonl} is what the firewall stopped - the file to read when a task starts and then
     * does nothing - and nothing in the name says so. {@code reader.err} is the process that writes
     * it complaining, which is why its sentence carries the consequence rather than the
     * description: empty is the normal case, so what matters is what a non-empty one means.
     *
     * <p><strong>Here rather than in a client.</strong> A table at the other end would drift the
     * day a file is added: the list grows, the new one has no sentence, and it looks like the
     * ordinary case. Only this side knows which files exist and what wrote them.
     *
     * <p><strong>Absent for everything else, deliberately.</strong> {@code gate.log} is the gate's
     * log; a sentence saying so is noise, and noise beside two lines that matter is what stops them
     * being read.
     *
     * @param name File name.
     * @return One line, or {@code null} when the name speaks for itself.
     */
    private static @Nullable String what(String name) {
        return switch (name) {
            case "events.jsonl" ->
                    "connections the firewall stopped - read this when a task"
                            + " starts and then does nothing";
            case "reader.err" ->
                    "the process that records those connections, complaining."
                            + " Anything in it means the record of blocks may be incomplete";
            default -> null;
        };
    }

    @Nullable
    private static Log describe(Path file) {
        try {
            final String name = file.getFileName().toString();
            return new Log(
                    name,
                    Files.size(file),
                    Files.getLastModifiedTime(file).toInstant().toString(),
                    what(name));
        } catch (java.io.IOException ex) {
            return null;
        }
    }

    /** Counts the helper processes a task's state directory records as alive. */
    private long helpersOf(String container) {
        final Path state = parts.paths().get().tasks().containerState(container);
        if (!Files.isDirectory(state)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(state)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".pid"))
                    .filter(TaskLifecycle::alive)
                    .count();
        } catch (java.io.IOException ex) {
            return 0;
        }
    }

    /**
     * Says why a container found by this task's name is another project's, or nothing when it is
     * this one's.
     *
     * <p>A name is not enough: project and task names both take hyphens, so {@code web} with task
     * {@code app-x} and {@code web-app} with task {@code x} are one container name, and a start
     * brought back the other project's task with its workspace and its egress. The project label
     * says whose it is; a container from before it is taken by its name, as it always was.
     *
     * @param found The container of that name.
     * @param project The project starting the task.
     * @return The refusal, or {@code null}.
     */
    public static @Nullable String ofAnotherProject(
            org.fuin.porelo.runtime.ContainerSummary found, String project) {
        final String owner = found.project();
        if (owner == null || owner.isBlank() || owner.equals(project)) {
            return null;
        }
        return found.name()
                + " is a task of project '"
                + owner
                + "', not of '"
                + project
                + "': the two names meet. Give this task another name";
    }
}
