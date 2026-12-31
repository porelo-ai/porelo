package org.fuin.porelo.app.task;

import java.nio.file.Path;
import org.fuin.porelo.app.account.UnclearAddress;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.project.AddressCredential;
import org.jspecify.annotations.Nullable;

/**
 * What to start, as the operator asked for it.
 *
 * @param task Task name, which becomes the ref an agent pushes to.
 * @param projectFile The project file to read.
 * @param agentName Value of {@code --agent}, or {@code null} for the only one installed.
 * @param providerName Value of {@code --provider}, or {@code null}.
 * @param credentialType Value of {@code --credential-type}, or {@code null}.
 * @param tokenHours How long the task's own token lasts.
 * @param upstream Value of {@code --upstream}, or {@code null}.
 * @param noGate Whether to run without a workspace and gate.
 * @param dryRun Whether to stop after reporting what the project opens.
 * @param clearance What to do about a blocked connection: prompt, allow, deny or off.
 * @param keep Whether the container survives the end of the run.
 * @param repository Which of the project's repositories the task works on. Never guessed: a request
 *     that names none is refused, because a command whose meaning depends on how many repositories
 *     exist today is one nobody can read.
 * @param parameters The values a start hands in, each with where it came from, not yet checked
 *     against the project's declarations.
 * @param branch Value of {@code --branch}: the task's branch at the forge named outright, or {@code
 *     null} for the one the project's scheme makes.
 * @param base The caller's starting branch, or null for the project and mirror default.
 * @param subagents Value of {@code --subagents}: the most subagents the agent may run at the same
 *     time, or {@code null} for what the project file says, and none when it says nothing.
 * @param parent The task whose MCP endpoint asked for this start, by container name, or {@code
 *     null} for a person's start. The daemon takes it from the socket the start came over.
 * @param shortName Optional container spelling, fixed when the task is created.
 * @param named The task name as the caller gave it, or {@code null} when the start took it from the
 *     repository or numbered it; recorded so a client shows the name a person chose.
 * @param allRepositories Whether the task reads every repository of its project, read only and with
 *     no gate, instead of working on one; refused beside an option that names one.
 * @param result The name of the one file the task hands back at its end, or {@code null} for none;
 *     fixed when the task is made.
 * @param readOnly Whether the task reads its one repository, read only and with no gate, instead of
 *     working on it; refused beside an option it cannot go with.
 * @param given The files the task is given to read, file name to text, empty for none; fixed when
 *     the task is made.
 * @param effort Value of {@code --effort}: one of the reasoning efforts the agent's definition
 *     lists, or {@code null} to pass none and leave it to the agent; fixed when the task is made.
 * @param stopOnExit Whether a normal session end stops and keeps the task.
 * @param endWithAgent Whether the agent ending ends the session too; implies stopOnExit.
 * @param endWhenSettled Whether the task ends by itself once its agent has ended and nothing of it
 *     is held or waiting: removed when it is not kept, stopped otherwise.
 * @param sources The repositories a new checkout is made of; none for a start on a repository.
 * @param checkout Where it is made, or {@code null}.
 * @param conversation The conversation of its project the task is put into, its name checked, or
 *     {@code null} for none; fixed when the task is made.
 * @param fromLanded The landed work the task starts on, or {@code null} for a branch.
 * @param goesOnIn The address of the open pull request the task goes on in, or {@code null}.
 * @param online Whether the start chose online for this one task of {@code default}; its machine
 *     then reads the project as {@link org.fuin.porelo.app.model.OnlineStart} made it.
 * @param hostDirectory The directory of the machine it runs on to mount into it, or {@code null}.
 */
public record LaunchRequest(
        String task,
        Path projectFile,
        @Nullable String agentName,
        @Nullable String providerName,
        @Nullable String credentialType,
        int tokenHours,
        @Nullable String upstream,
        boolean noGate,
        boolean dryRun,
        String clearance,
        boolean keep,
        org.fuin.porelo.wire.TaskMode mode,
        @Nullable String prompt,
        @Nullable String model,
        @Nullable Integer maxTurns,
        int minutes,
        @Nullable String repository,
        java.util.Map<String, String> credentials,
        java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given> parameters,
        @Nullable String branch,
        @Nullable Integer subagents,
        @Nullable TaskBase base,
        @Nullable String parent,
        @Nullable String named,
        @Nullable String shortName,
        boolean allRepositories,
        boolean screenGiven,
        @Nullable String result,
        boolean readOnly,
        java.util.Map<String, String> given,
        @Nullable String effort,
        boolean stopOnExit,
        boolean endWithAgent,
        boolean endWhenSettled,
        java.util.List<ChosenSource> sources,
        @Nullable NewCheckout checkout,
        @Nullable String conversation,
        @Nullable LandedBase fromLanded,
        @Nullable String goesOnIn,
        boolean online,
        @Nullable HostDirectoryAsked hostDirectory) {

    /**
     * A directory of the machine the task runs on that a start names.
     *
     * @param path Its absolute path there.
     * @param accepted Whether the person was reminded, for this directory and this start, that it
     *     is potentially insecure, and goes on.
     */
    public record HostDirectoryAsked(String path, boolean accepted) {

        /**
         * Refuses a start whose reminder was not accepted, before anything is read of the disk.
         *
         * @throws HostDirectoryRefused When it was not.
         */
        public void refuseUnaccepted() {
            if (!accepted) {
                throw new HostDirectoryRefused(path, HostDirectoryRefused.Reason.NOT_ACCEPTED);
            }
        }
    }

    /**
     * Keeps the files in the order they were given, and unchangeable, and the upstream without the
     * credential its address holds: it goes into the mirror's settings and into what is said.
     */
    public LaunchRequest {
        final String plain = upstream == null ? null : AddressCredential.without(upstream);
        upstream = plain == null ? upstream : plain;
        stopOnExit = stopOnExit || endWithAgent;
        given = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(given));
        sources = java.util.List.copyOf(sources);
    }

    /**
     * Says why an upstream cannot be taken, or {@code null}: a password in it cannot be told apart
     * from the rest, so nothing may be kept or said of it. Asked before a request is made of it.
     *
     * @param upstream The address given, or {@code null}.
     * @return The refusal, a usage error; {@code null} when none is given, or it may be taken.
     */
    public static @Nullable String upstreamRefusal(final @Nullable String upstream) {
        return upstream == null || AddressCredential.without(upstream) != null
                ? null
                : UnclearAddress.given().getMessage();
    }

    /**
     * Returns whether the task only reads: its one repository, or every repository of its project.
     * It has no gate and pushes nothing either way.
     *
     * @return {@code true} for {@code readOnly} or {@code allRepositories}.
     */
    public boolean reads() {
        return readOnly || allRepositories;
    }

    /**
     * Returns whether a new task made from this request pushes through a gate.
     *
     * @return {@code true} unless it asks for none or only reads.
     */
    public boolean gatedAtStart() {
        return !noGate && !reads() && !readOnly;
    }

    /**
     * Says why this request cannot read its one repository as it asks, or {@code null}.
     *
     * @return The refusal, a usage error; {@code null} when it does not ask, or may.
     */
    public @Nullable String readOnlyRefusal() {
        if (!readOnly) {
            return null;
        }
        return readOnlyRefusal(
                allRepositories,
                branch,
                base != null && "FROM".equals(base.source()) ? base.branch() : null,
                noGate,
                upstream);
    }

    /**
     * Says why the files this request gives cannot be given, or {@code null}.
     *
     * @return The refusal, a usage error; {@code null} when it gives none, or may.
     */
    public @Nullable String givenRefusal() {
        final String refused = TaskGiven.refusal(given);
        return refused == null ? null : "--given: " + refused;
    }

    /**
     * Says why this request cannot end its session or its task as it asks, or {@code null}: a task
     * removed when its session ends cannot also be stopped and kept then, only a task with an agent
     * session has an agent whose end could end it, and a task that ends once nothing of it is held
     * needs an agent and is not stopped by its session's end before.
     *
     * @return The refusal, a usage error; {@code null} when it keeps the task or chose neither.
     */
    public @Nullable String sessionEndRefusal() {
        if (endWithAgent && mode() != org.fuin.porelo.wire.TaskMode.AGENT) {
            return "--end-with-agent ends the session when the agent ends, and needs an agent"
                    + " session (--attach agent, mode AGENT); a shell or a prompt run has none;"
                    + " start it without --end-with-agent";
        }
        if (endWhenSettled) {
            if (mode() == org.fuin.porelo.wire.TaskMode.SHELL) {
                return "--end-when-settled ends the task once its agent has ended, and needs an"
                        + " agent (--attach agent or --prompt); a shell has none; start it without"
                        + " --end-when-settled";
            }
            return stopOnExit
                    ? "--end-when-settled keeps the task until nothing of it is held or waiting,"
                            + " and "
                            + (endWithAgent ? "--end-with-agent" : "--stop-on-exit")
                            + " stops it when its session ends; give one of them"
                    : null;
        }
        if (keep || !stopOnExit) {
            return null;
        }
        return "--rm removes the task when its session ends, and "
                + (endWithAgent ? "--end-with-agent" : "--stop-on-exit")
                + " stops and keeps it then; give one of them";
    }

    /**
     * Returns what becomes of the task by itself once its agent has ended and nothing of it is held
     * or waiting.
     *
     * @return It, or {@code null} when the request does not ask for it.
     */
    public org.fuin.porelo.wire.@Nullable WhenSettled whenSettled() {
        if (!endWhenSettled) {
            return null;
        }
        return keep
                ? org.fuin.porelo.wire.WhenSettled.STOP
                : org.fuin.porelo.wire.WhenSettled.REMOVE;
    }

    /**
     * Says why the file this request names to hand back cannot be one, or {@code null}.
     *
     * @return The refusal, a usage error; {@code null} when it names none or a file's name.
     */
    public @Nullable String resultRefusal() {
        final String refused = TaskResult.refusal(result);
        return refused == null ? null : "--result: " + refused;
    }

    /**
     * Says why this request cannot read every repository as it asks, or {@code null}.
     *
     * <p>Each option refused names one repository or what its gate does with it, and a task that
     * reads them all has neither: taking one silently would start a task other than the one asked
     * for.
     *
     * @return The refusal, a usage error; {@code null} when the request reads one repository or
     *     reads them all as it may.
     */
    public @Nullable String allRepositoriesRefusal() {
        if (!allRepositories) {
            return null;
        }
        final java.util.List<String> named = new java.util.ArrayList<>();
        if (repository != null && !repository.isBlank()) {
            named.add("--repository");
        }
        if (branch != null) {
            named.add("--branch");
        }
        if (base != null && "FROM".equals(base.source())) {
            named.add("--from");
        }
        if (noGate) {
            named.add("--no-gate");
        }
        if (upstream != null) {
            named.add("--upstream");
        }
        return named.isEmpty() ? null : allRepositoriesBeside(named);
    }

    /**
     * Returns this request for another task name.
     *
     * @param name The task name.
     * @return The request.
     */
    public LaunchRequest withTask(String name) {
        // The same task by its other name: a person who named it named it so.
        return toBuilder().task(name).named(named == null ? null : name).build();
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
     * Returns a builder holding every component of this one, the required ones counted as given.
     *
     * @return A builder that builds an equal copy until a setter changes it.
     */
    public Builder toBuilder() {
        final Builder builder = new Builder();
        builder.task = task;
        builder.projectFile = projectFile;
        builder.agentName = agentName;
        builder.providerName = providerName;
        builder.credentialType = credentialType;
        builder.tokenHours = tokenHours;
        builder.upstream = upstream;
        builder.noGate = noGate;
        builder.dryRun = dryRun;
        builder.clearance = clearance;
        builder.keep = keep;
        builder.mode = mode;
        builder.prompt = prompt;
        builder.model = model;
        builder.maxTurns = maxTurns;
        builder.minutes = minutes;
        builder.repository = repository;
        builder.credentials = credentials;
        builder.parameters = parameters;
        builder.branch = branch;
        builder.subagents = subagents;
        builder.base = base;
        builder.parent = parent;
        builder.named = named;
        builder.shortName = shortName;
        builder.allRepositories = allRepositories;
        builder.screenGiven = screenGiven;
        builder.result = result;
        builder.readOnly = readOnly;
        builder.given = given;
        builder.effort = effort;
        builder.stopOnExit = stopOnExit;
        builder.endWithAgent = endWithAgent;
        builder.endWhenSettled = endWhenSettled;
        builder.sources = sources;
        builder.checkout = checkout;
        builder.conversation = conversation;
        builder.fromLanded = fromLanded;
        builder.goesOnIn = goesOnIn;
        builder.online = online;
        builder.hostDirectory = hostDirectory;
        builder.supplied.addAll(Builder.REQUIRED);
        return builder;
    }

    /**
     * Builds a {@link LaunchRequest}: the one way one is made apart from its canonical constructor.
     * A required component left out fails at {@link #build()}, naming it, never later as a value
     * nobody gave.
     */
    public static final class Builder {

        /**
         * The components a build demands; every other one has the default its field starts with.
         */
        static final java.util.List<String> REQUIRED =
                java.util.List.of(
                        "task",
                        "projectFile",
                        "agentName",
                        "providerName",
                        "credentialType",
                        "tokenHours",
                        "upstream",
                        "noGate",
                        "dryRun",
                        "clearance",
                        "keep");

        private final java.util.Set<String> supplied = new java.util.HashSet<>();

        private @Nullable String task;
        private @Nullable Path projectFile;
        private @Nullable String agentName;
        private @Nullable String providerName;
        private @Nullable String credentialType;
        private int tokenHours;
        private @Nullable String upstream;
        private boolean noGate;
        private boolean dryRun;
        private @Nullable String clearance;
        private boolean keep;
        private org.fuin.porelo.wire.TaskMode mode = org.fuin.porelo.wire.TaskMode.SHELL;
        private @Nullable String prompt;
        private @Nullable String model;
        private @Nullable Integer maxTurns;
        private int minutes = TaskLaunch.DEFAULT_MINUTES;
        private @Nullable String repository;
        private java.util.Map<String, String> credentials = java.util.Map.of();
        private java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given> parameters =
                java.util.Map.of();
        private @Nullable String branch;
        private @Nullable Integer subagents;
        private @Nullable TaskBase base;
        private @Nullable String parent;
        private @Nullable String named;
        private @Nullable String shortName;
        private boolean allRepositories;
        private boolean screenGiven = true;
        private @Nullable String result;
        private boolean readOnly;
        private java.util.Map<String, String> given = java.util.Map.of();
        private @Nullable String effort;
        private boolean stopOnExit;
        private boolean endWithAgent;
        private boolean endWhenSettled;
        private java.util.List<ChosenSource> sources = java.util.List.of();
        private @Nullable NewCheckout checkout;
        private @Nullable String conversation;

        private @Nullable LandedBase fromLanded;

        private @Nullable String goesOnIn;
        private boolean online;
        private @Nullable HostDirectoryAsked hostDirectory;

        private Builder() {}

        /**
         * Sets {@code task}.
         *
         * @param value Task name, which becomes the ref an agent pushes to.
         * @return This builder.
         */
        public Builder task(final String value) {
            this.task = java.util.Objects.requireNonNull(value, "task");
            supplied.add("task");
            return this;
        }

        /**
         * Sets {@code projectFile}.
         *
         * @param value The project file to read.
         * @return This builder.
         */
        public Builder projectFile(final Path value) {
            this.projectFile = java.util.Objects.requireNonNull(value, "projectFile");
            supplied.add("projectFile");
            return this;
        }

        /**
         * Sets {@code agentName}.
         *
         * @param value Value of {@code --agent}, or {@code null} for the only one installed.
         * @return This builder.
         */
        public Builder agentName(final @Nullable String value) {
            this.agentName = value;
            supplied.add("agentName");
            return this;
        }

        /**
         * Sets {@code providerName}.
         *
         * @param value Value of {@code --provider}, or {@code null}.
         * @return This builder.
         */
        public Builder providerName(final @Nullable String value) {
            this.providerName = value;
            supplied.add("providerName");
            return this;
        }

        /**
         * Sets {@code credentialType}.
         *
         * @param value Value of {@code --credential-type}, or {@code null}.
         * @return This builder.
         */
        public Builder credentialType(final @Nullable String value) {
            this.credentialType = value;
            supplied.add("credentialType");
            return this;
        }

        /**
         * Sets {@code tokenHours}.
         *
         * @param value How long the task's own token lasts.
         * @return This builder.
         */
        public Builder tokenHours(final int value) {
            this.tokenHours = value;
            supplied.add("tokenHours");
            return this;
        }

        /**
         * Sets {@code upstream}.
         *
         * @param value Value of {@code --upstream}, or {@code null}.
         * @return This builder.
         */
        public Builder upstream(final @Nullable String value) {
            this.upstream = value;
            supplied.add("upstream");
            return this;
        }

        /**
         * Sets {@code noGate}.
         *
         * @param value Whether to run without a workspace and gate.
         * @return This builder.
         */
        public Builder noGate(final boolean value) {
            this.noGate = value;
            supplied.add("noGate");
            return this;
        }

        /**
         * Sets {@code dryRun}.
         *
         * @param value Whether to stop after reporting what the project opens.
         * @return This builder.
         */
        public Builder dryRun(final boolean value) {
            this.dryRun = value;
            supplied.add("dryRun");
            return this;
        }

        /**
         * Sets {@code clearance}.
         *
         * @param value What to do about a blocked connection: prompt, allow, deny or off.
         * @return This builder.
         */
        public Builder clearance(final String value) {
            this.clearance = java.util.Objects.requireNonNull(value, "clearance");
            supplied.add("clearance");
            return this;
        }

        /**
         * Sets {@code keep}.
         *
         * @param value Whether the container survives the end of the run.
         * @return This builder.
         */
        public Builder keep(final boolean value) {
            this.keep = value;
            supplied.add("keep");
            return this;
        }

        /**
         * Sets {@code mode}. Defaults to {@code org.fuin.porelo.wire.TaskMode.SHELL}.
         *
         * @param value The value of {@code mode}.
         * @return This builder.
         */
        public Builder mode(final org.fuin.porelo.wire.TaskMode value) {
            this.mode = java.util.Objects.requireNonNull(value, "mode");
            supplied.add("mode");
            return this;
        }

        /**
         * Sets {@code prompt}. Defaults to {@code null}.
         *
         * @param value The value of {@code prompt}.
         * @return This builder.
         */
        public Builder prompt(final @Nullable String value) {
            this.prompt = value;
            supplied.add("prompt");
            return this;
        }

        /**
         * Sets {@code model}. Defaults to {@code null}.
         *
         * @param value The value of {@code model}.
         * @return This builder.
         */
        public Builder model(final @Nullable String value) {
            this.model = value;
            supplied.add("model");
            return this;
        }

        /**
         * Sets {@code maxTurns}. Defaults to {@code null}.
         *
         * @param value The value of {@code maxTurns}.
         * @return This builder.
         */
        public Builder maxTurns(final @Nullable Integer value) {
            this.maxTurns = value;
            supplied.add("maxTurns");
            return this;
        }

        /**
         * Sets {@code minutes}. Defaults to {@code TaskLaunch.DEFAULT_MINUTES}.
         *
         * @param value The value of {@code minutes}.
         * @return This builder.
         */
        public Builder minutes(final int value) {
            this.minutes = value;
            supplied.add("minutes");
            return this;
        }

        /**
         * Sets {@code repository}. Defaults to {@code null}.
         *
         * @param value Which of the project's repositories the task works on. Never guessed: a
         *     request that names none is refused, because a command whose meaning depends on how
         *     many repositories exist today is one nobody can read.
         * @return This builder.
         */
        public Builder repository(final @Nullable String value) {
            this.repository = value;
            supplied.add("repository");
            return this;
        }

        /**
         * Sets {@code credentials}. Defaults to {@code java.util.Map.of()}.
         *
         * @param value The value of {@code credentials}.
         * @return This builder.
         */
        public Builder credentials(final java.util.Map<String, String> value) {
            this.credentials = java.util.Objects.requireNonNull(value, "credentials");
            supplied.add("credentials");
            return this;
        }

        /**
         * Sets {@code parameters}. Defaults to {@code java.util.Map.of()}.
         *
         * @param value The values a start hands in, each with where it came from, not yet checked
         *     against the project's declarations.
         * @return This builder.
         */
        public Builder parameters(
                final java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given> value) {
            this.parameters = java.util.Objects.requireNonNull(value, "parameters");
            supplied.add("parameters");
            return this;
        }

        /**
         * Sets {@code branch}. Defaults to {@code null}.
         *
         * @param value Value of {@code --branch}: the task's branch at the forge named outright, or
         *     {@code null} for the one the project's scheme makes.
         * @return This builder.
         */
        public Builder branch(final @Nullable String value) {
            this.branch = value;
            supplied.add("branch");
            return this;
        }

        /**
         * Sets {@code subagents}. Defaults to {@code null}.
         *
         * @param value Value of {@code --subagents}: the most subagents the agent may run at the
         *     same time, or {@code null} for what the project file says, and none when it says
         *     nothing.
         * @return This builder.
         */
        public Builder subagents(final @Nullable Integer value) {
            this.subagents = value;
            supplied.add("subagents");
            return this;
        }

        /**
         * Sets {@code base}. Defaults to {@code null}.
         *
         * @param value The caller's starting branch, or null for the project and mirror default.
         * @return This builder.
         */
        public Builder base(final @Nullable TaskBase value) {
            this.base = value;
            supplied.add("base");
            return this;
        }

        /**
         * Sets {@code parent}. Defaults to {@code null}.
         *
         * @param value The task whose MCP endpoint asked for this start, by container name, or
         *     {@code null} for a person's start. The daemon takes it from the socket the start came
         *     over.
         * @return This builder.
         */
        public Builder parent(final @Nullable String value) {
            this.parent = value;
            supplied.add("parent");
            return this;
        }

        /**
         * Sets {@code named}. Defaults to {@code null}.
         *
         * @param value The task name as the caller gave it, or {@code null} when the start took it
         *     from the repository or numbered it; recorded so a client shows the name a person
         *     chose.
         * @return This builder.
         */
        public Builder named(final @Nullable String value) {
            this.named = value;
            supplied.add("named");
            return this;
        }

        /**
         * Sets {@code shortName}. Defaults to {@code null}.
         *
         * @param value Optional container spelling, fixed when the task is created.
         * @return This builder.
         */
        public Builder shortName(final @Nullable String value) {
            this.shortName = value;
            supplied.add("shortName");
            return this;
        }

        /**
         * Sets {@code allRepositories}. Defaults to {@code false}.
         *
         * @param value Whether the task reads every repository of its project, read only and with
         *     no gate, instead of working on one; refused beside an option that names one.
         * @return This builder.
         */
        public Builder allRepositories(final boolean value) {
            this.allRepositories = value;
            supplied.add("allRepositories");
            return this;
        }

        /**
         * Sets {@code screenGiven}. Defaults to {@code true}.
         *
         * @param value Whether the message filter screens each given file before anything is made.
         * @return This builder.
         */
        public Builder screenGiven(final boolean value) {
            this.screenGiven = value;
            supplied.add("screenGiven");
            return this;
        }

        /**
         * Sets {@code result}. Defaults to {@code null}.
         *
         * @param value The name of the one file the task hands back at its end, or {@code null} for
         *     none; fixed when the task is made.
         * @return This builder.
         */
        public Builder result(final @Nullable String value) {
            this.result = value;
            supplied.add("result");
            return this;
        }

        /**
         * Sets {@code readOnly}. Defaults to {@code false}.
         *
         * @param value Whether the task reads its one repository, read only and with no gate,
         *     instead of working on it; refused beside an option it cannot go with.
         * @return This builder.
         */
        public Builder readOnly(final boolean value) {
            this.readOnly = value;
            supplied.add("readOnly");
            return this;
        }

        /**
         * Sets {@code given}. Defaults to {@code java.util.Map.of()}.
         *
         * @param value The files the task is given to read, file name to text, empty for none;
         *     fixed when the task is made.
         * @return This builder.
         */
        public Builder given(final java.util.Map<String, String> value) {
            this.given = java.util.Objects.requireNonNull(value, "given");
            supplied.add("given");
            return this;
        }

        /**
         * Sets {@code effort}. Defaults to {@code null}.
         *
         * @param value Value of {@code --effort}: one of the reasoning efforts the agent's
         *     definition lists, or {@code null} to pass none and leave it to the agent; fixed when
         *     the task is made.
         * @return This builder.
         */
        public Builder effort(final @Nullable String value) {
            this.effort = value;
            supplied.add("effort");
            return this;
        }

        /**
         * Sets {@code stopOnExit}. Defaults to {@code false}.
         *
         * @param value Whether a normal session end stops and keeps the task.
         * @return This builder.
         */
        public Builder stopOnExit(final boolean value) {
            this.stopOnExit = value;
            supplied.add("stopOnExit");
            return this;
        }

        /**
         * Sets {@code endWithAgent}. Defaults to {@code false}.
         *
         * @param value Whether the agent ending ends the session too; implies stopOnExit.
         * @return This builder.
         */
        public Builder endWithAgent(final boolean value) {
            this.endWithAgent = value;
            supplied.add("endWithAgent");
            return this;
        }

        /**
         * Sets {@code endWhenSettled}. Defaults to {@code false}.
         *
         * @param value Whether the task ends by itself once its agent has ended and nothing of it
         *     is held or waiting.
         * @return This builder.
         */
        public Builder endWhenSettled(final boolean value) {
            this.endWhenSettled = value;
            supplied.add("endWhenSettled");
            return this;
        }

        /**
         * Sets {@code sources}. Defaults to none.
         *
         * @param value The repositories a new checkout is made of.
         * @return This builder.
         */
        public Builder sources(final java.util.List<ChosenSource> value) {
            this.sources = java.util.Objects.requireNonNull(value, "sources");
            supplied.add("sources");
            return this;
        }

        /**
         * Sets {@code checkout}. Defaults to {@code null}.
         *
         * @param value Where the new checkout is made, or {@code null} for none.
         * @return This builder.
         */
        public Builder checkout(final @Nullable NewCheckout value) {
            this.checkout = value;
            supplied.add("checkout");
            return this;
        }

        /**
         * Sets {@code conversation}. Defaults to {@code null}.
         *
         * @param value The conversation of its project the task is put into, its name checked, or
         *     {@code null} for none.
         * @return This builder.
         */
        public Builder conversation(final @Nullable String value) {
            this.conversation = value;
            supplied.add("conversation");
            return this;
        }

        /**
         * Sets {@code fromLanded}. Defaults to {@code null}.
         *
         * @param value The landed work to start on, or {@code null} for a branch.
         * @return This builder.
         */
        public Builder fromLanded(final @Nullable LandedBase value) {
            this.fromLanded = value;
            supplied.add("fromLanded");
            return this;
        }

        /**
         * Sets {@code goesOnIn}. Defaults to {@code null}.
         *
         * @param value The address of the open pull request to go on in, or {@code null}.
         * @return This builder.
         */
        public Builder goesOnIn(final @Nullable String value) {
            this.goesOnIn = value;
            supplied.add("goesOnIn");
            return this;
        }

        /**
         * Sets {@code online}. Defaults to {@code false}.
         *
         * @param value Whether the start chose online for this one task.
         * @return This builder.
         */
        public Builder online(final boolean value) {
            this.online = value;
            supplied.add("online");
            return this;
        }

        /**
         * Sets {@code hostDirectory}. Defaults to {@code null}.
         *
         * @param value The directory to mount into the task, or {@code null} for none.
         * @return This builder.
         */
        public Builder hostDirectory(final @Nullable HostDirectoryAsked value) {
            this.hostDirectory = value;
            supplied.add("hostDirectory");
            return this;
        }

        /**
         * Builds the LaunchRequest.
         *
         * @return The LaunchRequest.
         * @throws IllegalStateException When a required component was not given.
         */
        public LaunchRequest build() {
            final java.util.List<String> missing =
                    REQUIRED.stream().filter(each -> !supplied.contains(each)).toList();
            if (!missing.isEmpty()) {
                throw new IllegalStateException(
                        "LaunchRequest is missing: " + String.join(", ", missing));
            }
            return new LaunchRequest(
                    java.util.Objects.requireNonNull(task, "task"),
                    java.util.Objects.requireNonNull(projectFile, "projectFile"),
                    agentName,
                    providerName,
                    credentialType,
                    tokenHours,
                    upstream,
                    noGate,
                    dryRun,
                    java.util.Objects.requireNonNull(clearance, "clearance"),
                    keep,
                    mode,
                    prompt,
                    model,
                    maxTurns,
                    minutes,
                    repository,
                    credentials,
                    parameters,
                    branch,
                    subagents,
                    base,
                    parent,
                    named,
                    shortName,
                    allRepositories,
                    screenGiven,
                    result,
                    readOnly,
                    given,
                    effort,
                    stopOnExit,
                    endWithAgent,
                    endWhenSettled,
                    sources,
                    checkout,
                    conversation,
                    fromLanded,
                    goesOnIn,
                    online,
                    hostDirectory);
        }
    }

    /**
     * Refuses a new checkout beside what names another place to work.
     *
     * @return The refusal, a usage error; {@code null} when there is none.
     */
    public @Nullable String checkoutRefusal() {
        return checkoutRefusal(
                sources,
                checkout,
                repository,
                upstream,
                allRepositories,
                readOnly,
                noGate,
                base != null && "FROM".equals(base.source()));
    }

    /** As {@link #checkoutRefusal()}, checked alike by a launch and its preflight. */
    static @Nullable String checkoutRefusal(
            final java.util.List<ChosenSource> sources,
            final @Nullable NewCheckout checkout,
            final @Nullable String repository,
            final @Nullable String upstream,
            final boolean allRepositories,
            final boolean readOnly,
            final boolean noGate,
            final boolean from) {
        if (sources.isEmpty() && checkout == null) {
            return null;
        }
        if (sources.isEmpty()) {
            return "--checkout makes a checkout of the repositories --source names: name one";
        }
        if (checkout == null) {
            return "--source needs --checkout with the name of the checkout to make";
        }
        final java.util.List<String> named = new java.util.ArrayList<>();
        if (repository != null && !repository.isBlank()) {
            named.add("--repository");
        }
        if (upstream != null) {
            named.add("--upstream");
        }
        if (allRepositories) {
            named.add("--all-repositories");
        }
        if (readOnly) {
            named.add("--read-only");
        }
        if (noGate) {
            named.add("--no-gate");
        }
        if (from) {
            named.add("--from");
        }
        return named.isEmpty()
                ? null
                : "--source starts in a checkout made for it, so it takes no "
                        + String.join(", ", named);
    }

    /**
     * Says why this request cannot start on the landed work it names, as far as the request alone
     * shows, or {@code null}.
     *
     * @return The refusal, a usage error; {@code null} when it names none, or may.
     */
    public @Nullable String landedRefusal() {
        return landedRefusal(
                fromLanded,
                base != null && "FROM".equals(base.source()),
                upstream,
                noGate,
                allRepositories,
                readOnly,
                !sources.isEmpty() || checkout != null);
    }

    /** As {@link #landedRefusal()}, checked alike by a launch and its preflight. */
    static @Nullable String landedRefusal(
            final @Nullable LandedBase fromLanded,
            final boolean from,
            final @Nullable String upstream,
            final boolean noGate,
            final boolean allRepositories,
            final boolean readOnly,
            final boolean sources) {
        if (fromLanded == null) {
            return null;
        }
        final java.util.List<String> named = new java.util.ArrayList<>();
        if (from) {
            named.add("--from");
        }
        if (upstream != null) {
            named.add("--upstream");
        }
        if (noGate) {
            named.add("--no-gate");
        }
        if (allRepositories) {
            named.add("--all-repositories");
        }
        if (readOnly) {
            named.add("--read-only");
        }
        if (sources) {
            named.add("--source");
        }
        return named.isEmpty() ? null : landedBeside(String.join(", ", named));
    }

    /**
     * Says what a start on landed work cannot go with.
     *
     * @param named What was named beside it.
     * @return The refusal.
     */
    public static String landedBeside(final String named) {
        return "a start on landed work has its base and its gate already, so it takes no " + named;
    }

    /**
     * Says why this request cannot go on in the pull request it names, as far as the request alone
     * shows, or {@code null}.
     *
     * @return The refusal, a usage error; {@code null} when it names none, or may.
     */
    public @Nullable String goesOnInRefusal() {
        return goesOnInRefusal(
                goesOnIn,
                base != null && "FROM".equals(base.source()),
                fromLanded,
                branch,
                upstream,
                noGate,
                allRepositories,
                readOnly,
                !sources.isEmpty() || checkout != null,
                online);
    }

    /** As {@link #goesOnInRefusal()}, checked alike by a launch and its preflight. */
    static @Nullable String goesOnInRefusal(
            final @Nullable String goesOnIn,
            final boolean from,
            final @Nullable LandedBase fromLanded,
            final @Nullable String branch,
            final @Nullable String upstream,
            final boolean noGate,
            final boolean allRepositories,
            final boolean readOnly,
            final boolean sources,
            final boolean online) {
        if (goesOnIn == null) {
            return null;
        }
        final java.util.List<String> named = new java.util.ArrayList<>();
        if (from) {
            named.add("--from");
        }
        if (fromLanded != null) {
            named.add("landed work to start on");
        }
        if (branch != null) {
            named.add("--branch");
        }
        if (upstream != null) {
            named.add("--upstream");
        }
        if (noGate) {
            named.add("--no-gate");
        }
        if (allRepositories) {
            named.add("--all-repositories");
        }
        if (readOnly) {
            named.add("--read-only");
        }
        if (sources) {
            named.add("--source");
        }
        if (online) {
            named.add("--online");
        }
        return named.isEmpty() ? null : goesOnInBeside(String.join(", ", named));
    }

    /**
     * Says what a start that goes on in a pull request cannot go with.
     *
     * @param named What was named beside it.
     * @return The refusal.
     */
    public static String goesOnInBeside(final String named) {
        return "a start that goes on in a pull request has its branch, its base and its gate"
                + " already, so it takes no "
                + named;
    }

    /** The incompatible read-only options, checked alike by a launch and its preflight. */
    static @Nullable String readOnlyRefusal(
            final boolean allRepositories,
            final @Nullable String branch,
            final @Nullable String from,
            final boolean noGate,
            final @Nullable String upstream) {
        final java.util.List<String> named = new java.util.ArrayList<>();
        if (allRepositories) {
            named.add("--all-repositories");
        }
        if (branch != null) {
            named.add("--branch");
        }
        if (from != null) {
            named.add("--from");
        }
        if (noGate) {
            named.add("--no-gate");
        }
        if (upstream != null) {
            named.add("--upstream");
        }
        return named.isEmpty() ? null : readOnlyBeside(named);
    }

    /**
     * Returns the refusal of {@code --read-only} beside options it cannot go with, in the words
     * every interface says it with.
     *
     * @param named The options given beside it.
     * @return The sentence.
     */
    public static String readOnlyBeside(final java.util.List<String> named) {
        return "--read-only works on one repository read only and with no gate, so it takes no "
                + String.join(", ", named);
    }

    /**
     * Returns the refusal of a start without an agent beside what only an agent or a right uses, in
     * the words every interface says it with: such a start brings no agent and holds no right, and
     * its project services hold only while both stay so.
     *
     * @param named The options given beside it.
     * @return The sentence.
     */
    public static String noAgentBeside(final java.util.List<String> named) {
        return "--no-agent starts no agent and holds no right, so it takes no "
                + String.join(", ", named);
    }

    /**
     * Returns the refusal of {@code --all-repositories} beside options that name one repository or
     * its gate, in the words every interface says it with.
     *
     * @param named The options given beside it.
     * @return The sentence.
     */
    public static String allRepositoriesBeside(final java.util.List<String> named) {
        return "--all-repositories reads every repository of the project, read only and with no"
                + " gate, so it takes no "
                + String.join(", ", named);
    }
}
